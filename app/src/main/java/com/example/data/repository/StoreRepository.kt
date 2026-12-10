package com.example.data.repository

import androidx.room.withTransaction
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.util.DuplicateGuard
import com.example.util.InvoiceNumbering
import com.example.util.round2
import com.example.util.SecurityUtils
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import kotlin.math.abs

typealias DuplicateEntityException = com.example.util.DuplicateEntityException

class StoreRepository(
    private val db: AppDatabase,
    private val deviceIndexProvider: () -> Int = { 0 }
) {

    private fun currentDeviceIndex(): Int = deviceIndexProvider().coerceIn(
        InvoiceNumbering.MIN_DEVICE_INDEX,
        InvoiceNumbering.MAX_DEVICE_INDEX
    )

    private suspend fun allocateNextFreeSaleNumber(deviceIdx: Int): Long {
        val maxInRange = db.saleDao().getMaxInvoiceNumberInRange(
            InvoiceNumbering.rangeStart(deviceIdx),
            InvoiceNumbering.normalRangeEnd(deviceIdx)
        )
        var candidate = InvoiceNumbering.nextNumber(deviceIdx, maxInRange, 1000L)
        val rangeLimit = InvoiceNumbering.rangeEnd(deviceIdx)
        while (db.saleDao().getSaleByInvoiceNumber(candidate) != null) {
            candidate++
            if (candidate > rangeLimit) {
                throw IllegalStateException("نفدت الأرقام المتاحة لنطاق الجهاز #$deviceIdx")
            }
        }
        return candidate
    }

    private suspend fun allocateNextFreeReturnNumber(deviceIdx: Int): Long {
        val maxInRange = db.returnDao().getMaxReturnNumberInRange(
            InvoiceNumbering.rangeStart(deviceIdx),
            InvoiceNumbering.normalRangeEnd(deviceIdx)
        )
        var candidate = InvoiceNumbering.nextNumber(deviceIdx, maxInRange, 8000L)
        val rangeLimit = InvoiceNumbering.rangeEnd(deviceIdx)
        while (db.returnDao().getReturnByNumber(candidate) != null) {
            candidate++
            if (candidate > rangeLimit) {
                throw IllegalStateException("نفدت أرقام المرتجعات المتاحة لنطاق الجهاز #$deviceIdx")
            }
        }
        return candidate
    }

    var onUserBiometricInvalidated: ((String) -> Unit)? = null
    var onAllBiometricsReset: (() -> Unit)? = null

    val allProducts: Flow<List<ProductEntity>> = db.productDao().getAllProducts()
    val activeProducts: Flow<List<ProductEntity>> = db.productDao().getActiveProducts()
    val lowStockProducts: Flow<List<ProductEntity>> = db.productDao().getLowStockProducts()
    val outOfStockProducts: Flow<List<ProductEntity>> = db.productDao().getOutOfStockProducts()
    val allCategories: Flow<List<CategoryEntity>> = db.categoryDao().getAllCategories()
    val allCustomers: Flow<List<CustomerEntity>> = db.customerDao().getAllCustomers()
    val activeCustomers: Flow<List<CustomerEntity>> = db.customerDao().getActiveCustomers()
    val inactiveCustomers: Flow<List<CustomerEntity>> = db.customerDao().getInactiveCustomers()
    val customersWithDebt: Flow<List<CustomerEntity>> = db.customerDao().getCustomersWithDebt()
    val allSuppliers: Flow<List<SupplierEntity>> = db.supplierDao().getAllSuppliers()
    val activeSuppliers: Flow<List<SupplierEntity>> = db.supplierDao().getActiveSuppliers()
    val inactiveSuppliers: Flow<List<SupplierEntity>> = db.supplierDao().getInactiveSuppliers()
    val allAccounts: Flow<List<AccountEntity>> = db.accountDao().getAllAccounts()
    val allSales: Flow<List<SaleEntity>> = db.saleDao().getAllSales()
    val allSaleItems: Flow<List<SaleItemEntity>> = db.saleDao().getAllSaleItems()
    val allPurchases: Flow<List<PurchaseEntity>> = db.purchaseDao().getAllPurchases()
    val allReturns: Flow<List<ReturnEntity>> = db.returnDao().getAllReturns()
    val allReturnItems: Flow<List<ReturnItemEntity>> = db.returnDao().getAllReturnItems()
    val allExpenses: Flow<List<ExpenseEntity>> = db.expenseDao().getAllExpenses()
    val allIncomes: Flow<List<IncomeEntity>> = db.incomeDao().getAllIncomes()
    val allStockMovements: Flow<List<StockMovementEntity>> = db.stockMovementDao().getAllMovements()
    val allAuditLogs: Flow<List<AuditLogEntity>> = db.auditLogDao().getAllLogs()
    val allUsers: Flow<List<UserEntity>> = db.userDao().getAllUsers()
    val allOrders: Flow<List<OrderEntity>> = db.orderDao().getAllOrders()
    val pendingOrdersCount: Flow<Int?> = db.orderDao().getPendingOrdersCount()
    val allShipments: Flow<List<ShipmentEntity>> = db.shipmentDao().getAllShipments()
    val storeSettings: Flow<StoreSettingsEntity?> = db.storeSettingsDao().getSettingsFlow()
    val allMaterials: Flow<List<ProductEntity>> = db.productDao().getAllMaterials()
    val activeMaterials: Flow<List<ProductEntity>> = db.productDao().getActiveMaterials()
    val sellableItems: Flow<List<ProductEntity>> = db.productDao().getSellableItems()
    val consumedMaterials: Flow<List<SaleItemMaterialEntity>> = db.saleItemMaterialDao().getAllConsumedMaterials()

    // Aggregates
    val totalInventoryCost: Flow<Double?> = db.productDao().getTotalInventoryCostValue()
    val totalInventoryRetail: Flow<Double?> = db.productDao().getTotalInventoryRetailValue()
    val inventoryTotals: Flow<com.example.data.local.dao.InventoryTotals> = db.productDao().getInventoryTotals()
    val totalCustomerDebt: Flow<Double?> = db.customerDao().getTotalCustomerDebt()
    val receivablesTotal: Flow<Double> = db.customerDao().getReceivablesTotal()
    val customerCreditsTotal: Flow<Double> = db.customerDao().getCustomerCreditsTotal()
    val totalSupplierDebt: Flow<Double?> = db.supplierDao().getTotalSupplierDebt()
    val payablesTotal: Flow<Double> = db.supplierDao().getPayablesTotal()
    val supplierAdvancesTotal: Flow<Double> = db.supplierDao().getSupplierAdvancesTotal()
    val totalAccountsBalance: Flow<Double?> = db.accountDao().getTotalAccountsBalance()
    val totalBalance: Flow<Double> = db.accountDao().getTotalBalance()
    val allTransactions: Flow<List<FinancialTransactionEntity>> = db.accountDao().getAllTransactions()
    val recentSales: Flow<List<SaleEntity>> = db.saleDao().getRecentSales(4)
    val totalSalesCount: Flow<Int> = db.saleDao().getTotalSalesCountFlow()
    val totalPurchasesCount: Flow<Int> = db.purchaseDao().getTotalPurchasesCountFlow()
    val totalExpensesCount: Flow<Int> = db.expenseDao().getTotalExpensesCountFlow()
    val totalIncomesCount: Flow<Int> = db.incomeDao().getTotalIncomesCountFlow()
    val totalTransactionsCount: Flow<Int> = db.accountDao().getTotalTransactionsCountFlow()

    fun getSalesBetween(startTime: Long, endTime: Long): Flow<List<SaleEntity>> =
        db.saleDao().getSalesBetween(startTime, endTime)
    suspend fun getSalesBetweenSync(startTime: Long, endTime: Long): List<SaleEntity> =
        db.saleDao().getSalesBetweenSync(startTime, endTime)

    fun getSaleItemsForSalesBetween(startTime: Long, endTime: Long): Flow<List<SaleItemEntity>> =
        db.saleDao().getSaleItemsForSalesBetween(startTime, endTime)
    suspend fun getSaleItemsForSalesBetweenSync(startTime: Long, endTime: Long): List<SaleItemEntity> =
        db.saleDao().getSaleItemsForSalesBetweenSync(startTime, endTime)

    fun getReturnsBetween(startTime: Long, endTime: Long): Flow<List<ReturnEntity>> =
        db.returnDao().getReturnsBetween(startTime, endTime)
    suspend fun getReturnsBetweenSync(startTime: Long, endTime: Long): List<ReturnEntity> =
        db.returnDao().getReturnsBetweenSync(startTime, endTime)

    fun getReturnItemsForReturnsBetween(startTime: Long, endTime: Long): Flow<List<ReturnItemEntity>> =
        db.returnDao().getReturnItemsForReturnsBetween(startTime, endTime)
    suspend fun getReturnItemsForReturnsBetweenSync(startTime: Long, endTime: Long): List<ReturnItemEntity> =
        db.returnDao().getReturnItemsForReturnsBetweenSync(startTime, endTime)

    fun getExpensesBetween(startTime: Long, endTime: Long): Flow<List<ExpenseEntity>> =
        db.expenseDao().getExpensesBetween(startTime, endTime)
    suspend fun getExpensesBetweenSync(startTime: Long, endTime: Long): List<ExpenseEntity> =
        db.expenseDao().getExpensesBetweenSync(startTime, endTime)

    fun getIncomesBetween(startTime: Long, endTime: Long): Flow<List<IncomeEntity>> =
        db.incomeDao().getIncomesBetween(startTime, endTime)
    suspend fun getIncomesBetweenSync(startTime: Long, endTime: Long): List<IncomeEntity> =
        db.incomeDao().getIncomesBetweenSync(startTime, endTime)

    fun getPurchasesBetween(startTime: Long, endTime: Long): Flow<List<PurchaseEntity>> =
        db.purchaseDao().getPurchasesBetween(startTime, endTime)
    suspend fun getPurchasesBetweenSync(startTime: Long, endTime: Long): List<PurchaseEntity> =
        db.purchaseDao().getPurchasesBetweenSync(startTime, endTime)

    fun getSalesHistoryPaged(query: String, limit: Int): Flow<List<SaleEntity>> =
        db.saleDao().getSalesHistoryPaged(query, limit, InvoiceNumbering.parse(query))
    fun getSalesHistoryMatchingCount(query: String): Flow<Int> =
        db.saleDao().getSalesHistoryMatchingCount(query, InvoiceNumbering.parse(query))

    fun getCustomerSalesPaged(customerId: String, customerName: String, customerPhone: String, query: String, limit: Int): Flow<List<SaleEntity>> =
        db.saleDao().getCustomerSalesPaged(customerId, customerName, customerPhone, query, limit, InvoiceNumbering.parse(query))
    fun getCustomerSalesMatchingCount(customerId: String, customerName: String, customerPhone: String, query: String): Flow<Int> =
        db.saleDao().getCustomerSalesMatchingCount(customerId, customerName, customerPhone, query, InvoiceNumbering.parse(query))

    fun getPurchasesHistoryPaged(query: String, limit: Int): Flow<List<PurchaseEntity>> =
        db.purchaseDao().getPurchasesHistoryPaged(query, limit, InvoiceNumbering.parse(query))
    fun getPurchasesHistoryMatchingCount(query: String): Flow<Int> =
        db.purchaseDao().getPurchasesHistoryMatchingCount(query, InvoiceNumbering.parse(query))
    fun getSupplierPurchasesPaged(supplierId: String, limit: Int): Flow<List<PurchaseEntity>> =
        db.purchaseDao().getSupplierPurchasesPaged(supplierId, limit)
    fun getSupplierPurchasesMatchingCount(supplierId: String): Flow<Int> =
        db.purchaseDao().getSupplierPurchasesMatchingCount(supplierId)

    fun getReturnsHistoryPaged(query: String, limit: Int): Flow<List<ReturnEntity>> =
        db.returnDao().getReturnsHistoryPaged(query, limit, InvoiceNumbering.parse(query))
    fun getReturnsHistoryMatchingCount(query: String): Flow<Int> =
        db.returnDao().getReturnsHistoryMatchingCount(query, InvoiceNumbering.parse(query))

    fun getExpensesHistoryPaged(query: String, limit: Int): Flow<List<ExpenseEntity>> =
        db.expenseDao().getExpensesHistoryPaged(query, limit)
    fun getExpensesHistoryMatchingCount(query: String): Flow<Int> =
        db.expenseDao().getExpensesHistoryMatchingCount(query)

    fun getIncomesHistoryPaged(query: String, limit: Int): Flow<List<IncomeEntity>> =
        db.incomeDao().getIncomesHistoryPaged(query, limit)
    fun getIncomesHistoryMatchingCount(query: String): Flow<Int> =
        db.incomeDao().getIncomesHistoryMatchingCount(query)

    fun getCumulativeTotalsByTypeUntil(endTime: Long): Flow<List<com.example.data.local.dao.TransactionTypeTotal>> =
        db.accountDao().getCumulativeTotalsByTypeUntil(endTime)
    suspend fun getCumulativeTotalsByTypeUntilSync(endTime: Long): List<com.example.data.local.dao.TransactionTypeTotal> =
        db.accountDao().getCumulativeTotalsByTypeUntilSync(endTime)

    fun getTransactionsBetween(startTime: Long, endTime: Long): Flow<List<FinancialTransactionEntity>> =
        db.accountDao().getTransactionsBetween(startTime, endTime)
    suspend fun getTransactionsBetweenSync(startTime: Long, endTime: Long): List<FinancialTransactionEntity> =
        db.accountDao().getTransactionsBetweenSync(startTime, endTime)

    fun getActivityTransactionsPaged(typeFilter: String, query: String, limit: Int): Flow<List<FinancialTransactionEntity>> =
        db.accountDao().getActivityTransactionsPaged(typeFilter, query, limit)
    fun getActivityTransactionsMatchingCount(typeFilter: String, query: String): Flow<Int> =
        db.accountDao().getActivityTransactionsMatchingCount(typeFilter, query)

    fun searchProducts(query: String): Flow<List<ProductEntity>> = db.productDao().searchProducts(query)
    fun searchCustomers(query: String): Flow<List<CustomerEntity>> = db.customerDao().searchCustomers(query)
    fun searchSuppliers(query: String): Flow<List<SupplierEntity>> = db.supplierDao().searchSuppliers(query)

    fun getRecipeForService(serviceId: String): Flow<List<ServiceRecipeItemEntity>> =
        db.serviceRecipeItemDao().getRecipeForService(serviceId)

    suspend fun getRecipeForServiceSync(serviceId: String): List<ServiceRecipeItemEntity> =
        db.serviceRecipeItemDao().getRecipeForServiceSync(serviceId)

    suspend fun getMaterialsForSale(saleId: String): List<SaleItemMaterialEntity> =
        db.saleItemMaterialDao().getMaterialsForSale(saleId)

    suspend fun getActiveMaterialsSync(): List<ProductEntity> =
        db.productDao().getMaterialsSync()

    suspend fun getProductById(id: String) = db.productDao().getProductById(id)
    suspend fun getProductByBarcode(barcode: String) = db.productDao().getProductByBarcode(barcode)
    suspend fun getSaleById(id: String) = db.saleDao().getSaleById(id)
    suspend fun getSaleItems(saleId: String) = db.saleDao().getItemsForSaleSync(saleId)
    suspend fun getPurchaseById(id: String) = db.purchaseDao().getPurchaseById(id)
    suspend fun getPurchaseItems(purchaseId: String) = db.purchaseDao().getItemsForPurchaseSync(purchaseId)
    suspend fun getCustomerById(id: String) = db.customerDao().getCustomerById(id)
    suspend fun getSupplierById(id: String) = db.supplierDao().getSupplierById(id)
    suspend fun getSettings() = db.storeSettingsDao().getSettings() ?: StoreSettingsEntity().also {
        db.storeSettingsDao().updateSettings(it)
    }

    suspend fun updateSettings(settings: StoreSettingsEntity, currentUser: UserEntity?) {
        requireAuthorizedActor(currentUser, Permissions.SETTINGS_EDIT, "تعديل إعدادات المتجر")
        db.storeSettingsDao().updateSettings(settings)
    }

    // Permission Enforcement
    fun requirePermission(actor: UserEntity, permission: String, actionName: String) {
        if (!actor.hasPermission(permission)) {
            val roleName = UserRole.getArabicNameFor(actor.role)
            throw SecurityException("عفواً، لا تملك صلاحية ($actionName). دورك الحالي ($roleName) لا يسمح بهذه العملية.")
        }
    }

    private fun requireAuthorizedActor(actor: UserEntity?, permission: String, actionName: String): UserEntity {
        val validActor = actor ?: throw SecurityException("يجب تسجيل الدخول أولاً لتنفيذ عملية: $actionName")
        requirePermission(validActor, permission, actionName)
        return validActor
    }

    private suspend fun rejectPrivilegeEscalation(actor: UserEntity, details: String): Nothing {
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = actor.id,
                userName = actor.fullName,
                action = "محاولة رفع صلاحيات مرفوضة",
                details = details
            )
        )
        throw SecurityException(details)
    }

    private suspend fun validateUserPrivilegeEscalation(
        actor: UserEntity,
        user: UserEntity,
        existing: UserEntity?,
        isNew: Boolean
    ) {
        val targetPerms = user.getEffectivePermissions()
        val existingPerms = existing?.getEffectivePermissions() ?: emptySet()

        if (actor.role != UserRole.ADMIN.name) {
            if (!isNew && existing?.role == UserRole.ADMIN.name) {
                rejectPrivilegeEscalation(
                    actor,
                    "رفض أمني: غير المدير العام (ADMIN) لا يملك صلاحية تعديل حساب مدير عام (${existing.fullName})"
                )
            }

            if (user.role == UserRole.ADMIN.name) {
                rejectPrivilegeEscalation(
                    actor,
                    "رفض أمني: فقط المدير العام (ADMIN) يستطيع إنشاء أو تعيين دور مدير عام (ADMIN)"
                )
            }

            if (!isNew && existing != null && existing.id == actor.id) {
                val addedSelfPerms = targetPerms - existingPerms
                if (addedSelfPerms.isNotEmpty() || (user.isActive && !existing.isActive)) {
                    rejectPrivilegeEscalation(
                        actor,
                        "رفض أمني: لا يمكن للمستخدم زيادة صلاحيات حسابه الشخصي (${addedSelfPerms.joinToString(", ")})"
                    )
                }
            }

            val newlyGranted = if (isNew) targetPerms else (targetPerms - existingPerms)
            val adminOnlyTargets = if (!isNew && existing != null && existing.id == actor.id) {
                newlyGranted.intersect(Permissions.ADMIN_ONLY_GRANT_PERMISSIONS)
            } else {
                targetPerms.intersect(Permissions.ADMIN_ONLY_GRANT_PERMISSIONS)
            }
            if (adminOnlyTargets.isNotEmpty()) {
                rejectPrivilegeEscalation(
                    actor,
                    "رفض أمني: فقط المدير العام (ADMIN) يستطيع منح الصلاحيات السيادية أو الحذف (${adminOnlyTargets.joinToString(", ")})"
                )
            }

            val unownedPerms = targetPerms.filter { !actor.hasPermission(it) }
            if (unownedPerms.isNotEmpty()) {
                rejectPrivilegeEscalation(
                    actor,
                    "رفض أمني: لا يمكنك منح صلاحيات لا تملكها في حسابك (${unownedPerms.joinToString(", ")})"
                )
            }
        }
    }

    // User Operations with Security & Protection
    suspend fun saveUser(
        user: UserEntity,
        newPin: String?,
        isNew: Boolean,
        currentUser: UserEntity?
    ) {
        val actor = requireAuthorizedActor(currentUser, Permissions.USERS_MANAGE, "إدارة المستخدمين")
        val existingBeforeTx = if (!isNew) {
            db.userDao().getUserById(user.id) ?: throw IllegalArgumentException("المستخدم غير موجود")
        } else {
            null
        }

        validateUserPrivilegeEscalation(actor, user, existingBeforeTx, isNew)

        val normalizedPermissionsString = if (user.role == UserRole.ADMIN.name) {
            Permissions.getAllPermissions().joinToString(",")
        } else {
            user.getEffectivePermissions().joinToString(",")
        }

        db.withTransaction {
            val targetUser = if (isNew) {
                val pinToUse = if (!newPin.isNullOrBlank()) newPin.trim() else "1234"
                val salt = SecurityUtils.generateSalt()
                val hash = SecurityUtils.hashPin(pinToUse, salt)
                user.copy(
                    pinCode = "", // Never store plaintext PIN
                    pinSalt = salt,
                    pinHash = hash,
                    mustChangePin = (pinToUse == "1234"),
                    permissions = normalizedPermissionsString
                )
            } else {
                val existing = db.userDao().getUserById(user.id) ?: throw IllegalArgumentException("المستخدم غير موجود")

                // Protection: Check last active admin
                if (existing.role == UserRole.ADMIN.name && existing.isActive) {
                    if (user.role != UserRole.ADMIN.name || !user.isActive) {
                        val activeAdmins = db.userDao().getActiveAdminCount()
                        if (activeAdmins <= 1) {
                            throw IllegalStateException("لا يمكن تعطيل أو تخفيض رتبة آخر مدير نشط في النظام")
                        }
                    }
                }

                var updatedSalt = existing.pinSalt
                var updatedHash = existing.pinHash
                var mustChange = existing.mustChangePin

                if (!newPin.isNullOrBlank()) {
                    val salt = SecurityUtils.generateSalt()
                    val hash = SecurityUtils.hashPin(newPin.trim(), salt)
                    updatedSalt = salt
                    updatedHash = hash
                    mustChange = true // Admin reset forces PIN change
                }

                val now = System.currentTimeMillis()
                user.copy(
                    pinCode = "",
                    pinSalt = updatedSalt,
                    pinHash = updatedHash,
                    mustChangePin = mustChange,
                    permissions = normalizedPermissionsString,
                    updatedAt = maxOf(now, existing.updatedAt + 1L)
                )
            }

            if (isNew) {
                db.userDao().insertUser(targetUser)
                db.auditLogDao().insertLog(
                    AuditLogEntity(
                        userId = actor.id,
                        userName = actor.fullName,
                        action = "إضافة مستخدم",
                        details = "إضافة مستخدم: ${targetUser.fullName} (${targetUser.role})"
                    )
                )
            } else {
                db.userDao().updateUser(targetUser)
                db.auditLogDao().insertLog(
                    AuditLogEntity(
                        userId = actor.id,
                        userName = actor.fullName,
                        action = "تعديل مستخدم",
                        details = "تعديل مستخدم: ${targetUser.fullName} (${targetUser.role})"
                    )
                )
                if (!targetUser.isActive || targetUser.mustChangePin || !newPin.isNullOrBlank()) {
                    onUserBiometricInvalidated?.invoke(targetUser.id)
                    com.example.core.security.BiometricSettingsManager.peekInstance()?.clearPatternForUser(targetUser.id)
                }
            }
        }
    }

    suspend fun deleteOrDeactivateUser(user: UserEntity, currentUser: UserEntity?) = db.withTransaction {
        requireAuthorizedActor(currentUser, Permissions.USERS_MANAGE, "حذف المستخدمين")

        if (user.id == currentUser?.id) {
            throw IllegalStateException("لا يمكن للمستخدم حذف حسابه الشخصي")
        }

        if (user.role == UserRole.ADMIN.name && user.isActive) {
            val activeAdmins = db.userDao().getActiveAdminCount()
            if (activeAdmins <= 1) {
                throw IllegalStateException("لا يمكن حذف آخر مدير نشط في النظام")
            }
        }

        if (currentUser?.role != UserRole.ADMIN.name && user.role == UserRole.ADMIN.name) {
            throw SecurityException("رفض أمني: غير المدير العام (ADMIN) لا يملك صلاحية حذف أو تعطيل حساب مدير عام")
        }

        val hasSales = db.saleDao().getSalesCountByUser(user.id) > 0
        val hasAudit = db.auditLogDao().getLogsCountByUser(user.id) > 0

        if (hasSales || hasAudit) {
            val now = System.currentTimeMillis()
            db.userDao().updateUser(user.copy(isActive = false, updatedAt = maxOf(now, user.updatedAt + 1L)))
            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = currentUser?.id ?: "",
                    userName = currentUser?.fullName ?: "المدير",
                    action = "تعطيل مستخدم",
                    details = "تم تعطيل حساب المستخدم ${user.fullName} لوجود سجلات مرتبطة به بدلاً من الحذف"
                )
            )
        } else {
            db.userDao().deleteUser(user)
            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = currentUser?.id ?: "",
                    userName = currentUser?.fullName ?: "المدير",
                    action = "حذف مستخدم",
                    details = "حذف المستخدم نهائياً: ${user.fullName}"
                )
            )
        }
        onUserBiometricInvalidated?.invoke(user.id)
        com.example.core.security.BiometricSettingsManager.peekInstance()?.clearPatternForUser(user.id)
    }

    suspend fun insertUser(user: UserEntity, currentUser: UserEntity?) {
        val actor = requireAuthorizedActor(currentUser, Permissions.USERS_MANAGE, "إضافة مستخدم")
        validateUserPrivilegeEscalation(actor, user, null, isNew = true)
        val normalizedPerms = if (user.role == UserRole.ADMIN.name) {
            Permissions.getAllPermissions().joinToString(",")
        } else {
            user.getEffectivePermissions().joinToString(",")
        }
        val userToInsert = if (user.pinHash.isBlank() && user.pinCode.isNotBlank()) {
            val salt = SecurityUtils.generateSalt()
            val hash = SecurityUtils.hashPin(user.pinCode, salt)
            user.copy(pinCode = "", pinSalt = salt, pinHash = hash, permissions = normalizedPerms)
        } else if (user.pinHash.isBlank()) {
            val salt = SecurityUtils.generateSalt()
            val hash = SecurityUtils.hashPin("1234", salt)
            user.copy(pinCode = "", pinSalt = salt, pinHash = hash, mustChangePin = true, permissions = normalizedPerms)
        } else {
            user.copy(pinCode = "", permissions = normalizedPerms)
        }
        db.userDao().insertUser(userToInsert)
        db.auditLogDao().insertLog(
            AuditLogEntity(userId = actor.id, userName = actor.fullName, action = "إضافة مستخدم", details = "اسم المستخدم: ${userToInsert.fullName} (${userToInsert.role})")
        )
    }

    suspend fun updateUser(user: UserEntity, currentUser: UserEntity?) {
        val actor = requireAuthorizedActor(currentUser, Permissions.USERS_MANAGE, "تعديل مستخدم")
        val existing = db.userDao().getUserById(user.id)
        validateUserPrivilegeEscalation(actor, user, existing, isNew = false)
        val normalizedPerms = if (user.role == UserRole.ADMIN.name) {
            Permissions.getAllPermissions().joinToString(",")
        } else {
            user.getEffectivePermissions().joinToString(",")
        }
        val now = System.currentTimeMillis()
        val updatedUser = user.copy(
            permissions = normalizedPerms,
            updatedAt = maxOf(now, (existing?.updatedAt ?: user.updatedAt) + 1L)
        )
        db.userDao().updateUser(updatedUser)
        db.auditLogDao().insertLog(
            AuditLogEntity(userId = actor.id, userName = actor.fullName, action = "تعديل مستخدم", details = "المستخدم: ${updatedUser.fullName}")
        )
        if (!updatedUser.isActive || updatedUser.mustChangePin) {
            onUserBiometricInvalidated?.invoke(updatedUser.id)
            com.example.core.security.BiometricSettingsManager.peekInstance()?.clearPatternForUser(updatedUser.id)
        }
    }

    suspend fun deleteUser(user: UserEntity, currentUser: UserEntity?) {
        val actor = requireAuthorizedActor(currentUser, Permissions.USERS_MANAGE, "حذف مستخدم")
        if (actor.role != UserRole.ADMIN.name && user.role == UserRole.ADMIN.name) {
            rejectPrivilegeEscalation(actor, "رفض أمني: غير المدير العام (ADMIN) لا يملك صلاحية حذف حساب مدير عام")
        }
        db.userDao().deleteUser(user)
        db.auditLogDao().insertLog(
            AuditLogEntity(userId = actor.id, userName = actor.fullName, action = "حذف مستخدم", details = "حذف: ${user.fullName}")
        )
        onUserBiometricInvalidated?.invoke(user.id)
        com.example.core.security.BiometricSettingsManager.peekInstance()?.clearPatternForUser(user.id)
    }

    // Category Operations
    suspend fun insertCategory(category: CategoryEntity, currentUser: UserEntity?) {
        requireAuthorizedActor(currentUser, Permissions.PRODUCTS_EDIT, "إضافة تصنيف")
        db.categoryDao().insertCategory(category)
    }

    suspend fun updateCategory(category: CategoryEntity, currentUser: UserEntity?) {
        requireAuthorizedActor(currentUser, Permissions.PRODUCTS_EDIT, "تعديل تصنيف")
        db.categoryDao().updateCategory(category)
    }

    suspend fun deleteCategory(category: CategoryEntity, currentUser: UserEntity?) {
        requireAuthorizedActor(currentUser, Permissions.PRODUCTS_EDIT, "حذف تصنيف")
        db.categoryDao().deleteCategory(category)
    }

    // Product / Item Operations
    suspend fun insertProduct(product: ProductEntity, currentUser: UserEntity?) {
        insertProductWithRecipe(product, emptyList(), currentUser)
    }

    suspend fun insertProductWithRecipe(
        newProduct: ProductEntity,
        recipe: List<ServiceRecipeItemEntity>,
        currentUser: UserEntity?
    ) = db.withTransaction {
        val actor = requireAuthorizedActor(currentUser, Permissions.PRODUCTS_EDIT, "إضافة صنف")
        val existingProducts = db.productDao().getAllProductsList()
        val autoSkuRegex = Regex("^SKU-\\d{3,}$")
        val product = if (
            newProduct.sku.trim().matches(autoSkuRegex) &&
            existingProducts.any { it.id != newProduct.id && DuplicateGuard.normalizeCode(it.sku) == DuplicateGuard.normalizeCode(newProduct.sku) }
        ) {
            var candidateSku: String
            do {
                candidateSku = "SKU-${(1000..99999).random()}"
            } while (existingProducts.any { it.id != newProduct.id && DuplicateGuard.normalizeCode(it.sku) == DuplicateGuard.normalizeCode(candidateSku) })
            newProduct.copy(sku = candidateSku)
        } else {
            newProduct
        }
        val existingSelf = existingProducts.firstOrNull { it.id == product.id }
        DuplicateGuard.validateProductUniqueness(product, existingProducts, isDeactivatingOnly = false)
        db.productDao().insertProduct(product)
        if (product.itemType == ItemType.SERVICE.name && recipe.isNotEmpty()) {
            val mapped = recipe.map { it.copy(serviceId = product.id) }
            db.serviceRecipeItemDao().insertRecipeItems(mapped)
        }
        if (existingSelf == null && product.itemType != ItemType.SERVICE.name && abs(product.currentStock) > 0.0001) {
            db.stockMovementDao().insertMovement(
                StockMovementEntity(
                    productId = product.id,
                    productName = product.name,
                    type = StockMovementType.INITIAL_STOCK.name,
                    quantityChange = product.currentStock,
                    remainingStockAfter = product.currentStock,
                    notes = "رصيد افتتاحي عند إضافة الصنف",
                    userId = actor.id,
                    referenceNumber = product.sku
                )
            )
        }
        val typeArabic = ItemType.fromString(product.itemType).getArabicName()
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = actor.id,
                userName = actor.fullName,
                action = "إضافة $typeArabic",
                details = "${product.name} (نوع: $typeArabic - سعر: ${product.sellPrice})"
            )
        )
    }

    suspend fun updateProduct(product: ProductEntity, currentUser: UserEntity?) {
        updateProductWithRecipe(product, emptyList(), currentUser)
    }

    suspend fun updateProductWithRecipe(
        product: ProductEntity,
        recipe: List<ServiceRecipeItemEntity>,
        currentUser: UserEntity?
    ) = db.withTransaction {
        val actor = requireAuthorizedActor(currentUser, Permissions.PRODUCTS_EDIT, "تعديل صنف")
        val existingProducts = db.productDao().getAllProductsList()
        val existingSelf = existingProducts.firstOrNull { it.id == product.id }
        val isDeactivatingOnly = !product.isActive && (
            existingSelf == null ||
            existingSelf.isActive ||
            (DuplicateGuard.normalizeProductName(existingSelf.name) == DuplicateGuard.normalizeProductName(product.name) &&
             DuplicateGuard.normalizeCode(existingSelf.barcode) == DuplicateGuard.normalizeCode(product.barcode) &&
             DuplicateGuard.normalizeCode(existingSelf.sku) == DuplicateGuard.normalizeCode(product.sku))
        )
        DuplicateGuard.validateProductUniqueness(product, existingProducts, isDeactivatingOnly = isDeactivatingOnly)
        db.productDao().updateProduct(product)
        if (existingSelf != null && product.itemType != ItemType.SERVICE.name) {
            val stockDelta = product.currentStock - existingSelf.currentStock
            if (abs(stockDelta) > 0.0001) {
                db.stockMovementDao().insertMovement(
                    StockMovementEntity(
                        productId = product.id,
                        productName = product.name,
                        type = if (stockDelta > 0) {
                            StockMovementType.ADJUSTMENT_INCREASE.name
                        } else {
                            StockMovementType.ADJUSTMENT_DECREASE.name
                        },
                        quantityChange = stockDelta,
                        remainingStockAfter = product.currentStock,
                        notes = "تعديل رصيد المخزون من بيانات الصنف",
                        userId = actor.id,
                        referenceNumber = product.sku
                    )
                )
            }
        }
        if (product.itemType == ItemType.SERVICE.name) {
            db.serviceRecipeItemDao().deleteRecipeForService(product.id)
            if (recipe.isNotEmpty()) {
                val mapped = recipe.map { it.copy(serviceId = product.id) }
                db.serviceRecipeItemDao().insertRecipeItems(mapped)
            }
        }
        val typeArabic = ItemType.fromString(product.itemType).getArabicName()
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = actor.id,
                userName = actor.fullName,
                action = "تعديل $typeArabic",
                details = "${product.name} - سعر: ${product.sellPrice}"
            )
        )
    }

    suspend fun productHasHistory(productId: String): Boolean {
        if (db.productDao().getSaleItemCountForProduct(productId) > 0) return true
        if (db.productDao().getPurchaseItemCountForProduct(productId) > 0) return true
        if (db.productDao().getReturnItemCountForProduct(productId) > 0) return true
        if (db.productDao().getOrderItemCountForProduct(productId) > 0) return true
        if (db.productDao().getStockMovementCountForProduct(productId) > 0) return true
        if (db.productDao().getMaterialUsageCount(productId) > 0) return true
        if (db.productDao().getServiceRecipeUsageCount(productId) > 0) return true
        return false
    }

    suspend fun customerHasHistory(customerId: String): Boolean {
        val cust = db.customerDao().getCustomerById(customerId) ?: return false
        if (cust.balance != 0.0) return true
        if (db.customerDao().getSaleCountForCustomer(customerId) > 0) return true
        if (db.customerDao().getReturnCountForCustomer(customerId) > 0) return true
        val orders = db.orderDao().getAllOrders().first()
        if (orders.any { (cust.phone.isNotBlank() && it.customerPhone == cust.phone) || it.customerName == cust.name }) return true
        return false
    }

    suspend fun supplierHasHistory(supplierId: String): Boolean {
        val supp = db.supplierDao().getSupplierById(supplierId) ?: return false
        if (supp.balance != 0.0) return true
        if (db.supplierDao().getPurchaseCountForSupplier(supplierId) > 0) return true
        if (db.supplierDao().getReturnCountForSupplier(supplierId) > 0) return true
        return false
    }

    suspend fun deleteProduct(product: ProductEntity, currentUser: UserEntity?) {
        val actor = requireAuthorizedActor(currentUser, Permissions.PRODUCTS_EDIT, "حذف صنف")
        db.productDao().deleteProduct(product)
        db.auditLogDao().insertLog(
            AuditLogEntity(userId = actor.id, userName = actor.fullName, action = "حذف منتج", details = product.name)
        )
    }

    // Customer & Supplier Ledger Operations
    private suspend fun postCustomerEntry(
        customerId: String,
        type: String,
        debit: Double = 0.0,
        credit: Double = 0.0,
        refId: String? = null,
        refNumber: String = "",
        userId: String = "",
        notes: String = "",
        date: Long = System.currentTimeMillis()
    ): CustomerLedgerEntryEntity {
        val customer = db.customerDao().getCustomerById(customerId)
            ?: throw IllegalArgumentException("العميل غير موجود")
        val roundedDebit = round2(debit)
        val roundedCredit = round2(credit)
        val newBalance = round2(customer.balance + roundedDebit - roundedCredit)
        val entry = CustomerLedgerEntryEntity(
            customerId = customerId,
            date = date,
            type = type,
            refId = refId,
            refNumber = refNumber,
            debit = roundedDebit,
            credit = roundedCredit,
            runningBalance = newBalance,
            userId = userId,
            notes = notes
        )
        db.customerLedgerDao().insertEntry(entry)
        db.customerDao().setCustomerBalance(customerId, newBalance)
        return entry
    }

    private suspend fun postSupplierEntry(
        supplierId: String,
        type: String,
        debit: Double = 0.0,
        credit: Double = 0.0,
        refId: String? = null,
        refNumber: String = "",
        userId: String = "",
        notes: String = "",
        date: Long = System.currentTimeMillis()
    ): SupplierLedgerEntryEntity {
        val supplier = db.supplierDao().getSupplierById(supplierId)
            ?: throw IllegalArgumentException("المورد غير موجود")
        val roundedDebit = round2(debit)
        val roundedCredit = round2(credit)
        val newBalance = round2(supplier.balance + roundedDebit - roundedCredit)
        val entry = SupplierLedgerEntryEntity(
            supplierId = supplierId,
            date = date,
            type = type,
            refId = refId,
            refNumber = refNumber,
            debit = roundedDebit,
            credit = roundedCredit,
            runningBalance = newBalance,
            userId = userId,
            notes = notes
        )
        db.supplierLedgerDao().insertEntry(entry)
        db.supplierDao().updateSupplierBalance(supplierId, roundedDebit - roundedCredit)
        return entry
    }

    // Customer & Supplier Operations
    suspend fun insertCustomer(customer: CustomerEntity, currentUser: UserEntity?) = db.withTransaction {
        val existingById = db.customerDao().getCustomerById(customer.id)
        if (existingById != null) {
            updateCustomer(customer, currentUser)
            return@withTransaction
        }
        val validActor = currentUser ?: throw SecurityException("يجب تسجيل الدخول أولاً لتنفيذ عملية: إضافة عميل")
        if (!validActor.hasPermission(Permissions.CUSTOMERS_VIEW) && !validActor.hasPermission(Permissions.CUSTOMERS_MANAGE)) {
            requirePermission(validActor, Permissions.CUSTOMERS_VIEW, "إضافة عميل")
        }
        if (customer.isUnreliable || customer.unreliableReason.isNotBlank()) {
            requirePermission(validActor, Permissions.CUSTOMERS_MANAGE, "تحديد العميل كغير ملتزم")
        }
        val existingCustomers = db.customerDao().getAllCustomersList()
        DuplicateGuard.validateCustomerPhoneUniqueness(customer, existingCustomers, isDeactivatingOnly = false)
        val actor = validActor
        db.customerDao().insertCustomer(customer)
        if (customer.isUnreliable) {
            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = actor.id,
                    userName = actor.fullName,
                    action = "وسم عميل غير ملتزم",
                    details = "تم تحديد العميل «${customer.name}» كعميل غير ملتزم" +
                            if (customer.unreliableReason.isNotBlank()) " - السبب: ${customer.unreliableReason}" else ""
                )
            )
        }
        if (customer.balance != 0.0) {
            val debit = if (customer.balance > 0) customer.balance else 0.0
            val credit = if (customer.balance < 0) -customer.balance else 0.0
            db.customerLedgerDao().insertEntry(
                CustomerLedgerEntryEntity(
                    customerId = customer.id,
                    type = CustomerLedgerType.OPENING.name,
                    refNumber = "OPENING",
                    debit = debit,
                    credit = credit,
                    runningBalance = customer.balance,
                    userId = actor.id,
                    notes = "رصيد افتتاحي عند إنشاء العميل"
                )
            )
        }
    }

    suspend fun updateCustomer(customer: CustomerEntity, currentUser: UserEntity?) = db.withTransaction {
        val validActor = currentUser ?: throw SecurityException("يجب تسجيل الدخول أولاً لتنفيذ عملية: تعديل بيانات عميل")
        if (!validActor.hasPermission(Permissions.CUSTOMERS_VIEW) && !validActor.hasPermission(Permissions.CUSTOMERS_MANAGE)) {
            requirePermission(validActor, Permissions.CUSTOMERS_VIEW, "تعديل بيانات عميل")
        }
        val existingCustomers = db.customerDao().getAllCustomersList()
        val existing = existingCustomers.firstOrNull { it.id == customer.id } ?: db.customerDao().getCustomerById(customer.id)
        val isDeactivatingOnly = !customer.isActive && (
            existing == null ||
            existing.isActive ||
            DuplicateGuard.normalizePhone(existing.phone) == DuplicateGuard.normalizePhone(customer.phone)
        )
        DuplicateGuard.validateCustomerPhoneUniqueness(customer, existingCustomers, isDeactivatingOnly = isDeactivatingOnly)
        val unreliableChanged = existing == null ||
                customer.isUnreliable != existing.isUnreliable ||
                customer.unreliableReason != existing.unreliableReason
        if (unreliableChanged && (customer.isUnreliable || existing?.isUnreliable == true || customer.unreliableReason.isNotBlank())) {
            requirePermission(validActor, Permissions.CUSTOMERS_MANAGE, "تعديل حالة التزام العميل")
        }
        // Never allow profile edits to modify account balance!
        val safeCustomer = customer.copy(balance = existing?.balance ?: customer.balance)
        db.customerDao().updateCustomer(safeCustomer)
        if (unreliableChanged && (customer.isUnreliable || existing?.isUnreliable == true)) {
            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = validActor.id,
                    userName = validActor.fullName,
                    action = if (customer.isUnreliable) "وسم عميل غير ملتزم" else "إلغاء وسم عميل غير ملتزم",
                    details = "العميل «${customer.name}»" +
                            if (customer.isUnreliable && customer.unreliableReason.isNotBlank()) " - السبب: ${customer.unreliableReason}" else ""
                )
            )
        }
    }

    suspend fun deleteCustomer(customer: CustomerEntity, currentUser: UserEntity?) {
        requireAuthorizedActor(currentUser, Permissions.CUSTOMERS_COLLECT, "حذف عميل")
        db.customerDao().deleteCustomer(customer)
    }

    suspend fun insertSupplier(supplier: SupplierEntity, currentUser: UserEntity?) = db.withTransaction {
        val existingById = db.supplierDao().getSupplierById(supplier.id)
        if (existingById != null) {
            updateSupplier(supplier, currentUser)
            return@withTransaction
        }
        val actor = requireAuthorizedActor(currentUser, Permissions.SUPPLIERS_MANAGE, "إضافة مورد")
        db.supplierDao().insertSupplier(supplier)
        if (supplier.balance != 0.0) {
            val debit = if (supplier.balance > 0) supplier.balance else 0.0
            val credit = if (supplier.balance < 0) -supplier.balance else 0.0
            db.supplierLedgerDao().insertEntry(
                SupplierLedgerEntryEntity(
                    supplierId = supplier.id,
                    type = SupplierLedgerType.OPENING.name,
                    refNumber = "OPENING",
                    debit = debit,
                    credit = credit,
                    runningBalance = supplier.balance,
                    userId = actor.id,
                    notes = "رصيد افتتاحي عند إنشاء المورد"
                )
            )
        }
    }

    suspend fun updateSupplier(supplier: SupplierEntity, currentUser: UserEntity?) = db.withTransaction {
        requireAuthorizedActor(currentUser, Permissions.SUPPLIERS_MANAGE, "تعديل بيانات مورد")
        val existing = db.supplierDao().getSupplierById(supplier.id)
        val safeSupplier = supplier.copy(balance = existing?.balance ?: supplier.balance)
        db.supplierDao().updateSupplier(safeSupplier)
    }

    suspend fun deleteSupplier(supplier: SupplierEntity, currentUser: UserEntity?) {
        requireAuthorizedActor(currentUser, Permissions.SUPPLIERS_MANAGE, "حذف مورد")
        db.supplierDao().deleteSupplier(supplier)
    }

    fun getCustomerLedger(customerId: String) = db.customerLedgerDao().getLedgerForCustomer(customerId)
    suspend fun getCustomerLedgerSync(customerId: String) = db.customerLedgerDao().getLedgerForCustomerSync(customerId)

    fun getSupplierLedger(supplierId: String) = db.supplierLedgerDao().getLedgerForSupplier(supplierId)
    suspend fun getSupplierLedgerSync(supplierId: String) = db.supplierLedgerDao().getLedgerForSupplierSync(supplierId)

    // Void Sale (إلغاء فاتورة البيع مع عكس المخزون والأموال)
    suspend fun voidSale(saleId: String, reason: String, currentUser: UserEntity?): String = db.withTransaction {
        requireAuthorizedActor(currentUser, Permissions.SALES_VOID, "إلغاء فاتورة بيع")
        val sale = db.saleDao().getSaleById(saleId) ?: return@withTransaction ""
        if (sale.status == SaleStatus.VOIDED.name) return@withTransaction ""
        if (sale.status != SaleStatus.COMPLETED.name || sale.returnedAmount > 0.0) {
            throw IllegalStateException("لا يمكن إلغاء فاتورة تم عمل مرتجع لها جزئياً أو كلياً")
        }

        val saleLedgerEntry = if (!sale.customerId.isNullOrBlank()) {
            db.customerLedgerDao().getLedgerForCustomerSync(sale.customerId)
                .firstOrNull { it.type == CustomerLedgerType.SALE.name && it.refId == sale.id }
        } else null

        val hasSnapshot = sale.paidAtSale > 0.0 || sale.creditAtSale > 0.0
        val originalCreditAtSale = when {
            saleLedgerEntry != null -> round2(saleLedgerEntry.debit)
            hasSnapshot -> round2(sale.creditAtSale)
            else -> round2(sale.remainingAmount)
        }
        val originalPaidAtSale = when {
            hasSnapshot -> round2(sale.paidAtSale)
            saleLedgerEntry != null -> round2(maxOf(0.0, sale.finalAmount - originalCreditAtSale))
            else -> round2(sale.paidAmount)
        }

        if (originalPaidAtSale > 0.0 && sale.accountId.isNullOrBlank()) {
            throw IllegalArgumentException("لا يمكن إلغاء فاتورة مدفوعة بدون تحديد الخزينة أو الحساب المرتبط بها")
        }

        val items = db.saleDao().getItemsForSaleSync(saleId)
        // 1. Restore product stock
        for (item in items) {
            if (item.itemType == ItemType.PRODUCT.name) {
                db.productDao().adjustStock(item.productId, item.quantity)
                val updated = db.productDao().getProductById(item.productId)
                db.stockMovementDao().insertMovement(
                    StockMovementEntity(
                        productId = item.productId,
                        productName = item.productName,
                        type = StockMovementType.ADJUSTMENT_INCREASE.name,
                        quantityChange = item.quantity,
                        remainingStockAfter = updated?.currentStock ?: 0.0,
                        referenceId = sale.id,
                        referenceNumber = "VOID-INV-${sale.invoiceNumber}",
                        notes = "إلغاء فاتورة بيع #${sale.invoiceNumber} - $reason",
                        userId = currentUser?.id ?: ""
                    )
                )
            }
        }

        // 1b. Restore consumed materials for services and custom jobs
        val consumedMats = db.saleItemMaterialDao().getMaterialsForSale(saleId)
        for (mat in consumedMats) {
            db.productDao().adjustStock(mat.materialId, mat.quantityConsumed)
            val updatedMat = db.productDao().getProductById(mat.materialId)
            db.stockMovementDao().insertMovement(
                StockMovementEntity(
                    productId = mat.materialId,
                    productName = mat.materialName,
                    type = StockMovementType.ADJUSTMENT_INCREASE.name,
                    quantityChange = mat.quantityConsumed,
                    remainingStockAfter = updatedMat?.currentStock ?: 0.0,
                    referenceId = sale.id,
                    referenceNumber = "VOID-INV-${sale.invoiceNumber}",
                    notes = "إلغاء فاتورة بيع #${sale.invoiceNumber} - استرجاع خامات مستهلكة ($reason)",
                    userId = currentUser?.id ?: ""
                )
            )
        }

        // 2. Reverse account cash (only what was paid at the time of sale)
        if (originalPaidAtSale > 0.0 && !sale.accountId.isNullOrBlank()) {
            db.accountDao().adjustAccountBalance(sale.accountId, -originalPaidAtSale)
            db.accountDao().insertTransaction(
                FinancialTransactionEntity(
                    accountId = sale.accountId,
                    type = TransactionType.ADJUSTMENT.name,
                    amount = -originalPaidAtSale,
                    referenceId = sale.id,
                    referenceNumber = "VOID-INV-${sale.invoiceNumber}",
                    category = "إلغاء مبيعات",
                    notes = "عكس تحصيل إلغاء فاتورة بيع #${sale.invoiceNumber}",
                    userId = currentUser?.id ?: ""
                )
            )
        }

        // 3. Reverse customer debt via ledger (original debt at sale; subsequent payments remain as credit)
        if (originalCreditAtSale > 0.0 && !sale.customerId.isNullOrBlank()) {
            postCustomerEntry(
                customerId = sale.customerId,
                type = CustomerLedgerType.VOID.name,
                debit = 0.0,
                credit = originalCreditAtSale,
                refId = sale.id,
                refNumber = "VOID-INV-${sale.invoiceNumber}",
                userId = currentUser?.id ?: "",
                notes = "عكس مديونية إلغاء فاتورة #${sale.invoiceNumber}"
            )
        }

        // 4. Mark sale as VOIDED
        db.saleDao().updateSale(sale.copy(status = SaleStatus.VOIDED.name, notes = "${sale.notes} [ملغاة: $reason]"))

        val paidAfterSale = round2(maxOf(0.0, sale.paidAmount - originalPaidAtSale))
        val resultMessage = if (paidAfterSale > 0.0) {
            "تم الإلغاء، وما سدده العميل بعد البيع ($paidAfterSale) أصبح رصيداً دائناً له"
        } else {
            "تم إلغاء الفاتورة وعكس المخزون والحسابات بنجاح"
        }

        // 5. Audit log
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "إلغاء فاتورة بيع",
                details = "إلغاء فاتورة #${sale.invoiceNumber} بقيمة ${sale.finalAmount} ج.م - السبب: $reason" +
                        if (paidAfterSale > 0.0) " - $resultMessage" else ""
            )
        )

        return@withTransaction resultMessage
    }

    // Void Purchase (إلغاء فاتورة الشراء مع عكس المخزون والأموال)
    suspend fun voidPurchase(purchaseId: String, reason: String, currentUser: UserEntity?) = db.withTransaction {
        requireAuthorizedActor(currentUser, Permissions.PURCHASES_MANAGE, "إلغاء فاتورة شراء")
        val purchase = db.purchaseDao().getPurchaseById(purchaseId) ?: return@withTransaction
        if (purchase.status == "VOIDED") return@withTransaction

        val items = db.purchaseDao().getItemsForPurchaseSync(purchaseId)

        // Check stock availability before deducting if negative stock is not allowed
        val storeSettings = db.storeSettingsDao().getSettings()
        val allowNegativeStock = storeSettings?.allowNegativeStock ?: false
        if (!allowNegativeStock) {
            val requiredByProductId = linkedMapOf<String, Double>()
            for (item in items) {
                requiredByProductId[item.productId] = (requiredByProductId[item.productId] ?: 0.0) + item.quantity
            }
            for ((prodId, totalQty) in requiredByProductId) {
                val prod = db.productDao().getProductById(prodId)
                if (prod != null && prod.currentStock + 1e-9 < totalQty) {
                    throw IllegalStateException("لا يمكن إلغاء فاتورة الشراء لأن الرصيد الحالي في المخزن (${prod.currentStock}) غير كافٍ لخصم الكمية (${round2(totalQty)}) للصنف ${prod.name}")
                }
            }
        }

        // 1. Deduct stock that was brought in and reverse weighted average cost
        for (item in items) {
            val existingProd = db.productDao().getProductById(item.productId)
            val currentStock = existingProd?.currentStock ?: 0.0
            val currentCost = existingProd?.buyPrice ?: 0.0
            val remainingStock = currentStock - item.quantity
            val newCost = if (remainingStock > 0.0) {
                maxOf(0.0, round2((currentStock * currentCost - item.quantity * item.unitBuyPrice) / remainingStock))
            } else {
                currentCost
            }
            db.productDao().adjustStock(item.productId, -item.quantity)
            val updated = db.productDao().getProductById(item.productId)
            if (updated != null && updated.buyPrice != newCost) {
                db.productDao().updateProduct(updated.copy(buyPrice = newCost))
            }
            db.stockMovementDao().insertMovement(
                StockMovementEntity(
                    productId = item.productId,
                    productName = item.productName,
                    type = StockMovementType.ADJUSTMENT_DECREASE.name,
                    quantityChange = -item.quantity,
                    remainingStockAfter = updated?.currentStock ?: 0.0,
                    referenceId = purchase.id,
                    referenceNumber = "VOID-PO-${purchase.invoiceNumber}",
                    notes = "إلغاء فاتورة شراء #${purchase.invoiceNumber} - $reason",
                    userId = currentUser?.id ?: ""
                )
            )
        }

        // 2. Reverse account payment from PURCHASE_PAYMENT transaction (or paidAmount fallback)
        val purchasePaymentTx = db.accountDao().getTransactionByReference(
            type = TransactionType.PURCHASE_PAYMENT.name,
            referenceId = purchase.id
        )
        val paidToReverse = round2(purchasePaymentTx?.amount ?: purchase.paidAmount)
        val targetAccountId = purchasePaymentTx?.accountId?.takeIf { it.isNotBlank() } ?: purchase.accountId
        if (paidToReverse > 0.0 && !targetAccountId.isNullOrBlank()) {
            db.accountDao().adjustAccountBalance(targetAccountId, paidToReverse)
            db.accountDao().insertTransaction(
                FinancialTransactionEntity(
                    accountId = targetAccountId,
                    type = TransactionType.ADJUSTMENT.name,
                    amount = paidToReverse,
                    referenceId = purchase.id,
                    referenceNumber = "VOID-PO-${purchase.invoiceNumber}",
                    category = "إلغاء مشتريات",
                    notes = "استرداد سداد إلغاء فاتورة شراء #${purchase.invoiceNumber}",
                    userId = currentUser?.id ?: ""
                )
            )
        }

        // 3. Reverse supplier debt via supplier ledger
        if (!purchase.supplierId.isNullOrBlank()) {
            val supplierLedger = db.supplierLedgerDao().getLedgerForSupplierSync(purchase.supplierId)
            val purchaseLedgerEntry = supplierLedger.firstOrNull {
                it.type == SupplierLedgerType.PURCHASE.name && it.refId == purchase.id
            }
            val debtToReverse = round2(purchaseLedgerEntry?.debit ?: purchase.remainingAmount)
            if (debtToReverse > 0.0) {
                postSupplierEntry(
                    supplierId = purchase.supplierId,
                    type = SupplierLedgerType.VOID.name,
                    debit = 0.0,
                    credit = debtToReverse,
                    refId = purchase.id,
                    refNumber = "VOID-PO-${purchase.invoiceNumber}",
                    userId = currentUser?.id ?: "",
                    notes = "عكس مديونية إلغاء فاتورة شراء #${purchase.invoiceNumber} - $reason"
                )
            }
        }

        // 4. Mark purchase as VOIDED
        db.purchaseDao().updatePurchase(purchase.copy(status = "VOIDED", notes = "${purchase.notes} [ملغاة: $reason]"))

        // 5. Audit log
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "إلغاء فاتورة شراء",
                details = "إلغاء فاتورة شراء #${purchase.invoiceNumber} بقيمة ${purchase.finalAmount} ج.م - السبب: $reason"
            )
        )
    }

    suspend fun deleteExpenseSafe(expense: ExpenseEntity, currentUser: UserEntity?) = db.withTransaction {
        requireAuthorizedActor(currentUser, Permissions.EXPENSES_MANAGE, "حذف مصروف")
        db.expenseDao().deleteExpense(expense)
        // Reverse account deduction
        db.accountDao().adjustAccountBalance(expense.accountId, expense.amount)
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                accountId = expense.accountId,
                type = TransactionType.ADJUSTMENT.name,
                amount = expense.amount,
                category = "حذف مصروف",
                notes = "عكس مصروف محذوف: ${expense.category} - ${expense.amount} ج.م",
                userId = currentUser?.id ?: ""
            )
        )
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "حذف مصروف",
                details = "${expense.category}: ${expense.amount} ج.م"
            )
        )
    }

    suspend fun deleteIncomeSafe(income: IncomeEntity, currentUser: UserEntity?) = db.withTransaction {
        requireAuthorizedActor(currentUser, Permissions.EXPENSES_MANAGE, "حذف إيراد")
        db.incomeDao().deleteIncome(income)
        // Reverse account addition
        db.accountDao().adjustAccountBalance(income.accountId, -income.amount)
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                accountId = income.accountId,
                type = TransactionType.ADJUSTMENT.name,
                amount = -income.amount,
                category = "حذف إيراد",
                notes = "عكس إيراد محذوف: ${income.source} - ${income.amount} ج.م",
                userId = currentUser?.id ?: ""
            )
        )
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "حذف إيراد",
                details = "${income.source}: ${income.amount} ج.م"
            )
        )
    }

    // Transactional Sales (POS Checkout)
    suspend fun createSale(
        sale: SaleEntity,
        items: List<SaleItemEntity>,
        materialsPerItem: Map<String, List<CustomJobMaterialInput>> = emptyMap(),
        currentUser: UserEntity?
    ): SaleEntity = db.withTransaction {
        val actor = requireAuthorizedActor(currentUser, Permissions.POS_SELL, "إجراء عملية بيع")
        if (sale.discountAmount > 0.0 || items.any { it.discount > 0.0 }) {
            requirePermission(actor, Permissions.POS_DISCOUNT, "تطبيق خصم على الفاتورة")
        }

        // Validation: Items & Financial math
        if (items.isEmpty()) {
            throw IllegalArgumentException("لا يمكن حفظ فاتورة بيع بدون أصناف")
        }
        for (item in items) {
            if (item.quantity <= 0.0) {
                throw IllegalArgumentException("كمية الصنف (${item.productName}) يجب أن تكون أكبر من الصفر")
            }
            if (item.unitPrice < 0.0) {
                throw IllegalArgumentException("سعر الوحدة للصنف (${item.productName}) لا يمكن أن يكون سالباً")
            }
        }
        val itemsGrossSum = round2(items.sumOf { round2(it.quantity * it.unitPrice) })
        val expectedPreTax = round2(itemsGrossSum - sale.discountAmount)
        val actualPreTax = round2(sale.finalAmount - sale.taxAmount)
        if (kotlin.math.abs(expectedPreTax - actualPreTax) > 0.01) {
            throw IllegalArgumentException("إجمالي الأصناف بعد الخصم ($expectedPreTax) لا يطابق الإجمالي قبل الضريبة ($actualPreTax)")
        }

        val roundedPaid = round2(sale.paidAmount)
        val roundedRemaining = round2(sale.remainingAmount)
        val roundedFinal = round2(sale.finalAmount)
        if (roundedPaid < 0.0 || roundedRemaining < 0.0) {
            throw IllegalArgumentException("المبالغ المدفوعة أو المتبقية لا يمكن أن تكون سالبة")
        }
        if (round2(roundedPaid + roundedRemaining) != roundedFinal) {
            throw IllegalArgumentException("مجموع المدفوع ($roundedPaid) والمتبقي ($roundedRemaining) لا يطابق الإجمالي ($roundedFinal)")
        }
        if (roundedPaid > roundedFinal) {
            throw IllegalArgumentException("المبلغ المدفوع ($roundedPaid) أكبر من إجمالي الفاتورة ($roundedFinal)")
        }
        if (roundedPaid > 0 && sale.accountId.isNullOrBlank()) {
            throw IllegalArgumentException("يجب تحديد الخزينة أو الحساب عند استلام دفعة نقدية")
        }

        // Check Store Settings: Allow Negative Stock (aggregating per item & raw material across the cart)
        validateStockAvailabilityIfRequired(
            lines = items.map { StockCheckLine(it.id, it.productId, it.itemType, it.quantity) },
            materialsPerItem = materialsPerItem
        )

        // Check minAllowedPrice with POS_BELOW_MIN_PRICE permission
        for (item in items) {
            val prod = db.productDao().getProductById(item.productId)
            if (prod != null && prod.minAllowedPrice > 0.0 && item.unitPrice < prod.minAllowedPrice) {
                requirePermission(actor, Permissions.POS_BELOW_MIN_PRICE, "البيع بأقل من الحد الأدنى للسعر (${prod.minAllowedPrice}) للمنتج ${prod.name}")
            }
        }

        // Check Credit Limit if deferred payment
        val effectiveCustomerId = if (!sale.customerId.isNullOrBlank()) {
            sale.customerId
        } else if (sale.customerName.isNotBlank() && 
            sale.customerName != "عميل نقدي" && 
            sale.customerName != "عميل نقدي (عام)" && 
            sale.customerName != "عميل نقدي (افتراضي)"
        ) {
            val matches = db.customerDao().getAllCustomersList().filter {
                it.name.trim().equals(sale.customerName.trim(), ignoreCase = true)
            }
            if (matches.size == 1) matches.first().id else null
        } else {
            null
        }

        if (roundedRemaining > 0) {
            if (effectiveCustomerId.isNullOrBlank()) {
                throw IllegalStateException("البيع بالآجل يتطلب تحديد عميل مسجل")
            }
            val customer = db.customerDao().getCustomerById(effectiveCustomerId)
            val isUserAdmin = currentUser?.role == UserRole.ADMIN.name
            if (customer != null && customer.creditLimit > 0.0 && (customer.balance + roundedRemaining) > customer.creditLimit && !isUserAdmin) {
                throw IllegalStateException("تجاوز الحد الائتماني للعميل (${customer.creditLimit} ج.م)")
            }
        }

        val deviceIdx = currentDeviceIndex()
        val nextInvoiceNumber = allocateNextFreeSaleNumber(deviceIdx)
        val finalSale = sale.copy(
            invoiceNumber = nextInvoiceNumber,
            customerId = effectiveCustomerId,
            paidAmount = roundedPaid,
            remainingAmount = roundedRemaining,
            paidAtSale = roundedPaid,
            creditAtSale = roundedRemaining,
            finalAmount = roundedFinal,
            userId = currentUser?.id ?: "",
            userName = currentUser?.fullName ?: "مسؤول المبيعات"
        )
        val insertedSaleRow = db.saleDao().insertSaleIgnore(finalSale)
        if (insertedSaleRow == -1L) {
            throw IllegalStateException("تعذر حفظ الفاتورة بسبب تضارب رقم الفاتورة، يرجى المحاولة مرة أخرى")
        }

        val updatedItems = mutableListOf<SaleItemEntity>()
        val materialsToInsert = mutableListOf<SaleItemMaterialEntity>()

        for (item in items) {
            when (item.itemType) {
                ItemType.PRODUCT.name -> {
                    // Regular Product: deduct product stock
                    db.productDao().adjustStock(item.productId, -item.quantity)
                    val updatedProd = db.productDao().getProductById(item.productId)
                    val remStock = updatedProd?.currentStock ?: 0.0
                    db.stockMovementDao().insertMovement(
                        StockMovementEntity(
                            productId = item.productId,
                            productName = item.productName,
                            type = StockMovementType.SALE.name,
                            quantityChange = -item.quantity,
                            remainingStockAfter = remStock,
                            referenceId = finalSale.id,
                            referenceNumber = "INV-$nextInvoiceNumber",
                            notes = "فاتورة بيع رقم $nextInvoiceNumber",
                            userId = currentUser?.id ?: ""
                        )
                    )
                    updatedItems.add(item)
                }
                ItemType.SERVICE.name -> {
                    // Service: does NOT deduct service stock
                    // Deduct recipe materials OR custom materials if present
                    val specified = materialsPerItem[item.id]
                    var totalMaterialCost = 0.0
                    if (!specified.isNullOrEmpty()) {
                        for (mat in specified) {
                            val consumed = mat.quantity
                            db.productDao().adjustStock(mat.materialId, -consumed)
                            val updatedMat = db.productDao().getProductById(mat.materialId)
                            val remStock = updatedMat?.currentStock ?: 0.0
                            db.stockMovementDao().insertMovement(
                                StockMovementEntity(
                                    productId = mat.materialId,
                                    productName = mat.materialName,
                                    type = StockMovementType.SALE.name,
                                    quantityChange = -consumed,
                                    remainingStockAfter = remStock,
                                    referenceId = finalSale.id,
                                    referenceNumber = "INV-$nextInvoiceNumber",
                                    notes = "استهلاك خامات لتنفيذ خدمة: ${item.productName} (فاتورة #$nextInvoiceNumber)",
                                    userId = currentUser?.id ?: ""
                                )
                            )
                            val unitCost = if (mat.unitCost > 0) mat.unitCost else (updatedMat?.buyPrice ?: 0.0)
                            val cost = consumed * unitCost
                            totalMaterialCost += cost
                            materialsToInsert.add(
                                SaleItemMaterialEntity(
                                    saleId = finalSale.id,
                                    saleItemId = item.id,
                                    materialId = mat.materialId,
                                    materialName = mat.materialName,
                                    quantityConsumed = consumed,
                                    unitCost = unitCost,
                                    totalCost = cost,
                                    unit = mat.unit
                                )
                            )
                        }
                    } else {
                        val recipe = db.serviceRecipeItemDao().getRecipeForServiceSync(item.productId)
                        for (r in recipe) {
                            val consumed = r.quantityPerUnit * item.quantity
                            db.productDao().adjustStock(r.materialId, -consumed)
                            val updatedMat = db.productDao().getProductById(r.materialId)
                            val remStock = updatedMat?.currentStock ?: 0.0
                            db.stockMovementDao().insertMovement(
                                StockMovementEntity(
                                    productId = r.materialId,
                                    productName = r.materialName,
                                    type = StockMovementType.SALE.name,
                                    quantityChange = -consumed,
                                    remainingStockAfter = remStock,
                                    referenceId = finalSale.id,
                                    referenceNumber = "INV-$nextInvoiceNumber",
                                    notes = "استهلاك مواد تنفيذ: ${r.materialName} لخدمة ${item.productName} (فاتورة #$nextInvoiceNumber)",
                                    userId = currentUser?.id ?: ""
                                )
                            )
                            val unitCost = updatedMat?.buyPrice ?: 0.0
                            val cost = consumed * unitCost
                            totalMaterialCost += cost
                            materialsToInsert.add(
                                SaleItemMaterialEntity(
                                    saleId = finalSale.id,
                                    saleItemId = item.id,
                                    materialId = r.materialId,
                                    materialName = r.materialName,
                                    quantityConsumed = consumed,
                                    unitCost = unitCost,
                                    totalCost = cost,
                                    unit = r.unit
                                )
                            )
                        }
                    }
                    val unitBuyCost = if (item.quantity > 0) totalMaterialCost / item.quantity else 0.0
                    updatedItems.add(item.copy(buyCost = unitBuyCost))
                }
                "CUSTOM_JOB" -> {
                    // Custom Job: does NOT deduct product catalog stock
                    val specified = materialsPerItem[item.id] ?: emptyList()
                    var totalMaterialCost = 0.0
                    for (mat in specified) {
                        val consumed = mat.quantity
                        db.productDao().adjustStock(mat.materialId, -consumed)
                        val updatedMat = db.productDao().getProductById(mat.materialId)
                        val remStock = updatedMat?.currentStock ?: 0.0
                        db.stockMovementDao().insertMovement(
                            StockMovementEntity(
                                productId = mat.materialId,
                                productName = mat.materialName,
                                type = StockMovementType.SALE.name,
                                quantityChange = -consumed,
                                remainingStockAfter = remStock,
                                referenceId = finalSale.id,
                                referenceNumber = "INV-$nextInvoiceNumber",
                                notes = "استهلاك خامات لشغل مخصص: ${item.productName} (فاتورة #$nextInvoiceNumber)",
                                userId = currentUser?.id ?: ""
                            )
                        )
                        val unitCost = if (mat.unitCost > 0) mat.unitCost else (updatedMat?.buyPrice ?: 0.0)
                        val cost = consumed * unitCost
                        totalMaterialCost += cost
                        materialsToInsert.add(
                            SaleItemMaterialEntity(
                                saleId = finalSale.id,
                                saleItemId = item.id,
                                materialId = mat.materialId,
                                materialName = mat.materialName,
                                quantityConsumed = consumed,
                                unitCost = unitCost,
                                totalCost = cost,
                                unit = mat.unit
                            )
                        )
                    }
                    val unitBuyCost = if (item.quantity > 0) totalMaterialCost / item.quantity else 0.0
                    updatedItems.add(item.copy(buyCost = unitBuyCost))
                }
                ItemType.MATERIAL.name -> {
                    // Direct Material sale: deduct material stock, record movement, and update buyCost from material buyPrice
                    db.productDao().adjustStock(item.productId, -item.quantity)
                    val updatedMat = db.productDao().getProductById(item.productId)
                    val remStock = updatedMat?.currentStock ?: 0.0
                    db.stockMovementDao().insertMovement(
                        StockMovementEntity(
                            productId = item.productId,
                            productName = item.productName,
                            type = StockMovementType.SALE.name,
                            quantityChange = -item.quantity,
                            remainingStockAfter = remStock,
                            referenceId = finalSale.id,
                            referenceNumber = "INV-$nextInvoiceNumber",
                            notes = "فاتورة بيع رقم $nextInvoiceNumber",
                            userId = currentUser?.id ?: ""
                        )
                    )
                    val matBuyCost = updatedMat?.buyPrice ?: item.buyCost
                    updatedItems.add(item.copy(buyCost = matBuyCost))
                }
                else -> {
                    throw IllegalStateException("نوع الصنف غير معروف ولا يمكن خصم مخزونه: ${item.itemType}")
                }
            }
        }

        db.saleDao().insertSaleItems(updatedItems)
        if (materialsToInsert.isNotEmpty()) {
            db.saleItemMaterialDao().insertMaterials(materialsToInsert)
        }

        // Handle Payment into Account
        if (finalSale.paidAmount > 0 && !finalSale.accountId.isNullOrBlank()) {
            db.accountDao().adjustAccountBalance(finalSale.accountId, finalSale.paidAmount)
            db.accountDao().insertTransaction(
                FinancialTransactionEntity(
                    accountId = finalSale.accountId,
                    type = TransactionType.SALE_PAYMENT.name,
                    amount = finalSale.paidAmount,
                    referenceId = finalSale.id,
                    referenceNumber = "INV-$nextInvoiceNumber",
                    category = "مبيعات",
                    notes = "تحصيل فاتورة بيع رقم $nextInvoiceNumber للعميل ${finalSale.customerName}",
                    userId = currentUser?.id ?: ""
                )
            )
        }

        // If unpaid balance, post Customer Debt into Customer Ledger
        if (finalSale.remainingAmount > 0 && !effectiveCustomerId.isNullOrBlank()) {
            postCustomerEntry(
                customerId = effectiveCustomerId,
                type = CustomerLedgerType.SALE.name,
                debit = finalSale.remainingAmount,
                credit = 0.0,
                refId = finalSale.id,
                refNumber = "INV-$nextInvoiceNumber",
                userId = currentUser?.id ?: "",
                notes = "فاتورة بيع آجل #$nextInvoiceNumber"
            )
        }

        // Audit Log
        val debtNote = if (finalSale.remainingAmount > 0) " (مدفوع: ${finalSale.paidAmount} ج.م - متبقي آجل: ${finalSale.remainingAmount} ج.م)" else " (مسددة بالكامل)"
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = if (finalSale.remainingAmount > 0) "فاتورة بيع (آجل)" else "فاتورة بيع (نقدي)",
                details = "فاتورة رقم #$nextInvoiceNumber بمبلغ ${finalSale.finalAmount} ج.م للعميل ${finalSale.customerName}$debtNote"
            )
        )

        return@withTransaction finalSale
    }

    // Transactional Purchases
    suspend fun createPurchase(
        purchase: PurchaseEntity,
        items: List<PurchaseItemEntity>,
        currentUser: UserEntity?
    ): PurchaseEntity = db.withTransaction {
        requireAuthorizedActor(currentUser, Permissions.PURCHASES_MANAGE, "إنشاء فاتورة شراء")
        if (items.isEmpty()) {
            throw IllegalArgumentException("لا يمكن حفظ فاتورة شراء بدون أصناف")
        }
        for (item in items) {
            if (item.quantity <= 0.0) {
                throw IllegalArgumentException("كمية الصنف (${item.productName}) في فاتورة الشراء يجب أن تكون أكبر من الصفر")
            }
            if (item.unitBuyPrice < 0.0) {
                throw IllegalArgumentException("سعر الشراء للصنف (${item.productName}) لا يمكن أن يكون سالباً")
            }
        }

        val roundedPaid = round2(purchase.paidAmount)
        val roundedRemaining = round2(purchase.remainingAmount)
        val roundedFinal = round2(purchase.finalAmount)
        if (roundedPaid < 0.0 || roundedRemaining < 0.0) {
            throw IllegalArgumentException("المبالغ المدفوعة أو المتبقية في فاتورة الشراء لا يمكن أن تكون سالبة")
        }
        if (round2(roundedPaid + roundedRemaining) != roundedFinal) {
            throw IllegalArgumentException("مجموع المدفوع ($roundedPaid) والمتبقي ($roundedRemaining) لا يطابق إجمالي فاتورة الشراء ($roundedFinal)")
        }
        if (roundedPaid > roundedFinal) {
            throw IllegalArgumentException("المبلغ المدفوع ($roundedPaid) أكبر من إجمالي فاتورة الشراء ($roundedFinal)")
        }
        if (roundedPaid > 0.0) {
            if (purchase.accountId.isNullOrBlank()) {
                throw IllegalArgumentException("يجب تحديد الخزينة أو الحساب عند سداد دفعة في فاتورة الشراء")
            }
            db.accountDao().getAccountById(purchase.accountId)
                ?: throw IllegalArgumentException("الخزينة أو الحساب المحدد غير موجود")
        }
        if (roundedRemaining > 0.0) {
            if (purchase.supplierId.isNullOrBlank()) {
                throw IllegalArgumentException("الشراء بالآجل يتطلب تحديد مورد مسجل")
            }
            db.supplierDao().getSupplierById(purchase.supplierId)
                ?: throw IllegalArgumentException("المورد المحدد غير موجود")
        }

        val deviceIdx = currentDeviceIndex()
        val maxPurchInRange = db.purchaseDao().getMaxInvoiceNumberInRange(
            InvoiceNumbering.rangeStart(deviceIdx),
            InvoiceNumbering.normalRangeEnd(deviceIdx)
        )
        val nextNumber = InvoiceNumbering.nextNumber(deviceIdx, maxPurchInRange, 5000L)
        val finalPurchase = purchase.copy(
            invoiceNumber = nextNumber,
            paidAmount = roundedPaid,
            remainingAmount = roundedRemaining,
            finalAmount = roundedFinal,
            userId = currentUser?.id ?: "",
            userName = currentUser?.fullName ?: "مسؤول المشتريات"
        )
        db.purchaseDao().insertPurchase(finalPurchase)
        db.purchaseDao().insertPurchaseItems(items)

        // Increase inventory and record stock movements
        for (item in items) {
            val existingProd = db.productDao().getProductById(item.productId)
            val oldStock = existingProd?.currentStock ?: 0.0
            val oldCost = existingProd?.buyPrice ?: 0.0
            db.productDao().adjustStock(item.productId, item.quantity)
            val updatedProd = db.productDao().getProductById(item.productId)
            if (updatedProd != null) {
                // Correct Weighted average cost: if oldStock <= 0, do not distort cost
                val newAvgCost = if (oldStock > 0.0 && (oldStock + item.quantity) > 0.0) {
                    round2(((oldStock * oldCost) + (item.quantity * item.unitBuyPrice)) / (oldStock + item.quantity))
                } else {
                    item.unitBuyPrice
                }
                db.productDao().updateProduct(updatedProd.copy(buyPrice = newAvgCost))
            }
            val remStock = (updatedProd?.currentStock ?: 0.0)
            db.stockMovementDao().insertMovement(
                StockMovementEntity(
                    productId = item.productId,
                    productName = item.productName,
                    type = StockMovementType.PURCHASE.name,
                    quantityChange = item.quantity,
                    remainingStockAfter = remStock,
                    referenceId = finalPurchase.id,
                    referenceNumber = "PO-$nextNumber",
                    notes = "فاتورة شراء رقم $nextNumber من ${finalPurchase.supplierName}",
                    userId = currentUser?.id ?: ""
                )
            )
        }

        // Deduct payment from Account
        if (finalPurchase.paidAmount > 0 && !finalPurchase.accountId.isNullOrBlank()) {
            db.accountDao().adjustAccountBalance(finalPurchase.accountId, -finalPurchase.paidAmount)
            db.accountDao().insertTransaction(
                FinancialTransactionEntity(
                    accountId = finalPurchase.accountId,
                    type = TransactionType.PURCHASE_PAYMENT.name,
                    amount = finalPurchase.paidAmount,
                    referenceId = finalPurchase.id,
                    referenceNumber = "PO-$nextNumber",
                    category = "مشتريات",
                    notes = "سداد فاتورة شراء رقم $nextNumber للمورد ${finalPurchase.supplierName}",
                    userId = currentUser?.id ?: ""
                )
            )
        }

        // If remaining balance, post into Supplier Ledger (we owe them)
        if (finalPurchase.remainingAmount > 0 && !finalPurchase.supplierId.isNullOrBlank()) {
            postSupplierEntry(
                supplierId = finalPurchase.supplierId,
                type = SupplierLedgerType.PURCHASE.name,
                debit = finalPurchase.remainingAmount,
                credit = 0.0,
                refId = finalPurchase.id,
                refNumber = "PO-$nextNumber",
                userId = currentUser?.id ?: "",
                notes = "فاتورة شراء آجل #$nextNumber"
            )
        }

        // Audit Log
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "إنشاء فاتورة شراء",
                details = "فاتورة شراء رقم #$nextNumber بقيمة ${finalPurchase.finalAmount} ج.م من ${finalPurchase.supplierName}"
            )
        )

        return@withTransaction finalPurchase
    }

    // Sale Return
    suspend fun getReturnedItemsForSale(saleId: String): List<ReturnItemEntity> =
        db.returnDao().getReturnedItemsForInvoice(saleId)

    suspend fun getReturnsForSale(saleId: String): List<ReturnEntity> =
        db.returnDao().getReturnsForInvoice(saleId)

    suspend fun createSaleReturn(
        saleId: String,
        itemsToReturn: List<ReturnItemEntity>,
        reason: String,
        refundAccountId: String?,
        currentUser: UserEntity?,
        refundMode: String = "AUTO", // "AUTO", "CASH", "DEBT_OFFSET", "CUSTOMER_CREDIT"
        restoreConsumedMaterials: Boolean = false
    ) = db.withTransaction {
        requireAuthorizedActor(currentUser, Permissions.SALES_RETURN, "إجراء مرتجع مبيعات")
        val sale = db.saleDao().getSaleById(saleId) ?: throw IllegalArgumentException("الفاتورة غير موجودة")
        if (sale.status == SaleStatus.RETURNED.name) {
            throw IllegalStateException("الفاتورة تم إرجاعها بالكامل مسبقاً، ولا يمكن عمل مرتجع لها مرة أخرى")
        }
        if (sale.status == SaleStatus.VOIDED.name) {
            throw IllegalStateException("الفاتورة ملغاة ولا يمكن عمل مرتجع لها")
        }

        val saleItems = db.saleDao().getItemsForSaleSync(saleId)
        val sumItemsSubtotal = saleItems.sumOf { it.subtotal }

        // First aggregate requested quantities per saleItem.id to prevent duplicate lines exceeding returnable qty
        val requestedQtyBySaleItemId = linkedMapOf<String, Double>()
        for (item in itemsToReturn) {
            val saleItem = saleItems.find { it.id == item.saleItemId || (item.saleItemId.isBlank() && it.productId == item.productId) }
                ?: throw IllegalArgumentException("الصنف ${item.productName} غير موجود بهذه الفاتورة")
            if (item.quantity <= 0.0001) {
                throw IllegalStateException("الكمية المرتجعة يجب أن تكون أكبر من الصفر للصنف ${saleItem.productName}")
            }
            requestedQtyBySaleItemId[saleItem.id] = (requestedQtyBySaleItemId[saleItem.id] ?: 0.0) + item.quantity
        }
        for ((sItemId, totalRequestedQty) in requestedQtyBySaleItemId) {
            val saleItem = saleItems.first { it.id == sItemId }
            val alreadyReturned = db.returnDao().getTotalReturnedQtyForSaleItem(saleItem.id)
            val returnableQty = round2(saleItem.quantity - alreadyReturned)
            if (totalRequestedQty <= 0.0001) {
                throw IllegalStateException("الكمية المرتجعة يجب أن تكون أكبر من الصفر للصنف ${saleItem.productName}")
            }
            if (totalRequestedQty > returnableQty + 0.0001) {
                throw IllegalStateException("الكمية المرتجعة (${round2(totalRequestedQty)}) تتجاوز المتاح للإرجاع ($returnableQty) للصنف ${saleItem.productName}")
            }
        }

        // Process each return item and calculate exact proportional refund
        val deviceIdx = currentDeviceIndex()
        val nextReturnNo = allocateNextFreeReturnNumber(deviceIdx)
        val processedItems = mutableListOf<ReturnItemEntity>()

        for (item in itemsToReturn) {
            val saleItem = saleItems.find { it.id == item.saleItemId || (item.saleItemId.isBlank() && it.productId == item.productId) }
                ?: throw IllegalArgumentException("الصنف ${item.productName} غير موجود بهذه الفاتورة")

            val itemRatio = if (saleItem.quantity > 0) (item.quantity / saleItem.quantity) else 0.0
            val itemSubtotalPortion = saleItem.subtotal * itemRatio
            val refund = round2(itemSubtotalPortion * (if (sumItemsSubtotal > 0) (sale.finalAmount / sumItemsSubtotal) else 1.0))
            val taxPortion = if (sale.finalAmount > 0) round2(refund * sale.taxAmount / sale.finalAmount) else 0.0
            val netUnitPrice = if (item.quantity > 0) round2((refund - taxPortion) / item.quantity) else 0.0

            processedItems.add(
                item.copy(
                    saleItemId = saleItem.id,
                    itemType = saleItem.itemType,
                    unitCost = saleItem.buyCost,
                    unitPrice = saleItem.unitPrice,
                    subtotal = refund,
                    netUnitPrice = netUnitPrice,
                    taxPortion = taxPortion
                )
            )
        }

        val totalRefund = round2(processedItems.sumOf { it.subtotal })

        val defaultAcc = db.accountDao().getAllAccounts().first().firstOrNull { it.isDefault }
            ?: db.accountDao().getAllAccounts().first().firstOrNull()
        val effectiveAccountId = refundAccountId ?: sale.accountId ?: defaultAcc?.id

        val customer = if (!sale.customerId.isNullOrBlank()) {
            db.customerDao().getCustomerById(sale.customerId)
        } else null

        // (a) First step: Deduct from remaining debt of THIS sale only
        val thisSaleRemaining = round2(maxOf(0.0, sale.remainingAmount - sale.debtOffsetAmount))
        val thisDebtDeducted = minOf(thisSaleRemaining, totalRefund)
        val remainingRefund = round2(totalRefund - thisDebtDeducted)

        var cashToCustomer = 0.0
        var creditAdded = 0.0
        var priorDebtDeducted = 0.0

        if (remainingRefund > 0) {
            when (refundMode) {
                "CUSTOMER_CREDIT" -> {
                    if (customer == null || sale.customerId.isNullOrBlank()) {
                        throw IllegalStateException("لا يمكن إصدار رصيد دائن لعميل نقدي غير مسجل")
                    }
                    creditAdded = remainingRefund
                }
                "DEBT_OFFSET" -> {
                    if (customer == null || sale.customerId.isNullOrBlank()) {
                        throw IllegalStateException("لا يمكن خصم مديونية لعميل نقدي")
                    }
                    priorDebtDeducted = remainingRefund
                }
                else -> { // CASH or AUTO
                    cashToCustomer = remainingRefund
                }
            }
        }

        val totalDebtDeducted = round2(thisDebtDeducted + priorDebtDeducted)

        // Post ledger entries
        if (thisDebtDeducted > 0 && customer != null) {
            postCustomerEntry(
                customerId = customer.id,
                type = CustomerLedgerType.RETURN_DEBT_OFFSET.name,
                debit = 0.0,
                credit = thisDebtDeducted,
                refId = sale.id,
                refNumber = "RET-$nextReturnNo",
                userId = currentUser?.id ?: "",
                notes = "خصم متبقي فاتورة #${sale.invoiceNumber} بسبب مرتجع"
            )
        }

        if (priorDebtDeducted > 0 && customer != null) {
            postCustomerEntry(
                customerId = customer.id,
                type = CustomerLedgerType.RETURN_DEBT_OFFSET.name,
                debit = 0.0,
                credit = priorDebtDeducted,
                refId = sale.id,
                refNumber = "RET-$nextReturnNo",
                userId = currentUser?.id ?: "",
                notes = "خصم من مديونية سابقة لمرتجع فاتورة #${sale.invoiceNumber}"
            )
        }

        if (creditAdded > 0 && customer != null) {
            postCustomerEntry(
                customerId = customer.id,
                type = CustomerLedgerType.RETURN_CREDIT.name,
                debit = 0.0,
                credit = creditAdded,
                refId = sale.id,
                refNumber = "RET-$nextReturnNo",
                userId = currentUser?.id ?: "",
                notes = "رصيد دائن لمرتجع فاتورة #${sale.invoiceNumber}"
            )
        }

        if (cashToCustomer > 0 && effectiveAccountId != null) {
            db.accountDao().adjustAccountBalance(effectiveAccountId, -cashToCustomer)
            db.accountDao().insertTransaction(
                FinancialTransactionEntity(
                    accountId = effectiveAccountId,
                    type = TransactionType.SALE_RETURN_REFUND.name,
                    amount = cashToCustomer,
                    referenceId = sale.id,
                    referenceNumber = "RET-$nextReturnNo",
                    category = "مرتجعات مبيعات",
                    notes = "رد نقدي لمرتجع فاتورة #${sale.invoiceNumber} للعميل ${sale.customerName} - $reason",
                    userId = currentUser?.id ?: ""
                )
            )
        }

        val refundMethodArabic = when {
            cashToCustomer > 0 && totalDebtDeducted > 0 -> "خصم من المديونية (${totalDebtDeducted} ج.م) + رد نقدي (${cashToCustomer} ج.م)"
            totalDebtDeducted > 0 -> "خصم من مديونية الفاتورة"
            creditAdded > 0 -> "إضافة رصيد دائن للعميل"
            else -> "رد نقدي للعميل من الخزينة"
        }

        val returnEntity = ReturnEntity(
            returnNumber = nextReturnNo,
            type = ReturnType.SALE_RETURN.name,
            originalInvoiceId = saleId,
            originalInvoiceNumber = sale.invoiceNumber,
            entityId = sale.customerId,
            entityName = sale.customerName,
            totalAmount = totalRefund,
            cashRefunded = cashToCustomer,
            debtOffset = totalDebtDeducted,
            creditIssued = creditAdded,
            refundMethod = refundMethodArabic,
            accountId = if (cashToCustomer > 0) effectiveAccountId else null,
            reason = reason,
            userId = currentUser?.id ?: "",
            userName = currentUser?.fullName ?: "النظام"
        )
        val insertedReturnRow = db.returnDao().insertReturnIgnore(returnEntity)
        if (insertedReturnRow == -1L) {
            throw IllegalStateException("تعذر حفظ المرتجع بسبب تضارب رقم المرتجع، يرجى المحاولة مرة أخرى")
        }

        val itemsWithReturnId = processedItems.map { it.copy(returnId = returnEntity.id) }
        db.returnDao().insertReturnItems(itemsWithReturnId)

        // Restore stock to inventory: PRODUCT items only
        for (item in itemsWithReturnId) {
            if (item.itemType == ItemType.PRODUCT.name) {
                db.productDao().adjustStock(item.productId, item.quantity)
                val updated = db.productDao().getProductById(item.productId)
                db.stockMovementDao().insertMovement(
                    StockMovementEntity(
                        productId = item.productId,
                        productName = item.productName,
                        type = StockMovementType.SALE_RETURN.name,
                        quantityChange = item.quantity,
                        remainingStockAfter = updated?.currentStock ?: 0.0,
                        referenceId = returnEntity.id,
                        referenceNumber = "RET-$nextReturnNo",
                        notes = "مرتجع مبيعات فاتورة #${sale.invoiceNumber} - السبب: $reason",
                        userId = currentUser?.id ?: ""
                    )
                )
            }
        }

        // Optional restore consumed materials
        if (restoreConsumedMaterials) {
            for (item in itemsWithReturnId) {
                if (item.itemType == ItemType.SERVICE.name || item.itemType == "CUSTOM_JOB") {
                    val originalSaleItem = saleItems.find { it.id == item.saleItemId }
                    if (originalSaleItem != null && originalSaleItem.quantity > 0) {
                        val ratio = item.quantity / originalSaleItem.quantity
                        val materials = db.saleItemMaterialDao().getMaterialsForSale(saleId)
                            .filter { it.saleItemId == originalSaleItem.id }
                        for (mat in materials) {
                            val restoreQty = round2(mat.quantityConsumed * ratio)
                            if (restoreQty > 0) {
                                db.productDao().adjustStock(mat.materialId, restoreQty)
                                val updatedMat = db.productDao().getProductById(mat.materialId)
                                db.stockMovementDao().insertMovement(
                                    StockMovementEntity(
                                        productId = mat.materialId,
                                        productName = mat.materialName,
                                        type = StockMovementType.SALE_RETURN.name,
                                        quantityChange = restoreQty,
                                        remainingStockAfter = updatedMat?.currentStock ?: 0.0,
                                        referenceId = returnEntity.id,
                                        referenceNumber = "RET-$nextReturnNo",
                                        notes = "استرجاع خامات مستهلكة لمرتجع ${item.productName}",
                                        userId = currentUser?.id ?: ""
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }

        // Update sale tracking fields while preserving original finalAmount, paidAmount, remainingAmount
        val updatedReturnedAmount = round2(sale.returnedAmount + totalRefund)
        val updatedRefundedCash = round2(sale.refundedCash + cashToCustomer)
        val updatedDebtOffset = round2(sale.debtOffsetAmount + totalDebtDeducted)
        val updatedCreditIssued = round2(sale.creditIssued + creditAdded)

        // Check if fully returned across all items
        val allReturnedItems = db.returnDao().getReturnedItemsForInvoice(saleId)
        val isFullyReturned = saleItems.all { sItem ->
            val totalRet = allReturnedItems.filter { it.saleItemId == sItem.id || (it.saleItemId.isBlank() && it.productId == sItem.productId) }.sumOf { it.quantity }
            totalRet >= sItem.quantity - 0.0001
        }

        val newStatus = if (isFullyReturned) SaleStatus.RETURNED.name else SaleStatus.PARTIALLY_RETURNED.name
        db.saleDao().updateSale(
            sale.copy(
                returnedAmount = updatedReturnedAmount,
                refundedCash = updatedRefundedCash,
                debtOffsetAmount = updatedDebtOffset,
                creditIssued = updatedCreditIssued,
                status = newStatus
            )
        )

        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = if (isFullyReturned) "مرتجع كلي لفاتورة" else "مرتجع جزئي لفاتورة",
                details = "مرتجع فاتورة #${sale.invoiceNumber} بقيمة $totalRefund ج.م - طريقة الرد: $refundMethodArabic - الحالة: ${if (isFullyReturned) "مرتجع كلي" else "مرتجع جزئي"}"
            )
        )
    }

    suspend fun payoutCustomerCredit(
        customerId: String,
        amount: Double,
        accountId: String,
        notes: String,
        currentUser: UserEntity?
    ) = db.withTransaction {
        requireAuthorizedActor(currentUser, Permissions.CUSTOMERS_COLLECT, "صرف رصيد للعميل")
        require(amount > 0) { "مبلغ الصرف يجب أن يكون أكبر من الصفر" }
        val customer = db.customerDao().getCustomerById(customerId)
            ?: throw IllegalArgumentException("العميل غير موجود")
        val availableCredit = if (customer.balance < 0) -customer.balance else 0.0
        require(amount <= availableCredit + 0.001) { "المبلغ يتجاوز الرصيد الدائن المتاح ($availableCredit ج.م)" }

        postCustomerEntry(
            customerId = customerId,
            type = CustomerLedgerType.CREDIT_PAYOUT.name,
            debit = amount,
            credit = 0.0,
            userId = currentUser?.id ?: "",
            notes = "صرف رصيد دائن نقداً: $notes"
        )

        db.accountDao().adjustAccountBalance(accountId, -amount)
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                accountId = accountId,
                type = TransactionType.CUSTOMER_CREDIT_PAYOUT.name,
                amount = amount,
                referenceId = customerId,
                referenceNumber = "PAYOUT-CREDIT",
                category = "صرف رصيد دائن",
                notes = "صرف رصيد دائن للعميل ${customer.name}: $notes",
                userId = currentUser?.id ?: ""
            )
        )

        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "صرف رصيد دائن لعميل",
                details = "صرف $amount ج.م نقداً للعميل ${customer.name}"
            )
        )
    }

    suspend fun adjustCustomerBalance(
        customerId: String,
        newBalance: Double,
        reason: String,
        currentUser: UserEntity?
    ) = db.withTransaction {
        requireAuthorizedActor(currentUser, Permissions.CUSTOMERS_ADJUST_BALANCE, "تعديل رصيد العميل")
        require(reason.isNotBlank()) { "سبب التسوية إجباري" }
        val customer = db.customerDao().getCustomerById(customerId)
            ?: throw IllegalArgumentException("العميل غير موجود")
        val oldBalance = customer.balance
        val diff = round2(newBalance - oldBalance)
        if (diff != 0.0) {
            val debit = if (diff > 0) diff else 0.0
            val credit = if (diff < 0) -diff else 0.0
            postCustomerEntry(
                customerId = customerId,
                type = CustomerLedgerType.ADJUSTMENT.name,
                debit = debit,
                credit = credit,
                userId = currentUser?.id ?: "",
                notes = "تسوية رصيد: $reason"
            )
        }
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "تسوية رصيد عميل",
                details = "تعديل رصيد العميل ${customer.name} من $oldBalance إلى $newBalance ج.م - السبب: $reason"
            )
        )
    }

    // Customer Debt Payment (FIFO distribution across open invoices)
    suspend fun recordCustomerPayment(
        customerId: String,
        amount: Double,
        accountId: String,
        notes: String,
        currentUser: UserEntity?
    ) = db.withTransaction {
        requireAuthorizedActor(currentUser, Permissions.CUSTOMERS_COLLECT, "تحصيل دفعة من العميل")
        require(amount > 0) { "مبلغ التحصيل يجب أن يكون أكبر من الصفر" }
        val customer = db.customerDao().getCustomerById(customerId)
            ?: throw IllegalArgumentException("العميل غير موجود")

        // 1. Distribute payment FIFO across open invoices for this customer
        var remainingToDistribute = amount
        val openInvoices = db.saleDao().getOpenInvoicesForCustomer(customerId)

        for (sale in openInvoices) {
            if (remainingToDistribute <= 0.0001) break
            val unpaidInvoiceRemaining = round2(maxOf(0.0, sale.remainingAmount - sale.debtOffsetAmount))
            if (unpaidInvoiceRemaining > 0) {
                val payForThis = minOf(unpaidInvoiceRemaining, remainingToDistribute)
                val newPaid = round2(sale.paidAmount + payForThis)
                val newRemaining = round2(maxOf(0.0, sale.remainingAmount - payForThis))
                db.saleDao().updateSale(sale.copy(paidAmount = newPaid, remainingAmount = newRemaining))
                remainingToDistribute = round2(remainingToDistribute - payForThis)
            }
        }

        // 2. Post payment entry to ledger (excess over debt naturally creates store credit)
        postCustomerEntry(
            customerId = customerId,
            type = CustomerLedgerType.PAYMENT.name,
            debit = 0.0,
            credit = amount,
            userId = currentUser?.id ?: "",
            notes = "سداد دفعة من العميل: $notes"
        )

        // 3. Receive cash into treasury account
        db.accountDao().adjustAccountBalance(accountId, amount)
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                accountId = accountId,
                type = TransactionType.CUSTOMER_PAYMENT.name,
                amount = amount,
                referenceId = customerId,
                referenceNumber = "PAY-CUST",
                category = "تحصيل مديونية",
                notes = "تحصيل دفعة من العميل ${customer.name}: $notes",
                userId = currentUser?.id ?: ""
            )
        )

        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "تحصيل من عميل",
                details = "تحصيل $amount ج.م من ${customer.name}"
            )
        )
    }

    // Supplier Debt Payment
    suspend fun recordSupplierPayment(
        supplierId: String,
        amount: Double,
        accountId: String,
        notes: String,
        currentUser: UserEntity?
    ) = db.withTransaction {
        requireAuthorizedActor(currentUser, Permissions.SUPPLIERS_MANAGE, "سداد دفعة لمورد")
        require(amount > 0) { "مبلغ السداد يجب أن يكون أكبر من الصفر" }
        val supplier = db.supplierDao().getSupplierById(supplierId) ?: return@withTransaction
        postSupplierEntry(
            supplierId = supplierId,
            type = SupplierLedgerType.PAYMENT.name,
            debit = 0.0,
            credit = amount,
            userId = currentUser?.id ?: "",
            notes = "سداد دفعة للمورد: $notes"
        )
        db.accountDao().adjustAccountBalance(accountId, -amount)
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                accountId = accountId,
                type = TransactionType.SUPPLIER_PAYMENT.name,
                amount = amount,
                referenceId = supplierId,
                referenceNumber = "PAY-SUPP",
                category = "سداد مورد",
                notes = "سداد دفعة للمورد ${supplier.name}: $notes",
                userId = currentUser?.id ?: ""
            )
        )
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "سداد دفعة لمورد",
                details = "سداد $amount ج.م للمورد ${supplier.name}"
            )
        )
    }

    // Personal Transactions (السحب والإيداع الشخصي لصاحب المشروع)
    suspend fun recordPersonalWithdrawal(
        amount: Double,
        accountId: String,
        notes: String,
        date: Long = System.currentTimeMillis(),
        currentUser: UserEntity?
    ) = db.withTransaction {
        requireAuthorizedActor(currentUser, Permissions.EXPENSES_MANAGE, "تسجيل سحب شخصي")
        if (amount <= 0.0) {
            throw IllegalArgumentException("مبلغ السحب الشخصي يجب أن يكون أكبر من الصفر")
        }
        if (accountId.isBlank()) {
            throw IllegalArgumentException("يجب تحديد الخزينة أو الحساب")
        }
        db.accountDao().getAccountById(accountId)
            ?: throw IllegalArgumentException("الخزينة أو الحساب المحدد غير موجود")
        db.accountDao().adjustAccountBalance(accountId, -amount)
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                accountId = accountId,
                type = TransactionType.PERSONAL_WITHDRAWAL.name,
                amount = amount,
                category = "سحب شخصي",
                notes = notes.ifBlank { "سحب شخصي لصاحب المشروع" },
                date = date,
                userId = currentUser?.id ?: ""
            )
        )
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "سحب شخصي",
                details = "سحب شخصي بمبلغ $amount ج.م"
            )
        )
    }

    suspend fun recordPersonalDeposit(
        amount: Double,
        accountId: String,
        notes: String,
        date: Long = System.currentTimeMillis(),
        currentUser: UserEntity?
    ) = db.withTransaction {
        requireAuthorizedActor(currentUser, Permissions.EXPENSES_MANAGE, "تسجيل إيداع شخصي")
        if (amount <= 0.0) {
            throw IllegalArgumentException("مبلغ الإيداع الشخصي يجب أن يكون أكبر من الصفر")
        }
        if (accountId.isBlank()) {
            throw IllegalArgumentException("يجب تحديد الخزينة أو الحساب")
        }
        db.accountDao().getAccountById(accountId)
            ?: throw IllegalArgumentException("الخزينة أو الحساب المحدد غير موجود")
        db.accountDao().adjustAccountBalance(accountId, amount)
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                accountId = accountId,
                type = TransactionType.PERSONAL_DEPOSIT.name,
                amount = amount,
                category = "إيداع شخصي",
                notes = notes.ifBlank { "إيداع شخصي من صاحب المشروع" },
                date = date,
                userId = currentUser?.id ?: ""
            )
        )
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "إيداع شخصي",
                details = "إيداع شخصي بمبلغ $amount ج.م"
            )
        )
    }

    // Transfer between accounts
    suspend fun transferBetweenAccounts(
        fromAccountId: String,
        toAccountId: String,
        amount: Double,
        notes: String,
        currentUser: UserEntity?
    ) = db.withTransaction {
        requireAuthorizedActor(currentUser, Permissions.ACCOUNTS_TRANSFER, "التحويل بين الحسابات والخزائن")
        if (amount <= 0.0) {
            throw IllegalArgumentException("مبلغ التحويل يجب أن يكون أكبر من الصفر")
        }
        if (fromAccountId.isBlank() || toAccountId.isBlank()) {
            throw IllegalArgumentException("يجب تحديد حساب المصدر وحساب الوجهة")
        }
        if (fromAccountId == toAccountId) {
            throw IllegalArgumentException("لا يمكن التحويل من الحساب إلى نفس الحساب")
        }
        val fromAccount = db.accountDao().getAccountById(fromAccountId)
            ?: throw IllegalArgumentException("حساب المصدر غير موجود")
        val toAccount = db.accountDao().getAccountById(toAccountId)
            ?: throw IllegalArgumentException("حساب الوجهة غير موجود")

        db.accountDao().adjustAccountBalance(fromAccountId, -amount)
        db.accountDao().adjustAccountBalance(toAccountId, amount)

        val txId = UUID.randomUUID().toString()
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                id = txId,
                accountId = fromAccountId,
                targetAccountId = toAccountId,
                type = TransactionType.TRANSFER_OUT.name,
                amount = amount,
                category = "تحويل داخلي",
                notes = "تحويل إلى ${toAccount.name}: $notes",
                userId = currentUser?.id ?: ""
            )
        )
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                accountId = toAccountId,
                targetAccountId = fromAccountId,
                type = TransactionType.TRANSFER_IN.name,
                amount = amount,
                category = "تحويل داخلي",
                notes = "تحويل وارد من ${fromAccount.name}: $notes",
                userId = currentUser?.id ?: ""
            )
        )
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "تحويل بين الحسابات",
                details = "تحويل $amount ج.م من ${fromAccount.name} إلى ${toAccount.name}"
            )
        )
    }

    // Expenses & Incomes
    suspend fun addExpense(expense: ExpenseEntity, currentUser: UserEntity?) = db.withTransaction {
        requireAuthorizedActor(currentUser, Permissions.EXPENSES_MANAGE, "تسجيل مصروف")
        if (expense.amount <= 0.0) {
            throw IllegalArgumentException("مبلغ المصروف يجب أن يكون أكبر من الصفر")
        }
        if (expense.accountId.isBlank()) {
            throw IllegalArgumentException("يجب تحديد الخزينة أو الحساب للمصروف")
        }
        db.accountDao().getAccountById(expense.accountId)
            ?: throw IllegalArgumentException("الخزينة أو الحساب المحدد للمصروف غير موجود")
        db.expenseDao().insertExpense(expense)
        db.accountDao().adjustAccountBalance(expense.accountId, -expense.amount)
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                accountId = expense.accountId,
                type = TransactionType.EXPENSE.name,
                amount = expense.amount,
                category = expense.category,
                notes = "مصروف: ${expense.category} - ${expense.notes}",
                userId = currentUser?.id ?: ""
            )
        )
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "تسجيل مصروف",
                details = "${expense.category}: ${expense.amount} ج.م"
            )
        )
    }

    suspend fun addIncome(income: IncomeEntity, currentUser: UserEntity?) = db.withTransaction {
        requireAuthorizedActor(currentUser, Permissions.EXPENSES_MANAGE, "تسجيل إيراد إضافي")
        if (income.amount <= 0.0) {
            throw IllegalArgumentException("مبلغ الإيراد يجب أن يكون أكبر من الصفر")
        }
        if (income.accountId.isBlank()) {
            throw IllegalArgumentException("يجب تحديد الخزينة أو الحساب للإيراد")
        }
        db.accountDao().getAccountById(income.accountId)
            ?: throw IllegalArgumentException("الخزينة أو الحساب المحدد للإيراد غير موجود")
        db.incomeDao().insertIncome(income)
        db.accountDao().adjustAccountBalance(income.accountId, income.amount)
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                accountId = income.accountId,
                type = TransactionType.INCOME.name,
                amount = income.amount,
                category = income.source,
                notes = "إيراد: ${income.source} - ${income.notes}",
                userId = currentUser?.id ?: ""
            )
        )
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "تسجيل إيراد إضافي",
                details = "${income.source}: ${income.amount} ج.م"
            )
        )
    }

    // Inventory Adjustment & Count
    suspend fun adjustProductStock(
        productId: String,
        newStock: Double,
        reason: String,
        type: StockMovementType,
        currentUser: UserEntity?
    ) = db.withTransaction {
        requireAuthorizedActor(currentUser, Permissions.INVENTORY_ADJUST, "تعديل المخزون")
        val prod = db.productDao().getProductById(productId) ?: return@withTransaction
        val delta = newStock - prod.currentStock
        db.productDao().setStock(productId, newStock)
        db.stockMovementDao().insertMovement(
            StockMovementEntity(
                productId = productId,
                productName = prod.name,
                type = type.name,
                quantityChange = delta,
                remainingStockAfter = newStock,
                notes = "تسوية مخزون: $reason",
                userId = currentUser?.id ?: ""
            )
        )
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "تسوية مخزون",
                details = "${prod.name}: تعديل من ${prod.currentStock} إلى $newStock ($reason)"
            )
        )
    }

    suspend fun approveInventoryCount(
        adjustments: Map<String, Double>,
        title: String = "جرد فعلي للمخزون",
        notes: String = "",
        currentUser: UserEntity?
    ): InventoryCountEntity = db.withTransaction {
        val actor = requireAuthorizedActor(currentUser, Permissions.INVENTORY_ADJUST, "اعتماد الجرد الفعلي للمخزون")
        val countId = UUID.randomUUID().toString()
        val countItems = mutableListOf<InventoryCountItemEntity>()
        var totalSystem = 0.0
        var totalActual = 0.0
        var totalVariance = 0.0

        for ((productId, actualQty) in adjustments) {
            val prod = db.productDao().getProductById(productId) ?: continue
            val systemQty = prod.currentStock
            val variance = actualQty - systemQty
            totalSystem += systemQty
            totalActual += actualQty
            totalVariance += variance

            countItems.add(
                InventoryCountItemEntity(
                    countId = countId,
                    productId = prod.id,
                    productName = prod.name,
                    systemQty = systemQty,
                    actualQty = actualQty,
                    varianceQty = variance,
                    unitCost = prod.buyPrice
                )
            )

            if (variance != 0.0) {
                val movementType = if (variance > 0) StockMovementType.INVENTORY_SURPLUS else StockMovementType.INVENTORY_DEFICIT
                db.productDao().setStock(prod.id, actualQty)
                db.stockMovementDao().insertMovement(
                    StockMovementEntity(
                        productId = prod.id,
                        productName = prod.name,
                        type = movementType.name,
                        quantityChange = variance,
                        remainingStockAfter = actualQty,
                        referenceId = countId,
                        notes = "تسوية جرد فعلي ($title)",
                        userId = actor.id
                    )
                )
            }
        }

        val countEntity = InventoryCountEntity(
            id = countId,
            title = title,
            totalSystemQty = totalSystem,
            totalActualQty = totalActual,
            totalVarianceQty = totalVariance,
            status = "APPROVED",
            notes = notes,
            userId = actor.id
        )
        db.inventoryCountDao().insertCount(countEntity)
        if (countItems.isNotEmpty()) {
            db.inventoryCountDao().insertCountItems(countItems)
        }
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = actor.id,
                userName = actor.fullName,
                action = "اعتماد جرد مخزون",
                details = "$title: عدد الأصناف ${countItems.size}، إجمالي الفروقات $totalVariance"
            )
        )
        countEntity
    }

    // Orders Management
    suspend fun getOrderById(id: String) = db.orderDao().getOrderById(id)
    suspend fun getOrderItems(orderId: String) = db.orderDao().getItemsForOrderSync(orderId)
    suspend fun getOrderItemMaterials(orderId: String): List<OrderItemMaterialEntity> =
        db.orderItemMaterialDao().getMaterialsForOrder(orderId)
    fun getOrderItemMaterialsFlow(orderId: String): Flow<List<OrderItemMaterialEntity>> =
        db.orderItemMaterialDao().getMaterialsForOrderFlow(orderId)

    private data class StockCheckLine(
        val itemId: String,
        val productId: String,
        val itemType: String,
        val quantity: Double
    )

    private suspend fun validateStockAvailabilityIfRequired(
        lines: List<StockCheckLine>,
        materialsPerItem: Map<String, List<CustomJobMaterialInput>>
    ) {
        val storeSettings = db.storeSettingsDao().getSettings()
        val allowNegativeStock = storeSettings?.allowNegativeStock ?: false
        if (allowNegativeStock) return

        val requiredByProductId = linkedMapOf<String, Double>()
        for (line in lines) {
            when (line.itemType) {
                ItemType.PRODUCT.name, ItemType.MATERIAL.name -> {
                    requiredByProductId[line.productId] =
                        (requiredByProductId[line.productId] ?: 0.0) + line.quantity
                }
                ItemType.SERVICE.name -> {
                    val specified = materialsPerItem[line.itemId]
                    if (!specified.isNullOrEmpty()) {
                        for (mat in specified) {
                            requiredByProductId[mat.materialId] =
                                (requiredByProductId[mat.materialId] ?: 0.0) + mat.quantity
                        }
                    } else {
                        val recipe = db.serviceRecipeItemDao().getRecipeForServiceSync(line.productId)
                        for (r in recipe) {
                            val consumed = r.quantityPerUnit * line.quantity
                            requiredByProductId[r.materialId] =
                                (requiredByProductId[r.materialId] ?: 0.0) + consumed
                        }
                    }
                }
                ItemType.CUSTOM_JOB.name -> {
                    val specified = materialsPerItem[line.itemId] ?: emptyList()
                    for (mat in specified) {
                        requiredByProductId[mat.materialId] =
                            (requiredByProductId[mat.materialId] ?: 0.0) + mat.quantity
                    }
                }
            }
        }
        for ((prodId, totalRequired) in requiredByProductId) {
            val prod = db.productDao().getProductById(prodId)
            if (prod != null && prod.currentStock + 1e-9 < totalRequired) {
                throw IllegalStateException("الرصيد في المخزن (${prod.currentStock}) غير كافٍ لبيع الكمية (${round2(totalRequired)}) للمنتج ${prod.name}")
            }
        }
    }

    suspend fun createOrder(
        order: OrderEntity,
        items: List<OrderItemEntity>,
        currentUser: UserEntity?,
        itemMaterials: Map<String, List<CustomJobMaterialInput>> = emptyMap()
    ): OrderEntity = db.withTransaction {
        requireAuthorizedActor(currentUser, Permissions.ORDERS_MANAGE, "إنشاء طلب جديد")
        val deviceIdx = currentDeviceIndex()
        val maxOrderInRange = db.orderDao().getMaxOrderNumberInRange(
            InvoiceNumbering.rangeStart(deviceIdx),
            InvoiceNumbering.normalRangeEnd(deviceIdx)
        )
        val nextOrderNumber = InvoiceNumbering.nextNumber(deviceIdx, maxOrderInRange, 2000L)
        val finalOrder = order.copy(orderNumber = nextOrderNumber)
        db.orderDao().insertOrder(finalOrder)
        val orderMaterialsToInsert = mutableListOf<OrderItemMaterialEntity>()
        val itemsWithId = items.map { item ->
            val mats = itemMaterials[item.id].orEmpty()
            var resolvedBuyCost = item.buyCost
            if (mats.isNotEmpty()) {
                var totalMatCost = 0.0
                for (m in mats) {
                    val matProd = db.productDao().getProductById(m.materialId)
                    val unitCost = if (m.unitCost > 0.0) m.unitCost else (matProd?.buyPrice ?: 0.0)
                    val totalCost = round2(m.quantity * unitCost)
                    totalMatCost += totalCost
                    orderMaterialsToInsert.add(
                        OrderItemMaterialEntity(
                            orderId = finalOrder.id,
                            orderItemId = item.id,
                            materialId = m.materialId,
                            materialName = m.materialName.ifBlank { matProd?.name ?: "" },
                            quantity = m.quantity,
                            unitCost = unitCost,
                            totalCost = totalCost,
                            unit = m.unit.ifBlank { matProd?.unit ?: "" }
                        )
                    )
                }
                if (resolvedBuyCost == null || resolvedBuyCost <= 0.0) {
                    resolvedBuyCost = if (item.quantity > 0.0) round2(totalMatCost / item.quantity) else round2(totalMatCost)
                }
            }
            item.copy(orderId = finalOrder.id, buyCost = resolvedBuyCost)
        }
        db.orderDao().insertOrderItems(itemsWithId)
        if (orderMaterialsToInsert.isNotEmpty()) {
            db.orderItemMaterialDao().insertMaterials(orderMaterialsToInsert)
        }
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "إنشاء طلب جديد",
                details = "طلب #${finalOrder.orderNumber} للعميل ${finalOrder.customerName} بقيمة ${finalOrder.finalAmount} ج.م"
            )
        )
        finalOrder
    }

    suspend fun updateOrderStatus(
        orderId: String,
        newStatus: OrderStatus,
        currentUser: UserEntity?
    ) = db.withTransaction {
        val order = db.orderDao().getOrderById(orderId) ?: return@withTransaction
        if (order.status == newStatus.name) return@withTransaction

        if ((order.status == OrderStatus.CANCELLED.name || order.status == OrderStatus.RETURNED.name) &&
            newStatus == OrderStatus.DELIVERED
        ) {
            throw IllegalStateException("لا يمكن تسليم طلب ملغي أو مرتجع. يرجى إنشاء طلب جديد إذا رغب العميل في الشراء.")
        }

        // Disallow cancelling, returning, or changing status of an already delivered order (with saleId).
        // Returns must be processed through ReturnsScreen to ensure consistent accounting and inventory return.
        if (order.saleId != null) {
            if (newStatus == OrderStatus.DELIVERED) {
                // Idempotency: already delivered and sale created, do not duplicate deduction or payment
                return@withTransaction
            }
            throw IllegalStateException("لا يمكن تغيير حالة طلب مسلَّم أو إلغاؤه بعد إصدار فاتورة البيع. الإرجاع يتم عبر شاشة المرتجعات فقط.")
        }

        requireAuthorizedActor(currentUser, Permissions.ORDERS_MANAGE, "تحديث حالة الطلب")

        var linkedSaleId = order.saleId
        var orderPaymentStatus = order.paymentStatus

        // When order is marked as DELIVERED, automatically convert to Sale if not already done
        if (newStatus == OrderStatus.DELIVERED && linkedSaleId == null) {
            val items = db.orderDao().getItemsForOrderSync(orderId)
            val orderMaterials = db.orderItemMaterialDao().getMaterialsForOrder(orderId)
            val materialsByOrderItemId: Map<String, List<CustomJobMaterialInput>> =
                orderMaterials.groupBy { it.orderItemId }.mapValues { (_, list) ->
                    list.map { m ->
                        CustomJobMaterialInput(
                            materialId = m.materialId,
                            materialName = m.materialName,
                            quantity = m.quantity,
                            unitCost = m.unitCost,
                            unit = m.unit
                        )
                    }
                }

            // Validate stock availability across all order items & materials before any writes
            validateStockAvailabilityIfRequired(
                lines = items.map { item ->
                    val prod = db.productDao().getProductById(item.productId)
                    val resolvedType = if (item.itemType == ItemType.CUSTOM_JOB.name) {
                        ItemType.CUSTOM_JOB.name
                    } else {
                        prod?.itemType ?: item.itemType
                    }
                    StockCheckLine(item.id, item.productId, resolvedType, item.quantity)
                },
                materialsPerItem = materialsByOrderItemId
            )

            val defaultAcc = db.accountDao().getAllAccounts().first().firstOrNull { it.isDefault }
                ?: db.accountDao().getAllAccounts().first().firstOrNull()

            // Order is considered paid (paidAmount = finalAmount and SALE_PAYMENT into default account)
            // if paymentStatus == "PAID" OR paymentMethod == "عند الاستلام" OR paymentMethod == "مدفوع مسبقاً".
            // ONLY "آجل" is recorded as customer debt.
            val isCredit = order.paymentMethod == "آجل" && order.paymentStatus != "PAID"
            val isPaid = !isCredit && (order.paymentStatus == "PAID" ||
                    order.paymentMethod == "عند الاستلام" ||
                    order.paymentMethod == "مدفوع مسبقاً" ||
                    order.paymentMethod != "آجل")

            val paidAmount = if (isPaid) order.finalAmount else 0.0
            val remainingAmount = if (isPaid) 0.0 else order.finalAmount
            val effectivePaymentMethod = if (isCredit) "آجل" else order.paymentMethod
            orderPaymentStatus = if (isPaid) "PAID" else "UNPAID"

            val customersList = db.customerDao().getAllCustomers().first()
            val matchedCustomer = if (!order.customerId.isNullOrBlank()) {
                customersList.find { it.id == order.customerId }
            } else {
                customersList.find {
                    (order.customerPhone.isNotBlank() && it.phone == order.customerPhone) || it.name == order.customerName
                }
            }
            var targetCustomerId = order.customerId ?: matchedCustomer?.id
            if (targetCustomerId == null && remainingAmount > 0 && order.customerName.isNotBlank() && order.customerName != "عميل نقدي") {
                val newCust = CustomerEntity(
                    name = order.customerName.trim(),
                    phone = order.customerPhone.trim(),
                    address = order.address.trim(),
                    notes = "عميل طلب أونلاين #${order.orderNumber}",
                    balance = 0.0
                )
                db.customerDao().insertCustomer(newCust)
                targetCustomerId = newCust.id
            }

            val deviceIdx = currentDeviceIndex()
            val nextInv = allocateNextFreeSaleNumber(deviceIdx)
            val roundedOrderPaid = round2(paidAmount)
            val roundedOrderRemaining = round2(remainingAmount)
            val sale = SaleEntity(
                invoiceNumber = nextInv,
                customerId = targetCustomerId,
                customerName = order.customerName,
                totalAmount = order.itemsTotal,
                discountAmount = order.discount,
                finalAmount = order.finalAmount,
                paidAmount = roundedOrderPaid,
                remainingAmount = roundedOrderRemaining,
                paidAtSale = roundedOrderPaid,
                creditAtSale = roundedOrderRemaining,
                paymentMethod = effectivePaymentMethod,
                accountId = if (roundedOrderPaid > 0) defaultAcc?.id else null,
                notes = "تسليم طلب أونلاين #${order.orderNumber} (${order.source}) - طريقة الدفع: $effectivePaymentMethod",
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "مسؤول المبيعات"
            )
            val insertedOrderSaleRow = db.saleDao().insertSaleIgnore(sale)
            if (insertedOrderSaleRow == -1L) {
                throw IllegalStateException("تعذر حفظ فاتورة الطلب بسبب تضارب رقم الفاتورة، يرجى المحاولة مرة أخرى")
            }

            val materialsToInsert = mutableListOf<SaleItemMaterialEntity>()
            val saleItems = items.map { item ->
                val prod = db.productDao().getProductById(item.productId)
                val type = if (item.itemType == ItemType.CUSTOM_JOB.name) {
                    ItemType.CUSTOM_JOB.name
                } else {
                    prod?.itemType ?: item.itemType
                }
                var unitCost = item.buyCost ?: prod?.buyPrice ?: 0.0

                when (type) {
                    ItemType.SERVICE.name -> {
                        val recipe = db.serviceRecipeItemDao().getRecipeForServiceSync(item.productId)
                        var recipeCost = 0.0
                        for (r in recipe) {
                            val consumed = r.quantityPerUnit * item.quantity
                            db.productDao().adjustStock(r.materialId, -consumed)
                            val updatedMat = db.productDao().getProductById(r.materialId)
                            val remStock = updatedMat?.currentStock ?: 0.0
                            db.stockMovementDao().insertMovement(
                                StockMovementEntity(
                                    productId = r.materialId,
                                    productName = r.materialName,
                                    type = StockMovementType.SALE.name,
                                    quantityChange = -consumed,
                                    remainingStockAfter = remStock,
                                    referenceId = sale.id,
                                    referenceNumber = "ORD-${order.orderNumber}",
                                    notes = "استهلاك مواد تنفيذ لطلب #${order.orderNumber}",
                                    userId = currentUser?.id ?: ""
                                )
                            )
                            val c = consumed * (updatedMat?.buyPrice ?: 0.0)
                            recipeCost += c
                            materialsToInsert.add(
                                SaleItemMaterialEntity(
                                    saleId = sale.id,
                                    saleItemId = item.id,
                                    materialId = r.materialId,
                                    materialName = r.materialName,
                                    quantityConsumed = consumed,
                                    unitCost = updatedMat?.buyPrice ?: 0.0,
                                    totalCost = c,
                                    unit = r.unit
                                )
                            )
                        }
                        if (item.quantity > 0) unitCost = recipeCost / item.quantity
                    }
                    ItemType.PRODUCT.name -> {
                        db.productDao().adjustStock(item.productId, -item.quantity)
                        val updated = db.productDao().getProductById(item.productId)
                        db.stockMovementDao().insertMovement(
                            StockMovementEntity(
                                productId = item.productId,
                                productName = item.productName,
                                type = StockMovementType.SALE.name,
                                quantityChange = -item.quantity,
                                remainingStockAfter = updated?.currentStock ?: 0.0,
                                referenceId = sale.id,
                                referenceNumber = "ORD-${order.orderNumber}",
                                notes = "تسليم طلب #${order.orderNumber}",
                                userId = currentUser?.id ?: ""
                            )
                        )
                    }
                    ItemType.MATERIAL.name -> {
                        db.productDao().adjustStock(item.productId, -item.quantity)
                        val updated = db.productDao().getProductById(item.productId)
                        db.stockMovementDao().insertMovement(
                            StockMovementEntity(
                                productId = item.productId,
                                productName = item.productName,
                                type = StockMovementType.SALE.name,
                                quantityChange = -item.quantity,
                                remainingStockAfter = updated?.currentStock ?: 0.0,
                                referenceId = sale.id,
                                referenceNumber = "ORD-${order.orderNumber}",
                                notes = "تسليم طلب #${order.orderNumber}",
                                userId = currentUser?.id ?: ""
                            )
                        )
                        unitCost = updated?.buyPrice ?: item.buyCost ?: prod?.buyPrice ?: 0.0
                    }
                    ItemType.CUSTOM_JOB.name -> {
                        val specified = materialsByOrderItemId[item.id] ?: emptyList()
                        var totalMaterialCost = 0.0
                        for (mat in specified) {
                            val consumed = mat.quantity
                            db.productDao().adjustStock(mat.materialId, -consumed)
                            val updatedMat = db.productDao().getProductById(mat.materialId)
                            val remStock = updatedMat?.currentStock ?: 0.0
                            db.stockMovementDao().insertMovement(
                                StockMovementEntity(
                                    productId = mat.materialId,
                                    productName = mat.materialName,
                                    type = StockMovementType.SALE.name,
                                    quantityChange = -consumed,
                                    remainingStockAfter = remStock,
                                    referenceId = sale.id,
                                    referenceNumber = "ORD-${order.orderNumber}",
                                    notes = "استهلاك خامات لشغل مخصص: ${item.productName} (طلب #${order.orderNumber})",
                                    userId = currentUser?.id ?: ""
                                )
                            )
                            val matUnitCost = if (mat.unitCost > 0) mat.unitCost else (updatedMat?.buyPrice ?: 0.0)
                            val cost = consumed * matUnitCost
                            totalMaterialCost += cost
                            materialsToInsert.add(
                                SaleItemMaterialEntity(
                                    saleId = sale.id,
                                    saleItemId = item.id,
                                    materialId = mat.materialId,
                                    materialName = mat.materialName,
                                    quantityConsumed = consumed,
                                    unitCost = matUnitCost,
                                    totalCost = cost,
                                    unit = mat.unit
                                )
                            )
                        }
                        val matUnitCostAvg = if (item.quantity > 0) totalMaterialCost / item.quantity else 0.0
                        unitCost = if (item.buyCost != null && item.buyCost > 0.0 && kotlin.math.abs(item.buyCost - round2(matUnitCostAvg)) > 0.01) {
                            item.buyCost
                        } else if (specified.isNotEmpty()) {
                            matUnitCostAvg
                        } else {
                            item.buyCost ?: 0.0
                        }
                    }
                    else -> {
                        throw IllegalStateException("نوع الصنف غير معروف ولا يمكن خصم مخزونه: $type")
                    }
                }

                SaleItemEntity(
                    id = item.id,
                    saleId = sale.id,
                    productId = item.productId,
                    productName = item.productName,
                    unitPrice = item.unitPrice,
                    buyCost = unitCost,
                    quantity = item.quantity,
                    discount = item.discount,
                    subtotal = item.subtotal,
                    itemType = type,
                    notes = item.notes
                )
            }
            db.saleDao().insertSaleItems(saleItems)
            if (materialsToInsert.isNotEmpty()) {
                db.saleItemMaterialDao().insertMaterials(materialsToInsert)
            }

            if (paidAmount > 0 && defaultAcc != null) {
                db.accountDao().adjustAccountBalance(defaultAcc.id, paidAmount)
                db.accountDao().insertTransaction(
                    FinancialTransactionEntity(
                        accountId = defaultAcc.id,
                        type = TransactionType.SALE_PAYMENT.name,
                        amount = paidAmount,
                        referenceId = sale.id,
                        referenceNumber = "ORD-${order.orderNumber}",
                        category = "مبيعات أونلاين",
                        notes = "تحصيل طلب مسلم #${order.orderNumber} ($effectivePaymentMethod)",
                        userId = currentUser?.id ?: ""
                    )
                )
            }

            // If customer exists and remaining > 0, post Customer Debt into Customer Ledger
            if (targetCustomerId != null && remainingAmount > 0) {
                postCustomerEntry(
                    customerId = targetCustomerId,
                    type = CustomerLedgerType.SALE.name,
                    debit = remainingAmount,
                    credit = 0.0,
                    refId = sale.id,
                    refNumber = "INV-$nextInv",
                    userId = currentUser?.id ?: "",
                    notes = "فاتورة بيع لطلب آجل #${order.orderNumber}"
                )
            }

            linkedSaleId = sale.id
        }

        val updatedOrder = order.copy(
            status = newStatus.name,
            paymentStatus = orderPaymentStatus,
            saleId = linkedSaleId,
            deliveredAt = if (newStatus == OrderStatus.DELIVERED) System.currentTimeMillis() else order.deliveredAt
        )
        db.orderDao().updateOrder(updatedOrder)
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "تحديث حالة طلب",
                details = "طلب #${order.orderNumber} أصبحت حالته: ${newStatus.name}"
            )
        )
    }

    suspend fun getShipmentForOrder(orderId: String): ShipmentEntity? =
        db.shipmentDao().getShipmentForOrder(orderId)

    fun getShipmentForOrderFlow(orderId: String): Flow<ShipmentEntity?> =
        db.shipmentDao().getShipmentForOrderFlow(orderId)

    suspend fun saveShipment(
        shipment: ShipmentEntity,
        currentUser: UserEntity?
    ): ShipmentEntity = db.withTransaction {
        requireAuthorizedActor(currentUser, Permissions.ORDERS_MANAGE, "حفظ بوليصة شحن")
        require(shipment.orderId.isNotBlank()) { "رقم الطلب مطلوب لبوليصة الشحن" }
        val order = db.orderDao().getOrderById(shipment.orderId)
            ?: throw IllegalArgumentException("الطلب غير موجود")
        val existing = db.shipmentDao().getShipmentForOrder(shipment.orderId)
        val now = System.currentTimeMillis()
        val toSave = if (existing != null) {
            shipment.copy(
                id = existing.id,
                orderId = existing.orderId,
                parcelCount = shipment.parcelCount.coerceAtLeast(1),
                codAmount = round2(shipment.codAmount.coerceAtLeast(0.0)),
                createdAt = existing.createdAt,
                updatedAt = now,
                printedCount = existing.printedCount,
                lastPrintedAt = existing.lastPrintedAt
            )
        } else {
            shipment.copy(
                parcelCount = shipment.parcelCount.coerceAtLeast(1),
                codAmount = round2(shipment.codAmount.coerceAtLeast(0.0)),
                createdAt = if (shipment.createdAt > 0L) shipment.createdAt else now,
                updatedAt = now
            )
        }
        if (existing != null) {
            db.shipmentDao().updateShipment(toSave)
        } else {
            val insertedShip = db.shipmentDao().insertShipmentIgnore(toSave)
            if (insertedShip == -1L) {
                db.shipmentDao().updateShipment(toSave)
            }
        }
        val orderNumLabel = order.orderNumber.toString()
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = if (existing == null) "إنشاء بوليصة شحن" else "تعديل بوليصة شحن",
                details = "إنشاء/تعديل بوليصة شحن لطلب #$orderNumLabel"
            )
        )
        toSave
    }

    suspend fun deleteShipment(orderId: String, currentUser: UserEntity?) = db.withTransaction {
        requireAuthorizedActor(currentUser, Permissions.ORDERS_MANAGE, "حذف بوليصة شحن")
        val order = db.orderDao().getOrderById(orderId)
        db.shipmentDao().deleteShipmentByOrderId(orderId)
        val orderNumLabel = order?.orderNumber?.toString() ?: orderId
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "حذف بوليصة شحن",
                details = "حذف بوليصة شحن لطلب #$orderNumLabel"
            )
        )
    }

    suspend fun markShipmentPrinted(orderId: String, currentUser: UserEntity? = null) = db.withTransaction {
        if (currentUser != null) {
            requireAuthorizedActor(currentUser, Permissions.ORDERS_MANAGE, "طباعة بوليصة شحن")
        }
        val now = System.currentTimeMillis()
        db.shipmentDao().incrementPrintedCount(orderId, now)
    }

    // Insert Account (records INITIAL_BALANCE transaction when opening balance != 0)
    suspend fun insertAccount(account: AccountEntity, currentUser: UserEntity?) = db.withTransaction {
        val actor = requireAuthorizedActor(currentUser, Permissions.ACCOUNTS_TRANSFER, "إضافة حساب خزينة")
        val existing = db.accountDao().getAccountById(account.id)
        if (existing != null) {
            // Preserve stored balance when updating account metadata
            db.accountDao().updateAccount(account.copy(balance = existing.balance))
            return@withTransaction
        }
        val roundedOpening = round2(account.balance)
        val accountToInsert = account.copy(balance = roundedOpening)
        db.accountDao().insertAccount(accountToInsert)
        if (abs(roundedOpening) > 0.0001) {
            db.accountDao().insertTransaction(
                FinancialTransactionEntity(
                    accountId = accountToInsert.id,
                    type = TransactionType.INITIAL_BALANCE.name,
                    amount = roundedOpening,
                    referenceId = accountToInsert.id,
                    referenceNumber = "OPENING-ACC",
                    category = "رصيد افتتاحي",
                    notes = "رصيد افتتاحي عند إنشاء الحساب: ${accountToInsert.name}",
                    userId = actor.id
                )
            )
        }
    }

    /**
     * Initializes a completely clean database for production use.
     * Ensures essential system setup (Admin user, default cash account with 0 balance, store settings)
     * without creating any demo, mock, or sample data.
     * - On a fresh install with an empty database (seedLegacyDefaultPin = false): creates the main Admin
     *   WITHOUT a default PIN (pinHash = "", pinSalt = "", mustChangePin = false).
     * - On upgrade with existing operational data or when seedLegacyDefaultPin = true: creates the Admin
     *   with default PIN 1234 and mustChangePin = true.
     */
    suspend fun initializeCleanDatabase(
        seedLegacyDefaultPin: Boolean = false
    ) = db.withTransaction {
        val currentSettings = db.storeSettingsDao().getSettings()
        val isSampleFlagged = currentSettings?.sampleDataLoaded == true
        val hasDemoProduct = db.productDao().getProductById("prod_1") != null
        val hasDemoSale = db.saleDao().getSaleById("sample_sale_1") != null
        val hasDemoCustomer = db.customerDao().getCustomerById("cust_1") != null
        val hasDemoSupplier = db.supplierDao().getSupplierById("supp_1") != null

        // Safe detection and removal of old development demo/seed records first
        if (isSampleFlagged || hasDemoProduct || hasDemoSale || hasDemoCustomer || hasDemoSupplier) {
            clearOperationalDataInternal()
        }

        // 1. Ensure essential Admin User exists if no users are registered
        if (db.userDao().getUserCount() == 0) {
            val hasRealOperationalData = db.productDao().getAllProducts().first().isNotEmpty() ||
                    db.saleDao().getAllSales().first().isNotEmpty() ||
                    db.customerDao().getAllCustomersList().isNotEmpty() ||
                    db.supplierDao().getAllSuppliers().first().isNotEmpty() ||
                    db.purchaseDao().getAllPurchases().first().isNotEmpty() ||
                    db.expenseDao().getAllExpenses().first().isNotEmpty() ||
                    db.incomeDao().getAllIncomes().first().isNotEmpty() ||
                    db.orderDao().getAllOrders().first().isNotEmpty()

            val shouldUseLegacyPin = seedLegacyDefaultPin || hasRealOperationalData
            val salt = if (shouldUseLegacyPin) SecurityUtils.generateSalt() else ""
            val hash = if (shouldUseLegacyPin) SecurityUtils.hashPin("1234", salt) else ""
            val adminUser = UserEntity(
                id = "admin_user",
                username = "admin",
                pinCode = "",
                pinSalt = salt,
                pinHash = hash,
                mustChangePin = shouldUseLegacyPin,
                fullName = "مدير المتجر",
                role = UserRole.ADMIN.name,
                permissions = Permissions.getAllPermissions().joinToString(",")
            )
            db.userDao().insertUser(adminUser)
        }

        // 2. Ensure default store settings exist
        if (db.storeSettingsDao().getSettings() == null) {
            db.storeSettingsDao().updateSettings(
                StoreSettingsEntity(
                    id = 1,
                    storeName = "متجري",
                    currencySymbol = "ج.م",
                    currencyCode = "EGP",
                    sampleDataLoaded = false,
                    activeUserId = "admin_user"
                )
            )
        }

        // 3. Ensure default cash drawer account exists with 0.0 balance
        val defaultAcc = db.accountDao().getAccountById("acc_cash")
        if (defaultAcc == null) {
            db.accountDao().insertAccount(
                AccountEntity(
                    id = "acc_cash",
                    name = "الخزينة الرئيسية (كاش)",
                    type = AccountType.CASH_DRAWER.name,
                    balance = 0.0,
                    isDefault = true
                )
            )
        }
    }

    /**
     * Restores a JSON backup into the database after verifying BACKUP_RESTORE permission.
     */
    suspend fun restoreBackup(
        jsonString: String,
        currentUser: UserEntity?,
        context: android.content.Context? = null,
        backupPassword: String? = null,
        rawBytes: ByteArray? = null,
        resetDriveOnSuccess: Boolean = true
    ): com.example.util.RestoreOutcome {
        requireAuthorizedActor(currentUser, Permissions.BACKUP_RESTORE, "استعادة نسخة احتياطية")
        val outcome = if (rawBytes != null) {
            com.example.util.BackupHelper.restoreBackupBytesWithDetails(
                db = db,
                rawBytes = rawBytes,
                context = context,
                backupPassword = backupPassword
            )
        } else {
            com.example.util.BackupHelper.restoreBackupJsonWithDetails(
                db = db,
                jsonString = jsonString,
                context = context,
                backupPassword = backupPassword
            )
        }
        if (outcome.success) {
            onAllBiometricsReset?.invoke()
            com.example.core.security.BiometricSettingsManager.peekInstance()?.clearAllPatterns()
            if (resetDriveOnSuccess) {
                com.example.util.GoogleDriveManager.peekInstance()?.signOut()
            }
        }
        return outcome
    }

    /**
     * Safely resets all operational data (products, customers, suppliers, sales, purchases,
     * returns, orders, expenses, incomes, inventory, and transactions).
     * Strictly preserves:
     * - Admin user and all user login credentials
     * - Store settings and business configurations
     * - Default cash account (reset to 0.0 balance)
     */
    suspend fun clearOperationalData(currentUser: UserEntity?) {
        requireAuthorizedActor(currentUser, Permissions.DATA_WIPE, "مسح وتصفير بيانات المتجر")
        com.example.util.BackupHelper.backupMutex.withLock {
            clearOperationalDataInternal()
        }
        onAllBiometricsReset?.invoke()
        com.example.core.security.BiometricSettingsManager.peekInstance()?.clearAllPatterns()
        com.example.util.GoogleDriveManager.peekInstance()?.signOut()
        com.example.util.invoice.PrinterPrefs.clearIfInitialized()
        com.example.util.scan.PosPrefs.clearIfInitialized()
    }

    suspend fun clearAllData(currentUser: UserEntity?) {
        requireAuthorizedActor(currentUser, Permissions.DATA_WIPE, "مسح وتصفير بيانات المتجر")
        com.example.util.BackupHelper.backupMutex.withLock {
            clearOperationalDataInternal()
        }
        onAllBiometricsReset?.invoke()
        com.example.core.security.BiometricSettingsManager.peekInstance()?.clearAllPatterns()
        com.example.util.GoogleDriveManager.peekInstance()?.signOut()
        com.example.util.invoice.PrinterPrefs.clearIfInitialized()
        com.example.util.scan.PosPrefs.clearIfInitialized()
    }

    private suspend fun clearOperationalDataInternal() = db.withTransaction {
        // Operational records
        db.saleDao().deleteAllSaleItems()
        db.saleDao().deleteAllSales()
        db.purchaseDao().deleteAllPurchaseItems()
        db.purchaseDao().deleteAllPurchases()
        db.returnDao().deleteAllReturnItems()
        db.returnDao().deleteAllReturns()
        db.shipmentDao().deleteAllShipments()
        db.orderItemMaterialDao().deleteAll()
        db.noteDao().deleteAll()
        db.orderDao().deleteAllOrderItems()
        db.orderDao().deleteAllOrders()
        db.stockMovementDao().deleteAllStockMovements()
        db.inventoryCountDao().deleteAllInventoryCountItems()
        db.inventoryCountDao().deleteAllInventoryCounts()
        db.accountDao().deleteAllTransactions()
        db.expenseDao().deleteAllExpenses()
        db.incomeDao().deleteAllIncomes()
        db.productDao().deleteAllProducts()
        db.categoryDao().deleteAllCategories()
        db.serviceRecipeItemDao().deleteAll()
        db.saleItemMaterialDao().deleteAll()
        db.customerDao().deleteAllCustomers()
        db.supplierDao().deleteAllSuppliers()
        db.customerLedgerDao().deleteAll()
        db.supplierLedgerDao().deleteAll()
        db.auditLogDao().deleteAllAuditLogs()

        // Reset treasury accounts: delete secondary accounts and reset cash drawer to 0.0
        db.accountDao().deleteNonDefaultAccounts()
        val cashAccount = db.accountDao().getAccountById("acc_cash")
        if (cashAccount != null) {
            db.accountDao().updateAccount(cashAccount.copy(balance = 0.0))
        } else {
            db.accountDao().insertAccount(
                AccountEntity(
                    id = "acc_cash",
                    name = "الخزينة الرئيسية (كاش)",
                    type = AccountType.CASH_DRAWER.name,
                    balance = 0.0,
                    isDefault = true
                )
            )
        }

        // Preserve all user accounts; if empty ensure Admin user without default PIN
        if (db.userDao().getUserCount() == 0) {
            val adminUser = UserEntity(
                id = "admin_user",
                username = "admin",
                pinCode = "",
                pinHash = "",
                pinSalt = "",
                mustChangePin = false,
                fullName = "مدير المتجر",
                role = UserRole.ADMIN.name,
                permissions = Permissions.getAllPermissions().joinToString(",")
            )
            db.userDao().insertUser(adminUser)
        }

        // Update settings: mark sampleDataLoaded = false, preserve other store settings
        val settings = db.storeSettingsDao().getSettings() ?: StoreSettingsEntity()
        db.storeSettingsDao().updateSettings(settings.copy(sampleDataLoaded = false))
    }

    // Reconciliation Checks (فحص التطابق)
    suspend fun getCustomerReconciliationDiscrepancies(): List<CustomerDiscrepancy> {
        val customers = db.customerDao().getAllCustomersList()
        val discrepancies = mutableListOf<CustomerDiscrepancy>()
        for (c in customers) {
            val openSales = db.saleDao().getOpenInvoicesForCustomer(c.id)
            val openInvoicesSum = round2(openSales.sumOf { maxOf(0.0, it.remainingAmount - it.debtOffsetAmount) })
            val ledgerEntries = db.customerLedgerDao().getLedgerForCustomerSync(c.id)
            val ledgerBal = ledgerEntries.lastOrNull()?.runningBalance ?: 0.0
            val diff = round2(c.balance - openInvoicesSum)
            if (Math.abs(c.balance - ledgerBal) > 0.01 || (c.balance > 0 && Math.abs(diff) > 0.01)) {
                discrepancies.add(
                    CustomerDiscrepancy(
                        customer = c,
                        cachedBalance = c.balance,
                        ledgerBalance = ledgerBal,
                        openInvoicesSum = openInvoicesSum,
                        difference = diff
                    )
                )
            }
        }
        return discrepancies
    }

    suspend fun reconcileCustomer(customerId: String, reason: String, currentUser: UserEntity?) = db.withTransaction {
        requireAuthorizedActor(currentUser, Permissions.CUSTOMERS_ADJUST_BALANCE, "تسوية رصيد العميل")
        val customer = db.customerDao().getCustomerById(customerId) ?: return@withTransaction
        val openSales = db.saleDao().getOpenInvoicesForCustomer(customerId)
        val openInvoicesSum = round2(openSales.sumOf { maxOf(0.0, it.remainingAmount - it.debtOffsetAmount) })
        adjustCustomerBalance(
            customerId = customerId,
            newBalance = openInvoicesSum,
            reason = "تسوية فحص التطابق مع الفواتير النشطة: $reason",
            currentUser = currentUser
        )
    }

    suspend fun getSupplierReconciliationDiscrepancies(): List<SupplierDiscrepancy> {
        val suppliers = db.supplierDao().getAllSuppliers().first()
        val discrepancies = mutableListOf<SupplierDiscrepancy>()
        for (s in suppliers) {
            val ledgerEntries = db.supplierLedgerDao().getLedgerForSupplierSync(s.id)
            val ledgerBal = ledgerEntries.lastOrNull()?.runningBalance ?: 0.0
            val diff = round2(s.balance - ledgerBal)
            if (Math.abs(diff) > 0.01) {
                discrepancies.add(
                    SupplierDiscrepancy(
                        supplier = s,
                        cachedBalance = s.balance,
                        ledgerBalance = ledgerBal,
                        difference = diff
                    )
                )
            }
        }
        return discrepancies
    }

    // =========================================================================
    // NOTES (Private per-user + optional shared notes with 30-day trash purge)
    // =========================================================================

    fun observeNotes(
        userId: String,
        filter: NoteFilter,
        query: String,
        limit: Int = 100
    ): Flow<List<NoteEntity>> {
        if (userId.isBlank()) return kotlinx.coroutines.flow.flowOf(emptyList())
        return db.noteDao().queryNotes(
            userId = userId,
            filter = filter.name,
            query = query.trim(),
            limit = limit.coerceAtLeast(1)
        )
    }

    suspend fun queryNotesSync(
        userId: String,
        filter: NoteFilter,
        query: String = "",
        limit: Int = 100
    ): List<NoteEntity> {
        if (userId.isBlank()) return emptyList()
        return db.noteDao().queryNotesSync(
            userId = userId,
            filter = filter.name,
            query = query.trim(),
            limit = limit.coerceAtLeast(1)
        )
    }

    fun observeDueRemindersCount(userId: String, now: Long): Flow<Int> {
        if (userId.isBlank()) return kotlinx.coroutines.flow.flowOf(0)
        return db.noteDao().countDueReminders(userId, now)
    }

    suspend fun getNoteByIdForUser(noteId: String, userId: String): NoteEntity? {
        if (userId.isBlank()) return null
        val note = db.noteDao().getNoteById(noteId) ?: return null
        // Strict privacy: private notes are ONLY visible to their owner (even ADMIN cannot view them)
        if (!note.isShared && note.ownerUserId != userId) return null
        // Deleted notes are only visible to their owner in Trash
        if (note.deletedAt != null && note.ownerUserId != userId) return null
        return note
    }

    suspend fun saveNote(note: NoteEntity, actor: UserEntity): NoteEntity {
        val now = System.currentTimeMillis()
        val existing = db.noteDao().getNoteById(note.id)
        if (existing != null && existing.ownerUserId != actor.id) {
            throw IllegalStateException("فقط صاحب الملاحظة يمكنه تعديلها")
        }
        val normalizedColor = NoteColorKey.fromKey(note.colorKey).name
        val effectiveReminder = if (note.isArchived || note.deletedAt != null) null else note.reminderAt
        val toSave = if (existing == null) {
            note.copy(
                colorKey = normalizedColor,
                ownerUserId = actor.id,
                ownerName = actor.fullName.ifBlank { actor.username },
                reminderAt = effectiveReminder,
                createdAt = if (note.createdAt > 0L) note.createdAt else now,
                updatedAt = now
            )
        } else {
            note.copy(
                colorKey = normalizedColor,
                ownerUserId = existing.ownerUserId,
                ownerName = existing.ownerName.ifBlank { actor.fullName.ifBlank { actor.username } },
                reminderAt = effectiveReminder,
                createdAt = existing.createdAt,
                updatedAt = now
            )
        }
        db.noteDao().insertNote(toSave)
        return toSave
    }

    suspend fun toggleNotePin(noteId: String, actor: UserEntity): NoteEntity {
        val existing = db.noteDao().getNoteById(noteId)
            ?: throw IllegalStateException("الملاحظة غير موجودة")
        if (existing.ownerUserId != actor.id) {
            throw IllegalStateException("فقط صاحب الملاحظة يمكنه تعديلها")
        }
        val updated = existing.copy(
            isPinned = !existing.isPinned,
            updatedAt = System.currentTimeMillis()
        )
        db.noteDao().updateNote(updated)
        return updated
    }

    suspend fun toggleNoteArchive(noteId: String, actor: UserEntity): NoteEntity {
        val existing = db.noteDao().getNoteById(noteId)
            ?: throw IllegalStateException("الملاحظة غير موجودة")
        if (existing.ownerUserId != actor.id) {
            throw IllegalStateException("فقط صاحب الملاحظة يمكنه تعديلها")
        }
        val newArchived = !existing.isArchived
        val updated = existing.copy(
            isArchived = newArchived,
            isPinned = if (newArchived) false else existing.isPinned,
            reminderAt = if (newArchived) null else existing.reminderAt,
            updatedAt = System.currentTimeMillis()
        )
        db.noteDao().updateNote(updated)
        return updated
    }

    suspend fun softDeleteNote(noteId: String, actor: UserEntity, now: Long = System.currentTimeMillis()) {
        val existing = db.noteDao().getNoteById(noteId) ?: return
        if (existing.ownerUserId != actor.id) {
            throw IllegalStateException("فقط صاحب الملاحظة يمكنه حذفها")
        }
        db.noteDao().softDeleteNote(id = noteId, deletedAt = now, updatedAt = now)
    }

    suspend fun restoreNote(noteId: String, actor: UserEntity, now: Long = System.currentTimeMillis()) {
        val existing = db.noteDao().getNoteById(noteId) ?: return
        if (existing.ownerUserId != actor.id) {
            throw IllegalStateException("فقط صاحب الملاحظة يمكنه استرجاعها")
        }
        db.noteDao().restoreNote(id = noteId, updatedAt = now)
    }

    suspend fun deleteNotePermanently(noteId: String, actor: UserEntity) {
        val existing = db.noteDao().getNoteById(noteId) ?: return
        if (existing.ownerUserId != actor.id) {
            throw IllegalStateException("فقط صاحب الملاحظة يمكنه حذفها نهائياً")
        }
        db.noteDao().deleteNotePermanently(noteId)
    }

    suspend fun purgeExpiredTrashNotes(
        now: Long = System.currentTimeMillis(),
        retentionDays: Long = 30L
    ): Int {
        val cutoff = now - (retentionDays * 24L * 60L * 60L * 1000L)
        return db.noteDao().purgeExpiredTrash(cutoff)
    }
}

data class CustomerDiscrepancy(
    val customer: CustomerEntity,
    val cachedBalance: Double,
    val ledgerBalance: Double,
    val openInvoicesSum: Double,
    val difference: Double
)

data class SupplierDiscrepancy(
    val supplier: SupplierEntity,
    val cachedBalance: Double,
    val ledgerBalance: Double,
    val difference: Double
)
