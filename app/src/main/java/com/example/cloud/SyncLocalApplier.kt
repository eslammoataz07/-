package com.example.cloud

import androidx.room.withTransaction
import com.example.data.local.AppDatabase
import com.example.util.EntityJsonCodec
import org.json.JSONObject

/**
 * بيانات التعريف المحلية لصف واحد (لحل تعارض LWW عبر updatedAt و deviceId).
 */
data class LocalRowMeta(
    val exists: Boolean,
    val updatedAt: Long = 0L,
    val deviceId: String? = null
)

/**
 * نتيجة تطبيق حذف قادم من السحابة مع حماية المفاتيح الأجنبية.
 */
enum class RemoteDeleteOutcome {
    DELETED,
    FK_BLOCKED,
    NOT_FOUND
}

/**
 * طبقة التطبيق المحلي لمزامنة البيانات الأساسية (القراءة للرفع + التطبيق الآمن للسحب + الحذف الآمن + المسح قبل الانضمام).
 *
 * الضمانات:
 * - عند رفع `users`: يُستبعد كل ما يتعلق بالـ PIN وكلمات المرور والاسترداد والبصمة دائماً (`includeCredentials = false`).
 * - عند تطبيق `users`: يُحفظ PIN المحلي للمستخدمين الموجودين، ويُنشأ المستخدم الجديد بـ `mustChangePin = true`.
 * - عند تطبيق الأصناف والعملاء والموردين والحسابات: تُحفظ الأرصدة والمخزون وصور الأصناف المحلية كما هي (وصفر للصف الجديد).
 * - عند حذف صف مرتبط بعمليات محلية (فواتير، مشتريات، قيود، حركات): يُمنع الحذف ويُعاد [RemoteDeleteOutcome.FK_BLOCKED].
 */
class SyncLocalApplier(private val db: AppDatabase) {

    suspend fun collectRowsForPush(
        spec: SyncTableSpec,
        myDeviceId: String,
        pushCursor: Long,
        fullBootstrap: Boolean
    ): List<SyncRemoteDoc> {
        fun shouldInclude(updatedAt: Long, rowDeviceId: String?): Boolean {
            if (fullBootstrap) return true
            if (updatedAt <= pushCursor) return false
            // منع الدوران: لا نعيد رفع صفوف جاءت من جهاز آخر ولم تُعدّل محلياً
            return rowDeviceId.isNullOrBlank() || rowDeviceId == myDeviceId
        }

        return when (spec.tableName) {
            SyncTableRegistry.TABLE_CATEGORIES -> {
                db.categoryDao().getAllCategoriesList()
                    .filter { shouldInclude(it.updatedAt, it.deviceId) }
                    .map { row ->
                        SyncRemoteDoc(
                            id = row.id,
                            payload = EntityJsonCodec.encodeCategory(row, spec.excludedColumns).toString(),
                            updatedAt = row.updatedAt.coerceAtLeast(1L),
                            deviceId = myDeviceId,
                            deleted = false
                        )
                    }
            }

            SyncTableRegistry.TABLE_SUPPLIERS -> {
                db.supplierDao().getAllSuppliersList()
                    .filter { shouldInclude(it.updatedAt, it.deviceId) }
                    .map { row ->
                        SyncRemoteDoc(
                            id = row.id,
                            payload = EntityJsonCodec.encodeSupplier(row, spec.excludedColumns).toString(),
                            updatedAt = row.updatedAt.coerceAtLeast(1L),
                            deviceId = myDeviceId,
                            deleted = false
                        )
                    }
            }

            SyncTableRegistry.TABLE_PRODUCTS -> {
                db.productDao().getAllProductsList()
                    .filter { shouldInclude(it.updatedAt, it.deviceId) }
                    .map { row ->
                        SyncRemoteDoc(
                            id = row.id,
                            payload = EntityJsonCodec.encodeProduct(row, spec.excludedColumns).toString(),
                            updatedAt = row.updatedAt.coerceAtLeast(1L),
                            deviceId = myDeviceId,
                            deleted = false
                        )
                    }
            }

            SyncTableRegistry.TABLE_SERVICE_RECIPE_ITEMS -> {
                db.serviceRecipeItemDao().getAllRecipeItemsList()
                    .filter { shouldInclude(it.updatedAt, it.deviceId) }
                    .map { row ->
                        SyncRemoteDoc(
                            id = row.id,
                            payload = EntityJsonCodec.encodeServiceRecipeItem(row, spec.excludedColumns).toString(),
                            updatedAt = row.updatedAt.coerceAtLeast(1L),
                            deviceId = myDeviceId,
                            deleted = false
                        )
                    }
            }

            SyncTableRegistry.TABLE_CUSTOMERS -> {
                db.customerDao().getAllCustomersList()
                    .filter { shouldInclude(it.updatedAt, it.deviceId) }
                    .map { row ->
                        SyncRemoteDoc(
                            id = row.id,
                            payload = EntityJsonCodec.encodeCustomer(row, spec.excludedColumns).toString(),
                            updatedAt = row.updatedAt.coerceAtLeast(1L),
                            deviceId = myDeviceId,
                            deleted = false
                        )
                    }
            }

            SyncTableRegistry.TABLE_ACCOUNTS -> {
                db.accountDao().getAllAccountsList()
                    .filter { shouldInclude(it.updatedAt, it.deviceId) }
                    .map { row ->
                        SyncRemoteDoc(
                            id = row.id,
                            payload = EntityJsonCodec.encodeAccount(row, spec.excludedColumns).toString(),
                            updatedAt = row.updatedAt.coerceAtLeast(1L),
                            deviceId = myDeviceId,
                            deleted = false
                        )
                    }
            }

            SyncTableRegistry.TABLE_USERS -> {
                db.userDao().getAllUsersList()
                    .filter { shouldInclude(it.updatedAt, it.deviceId) }
                    .map { row ->
                        SyncRemoteDoc(
                            id = row.id,
                            // أمني: لا تُرفع أبداً أي حقول PIN أو استرداد أو بصمة للسحابة
                            payload = EntityJsonCodec.encodeUser(
                                u = row,
                                includeCredentials = false,
                                excludedFields = spec.excludedColumns
                            ).toString(),
                            updatedAt = row.updatedAt.coerceAtLeast(1L),
                            deviceId = myDeviceId,
                            deleted = false
                        )
                    }
            }

            SyncTableRegistry.TABLE_STORE_SETTINGS -> {
                val row = db.storeSettingsDao().getSettings()
                if (row != null && shouldInclude(row.updatedAt, row.deviceId)) {
                    listOf(
                        SyncRemoteDoc(
                            id = row.id.toString(),
                            payload = EntityJsonCodec.encodeStoreSettings(row, spec.excludedColumns).toString(),
                            updatedAt = row.updatedAt.coerceAtLeast(1L),
                            deviceId = myDeviceId,
                            deleted = false
                        )
                    )
                } else {
                    emptyList()
                }
            }

            SyncTableRegistry.TABLE_NOTES -> {
                db.noteDao().getAllNotesSync()
                    .filter { shouldInclude(it.updatedAt, it.deviceId) }
                    .map { row ->
                        SyncRemoteDoc(
                            id = row.id,
                            payload = EntityJsonCodec.encodeNote(row, spec.excludedColumns).toString(),
                            updatedAt = row.updatedAt.coerceAtLeast(1L),
                            deviceId = myDeviceId,
                            deleted = false
                        )
                    }
            }

            else -> emptyList()
        }
    }

    suspend fun readLocalMeta(tableName: String, id: String): LocalRowMeta {
        return when (tableName) {
            SyncTableRegistry.TABLE_CATEGORIES -> {
                val r = db.categoryDao().getCategoryById(id)
                if (r == null) LocalRowMeta(false) else LocalRowMeta(true, r.updatedAt, r.deviceId)
            }
            SyncTableRegistry.TABLE_SUPPLIERS -> {
                val r = db.supplierDao().getSupplierById(id)
                if (r == null) LocalRowMeta(false) else LocalRowMeta(true, r.updatedAt, r.deviceId)
            }
            SyncTableRegistry.TABLE_PRODUCTS -> {
                val r = db.productDao().getProductById(id)
                if (r == null) LocalRowMeta(false) else LocalRowMeta(true, r.updatedAt, r.deviceId)
            }
            SyncTableRegistry.TABLE_SERVICE_RECIPE_ITEMS -> {
                val r = db.serviceRecipeItemDao().getRecipeItemById(id)
                if (r == null) LocalRowMeta(false) else LocalRowMeta(true, r.updatedAt, r.deviceId)
            }
            SyncTableRegistry.TABLE_CUSTOMERS -> {
                val r = db.customerDao().getCustomerById(id)
                if (r == null) LocalRowMeta(false) else LocalRowMeta(true, r.updatedAt, r.deviceId)
            }
            SyncTableRegistry.TABLE_ACCOUNTS -> {
                val r = db.accountDao().getAccountById(id)
                if (r == null) LocalRowMeta(false) else LocalRowMeta(true, r.updatedAt, r.deviceId)
            }
            SyncTableRegistry.TABLE_USERS -> {
                val r = db.userDao().getUserById(id)
                if (r == null) LocalRowMeta(false) else LocalRowMeta(true, r.updatedAt, r.deviceId)
            }
            SyncTableRegistry.TABLE_STORE_SETTINGS -> {
                val r = db.storeSettingsDao().getSettings()
                if (r == null) LocalRowMeta(false) else LocalRowMeta(true, r.updatedAt, r.deviceId)
            }
            SyncTableRegistry.TABLE_NOTES -> {
                val r = db.noteDao().getNoteById(id)
                if (r == null) LocalRowMeta(false) else LocalRowMeta(true, r.updatedAt, r.deviceId)
            }
            else -> LocalRowMeta(false)
        }
    }

    suspend fun applyRemoteUpsert(spec: SyncTableSpec, doc: SyncRemoteDoc) {
        if (doc.payload.isBlank()) return
        val obj = JSONObject(doc.payload)
        if (!obj.has("id") && spec.tableName != SyncTableRegistry.TABLE_STORE_SETTINGS) {
            obj.put("id", doc.id)
        }

        when (spec.tableName) {
            SyncTableRegistry.TABLE_CATEGORIES -> {
                val existing = db.categoryDao().getCategoryById(doc.id)
                val decoded = EntityJsonCodec.decodeCategory(obj, existing, spec.excludedColumns)
                    .copy(updatedAt = doc.updatedAt, deviceId = doc.deviceId)
                db.categoryDao().upsertCategory(decoded)
            }

            SyncTableRegistry.TABLE_SUPPLIERS -> {
                val existing = db.supplierDao().getSupplierById(doc.id)
                val decoded = EntityJsonCodec.decodeSupplier(obj, existing, spec.excludedColumns)
                    .copy(updatedAt = doc.updatedAt, deviceId = doc.deviceId)
                db.supplierDao().upsertSupplier(decoded)
            }

            SyncTableRegistry.TABLE_PRODUCTS -> {
                val existing = db.productDao().getProductById(doc.id)
                val decoded = EntityJsonCodec.decodeProduct(obj, existing, spec.excludedColumns)
                    .copy(updatedAt = doc.updatedAt, deviceId = doc.deviceId)
                db.productDao().upsertProduct(decoded)
            }

            SyncTableRegistry.TABLE_SERVICE_RECIPE_ITEMS -> {
                val existing = db.serviceRecipeItemDao().getRecipeItemById(doc.id)
                val decoded = EntityJsonCodec.decodeServiceRecipeItem(obj, existing, spec.excludedColumns)
                    .copy(updatedAt = doc.updatedAt, deviceId = doc.deviceId)
                db.serviceRecipeItemDao().upsertRecipeItem(decoded)
            }

            SyncTableRegistry.TABLE_CUSTOMERS -> {
                val existing = db.customerDao().getCustomerById(doc.id)
                val decoded = EntityJsonCodec.decodeCustomer(obj, existing, spec.excludedColumns)
                    .copy(updatedAt = doc.updatedAt, deviceId = doc.deviceId)
                db.customerDao().upsertCustomer(decoded)
            }

            SyncTableRegistry.TABLE_ACCOUNTS -> {
                val existing = db.accountDao().getAccountById(doc.id)
                val decoded = EntityJsonCodec.decodeAccount(obj, existing, spec.excludedColumns)
                    .copy(updatedAt = doc.updatedAt, deviceId = doc.deviceId)
                db.accountDao().upsertAccount(decoded)
            }

            SyncTableRegistry.TABLE_USERS -> {
                val existing = db.userDao().getUserById(doc.id)
                val decoded = EntityJsonCodec.decodeUserForSync(
                    obj = obj,
                    existing = existing,
                    excludedFields = spec.excludedColumns,
                    overrideDeviceId = doc.deviceId
                ).copy(updatedAt = doc.updatedAt, deviceId = doc.deviceId)
                db.userDao().upsertUser(decoded)
            }

            SyncTableRegistry.TABLE_STORE_SETTINGS -> {
                val existing = db.storeSettingsDao().getSettings()
                val decoded = EntityJsonCodec.decodeStoreSettings(obj, existing, spec.excludedColumns)
                    .copy(id = 1, updatedAt = doc.updatedAt, deviceId = doc.deviceId)
                db.storeSettingsDao().upsertSettings(decoded)
            }

            SyncTableRegistry.TABLE_NOTES -> {
                val existing = db.noteDao().getNoteById(doc.id)
                val decoded = EntityJsonCodec.decodeNote(obj, existing, spec.excludedColumns)
                    .copy(updatedAt = doc.updatedAt, deviceId = doc.deviceId)
                db.noteDao().upsertNote(decoded)
            }
        }
    }

    suspend fun applyRemoteDeleteSafe(tableName: String, id: String): RemoteDeleteOutcome {
        return when (tableName) {
            SyncTableRegistry.TABLE_PRODUCTS -> {
                val existing = db.productDao().getProductById(id) ?: return RemoteDeleteOutcome.NOT_FOUND
                val refs = db.productDao().getSaleItemCountForProduct(existing.id) +
                    db.productDao().getPurchaseItemCountForProduct(existing.id) +
                    db.productDao().getReturnItemCountForProduct(existing.id) +
                    db.productDao().getOrderItemCountForProduct(existing.id) +
                    db.productDao().getStockMovementCountForProduct(existing.id) +
                    db.productDao().getMaterialUsageCount(existing.id) +
                    db.productDao().getServiceRecipeUsageCount(existing.id) +
                    queryCount("SELECT COUNT(*) FROM `inventory_count_items` WHERE `productId` = ?", existing.id)
                if (refs > 0) return RemoteDeleteOutcome.FK_BLOCKED
                db.productDao().deleteProductById(existing.id)
                RemoteDeleteOutcome.DELETED
            }

            SyncTableRegistry.TABLE_CATEGORIES -> {
                val existing = db.categoryDao().getCategoryById(id) ?: return RemoteDeleteOutcome.NOT_FOUND
                val refs = queryCount("SELECT COUNT(*) FROM `products` WHERE `categoryId` = ?", existing.id) +
                    queryCount("SELECT COUNT(*) FROM `categories` WHERE `parentId` = ?", existing.id)
                if (refs > 0) return RemoteDeleteOutcome.FK_BLOCKED
                db.categoryDao().deleteCategoryById(existing.id)
                RemoteDeleteOutcome.DELETED
            }

            SyncTableRegistry.TABLE_CUSTOMERS -> {
                val existing = db.customerDao().getCustomerById(id) ?: return RemoteDeleteOutcome.NOT_FOUND
                val refs = db.customerDao().getSaleCountForCustomer(existing.id) +
                    db.customerDao().getReturnCountForCustomer(existing.id) +
                    queryCount("SELECT COUNT(*) FROM `customer_ledger` WHERE `customerId` = ?", existing.id) +
                    queryCount("SELECT COUNT(*) FROM `orders` WHERE `customerId` = ?", existing.id)
                if (refs > 0) return RemoteDeleteOutcome.FK_BLOCKED
                db.customerDao().deleteCustomerById(existing.id)
                RemoteDeleteOutcome.DELETED
            }

            SyncTableRegistry.TABLE_SUPPLIERS -> {
                val existing = db.supplierDao().getSupplierById(id) ?: return RemoteDeleteOutcome.NOT_FOUND
                val refs = db.supplierDao().getPurchaseCountForSupplier(existing.id) +
                    db.supplierDao().getReturnCountForSupplier(existing.id) +
                    queryCount("SELECT COUNT(*) FROM `supplier_ledger` WHERE `supplierId` = ?", existing.id) +
                    queryCount("SELECT COUNT(*) FROM `products` WHERE `supplierId` = ?", existing.id)
                if (refs > 0) return RemoteDeleteOutcome.FK_BLOCKED
                db.supplierDao().deleteSupplierById(existing.id)
                RemoteDeleteOutcome.DELETED
            }

            SyncTableRegistry.TABLE_ACCOUNTS -> {
                val existing = db.accountDao().getAccountById(id) ?: return RemoteDeleteOutcome.NOT_FOUND
                if (existing.isDefault || existing.id == "acc_cash") return RemoteDeleteOutcome.FK_BLOCKED
                val refs = queryCount(
                    "SELECT COUNT(*) FROM `financial_transactions` WHERE `accountId` = ? OR `targetAccountId` = ?",
                    existing.id,
                    existing.id
                ) + queryCount("SELECT COUNT(*) FROM `sales` WHERE `accountId` = ?", existing.id) +
                    queryCount("SELECT COUNT(*) FROM `purchases` WHERE `accountId` = ?", existing.id) +
                    queryCount("SELECT COUNT(*) FROM `expenses` WHERE `accountId` = ?", existing.id) +
                    queryCount("SELECT COUNT(*) FROM `incomes` WHERE `accountId` = ?", existing.id)
                if (refs > 0) return RemoteDeleteOutcome.FK_BLOCKED
                db.accountDao().deleteAccountById(existing.id)
                RemoteDeleteOutcome.DELETED
            }

            SyncTableRegistry.TABLE_USERS -> {
                val existing = db.userDao().getUserById(id) ?: return RemoteDeleteOutcome.NOT_FOUND
                val refs = db.saleDao().getSalesCountByUser(existing.id) +
                    db.auditLogDao().getLogsCountByUser(existing.id)
                if (refs > 0) return RemoteDeleteOutcome.FK_BLOCKED
                db.userDao().deleteUserById(existing.id)
                RemoteDeleteOutcome.DELETED
            }

            SyncTableRegistry.TABLE_SERVICE_RECIPE_ITEMS -> {
                val existing = db.serviceRecipeItemDao().getRecipeItemById(id)
                    ?: return RemoteDeleteOutcome.NOT_FOUND
                db.serviceRecipeItemDao().deleteRecipeItemById(existing.id)
                RemoteDeleteOutcome.DELETED
            }

            SyncTableRegistry.TABLE_STORE_SETTINGS -> {
                // إعدادات المتجر سجل وحيد (id = 1) ولا يُحذف أبداً
                RemoteDeleteOutcome.FK_BLOCKED
            }

            SyncTableRegistry.TABLE_NOTES -> {
                val existing = db.noteDao().getNoteById(id) ?: return RemoteDeleteOutcome.NOT_FOUND
                db.noteDao().deleteNotePermanently(existing.id)
                RemoteDeleteOutcome.DELETED
            }

            else -> RemoteDeleteOutcome.NOT_FOUND
        }
    }

    /**
     * يفرّغ البيانات التجارية المحلية (التشغيلية والأساسية) قبل تنزيل بيانات المتجر للجهاز الثانوي،
     * مع الإبقاء على `deviceId` في `sync_state` ووقف مشغّلات التغيير أثناء المسح.
     */
    suspend fun wipeLocalBusinessDataForSecondaryJoin() {
        db.withTransaction {
            db.syncDao().setApplyingRemote(true)
            try {
                db.saleDao().deleteAllSaleItems()
                db.saleDao().deleteAllSales()
                db.purchaseDao().deleteAllPurchaseItems()
                db.purchaseDao().deleteAllPurchases()
                db.returnDao().deleteAllReturnItems()
                db.returnDao().deleteAllReturns()
                db.shipmentDao().deleteAllShipments()
                db.orderItemMaterialDao().deleteAll()
                db.orderDao().deleteAllOrderItems()
                db.orderDao().deleteAllOrders()
                db.stockMovementDao().deleteAllStockMovements()
                db.inventoryCountDao().deleteAllInventoryCountItems()
                db.inventoryCountDao().deleteAllInventoryCounts()
                db.accountDao().deleteAllTransactions()
                db.expenseDao().deleteAllExpenses()
                db.incomeDao().deleteAllIncomes()
                db.saleItemMaterialDao().deleteAll()
                db.serviceRecipeItemDao().deleteAll()
                db.customerLedgerDao().deleteAll()
                db.supplierLedgerDao().deleteAll()
                db.auditLogDao().deleteAllAuditLogs()
                db.noteDao().deleteAll()
                db.productDao().deleteAllProducts()
                db.categoryDao().deleteAllCategories()
                db.customerDao().deleteAllCustomers()
                db.supplierDao().deleteAllSuppliers()
                db.accountDao().deleteAllAccounts()
                db.userDao().deleteAllUsers()

                db.syncDao().deleteAllTombstones()
                db.syncDao().deleteStateByPrefix("push_cursor_")
                db.syncDao().deleteStateByPrefix("pull_cursor_")
                db.syncDao().deleteStateByPrefix("last_pull_server_ts_")
            } finally {
                db.syncDao().setApplyingRemote(false)
            }
        }
    }

    suspend fun getTableStats(myDeviceId: String, isPrimary: Boolean): List<SyncTableStats> {
        val result = mutableListOf<SyncTableStats>()
        for (spec in SyncTableRegistry.TABLES) {
            val localCount = queryCount("SELECT COUNT(*) FROM `${spec.tableName}`")
            val pushCursor = db.syncDao().getStateLong(SyncTableRegistry.pushCursorKey(spec.tableName), 0L)
            val pullCursor = db.syncDao().getStateLong(SyncTableRegistry.pullCursorKey(spec.tableName), 0L)

            val pendingCount = if (!isPrimary && spec.primaryWriteOnly) {
                0
            } else {
                val pendingRows = queryCount(
                    "SELECT COUNT(*) FROM `${spec.tableName}` WHERE `updatedAt` > ? AND (`deviceId` IS NULL OR `deviceId` = '' OR `deviceId` = ?)",
                    pushCursor,
                    myDeviceId
                )
                val pendingTombstones = db.syncDao().getTombstonesForTable(spec.tableName)
                    .count { it.deviceId.isNullOrBlank() || it.deviceId == myDeviceId }
                pendingRows + pendingTombstones
            }

            result.add(
                SyncTableStats(
                    tableName = spec.tableName,
                    labelAr = spec.labelAr,
                    localCount = localCount,
                    pendingUploadCount = pendingCount,
                    lastSyncedAt = maxOf(pushCursor, pullCursor)
                )
            )
        }
        return result
    }

    suspend fun getPendingRowIdsByTable(
        tables: Set<String>,
        myDeviceId: String,
        isPrimary: Boolean
    ): Map<String, Set<String>> {
        val map = linkedMapOf<String, Set<String>>()
        for (spec in SyncTableRegistry.TABLES) {
            if (spec.tableName !in tables) continue
            if (!isPrimary && spec.primaryWriteOnly) {
                map[spec.tableName] = emptySet()
                continue
            }
            val pushCursor = db.syncDao().getStateLong(SyncTableRegistry.pushCursorKey(spec.tableName), 0L)
            val ids = linkedSetOf<String>()
            db.openHelper.readableDatabase.query(
                "SELECT CAST(`id` AS TEXT) FROM `${spec.tableName}` WHERE `updatedAt` > ? AND (`deviceId` IS NULL OR `deviceId` = '' OR `deviceId` = ?)",
                arrayOf<Any>(pushCursor, myDeviceId)
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    ids.add(cursor.getString(0))
                }
            }
            map[spec.tableName] = ids
        }
        return map
    }

    private fun queryCount(sql: String, vararg args: Any): Int {
        return try {
            db.openHelper.readableDatabase.query(sql, args).use { cursor ->
                if (cursor.moveToFirst()) cursor.getInt(0) else 0
            }
        } catch (_: Throwable) {
            0
        }
    }
}
