package com.example.cloud

import androidx.room.withTransaction
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.util.EntityJsonCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.json.JSONObject

data class ApplyBatchResult(
    val appliedCount: Int = 0,
    val skippedCount: Int = 0,
    val affected: AffectedEntities = AffectedEntities(),
    val currentUserInvalidated: Boolean = false
)

/**
 * مقطع سجل قادم من ملف Google Drive باسم `log_<deviceId>_<seq>.msync` مع سطوره المفكّكة،
 * بحيث يعتمد [SyncLocalApplier] في تحديد مصدر السطر على اسم الملف نفسه لا على حقل `deviceId` داخل السطر.
 */
data class SourcedSyncSegment(
    val fileName: String,
    val lines: List<SyncLogLine>
)

/**
 * طبقة القراءة والتطبيق المحلية الكاملة لقاعدة بيانات Room لجميع الجداول (9 أساسية + 20 تشغيلية + أحداث الحالة).
 * - تفعّل `isApplyingRemote` في الذاكرة و `sync_state['applyingRemote'] = '1'` داخل Room لمنع حلقات التغذية الراجعة.
 * - تطبّق الدفعات الكبيرة (مثل 20,000 عملية) على دفعات (500 سجل/معاملة) مع `yield()` على Dispatchers.IO دون تجميد الواجهة.
 * - تحفظ جميع الأعمدة المشتقة والمحلية والحساسة (المخزون، الأرصدة، الصور، بيانات PIN) وتستدعي [LedgerRecomputer] لإعادة الحساب.
 */
class SyncLocalApplier(
    private val db: AppDatabase,
    private val currentUserIdProvider: () -> String? = { null }
) {
    @Volatile
    var isApplyingRemote: Boolean = false
        private set

    // =========================================================================
    // 1. Read local row by (tableName, entityId) -> JSON payload (stripped of derived/sensitive fields)
    // =========================================================================

    suspend fun readRowForUpload(
        tableName: String,
        entityId: String,
        isPrimary: Boolean = true
    ): JSONObject? = withContext(Dispatchers.IO) {
        val spec = SyncTableRegistry.BY_TABLE_NAME[tableName] ?: return@withContext null
        val excluded = spec.excludedColumns
        val json: JSONObject? = when (tableName) {
            SyncTableRegistry.TABLE_CATEGORIES ->
                db.categoryDao().getCategoryById(entityId)?.let { EntityJsonCodec.encodeCategory(it, excluded) }
            SyncTableRegistry.TABLE_SUPPLIERS ->
                db.supplierDao().getSupplierById(entityId)?.let { EntityJsonCodec.encodeSupplier(it, excluded) }
            SyncTableRegistry.TABLE_PRODUCTS ->
                db.productDao().getProductById(entityId)?.let { EntityJsonCodec.encodeProduct(it, excluded) }
            SyncTableRegistry.TABLE_SERVICE_RECIPE_ITEMS ->
                db.serviceRecipeItemDao().getAllRecipeItems().first().firstOrNull { it.id == entityId }
                    ?.let { EntityJsonCodec.encodeServiceRecipeItem(it, excluded) }
            SyncTableRegistry.TABLE_CUSTOMERS ->
                db.customerDao().getCustomerById(entityId)?.let { EntityJsonCodec.encodeCustomer(it, excluded) }
            SyncTableRegistry.TABLE_ACCOUNTS ->
                db.accountDao().getAccountById(entityId)?.let { EntityJsonCodec.encodeAccount(it, excluded) }
            SyncTableRegistry.TABLE_USERS ->
                db.userDao().getUserById(entityId)?.let { user ->
                    if (!isPrimary && (user.pinHash.isBlank() || user.pinSalt.isBlank())) {
                        null
                    } else {
                        FullSyncCodec.encodeUserForSync(user, credentialsOnly = !isPrimary)
                    }
                }
            SyncTableRegistry.TABLE_STORE_SETTINGS ->
                db.storeSettingsDao().getSettings()?.let { EntityJsonCodec.encodeStoreSettings(it, excluded) }
            SyncTableRegistry.TABLE_NOTES ->
                db.noteDao().getNoteById(entityId)?.let { EntityJsonCodec.encodeNote(it, excluded) }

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

            // Events
            SyncTableRegistry.TABLE_SYNC_EVENTS ->
                db.syncDao().getEventById(entityId)?.let { FullSyncCodec.encodeSyncEvent(it) }

            else -> null
        }
        if (json != null) {
            FullSyncCodec.assertNoSensitiveKeys(json, tableName)
        }
        json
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
                SyncTableRegistry.TABLE_SALES ->
                    db.saleDao().getAllSales().first().forEach {
                        lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, deviceId, it.createdAt, FullSyncCodec.encodeSale(it)))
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
                        lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, deviceId, it.createdAt, FullSyncCodec.encodeReturn(it)))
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
                        lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, deviceId, it.date, FullSyncCodec.encodeFinancialTransaction(it)))
                    }
                SyncTableRegistry.TABLE_CUSTOMER_LEDGER ->
                    db.customerLedgerDao().getAllEntriesSync().forEach {
                        lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, deviceId, it.date, FullSyncCodec.encodeCustomerLedger(it)))
                    }
                SyncTableRegistry.TABLE_SUPPLIER_LEDGER ->
                    db.supplierLedgerDao().getAllEntriesSync().forEach {
                        lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, deviceId, it.date, FullSyncCodec.encodeSupplierLedger(it)))
                    }
                SyncTableRegistry.TABLE_EXPENSES ->
                    db.expenseDao().getAllExpenses().first().forEach {
                        lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, deviceId, it.date, FullSyncCodec.encodeExpense(it)))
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
                        lines.add(SyncLogLine(spec.tableName, it.id, "UPSERT", hlc, deviceId, it.updatedAt, FullSyncCodec.encodeShipment(it)))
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
        primaryDeviceId: String,
        isSnapshot: Boolean = false,
        sourceFileName: String? = null,
        chunkSize: Int = DEFAULT_CHUNK_SIZE,
        onChunkProgress: ((appliedSoFar: Int, total: Int) -> Unit)? = null
    ): ApplyBatchResult = withContext(Dispatchers.IO) {
        if (lines.isEmpty()) return@withContext ApplyBatchResult()

        // Fail-closed: non-snapshot segments MUST come from a valid `log_<deviceId>_<seq>.msync` file.
        val fileSourceDeviceId: String? = if (isSnapshot) {
            null
        } else {
            sourceFileName?.let { DriveProtocolCodec.parseLogSegmentName(it)?.deviceId }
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
                                primaryDeviceId = primaryDeviceId,
                                isSnapshot = isSnapshot,
                                fileSourceDeviceId = fileSourceDeviceId,
                                affected = affected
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
     * مسح كامل بيانات المتجر المحلية قبل تطبيق اللقطة الأولية على جهاز ثانوي منضم جديد.
     */
    suspend fun wipeLocalBusinessDataForFreshJoin() = withContext(Dispatchers.IO) {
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
                } finally {
                    db.syncDao().setApplyingRemote(false)
                }
            }
        } finally {
            isApplyingRemote = false
        }
    }

    /**
     * الاستبدال الذري الكامل لبيانات الجهاز الثانوي عند الانضمام:
     * تُستدعى فقط بعد نجاح تنزيل وفك تشفير اللقطة وجميع المقاطع اللاحقة في الذاكرة بالكامل.
     * داخل معاملة Room واحدة:
     * 1) مسح بيانات المتجر المحلية بما فيها المدير الافتراضي.
     * 2) تطبيق اللقطة والمقاطع اللاحقة.
     * 3) التحقق من وجود مستخدم نشط واحد على الأقل عند اشتراط ذلك (وإلا Rollback كامل فلا يُترك الجهاز بصفر مستخدمين).
     * 4) إعادة حساب الأرصدة والمخزون وتصفير الـ outbox وتسلسل المقاطع.
     */
    suspend fun replaceAllDataAtomicallyForJoin(
        snapshotLines: List<SyncLogLine>,
        deltaSegments: List<SourcedSyncSegment>,
        primaryDeviceId: String,
        requireAtLeastOneActiveUser: Boolean,
        recomputeInTx: suspend () -> Unit
    ): ApplyBatchResult = withContext(Dispatchers.IO) {
        var totalApplied = 0
        var totalSkipped = 0
        val affected = AffectedEntities()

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

                    for (line in snapshotLines) {
                        val outcome = applySingleLine(
                            line = line,
                            primaryDeviceId = primaryDeviceId,
                            isSnapshot = true,
                            fileSourceDeviceId = null,
                            affected = affected
                        )
                        if (outcome.applied) totalApplied++ else totalSkipped++
                    }
                    for (segment in deltaSegments) {
                        val segDeviceId = DriveProtocolCodec.parseLogSegmentName(segment.fileName)
                            ?.deviceId
                            ?.takeIf { it.isNotBlank() }
                        if (segDeviceId == null) {
                            totalSkipped += segment.lines.size
                            continue
                        }
                        for (line in segment.lines) {
                            val outcome = applySingleLine(
                                line = line,
                                primaryDeviceId = primaryDeviceId,
                                isSnapshot = false,
                                fileSourceDeviceId = segDeviceId,
                                affected = affected
                            )
                            if (outcome.applied) totalApplied++ else totalSkipped++
                        }
                    }

                    if (requireAtLeastOneActiveUser) {
                        val activeUsers = db.userDao().getAllUsersList().filter { it.isActive }
                        if (activeUsers.isEmpty()) {
                            throw IllegalStateException("NO_USERS_IN_CLOUD_SNAPSHOT")
                        }
                    }

                    recomputeInTx()
                    db.syncDao().deleteAllOutbox()
                    db.syncDao().putStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 0L)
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
            currentUserInvalidated = true
        )
    }

    private data class SingleLineOutcome(
        val applied: Boolean,
        val currentUserInvalidated: Boolean = false
    )

    private suspend fun applySingleLine(
        line: SyncLogLine,
        primaryDeviceId: String,
        isSnapshot: Boolean,
        fileSourceDeviceId: String?,
        affected: AffectedEntities
    ): SingleLineOutcome {
        val spec = SyncTableRegistry.BY_TABLE_NAME[line.table] ?: return SingleLineOutcome(false)
        val excluded = spec.excludedColumns

        // Security rule (anti-spoofing):
        // 1) For incremental log segments (`!isSnapshot`), authority (primary vs secondary) is determined
        //    EXCLUSIVELY from the Drive segment filename `log_<deviceId>_<seq>.msync` (`fileSourceDeviceId`),
        //    NEVER from `line.deviceId` inside the JSON payload.
        // 2) Any line whose embedded `line.deviceId` is blank or differs from `fileSourceDeviceId` is REJECTED.
        val isFromNonPrimary = if (isSnapshot) {
            false
        } else {
            if (fileSourceDeviceId.isNullOrBlank()) {
                return SingleLineOutcome(false)
            }
            if (line.deviceId.isBlank() || line.deviceId != fileSourceDeviceId) {
                return SingleLineOutcome(false)
            }
            primaryDeviceId.isBlank() || fileSourceDeviceId != primaryDeviceId
        }

        // Security rule: primaryWriteOnly tables reject non-primary writes EXCEPT
        // `users` UPSERT (which is strictly filtered to PBKDF2 PIN credential updates on existing users).
        if (spec.primaryWriteOnly && isFromNonPrimary) {
            if (line.table != SyncTableRegistry.TABLE_USERS || line.op == "DELETE") {
                return SingleLineOutcome(false)
            }
        }

        // Logical delete (master tables)
        if (line.op == "DELETE") {
            return applyMasterDelete(line, affected)
        }

        val payload = line.payload ?: return SingleLineOutcome(false)

        return when (line.table) {
            // --- 9 Master Tables (LWW via updatedAt / HLC) ---
            SyncTableRegistry.TABLE_CATEGORIES -> {
                val existing = db.categoryDao().getCategoryById(line.id)
                if (!shouldApplyMaster(existing?.updatedAt, existing?.deviceId, line, isSnapshot)) {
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
                if (!shouldApplyMaster(existing?.updatedAt, existing?.deviceId, line, isSnapshot)) {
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
                if (!shouldApplyMaster(existing?.updatedAt, existing?.deviceId, line, isSnapshot)) {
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
                val existing = db.serviceRecipeItemDao().getAllRecipeItems().first().firstOrNull { it.id == line.id }
                if (!shouldApplyMaster(existing?.updatedAt, existing?.deviceId, line, isSnapshot)) {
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
                if (!shouldApplyMaster(existing?.updatedAt, existing?.deviceId, line, isSnapshot)) {
                    return SingleLineOutcome(false)
                }
                val decoded = EntityJsonCodec.decodeCustomer(payload, existing, excluded)
                    .copy(updatedAt = maxOf(line.updatedAt, payload.optLong("updatedAt", 0L)), deviceId = line.deviceId)
                db.customerDao().insertCustomer(decoded)
                db.syncDao().deleteTombstonesByIds(line.table, listOf(line.id))
                affected.customerIds.add(decoded.id)
                SingleLineOutcome(true)
            }

            SyncTableRegistry.TABLE_ACCOUNTS -> {
                val existing = db.accountDao().getAccountById(line.id)
                if (!shouldApplyMaster(existing?.updatedAt, existing?.deviceId, line, isSnapshot)) {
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
                if (!shouldApplyMaster(existing?.updatedAt, existing?.deviceId, line, isSnapshot)) {
                    return SingleLineOutcome(false)
                }
                val isFromPrimaryOrSnapshot = !isFromNonPrimary
                val decoded = EntityJsonCodec.decodeUserForEncryptedSync(
                    obj = payload,
                    existing = existing,
                    isFromPrimaryOrSnapshot = isFromPrimaryOrSnapshot,
                    overrideDeviceId = line.deviceId
                ) ?: return SingleLineOutcome(false)
                val finalUser = decoded.copy(
                    updatedAt = maxOf(line.updatedAt, payload.optLong("updatedAt", 0L)),
                    deviceId = line.deviceId
                )
                db.userDao().insertUser(finalUser)
                db.syncDao().deleteTombstonesByIds(line.table, listOf(line.id))
                val activeId = currentUserIdProvider()
                // Remote PIN change does NOT terminate an active session on another device;
                // only deactivation (isActive = false) or deletion terminates the active session immediately.
                val invalidated = activeId != null && activeId == finalUser.id && !finalUser.isActive
                SingleLineOutcome(true, invalidated)
            }

            SyncTableRegistry.TABLE_STORE_SETTINGS -> {
                val existing = db.storeSettingsDao().getSettings()
                if (!shouldApplyMaster(existing?.updatedAt, existing?.deviceId, line, isSnapshot)) {
                    return SingleLineOutcome(false)
                }
                val decoded = EntityJsonCodec.decodeStoreSettings(payload, existing, excluded)
                    .copy(updatedAt = maxOf(line.updatedAt, payload.optLong("updatedAt", 0L)), deviceId = line.deviceId)
                db.storeSettingsDao().updateSettings(decoded)
                SingleLineOutcome(true)
            }

            SyncTableRegistry.TABLE_NOTES -> {
                val existing = db.noteDao().getNoteById(line.id)
                if (!shouldApplyMaster(existing?.updatedAt, existing?.deviceId, line, isSnapshot)) {
                    return SingleLineOutcome(false)
                }
                val decoded = EntityJsonCodec.decodeNote(payload, existing, excluded)
                    .copy(updatedAt = maxOf(line.updatedAt, payload.optLong("updatedAt", 0L)), deviceId = line.deviceId)
                db.noteDao().upsertNote(decoded)
                db.syncDao().deleteTombstonesByIds(line.table, listOf(line.id))
                SingleLineOutcome(true)
            }

            // --- 20 Operational Append-Only Tables (Idempotent Insert-or-Ignore by UUID) ---
            SyncTableRegistry.TABLE_SALES -> {
                val existing = db.saleDao().getSaleById(line.id)
                if (existing != null) return SingleLineOutcome(false)
                val decoded = FullSyncCodec.decodeSale(payload)
                db.saleDao().insertSale(decoded)
                affected.saleIds.add(decoded.id)
                decoded.customerId?.let { affected.customerIds.add(it) }
                decoded.accountId?.let { affected.accountIds.add(it) }
                SingleLineOutcome(true)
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
                if (db.returnDao().getReturnById(line.id) != null) return SingleLineOutcome(false)
                val decoded = FullSyncCodec.decodeReturn(payload)
                db.returnDao().insertReturn(decoded)
                decoded.originalInvoiceId?.let { affected.saleIds.add(it) }
                decoded.entityId?.let {
                    if (decoded.type == ReturnType.SALE_RETURN.name) affected.customerIds.add(it)
                    else affected.supplierIds.add(it)
                }
                decoded.accountId?.let { affected.accountIds.add(it) }
                SingleLineOutcome(true)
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
                val decoded = FullSyncCodec.decodeStockMovement(payload)
                db.stockMovementDao().insertMovement(decoded)
                affected.productIds.add(decoded.productId)
                SingleLineOutcome(true)
            }

            SyncTableRegistry.TABLE_FINANCIAL_TRANSACTIONS -> {
                if (queryFinancialTransactionById(line.id) != null) return SingleLineOutcome(false)
                val decoded = FullSyncCodec.decodeFinancialTransaction(payload)
                db.accountDao().insertTransaction(decoded)
                affected.accountIds.add(decoded.accountId)
                decoded.targetAccountId?.let { affected.accountIds.add(it) }
                SingleLineOutcome(true)
            }

            SyncTableRegistry.TABLE_CUSTOMER_LEDGER -> {
                if (queryCustomerLedgerById(line.id) != null) return SingleLineOutcome(false)
                val decoded = FullSyncCodec.decodeCustomerLedger(payload)
                db.customerLedgerDao().insertEntry(decoded)
                affected.customerIds.add(decoded.customerId)
                decoded.refId?.let { affected.saleIds.add(it) }
                SingleLineOutcome(true)
            }

            SyncTableRegistry.TABLE_SUPPLIER_LEDGER -> {
                if (querySupplierLedgerById(line.id) != null) return SingleLineOutcome(false)
                val decoded = FullSyncCodec.decodeSupplierLedger(payload)
                db.supplierLedgerDao().insertEntry(decoded)
                affected.supplierIds.add(decoded.supplierId)
                SingleLineOutcome(true)
            }

            SyncTableRegistry.TABLE_EXPENSES -> {
                if (queryExpenseById(line.id) != null) return SingleLineOutcome(false)
                val decoded = FullSyncCodec.decodeExpense(payload)
                db.expenseDao().insertExpense(decoded)
                if (decoded.accountId.isNotBlank()) affected.accountIds.add(decoded.accountId)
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
                if (db.orderDao().getOrderById(line.id) != null) return SingleLineOutcome(false)
                val decoded = FullSyncCodec.decodeOrder(payload)
                db.orderDao().insertOrder(decoded)
                affected.orderIds.add(decoded.id)
                SingleLineOutcome(true)
            }

            SyncTableRegistry.TABLE_ORDER_ITEMS -> {
                if (queryOrderItemById(line.id) != null) return SingleLineOutcome(false)
                val decoded = FullSyncCodec.decodeOrderItem(payload)
                db.orderDao().insertOrderItems(listOf(decoded))
                SingleLineOutcome(true)
            }

            SyncTableRegistry.TABLE_ORDER_ITEM_MATERIALS -> {
                if (queryOrderItemMaterialById(line.id) != null) return SingleLineOutcome(false)
                val decoded = FullSyncCodec.decodeOrderItemMaterial(payload)
                db.orderItemMaterialDao().insertMaterial(decoded)
                SingleLineOutcome(true)
            }

            SyncTableRegistry.TABLE_ORDER_SHIPMENTS -> {
                val existing = queryShipmentById(line.id)
                val incomingUpdatedAt = payload.optLong("updatedAt", line.updatedAt)
                if (!isSnapshot && existing != null && existing.updatedAt > incomingUpdatedAt) {
                    return SingleLineOutcome(false)
                }
                val decoded = FullSyncCodec.decodeShipment(payload, existing)
                db.shipmentDao().insertShipment(decoded)
                SingleLineOutcome(true)
            }

            SyncTableRegistry.TABLE_INVENTORY_COUNTS -> {
                val decoded = FullSyncCodec.decodeInventoryCount(payload)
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

            // --- Append-only state events ---
            SyncTableRegistry.TABLE_SYNC_EVENTS -> {
                if (db.syncDao().getEventById(line.id) != null) return SingleLineOutcome(false)
                val decoded = FullSyncCodec.decodeSyncEvent(payload)
                db.syncDao().insertEventIgnore(decoded)
                when (decoded.eventType) {
                    SyncEventEntity.TYPE_SALE_VOID -> affected.saleIds.add(decoded.targetId)
                    SyncEventEntity.TYPE_PURCHASE_VOID -> affected.purchaseIds.add(decoded.targetId)
                    SyncEventEntity.TYPE_ORDER_STATUS -> affected.orderIds.add(decoded.targetId)
                }
                SingleLineOutcome(true)
            }

            else -> SingleLineOutcome(false)
        }
    }

    private suspend fun applyMasterDelete(
        line: SyncLogLine,
        affected: AffectedEntities
    ): SingleLineOutcome {
        val table = line.table
        val id = line.id
        val sqliteDb = db.openHelper.writableDatabase
        var localUpdatedAt: Long? = null
        if (table in SyncTableRegistry.TABLE_NAMES) {
            sqliteDb.query("SELECT updatedAt FROM `$table` WHERE CAST(id AS TEXT) = ? LIMIT 1", arrayOf(id)).use { c ->
                if (c.moveToFirst()) localUpdatedAt = c.getLong(0)
            }
            if (localUpdatedAt != null && localUpdatedAt!! > line.updatedAt) {
                return SingleLineOutcome(false)
            }
            sqliteDb.execSQL("DELETE FROM `$table` WHERE CAST(id AS TEXT) = ?", arrayOf<Any>(id))
            sqliteDb.execSQL(
                "INSERT OR REPLACE INTO `sync_tombstones` (`entityType`, `entityId`, `deletedAt`, `deviceId`) VALUES (?, ?, ?, ?)",
                arrayOf<Any?>(table, id, line.updatedAt, line.deviceId)
            )
            if (table == SyncTableRegistry.TABLE_PRODUCTS) {
                // Check if any existing sale references this deleted product so LedgerRecomputer logs a conflict
                sqliteDb.query("SELECT DISTINCT saleId FROM sale_items WHERE productId = ?", arrayOf(id)).use { c ->
                    while (c.moveToNext()) affected.saleIds.add(c.getString(0))
                }
            }
            val invalidated = table == SyncTableRegistry.TABLE_USERS && currentUserIdProvider() == id
            return SingleLineOutcome(true, invalidated)
        }
        return SingleLineOutcome(false)
    }

    private fun shouldApplyMaster(
        localUpdatedAt: Long?,
        localDeviceId: String?,
        incoming: SyncLogLine,
        isSnapshot: Boolean
    ): Boolean {
        if (isSnapshot || localUpdatedAt == null) return true
        val incomingTs = incoming.updatedAt
        if (incomingTs > localUpdatedAt) return true
        if (incomingTs < localUpdatedAt) return false
        return incoming.deviceId >= (localDeviceId ?: "")
    }

    // --- Fast single-row lookup helpers via SQLite ---
    private suspend fun querySaleItemById(id: String): SaleItemEntity? =
        db.saleDao().getAllSaleItemsSync().firstOrNull { it.id == id }

    private suspend fun querySaleItemMaterialById(id: String): SaleItemMaterialEntity? =
        db.saleItemMaterialDao().getAllMaterialsSync().firstOrNull { it.id == id }

    private suspend fun queryPurchaseItemById(id: String): PurchaseItemEntity? =
        db.purchaseDao().getAllPurchaseItemsSync().firstOrNull { it.id == id }

    private suspend fun queryReturnItemById(id: String): ReturnItemEntity? =
        db.returnDao().getAllReturnItemsSync().firstOrNull { it.id == id }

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
        db.openHelper.readableDatabase.query("SELECT id, accountId, targetAccountId, type, amount, referenceId, referenceNumber, category, notes, userId, date FROM financial_transactions WHERE id = ? LIMIT 1", arrayOf(id)).use { c ->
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
                notes = c.getString(8),
                userId = c.getString(9),
                date = c.getLong(10)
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
        db.openHelper.readableDatabase.query("SELECT id, category, amount, accountId, accountName, notes, receiptUri, userId, date FROM expenses WHERE id = ? LIMIT 1", arrayOf(id)).use { c ->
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
                date = c.getLong(8)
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
        db.orderDao().getAllOrderItemsSync().firstOrNull { it.id == id }

    private suspend fun queryOrderItemMaterialById(id: String): OrderItemMaterialEntity? =
        db.orderItemMaterialDao().getAllMaterialsSync().firstOrNull { it.id == id }

    private suspend fun queryShipmentById(id: String): ShipmentEntity? =
        db.shipmentDao().getAllShipmentsSync().firstOrNull { it.id == id }

    private suspend fun queryInventoryCountById(id: String): InventoryCountEntity? =
        db.inventoryCountDao().getAllCounts().first().firstOrNull { it.id == id }

    private suspend fun queryInventoryCountItemById(id: String): InventoryCountItemEntity? =
        db.inventoryCountDao().getAllCountItemsSync().firstOrNull { it.id == id }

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

    companion object {
        const val DEFAULT_CHUNK_SIZE = 500
        const val MAX_SNAPSHOT_AUDIT_LOGS = 2000
    }
}
