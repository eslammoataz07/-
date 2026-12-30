package com.example.cloud

import android.util.Log
import androidx.room.withTransaction
import com.example.core.security.AuthManager
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.util.EntityJsonCodec
import com.example.util.InvoiceNumbering
import com.example.util.StoreSettingsValidator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.json.JSONObject
import kotlin.math.abs

data class ApplyBatchResult(
    val appliedCount: Int = 0,
    val skippedCount: Int = 0,
    val affected: AffectedEntities = AffectedEntities(),
    val currentUserInvalidated: Boolean = false
)

/**
 * مقطع سجل قادم من ملف Google Drive باسم `log_<deviceId>_<seq>.msync` مع سطوره المفكّكة.
 */
data class SourcedSyncSegment(
    val fileName: String,
    val lines: List<SyncLogLine>
)

/**
 * طبقة القراءة والتطبيق المحلية الكاملة لقاعدة بيانات Room لجميع الجداول (9 أساسية + 20 تشغيلية + أحداث الحالة).
 * جميع الأجهزة متساوية تماماً (Peer-to-Peer): أي جهاز يقرأ ويكتب جميع الجداول المتزامنة بنفس القواعد:
 * - الجداول الأساسية: LWW عبر HLC/updatedAt مع Tombstones.
 * - الجداول التشغيلية والأحداث: Append-Only بـ UUID مع إدراج مُتكرر آمن (Idempotent).
 * - الأرصدة والمخزون لا تُزامن كأرقام خام بل يُعيد [LedgerRecomputer] حسابها محلياً.
 */
class SyncLocalApplier(
    private val db: AppDatabase,
    private val currentUserIdProvider: () -> String? = { null },
    private val syncLogStore: SyncLogStore? = null
) {
    @Volatile
    var isApplyingRemote: Boolean = false
        private set

    // =========================================================================
    // 0. Inspect whether local DB or cloud snapshot+deltas contain business data
    // =========================================================================

    suspend fun inspectLocalBusinessData(): Pair<Boolean, StoreDataSummary> = withContext(Dispatchers.IO) {
        val sqliteDb = db.openHelper.readableDatabase
        fun countTable(table: String): Int {
            sqliteDb.query("SELECT COUNT(*) FROM `$table`").use { c ->
                return if (c.moveToFirst()) c.getInt(0) else 0
            }
        }

        val products = countTable(SyncTableRegistry.TABLE_PRODUCTS)
        val categories = countTable(SyncTableRegistry.TABLE_CATEGORIES)
        val customers = countTable(SyncTableRegistry.TABLE_CUSTOMERS)
        val suppliers = countTable(SyncTableRegistry.TABLE_SUPPLIERS)
        val sales = countTable(SyncTableRegistry.TABLE_SALES)
        val purchases = countTable(SyncTableRegistry.TABLE_PURCHASES)
        val returns = countTable(SyncTableRegistry.TABLE_RETURNS)
        val expenses = countTable(SyncTableRegistry.TABLE_EXPENSES)
        val incomes = countTable(SyncTableRegistry.TABLE_INCOMES)
        val orders = countTable(SyncTableRegistry.TABLE_ORDERS)
        val notes = countTable(SyncTableRegistry.TABLE_NOTES)
        val invCounts = countTable(SyncTableRegistry.TABLE_INVENTORY_COUNTS)
        val stockMoves = countTable(SyncTableRegistry.TABLE_STOCK_MOVEMENTS)
        val finTx = countTable(SyncTableRegistry.TABLE_FINANCIAL_TRANSACTIONS)
        val accounts = countTable(SyncTableRegistry.TABLE_ACCOUNTS)
        val users = countTable(SyncTableRegistry.TABLE_USERS)

        var hasNonZeroAccountBalance = false
        sqliteDb.query("SELECT balance FROM `${SyncTableRegistry.TABLE_ACCOUNTS}`").use { c ->
            while (c.moveToNext()) {
                if (abs(c.getDouble(0)) > 0.001) {
                    hasNonZeroAccountBalance = true
                    break
                }
            }
        }

        val totalRecords = products + categories + customers + suppliers + sales + purchases +
            returns + expenses + incomes + orders + notes + invCounts + stockMoves + finTx +
            (accounts - 1).coerceAtLeast(0) + (users - 1).coerceAtLeast(0)

        val hasData = totalRecords > 0 || hasNonZeroAccountBalance
        hasData to StoreDataSummary(
            productsCount = products,
            salesCount = sales,
            customersCount = customers,
            purchasesCount = purchases,
            totalRecords = totalRecords
        )
    }

    fun inspectCloudBusinessData(
        snapshotLines: List<SyncLogLine>,
        deltaSegments: List<SourcedSyncSegment>
    ): Pair<Boolean, StoreDataSummary> {
        val activeIdsByTable = mutableMapOf<String, MutableSet<String>>()
        fun process(line: SyncLogLine) {
            val set = activeIdsByTable.getOrPut(line.table) { mutableSetOf() }
            if (line.op == "DELETE") {
                set.remove(line.id)
            } else {
                set.add(line.id)
            }
        }
        snapshotLines.forEach(::process)
        deltaSegments.forEach { seg -> seg.lines.forEach(::process) }

        fun count(table: String): Int = activeIdsByTable[table]?.size ?: 0

        val products = count(SyncTableRegistry.TABLE_PRODUCTS)
        val categories = count(SyncTableRegistry.TABLE_CATEGORIES)
        val customers = count(SyncTableRegistry.TABLE_CUSTOMERS)
        val suppliers = count(SyncTableRegistry.TABLE_SUPPLIERS)
        val sales = count(SyncTableRegistry.TABLE_SALES)
        val purchases = count(SyncTableRegistry.TABLE_PURCHASES)
        val returns = count(SyncTableRegistry.TABLE_RETURNS)
        val expenses = count(SyncTableRegistry.TABLE_EXPENSES)
        val incomes = count(SyncTableRegistry.TABLE_INCOMES)
        val orders = count(SyncTableRegistry.TABLE_ORDERS)
        val notes = count(SyncTableRegistry.TABLE_NOTES)
        val invCounts = count(SyncTableRegistry.TABLE_INVENTORY_COUNTS)
        val stockMoves = count(SyncTableRegistry.TABLE_STOCK_MOVEMENTS)
        val finTx = count(SyncTableRegistry.TABLE_FINANCIAL_TRANSACTIONS)
        val accounts = count(SyncTableRegistry.TABLE_ACCOUNTS)
        val users = count(SyncTableRegistry.TABLE_USERS)

        val totalRecords = products + categories + customers + suppliers + sales + purchases +
            returns + expenses + incomes + orders + notes + invCounts + stockMoves + finTx +
            (accounts - 1).coerceAtLeast(0) + (users - 1).coerceAtLeast(0)

        val hasData = totalRecords > 0
        return hasData to StoreDataSummary(
            productsCount = products,
            salesCount = sales,
            customersCount = customers,
            purchasesCount = purchases,
            totalRecords = totalRecords
        )
    }

    // =========================================================================
    // 1. Read local row by (tableName, entityId) -> JSON payload (stripped of derived/sensitive fields)
    // =========================================================================

    suspend fun readRowForUpload(
        tableName: String,
        entityId: String
    ): JSONObject? = withContext(Dispatchers.IO) {
        readRowForUploadInTx(tableName, entityId)
    }

    private suspend fun readRowForUploadInTx(
        tableName: String,
        entityId: String
    ): JSONObject? {
        val spec = SyncTableRegistry.BY_TABLE_NAME[tableName] ?: return null
        val excluded = spec.excludedColumns
        val json: JSONObject? = when (tableName) {
            SyncTableRegistry.TABLE_CATEGORIES ->
                db.categoryDao().getCategoryById(entityId)?.let { EntityJsonCodec.encodeCategory(it, excluded) }
            SyncTableRegistry.TABLE_SUPPLIERS ->
                db.supplierDao().getSupplierById(entityId)?.let { EntityJsonCodec.encodeSupplier(it, excluded) }
            SyncTableRegistry.TABLE_PRODUCTS ->
                db.productDao().getProductById(entityId)?.let { EntityJsonCodec.encodeProduct(it, excluded) }
            SyncTableRegistry.TABLE_SERVICE_RECIPE_ITEMS ->
                db.serviceRecipeItemDao().getRecipeItemById(entityId)
                    ?.let { EntityJsonCodec.encodeServiceRecipeItem(it, excluded) }
            SyncTableRegistry.TABLE_CUSTOMERS ->
                db.customerDao().getCustomerById(entityId)?.let { EntityJsonCodec.encodeCustomer(it, excluded) }
            SyncTableRegistry.TABLE_ACCOUNTS ->
                db.accountDao().getAccountById(entityId)?.let { EntityJsonCodec.encodeAccount(it, excluded) }
            SyncTableRegistry.TABLE_USERS ->
                db.userDao().getUserById(entityId)?.let { FullSyncCodec.encodeUserForSync(it) }
            SyncTableRegistry.TABLE_STORE_SETTINGS ->
                db.storeSettingsDao().getSettings()?.let { EntityJsonCodec.encodeStoreSettings(it, excluded) }
            SyncTableRegistry.TABLE_NOTES ->
                db.noteDao().getNoteById(entityId)?.let { EntityJsonCodec.encodeNote(it, excluded) }
            SyncTableRegistry.TABLE_MEDIA_ASSETS ->
                db.mediaDao().getAssetById(entityId)?.let { EntityJsonCodec.encodeMediaAsset(it, excluded) }

            // Operational tables (20)
            SyncTableRegistry.TABLE_SALES ->
                db.saleDao().getSaleById(entityId)?.let { FullSyncCodec.encodeSale(it) }
            SyncTableRegistry.TABLE_SALE_ITEMS ->
                querySaleItemById(entityId)?.let { FullSyncCodec.encodeSaleItem(it) }
            SyncTableRegistry.TABLE_SALE_ITEM_MATERIALS ->
                querySaleItemMaterialById(entityId)?.let { FullSyncCodec.encodeSaleItemMaterial(it) }
            SyncTableRegistry.TABLE_PURCHASES ->
                db.purchaseDao().getPurchaseById(entityId)?.let { FullSyncCodec.encodePurchase(it) }
            SyncTableRegistry.TABLE_PURCHASE_ITEMS ->
                queryPurchaseItemById(entityId)?.let { FullSyncCodec.encodePurchaseItem(it) }
            SyncTableRegistry.TABLE_RETURNS ->
                db.returnDao().getReturnById(entityId)?.let { FullSyncCodec.encodeReturn(it) }
            SyncTableRegistry.TABLE_RETURN_ITEMS ->
                queryReturnItemById(entityId)?.let { FullSyncCodec.encodeReturnItem(it) }
            SyncTableRegistry.TABLE_STOCK_MOVEMENTS ->
                queryStockMovementById(entityId)?.let { FullSyncCodec.encodeStockMovement(it) }
            SyncTableRegistry.TABLE_FINANCIAL_TRANSACTIONS ->
                queryFinancialTransactionById(entityId)?.let { FullSyncCodec.encodeFinancialTransaction(it) }
            SyncTableRegistry.TABLE_CUSTOMER_LEDGER ->
                queryCustomerLedgerById(entityId)?.let { FullSyncCodec.encodeCustomerLedger(it) }
            SyncTableRegistry.TABLE_SUPPLIER_LEDGER ->
                querySupplierLedgerById(entityId)?.let { FullSyncCodec.encodeSupplierLedger(it) }
            SyncTableRegistry.TABLE_EXPENSES ->
                queryExpenseById(entityId)?.let { FullSyncCodec.encodeExpense(it) }
            SyncTableRegistry.TABLE_INCOMES ->
                queryIncomeById(entityId)?.let { FullSyncCodec.encodeIncome(it) }
            SyncTableRegistry.TABLE_ORDERS ->
                db.orderDao().getOrderById(entityId)?.let { FullSyncCodec.encodeOrder(it) }
            SyncTableRegistry.TABLE_ORDER_ITEMS ->
                queryOrderItemById(entityId)?.let { FullSyncCodec.encodeOrderItem(it) }
            SyncTableRegistry.TABLE_ORDER_ITEM_MATERIALS ->
                queryOrderItemMaterialById(entityId)?.let { FullSyncCodec.encodeOrderItemMaterial(it) }
            SyncTableRegistry.TABLE_ORDER_SHIPMENTS ->
                queryShipmentById(entityId)?.let { FullSyncCodec.encodeShipment(it) }
            SyncTableRegistry.TABLE_INVENTORY_COUNTS ->
                queryInventoryCountById(entityId)?.let { FullSyncCodec.encodeInventoryCount(it) }
            SyncTableRegistry.TABLE_INVENTORY_COUNT_ITEMS ->
                queryInventoryCountItemById(entityId)?.let { FullSyncCodec.encodeInventoryCountItem(it) }
            SyncTableRegistry.TABLE_AUDIT_LOGS ->
                queryAuditLogById(entityId)?.let { FullSyncCodec.encodeAuditLog(it) }
            SyncTableRegistry.TABLE_DAMAGED_STOCK_ENTRIES ->
                db.damagedStockDao().getEntryById(entityId)?.let { FullSyncCodec.encodeDamagedStockEntry(it) }

            // Events
            SyncTableRegistry.TABLE_SYNC_EVENTS ->
                db.syncDao().getEventById(entityId)?.let { FullSyncCodec.encodeSyncEvent(it) }

            else -> null
        }
        if (json != null) {
            FullSyncCodec.assertNoSensitiveKeys(json, tableName)
        }
        return json
    }

    // =========================================================================
    // 2. Export full database snapshot (JSON Lines) in FK order
    // =========================================================================

    suspend fun exportFullSnapshotLines(
        deviceId: String,
        hlc: String,
        onProgress: ((doneTables: Int, totalTables: Int, labelAr: String) -> Unit)? = null
    ): List<SyncLogLine> = withContext(Dispatchers.IO) {
        val lines = ArrayList<SyncLogLine>(1024)
        val allTables = SyncTableRegistry.ALL_TABLES
        val now = System.currentTimeMillis()

        allTables.forEachIndexed { idx, spec ->
            onProgress?.invoke(idx, allTables.size, spec.labelAr)
            val excluded = spec.excludedColumns
            when (spec.tableName) {
                SyncTableRegistry.TABLE_CATEGORIES ->
                    db.categoryDao().getAllCategories().first().forEach {
                        lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, it.deviceId ?: deviceId, it.updatedAt, EntityJsonCodec.encodeCategory(it, excluded)))
                    }
                SyncTableRegistry.TABLE_SUPPLIERS ->
                    db.supplierDao().getAllSuppliers().first().forEach {
                        lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, it.deviceId ?: deviceId, it.updatedAt, EntityJsonCodec.encodeSupplier(it, excluded)))
                    }
                SyncTableRegistry.TABLE_PRODUCTS ->
                    db.productDao().getAllProducts().first().forEach {
                        lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, it.deviceId ?: deviceId, it.updatedAt, EntityJsonCodec.encodeProduct(it, excluded)))
                    }
                SyncTableRegistry.TABLE_SERVICE_RECIPE_ITEMS ->
                    db.serviceRecipeItemDao().getAllRecipeItems().first().forEach {
                        lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, it.deviceId ?: deviceId, it.updatedAt, EntityJsonCodec.encodeServiceRecipeItem(it, excluded)))
                    }
                SyncTableRegistry.TABLE_CUSTOMERS ->
                    db.customerDao().getAllCustomersList().forEach {
                        lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, it.deviceId ?: deviceId, it.updatedAt, EntityJsonCodec.encodeCustomer(it, excluded)))
                    }
                SyncTableRegistry.TABLE_ACCOUNTS ->
                    db.accountDao().getAllAccounts().first().forEach {
                        lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, it.deviceId ?: deviceId, it.updatedAt, EntityJsonCodec.encodeAccount(it, excluded)))
                    }
                SyncTableRegistry.TABLE_USERS ->
                    db.userDao().getAllUsersList().forEach {
                        lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, it.deviceId ?: deviceId, it.updatedAt, FullSyncCodec.encodeUserForSync(it)))
                    }
                SyncTableRegistry.TABLE_STORE_SETTINGS ->
                    db.storeSettingsDao().getSettings()?.let {
                        lines.add(SyncLogLine(spec.tableName, it.id.toString(), "UPSERT", hlc, it.deviceId ?: deviceId, it.updatedAt, EntityJsonCodec.encodeStoreSettings(it, excluded)))
                    }
                SyncTableRegistry.TABLE_NOTES ->
                    db.noteDao().getAllNotesIncludingDeletedSync().forEach {
                        lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, it.deviceId ?: deviceId, it.updatedAt, EntityJsonCodec.encodeNote(it, excluded)))
                    }
                SyncTableRegistry.TABLE_MEDIA_ASSETS ->
                    db.mediaDao().getAllAssetsIncludingDeletedSync().forEach {
                        lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, it.deviceId ?: deviceId, it.updatedAt, EntityJsonCodec.encodeMediaAsset(it, excluded)))
                    }
                SyncTableRegistry.TABLE_SALES ->
                    db.saleDao().getAllSales().first().forEach {
                        val (oHlc, oDev) = loadOriginMetaForExport(SyncTableRegistry.TABLE_SALES, it.id, it.createdAt, deviceId)
                        lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, oDev, it.createdAt, FullSyncCodec.encodeSale(it), originHlc = oHlc))
                    }
                SyncTableRegistry.TABLE_SALE_ITEMS ->
                    db.saleDao().getAllSaleItemsSync().forEach {
                        lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, deviceId, now, FullSyncCodec.encodeSaleItem(it)))
                    }
                SyncTableRegistry.TABLE_SALE_ITEM_MATERIALS ->
                    db.saleItemMaterialDao().getAllMaterialsSync().forEach {
                        lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, deviceId, now, FullSyncCodec.encodeSaleItemMaterial(it)))
                    }
                SyncTableRegistry.TABLE_PURCHASES ->
                    db.purchaseDao().getAllPurchases().first().forEach {
                        lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, deviceId, it.createdAt, FullSyncCodec.encodePurchase(it)))
                    }
                SyncTableRegistry.TABLE_PURCHASE_ITEMS ->
                    db.purchaseDao().getAllPurchaseItemsSync().forEach {
                        lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, deviceId, now, FullSyncCodec.encodePurchaseItem(it)))
                    }
                SyncTableRegistry.TABLE_RETURNS ->
                    db.returnDao().getAllReturns().first().forEach {
                        val (oHlc, oDev) = loadOriginMetaForExport(SyncTableRegistry.TABLE_RETURNS, it.id, it.createdAt, deviceId)
                        lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, oDev, it.createdAt, FullSyncCodec.encodeReturn(it), originHlc = oHlc))
                    }
                SyncTableRegistry.TABLE_RETURN_ITEMS ->
                    db.returnDao().getAllReturnItemsSync().forEach {
                        lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, deviceId, now, FullSyncCodec.encodeReturnItem(it)))
                    }
                SyncTableRegistry.TABLE_STOCK_MOVEMENTS ->
                    db.stockMovementDao().getAllMovements().first().forEach {
                        lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, deviceId, it.date, FullSyncCodec.encodeStockMovement(it)))
                    }
                SyncTableRegistry.TABLE_FINANCIAL_TRANSACTIONS ->
                    db.accountDao().getAllTransactions().first().forEach {
                        if (isOrderDeliveryTxId(it.id)) {
                            val (oHlc, oDev) = loadOriginMetaForExport(SyncTableRegistry.TABLE_FINANCIAL_TRANSACTIONS, it.id, it.date, deviceId)
                            lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, oDev, it.date, FullSyncCodec.encodeFinancialTransaction(it), originHlc = oHlc))
                        } else {
                            lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, deviceId, it.date, FullSyncCodec.encodeFinancialTransaction(it)))
                        }
                    }
                SyncTableRegistry.TABLE_CUSTOMER_LEDGER ->
                    db.customerLedgerDao().getAllEntriesSync().forEach {
                        if (isOrderDeliveryLedgerId(it.id)) {
                            val (oHlc, oDev) = loadOriginMetaForExport(SyncTableRegistry.TABLE_CUSTOMER_LEDGER, it.id, it.date, deviceId)
                            lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, oDev, it.date, FullSyncCodec.encodeCustomerLedger(it), originHlc = oHlc))
                        } else {
                            lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, deviceId, it.date, FullSyncCodec.encodeCustomerLedger(it)))
                        }
                    }
                SyncTableRegistry.TABLE_SUPPLIER_LEDGER ->
                    db.supplierLedgerDao().getAllEntriesSync().forEach {
                        lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, deviceId, it.date, FullSyncCodec.encodeSupplierLedger(it)))
                    }
                SyncTableRegistry.TABLE_EXPENSES ->
                    db.expenseDao().getAllExpenses().first().forEach {
                        if (isOrderShipExpenseId(it.id)) {
                            val (oHlc, oDev) = loadOriginMetaForExport(SyncTableRegistry.TABLE_EXPENSES, it.id, it.date, deviceId)
                            lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, oDev, it.date, FullSyncCodec.encodeExpense(it), originHlc = oHlc))
                        } else {
                            lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, deviceId, it.date, FullSyncCodec.encodeExpense(it)))
                        }
                    }
                SyncTableRegistry.TABLE_INCOMES ->
                    db.incomeDao().getAllIncomes().first().forEach {
                        lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, deviceId, it.date, FullSyncCodec.encodeIncome(it)))
                    }
                SyncTableRegistry.TABLE_ORDERS ->
                    db.orderDao().getAllOrders().first().forEach {
                        lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, deviceId, it.createdAt, FullSyncCodec.encodeOrder(it)))
                    }
                SyncTableRegistry.TABLE_ORDER_ITEMS ->
                    db.orderDao().getAllOrderItemsSync().forEach {
                        lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, deviceId, now, FullSyncCodec.encodeOrderItem(it)))
                    }
                SyncTableRegistry.TABLE_ORDER_ITEM_MATERIALS ->
                    db.orderItemMaterialDao().getAllMaterialsSync().forEach {
                        lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, deviceId, now, FullSyncCodec.encodeOrderItemMaterial(it)))
                    }
                SyncTableRegistry.TABLE_ORDER_SHIPMENTS ->
                    db.shipmentDao().getAllShipmentsSync().forEach {
                        val (oHlc, oDev) = loadOriginMetaForExport(SyncTableRegistry.TABLE_ORDER_SHIPMENTS, it.id, it.updatedAt, deviceId)
                        lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, oDev, it.updatedAt, FullSyncCodec.encodeShipment(it), originHlc = oHlc))
                    }
                SyncTableRegistry.TABLE_INVENTORY_COUNTS ->
                    db.inventoryCountDao().getAllCounts().first().forEach {
                        lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, deviceId, it.date, FullSyncCodec.encodeInventoryCount(it)))
                    }
                SyncTableRegistry.TABLE_INVENTORY_COUNT_ITEMS ->
                    db.inventoryCountDao().getAllCountItemsSync().forEach {
                        lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, deviceId, now, FullSyncCodec.encodeInventoryCountItem(it)))
                    }
                SyncTableRegistry.TABLE_AUDIT_LOGS ->
                    db.auditLogDao().getAllLogs().first().take(MAX_SNAPSHOT_AUDIT_LOGS).forEach {
                        lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, deviceId, it.timestamp, FullSyncCodec.encodeAuditLog(it)))
                    }
                SyncTableRegistry.TABLE_DAMAGED_STOCK_ENTRIES ->
                    db.damagedStockDao().getAllEntriesSync().forEach {
                        lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, it.deviceId.ifBlank { deviceId }, it.createdAt, FullSyncCodec.encodeDamagedStockEntry(it)))
                    }
                SyncTableRegistry.TABLE_SYNC_EVENTS ->
                    db.syncDao().getAllEvents().forEach {
                        lines.add(SyncLogLine(spec.tableName, it.id, "EVENT", it.hlc.ifBlank { hlc }, it.deviceId ?: deviceId, it.createdAt, FullSyncCodec.encodeSyncEvent(it)))
                    }
            }
            yield()
        }

        // Include active master tombstones in snapshot
        db.syncDao().getAllTombstones().forEach { tomb ->
            lines.add(
                SyncLogLine(
                    table = tomb.entityType,
                    id = tomb.entityId,
                    op = "DELETE",
                    hlc = hlc,
                    deviceId = tomb.deviceId ?: deviceId,
                    updatedAt = tomb.deletedAt,
                    payload = null
                )
            )
        }
        onProgress?.invoke(allTables.size, allTables.size, "اكتمل تجهيز اللقطة")
        lines
    }

    // =========================================================================
    // 3. Apply incoming JSON Lines in chunks (500 records/transaction) without blocking Main Thread
    // =========================================================================

    suspend fun applyLinesChunked(
        lines: List<SyncLogLine>,
        isSnapshot: Boolean = false,
        sourceFileName: String? = null,
        chunkSize: Int = DEFAULT_CHUNK_SIZE,
        deviceIndexByDeviceId: Map<String, Int> = emptyMap(),
        onChunkProgress: ((appliedSoFar: Int, total: Int) -> Unit)? = null
    ): ApplyBatchResult = withContext(Dispatchers.IO) {
        if (lines.isEmpty()) return@withContext ApplyBatchResult()

        // If a segment filename is provided on an incremental segment, ensure every line matches it.
        val fileSourceDeviceId: String? = if (isSnapshot || sourceFileName == null) {
            null
        } else {
            DriveProtocolCodec.parseLogSegmentName(sourceFileName)?.deviceId
                ?.takeIf { it.isNotBlank() }
                ?: return@withContext ApplyBatchResult(appliedCount = 0, skippedCount = lines.size)
        }

        var totalApplied = 0
        var totalSkipped = 0
        var userInvalidated = false
        val affected = AffectedEntities()

        isApplyingRemote = true
        try {
            val chunks = lines.chunked(chunkSize.coerceAtLeast(1))
            for ((chunkIdx, chunk) in chunks.withIndex()) {
                db.withTransaction {
                    db.syncDao().setApplyingRemote(true)
                    try {
                        for (line in chunk) {
                            val outcome = applySingleLine(
                                line = line,
                                isSnapshot = isSnapshot,
                                fileSourceDeviceId = fileSourceDeviceId,
                                affected = affected,
                                deviceIndexByDeviceId = deviceIndexByDeviceId
                            )
                            if (outcome.applied) totalApplied++ else totalSkipped++
                            if (outcome.currentUserInvalidated) userInvalidated = true
                        }
                    } finally {
                        db.syncDao().setApplyingRemote(false)
                    }
                }
                onChunkProgress?.invoke(minOf((chunkIdx + 1) * chunkSize, lines.size), lines.size)
                yield()
            }
        } finally {
            isApplyingRemote = false
        }

        ApplyBatchResult(
            appliedCount = totalApplied,
            skippedCount = totalSkipped,
            affected = affected,
            currentUserInvalidated = userInvalidated
        )
    }

    /**
     * تطبيق سطور مقطع مزامنة واحد مع تشغيل خطوة ما بعد التطبيق (مثل إعادة حساب الأرصدة والمخزون
     * وتقديم مؤشر `applied_seq_`) داخل معاملة Room واحدة ذرية.
     * عند حدوث أي خطأ أو إغلاق مفاجئ للعملية قبل Commit، يُتراجع عن السطور والمؤشر والأرصدة معاً.
     */
    internal suspend fun applySegmentAtomically(
        lines: List<SyncLogLine>,
        isSnapshot: Boolean = false,
        sourceFileName: String? = null,
        deviceIndexByDeviceId: Map<String, Int> = emptyMap(),
        inTransactionAfterApply: suspend (ApplyBatchResult) -> Unit
    ): ApplyBatchResult = withContext(Dispatchers.IO) {
        val fileSourceDeviceId: String? = if (isSnapshot || sourceFileName == null) {
            null
        } else {
            DriveProtocolCodec.parseLogSegmentName(sourceFileName)?.deviceId
                ?.takeIf { it.isNotBlank() }
                ?: run {
                    val emptyRes = ApplyBatchResult(appliedCount = 0, skippedCount = lines.size)
                    db.withTransaction {
                        inTransactionAfterApply(emptyRes)
                    }
                    return@withContext emptyRes
                }
        }

        isApplyingRemote = true
        try {
            db.withTransaction {
                db.syncDao().setApplyingRemote(true)
                try {
                    var totalApplied = 0
                    var totalSkipped = 0
                    var userInvalidated = false
                    val affected = AffectedEntities()
                    for (line in lines) {
                        val outcome = applySingleLine(
                            line = line,
                            isSnapshot = isSnapshot,
                            fileSourceDeviceId = fileSourceDeviceId,
                            affected = affected,
                            deviceIndexByDeviceId = deviceIndexByDeviceId
                        )
                        if (outcome.applied) totalApplied++ else totalSkipped++
                        if (outcome.currentUserInvalidated) userInvalidated = true
                    }
                    val batchRes = ApplyBatchResult(
                        appliedCount = totalApplied,
                        skippedCount = totalSkipped,
                        affected = affected,
                        currentUserInvalidated = userInvalidated
                    )
                    inTransactionAfterApply(batchRes)
                    batchRes
                } finally {
                    db.syncDao().setApplyingRemote(false)
                }
            }
        } finally {
            isApplyingRemote = false
        }
    }

    /**
     * الاستبدال الذري الكامل للبيانات المحلية ببيانات السحابة عند الربط الأول (أو اختيار «استخدم بيانات السحابة»):
     * داخل معاملة Room واحدة:
     * 1) مسح بيانات المتجر المحلية (بما فيها المدير الافتراضي لتفادي أي تكرار في `admin_user`).
     * 2) تطبيق اللقطة والمقاطع اللاحقة.
     * 3) إعادة حساب الأرصدة والمخزون وتصفير الـ outbox وتسلسل المقاطع.
     * 4) لا يُسجّل خروجاً قسرياً — يضع `currentUserInvalidated = true` فقط إذا لم يعد المستخدم الحالي موجوداً أو نشطاً.
     */
    suspend fun replaceAllDataAtomicallyFromCloud(
        snapshotLines: List<SyncLogLine>,
        deltaSegments: List<SourcedSyncSegment>,
        deviceIndexByDeviceId: Map<String, Int> = emptyMap(),
        recomputeInTx: suspend () -> Unit
    ): ApplyBatchResult = withContext(Dispatchers.IO) {
        var totalApplied = 0
        var totalSkipped = 0
        val affected = AffectedEntities()
        var currentUserRemovedOrInactive = false

        isApplyingRemote = true
        try {
            db.withTransaction {
                db.syncDao().setApplyingRemote(true)
                try {
                    val sqliteDb = db.openHelper.writableDatabase
                    for (spec in SyncTableRegistry.ALL_TABLES.reversed()) {
                        sqliteDb.execSQL("DELETE FROM `${spec.tableName}`")
                    }
                    db.syncDao().deleteAllTombstones()
                    db.syncDao().deleteAllOutbox()
                    db.syncDao().deleteAllEvents()
                    db.syncDao().deleteAllConflicts()
                    db.syncDao().deleteStateByPrefix(ORIGIN_META_PREFIX)
                    db.syncDao().deleteStateByPrefix(RENUM_SALE_PREFIX)
                    db.syncDao().deleteStateByPrefix(RENUM_RET_REF_PREFIX)

                    for (line in snapshotLines) {
                        val outcome = applySingleLine(
                            line = line,
                            isSnapshot = true,
                            fileSourceDeviceId = null,
                            affected = affected,
                            deviceIndexByDeviceId = deviceIndexByDeviceId
                        )
                        if (outcome.applied) totalApplied++ else totalSkipped++
                    }
                    for (segment in deltaSegments) {
                        val segDeviceId = DriveProtocolCodec.parseLogSegmentName(segment.fileName)
                            ?.deviceId
                            ?.takeIf { it.isNotBlank() }
                        for (line in segment.lines) {
                            val outcome = applySingleLine(
                                line = line,
                                isSnapshot = false,
                                fileSourceDeviceId = segDeviceId,
                                affected = affected,
                                deviceIndexByDeviceId = deviceIndexByDeviceId
                            )
                            if (outcome.applied) totalApplied++ else totalSkipped++
                        }
                    }

                    recomputeInTx()
                    db.syncDao().deleteAllOutbox()

                    val activeId = currentUserIdProvider()
                    if (activeId != null) {
                        val currentStillActive = db.userDao().getUserById(activeId)?.isActive == true
                        currentUserRemovedOrInactive = !currentStillActive
                    }
                } finally {
                    db.syncDao().setApplyingRemote(false)
                }
            }
        } finally {
            isApplyingRemote = false
        }

        ApplyBatchResult(
            appliedCount = totalApplied,
            skippedCount = totalSkipped,
            affected = affected,
            currentUserInvalidated = currentUserRemovedOrInactive
        )
    }

    /**
     * إعادة المزامنة من لقطة سحابية (snapshot) مع الحفاظ الكامل على العمليات المحلية غير المرفوعة (`sync_outbox WHERE uploaded = 0`)
     * والبيانات المقابلة لها دون مسحها. تُستخدم بعد أخذ نسخة أمان محلية عند استمرار فجوة ملفات مفقودة.
     */
    suspend fun resyncFromSnapshotPreservingLocalOutbox(
        localDeviceId: String,
        snapshotLines: List<SyncLogLine>,
        deltaSegments: List<SourcedSyncSegment>,
        deviceIndexByDeviceId: Map<String, Int> = emptyMap(),
        recomputeInTx: suspend () -> Unit
    ): ApplyBatchResult = withContext(Dispatchers.IO) {
        var totalApplied = 0
        var totalSkipped = 0
        val affected = AffectedEntities()
        var currentUserRemovedOrInactive = false

        isApplyingRemote = true
        try {
            db.withTransaction {
                db.syncDao().setApplyingRemote(true)
                try {
                    val sqliteDb = db.openHelper.writableDatabase
                    // 1) Snapshot pending un-uploaded local outbox entries and their live payloads/tombstones
                    data class PendingOutboxRow(
                        val seq: Long,
                        val tableName: String,
                        val entityId: String,
                        val opType: String,
                        val createdAt: Long,
                        val actorUserId: String?
                    )
                    val pendingRows = ArrayList<PendingOutboxRow>()
                    sqliteDb.query(
                        "SELECT seq, tableName, entityId, opType, createdAt, actorUserId FROM sync_outbox WHERE uploaded = 0 ORDER BY seq ASC"
                    ).use { c ->
                        while (c.moveToNext()) {
                            pendingRows.add(
                                PendingOutboxRow(
                                    seq = c.getLong(0),
                                    tableName = c.getString(1),
                                    entityId = c.getString(2),
                                    opType = c.getString(3),
                                    createdAt = c.getLong(4),
                                    actorUserId = if (c.isNull(5)) null else c.getString(5)
                                )
                            )
                        }
                    }

                    val dedupLocal = LinkedHashMap<Pair<String, String>, PendingOutboxRow>()
                    for (row in pendingRows) {
                        dedupLocal[row.tableName to row.entityId] = row
                    }

                    val capturedLocalLines = ArrayList<SyncLogLine>(dedupLocal.size)
                    val localHlc = HybridLogicalClock(localDeviceId, { System.currentTimeMillis() })
                    for (row in dedupLocal.values) {
                        if (SyncTableRegistry.BY_TABLE_NAME[row.tableName] == null) continue
                        val hlcEnc = localHlc.tick().encode()
                        if (row.opType == "DELETE") {
                            val delTs = db.syncDao().getTombstone(row.tableName, row.entityId)?.deletedAt ?: row.createdAt
                            capturedLocalLines.add(
                                SyncLogLine(
                                    table = row.tableName,
                                    id = row.entityId,
                                    op = "DELETE",
                                    hlc = hlcEnc,
                                    deviceId = localDeviceId,
                                    updatedAt = delTs,
                                    payload = null,
                                    actorUserId = row.actorUserId
                                )
                            )
                        } else {
                            val payload = readRowForUploadInTx(row.tableName, row.entityId) ?: continue
                            val ts = payload.optLong("updatedAt", row.createdAt).takeIf { it > 0L } ?: row.createdAt
                            capturedLocalLines.add(
                                SyncLogLine(
                                    table = row.tableName,
                                    id = row.entityId,
                                    op = row.opType,
                                    hlc = hlcEnc,
                                    deviceId = localDeviceId,
                                    updatedAt = ts,
                                    payload = payload,
                                    actorUserId = row.actorUserId
                                )
                            )
                        }
                    }

                    // 2) Wipe synced business tables & sync metadata (KEEP sync_outbox, sync_conflicts, and local sequence/reservation keys!)
                    for (spec in SyncTableRegistry.ALL_TABLES.reversed()) {
                        sqliteDb.execSQL("DELETE FROM `${spec.tableName}`")
                    }
                    db.syncDao().deleteAllTombstones()
                    db.syncDao().deleteAllEvents()
                    db.syncDao().deleteStateByPrefix(ORIGIN_META_PREFIX)
                    db.syncDao().deleteStateByPrefix(RENUM_SALE_PREFIX)
                    db.syncDao().deleteStateByPrefix(RENUM_RET_REF_PREFIX)

                    // 3) Apply snapshot lines
                    for (line in snapshotLines) {
                        val outcome = applySingleLine(
                            line = line,
                            isSnapshot = true,
                            fileSourceDeviceId = null,
                            affected = affected,
                            deviceIndexByDeviceId = deviceIndexByDeviceId
                        )
                        if (outcome.applied) totalApplied++ else totalSkipped++
                    }

                    // 4) Apply valid post-snapshot delta segments
                    for (segment in deltaSegments) {
                        val segDeviceId = DriveProtocolCodec.parseLogSegmentName(segment.fileName)
                            ?.deviceId
                            ?.takeIf { it.isNotBlank() }
                        for (line in segment.lines) {
                            val outcome = applySingleLine(
                                line = line,
                                isSnapshot = false,
                                fileSourceDeviceId = segDeviceId,
                                affected = affected,
                                deviceIndexByDeviceId = deviceIndexByDeviceId
                            )
                            if (outcome.applied) totalApplied++ else totalSkipped++
                        }
                    }

                    // 5) Re-apply preserved local un-uploaded edits/deletes on top
                    for (localLine in capturedLocalLines) {
                        val outcome = applySingleLine(
                            line = localLine,
                            isSnapshot = false,
                            fileSourceDeviceId = localDeviceId,
                            affected = affected,
                            deviceIndexByDeviceId = deviceIndexByDeviceId
                        )
                        if (outcome.applied) totalApplied++ else totalSkipped++
                    }

                    // 6) Recompute all balances & stock atomically
                    recomputeInTx()

                    val activeId = currentUserIdProvider()
                    if (activeId != null) {
                        val currentStillActive = db.userDao().getUserById(activeId)?.isActive == true
                        currentUserRemovedOrInactive = !currentStillActive
                    }
                } finally {
                    db.syncDao().setApplyingRemote(false)
                }
            }
        } finally {
            isApplyingRemote = false
        }

        ApplyBatchResult(
            appliedCount = totalApplied,
            skippedCount = totalSkipped,
            affected = affected,
            currentUserInvalidated = currentUserRemovedOrInactive
        )
    }

    private data class SingleLineOutcome(
        val applied: Boolean,
        val currentUserInvalidated: Boolean = false
    )

    private suspend fun applySingleLine(
        line: SyncLogLine,
        isSnapshot: Boolean,
        fileSourceDeviceId: String?,
        affected: AffectedEntities,
        deviceIndexByDeviceId: Map<String, Int>
    ): SingleLineOutcome {
        val spec = SyncTableRegistry.BY_TABLE_NAME[line.table] ?: return SingleLineOutcome(false)
        val excluded = spec.excludedColumns

        // Segment integrity check: if a segment filename was provided, reject lines whose deviceId disagrees with it.
        if (!isSnapshot && fileSourceDeviceId != null) {
            if (line.deviceId.isBlank() || line.deviceId != fileSourceDeviceId) {
                return SingleLineOutcome(false)
            }
        }

        // Logical delete (master tables)
        if (line.op == "DELETE") {
            return applyMasterDelete(line, affected)
        }

        val payload = line.payload ?: return SingleLineOutcome(false)

        return when (line.table) {
            // --- 9 Master Tables (LWW via updatedAt / HLC + Tombstone Enforcement) ---
            SyncTableRegistry.TABLE_CATEGORIES -> {
                val existing = db.categoryDao().getCategoryById(line.id)
                if (!shouldApplyMaster(line.table, line.id, existing?.updatedAt, existing?.deviceId, line, isSnapshot)) {
                    return SingleLineOutcome(false)
                }
                val decoded = EntityJsonCodec.decodeCategory(payload, existing, excluded)
                    .copy(updatedAt = maxOf(line.updatedAt, payload.optLong("updatedAt", 0L)), deviceId = line.deviceId)
                db.categoryDao().insertCategory(decoded)
                db.syncDao().deleteTombstonesByIds(line.table, listOf(line.id))
                SingleLineOutcome(true)
            }

            SyncTableRegistry.TABLE_SUPPLIERS -> {
                val existing = db.supplierDao().getSupplierById(line.id)
                if (!shouldApplyMaster(line.table, line.id, existing?.updatedAt, existing?.deviceId, line, isSnapshot)) {
                    return SingleLineOutcome(false)
                }
                val decoded = EntityJsonCodec.decodeSupplier(payload, existing, excluded)
                    .copy(updatedAt = maxOf(line.updatedAt, payload.optLong("updatedAt", 0L)), deviceId = line.deviceId)
                db.supplierDao().insertSupplier(decoded)
                db.syncDao().deleteTombstonesByIds(line.table, listOf(line.id))
                affected.supplierIds.add(decoded.id)
                SingleLineOutcome(true)
            }

            SyncTableRegistry.TABLE_PRODUCTS -> {
                val existing = db.productDao().getProductById(line.id)
                if (!shouldApplyMaster(line.table, line.id, existing?.updatedAt, existing?.deviceId, line, isSnapshot)) {
                    return SingleLineOutcome(false)
                }
                val decoded = EntityJsonCodec.decodeProduct(payload, existing, excluded)
                    .copy(updatedAt = maxOf(line.updatedAt, payload.optLong("updatedAt", 0L)), deviceId = line.deviceId)
                db.productDao().insertProduct(decoded)
                db.syncDao().deleteTombstonesByIds(line.table, listOf(line.id))
                affected.productIds.add(decoded.id)
                SingleLineOutcome(true)
            }

            SyncTableRegistry.TABLE_SERVICE_RECIPE_ITEMS -> {
                val existing = db.serviceRecipeItemDao().getRecipeItemById(line.id)
                if (!shouldApplyMaster(line.table, line.id, existing?.updatedAt, existing?.deviceId, line, isSnapshot)) {
                    return SingleLineOutcome(false)
                }
                val decoded = EntityJsonCodec.decodeServiceRecipeItem(payload, existing, excluded)
                    .copy(updatedAt = maxOf(line.updatedAt, payload.optLong("updatedAt", 0L)), deviceId = line.deviceId)
                db.serviceRecipeItemDao().insertRecipeItems(listOf(decoded))
                db.syncDao().deleteTombstonesByIds(line.table, listOf(line.id))
                SingleLineOutcome(true)
            }

            SyncTableRegistry.TABLE_CUSTOMERS -> {
                val existing = db.customerDao().getCustomerById(line.id)
                if (!shouldApplyMaster(line.table, line.id, existing?.updatedAt, existing?.deviceId, line, isSnapshot)) {
                    return SingleLineOutcome(false)
                }
                val defaultCountryCode = db.storeSettingsDao().getSettings()?.defaultCountryCode
                    ?: com.example.util.PhoneNumberFormatter.DEFAULT_COUNTRY_CODE
                val rawDecoded = EntityJsonCodec.decodeCustomer(payload, existing, excluded)
                val computedNorm = com.example.util.PhoneNumberFormatter.normalizeForMatching(
                    rawPhone = rawDecoded.phone,
                    rawWhatsapp = rawDecoded.whatsapp,
                    defaultCountryCode = defaultCountryCode
                )
                val decoded = rawDecoded.copy(
                    phoneNormalized = computedNorm,
                    updatedAt = maxOf(line.updatedAt, payload.optLong("updatedAt", 0L)),
                    deviceId = line.deviceId
                )
                db.customerDao().insertCustomer(decoded)
                db.syncDao().deleteTombstonesByIds(line.table, listOf(line.id))
                affected.customerIds.add(decoded.id)
                SingleLineOutcome(true)
            }

            SyncTableRegistry.TABLE_ACCOUNTS -> {
                val existing = db.accountDao().getAccountById(line.id)
                if (!shouldApplyMaster(line.table, line.id, existing?.updatedAt, existing?.deviceId, line, isSnapshot)) {
                    return SingleLineOutcome(false)
                }
                val decoded = EntityJsonCodec.decodeAccount(payload, existing, excluded)
                    .copy(updatedAt = maxOf(line.updatedAt, payload.optLong("updatedAt", 0L)), deviceId = line.deviceId)
                db.accountDao().insertAccount(decoded)
                db.syncDao().deleteTombstonesByIds(line.table, listOf(line.id))
                affected.accountIds.add(decoded.id)
                SingleLineOutcome(true)
            }

            SyncTableRegistry.TABLE_USERS -> {
                val existing = db.userDao().getUserById(line.id)
                if (!shouldApplyMaster(line.table, line.id, existing?.updatedAt, existing?.deviceId, line, isSnapshot)) {
                    return SingleLineOutcome(false)
                }
                val decoded = EntityJsonCodec.decodeUserForEncryptedSync(
                    obj = payload,
                    existing = existing,
                    overrideDeviceId = line.deviceId
                )
                var finalUser = decoded.copy(
                    updatedAt = maxOf(line.updatedAt, payload.optLong("updatedAt", 0L)),
                    deviceId = line.deviceId
                )

                val allUsers = db.userDao().getAllUsersList()

                // Last active ADMIN protection: refuse remote demotion or deactivation of the sole active admin
                if (existing != null && existing.role == UserRole.ADMIN.name && existing.isActive) {
                    if (finalUser.role != UserRole.ADMIN.name || !finalUser.isActive) {
                        val otherActiveAdmins = allUsers.count {
                            it.id != existing.id && it.role == UserRole.ADMIN.name && it.isActive
                        }
                        if (otherActiveAdmins == 0) {
                            finalUser = finalUser.copy(
                                role = UserRole.ADMIN.name,
                                permissions = Permissions.getAllPermissions().joinToString(","),
                                isActive = true
                            )
                            recordLastAdminProtectionConflict(
                                adminUser = existing,
                                actionDesc = "تعديل أو تعطيل آخر مدير نشط عن بُعد"
                            )
                            syncLogStore?.append(
                                SyncTableRegistry.TABLE_USERS,
                                "LAST_ADMIN_PROTECTED",
                                "تم منع تخفيض أو تعطيل آخر مدير نشط (${existing.id})"
                            )
                            Log.w("SyncLocalApplier", "Blocked remote demotion/deactivation of sole active admin ${existing.id}")
                        }
                    }
                }

                // Normalized username collision resolution across distinct IDs:
                // Older record by (updatedAt, deviceId, id) keeps original normalized username;
                // newer record gets deterministic suffix (_2, _3, ...) without deleting either account.
                val normalizedTarget = AuthManager.normalizeUsername(finalUser.username)
                if (normalizedTarget.isNotEmpty()) {
                    val colliding = allUsers.firstOrNull {
                        it.id != finalUser.id && AuthManager.normalizeUsername(it.username) == normalizedTarget
                    }
                    if (colliding != null) {
                        val usedNames = allUsers
                            .map { AuthManager.normalizeUsername(it.username) }
                            .filter { it.isNotEmpty() }
                            .toMutableSet()
                        val incomingWinsOriginal = isOlderOrTieWinner(
                            aUpdatedAt = finalUser.updatedAt,
                            aDeviceId = finalUser.deviceId,
                            aId = finalUser.id,
                            bUpdatedAt = colliding.updatedAt,
                            bDeviceId = colliding.deviceId,
                            bId = colliding.id
                        )
                        if (incomingWinsOriginal) {
                            usedNames.add(normalizedTarget)
                            val renamedExisting = nextAvailableUsername(normalizedTarget, usedNames)
                            usedNames.add(renamedExisting)
                            db.userDao().insertUser(colliding.copy(username = renamedExisting))
                            recordDuplicateUsernameConflict(
                                userId = colliding.id,
                                originalUsername = colliding.username,
                                renamedUsername = renamedExisting
                            )
                            syncLogStore?.append(
                                SyncTableRegistry.TABLE_USERS,
                                "USERNAME_COLLISION_RESOLVED",
                                "إعادة تسمية ${colliding.id} من ${colliding.username} إلى $renamedExisting"
                            )
                            finalUser = finalUser.copy(username = normalizedTarget)
                        } else {
                            val renamedIncoming = nextAvailableUsername(normalizedTarget, usedNames)
                            recordDuplicateUsernameConflict(
                                userId = finalUser.id,
                                originalUsername = finalUser.username.trim(),
                                renamedUsername = renamedIncoming
                            )
                            syncLogStore?.append(
                                SyncTableRegistry.TABLE_USERS,
                                "USERNAME_COLLISION_RESOLVED",
                                "إعادة تسمية ${finalUser.id} من ${finalUser.username.trim()} إلى $renamedIncoming"
                            )
                            finalUser = finalUser.copy(username = renamedIncoming)
                        }
                    } else {
                        finalUser = finalUser.copy(username = normalizedTarget)
                    }
                }

                db.userDao().insertUser(finalUser)
                db.syncDao().deleteTombstonesByIds(line.table, listOf(line.id))
                val activeId = currentUserIdProvider()
                val invalidated = activeId != null && activeId == finalUser.id && !finalUser.isActive
                SingleLineOutcome(true, invalidated)
            }

            SyncTableRegistry.TABLE_STORE_SETTINGS -> {
                val existing = db.storeSettingsDao().getSettings()
                if (!shouldApplyMaster(line.table, line.id, existing?.updatedAt, existing?.deviceId, line, isSnapshot)) {
                    return SingleLineOutcome(false)
                }
                val decoded = EntityJsonCodec.decodeStoreSettings(payload, existing, excluded)
                    .copy(updatedAt = maxOf(line.updatedAt, payload.optLong("updatedAt", 0L)), deviceId = line.deviceId)
                val sanitizedRes = StoreSettingsValidator.sanitizeForRestoreOrSync(decoded)
                if (sanitizedRes.adjustments.isNotEmpty()) {
                    val details = sanitizedRes.adjustments.joinToString(" | ")
                    Log.w("SyncLocalApplier", "Sanitized store_settings from sync: $details")
                    syncLogStore?.append(
                        SyncTableRegistry.TABLE_STORE_SETTINGS,
                        "SANITIZE_SETTINGS",
                        details
                    )
                }
                val finalSettings = sanitizedRes.sanitized
                db.storeSettingsDao().updateSettings(finalSettings)
                if (existing == null || existing.defaultCountryCode.trim() != finalSettings.defaultCountryCode.trim()) {
                    recomputeAllCustomerPhoneNormalizedLocal(finalSettings.defaultCountryCode)
                }
                SingleLineOutcome(true)
            }

            SyncTableRegistry.TABLE_NOTES -> {
                val existing = db.noteDao().getNoteById(line.id)
                if (!shouldApplyMaster(line.table, line.id, existing?.updatedAt, existing?.deviceId, line, isSnapshot)) {
                    return SingleLineOutcome(false)
                }
                val decoded = EntityJsonCodec.decodeNote(payload, existing, excluded)
                    .copy(updatedAt = maxOf(line.updatedAt, payload.optLong("updatedAt", 0L)), deviceId = line.deviceId)
                db.noteDao().upsertNote(decoded)
                db.syncDao().deleteTombstonesByIds(line.table, listOf(line.id))
                SingleLineOutcome(true)
            }

            SyncTableRegistry.TABLE_MEDIA_ASSETS -> {
                val existing = db.mediaDao().getAssetById(line.id)
                if (!shouldApplyMaster(line.table, line.id, existing?.updatedAt, existing?.deviceId, line, isSnapshot)) {
                    return SingleLineOutcome(false)
                }
                val decoded = EntityJsonCodec.decodeMediaAsset(payload, existing, excluded)
                    .copy(updatedAt = maxOf(line.updatedAt, payload.optLong("updatedAt", 0L)), deviceId = line.deviceId)
                db.mediaDao().upsertAsset(decoded)
                db.syncDao().deleteTombstonesByIds(line.table, listOf(line.id))
                // Deterministic product image limit reconciliation (max 3 live images per product)
                if (decoded.ownerType == com.example.data.model.MediaOwnerType.PRODUCT.name && !decoded.deleted) {
                    reconcileProductMediaLimit(decoded.ownerId)
                }
                // Record missing local state placeholders so MediaSyncWorker downloads thumbs lazily
                if (!decoded.deleted) {
                    val now = System.currentTimeMillis()
                    if (decoded.contentHash.isNotBlank() && db.mediaDao().getLocalState(decoded.contentHash) == null) {
                        db.mediaDao().upsertLocalState(
                            com.example.data.model.MediaLocalStateEntity(
                                hash = decoded.contentHash,
                                hasFull = false,
                                hasThumb = false,
                                uploadedFull = true, // already exists remotely!
                                uploadedThumb = false,
                                lastAccess = now,
                                sizeBytes = decoded.sizeBytes
                            )
                        )
                    }
                    if (decoded.thumbHash.isNotBlank() && db.mediaDao().getLocalState(decoded.thumbHash) == null) {
                        db.mediaDao().upsertLocalState(
                            com.example.data.model.MediaLocalStateEntity(
                                hash = decoded.thumbHash,
                                hasFull = false,
                                hasThumb = false,
                                uploadedFull = false,
                                uploadedThumb = true, // already exists remotely!
                                lastAccess = now,
                                sizeBytes = 0L
                            )
                        )
                    }
                }
                SingleLineOutcome(true)
            }

            // --- 20 Operational Append-Only Tables (Idempotent + Explicit Unique-Index Conflict Resolution) ---
            SyncTableRegistry.TABLE_SALES -> {
                applySaleWithUniqueConflictCheck(line, payload, affected, deviceIndexByDeviceId)
            }

            SyncTableRegistry.TABLE_SALE_ITEMS -> {
                if (querySaleItemById(line.id) != null) return SingleLineOutcome(false)
                val decoded = FullSyncCodec.decodeSaleItem(payload)
                db.saleDao().insertSaleItems(listOf(decoded))
                affected.saleIds.add(decoded.saleId)
                affected.productIds.add(decoded.productId)
                SingleLineOutcome(true)
            }

            SyncTableRegistry.TABLE_SALE_ITEM_MATERIALS -> {
                if (querySaleItemMaterialById(line.id) != null) return SingleLineOutcome(false)
                val decoded = FullSyncCodec.decodeSaleItemMaterial(payload)
                db.saleItemMaterialDao().insertMaterials(listOf(decoded))
                affected.productIds.add(decoded.materialId)
                SingleLineOutcome(true)
            }

            SyncTableRegistry.TABLE_PURCHASES -> {
                if (db.purchaseDao().getPurchaseById(line.id) != null) return SingleLineOutcome(false)
                val decoded = FullSyncCodec.decodePurchase(payload)
                db.purchaseDao().insertPurchase(decoded)
                affected.purchaseIds.add(decoded.id)
                decoded.supplierId?.let { affected.supplierIds.add(it) }
                decoded.accountId?.let { affected.accountIds.add(it) }
                SingleLineOutcome(true)
            }

            SyncTableRegistry.TABLE_PURCHASE_ITEMS -> {
                if (queryPurchaseItemById(line.id) != null) return SingleLineOutcome(false)
                val decoded = FullSyncCodec.decodePurchaseItem(payload)
                db.purchaseDao().insertPurchaseItems(listOf(decoded))
                affected.productIds.add(decoded.productId)
                SingleLineOutcome(true)
            }

            SyncTableRegistry.TABLE_RETURNS -> {
                applyReturnWithUniqueConflictCheck(line, payload, affected, deviceIndexByDeviceId)
            }

            SyncTableRegistry.TABLE_RETURN_ITEMS -> {
                if (queryReturnItemById(line.id) != null) return SingleLineOutcome(false)
                val decoded = FullSyncCodec.decodeReturnItem(payload)
                db.returnDao().insertReturnItems(listOf(decoded))
                affected.productIds.add(decoded.productId)
                db.returnDao().getReturnById(decoded.returnId)?.originalInvoiceId?.let { affected.saleIds.add(it) }
                SingleLineOutcome(true)
            }

            SyncTableRegistry.TABLE_STOCK_MOVEMENTS -> {
                if (queryStockMovementById(line.id) != null) return SingleLineOutcome(false)
                val raw = FullSyncCodec.decodeStockMovement(payload)
                val decoded = raw.copy(
                    referenceNumber = rewriteRenumberedRef(raw.referenceId, raw.referenceNumber)
                )
                db.stockMovementDao().insertMovement(decoded)
                affected.productIds.add(decoded.productId)
                SingleLineOutcome(true)
            }

            SyncTableRegistry.TABLE_FINANCIAL_TRANSACTIONS -> {
                val existing = queryFinancialTransactionById(line.id)
                val isOrderDeliveryTx = isOrderDeliveryTxId(line.id)
                val raw = FullSyncCodec.decodeFinancialTransaction(payload)
                val incomingMeta = if (isOrderDeliveryTx) resolveIncomingOriginMeta(line, raw.date) else null
                if (existing != null) {
                    if (!isOrderDeliveryTx || incomingMeta == null) return SingleLineOutcome(false)
                    val existingMeta = resolveLocalOriginMeta(
                        SyncTableRegistry.TABLE_FINANCIAL_TRANSACTIONS,
                        existing.id,
                        existing.date
                    )
                    val cmp = compareOrigin(incomingMeta, raw.id, existingMeta, existing.id)
                    if (incomingMeta.deviceId == existingMeta.deviceId || cmp >= 0) {
                        return SingleLineOutcome(false)
                    }
                    val resolvedPaymentMethod = raw.paymentMethod.ifBlank {
                        when (raw.type) {
                            TransactionType.SALE_PAYMENT.name -> {
                                val saleMethod = raw.referenceId?.let { db.saleDao().getSaleById(it)?.paymentMethod }.orEmpty()
                                com.example.util.SplitPaymentCalculator.resolveTransactionPaymentMethod("", raw.notes, saleMethod)
                            }
                            else -> ""
                        }
                    }
                    val decoded = raw.copy(
                        paymentMethod = resolvedPaymentMethod,
                        referenceNumber = rewriteRenumberedRef(raw.referenceId, raw.referenceNumber)
                    )
                    db.accountDao().insertTransaction(decoded)
                    recordOriginMeta(SyncTableRegistry.TABLE_FINANCIAL_TRANSACTIONS, decoded.id, incomingMeta)
                    affected.accountIds.add(existing.accountId)
                    affected.accountIds.add(decoded.accountId)
                    existing.targetAccountId?.let { affected.accountIds.add(it) }
                    decoded.targetAccountId?.let { affected.accountIds.add(it) }
                    return SingleLineOutcome(true)
                }
                val resolvedPaymentMethod = raw.paymentMethod.ifBlank {
                    when (raw.type) {
                        TransactionType.SALE_PAYMENT.name -> {
                            val saleMethod = raw.referenceId?.let { db.saleDao().getSaleById(it)?.paymentMethod }.orEmpty()
                            com.example.util.SplitPaymentCalculator.resolveTransactionPaymentMethod("", raw.notes, saleMethod)
                        }
                        TransactionType.PURCHASE_PAYMENT.name -> {
                            val poMethod = raw.referenceId?.let { db.purchaseDao().getPurchaseById(it)?.paymentMethod }.orEmpty()
                            com.example.util.SplitPaymentCalculator.cleanSingleMethodLabel(poMethod, "نقدي")
                        }
                        else -> ""
                    }
                }
                val decoded = raw.copy(
                    paymentMethod = resolvedPaymentMethod,
                    referenceNumber = rewriteRenumberedRef(raw.referenceId, raw.referenceNumber)
                )
                db.accountDao().insertTransaction(decoded)
                if (incomingMeta != null) {
                    recordOriginMeta(SyncTableRegistry.TABLE_FINANCIAL_TRANSACTIONS, decoded.id, incomingMeta)
                }
                affected.accountIds.add(decoded.accountId)
                decoded.targetAccountId?.let { affected.accountIds.add(it) }
                if (isOrderDepositRefundTxId(line.id)) {
                    val ordId = decoded.referenceId?.takeIf { it.isNotBlank() }
                        ?: line.id.removePrefix("tx_ord_dep_ref_").takeIf { it.isNotBlank() }
                    ordId?.let { affected.orderIds.add(it) }
                } else if (line.id.startsWith("tx_ord_del_rev_corr_")) {
                    line.id.removePrefix("tx_ord_del_rev_corr_").takeIf { it.isNotBlank() }?.let { affected.orderIds.add(it) }
                } else if (line.id.startsWith("tx_ord_del_rev_")) {
                    line.id.removePrefix("tx_ord_del_rev_").takeIf { it.isNotBlank() }?.let { affected.orderIds.add(it) }
                } else if (line.id.startsWith("tx_ord_del_")) {
                    line.id.removePrefix("tx_ord_del_").takeIf { it.isNotBlank() }?.let { affected.orderIds.add(it) }
                } else if (line.id.startsWith("tx_ord_ship_rev_corr_")) {
                    line.id.removePrefix("tx_ord_ship_rev_corr_").takeIf { it.isNotBlank() }?.let { affected.orderIds.add(it) }
                } else if (line.id.startsWith("tx_ord_ship_rev_")) {
                    line.id.removePrefix("tx_ord_ship_rev_").takeIf { it.isNotBlank() }?.let { affected.orderIds.add(it) }
                } else if (line.id.startsWith("tx_ord_ship_")) {
                    line.id.removePrefix("tx_ord_ship_").takeIf { it.isNotBlank() }?.let { affected.orderIds.add(it) }
                }
                SingleLineOutcome(true)
            }

            SyncTableRegistry.TABLE_CUSTOMER_LEDGER -> {
                val existing = queryCustomerLedgerById(line.id)
                val isOrderDeliveryLedger = isOrderDeliveryLedgerId(line.id)
                val raw = FullSyncCodec.decodeCustomerLedger(payload)
                val incomingMeta = if (isOrderDeliveryLedger) resolveIncomingOriginMeta(line, raw.date) else null
                val linkedSale = if (isOrderDeliveryLedger) raw.refId?.let { db.saleDao().getSaleById(it) } else null
                val decoded = raw.copy(
                    refNumber = linkedSale?.let { "INV-${it.invoiceNumber}" } ?: rewriteRenumberedRef(raw.refId, raw.refNumber)
                )
                if (existing != null) {
                    if (isOrderDeliveryLedger && incomingMeta != null) {
                        val existingMeta = resolveLocalOriginMeta(
                            SyncTableRegistry.TABLE_CUSTOMER_LEDGER,
                            existing.id,
                            existing.date
                        )
                        val cmp = compareOrigin(incomingMeta, raw.id, existingMeta, existing.id)
                        if (incomingMeta.deviceId != existingMeta.deviceId && cmp < 0) {
                            db.customerLedgerDao().insertEntry(decoded)
                            recordOriginMeta(SyncTableRegistry.TABLE_CUSTOMER_LEDGER, decoded.id, incomingMeta)
                            affected.customerIds.add(existing.customerId)
                            affected.customerIds.add(decoded.customerId)
                            decoded.refId?.let { affected.saleIds.add(it) }
                            return SingleLineOutcome(true)
                        }
                        if (incomingMeta.deviceId != existingMeta.deviceId && cmp >= 0 && !isSnapshot) {
                            val amountsMatch = kotlin.math.abs(decoded.debit - existing.debit) < 0.005 &&
                                kotlin.math.abs(decoded.credit - existing.credit) < 0.005 &&
                                decoded.refId == existing.refId
                            if (!amountsMatch || decoded.customerId == existing.customerId) {
                                return SingleLineOutcome(false)
                            }
                            db.customerLedgerDao().insertEntry(existing.copy(customerId = decoded.customerId))
                            affected.customerIds.add(existing.customerId)
                            affected.customerIds.add(decoded.customerId)
                            decoded.refId?.let { affected.saleIds.add(it) }
                            return SingleLineOutcome(true)
                        }
                    }
                    val fieldsDiffer =
                        decoded.customerId != existing.customerId ||
                            decoded.type != existing.type ||
                            decoded.refId != existing.refId ||
                            decoded.refNumber != existing.refNumber ||
                            kotlin.math.abs(decoded.debit - existing.debit) > 0.005 ||
                            kotlin.math.abs(decoded.credit - existing.credit) > 0.005 ||
                            decoded.notes != existing.notes
                    if (!fieldsDiffer) return SingleLineOutcome(false)
                    val allowUpdate = isSnapshot ||
                        decoded.date >= existing.date ||
                        decoded.customerId != existing.customerId ||
                        decoded.refNumber != existing.refNumber ||
                        decoded.notes != existing.notes
                    if (!allowUpdate) return SingleLineOutcome(false)
                    db.customerLedgerDao().insertEntry(decoded)
                    if (incomingMeta != null && (isSnapshot || existing.customerId == decoded.customerId)) {
                        recordOriginMeta(SyncTableRegistry.TABLE_CUSTOMER_LEDGER, decoded.id, incomingMeta)
                    }
                    affected.customerIds.add(existing.customerId)
                    affected.customerIds.add(decoded.customerId)
                    decoded.refId?.let { affected.saleIds.add(it) }
                    return SingleLineOutcome(true)
                }
                db.customerLedgerDao().insertEntry(decoded)
                if (incomingMeta != null) {
                    recordOriginMeta(SyncTableRegistry.TABLE_CUSTOMER_LEDGER, decoded.id, incomingMeta)
                }
                affected.customerIds.add(decoded.customerId)
                decoded.refId?.let { affected.saleIds.add(it) }
                if (isOrderDepositCreditLedgerId(line.id)) {
                    val ordId = decoded.refId?.takeIf { it.isNotBlank() }
                        ?: line.id.removePrefix("cl_ord_dep_cr_").takeIf { it.isNotBlank() }
                    ordId?.let { affected.orderIds.add(it) }
                } else if (line.id.startsWith("cl_ord_del_rev_corr_")) {
                    line.id.removePrefix("cl_ord_del_rev_corr_").takeIf { it.isNotBlank() }?.let { affected.orderIds.add(it) }
                } else if (line.id.startsWith("cl_ord_del_rev_")) {
                    line.id.removePrefix("cl_ord_del_rev_").takeIf { it.isNotBlank() }?.let { affected.orderIds.add(it) }
                } else if (line.id.startsWith("cl_ord_del_")) {
                    line.id.removePrefix("cl_ord_del_").takeIf { it.isNotBlank() }?.let { affected.orderIds.add(it) }
                }
                SingleLineOutcome(true)
            }

            SyncTableRegistry.TABLE_SUPPLIER_LEDGER -> {
                if (querySupplierLedgerById(line.id) != null) return SingleLineOutcome(false)
                val raw = FullSyncCodec.decodeSupplierLedger(payload)
                val decoded = raw.copy(
                    refNumber = rewriteRenumberedRef(raw.refId, raw.refNumber)
                )
                db.supplierLedgerDao().insertEntry(decoded)
                affected.supplierIds.add(decoded.supplierId)
                decoded.refId?.let { affected.purchaseIds.add(it) }
                SingleLineOutcome(true)
            }

            SyncTableRegistry.TABLE_EXPENSES -> {
                val existing = queryExpenseById(line.id)
                val isOrderShipExpense = isOrderShipExpenseId(line.id)
                val decoded = FullSyncCodec.decodeExpense(payload)
                val incomingMeta = if (isOrderShipExpense) resolveIncomingOriginMeta(line, decoded.date) else null
                if (existing != null) {
                    if (!isOrderShipExpense || incomingMeta == null) return SingleLineOutcome(false)
                    val existingMeta = resolveLocalOriginMeta(
                        SyncTableRegistry.TABLE_EXPENSES,
                        existing.id,
                        existing.date
                    )
                    val cmp = compareOrigin(incomingMeta, decoded.id, existingMeta, existing.id)
                    if (incomingMeta.deviceId == existingMeta.deviceId || cmp >= 0) {
                        return SingleLineOutcome(false)
                    }
                    db.expenseDao().insertExpense(decoded)
                    recordOriginMeta(SyncTableRegistry.TABLE_EXPENSES, decoded.id, incomingMeta)
                    if (existing.accountId.isNotBlank()) affected.accountIds.add(existing.accountId)
                    if (decoded.accountId.isNotBlank()) affected.accountIds.add(decoded.accountId)
                    return SingleLineOutcome(true)
                }
                db.expenseDao().insertExpense(decoded)
                if (incomingMeta != null) {
                    recordOriginMeta(SyncTableRegistry.TABLE_EXPENSES, decoded.id, incomingMeta)
                }
                if (decoded.accountId.isNotBlank()) affected.accountIds.add(decoded.accountId)
                if (line.id.startsWith("exp_ord_ship_rev_corr_")) {
                    val ordId = decoded.orderId?.takeIf { it.isNotBlank() }
                        ?: line.id.removePrefix("exp_ord_ship_rev_corr_").takeIf { it.isNotBlank() }
                    ordId?.let { affected.orderIds.add(it) }
                } else if (line.id.startsWith("exp_ord_ship_rev_")) {
                    val ordId = decoded.orderId?.takeIf { it.isNotBlank() }
                        ?: line.id.removePrefix("exp_ord_ship_rev_").takeIf { it.isNotBlank() }
                    ordId?.let { affected.orderIds.add(it) }
                } else if (isOrderShipExpense) {
                    val ordId = decoded.orderId?.takeIf { it.isNotBlank() }
                        ?: line.id.removePrefix("exp_ord_ship_").takeIf { it.isNotBlank() }
                    ordId?.let { affected.orderIds.add(it) }
                }
                SingleLineOutcome(true)
            }

            SyncTableRegistry.TABLE_INCOMES -> {
                if (queryIncomeById(line.id) != null) return SingleLineOutcome(false)
                val decoded = FullSyncCodec.decodeIncome(payload)
                db.incomeDao().insertIncome(decoded)
                if (decoded.accountId.isNotBlank()) affected.accountIds.add(decoded.accountId)
                SingleLineOutcome(true)
            }

            SyncTableRegistry.TABLE_ORDERS -> {
                val decoded = FullSyncCodec.decodeOrder(payload)
                val existing = db.orderDao().getOrderById(line.id)
                if (existing != null) {
                    if (decoded == existing) return SingleLineOutcome(false)
                    if (!isSnapshot) {
                        val wouldDowngradeStatus =
                            existing.status != com.example.data.model.OrderStatus.NEW.name &&
                                decoded.status == com.example.data.model.OrderStatus.NEW.name
                        val wouldClearSale =
                            !existing.saleId.isNullOrBlank() && decoded.saleId.isNullOrBlank()
                        val merged = decoded.copy(
                            status = if (wouldDowngradeStatus) existing.status else decoded.status,
                            paymentStatus = if (wouldDowngradeStatus) existing.paymentStatus else decoded.paymentStatus,
                            saleId = if (wouldClearSale) existing.saleId else decoded.saleId,
                            deliveredAt = if (wouldDowngradeStatus) existing.deliveredAt else (decoded.deliveredAt ?: existing.deliveredAt),
                            deliveryAccountId = if (wouldDowngradeStatus) existing.deliveryAccountId else (decoded.deliveryAccountId ?: existing.deliveryAccountId),
                            actualShippingCost = if (wouldDowngradeStatus) existing.actualShippingCost else (decoded.actualShippingCost ?: existing.actualShippingCost),
                            shippingExpenseId = if (wouldDowngradeStatus) existing.shippingExpenseId else (decoded.shippingExpenseId ?: existing.shippingExpenseId),
                            depositResolution = if (existing.depositResolution.isNotBlank() && decoded.depositResolution.isBlank()) existing.depositResolution else decoded.depositResolution
                        )
                        val canApply = decoded.updatedAt > existing.updatedAt ||
                            (decoded.updatedAt == existing.updatedAt && (
                                merged.customerId != existing.customerId ||
                                    merged.customerName != existing.customerName ||
                                    merged.customerPhone != existing.customerPhone ||
                                    merged.address != existing.address ||
                                    merged.notes != existing.notes ||
                                    merged.saleId != existing.saleId ||
                                    merged.status != existing.status
                                ))
                        if (!canApply || merged == existing) {
                            return SingleLineOutcome(false)
                        }
                        db.orderDao().insertOrder(merged)
                        affected.orderIds.add(merged.id)
                        return SingleLineOutcome(true)
                    }
                }
                db.orderDao().insertOrder(decoded)
                affected.orderIds.add(decoded.id)
                SingleLineOutcome(true)
            }

            SyncTableRegistry.TABLE_ORDER_ITEMS -> {
                if (queryOrderItemById(line.id) != null) return SingleLineOutcome(false)
                val decoded = FullSyncCodec.decodeOrderItem(payload)
                db.orderDao().insertOrderItems(listOf(decoded))
                if (decoded.orderId.isNotBlank()) affected.orderIds.add(decoded.orderId)
                if (decoded.productId.isNotBlank()) affected.productIds.add(decoded.productId)
                SingleLineOutcome(true)
            }

            SyncTableRegistry.TABLE_ORDER_ITEM_MATERIALS -> {
                if (queryOrderItemMaterialById(line.id) != null) return SingleLineOutcome(false)
                val decoded = FullSyncCodec.decodeOrderItemMaterial(payload)
                db.orderItemMaterialDao().insertMaterial(decoded)
                if (decoded.orderId.isNotBlank()) affected.orderIds.add(decoded.orderId)
                if (decoded.materialId.isNotBlank()) affected.productIds.add(decoded.materialId)
                SingleLineOutcome(true)
            }

            SyncTableRegistry.TABLE_ORDER_SHIPMENTS -> {
                val outcome = applyShipmentWithUniqueConflictCheck(line, payload, isSnapshot)
                if (outcome.applied) {
                    payload.optString("orderId", "").takeIf { it.isNotBlank() }?.let { affected.orderIds.add(it) }
                }
                outcome
            }

            SyncTableRegistry.TABLE_INVENTORY_COUNTS -> {
                val decoded = FullSyncCodec.decodeInventoryCount(payload)
                val existing = db.inventoryCountDao().getCountById(decoded.id)
                if (existing != null) {
                    val existingApproved = existing.status.equals("APPROVED", ignoreCase = true)
                    val incomingApproved = decoded.status.equals("APPROVED", ignoreCase = true)
                    if (existingApproved && !incomingApproved) {
                        return SingleLineOutcome(false)
                    }
                    if (existingApproved && incomingApproved && decoded.date <= existing.date) {
                        return SingleLineOutcome(false)
                    }
                    if (!existingApproved && !incomingApproved && decoded.date < existing.date) {
                        return SingleLineOutcome(false)
                    }
                }
                db.inventoryCountDao().insertCount(decoded)
                SingleLineOutcome(true)
            }

            SyncTableRegistry.TABLE_INVENTORY_COUNT_ITEMS -> {
                if (queryInventoryCountItemById(line.id) != null) return SingleLineOutcome(false)
                val decoded = FullSyncCodec.decodeInventoryCountItem(payload)
                db.inventoryCountDao().insertCountItems(listOf(decoded))
                SingleLineOutcome(true)
            }

            SyncTableRegistry.TABLE_AUDIT_LOGS -> {
                if (queryAuditLogById(line.id) != null) return SingleLineOutcome(false)
                val decoded = FullSyncCodec.decodeAuditLog(payload)
                db.auditLogDao().insertLog(decoded)
                SingleLineOutcome(true)
            }

            SyncTableRegistry.TABLE_DAMAGED_STOCK_ENTRIES -> {
                if (db.damagedStockDao().getEntryById(line.id) != null) return SingleLineOutcome(false)
                val decoded = FullSyncCodec.decodeDamagedStockEntry(payload)
                db.damagedStockDao().insertEntryIgnore(decoded)
                if (decoded.productId.isNotBlank()) affected.productIds.add(decoded.productId)
                SingleLineOutcome(true)
            }

            // --- Append-only state events ---
            SyncTableRegistry.TABLE_SYNC_EVENTS -> {
                if (db.syncDao().getEventById(line.id) != null) return SingleLineOutcome(false)
                val decoded = FullSyncCodec.decodeSyncEvent(payload)
                db.syncDao().insertEventIgnore(decoded)
                when (decoded.eventType) {
                    SyncEventEntity.TYPE_SALE_VOID -> affected.saleIds.add(decoded.targetId)
                    SyncEventEntity.TYPE_PURCHASE_VOID -> affected.purchaseIds.add(decoded.targetId)
                    SyncEventEntity.TYPE_PURCHASE_RETURN_VOID -> {
                        val ret = db.returnDao().getReturnById(decoded.targetId)
                        if (ret != null) {
                            trackReturnAffected(ret, affected)
                        }
                        val retItems = db.returnDao().getReturnItemsByReturnId(decoded.targetId)
                        retItems.forEach { affected.productIds.add(it.productId) }
                    }
                    SyncEventEntity.TYPE_ORDER_STATUS,
                    SyncEventEntity.TYPE_ORDER_EDIT -> affected.orderIds.add(decoded.targetId)
                    SyncEventEntity.TYPE_CUSTOMER_MERGE -> {
                        affected.customerIds.add(decoded.targetId)
                        runCatching {
                            val obj = JSONObject(decoded.payloadJson)
                            val targetCustId = obj.optString("targetCustomerId", "")
                            if (targetCustId.isNotBlank()) affected.customerIds.add(targetCustId)
                        }
                    }
                }
                SingleLineOutcome(true)
            }

            else -> SingleLineOutcome(false)
        }
    }

    // =========================================================================
    // 4. Deterministic Unique-Index Conflict Resolution (sales, returns, order_shipments)
    // =========================================================================

    private data class OriginMeta(
        val hlc: HlcTimestamp,
        val deviceId: String
    )

    private suspend fun loadOriginMetaForExport(
        table: String,
        entityId: String,
        fallbackTsMs: Long,
        fallbackDeviceId: String
    ): Pair<String, String> {
        val stored = db.syncDao().getStateValue("$ORIGIN_META_PREFIX$table:$entityId")
        if (!stored.isNullOrBlank()) {
            val sep = stored.indexOf('|')
            if (sep > 0) {
                val hlcStr = stored.substring(0, sep)
                val dev = stored.substring(sep + 1)
                if (HlcTimestamp.parse(hlcStr) != null && dev.isNotBlank()) {
                    return hlcStr to dev
                }
            }
        }
        val ts = fallbackTsMs.coerceAtLeast(0L)
        return HlcTimestamp(physicalMs = ts, counter = 0, deviceId = fallbackDeviceId).encode() to fallbackDeviceId
    }

    private suspend fun recordOriginMeta(table: String, entityId: String, meta: OriginMeta) {
        db.syncDao().putState(
            SyncStateEntity(
                key = "$ORIGIN_META_PREFIX$table:$entityId",
                value = "${meta.hlc.encode()}|${meta.deviceId}"
            )
        )
    }

    private suspend fun resolveLocalOriginMeta(
        table: String,
        entityId: String,
        fallbackTsMs: Long
    ): OriginMeta {
        val stored = db.syncDao().getStateValue("$ORIGIN_META_PREFIX$table:$entityId")
        if (!stored.isNullOrBlank()) {
            val sep = stored.indexOf('|')
            if (sep > 0) {
                val parsed = HlcTimestamp.parse(stored.substring(0, sep))
                val dev = stored.substring(sep + 1)
                if (parsed != null) {
                    return OriginMeta(parsed, dev)
                }
            }
        }
        val localDev = db.syncDao().getStateValue(SyncStateEntity.KEY_DEVICE_ID).orEmpty()
        return OriginMeta(
            hlc = HlcTimestamp(physicalMs = fallbackTsMs.coerceAtLeast(0L), counter = 0, deviceId = localDev),
            deviceId = localDev
        )
    }

    private fun resolveIncomingOriginMeta(line: SyncLogLine, fallbackTsMs: Long): OriginMeta {
        val parsedOrigin = line.originHlc?.let { HlcTimestamp.parse(it) }
        val hlcTs = parsedOrigin
            ?: if (fallbackTsMs > 0L) {
                HlcTimestamp(physicalMs = fallbackTsMs, counter = 0, deviceId = line.deviceId)
            } else {
                HlcTimestamp.parse(line.hlc)
                    ?: HlcTimestamp(physicalMs = line.updatedAt.coerceAtLeast(0L), counter = 0, deviceId = line.deviceId)
            }
        val trueCreatorDeviceId = parsedOrigin?.deviceId?.takeIf { it.isNotBlank() } ?: line.deviceId
        return OriginMeta(hlc = hlcTs, deviceId = trueCreatorDeviceId)
    }

    /**
     * مقارنة حتمية: القيمة السالبة تعني أن A أقدم من B، والموجبة تعني أن A أحدث من B.
     * الترتيب: HLC (physicalMs ثم counter ثم hlc.deviceId) -> deviceId -> entityId.
     */
    private fun compareOrigin(a: OriginMeta, aId: String, b: OriginMeta, bId: String): Int {
        val hlcCmp = a.hlc.compareTo(b.hlc)
        if (hlcCmp != 0) return hlcCmp
        val devCmp = a.deviceId.compareTo(b.deviceId)
        if (devCmp != 0) return devCmp
        return aId.compareTo(bId)
    }

    private fun canonicalPairConflictId(type: String, table: String, idA: String, idB: String): String {
        val (first, second) = if (idA <= idB) idA to idB else idB to idA
        return "$type:$table:$first:$second"
    }

    /**
     * يحسب رقماً بديلاً حتمياً وفريداً للسجل الخاسر (الأحدث) في تعارض فهرس فريد:
     * 1) إذا كان فهرس الجهاز الأصلي للسجل الخاسر مختلفاً عن فهرس الرقم المتصادم، يجرّب أولاً
     *    `compose(loserDeviceIndex, seqOf(originalNumber))` داخل نطاق جهازه.
     * 2) وإلا (أو إذا كان مشغولاً) يخصص أول رقم متاح حتمياً داخل النطاق الاحتياطي للتعارضات
     *    `[rangeStart(loserDeviceIndex) + 9_000_000 .. rangeEnd(loserDeviceIndex)]` بدءاً من إزاحة الرقم الأصلي.
     */
    private suspend fun allocateDeterministicReplacementNumber(
        originalNumber: Long,
        loserDeviceId: String,
        deviceIndexByDeviceId: Map<String, Int>,
        isOccupied: suspend (Long) -> Boolean
    ): Long {
        val origIdx = InvoiceNumbering.deviceIndexOf(originalNumber)
        val origSeq = InvoiceNumbering.seqOf(originalNumber).coerceIn(1L, InvoiceNumbering.RANGE_SIZE - 1L)
        val loserIdx = (deviceIndexByDeviceId[loserDeviceId] ?: origIdx)
            .coerceIn(InvoiceNumbering.MIN_DEVICE_INDEX, InvoiceNumbering.MAX_DEVICE_INDEX)

        // 1) Preferred: same sequence inside loser's own resolved deviceIndex range
        if (loserIdx != origIdx && origSeq < InvoiceNumbering.CONFLICT_SUBRANGE_OFFSET) {
            val primaryCandidate = InvoiceNumbering.compose(loserIdx, origSeq)
            if (!isOccupied(primaryCandidate)) return primaryCandidate
        }

        // 2) Deterministic conflict subrange inside loser's deviceIndex range [9_000_000 .. 9_999_999]
        val subrangeSize = InvoiceNumbering.RANGE_SIZE - InvoiceNumbering.CONFLICT_SUBRANGE_OFFSET
        val baseOffset = origSeq % subrangeSize
        val subrangeStart = InvoiceNumbering.conflictRangeStart(loserIdx)
        for (step in 0L until 10_000L) {
            val candidate = subrangeStart + ((baseOffset + step) % subrangeSize)
            if (!isOccupied(candidate)) return candidate
        }

        // 3) Extreme fallback: scan conflict subranges across all device indices 0..35
        for (idx in InvoiceNumbering.MIN_DEVICE_INDEX..InvoiceNumbering.MAX_DEVICE_INDEX) {
            val start = InvoiceNumbering.conflictRangeStart(idx)
            for (step in 0L until 10_000L) {
                val candidate = start + ((baseOffset + step) % subrangeSize)
                if (!isOccupied(candidate)) return candidate
            }
        }
        error("Unable to allocate unique replacement number for $originalNumber")
    }

    private suspend fun applySaleWithUniqueConflictCheck(
        line: SyncLogLine,
        payload: JSONObject,
        affected: AffectedEntities,
        deviceIndexByDeviceId: Map<String, Int>
    ): SingleLineOutcome {
        val existingById = db.saleDao().getSaleById(line.id)
        val decoded = FullSyncCodec.decodeSale(payload)
        val incomingMeta = resolveIncomingOriginMeta(line, decoded.createdAt)
        if (existingById != null) {
            if (!decoded.id.startsWith("sale_ord_")) return SingleLineOutcome(false)
            return resolveDuplicateOrderDeliverySale(
                existingById = existingById,
                incoming = decoded,
                incomingMeta = incomingMeta,
                affected = affected,
                deviceIndexByDeviceId = deviceIndexByDeviceId
            )
        }
        val colliding = db.saleDao().getSaleByInvoiceNumber(decoded.invoiceNumber)

        if (colliding == null) {
            val inserted = db.saleDao().insertSaleIgnore(decoded)
            if (inserted == -1L) return SingleLineOutcome(false)
            recordOriginMeta(SyncTableRegistry.TABLE_SALES, decoded.id, incomingMeta)
            affected.saleIds.add(decoded.id)
            decoded.customerId?.let { affected.customerIds.add(it) }
            decoded.accountId?.let { affected.accountIds.add(it) }
            return SingleLineOutcome(true)
        }

        if (colliding.id == decoded.id) {
            return SingleLineOutcome(false)
        }

        val existingMeta = resolveLocalOriginMeta(SyncTableRegistry.TABLE_SALES, colliding.id, colliding.createdAt)
        val cmp = compareOrigin(incomingMeta, decoded.id, existingMeta, colliding.id)
        val originalNumber = decoded.invoiceNumber

        if (cmp < 0) {
            // Incoming sale is OLDER -> keeps originalNumber; existing local sale gets deterministic replacement number
            val newNumber = allocateDeterministicReplacementNumber(
                originalNumber = originalNumber,
                loserDeviceId = existingMeta.deviceId,
                deviceIndexByDeviceId = deviceIndexByDeviceId,
                isOccupied = { db.saleDao().getSaleByInvoiceNumber(it) != null }
            )
            db.saleDao().updateSaleInvoiceNumber(colliding.id, newNumber)
            updateSaleNumberReferences(colliding.id, originalNumber, newNumber)
            val inserted = db.saleDao().insertSaleIgnore(decoded)
            if (inserted == -1L) {
                // Defensive guard: never lose data
                val fallbackNum = allocateDeterministicReplacementNumber(
                    originalNumber = originalNumber,
                    loserDeviceId = incomingMeta.deviceId,
                    deviceIndexByDeviceId = deviceIndexByDeviceId,
                    isOccupied = { db.saleDao().getSaleByInvoiceNumber(it) != null }
                )
                db.saleDao().insertSaleIgnore(decoded.copy(invoiceNumber = fallbackNum))
                updateSaleNumberReferences(decoded.id, originalNumber, fallbackNum)
            }
            recordOriginMeta(SyncTableRegistry.TABLE_SALES, decoded.id, incomingMeta)
            recordOriginMeta(SyncTableRegistry.TABLE_SALES, colliding.id, existingMeta)
            recordUniqueNumberConflict(
                table = SyncTableRegistry.TABLE_SALES,
                winnerId = decoded.id,
                loserId = colliding.id,
                originalNumber = originalNumber,
                newNumber = newNumber,
                labelAr = "فاتورة بيع"
            )
            affected.saleIds.add(decoded.id)
            affected.saleIds.add(colliding.id)
            decoded.customerId?.let { affected.customerIds.add(it) }
            decoded.accountId?.let { affected.accountIds.add(it) }
            colliding.customerId?.let { affected.customerIds.add(it) }
            colliding.accountId?.let { affected.accountIds.add(it) }
        } else {
            // Existing local sale is OLDER -> keeps originalNumber; incoming sale gets deterministic replacement number
            val newNumber = allocateDeterministicReplacementNumber(
                originalNumber = originalNumber,
                loserDeviceId = incomingMeta.deviceId,
                deviceIndexByDeviceId = deviceIndexByDeviceId,
                isOccupied = { db.saleDao().getSaleByInvoiceNumber(it) != null }
            )
            val renumbered = decoded.copy(invoiceNumber = newNumber)
            db.saleDao().insertSaleIgnore(renumbered)
            updateSaleNumberReferences(renumbered.id, originalNumber, newNumber)
            recordOriginMeta(SyncTableRegistry.TABLE_SALES, renumbered.id, incomingMeta)
            recordOriginMeta(SyncTableRegistry.TABLE_SALES, colliding.id, existingMeta)
            recordUniqueNumberConflict(
                table = SyncTableRegistry.TABLE_SALES,
                winnerId = colliding.id,
                loserId = renumbered.id,
                originalNumber = originalNumber,
                newNumber = newNumber,
                labelAr = "فاتورة بيع"
            )
            affected.saleIds.add(renumbered.id)
            renumbered.customerId?.let { affected.customerIds.add(it) }
            renumbered.accountId?.let { affected.accountIds.add(it) }
        }
        return SingleLineOutcome(true)
    }

    private suspend fun resolveDuplicateOrderDeliverySale(
        existingById: SaleEntity,
        incoming: SaleEntity,
        incomingMeta: OriginMeta,
        affected: AffectedEntities,
        deviceIndexByDeviceId: Map<String, Int>
    ): SingleLineOutcome {
        val existingMeta = resolveLocalOriginMeta(
            SyncTableRegistry.TABLE_SALES,
            existingById.id,
            existingById.createdAt
        )
        val cmp = compareOrigin(incomingMeta, incoming.id, existingMeta, existingById.id)
        if (incomingMeta.deviceId == existingMeta.deviceId || cmp == 0) {
            return SingleLineOutcome(false)
        }

        val orderId = incoming.id.removePrefix("sale_ord_")
        val winner = if (cmp < 0) incoming else existingById
        val loser = if (cmp < 0) existingById else incoming
        val winnerMeta = if (cmp < 0) incomingMeta else existingMeta
        val loserMeta = if (cmp < 0) existingMeta else incomingMeta
        val orderNumLabel = db.orderDao().getOrderById(orderId)?.orderNumber?.let { InvoiceNumbering.format(it) } ?: orderId
        val winnerInvLabel = InvoiceNumbering.format(winner.invoiceNumber)
        val loserInvLabel = InvoiceNumbering.format(loser.invoiceNumber)
        val winnerAccName = winner.accountId?.let { db.accountDao().getAccountById(it)?.name ?: it } ?: "آجل/غير محدد"
        val loserAccName = loser.accountId?.let { db.accountDao().getAccountById(it)?.name ?: it } ?: "آجل/غير محدد"

        val dupMetaJson = JSONObject().apply {
            put("orderId", orderId)
            put("orderNumLabel", orderNumLabel)
            put("winnerDeviceId", winnerMeta.deviceId)
            put("winnerHlc", winnerMeta.hlc.encode())
            put("loserDeviceId", loserMeta.deviceId)
            put("loserHlc", loserMeta.hlc.encode())
            put("winnerSaleId", winner.id)
            put("winnerInvoiceNumber", winner.invoiceNumber)
            put("loserInvoiceNumber", loser.invoiceNumber)
            put("winnerAccountName", winnerAccName)
            put("loserAccountName", loserAccName)
        }
        db.syncDao().putState(
            SyncStateEntity(
                key = "dup_ord_del_meta:$orderId",
                value = dupMetaJson.toString()
            )
        )

        db.syncDao().insertConflictIgnore(
            SyncConflictEntity(
                id = "${SyncConflictEntity.TYPE_ORDER_DUPLICATE_DELIVERY}:$orderId",
                type = SyncConflictEntity.TYPE_ORDER_DUPLICATE_DELIVERY,
                entityType = SyncTableRegistry.TABLE_ORDERS,
                entityId = orderId,
                titleAr = "تعارض تسليم مكرر للطلب #$orderNumLabel",
                detailsAr = "تم تسليم نفس الطلب من جهازين أثناء العمل دون اتصال. تم اعتماد التسليم الأقدم بالترتيب الزمني (فاتورة #$winnerInvLabel — الحساب المستلم: $winnerAccName) وتجاهل التسليم الآخر (فاتورة #$loserInvLabel — الحساب: $loserAccName) دون تكرار خصم المخزون أو التحصيل.",
                createdAt = maxOf(existingById.createdAt, incoming.createdAt),
                resolved = false
            )
        )

        affected.orderIds.add(orderId)
        affected.saleIds.add(existingById.id)
        existingById.accountId?.let { affected.accountIds.add(it) }
        incoming.accountId?.let { affected.accountIds.add(it) }
        existingById.customerId?.let { affected.customerIds.add(it) }
        incoming.customerId?.let { affected.customerIds.add(it) }

        if (cmp > 0) {
            recordOriginMeta(SyncTableRegistry.TABLE_SALES, existingById.id, existingMeta)
            return SingleLineOutcome(false)
        }

        // Incoming older delivery wins: check rare invoiceNumber collision against a DIFFERENT sale ID
        var finalWinner = incoming
        val otherWithSameInv = db.saleDao().getSaleByInvoiceNumber(incoming.invoiceNumber)
        if (otherWithSameInv != null && otherWithSameInv.id != incoming.id) {
            val otherMeta = resolveLocalOriginMeta(
                SyncTableRegistry.TABLE_SALES,
                otherWithSameInv.id,
                otherWithSameInv.createdAt
            )
            val otherCmp = compareOrigin(incomingMeta, incoming.id, otherMeta, otherWithSameInv.id)
            if (otherCmp < 0) {
                val newNum = allocateDeterministicReplacementNumber(
                    originalNumber = otherWithSameInv.invoiceNumber,
                    loserDeviceId = otherMeta.deviceId,
                    deviceIndexByDeviceId = deviceIndexByDeviceId,
                    isOccupied = { db.saleDao().getSaleByInvoiceNumber(it) != null }
                )
                db.saleDao().updateSaleInvoiceNumber(otherWithSameInv.id, newNum)
                updateSaleNumberReferences(otherWithSameInv.id, otherWithSameInv.invoiceNumber, newNum)
                affected.saleIds.add(otherWithSameInv.id)
            } else {
                val newNum = allocateDeterministicReplacementNumber(
                    originalNumber = incoming.invoiceNumber,
                    loserDeviceId = incomingMeta.deviceId,
                    deviceIndexByDeviceId = deviceIndexByDeviceId,
                    isOccupied = { db.saleDao().getSaleByInvoiceNumber(it) != null }
                )
                finalWinner = incoming.copy(invoiceNumber = newNum)
            }
        }

        db.saleDao().updateSale(finalWinner)
        recordOriginMeta(SyncTableRegistry.TABLE_SALES, finalWinner.id, winnerMeta)

        // Keep linked deterministic customer ledger entry refNumber aligned with winning invoiceNumber
        val clId = "cl_ord_del_$orderId"
        val existingCl = queryCustomerLedgerById(clId)
        if (existingCl != null && existingCl.refNumber != "INV-${finalWinner.invoiceNumber}") {
            db.customerLedgerDao().insertEntry(existingCl.copy(refNumber = "INV-${finalWinner.invoiceNumber}"))
        }
        return SingleLineOutcome(true)
    }

    private suspend fun applyReturnWithUniqueConflictCheck(
        line: SyncLogLine,
        payload: JSONObject,
        affected: AffectedEntities,
        deviceIndexByDeviceId: Map<String, Int>
    ): SingleLineOutcome {
        if (db.returnDao().getReturnById(line.id) != null) return SingleLineOutcome(false)
        var decoded = FullSyncCodec.decodeReturn(payload)
        // If the referenced invoice was already renumbered on this device, keep originalInvoiceNumber in sync.
        val linkedInvoiceId = decoded.originalInvoiceId
        if (!linkedInvoiceId.isNullOrBlank()) {
            if (decoded.type == ReturnType.PURCHASE_RETURN.name) {
                val linkedPurchase = db.purchaseDao().getPurchaseById(linkedInvoiceId)
                if (linkedPurchase != null && linkedPurchase.invoiceNumber != decoded.originalInvoiceNumber) {
                    decoded = decoded.copy(originalInvoiceNumber = linkedPurchase.invoiceNumber)
                }
            } else {
                val linkedSale = db.saleDao().getSaleById(linkedInvoiceId)
                if (linkedSale != null && linkedSale.invoiceNumber != decoded.originalInvoiceNumber) {
                    decoded = decoded.copy(originalInvoiceNumber = linkedSale.invoiceNumber)
                }
            }
        }

        val incomingMeta = resolveIncomingOriginMeta(line, decoded.createdAt)
        val colliding = db.returnDao().getReturnByNumber(decoded.returnNumber)

        if (colliding == null) {
            val inserted = db.returnDao().insertReturnIgnore(decoded)
            if (inserted == -1L) return SingleLineOutcome(false)
            recordOriginMeta(SyncTableRegistry.TABLE_RETURNS, decoded.id, incomingMeta)
            trackReturnAffected(decoded, affected)
            return SingleLineOutcome(true)
        }

        if (colliding.id == decoded.id) {
            return SingleLineOutcome(false)
        }

        val existingMeta = resolveLocalOriginMeta(SyncTableRegistry.TABLE_RETURNS, colliding.id, colliding.createdAt)
        val cmp = compareOrigin(incomingMeta, decoded.id, existingMeta, colliding.id)
        val originalNumber = decoded.returnNumber

        if (cmp < 0) {
            // Incoming return is OLDER -> keeps originalNumber; existing return gets deterministic replacement number
            val newNumber = allocateDeterministicReplacementNumber(
                originalNumber = originalNumber,
                loserDeviceId = existingMeta.deviceId,
                deviceIndexByDeviceId = deviceIndexByDeviceId,
                isOccupied = { db.returnDao().getReturnByNumber(it) != null }
            )
            db.returnDao().updateReturnNumber(colliding.id, newNumber)
            updateReturnNumberReferences(colliding.id, colliding.originalInvoiceId, originalNumber, newNumber)
            val inserted = db.returnDao().insertReturnIgnore(decoded)
            if (inserted == -1L) {
                val fallbackNum = allocateDeterministicReplacementNumber(
                    originalNumber = originalNumber,
                    loserDeviceId = incomingMeta.deviceId,
                    deviceIndexByDeviceId = deviceIndexByDeviceId,
                    isOccupied = { db.returnDao().getReturnByNumber(it) != null }
                )
                db.returnDao().insertReturnIgnore(decoded.copy(returnNumber = fallbackNum))
                updateReturnNumberReferences(decoded.id, decoded.originalInvoiceId, originalNumber, fallbackNum)
            }
            recordOriginMeta(SyncTableRegistry.TABLE_RETURNS, decoded.id, incomingMeta)
            recordOriginMeta(SyncTableRegistry.TABLE_RETURNS, colliding.id, existingMeta)
            recordUniqueNumberConflict(
                table = SyncTableRegistry.TABLE_RETURNS,
                winnerId = decoded.id,
                loserId = colliding.id,
                originalNumber = originalNumber,
                newNumber = newNumber,
                labelAr = "مرتجع"
            )
            trackReturnAffected(decoded, affected)
            trackReturnAffected(colliding, affected)
        } else {
            // Existing return is OLDER -> keeps originalNumber; incoming return gets deterministic replacement number
            val newNumber = allocateDeterministicReplacementNumber(
                originalNumber = originalNumber,
                loserDeviceId = incomingMeta.deviceId,
                deviceIndexByDeviceId = deviceIndexByDeviceId,
                isOccupied = { db.returnDao().getReturnByNumber(it) != null }
            )
            val renumbered = decoded.copy(returnNumber = newNumber)
            db.returnDao().insertReturnIgnore(renumbered)
            updateReturnNumberReferences(renumbered.id, renumbered.originalInvoiceId, originalNumber, newNumber)
            recordOriginMeta(SyncTableRegistry.TABLE_RETURNS, renumbered.id, incomingMeta)
            recordOriginMeta(SyncTableRegistry.TABLE_RETURNS, colliding.id, existingMeta)
            recordUniqueNumberConflict(
                table = SyncTableRegistry.TABLE_RETURNS,
                winnerId = colliding.id,
                loserId = renumbered.id,
                originalNumber = originalNumber,
                newNumber = newNumber,
                labelAr = "مرتجع"
            )
            trackReturnAffected(renumbered, affected)
        }
        return SingleLineOutcome(true)
    }

    private fun trackReturnAffected(ret: ReturnEntity, affected: AffectedEntities) {
        ret.originalInvoiceId?.let {
            if (ret.type == ReturnType.PURCHASE_RETURN.name) affected.purchaseIds.add(it)
            else affected.saleIds.add(it)
        }
        ret.entityId?.let {
            if (ret.type == ReturnType.SALE_RETURN.name) affected.customerIds.add(it)
            else affected.supplierIds.add(it)
        }
        ret.accountId?.let { affected.accountIds.add(it) }
    }

    private suspend fun applyShipmentWithUniqueConflictCheck(
        line: SyncLogLine,
        payload: JSONObject,
        isSnapshot: Boolean
    ): SingleLineOutcome {
        val existingById = db.shipmentDao().getShipmentById(line.id)
        val decoded = FullSyncCodec.decodeShipment(payload, existingById)
        val incomingMeta = resolveIncomingOriginMeta(line, decoded.updatedAt)

        if (existingById != null) {
            val existingMeta = resolveLocalOriginMeta(
                SyncTableRegistry.TABLE_ORDER_SHIPMENTS,
                existingById.id,
                existingById.updatedAt
            )
            val cmp = compareOrigin(incomingMeta, decoded.id, existingMeta, existingById.id)
            if (!isSnapshot && cmp <= 0) {
                return SingleLineOutcome(false)
            }
            // Same shipment ID: update in place (no REPLACE)
            db.shipmentDao().updateShipment(decoded)
            recordOriginMeta(SyncTableRegistry.TABLE_ORDER_SHIPMENTS, decoded.id, incomingMeta)
            return SingleLineOutcome(true)
        }

        val existingByOrder = db.shipmentDao().getShipmentForOrder(decoded.orderId)
        if (existingByOrder == null) {
            val inserted = db.shipmentDao().insertShipmentIgnore(decoded)
            if (inserted == -1L) return SingleLineOutcome(false)
            recordOriginMeta(SyncTableRegistry.TABLE_ORDER_SHIPMENTS, decoded.id, incomingMeta)
            return SingleLineOutcome(true)
        }

        // Unique-index conflict on order_shipments.orderId between two different shipment UUIDs:
        // Keep the NEWER shipment by (HLC, deviceId, id); never delete or alter orders/order_items.
        val existingMeta = resolveLocalOriginMeta(
            SyncTableRegistry.TABLE_ORDER_SHIPMENTS,
            existingByOrder.id,
            existingByOrder.updatedAt
        )
        val cmp = compareOrigin(incomingMeta, decoded.id, existingMeta, existingByOrder.id)
        val winnerId = if (cmp > 0) decoded.id else existingByOrder.id
        val loserId = if (cmp > 0) existingByOrder.id else decoded.id
        val conflictId = canonicalPairConflictId(
            SyncConflictEntity.TYPE_SHIPMENT_CONFLICT,
            SyncTableRegistry.TABLE_ORDER_SHIPMENTS,
            decoded.id,
            existingByOrder.id
        )
        db.syncDao().insertConflictIgnore(
            SyncConflictEntity(
                id = conflictId,
                type = SyncConflictEntity.TYPE_SHIPMENT_CONFLICT,
                entityType = SyncTableRegistry.TABLE_ORDER_SHIPMENTS,
                entityId = decoded.orderId,
                titleAr = "تعارض بوليصة شحن للطلب",
                detailsAr = "وُجدت بوليصتا شحن مختلفتان لنفس الطلب (${decoded.orderId}) من جهازين أثناء العمل دون اتصال. تم الإبقاء على البوليصة الأحدث ($winnerId) واستبعاد الأقدم ($loserId) دون المساس ببنود الطلب.",
                createdAt = maxOf(decoded.updatedAt, existingByOrder.updatedAt),
                resolved = false
            )
        )

        return if (cmp > 0) {
            db.shipmentDao().deleteShipmentById(existingByOrder.id)
            db.shipmentDao().insertShipmentIgnore(decoded)
            recordOriginMeta(SyncTableRegistry.TABLE_ORDER_SHIPMENTS, decoded.id, incomingMeta)
            SingleLineOutcome(true)
        } else {
            recordOriginMeta(SyncTableRegistry.TABLE_ORDER_SHIPMENTS, existingByOrder.id, existingMeta)
            SingleLineOutcome(false)
        }
    }

    private suspend fun updateSaleNumberReferences(saleId: String, oldNumber: Long, newNumber: Long) {
        db.returnDao().updateOriginalInvoiceNumberForSale(saleId, newNumber)
        val sqliteDb = db.openHelper.writableDatabase
        val oldInv = "INV-$oldNumber"
        val newInv = "INV-$newNumber"
        val oldHash = "#$oldNumber"
        val newHash = "#$newNumber"
        val oldPlain = oldNumber.toString()
        val newPlain = newNumber.toString()

        sqliteDb.execSQL(
            "UPDATE stock_movements SET referenceNumber = CASE WHEN referenceNumber = ? THEN ? WHEN referenceNumber = ? THEN ? WHEN referenceNumber = ? THEN ? ELSE referenceNumber END WHERE referenceId = ?",
            arrayOf<Any>(oldInv, newInv, oldHash, newHash, oldPlain, newPlain, saleId)
        )
        sqliteDb.execSQL(
            "UPDATE financial_transactions SET referenceNumber = CASE WHEN referenceNumber = ? THEN ? WHEN referenceNumber = ? THEN ? WHEN referenceNumber = ? THEN ? ELSE referenceNumber END WHERE referenceId = ?",
            arrayOf<Any>(oldInv, newInv, oldHash, newHash, oldPlain, newPlain, saleId)
        )
        sqliteDb.execSQL(
            "UPDATE customer_ledger SET refNumber = CASE WHEN refNumber = ? THEN ? WHEN refNumber = ? THEN ? WHEN refNumber = ? THEN ? ELSE refNumber END WHERE refId = ?",
            arrayOf<Any>(oldInv, newInv, oldHash, newHash, oldPlain, newPlain, saleId)
        )
        db.syncDao().putState(
            SyncStateEntity(
                key = "$RENUM_SALE_PREFIX$saleId",
                value = "$oldNumber|$newNumber"
            )
        )
    }

    private suspend fun updateReturnNumberReferences(
        returnId: String,
        originalInvoiceId: String?,
        oldNumber: Long,
        newNumber: Long
    ) {
        val sqliteDb = db.openHelper.writableDatabase
        val oldRet = "RET-$oldNumber"
        val newRet = "RET-$newNumber"
        val oldHash = "#$oldNumber"
        val newHash = "#$newNumber"

        sqliteDb.execSQL(
            "UPDATE stock_movements SET referenceNumber = CASE WHEN referenceNumber = ? THEN ? WHEN referenceNumber = ? THEN ? ELSE referenceNumber END WHERE referenceId = ?",
            arrayOf<Any>(oldRet, newRet, oldHash, newHash, returnId)
        )
        sqliteDb.execSQL(
            "UPDATE financial_transactions SET referenceNumber = ? WHERE referenceId = ? AND referenceNumber = ?",
            arrayOf<Any>(newRet, returnId, oldRet)
        )
        sqliteDb.execSQL(
            "UPDATE customer_ledger SET refNumber = ? WHERE refId = ? AND refNumber = ?",
            arrayOf<Any>(newRet, returnId, oldRet)
        )
        sqliteDb.execSQL(
            "UPDATE supplier_ledger SET refNumber = ? WHERE refId = ? AND refNumber = ?",
            arrayOf<Any>(newRet, returnId, oldRet)
        )
        db.syncDao().putState(SyncStateEntity("$RENUM_RET_REF_PREFIX$returnId:$oldNumber", newNumber.toString()))

        if (!originalInvoiceId.isNullOrBlank()) {
            sqliteDb.execSQL(
                "UPDATE stock_movements SET referenceNumber = ? WHERE referenceId = ? AND referenceNumber = ?",
                arrayOf<Any>(newRet, originalInvoiceId, oldRet)
            )
            sqliteDb.execSQL(
                "UPDATE financial_transactions SET referenceNumber = ? WHERE referenceId = ? AND referenceNumber = ?",
                arrayOf<Any>(newRet, originalInvoiceId, oldRet)
            )
            sqliteDb.execSQL(
                "UPDATE customer_ledger SET refNumber = ? WHERE refId = ? AND refNumber = ?",
                arrayOf<Any>(newRet, originalInvoiceId, oldRet)
            )
            sqliteDb.execSQL(
                "UPDATE supplier_ledger SET refNumber = ? WHERE refId = ? AND refNumber = ?",
                arrayOf<Any>(newRet, originalInvoiceId, oldRet)
            )
            db.syncDao().putState(SyncStateEntity("$RENUM_RET_REF_PREFIX$originalInvoiceId:$oldNumber", newNumber.toString()))
        }
    }

    private suspend fun rewriteRenumberedRef(referenceId: String?, refNumber: String): String {
        if (referenceId.isNullOrBlank() || refNumber.isBlank()) return refNumber
        if (refNumber.startsWith("RET-")) {
            val oldNum = refNumber.removePrefix("RET-").toLongOrNull()
            if (oldNum != null) {
                val mapped = db.syncDao().getStateValue("$RENUM_RET_REF_PREFIX$referenceId:$oldNum")?.toLongOrNull()
                if (mapped != null) return "RET-$mapped"
            }
        }
        val saleMap = db.syncDao().getStateValue("$RENUM_SALE_PREFIX$referenceId") ?: return refNumber
        val sep = saleMap.indexOf('|')
        if (sep <= 0) return refNumber
        val oldNum = saleMap.substring(0, sep)
        val newNum = saleMap.substring(sep + 1)
        return when (refNumber) {
            "INV-$oldNum" -> "INV-$newNum"
            "#$oldNum" -> "#$newNum"
            oldNum -> newNum
            else -> refNumber
        }
    }

    private suspend fun recordUniqueNumberConflict(
        table: String,
        winnerId: String,
        loserId: String,
        originalNumber: Long,
        newNumber: Long,
        labelAr: String
    ) {
        val conflictId = canonicalPairConflictId(
            SyncConflictEntity.TYPE_UNIQUE_NUMBER_CONFLICT,
            table,
            winnerId,
            loserId
        )
        val origDisplay = InvoiceNumbering.format(originalNumber)
        val newDisplay = InvoiceNumbering.format(newNumber)
        db.syncDao().insertConflictIgnore(
            SyncConflictEntity(
                id = conflictId,
                type = SyncConflictEntity.TYPE_UNIQUE_NUMBER_CONFLICT,
                entityType = table,
                entityId = loserId,
                titleAr = "تعارض رقم $labelAr أثناء المزامنة",
                detailsAr = "تطابق رقم $labelAr ($origDisplay) بين جهازين أثناء العمل دون اتصال. احتفظ السجل الأقدم بالرقم ($origDisplay)، وتم ترقيم السجل الآخر تلقائياً إلى ($newDisplay) مع حفظ جميع البنود وتحديث المراجع.",
                createdAt = System.currentTimeMillis(),
                resolved = false
            )
        )
    }

    // =========================================================================
    // 5. Master Table Tombstone vs Update Rules (All 9 Master Tables)
    // =========================================================================

    private suspend fun recordDeleteUpdateConflict(
        table: String,
        entityId: String,
        updateTs: Long,
        deleteTs: Long
    ) {
        val tableLabelAr = SyncTableRegistry.BY_TABLE_NAME[table]?.labelAr ?: table
        val conflictId = "${SyncConflictEntity.TYPE_DELETE_UPDATE_CONFLICT}:$table:$entityId"
        db.syncDao().insertConflictIgnore(
            SyncConflictEntity(
                id = conflictId,
                type = SyncConflictEntity.TYPE_DELETE_UPDATE_CONFLICT,
                entityType = table,
                entityId = entityId,
                titleAr = "تعارض حذف وتعديل في $tableLabelAr",
                detailsAr = "تم تعديل سجل في $tableLabelAr ($entityId) بتوقيت أحدث من عملية حذف سابقة على جهاز آخر. تم اعتماد التعديل الأحدث وإعادة تفعيل السجل تلقائياً للمراجعة.",
                createdAt = maxOf(updateTs, deleteTs),
                resolved = false
            )
        )
    }

    private fun isOlderOrTieWinner(
        aUpdatedAt: Long,
        aDeviceId: String?,
        aId: String,
        bUpdatedAt: Long,
        bDeviceId: String?,
        bId: String
    ): Boolean {
        if (aUpdatedAt != bUpdatedAt) return aUpdatedAt < bUpdatedAt
        val aDev = aDeviceId ?: ""
        val bDev = bDeviceId ?: ""
        if (aDev != bDev) return aDev < bDev
        return aId < bId
    }

    private fun nextAvailableUsername(baseNorm: String, usedNames: Set<String>): String {
        var suffix = 2
        while (true) {
            val candidate = "${baseNorm}_$suffix"
            if (candidate !in usedNames) return candidate
            suffix++
        }
    }

    private suspend fun recordDuplicateUsernameConflict(
        userId: String,
        originalUsername: String,
        renamedUsername: String
    ) {
        val conflictId = "${SyncConflictEntity.TYPE_DUPLICATE_USERNAME_CONFLICT}:$userId:$renamedUsername"
        db.syncDao().insertConflictIgnore(
            SyncConflictEntity(
                id = conflictId,
                type = SyncConflictEntity.TYPE_DUPLICATE_USERNAME_CONFLICT,
                entityType = SyncTableRegistry.TABLE_USERS,
                entityId = userId,
                titleAr = "تعارض اسم مستخدم أثناء المزامنة",
                detailsAr = "تكرر اسم الدخول ($originalUsername) بين حسابين مختلفين أثناء العمل دون اتصال. احتفظ الحساب الأقدم بالاسم الأصلي، وتم تعديل اسم الحساب الأحدث تلقائياً إلى ($renamedUsername) دون حذف أي حساب.",
                createdAt = System.currentTimeMillis(),
                resolved = false
            )
        )
    }

    private suspend fun recordLastAdminProtectionConflict(
        adminUser: UserEntity,
        actionDesc: String
    ) {
        val conflictId = "${SyncConflictEntity.TYPE_LAST_ADMIN_PROTECTION_CONFLICT}:${adminUser.id}:${System.currentTimeMillis()}"
        db.syncDao().insertConflictIgnore(
            SyncConflictEntity(
                id = conflictId,
                type = SyncConflictEntity.TYPE_LAST_ADMIN_PROTECTION_CONFLICT,
                entityType = SyncTableRegistry.TABLE_USERS,
                entityId = adminUser.id,
                titleAr = "حماية آخر مدير عام نشط",
                detailsAr = "تم صد محاولة ($actionDesc) لحساب المدير الوحيد النشط (${adminUser.fullName} / ${adminUser.username}) لحماية النظام من الإغلاق الدائم.",
                createdAt = System.currentTimeMillis(),
                resolved = false
            )
        )
    }

    private suspend fun applyMasterDelete(
        line: SyncLogLine,
        affected: AffectedEntities
    ): SingleLineOutcome {
        val table = line.table
        val id = line.id
        val sqliteDb = db.openHelper.writableDatabase
        if (table in SyncTableRegistry.TABLE_NAMES) {
            // Protect the last active ADMIN from remote deletion via sync
            if (table == SyncTableRegistry.TABLE_USERS) {
                val localUser = db.userDao().getUserById(id)
                if (localUser != null && localUser.role == UserRole.ADMIN.name && localUser.isActive) {
                    val otherActiveAdmins = db.userDao().getAllUsersList().count {
                        it.id != localUser.id && it.role == UserRole.ADMIN.name && it.isActive
                    }
                    if (otherActiveAdmins == 0) {
                        recordLastAdminProtectionConflict(
                            adminUser = localUser,
                            actionDesc = "حذف آخر مدير نشط عن بُعد"
                        )
                        syncLogStore?.append(
                            SyncTableRegistry.TABLE_USERS,
                            "LAST_ADMIN_DELETE_BLOCKED",
                            "تم رفض حذف آخر مدير نشط (${localUser.id}) عبر المزامنة"
                        )
                        Log.w("SyncLocalApplier", "Blocked remote deletion of sole active admin ${localUser.id}")
                        return SingleLineOutcome(false)
                    }
                }
            }

            var localUpdatedAt: Long? = null
            var localDeviceId: String? = null
            sqliteDb.query(
                "SELECT updatedAt, deviceId FROM `$table` WHERE CAST(id AS TEXT) = ? LIMIT 1",
                arrayOf(id)
            ).use { c ->
                if (c.moveToFirst()) {
                    localUpdatedAt = c.getLong(0)
                    localDeviceId = if (c.isNull(1)) null else c.getString(1)
                }
            }
            if (localUpdatedAt != null) {
                val localDev = localDeviceId ?: ""
                val localUpdateIsNewer = localUpdatedAt!! > line.updatedAt ||
                    (localUpdatedAt!! == line.updatedAt && localDev > line.deviceId)
                if (localUpdateIsNewer) {
                    recordDeleteUpdateConflict(
                        table = table,
                        entityId = id,
                        updateTs = localUpdatedAt!!,
                        deleteTs = line.updatedAt
                    )
                    return SingleLineOutcome(false)
                }
            }
            val existingTomb = db.syncDao().getTombstone(table, id)
            if (existingTomb != null && localUpdatedAt == null) {
                val existingDev = existingTomb.deviceId ?: ""
                val incomingDeleteIsNewer = line.updatedAt > existingTomb.deletedAt ||
                    (line.updatedAt == existingTomb.deletedAt && line.deviceId > existingDev)
                if (!incomingDeleteIsNewer) {
                    return SingleLineOutcome(false)
                }
            }
            sqliteDb.execSQL("DELETE FROM `$table` WHERE CAST(id AS TEXT) = ?", arrayOf<Any>(id))
            val finalDeletedAt = maxOf(line.updatedAt, existingTomb?.deletedAt ?: 0L)
            val finalDeleteDev = if (existingTomb != null && existingTomb.deletedAt > line.updatedAt) {
                existingTomb.deviceId
            } else {
                line.deviceId
            }
            sqliteDb.execSQL(
                "INSERT OR REPLACE INTO `sync_tombstones` (`entityType`, `entityId`, `deletedAt`, `deviceId`) VALUES (?, ?, ?, ?)",
                arrayOf<Any?>(table, id, finalDeletedAt, finalDeleteDev)
            )
            if (table == SyncTableRegistry.TABLE_PRODUCTS) {
                sqliteDb.query("SELECT DISTINCT saleId FROM sale_items WHERE productId = ?", arrayOf(id)).use { c ->
                    while (c.moveToNext()) affected.saleIds.add(c.getString(0))
                }
            }
            val invalidated = table == SyncTableRegistry.TABLE_USERS && currentUserIdProvider() == id
            return SingleLineOutcome(true, invalidated)
        }
        return SingleLineOutcome(false)
    }

    private suspend fun shouldApplyMaster(
        table: String,
        entityId: String,
        localUpdatedAt: Long?,
        localDeviceId: String?,
        incoming: SyncLogLine,
        isSnapshot: Boolean
    ): Boolean {
        val incomingTs = maxOf(incoming.updatedAt, incoming.payload?.optLong("updatedAt", 0L) ?: 0L)

        // Check tombstone first: a newer delete MUST NOT be resurrected by a stale offline update;
        // a deterministically newer update after an older delete wins AND logs a conflict.
        val tombstone = db.syncDao().getTombstone(table, entityId)
        if (tombstone != null) {
            val tombDev = tombstone.deviceId ?: ""
            val updateIsNewer = incomingTs > tombstone.deletedAt ||
                (incomingTs == tombstone.deletedAt && incoming.deviceId > tombDev)
            if (!updateIsNewer) {
                return false
            }
            recordDeleteUpdateConflict(
                table = table,
                entityId = entityId,
                updateTs = incomingTs,
                deleteTs = tombstone.deletedAt
            )
            return true
        }

        if (isSnapshot || localUpdatedAt == null) return true
        if (incomingTs > localUpdatedAt) return true
        if (incomingTs < localUpdatedAt) return false
        return incoming.deviceId >= (localDeviceId ?: "")
    }

    // --- Fast single-row lookup helpers via SQLite ---
    private suspend fun querySaleItemById(id: String): SaleItemEntity? =
        db.saleDao().getSaleItemById(id)

    private suspend fun querySaleItemMaterialById(id: String): SaleItemMaterialEntity? =
        db.saleItemMaterialDao().getMaterialById(id)

    private suspend fun queryPurchaseItemById(id: String): PurchaseItemEntity? =
        db.purchaseDao().getPurchaseItemById(id)

    private suspend fun queryReturnItemById(id: String): ReturnItemEntity? =
        db.returnDao().getReturnItemById(id)

    private fun queryStockMovementById(id: String): StockMovementEntity? {
        db.openHelper.readableDatabase.query("SELECT id, productId, productName, type, quantityChange, remainingStockAfter, referenceId, referenceNumber, notes, userId, date FROM stock_movements WHERE id = ? LIMIT 1", arrayOf(id)).use { c ->
            if (!c.moveToFirst()) return null
            return StockMovementEntity(
                id = c.getString(0),
                productId = c.getString(1),
                productName = c.getString(2),
                type = c.getString(3),
                quantityChange = c.getDouble(4),
                remainingStockAfter = c.getDouble(5),
                referenceId = if (c.isNull(6)) null else c.getString(6),
                referenceNumber = c.getString(7),
                notes = c.getString(8),
                userId = c.getString(9),
                date = c.getLong(10)
            )
        }
    }

    private fun queryFinancialTransactionById(id: String): FinancialTransactionEntity? {
        db.openHelper.readableDatabase.query("SELECT id, accountId, targetAccountId, type, amount, referenceId, referenceNumber, category, paymentMethod, notes, userId, date FROM financial_transactions WHERE id = ? LIMIT 1", arrayOf(id)).use { c ->
            if (!c.moveToFirst()) return null
            return FinancialTransactionEntity(
                id = c.getString(0),
                accountId = c.getString(1),
                targetAccountId = if (c.isNull(2)) null else c.getString(2),
                type = c.getString(3),
                amount = c.getDouble(4),
                referenceId = if (c.isNull(5)) null else c.getString(5),
                referenceNumber = c.getString(6),
                category = c.getString(7),
                paymentMethod = c.getString(8),
                notes = c.getString(9),
                userId = c.getString(10),
                date = c.getLong(11)
            )
        }
    }

    private fun queryCustomerLedgerById(id: String): CustomerLedgerEntryEntity? {
        db.openHelper.readableDatabase.query("SELECT id, customerId, date, type, refId, refNumber, debit, credit, runningBalance, userId, notes FROM customer_ledger WHERE id = ? LIMIT 1", arrayOf(id)).use { c ->
            if (!c.moveToFirst()) return null
            return CustomerLedgerEntryEntity(
                id = c.getString(0),
                customerId = c.getString(1),
                date = c.getLong(2),
                type = c.getString(3),
                refId = if (c.isNull(4)) null else c.getString(4),
                refNumber = c.getString(5),
                debit = c.getDouble(6),
                credit = c.getDouble(7),
                runningBalance = c.getDouble(8),
                userId = c.getString(9),
                notes = c.getString(10)
            )
        }
    }

    private fun querySupplierLedgerById(id: String): SupplierLedgerEntryEntity? {
        db.openHelper.readableDatabase.query("SELECT id, supplierId, date, type, refId, refNumber, debit, credit, runningBalance, userId, notes FROM supplier_ledger WHERE id = ? LIMIT 1", arrayOf(id)).use { c ->
            if (!c.moveToFirst()) return null
            return SupplierLedgerEntryEntity(
                id = c.getString(0),
                supplierId = c.getString(1),
                date = c.getLong(2),
                type = c.getString(3),
                refId = if (c.isNull(4)) null else c.getString(4),
                refNumber = c.getString(5),
                debit = c.getDouble(6),
                credit = c.getDouble(7),
                runningBalance = c.getDouble(8),
                userId = c.getString(9),
                notes = c.getString(10)
            )
        }
    }

    private fun queryExpenseById(id: String): ExpenseEntity? {
        db.openHelper.readableDatabase.query("SELECT id, category, amount, accountId, accountName, notes, receiptUri, userId, date, orderId FROM expenses WHERE id = ? LIMIT 1", arrayOf(id)).use { c ->
            if (!c.moveToFirst()) return null
            return ExpenseEntity(
                id = c.getString(0),
                category = c.getString(1),
                amount = c.getDouble(2),
                accountId = c.getString(3),
                accountName = c.getString(4),
                notes = c.getString(5),
                receiptUri = if (c.isNull(6)) null else c.getString(6),
                userId = c.getString(7),
                date = c.getLong(8),
                orderId = if (c.isNull(9)) null else c.getString(9)
            )
        }
    }

    private fun queryIncomeById(id: String): IncomeEntity? {
        db.openHelper.readableDatabase.query("SELECT id, source, amount, accountId, accountName, notes, userId, date FROM incomes WHERE id = ? LIMIT 1", arrayOf(id)).use { c ->
            if (!c.moveToFirst()) return null
            return IncomeEntity(
                id = c.getString(0),
                source = c.getString(1),
                amount = c.getDouble(2),
                accountId = c.getString(3),
                accountName = c.getString(4),
                notes = c.getString(5),
                userId = c.getString(6),
                date = c.getLong(7)
            )
        }
    }

    private suspend fun queryOrderItemById(id: String): OrderItemEntity? =
        db.orderDao().getOrderItemById(id)

    private suspend fun queryOrderItemMaterialById(id: String): OrderItemMaterialEntity? =
        db.orderItemMaterialDao().getMaterialById(id)

    private suspend fun queryShipmentById(id: String): ShipmentEntity? =
        db.shipmentDao().getShipmentById(id)

    private suspend fun queryInventoryCountById(id: String): InventoryCountEntity? =
        db.inventoryCountDao().getCountById(id)

    private suspend fun queryInventoryCountItemById(id: String): InventoryCountItemEntity? =
        db.inventoryCountDao().getCountItemById(id)

    private fun queryAuditLogById(id: String): AuditLogEntity? {
        db.openHelper.readableDatabase.query("SELECT id, userId, userName, action, details, timestamp FROM audit_logs WHERE id = ? LIMIT 1", arrayOf(id)).use { c ->
            if (!c.moveToFirst()) return null
            return AuditLogEntity(
                id = c.getString(0),
                userId = c.getString(1),
                userName = c.getString(2),
                action = c.getString(3),
                details = c.getString(4),
                timestamp = c.getLong(5)
            )
        }
    }

    private suspend fun recomputeAllCustomerPhoneNormalizedLocal(defaultCountryCode: String) {
        val cleanCode = defaultCountryCode.trim().ifBlank { com.example.util.PhoneNumberFormatter.DEFAULT_COUNTRY_CODE }
        val batchSize = 500
        var lastId = ""
        while (true) {
            val page = db.customerDao().getCustomersPageAfterId(lastId, batchSize)
            if (page.isEmpty()) break
            lastId = page.last().id
            for (c in page) {
                val norm = com.example.util.PhoneNumberFormatter.normalizeForMatching(
                    rawPhone = c.phone,
                    rawWhatsapp = c.whatsapp,
                    defaultCountryCode = cleanCode
                )
                if (norm != c.phoneNormalized) {
                    db.customerDao().updateCustomerPhoneNormalized(c.id, norm)
                }
            }
            if (page.size < batchSize) break
        }
    }

    /**
     * يدمج صور المنتج القادمة من عدة أجهزة ثم يفرض حد 3 صور بترتيب حتمي:
     * الأقدم إضافةً (createdAt ASC, id ASC) يبقى ضمن أول 3 خانات، وما يتجاوز الحد يُنقل إلى نهاية الترتيب
     * ليُخفى من العرض الأساسي ويُسجَّل تعارض واضح في `sync_conflicts` دون حذف أي صف أو ملف.
     */
    internal suspend fun reconcileProductMediaLimit(productId: String) {
        val maxAllowed = com.example.util.media.MediaPrefs.DEFAULT_MAX_PRODUCT_IMAGES
        val live = db.mediaDao().getAssetsForOwner(
            com.example.data.model.MediaOwnerType.PRODUCT.name,
            productId
        ).sortedWith(compareBy<MediaAssetEntity> { it.createdAt }.thenBy { it.id })
        if (live.size <= maxAllowed) return

        val excess = live.drop(maxAllowed)
        val prodName = db.productDao().getProductById(productId)?.name ?: productId
        val conflictId = "${SyncConflictEntity.TYPE_MEDIA_LIMIT_CONFLICT}:product:$productId"
        db.syncDao().upsertConflict(
            SyncConflictEntity(
                id = conflictId,
                type = SyncConflictEntity.TYPE_MEDIA_LIMIT_CONFLICT,
                entityType = SyncTableRegistry.TABLE_MEDIA_ASSETS,
                entityId = productId,
                titleAr = "تجاوز حد صور المنتج ($prodName)",
                detailsAr = "تم دمج ${live.size} صور للمنتج من أجهزة متعددة. الحد الأقصى $maxAllowed صور؛ تم إخفاء ${excess.size} صورة أحدث إضافةً دون حذفها.",
                createdAt = System.currentTimeMillis(),
                resolved = false
            )
        )
        // Demote excess items deterministically beyond visible slots (NO delete, NO tombstone)
        val keep = live.take(maxAllowed)
        keep.forEachIndexed { idx, a ->
            val targetPrimary = idx == 0 && keep.none { it.isPrimary }
            if (a.sortOrder != idx || (targetPrimary && !a.isPrimary)) {
                db.mediaDao().updateAsset(a.copy(sortOrder = idx, isPrimary = a.isPrimary || targetPrimary))
            }
        }
        excess.forEachIndexed { idx, a ->
            val hiddenOrder = 100 + idx
            if (a.sortOrder != hiddenOrder || a.isPrimary) {
                db.mediaDao().updateAsset(a.copy(sortOrder = hiddenOrder, isPrimary = false))
            }
        }
    }

    /**
     * يطبّق صفاً محدداً اختاره المدير صراحةً (`USE_REMOTE`) في شاشة دمج السجلات الناقصة،
     * مع احترام `sync_tombstones` وعدم إعادة إحياء أي سجل محذوف عمداً.
     */
    suspend fun forceApplyResolvedConflictLine(
        line: SyncLogLine,
        bumpUpdatedAtMs: Long
    ): Boolean = withContext(Dispatchers.IO) {
        val payload = line.payload ?: return@withContext false
        val spec = SyncTableRegistry.BY_TABLE_NAME[line.table] ?: return@withContext false
        val excluded = spec.excludedColumns
        db.withTransaction {
            if (db.syncDao().getTombstone(line.table, line.id) != null) {
                return@withTransaction false
            }
            db.syncDao().setApplyingRemote(true)
            isApplyingRemote = true
            try {
                when (line.table) {
                    SyncTableRegistry.TABLE_CUSTOMERS -> {
                        val existing = db.customerDao().getCustomerById(line.id)
                        val defaultCountryCode = db.storeSettingsDao().getSettings()?.defaultCountryCode
                            ?: com.example.util.PhoneNumberFormatter.DEFAULT_COUNTRY_CODE
                        val rawDecoded = EntityJsonCodec.decodeCustomer(payload, existing, excluded)
                        val computedNorm = com.example.util.PhoneNumberFormatter.normalizeForMatching(
                            rawPhone = rawDecoded.phone,
                            rawWhatsapp = rawDecoded.whatsapp,
                            defaultCountryCode = defaultCountryCode
                        )
                        val decoded = rawDecoded.copy(
                            phoneNormalized = computedNorm,
                            updatedAt = maxOf(bumpUpdatedAtMs, rawDecoded.updatedAt),
                            deviceId = line.deviceId
                        )
                        db.customerDao().insertCustomer(decoded)
                        true
                    }
                    SyncTableRegistry.TABLE_PRODUCTS -> {
                        val existing = db.productDao().getProductById(line.id)
                        val decoded = EntityJsonCodec.decodeProduct(payload, existing, excluded)
                            .copy(updatedAt = maxOf(bumpUpdatedAtMs, payload.optLong("updatedAt", 0L)), deviceId = line.deviceId)
                        db.productDao().insertProduct(decoded)
                        true
                    }
                    SyncTableRegistry.TABLE_ORDERS -> {
                        val decoded = FullSyncCodec.decodeOrder(payload)
                        db.orderDao().insertOrder(decoded.copy(updatedAt = maxOf(bumpUpdatedAtMs, decoded.updatedAt)))
                        true
                    }
                    SyncTableRegistry.TABLE_SALES -> {
                        val decoded = FullSyncCodec.decodeSale(payload)
                        db.saleDao().insertSale(decoded)
                        true
                    }
                    SyncTableRegistry.TABLE_RETURNS -> {
                        val decoded = FullSyncCodec.decodeReturn(payload)
                        db.returnDao().insertReturn(decoded)
                        true
                    }
                    SyncTableRegistry.TABLE_FINANCIAL_TRANSACTIONS -> {
                        val decoded = FullSyncCodec.decodeFinancialTransaction(payload)
                        db.accountDao().insertTransaction(decoded)
                        true
                    }
                    SyncTableRegistry.TABLE_CUSTOMER_LEDGER -> {
                        val decoded = FullSyncCodec.decodeCustomerLedger(payload)
                        db.customerLedgerDao().insertEntry(decoded)
                        true
                    }
                    SyncTableRegistry.TABLE_SUPPLIER_LEDGER -> {
                        val decoded = FullSyncCodec.decodeSupplierLedger(payload)
                        db.supplierLedgerDao().insertEntry(decoded)
                        true
                    }
                    SyncTableRegistry.TABLE_STOCK_MOVEMENTS -> {
                        val decoded = FullSyncCodec.decodeStockMovement(payload)
                        db.stockMovementDao().insertMovement(decoded)
                        true
                    }
                    SyncTableRegistry.TABLE_EXPENSES -> {
                        val decoded = FullSyncCodec.decodeExpense(payload)
                        db.expenseDao().insertExpense(decoded)
                        true
                    }
                    SyncTableRegistry.TABLE_INCOMES -> {
                        val decoded = FullSyncCodec.decodeIncome(payload)
                        db.incomeDao().insertIncome(decoded)
                        true
                    }
                    else -> false
                }
            } finally {
                isApplyingRemote = false
                db.syncDao().setApplyingRemote(false)
            }
        }
    }

    companion object {
        const val DEFAULT_CHUNK_SIZE = 500
        const val MAX_SNAPSHOT_AUDIT_LOGS = 2000
        const val ORIGIN_META_PREFIX = "meta_"
        const val RENUM_SALE_PREFIX = "renum_sales:"
        const val RENUM_RET_REF_PREFIX = "renum_ret_ref:"

        fun isOrderDeliveryTxId(id: String): Boolean =
            (id.startsWith("tx_ord_del_") && !id.startsWith("tx_ord_del_rev_")) ||
                (id.startsWith("tx_ord_ship_") && !id.startsWith("tx_ord_ship_rev_"))

        fun isOrderDeliveryLedgerId(id: String): Boolean =
            id.startsWith("cl_ord_del_") && !id.startsWith("cl_ord_del_rev_")

        fun isOrderShipExpenseId(id: String): Boolean =
            id.startsWith("exp_ord_ship_") && !id.startsWith("exp_ord_ship_rev_")

        fun isOrderDepositRefundTxId(id: String): Boolean =
            id.startsWith("tx_ord_dep_ref_") && !id.startsWith("tx_ord_dep_ref_corr_")

        fun isOrderDepositCreditLedgerId(id: String): Boolean =
            id.startsWith("cl_ord_dep_cr_") && !id.startsWith("cl_ord_dep_cr_corr_")
    }
}
