package com.example.data.repository

import androidx.room.withTransaction
import com.example.core.security.AuthManager
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.util.DuplicateGuard
import com.example.util.InvoiceNumbering
import com.example.util.UnitPolicy
import com.example.util.round2
import com.example.util.SecurityUtils
import com.example.util.StoreSettingsValidator
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import kotlin.math.abs

typealias DuplicateEntityException = com.example.util.DuplicateEntityException

class StoreRepository(
    private val db: AppDatabase,
    private val deviceIndexProvider: () -> Int = { 0 }
) {

    private val ordersDelegate = StoreOrdersDelegate(db, this)
    private val salesReturnsDelegate = StoreSalesReturnsDelegate(db, this)
    private val financeLedgerDelegate = StoreFinanceLedgerDelegate(db, this)
    private val notesDelegate = StoreNotesDelegate(db)

    internal fun currentDeviceIndex(): Int = deviceIndexProvider().coerceIn(
        InvoiceNumbering.MIN_DEVICE_INDEX,
        InvoiceNumbering.MAX_DEVICE_INDEX
    )

    internal suspend fun currentDeviceIdOrNull(): String? =
        db.syncDao().getStateValue(SyncStateEntity.KEY_DEVICE_ID)?.takeIf { it.isNotBlank() }

    internal suspend fun allocateNextFreeSaleNumber(deviceIdx: Int): Long {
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

    internal suspend fun allocateNextFreeReturnNumber(deviceIdx: Int): Long {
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
    val totalInventoryCost: Flow<Double?> = db.productDao().getTotalInventoryCostValue().map { it?.let(::round2) }
    val totalInventoryRetail: Flow<Double?> = db.productDao().getTotalInventoryRetailValue().map { it?.let(::round2) }
    val inventoryTotals: Flow<com.example.data.local.dao.InventoryTotals> = db.productDao().getInventoryTotals().map {
        it.copy(
            costTotal = round2(it.costTotal),
            retailTotal = round2(it.retailTotal)
        )
    }
    val totalCustomerDebt: Flow<Double?> = db.customerDao().getTotalCustomerDebt().map { it?.let(::round2) }
    val receivablesTotal: Flow<Double> = db.customerDao().getReceivablesTotal().map { round2(it) }
    val customerCreditsTotal: Flow<Double> = db.customerDao().getCustomerCreditsTotal().map { round2(it) }
    val totalSupplierDebt: Flow<Double?> = db.supplierDao().getTotalSupplierDebt().map { it?.let(::round2) }
    val payablesTotal: Flow<Double> = db.supplierDao().getPayablesTotal().map { round2(it) }
    val supplierAdvancesTotal: Flow<Double> = db.supplierDao().getSupplierAdvancesTotal().map { round2(it) }
    val totalAccountsBalance: Flow<Double?> = db.accountDao().getTotalAccountsBalance().map { it?.let(::round2) }
    val totalBalance: Flow<Double> = db.accountDao().getTotalBalance().map { round2(it) }
    val allTransactions: Flow<List<FinancialTransactionEntity>> = db.accountDao().getAllTransactions()
    val recentSales: Flow<List<SaleEntity>> = db.saleDao().getRecentSales(4)
    val totalSalesCount: Flow<Int> = db.saleDao().getTotalSalesCountFlow()
    val totalPurchasesCount: Flow<Int> = db.purchaseDao().getTotalPurchasesCountFlow()
    val totalExpensesCount: Flow<Int> = db.expenseDao().getTotalExpensesCountFlow()
    val totalIncomesCount: Flow<Int> = db.incomeDao().getTotalIncomesCountFlow()
    val totalTransactionsCount: Flow<Int> = db.accountDao().getTotalTransactionsCountFlow()
    val totalAuditLogsCount: Flow<Int> = db.auditLogDao().getTotalLogsCount()
    val totalOrdersCount: Flow<Int> = db.orderDao().getTotalOrdersCount()

    // Lightweight alert counts & filtered alert lists (SQL-backed)
    val lowStockAlertCount: Flow<Int> = db.productDao().getLowStockAlertCount()
    val lowStockAlertItems: Flow<List<ProductEntity>> = db.productDao().getLowStockAlertItems()
    val customerDebtsAlertCount: Flow<Int> = db.customerDao().getActiveCustomersWithDebtCount()
    val customersWithDebtAlert: Flow<List<CustomerEntity>> = db.customerDao().getActiveCustomersWithDebt()
    val supplierDebtsAlertCount: Flow<Int> = db.supplierDao().getActiveSuppliersWithDebtCount()
    val suppliersWithDebtAlert: Flow<List<SupplierEntity>> = db.supplierDao().getActiveSuppliersWithDebt()

    fun searchProductsLimited(query: String, limit: Int): Flow<List<ProductEntity>> =
        db.productDao().searchProductsLimited(query, limit)

    fun searchCustomersLimited(query: String, limit: Int): Flow<List<CustomerEntity>> =
        db.customerDao().searchCustomersLimited(query, limit)

    fun searchSuppliersLimited(query: String, limit: Int): Flow<List<SupplierEntity>> =
        db.supplierDao().searchSuppliersLimited(query, limit)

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

    fun getReturnsHistoryPaged(query: String, limit: Int, typeFilter: String = ""): Flow<List<ReturnEntity>> =
        db.returnDao().getReturnsHistoryPaged(query, limit, InvoiceNumbering.parse(query), typeFilter)
    fun getReturnsHistoryMatchingCount(query: String, typeFilter: String = ""): Flow<Int> =
        db.returnDao().getReturnsHistoryMatchingCount(query, InvoiceNumbering.parse(query), typeFilter)

    fun getReturnsForSupplierPaged(supplierId: String, limit: Int = 50): Flow<List<ReturnEntity>> =
        db.returnDao().getReturnsForSupplierPaged(supplierId, limit)

    fun getVoidedPurchaseReturnIdsFlow(): Flow<List<String>> =
        db.returnDao().getVoidedPurchaseReturnIdsFlow()

    suspend fun getVoidedPurchaseReturnIds(): Set<String> =
        db.returnDao().getVoidedPurchaseReturnIds().toSet()

    suspend fun getReturnItemsByReturnId(returnId: String): List<ReturnItemEntity> =
        db.returnDao().getReturnItemsByReturnId(returnId)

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

    fun getMovementsForProductPaged(productId: String, limit: Int): Flow<List<StockMovementEntity>> =
        db.stockMovementDao().getMovementsForProductPaged(productId, limit)
    fun getMovementsCountForProduct(productId: String): Flow<Int> =
        db.stockMovementDao().getMovementsCountForProduct(productId)

    // Local-only inventory count draft operations
    fun getActiveInventoryDraftFlow(): Flow<InventoryCountDraftEntity?> =
        db.inventoryCountDao().getActiveDraftFlow()

    suspend fun getActiveInventoryDraftSync(): InventoryCountDraftEntity? =
        db.inventoryCountDao().getActiveDraftSync()

    fun getInventoryDraftItemsFlow(draftId: String): Flow<List<InventoryCountDraftItemEntity>> =
        db.inventoryCountDao().getDraftItemsFlow(draftId)

    suspend fun getInventoryDraftItemsSync(draftId: String): List<InventoryCountDraftItemEntity> =
        db.inventoryCountDao().getDraftItemsSync(draftId)

    suspend fun saveInventoryCountDraft(
        draft: InventoryCountDraftEntity,
        items: List<InventoryCountDraftItemEntity>
    ) = db.withTransaction {
        db.inventoryCountDao().upsertDraft(draft)
        db.inventoryCountDao().deleteDraftItemsForDraft(draft.id)
        if (items.isNotEmpty()) {
            db.inventoryCountDao().upsertDraftItems(items.map { it.copy(draftId = draft.id) })
        }
    }

    suspend fun deleteInventoryCountDraft(draftId: String) = db.withTransaction {
        db.inventoryCountDao().deleteDraftItemsForDraft(draftId)
        db.inventoryCountDao().deleteDraftById(draftId)
    }

    suspend fun getPostCountStockChanges(
        lines: List<InventoryCountLineInput>
    ): Map<String, PostCountStockChangeSummary> {
        if (lines.isEmpty()) return emptyMap()
        val deduped = lines.associateBy { it.productId }.values.toList()
        val productIds = deduped.map { it.productId }
        val minCountedAt = deduped.minOf { it.countedAt }
        val movements = db.stockMovementDao().getMovementsForProductsSince(productIds, minCountedAt)
        val movementsByProduct = movements.groupBy { it.productId }
        val productsById = db.productDao().getProductsByIds(productIds).associateBy { it.id }

        val result = linkedMapOf<String, PostCountStockChangeSummary>()
        for (line in deduped) {
            val prod = productsById[line.productId] ?: continue
            val currentStock = UnitPolicy.roundQty(prod.currentStock)
            val afterMoves = movementsByProduct[line.productId].orEmpty()
                .filter { it.date > line.countedAt }
            val netAfterMoves = UnitPolicy.roundQty(afterMoves.sumOf { it.quantityChange })
            val stockDrift = UnitPolicy.roundQty(currentStock - line.systemQtyAtCount)
            if (afterMoves.isNotEmpty() || abs(stockDrift) > UnitPolicy.QTY_EPSILON) {
                result[line.productId] = PostCountStockChangeSummary(
                    productId = line.productId,
                    movementCount = maxOf(afterMoves.size, 1),
                    netChangeAfterCount = if (afterMoves.isNotEmpty()) netAfterMoves else stockDrift,
                    currentSystemStock = currentStock
                )
            }
        }
        return result
    }

    fun getAuditLogsPaged(limit: Int): Flow<List<AuditLogEntity>> =
        db.auditLogDao().getLogsPaged(limit)

    fun getOrdersPaged(
        statusFilter: String,
        query: String,
        limit: Int,
        startTimeMs: Long? = null,
        endTimeMs: Long? = null,
        governorate: String = "",
        shippingCompany: String = ""
    ): Flow<List<OrderEntity>> {
        val normalizedQuery = com.example.util.PhoneNumberFormatter.normalizeArabicDigits(query).trim()
        return db.orderDao().getOrdersPaged(
            statusFilter = statusFilter,
            query = normalizedQuery,
            limit = limit,
            parsedNumber = InvoiceNumbering.parse(normalizedQuery),
            startTimeMs = startTimeMs,
            endTimeMs = endTimeMs,
            governorate = governorate.trim(),
            shippingCompany = shippingCompany.trim()
        )
    }

    fun getOrdersMatchingCount(
        statusFilter: String,
        query: String,
        startTimeMs: Long? = null,
        endTimeMs: Long? = null,
        governorate: String = "",
        shippingCompany: String = ""
    ): Flow<Int> {
        val normalizedQuery = com.example.util.PhoneNumberFormatter.normalizeArabicDigits(query).trim()
        return db.orderDao().getOrdersMatchingCount(
            statusFilter = statusFilter,
            query = normalizedQuery,
            parsedNumber = InvoiceNumbering.parse(normalizedQuery),
            startTimeMs = startTimeMs,
            endTimeMs = endTimeMs,
            governorate = governorate.trim(),
            shippingCompany = shippingCompany.trim()
        )
    }

    fun getOrderStatusCounts(
        query: String = "",
        startTimeMs: Long? = null,
        endTimeMs: Long? = null,
        governorate: String = "",
        shippingCompany: String = ""
    ): Flow<com.example.data.local.dao.OrderStatusCounts> {
        val normalizedQuery = com.example.util.PhoneNumberFormatter.normalizeArabicDigits(query).trim()
        return db.orderDao().getOrderStatusCounts(
            query = normalizedQuery,
            parsedNumber = InvoiceNumbering.parse(normalizedQuery),
            startTimeMs = startTimeMs,
            endTimeMs = endTimeMs,
            governorate = governorate.trim(),
            shippingCompany = shippingCompany.trim()
        )
    }

    fun getDistinctShipmentGovernorates(): Flow<List<String>> =
        db.shipmentDao().getDistinctGovernorates()

    fun getDistinctShippingCompanies(): Flow<List<String>> =
        db.shipmentDao().getDistinctShippingCompanies()

    fun getShipmentsForOrderIds(orderIds: List<String>): Flow<List<ShipmentEntity>> =
        if (orderIds.isEmpty()) kotlinx.coroutines.flow.flowOf(emptyList())
        else db.shipmentDao().getShipmentsForOrderIds(orderIds)

    // SQL Period Aggregates & Paged Limit/Offset Queries
    fun getSalesPeriodAggregate(startTime: Long, endTime: Long) =
        db.saleDao().getSalesPeriodAggregate(startTime, endTime)
    suspend fun getSalesPeriodAggregateSync(startTime: Long, endTime: Long) =
        db.saleDao().getSalesPeriodAggregateSync(startTime, endTime)

    fun getSaleItemsCogsAggregate(startTime: Long, endTime: Long) =
        db.saleDao().getSaleItemsCogsAggregate(startTime, endTime)
    suspend fun getSaleItemsCogsAggregateSync(startTime: Long, endTime: Long) =
        db.saleDao().getSaleItemsCogsAggregateSync(startTime, endTime)

    fun getDailySalesAggregates(startTime: Long, endTime: Long, tzOffsetMillis: Long) =
        db.saleDao().getDailySalesAggregates(startTime, endTime, tzOffsetMillis)
    suspend fun getDailySalesAggregatesSync(startTime: Long, endTime: Long, tzOffsetMillis: Long) =
        db.saleDao().getDailySalesAggregatesSync(startTime, endTime, tzOffsetMillis)

    fun getCategorySalesAggregates(startTime: Long, endTime: Long) =
        db.saleDao().getCategorySalesAggregates(startTime, endTime)
    suspend fun getCategorySalesAggregatesSync(startTime: Long, endTime: Long) =
        db.saleDao().getCategorySalesAggregatesSync(startTime, endTime)

    fun getTopSellingItemsBetween(startTime: Long, endTime: Long, limit: Int = 5) =
        db.saleDao().getTopSellingItemsBetween(startTime, endTime, limit)
    suspend fun getTopSellingItemsBetweenSync(startTime: Long, endTime: Long, limit: Int = 5) =
        db.saleDao().getTopSellingItemsBetweenSync(startTime, endTime, limit)

    fun getActiveSalesBetweenPaged(startTime: Long, endTime: Long, limit: Int, offset: Int = 0) =
        db.saleDao().getActiveSalesBetweenPaged(startTime, endTime, limit, offset)
    suspend fun getActiveSalesBetweenPagedSync(startTime: Long, endTime: Long, limit: Int, offset: Int = 0) =
        db.saleDao().getActiveSalesBetweenPagedSync(startTime, endTime, limit, offset)

    fun getSaleItemsForProductBetweenPaged(
        productId: String,
        productName: String,
        startTime: Long,
        endTime: Long,
        limit: Int,
        offset: Int = 0
    ) = db.saleDao().getSaleItemsForProductBetweenPaged(productId, productName, startTime, endTime, limit, offset)

    fun getReturnsPeriodSummary(startTime: Long, endTime: Long) =
        db.returnDao().getReturnsPeriodSummary(startTime, endTime)
    suspend fun getReturnsPeriodSummarySync(startTime: Long, endTime: Long) =
        db.returnDao().getReturnsPeriodSummarySync(startTime, endTime)
    suspend fun getSaleReturnsByReasonSync(startTime: Long, endTime: Long) =
        db.returnDao().getSaleReturnsByReasonSync(startTime, endTime)

    fun getReturnItemsPeriodAggregate(startTime: Long, endTime: Long) =
        db.returnDao().getReturnItemsPeriodAggregate(startTime, endTime)
    suspend fun getReturnItemsPeriodAggregateSync(startTime: Long, endTime: Long) =
        db.returnDao().getReturnItemsPeriodAggregateSync(startTime, endTime)

    fun getExpensesPeriodSummary(startTime: Long, endTime: Long) =
        db.expenseDao().getExpensesPeriodSummary(startTime, endTime)
    suspend fun getExpensesPeriodSummarySync(startTime: Long, endTime: Long) =
        db.expenseDao().getExpensesPeriodSummarySync(startTime, endTime)

    fun getExpensesByCategoryBetween(startTime: Long, endTime: Long) =
        db.expenseDao().getExpensesByCategoryBetween(startTime, endTime)
    suspend fun getExpensesByCategoryBetweenSync(startTime: Long, endTime: Long) =
        db.expenseDao().getExpensesByCategoryBetweenSync(startTime, endTime)

    fun getExpensesByCategoryBetweenPaged(category: String, startTime: Long, endTime: Long, limit: Int, offset: Int = 0) =
        db.expenseDao().getExpensesByCategoryBetweenPaged(category, startTime, endTime, limit, offset)

    fun getIncomesPeriodSummary(startTime: Long, endTime: Long) =
        db.incomeDao().getIncomesPeriodSummary(startTime, endTime)
    suspend fun getIncomesPeriodSummarySync(startTime: Long, endTime: Long) =
        db.incomeDao().getIncomesPeriodSummarySync(startTime, endTime)

    fun getPeriodTotalsByType(startTime: Long, endTime: Long) =
        db.accountDao().getPeriodTotalsByType(startTime, endTime)
    suspend fun getPeriodTotalsByTypeSync(startTime: Long, endTime: Long) =
        db.accountDao().getPeriodTotalsByTypeSync(startTime, endTime)

    fun getPeriodTotalsByAccount(startTime: Long, endTime: Long) =
        db.accountDao().getPeriodTotalsByAccount(startTime, endTime)
    suspend fun getPeriodTotalsByAccountSync(startTime: Long, endTime: Long) =
        db.accountDao().getPeriodTotalsByAccountSync(startTime, endTime)

    fun getPeriodTotalsByDay(startTime: Long, endTime: Long, tzOffsetMillis: Long) =
        db.accountDao().getPeriodTotalsByDay(startTime, endTime, tzOffsetMillis)
    suspend fun getPeriodTotalsByDaySync(startTime: Long, endTime: Long, tzOffsetMillis: Long) =
        db.accountDao().getPeriodTotalsByDaySync(startTime, endTime, tzOffsetMillis)

    fun getRecentPersonalTransactionsBetween(startTime: Long, endTime: Long, limit: Int = 10) =
        db.accountDao().getRecentPersonalTransactionsBetween(startTime, endTime, limit)

    fun getTransactionsForAccountPaged(accountId: String, limit: Int, offset: Int = 0) =
        db.accountDao().getTransactionsForAccountPaged(accountId, limit, offset)
    suspend fun getTransactionsForAccountPagedSync(accountId: String, limit: Int, offset: Int = 0) =
        db.accountDao().getTransactionsForAccountPagedSync(accountId, limit, offset)

    suspend fun getActivityTransactionsPagedOffsetSync(typeFilter: String, query: String, limit: Int, offset: Int) =
        db.accountDao().getActivityTransactionsPagedOffsetSync(typeFilter, query, limit, offset)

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

    suspend fun computeCustomerNormalizedPhone(
        phone: String,
        whatsapp: String = "",
        defaultCountryCode: String? = null
    ): String {
        val code = defaultCountryCode?.takeIf { it.isNotBlank() }
            ?: db.storeSettingsDao().getSettings()?.defaultCountryCode
            ?: com.example.util.PhoneNumberFormatter.DEFAULT_COUNTRY_CODE
        return com.example.util.PhoneNumberFormatter.normalizeForMatching(
            rawPhone = phone,
            rawWhatsapp = whatsapp,
            defaultCountryCode = code
        )
    }

    /**
     * Recomputes `customers.phoneNormalized` in bounded keyset batches (`LIMIT 500`) without
     * firing sync triggers (`phoneNormalized` is a local derived column excluded from sync).
     * Returns the number of customer rows updated.
     */
    suspend fun recomputeAllCustomerNormalizedPhones(
        defaultCountryCode: String,
        onProgress: ((processed: Int, total: Int) -> Unit)? = null
    ): Int {
        val cleanCode = defaultCountryCode.trim().ifBlank { com.example.util.PhoneNumberFormatter.DEFAULT_COUNTRY_CODE }
        val total = db.customerDao().getCustomersCount()
        if (total == 0) {
            onProgress?.invoke(0, 0)
            return 0
        }
        val batchSize = 500
        var lastId = ""
        var processed = 0
        var updatedCount = 0
        onProgress?.invoke(0, total)
        while (true) {
            val page = db.customerDao().getCustomersPageAfterId(lastId, batchSize)
            if (page.isEmpty()) break
            lastId = page.last().id
            val toUpdate = ArrayList<Pair<String, String>>(page.size)
            for (c in page) {
                val computed = com.example.util.PhoneNumberFormatter.normalizeForMatching(
                    rawPhone = c.phone,
                    rawWhatsapp = c.whatsapp,
                    defaultCountryCode = cleanCode
                )
                if (computed != c.phoneNormalized) {
                    toUpdate.add(c.id to computed)
                }
            }
            if (toUpdate.isNotEmpty()) {
                db.withTransaction {
                    for ((cid, norm) in toUpdate) {
                        db.customerDao().updateCustomerPhoneNormalized(cid, norm)
                    }
                }
                updatedCount += toUpdate.size
            }
            processed += page.size
            onProgress?.invoke(minOf(processed, total), total)
            if (page.size < batchSize) break
        }
        return updatedCount
    }

    private suspend fun healUnnormalizedCustomerPhones(defaultCountryCode: String) {
        val unnormalized = db.customerDao().findUnnormalizedCustomersWithPhone()
        if (unnormalized.isEmpty()) return
        for (c in unnormalized) {
            val norm = com.example.util.PhoneNumberFormatter.normalizeForMatching(
                rawPhone = c.phone,
                rawWhatsapp = c.whatsapp,
                defaultCountryCode = defaultCountryCode
            )
            if (norm.isNotEmpty()) {
                db.customerDao().updateCustomerPhoneNormalized(c.id, norm)
            }
        }
    }

    /**
     * Indexed duplicate-customer query using `index_customers_phoneNormalized` (never scans full table in RAM).
     */
    suspend fun findDuplicateCustomerGroupsFromDb(): List<com.example.util.DuplicateCustomerGroup> {
        val defaultCountryCode = db.storeSettingsDao().getSettings()?.defaultCountryCode
            ?: com.example.util.PhoneNumberFormatter.DEFAULT_COUNTRY_CODE
        healUnnormalizedCustomerPhones(defaultCountryCode)
        val dupCandidates = db.customerDao().getDuplicateActiveCustomersByNormalizedPhone()
        return com.example.util.CustomerAccountUtils.findDuplicateCustomerGroups(
            customers = dupCandidates,
            defaultCountryCode = defaultCountryCode
        )
    }

    suspend fun updateSettings(
        settings: StoreSettingsEntity,
        currentUser: UserEntity?,
        baseline: StoreSettingsEntity? = null,
        onPhoneRecomputeProgress: ((processed: Int, total: Int) -> Unit)? = null,
        onRemoteConcurrentChanges: ((changedFieldsAr: List<String>) -> Unit)? = null,
        onNoOp: (() -> Unit)? = null
    ) {
        val actor = requireAuthorizedActor(currentUser, Permissions.SETTINGS_EDIT, "تعديل إعدادات المتجر")
        val validated = StoreSettingsValidator.validateForSave(settings).getOrThrow()

        var countryCodeChanged = false
        var newCountryCode = validated.defaultCountryCode
        var remoteChangedFields: List<String> = emptyList()
        var isNoOp = false

        db.withTransaction {
            val latest = db.storeSettingsDao().getSettings() ?: StoreSettingsEntity()
            val normalizedBaseline = baseline?.let {
                StoreSettingsValidator.sanitizeForRestoreOrSync(it).sanitized
            }
            val mergeOutcome = StoreSettingsValidator.mergeWithBaselineAndDiff(
                latest = latest,
                edited = validated,
                baseline = normalizedBaseline
            )
            remoteChangedFields = mergeOutcome.remoteChangedFields

            if (mergeOutcome.fieldDiffs.isEmpty()) {
                isNoOp = true
                return@withTransaction
            }

            val finalValidated = StoreSettingsValidator.validateForSave(mergeOutcome.merged).getOrThrow()
            val now = System.currentTimeMillis()
            val toSave = finalValidated.copy(
                id = 1,
                updatedAt = maxOf(now, latest.updatedAt + 1L)
            )
            db.storeSettingsDao().updateSettings(toSave)

            countryCodeChanged = toSave.defaultCountryCode.trim() != latest.defaultCountryCode.trim()
            newCountryCode = toSave.defaultCountryCode.trim().ifBlank {
                com.example.util.PhoneNumberFormatter.DEFAULT_COUNTRY_CODE
            }

            val sensitiveDiffs = mergeOutcome.fieldDiffs.filter { it.isSensitive }
            val regularDiffs = mergeOutcome.fieldDiffs.filterNot { it.isSensitive }
            val summaryParts = buildList {
                if (sensitiveDiffs.isNotEmpty()) {
                    add(
                        "حقول حساسة: " + sensitiveDiffs.joinToString(" | ") {
                            "${it.labelAr}: [${it.oldValue}] -> [${it.newValue}]"
                        }
                    )
                }
                if (regularDiffs.isNotEmpty()) {
                    add(
                        "إعدادات عامة: " + regularDiffs.joinToString(" | ") {
                            "${it.labelAr}: [${it.oldValue}] -> [${it.newValue}]"
                        }
                    )
                }
            }
            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = actor.id,
                    userName = actor.fullName,
                    action = "تعديل إعدادات المتجر",
                    details = summaryParts.joinToString(" || ").take(1800)
                )
            )
        }

        if (remoteChangedFields.isNotEmpty()) {
            onRemoteConcurrentChanges?.invoke(remoteChangedFields)
        }
        if (isNoOp) {
            onNoOp?.invoke()
            return
        }
        if (countryCodeChanged) {
            recomputeAllCustomerNormalizedPhones(newCountryCode, onPhoneRecomputeProgress)
        }
    }

    // Permission Enforcement
    fun requirePermission(actor: UserEntity, permission: String, actionName: String) {
        if (!actor.hasPermission(permission)) {
            val roleName = UserRole.getArabicNameFor(actor.role)
            throw SecurityException("عفواً، لا تملك صلاحية ($actionName). دورك الحالي ($roleName) لا يسمح بهذه العملية.")
        }
    }

    internal fun requireAuthorizedActor(actor: UserEntity?, permission: String, actionName: String): UserEntity {
        val validActor = actor ?: throw SecurityException("يجب تسجيل الدخول أولاً لتنفيذ عملية: $actionName")
        requirePermission(validActor, permission, actionName)
        return validActor
    }

    private class PrivilegeEscalationSecurityException(message: String) : SecurityException(message)

    private fun rejectPrivilegeEscalation(details: String): Nothing {
        throw PrivilegeEscalationSecurityException(details)
    }

    private suspend fun logPrivilegeEscalationRejectionOutsideTx(actor: UserEntity, details: String) {
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = actor.id,
                userName = actor.fullName,
                action = "محاولة رفع صلاحيات مرفوضة",
                details = details
            )
        )
    }

    private fun validateUserPrivilegeEscalation(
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
                    "رفض أمني: غير المدير العام (ADMIN) لا يملك صلاحية تعديل حساب مدير عام (${existing.fullName})"
                )
            }

            if (user.role == UserRole.ADMIN.name) {
                rejectPrivilegeEscalation(
                    "رفض أمني: فقط المدير العام (ADMIN) يستطيع إنشاء أو تعيين دور مدير عام (ADMIN)"
                )
            }

            if (!isNew && existing != null && existing.id == actor.id) {
                val addedSelfPerms = targetPerms - existingPerms
                if (addedSelfPerms.isNotEmpty() || (user.isActive && !existing.isActive)) {
                    rejectPrivilegeEscalation(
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
                    "رفض أمني: فقط المدير العام (ADMIN) يستطيع منح الصلاحيات السيادية أو الحذف (${adminOnlyTargets.joinToString(", ")})"
                )
            }

            val unownedPerms = targetPerms.filter { !actor.hasPermission(it) }
            if (unownedPerms.isNotEmpty()) {
                rejectPrivilegeEscalation(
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
        val cleanFullName = StoreSettingsValidator.stripDirectionalAndControlChars(user.fullName).trim()
        if (cleanFullName.isEmpty()) {
            throw IllegalArgumentException("يرجى إدخال الاسم بالكامل")
        }
        val normalizedUsername = AuthManager.validateUsername(user.username).getOrThrow()

        val normalizedPermissionsString = if (user.role == UserRole.ADMIN.name) {
            Permissions.getAllPermissions().joinToString(",")
        } else {
            user.getEffectivePermissions().joinToString(",")
        }

        try {
            db.withTransaction {
                val existing = if (!isNew) {
                    db.userDao().getUserById(user.id) ?: throw IllegalArgumentException("المستخدم غير موجود")
                } else {
                    null
                }

                // Check normalized username uniqueness across both active & inactive accounts
                val existingUsers = db.userDao().getAllUsersList()
                val duplicateUser = existingUsers.firstOrNull {
                    it.id != user.id && AuthManager.normalizeUsername(it.username) == normalizedUsername
                }
                if (duplicateUser != null) {
                    throw IllegalArgumentException(
                        "اسم المستخدم «${duplicateUser.username}» مستخدم بالفعل لحساب آخر (حتى لو كان معطلاً)"
                    )
                }

                validateUserPrivilegeEscalation(actor, user, existing, isNew)

                val targetUser = if (isNew) {
                    val validatedPin = AuthManager.validatePinStrength(newPin.orEmpty()).getOrThrow()
                    val salt = SecurityUtils.generateSalt()
                    val hash = SecurityUtils.hashPin(validatedPin, salt)
                    user.copy(
                        fullName = cleanFullName,
                        username = normalizedUsername,
                        pinCode = "", // Never store plaintext PIN
                        pinSalt = salt,
                        pinHash = hash,
                        mustChangePin = true, // Force user to set personal PIN on first login
                        permissions = normalizedPermissionsString
                    )
                } else {
                    val nonNullExisting = existing!!
                    // Protection: Check last active admin
                    if (nonNullExisting.role == UserRole.ADMIN.name && nonNullExisting.isActive) {
                        if (user.role != UserRole.ADMIN.name || !user.isActive) {
                            val activeAdmins = db.userDao().getActiveAdminCount()
                            if (activeAdmins <= 1) {
                                throw IllegalStateException("لا يمكن تعطيل أو تخفيض رتبة آخر مدير نشط في النظام")
                            }
                        }
                    }

                    var updatedSalt = nonNullExisting.pinSalt
                    var updatedHash = nonNullExisting.pinHash
                    var mustChange = nonNullExisting.mustChangePin

                    if (!newPin.isNullOrBlank()) {
                        val validatedPin = AuthManager.validatePinStrength(newPin).getOrThrow()
                        val salt = SecurityUtils.generateSalt()
                        val hash = SecurityUtils.hashPin(validatedPin, salt)
                        updatedSalt = salt
                        updatedHash = hash
                        mustChange = true // Admin reset forces PIN change
                    }

                    val now = System.currentTimeMillis()
                    user.copy(
                        fullName = cleanFullName,
                        username = normalizedUsername,
                        pinCode = "",
                        pinSalt = updatedSalt,
                        pinHash = updatedHash,
                        mustChangePin = mustChange,
                        permissions = normalizedPermissionsString,
                        updatedAt = maxOf(now, nonNullExisting.updatedAt + 1L)
                    )
                }

                if (isNew) {
                    db.userDao().insertUser(targetUser)
                    db.auditLogDao().insertLog(
                        AuditLogEntity(
                            userId = actor.id,
                            userName = actor.fullName,
                            action = "إضافة مستخدم",
                            details = "إضافة مستخدم: ${targetUser.fullName} (${targetUser.username} - ${targetUser.role})"
                        )
                    )
                } else {
                    db.userDao().updateUser(targetUser)
                    db.auditLogDao().insertLog(
                        AuditLogEntity(
                            userId = actor.id,
                            userName = actor.fullName,
                            action = "تعديل مستخدم",
                            details = "تعديل مستخدم: ${targetUser.fullName} (${targetUser.username} - ${targetUser.role})"
                        )
                    )
                    if (!targetUser.isActive || targetUser.mustChangePin || !newPin.isNullOrBlank()) {
                        onUserBiometricInvalidated?.invoke(targetUser.id)
                        com.example.core.security.BiometricSettingsManager.peekInstance()?.clearPatternForUser(targetUser.id)
                    }
                }
            }
        } catch (e: PrivilegeEscalationSecurityException) {
            logPrivilegeEscalationRejectionOutsideTx(actor, e.message ?: "محاولة رفع صلاحيات مرفوضة")
            throw SecurityException(e.message)
        }
    }

    suspend fun deleteOrDeactivateUser(user: UserEntity, currentUser: UserEntity?) {
        val actor = requireAuthorizedActor(currentUser, Permissions.USERS_MANAGE, "حذف المستخدمين")
        try {
            db.withTransaction {
                val target = db.userDao().getUserById(user.id) ?: user

                if (target.id == actor.id) {
                    throw IllegalStateException("لا يمكن للمستخدم حذف حسابه الشخصي")
                }

                if (target.role == UserRole.ADMIN.name && target.isActive) {
                    val activeAdmins = db.userDao().getActiveAdminCount()
                    if (activeAdmins <= 1) {
                        throw IllegalStateException("لا يمكن حذف آخر مدير نشط في النظام")
                    }
                }

                if (actor.role != UserRole.ADMIN.name && target.role == UserRole.ADMIN.name) {
                    rejectPrivilegeEscalation("رفض أمني: غير المدير العام (ADMIN) لا يملك صلاحية حذف أو تعطيل حساب مدير عام")
                }

                val hasSales = db.saleDao().getSalesCountByUser(target.id) > 0
                val hasAudit = db.auditLogDao().getLogsCountByUser(target.id) > 0

                if (hasSales || hasAudit) {
                    val now = System.currentTimeMillis()
                    db.userDao().updateUser(target.copy(isActive = false, updatedAt = maxOf(now, target.updatedAt + 1L)))
                    db.auditLogDao().insertLog(
                        AuditLogEntity(
                            userId = actor.id,
                            userName = actor.fullName,
                            action = "تعطيل مستخدم",
                            details = "تم تعطيل حساب المستخدم ${target.fullName} لوجود سجلات مرتبطة به بدلاً من الحذف"
                        )
                    )
                } else {
                    db.userDao().deleteUser(target)
                    db.auditLogDao().insertLog(
                        AuditLogEntity(
                            userId = actor.id,
                            userName = actor.fullName,
                            action = "حذف مستخدم",
                            details = "حذف المستخدم نهائياً: ${target.fullName}"
                        )
                    )
                }
                onUserBiometricInvalidated?.invoke(target.id)
                com.example.core.security.BiometricSettingsManager.peekInstance()?.clearPatternForUser(target.id)
            }
        } catch (e: PrivilegeEscalationSecurityException) {
            logPrivilegeEscalationRejectionOutsideTx(actor, e.message ?: "محاولة رفع صلاحيات مرفوضة")
            throw SecurityException(e.message)
        }
    }

    @Deprecated(
        message = "استخدم saveUser بدلاً من insertUser لضمان توحيد قواعد الحماية والتدقيق",
        replaceWith = ReplaceWith("saveUser(user, user.pinCode.takeIf { it.isNotBlank() }, isNew = true, currentUser = currentUser)")
    )
    suspend fun insertUser(user: UserEntity, currentUser: UserEntity?) {
        saveUser(
            user = user,
            newPin = user.pinCode.takeIf { it.isNotBlank() },
            isNew = true,
            currentUser = currentUser
        )
    }

    @Deprecated(
        message = "استخدم saveUser بدلاً من updateUser لضمان توحيد قواعد الحماية والتدقيق",
        replaceWith = ReplaceWith("saveUser(user, user.pinCode.takeIf { it.isNotBlank() }, isNew = false, currentUser = currentUser)")
    )
    suspend fun updateUser(user: UserEntity, currentUser: UserEntity?) {
        saveUser(
            user = user,
            newPin = user.pinCode.takeIf { it.isNotBlank() },
            isNew = false,
            currentUser = currentUser
        )
    }

    @Deprecated(
        message = "استخدم deleteOrDeactivateUser بدلاً من deleteUser لضمان حماية آخر مدير وسجلات التدقيق",
        replaceWith = ReplaceWith("deleteOrDeactivateUser(user, currentUser)")
    )
    suspend fun deleteUser(user: UserEntity, currentUser: UserEntity?) {
        deleteOrDeactivateUser(user = user, currentUser = currentUser)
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
        val trimmedSku = newProduct.sku.trim()
        val isAutoSku = trimmedSku.matches(AUTO_SKU_REGEX)
        val skuCollides = trimmedSku.isNotEmpty() && existingProducts.any {
            it.id != newProduct.id && DuplicateGuard.normalizeCode(it.sku) == DuplicateGuard.normalizeCode(trimmedSku)
        }
        val product = if (trimmedSku.isEmpty() || (isAutoSku && skuCollides)) {
            newProduct.copy(
                sku = generateUniqueSku(
                    existingProducts = existingProducts,
                    deviceIndex = currentDeviceIndex(),
                    excludeProductId = newProduct.id
                )
            )
        } else {
            newProduct
        }
        val existingSelf = existingProducts.firstOrNull { it.id == product.id }
        val normalizedProduct = product.copy(
            minStock = UnitPolicy.roundQty(product.minStock),
            maxStock = UnitPolicy.roundQty(product.maxStock),
            currentStock = UnitPolicy.roundQty(product.currentStock)
        )
        DuplicateGuard.validateProductUniqueness(normalizedProduct, existingProducts, isDeactivatingOnly = false)
        db.productDao().insertProduct(normalizedProduct)
        if (normalizedProduct.itemType == ItemType.SERVICE.name && recipe.isNotEmpty()) {
            val mapped = recipe.map {
                it.copy(serviceId = normalizedProduct.id, quantityPerUnit = UnitPolicy.roundQty(it.quantityPerUnit))
            }
            db.serviceRecipeItemDao().insertRecipeItems(mapped)
        }
        if (existingSelf == null && normalizedProduct.itemType != ItemType.SERVICE.name && abs(normalizedProduct.currentStock) > UnitPolicy.QTY_EPSILON) {
            db.stockMovementDao().insertMovement(
                StockMovementEntity(
                    productId = normalizedProduct.id,
                    productName = normalizedProduct.name,
                    type = StockMovementType.INITIAL_STOCK.name,
                    quantityChange = normalizedProduct.currentStock,
                    remainingStockAfter = normalizedProduct.currentStock,
                    notes = "رصيد افتتاحي عند إضافة الصنف",
                    userId = actor.id,
                    referenceNumber = normalizedProduct.sku
                )
            )
        }
        val typeArabic = ItemType.fromString(normalizedProduct.itemType).getArabicName()
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = actor.id,
                userName = actor.fullName,
                action = "إضافة $typeArabic",
                details = "${normalizedProduct.name} (نوع: $typeArabic - سعر: ${normalizedProduct.sellPrice})"
            )
        )
    }

    suspend fun updateProduct(product: ProductEntity, currentUser: UserEntity?) {
        updateProductWithRecipe(product, emptyList(), currentUser)
    }

    suspend fun updateProductWithRecipe(
        product: ProductEntity,
        recipe: List<ServiceRecipeItemEntity>,
        currentUser: UserEntity?,
        expectedCurrentStock: Double? = null,
        stockEdited: Boolean? = null
    ) = db.withTransaction {
        val actor = requireAuthorizedActor(currentUser, Permissions.PRODUCTS_EDIT, "تعديل صنف")
        val existingProducts = db.productDao().getAllProductsList()
        val existingSelf = existingProducts.firstOrNull { it.id == product.id }
        val requestedStock = UnitPolicy.roundQty(product.currentStock)
        val effectiveStock = if (existingSelf != null && product.itemType != ItemType.SERVICE.name) {
            val dbStock = UnitPolicy.roundQty(existingSelf.currentStock)
            if (stockEdited == false) {
                dbStock
            } else {
                val stockDelta = UnitPolicy.roundQty(requestedStock - dbStock)
                val attemptedChangeFromExpected = expectedCurrentStock != null &&
                    abs(UnitPolicy.roundQty(requestedStock - UnitPolicy.roundQty(expectedCurrentStock))) > UnitPolicy.QTY_EPSILON
                val attemptedChangeFromDb = abs(stockDelta) > UnitPolicy.QTY_EPSILON
                if (attemptedChangeFromExpected || attemptedChangeFromDb) {
                    requireAuthorizedActor(currentUser, Permissions.INVENTORY_ADJUST, "تعديل رصيد المخزون")
                }
                if (stockEdited == true && expectedCurrentStock != null) {
                    val expectedRounded = UnitPolicy.roundQty(expectedCurrentStock)
                    if (abs(UnitPolicy.roundQty(dbStock - expectedRounded)) > UnitPolicy.QTY_EPSILON) {
                        throw IllegalStateException(
                            "تغيّر رصيد المخزون أثناء التعديل. الرصيد الحالي في قاعدة البيانات هو ${UnitPolicy.formatQty(dbStock)} ${existingSelf.unit} (كان ${UnitPolicy.formatQty(expectedRounded)}). يرجى إعادة فتح الصنف والمحاولة مرة أخرى."
                        )
                    }
                }
                requestedStock
            }
        } else {
            requestedStock
        }
        val normalizedProduct = product.copy(
            minStock = UnitPolicy.roundQty(product.minStock),
            maxStock = UnitPolicy.roundQty(product.maxStock),
            currentStock = effectiveStock
        )
        val isDeactivatingOnly = !normalizedProduct.isActive && (
            existingSelf == null ||
            existingSelf.isActive ||
            (DuplicateGuard.normalizeProductName(existingSelf.name) == DuplicateGuard.normalizeProductName(normalizedProduct.name) &&
             DuplicateGuard.normalizeCode(existingSelf.barcode) == DuplicateGuard.normalizeCode(normalizedProduct.barcode) &&
             DuplicateGuard.normalizeCode(existingSelf.sku) == DuplicateGuard.normalizeCode(normalizedProduct.sku))
        )
        DuplicateGuard.validateProductUniqueness(normalizedProduct, existingProducts, isDeactivatingOnly = isDeactivatingOnly)
        db.productDao().updateProduct(normalizedProduct)
        if (existingSelf != null && existingSelf.isActive && !normalizedProduct.isActive) {
            db.mediaDao().softDeleteAllForOwner(
                com.example.data.model.MediaOwnerType.PRODUCT.name,
                normalizedProduct.id,
                System.currentTimeMillis(),
                currentDeviceIdOrNull()
            )
        }
        if (existingSelf != null && normalizedProduct.itemType != ItemType.SERVICE.name) {
            val stockDelta = UnitPolicy.roundQty(normalizedProduct.currentStock - existingSelf.currentStock)
            if (abs(stockDelta) > UnitPolicy.QTY_EPSILON) {
                db.stockMovementDao().insertMovement(
                    StockMovementEntity(
                        productId = normalizedProduct.id,
                        productName = normalizedProduct.name,
                        type = if (stockDelta > 0) {
                            StockMovementType.ADJUSTMENT_INCREASE.name
                        } else {
                            StockMovementType.ADJUSTMENT_DECREASE.name
                        },
                        quantityChange = stockDelta,
                        remainingStockAfter = normalizedProduct.currentStock,
                        notes = "تعديل رصيد المخزون من بيانات الصنف",
                        userId = actor.id,
                        referenceNumber = normalizedProduct.sku
                    )
                )
            }
        }
        if (normalizedProduct.itemType == ItemType.SERVICE.name) {
            db.serviceRecipeItemDao().deleteRecipeForService(normalizedProduct.id)
            if (recipe.isNotEmpty()) {
                val mapped = recipe.map {
                    it.copy(serviceId = normalizedProduct.id, quantityPerUnit = UnitPolicy.roundQty(it.quantityPerUnit))
                }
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
        if (abs(round2(cust.balance)) > 0.005) return true
        if (db.customerDao().getSaleCountForCustomer(customerId) > 0) return true
        if (db.customerDao().getReturnCountForCustomer(customerId) > 0) return true
        if (db.customerDao().getOrderCountForCustomer(customerId) > 0) return true
        if (db.customerDao().getLedgerCountForCustomer(customerId) > 0) return true
        return false
    }

    suspend fun supplierHasHistory(supplierId: String): Boolean {
        val supp = db.supplierDao().getSupplierById(supplierId) ?: return false
        if (abs(round2(supp.balance)) > 0.005) return true
        if (db.supplierDao().getPurchaseCountForSupplier(supplierId) > 0) return true
        if (db.supplierDao().getReturnCountForSupplier(supplierId) > 0) return true
        if (db.supplierDao().getLedgerCountForSupplier(supplierId) > 0) return true
        if (db.supplierDao().getTransactionCountForSupplier(supplierId) > 0) return true
        return false
    }

    suspend fun deleteProduct(product: ProductEntity, currentUser: UserEntity?) {
        val actor = requireAuthorizedActor(currentUser, Permissions.PRODUCTS_EDIT, "حذف صنف")
        db.productDao().deleteProduct(product)
        db.mediaDao().softDeleteAllForOwner(
            com.example.data.model.MediaOwnerType.PRODUCT.name,
            product.id,
            System.currentTimeMillis(),
            currentDeviceIdOrNull()
        )
        db.auditLogDao().insertLog(
            AuditLogEntity(userId = actor.id, userName = actor.fullName, action = "حذف منتج", details = product.name)
        )
    }

    // Customer & Supplier Ledger Operations
    internal suspend fun postCustomerEntry(
        customerId: String,
        type: String,
        debit: Double = 0.0,
        credit: Double = 0.0,
        refId: String? = null,
        refNumber: String = "",
        userId: String = "",
        notes: String = "",
        date: Long = System.currentTimeMillis(),
        id: String = UUID.randomUUID().toString()
    ): CustomerLedgerEntryEntity {
        val customer = db.customerDao().getCustomerById(customerId)
            ?: throw IllegalArgumentException("العميل غير موجود")
        val roundedDebit = round2(debit)
        val roundedCredit = round2(credit)
        val newBalance = round2(customer.balance + roundedDebit - roundedCredit)
        val entry = CustomerLedgerEntryEntity(
            id = id,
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

    internal suspend fun postSupplierEntry(
        supplierId: String,
        type: String,
        debit: Double = 0.0,
        credit: Double = 0.0,
        refId: String? = null,
        refNumber: String = "",
        userId: String = "",
        notes: String = "",
        date: Long = System.currentTimeMillis(),
        id: String = UUID.randomUUID().toString()
    ): SupplierLedgerEntryEntity {
        val supplier = db.supplierDao().getSupplierById(supplierId)
            ?: throw IllegalArgumentException("المورد غير موجود")
        val roundedDebit = round2(debit)
        val roundedCredit = round2(credit)
        val newBalance = round2(supplier.balance + roundedDebit - roundedCredit)
        val entry = SupplierLedgerEntryEntity(
            id = id,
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
        db.supplierDao().setSupplierBalance(supplierId, newBalance)
        return entry
    }

    internal suspend fun recomputeSupplierPurchasesFromLedger(supplierId: String) {
        financeLedgerDelegate.recomputeSupplierPurchasesFromLedger(supplierId)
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
        val normType = CustomerType.normalize(customer.customerType)
        val normTier = if (customer.defaultPriceTier.isBlank()) {
            CustomerType.defaultPriceTierFor(normType).name
        } else {
            PriceTier.normalize(customer.defaultPriceTier)
        }
        val normDiscount = CustomerPricing.validateDefaultDiscountPercent(customer.defaultDiscountPercent)
        val hasCustomPricing = normType != CustomerType.RETAIL.name ||
            normTier != PriceTier.RETAIL.name ||
            normDiscount > 0.0
        if (hasCustomPricing) {
            requirePermission(validActor, Permissions.CUSTOMERS_MANAGE, "تحديد نوع العميل أو فئة السعر/الخصم الافتراضي")
        }
        val defaultCountryCode = db.storeSettingsDao().getSettings()?.defaultCountryCode
            ?: com.example.util.PhoneNumberFormatter.DEFAULT_COUNTRY_CODE
        val normPhone = com.example.util.PhoneNumberFormatter.normalizeForMatching(
            rawPhone = customer.phone,
            rawWhatsapp = customer.whatsapp,
            defaultCountryCode = defaultCountryCode
        )
        if (normPhone.isNotEmpty()) {
            healUnnormalizedCustomerPhones(defaultCountryCode)
            val dupCustomer = db.customerDao().findOtherCustomerByNormalizedPhone(normPhone, customer.id)
            if (dupCustomer != null) {
                throw DuplicateEntityException("العميل مسجل من قبل (${dupCustomer.name})")
            }
        }
        val actor = validActor
        val normalizedCustomer = customer.copy(
            phoneNormalized = normPhone,
            balance = round2(customer.balance),
            customerType = normType,
            defaultPriceTier = normTier,
            defaultDiscountPercent = normDiscount
        )
        db.customerDao().insertCustomer(normalizedCustomer)
        if (hasCustomPricing) {
            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = actor.id,
                    userName = actor.fullName,
                    action = "تصنيف عميل",
                    details = "تم إنشاء «${normalizedCustomer.name}» كـ ${CustomerType.fromString(normType).labelAr} (فئة السعر: ${PriceTier.fromString(normTier).labelAr}، خصم افتراضي: $normDiscount%)"
                )
            )
        }
        if (normalizedCustomer.isUnreliable) {
            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = actor.id,
                    userName = actor.fullName,
                    action = "وسم عميل غير ملتزم",
                    details = "تم تحديد العميل «${normalizedCustomer.name}» كعميل غير ملتزم" +
                            if (normalizedCustomer.unreliableReason.isNotBlank()) " - السبب: ${normalizedCustomer.unreliableReason}" else ""
                )
            )
        }
        if (normalizedCustomer.balance != 0.0) {
            val debit = if (normalizedCustomer.balance > 0) normalizedCustomer.balance else 0.0
            val credit = if (normalizedCustomer.balance < 0) round2(-normalizedCustomer.balance) else 0.0
            db.customerLedgerDao().insertEntry(
                CustomerLedgerEntryEntity(
                    customerId = normalizedCustomer.id,
                    type = CustomerLedgerType.OPENING.name,
                    refNumber = "OPENING",
                    debit = debit,
                    credit = credit,
                    runningBalance = normalizedCustomer.balance,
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
        val existing = db.customerDao().getCustomerById(customer.id)
        val defaultCountryCode = db.storeSettingsDao().getSettings()?.defaultCountryCode
            ?: com.example.util.PhoneNumberFormatter.DEFAULT_COUNTRY_CODE
        val normPhone = com.example.util.PhoneNumberFormatter.normalizeForMatching(
            rawPhone = customer.phone,
            rawWhatsapp = customer.whatsapp,
            defaultCountryCode = defaultCountryCode
        )
        val existingNorm = existing?.phoneNormalized?.ifBlank {
            com.example.util.PhoneNumberFormatter.normalizeForMatching(existing.phone, existing.whatsapp, defaultCountryCode)
        }.orEmpty()
        val isDeactivatingOnly = !customer.isActive && (
            existing == null ||
            existing.isActive ||
            existingNorm == normPhone
        )
        if (!isDeactivatingOnly && normPhone.isNotEmpty()) {
            healUnnormalizedCustomerPhones(defaultCountryCode)
            val dupCustomer = db.customerDao().findOtherCustomerByNormalizedPhone(normPhone, customer.id)
            if (dupCustomer != null) {
                throw DuplicateEntityException("العميل مسجل من قبل (${dupCustomer.name})")
            }
        }
        val unreliableChanged = existing == null ||
                customer.isUnreliable != existing.isUnreliable ||
                customer.unreliableReason != existing.unreliableReason
        if (unreliableChanged && (customer.isUnreliable || existing?.isUnreliable == true || customer.unreliableReason.isNotBlank())) {
            requirePermission(validActor, Permissions.CUSTOMERS_MANAGE, "تعديل حالة التزام العميل")
        }
        val normType = CustomerType.normalize(customer.customerType)
        val normTier = if (customer.defaultPriceTier.isBlank()) {
            CustomerType.defaultPriceTierFor(normType).name
        } else {
            PriceTier.normalize(customer.defaultPriceTier)
        }
        val normDiscount = CustomerPricing.validateDefaultDiscountPercent(customer.defaultDiscountPercent)
        val pricingChanged = existing == null ||
                normType != CustomerType.normalize(existing.customerType) ||
                normTier != PriceTier.normalize(existing.defaultPriceTier) ||
                kotlin.math.abs(normDiscount - round2(existing.defaultDiscountPercent)) > 0.001
        if (pricingChanged && !isDeactivatingOnly) {
            requirePermission(validActor, Permissions.CUSTOMERS_MANAGE, "تعديل نوع العميل أو فئة السعر/الخصم الافتراضي")
        }
        // Never allow profile edits to modify account balance!
        val safeCustomer = customer.copy(
            phoneNormalized = normPhone,
            balance = existing?.balance ?: customer.balance,
            customerType = if (isDeactivatingOnly && existing != null) existing.customerType else normType,
            defaultPriceTier = if (isDeactivatingOnly && existing != null) existing.defaultPriceTier else normTier,
            defaultDiscountPercent = if (isDeactivatingOnly && existing != null) existing.defaultDiscountPercent else normDiscount
        )
        db.customerDao().updateCustomer(safeCustomer)
        if (pricingChanged && !isDeactivatingOnly) {
            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = validActor.id,
                    userName = validActor.fullName,
                    action = "تعديل تصنيف عميل",
                    details = "العميل «${customer.name}» → ${CustomerType.fromString(normType).labelAr} (فئة السعر: ${PriceTier.fromString(normTier).labelAr}، خصم افتراضي: $normDiscount%)"
                )
            )
        }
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

    suspend fun deleteCustomer(customer: CustomerEntity, currentUser: UserEntity?) = db.withTransaction {
        val actor = requireAuthorizedActor(currentUser, Permissions.CUSTOMERS_MANAGE, "حذف عميل")
        val fresh = db.customerDao().getCustomerById(customer.id) ?: return@withTransaction

        val reasons = mutableListOf<String>()
        if (abs(round2(fresh.balance)) > 0.005) {
            reasons.add("رصيد غير صفري (${round2(fresh.balance)} ج.م)")
        }
        val salesCount = db.customerDao().getSaleCountForCustomer(fresh.id)
        if (salesCount > 0) reasons.add("$salesCount فاتورة مبيعات")
        val returnsCount = db.customerDao().getReturnCountForCustomer(fresh.id)
        if (returnsCount > 0) reasons.add("$returnsCount مرتجع")
        val ordersCount = db.customerDao().getOrderCountForCustomer(fresh.id)
        if (ordersCount > 0) reasons.add("$ordersCount طلب أونلاين")
        val ledgerCount = db.customerDao().getLedgerCountForCustomer(fresh.id)
        if (ledgerCount > 0) reasons.add("$ledgerCount قيد في كشف الحساب")

        if (reasons.isNotEmpty()) {
            throw IllegalStateException(
                "لا يمكن حذف العميل «${fresh.name}» لوجود سجلات مرتبطة به (${reasons.joinToString("، ")}). يُنصح باستخدام خيار «تعطيل العميل» بدلاً من الحذف حفاظاً على دقة الحسابات."
            )
        }

        db.customerDao().deleteCustomer(fresh)
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = actor.id,
                userName = actor.fullName,
                action = "حذف عميل",
                details = "تم حذف العميل «${fresh.name}» (${fresh.phone.ifBlank { "بدون هاتف" }}) نهائياً"
            )
        )
    }

    /**
     * Merges duplicate customer [sourceCustomerId] (B) into [targetCustomerId] (A) inside a single Room transaction:
     * - Requires `CUSTOMERS_MANAGE` permission AND explicit Admin PIN re-verification.
     * - Optionally triggers [safetyBackupCreator] before executing the merge.
     * - Re-links `sales`, `returns`, `orders`, `customer_ledger`, and `financial_transactions` from B to A.
     * - Merges notes and fills missing contact fields on A.
     * - Recomputes A's ledger `runningBalance` chronologically and sets A's exact derived balance.
     * - Deactivates B (`isActive = false`, `balance = 0.0`, note referencing A).
     * - Emits a deterministic `SyncEventEntity(TYPE_CUSTOMER_MERGE)` so offline operations on B from other devices
     *   automatically remap to A on sync.
     */
    suspend fun mergeDuplicateCustomers(
        sourceCustomerId: String,
        targetCustomerId: String,
        adminPin: String,
        currentUser: UserEntity?,
        safetyBackupCreator: (suspend () -> java.io.File?)? = null
    ): CustomerEntity {
        val actor = requireAuthorizedActor(currentUser, Permissions.CUSTOMERS_MANAGE, "دمج العملاء المكررين")
        require(sourceCustomerId.isNotBlank() && targetCustomerId.isNotBlank()) { "يجب تحديد العميل المصدر والعميل الهدف" }
        require(sourceCustomerId != targetCustomerId) { "لا يمكن دمج العميل مع نفسه" }

        val cleanPin = adminPin.trim()
        require(cleanPin.isNotEmpty()) { "يرجى إدخال رمز PIN للمدير العام لتأكيد عملية الدمج" }

        val activeAdmins = db.userDao().getActiveUsersList().filter { it.role == UserRole.ADMIN.name }
        val pinVerified = activeAdmins.any { admin ->
            when {
                admin.pinHash.isNotBlank() && admin.pinSalt.isNotBlank() ->
                    SecurityUtils.verifyPin(cleanPin, admin.pinSalt, admin.pinHash)
                admin.pinCode.isNotBlank() ->
                    admin.pinCode == cleanPin
                else -> false
            }
        }
        if (!pinVerified) {
            throw SecurityException("رمز PIN للمدير العام غير صحيح. تم إلغاء عملية دمج العملاء.")
        }

        // Best-effort safety backup before destructive merge
        runCatching { safetyBackupCreator?.invoke() }

        return db.withTransaction {
            val source = db.customerDao().getCustomerById(sourceCustomerId)
                ?: throw IllegalArgumentException("العميل المراد دمجه غير موجود")
            val target = db.customerDao().getCustomerById(targetCustomerId)
                ?: throw IllegalArgumentException("العميل الأساسي غير موجود")
            if (!target.isActive) {
                throw IllegalStateException("العميل الأساسي «${target.name}» غير نشط؛ يرجى اختيار عميل نشط كهدف للدمج")
            }

            // 1. Re-link all 5 related tables from source (B) -> target (A)
            db.customerDao().relinkSalesCustomer(source.id, target.id, target.name)
            db.customerDao().relinkReturnsCustomer(source.id, target.id, target.name)
            db.customerDao().relinkOrdersCustomer(source.id, target.id)
            db.customerDao().relinkLedgerCustomer(source.id, target.id)
            db.customerDao().relinkTransactionsCustomer(source.id, target.id)

            // 2. Recompute target's ledger runningBalance chronologically & exact derived balance
            val mergedLedger = db.customerLedgerDao().getLedgerForCustomerSync(target.id)
            var running = 0.0
            for (entry in mergedLedger) {
                running = round2(running + entry.debit - entry.credit)
                if (abs(entry.runningBalance - running) > 0.001) {
                    db.customerLedgerDao().updateRunningBalance(entry.id, running)
                }
            }

            // 3. Merge notes & missing metadata on target (A)
            val now = System.currentTimeMillis()
            val mergedNotesParts = mutableListOf<String>()
            if (target.notes.isNotBlank()) mergedNotesParts.add(target.notes.trim())
            if (source.notes.isNotBlank()) mergedNotesParts.add("ملاحظات مدموجة من «${source.name}»: ${source.notes.trim()}")
            mergedNotesParts.add("تم دمج العميل «${source.name}» (${source.id}) في هذا الحساب")
            val mergedPhone = target.phone.ifBlank { source.phone }
            val mergedWa = target.whatsapp.ifBlank { source.whatsapp }
            val defaultCountryCode = db.storeSettingsDao().getSettings()?.defaultCountryCode
                ?: com.example.util.PhoneNumberFormatter.DEFAULT_COUNTRY_CODE
            val mergedPhoneNormalized = com.example.util.PhoneNumberFormatter.normalizeForMatching(
                rawPhone = mergedPhone,
                rawWhatsapp = mergedWa,
                defaultCountryCode = defaultCountryCode
            )
            val updatedTarget = target.copy(
                phone = mergedPhone,
                phoneNormalized = mergedPhoneNormalized,
                whatsapp = mergedWa,
                address = target.address.ifBlank { source.address },
                creditLimit = maxOf(target.creditLimit, source.creditLimit),
                creditDays = maxOf(target.creditDays, source.creditDays),
                customerType = if (CustomerPricing.isMerchant(target) || CustomerPricing.isMerchant(source)) {
                    CustomerType.MERCHANT.name
                } else {
                    CustomerType.RETAIL.name
                },
                defaultPriceTier = when {
                    PriceTier.fromString(target.defaultPriceTier) != PriceTier.RETAIL -> target.defaultPriceTier
                    PriceTier.fromString(source.defaultPriceTier) != PriceTier.RETAIL -> source.defaultPriceTier
                    CustomerPricing.isMerchant(target) || CustomerPricing.isMerchant(source) -> PriceTier.WHOLESALE.name
                    else -> PriceTier.RETAIL.name
                },
                defaultDiscountPercent = maxOf(target.defaultDiscountPercent, source.defaultDiscountPercent).coerceIn(0.0, 100.0),
                isUnreliable = target.isUnreliable || source.isUnreliable,
                unreliableReason = listOf(target.unreliableReason, source.unreliableReason)
                    .map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(" | "),
                notes = mergedNotesParts.joinToString("\n"),
                balance = running,
                updatedAt = maxOf(now, target.updatedAt + 1L)
            )
            db.customerDao().updateCustomer(updatedTarget)

            // 4. Deactivate source (B) with balance = 0.0 and explicit audit trail note
            val sourceNote = listOf(
                source.notes.trim(),
                "مدموج في ${target.name} (${target.id})"
            ).filter { it.isNotEmpty() }.joinToString("\n")
            val deactivatedSource = source.copy(
                isActive = false,
                balance = 0.0,
                notes = sourceNote,
                updatedAt = maxOf(now, source.updatedAt + 1L)
            )
            db.customerDao().updateCustomer(deactivatedSource)

            // 5. Emit deterministic CUSTOMER_MERGE SyncEventEntity so multi-device sync remaps offline rows cleanly
            val deviceId = db.syncDao().getStateValue(SyncStateEntity.KEY_DEVICE_ID)
                ?.takeIf { it.isNotBlank() } ?: "local"
            val hlc = com.example.cloud.HybridLogicalClock(deviceId).also { clock ->
                clock.restore(db.syncDao().getStateValue(SyncStateEntity.KEY_HLC_LAST))
            }.tick().encode()
            db.syncDao().putState(SyncStateEntity(SyncStateEntity.KEY_HLC_LAST, hlc))
            val payloadJson = org.json.JSONObject().apply {
                put("sourceCustomerId", source.id)
                put("sourceCustomerName", source.name)
                put("targetCustomerId", target.id)
                put("targetCustomerName", target.name)
            }.toString()
            db.syncDao().insertEventIgnore(
                SyncEventEntity(
                    id = UUID.randomUUID().toString(),
                    eventType = SyncEventEntity.TYPE_CUSTOMER_MERGE,
                    targetId = source.id,
                    payloadJson = payloadJson,
                    hlc = hlc,
                    deviceId = deviceId,
                    createdAt = now
                )
            )

            // 6. Audit log
            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = actor.id,
                    userName = actor.fullName,
                    action = "دمج عميلين مكررين",
                    details = "تم دمج العميل «${source.name}» (${source.id} - رصيد سابق: ${round2(source.balance)}) في العميل «${target.name}» (${target.id} - رصيد سابق: ${round2(target.balance)} ← الرصيد الجديد: $running)"
                )
            )

            updatedTarget
        }
    }

    suspend fun insertSupplier(supplier: SupplierEntity, currentUser: UserEntity?) = db.withTransaction {
        val existingById = db.supplierDao().getSupplierById(supplier.id)
        if (existingById != null) {
            updateSupplier(supplier, currentUser)
            return@withTransaction
        }
        val actor = requireAuthorizedActor(currentUser, Permissions.SUPPLIERS_MANAGE, "إضافة مورد")
        val defaultCountryCode = db.storeSettingsDao().getSettings()?.defaultCountryCode
            ?: com.example.util.PhoneNumberFormatter.DEFAULT_COUNTRY_CODE
        com.example.util.DuplicateGuard.validateSupplierPhoneUniqueness(
            candidate = supplier,
            existingSuppliers = db.supplierDao().getAllSuppliersList(),
            isDeactivatingOnly = false,
            defaultCountryCode = defaultCountryCode
        )
        val normalizedSupplier = supplier.copy(balance = round2(supplier.balance))
        db.supplierDao().insertSupplier(normalizedSupplier)
        if (normalizedSupplier.balance != 0.0) {
            val debit = if (normalizedSupplier.balance > 0) normalizedSupplier.balance else 0.0
            val credit = if (normalizedSupplier.balance < 0) round2(-normalizedSupplier.balance) else 0.0
            db.supplierLedgerDao().insertEntry(
                SupplierLedgerEntryEntity(
                    supplierId = normalizedSupplier.id,
                    type = SupplierLedgerType.OPENING.name,
                    refNumber = "OPENING",
                    debit = debit,
                    credit = credit,
                    runningBalance = normalizedSupplier.balance,
                    userId = actor.id,
                    notes = "رصيد افتتاحي عند إنشاء المورد"
                )
            )
        }
    }

    suspend fun updateSupplier(supplier: SupplierEntity, currentUser: UserEntity?) = db.withTransaction {
        requireAuthorizedActor(currentUser, Permissions.SUPPLIERS_MANAGE, "تعديل بيانات مورد")
        val existing = db.supplierDao().getSupplierById(supplier.id)
        val defaultCountryCode = db.storeSettingsDao().getSettings()?.defaultCountryCode
            ?: com.example.util.PhoneNumberFormatter.DEFAULT_COUNTRY_CODE
        val newNorm = com.example.util.PhoneNumberFormatter.normalizeForMatching(
            rawPhone = supplier.phone,
            rawWhatsapp = supplier.whatsapp,
            defaultCountryCode = defaultCountryCode
        )
        val existingNorm = existing?.let {
            com.example.util.PhoneNumberFormatter.normalizeForMatching(
                rawPhone = it.phone,
                rawWhatsapp = it.whatsapp,
                defaultCountryCode = defaultCountryCode
            )
        }.orEmpty()
        val isDeactivatingOnly = !supplier.isActive && (
            existing == null ||
            existing.isActive ||
            existingNorm == newNorm
        )
        com.example.util.DuplicateGuard.validateSupplierPhoneUniqueness(
            candidate = supplier,
            existingSuppliers = db.supplierDao().getAllSuppliersList(),
            isDeactivatingOnly = isDeactivatingOnly,
            defaultCountryCode = defaultCountryCode
        )
        val safeSupplier = supplier.copy(balance = existing?.balance ?: supplier.balance)
        db.supplierDao().updateSupplier(safeSupplier)
    }

    suspend fun deleteSupplier(supplier: SupplierEntity, currentUser: UserEntity?) = db.withTransaction {
        val actor = requireAuthorizedActor(currentUser, Permissions.SUPPLIERS_MANAGE, "حذف مورد")
        val fresh = db.supplierDao().getSupplierById(supplier.id) ?: return@withTransaction

        val reasons = mutableListOf<String>()
        if (abs(round2(fresh.balance)) > 0.005) {
            reasons.add("رصيد غير صفري (${round2(fresh.balance)} ج.م)")
        }
        val purchasesCount = db.supplierDao().getPurchaseCountForSupplier(fresh.id)
        if (purchasesCount > 0) reasons.add("$purchasesCount فاتورة شراء")
        val returnsCount = db.supplierDao().getReturnCountForSupplier(fresh.id)
        if (returnsCount > 0) reasons.add("$returnsCount مرتجع")
        val ledgerCount = db.supplierDao().getLedgerCountForSupplier(fresh.id)
        if (ledgerCount > 0) reasons.add("$ledgerCount قيد في كشف حساب المورد")
        val txCount = db.supplierDao().getTransactionCountForSupplier(fresh.id)
        if (txCount > 0) reasons.add("$txCount حركة خزينة مرتبطة")

        if (reasons.isNotEmpty()) {
            throw IllegalStateException(
                "لا يمكن حذف المورد «${fresh.name}» لوجود سجلات مرتبطة به (${reasons.joinToString("، ")}). يُنصح باستخدام خيار «تعطيل المورد» بدلاً من الحذف حفاظاً على دقة الحسابات."
            )
        }

        db.supplierDao().deleteSupplier(fresh)
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = actor.id,
                userName = actor.fullName,
                action = "حذف مورد",
                details = "تم حذف المورد «${fresh.name}» (${fresh.phone.ifBlank { "بدون هاتف" }}) نهائياً"
            )
        )
    }

    fun getCustomerLedger(customerId: String) = db.customerLedgerDao().getLedgerForCustomer(customerId)
    suspend fun getCustomerLedgerSync(customerId: String) = db.customerLedgerDao().getLedgerForCustomerSync(customerId)
    suspend fun getCustomerLedgerPaged(customerId: String, limit: Int, offset: Int) =
        db.customerLedgerDao().getLedgerForCustomerPaged(customerId, limit, offset)
    suspend fun getCustomerLedgerAscPaged(customerId: String, limit: Int, offset: Int) =
        db.customerLedgerDao().getLedgerForCustomerAscPaged(customerId, limit, offset)
    fun getCustomerLedgerRecentFlow(customerId: String, limit: Int = 50) =
        db.customerLedgerDao().getLedgerForCustomerRecentFlow(customerId, limit)
    suspend fun getCustomerLedgerCount(customerId: String): Int =
        db.customerDao().getLedgerCountForCustomer(customerId)

    suspend fun getCustomerProfileAggregate(customerId: String, nowMs: Long = System.currentTimeMillis()) =
        db.customerDao().getCustomerProfileAggregate(customerId, nowMs)
    fun getCustomerOverdueSummaries(nowMs: Long = System.currentTimeMillis()) =
        db.customerDao().getCustomerOverdueSummaries(nowMs)
    fun getOpenInvoicesForCustomerFlow(customerId: String, limit: Int = 50) =
        db.saleDao().getOpenInvoicesForCustomerFlow(customerId, limit)
    fun getSalesByCustomerPaged(customerId: String, limit: Int = 30, offset: Int = 0) =
        db.saleDao().getSalesByCustomerPaged(customerId, limit, offset)
    fun getOrdersByCustomerPaged(customerId: String, limit: Int = 30) =
        db.orderDao().getOrdersByCustomerPaged(customerId, limit)
    fun getReturnsForCustomerPaged(customerId: String, limit: Int = 30) =
        db.returnDao().getReturnsForCustomerPaged(customerId, limit)
    fun getCustomerReceiptsPaged(customerId: String, limit: Int = 30) =
        db.customerLedgerDao().getCustomerReceiptsPaged(customerId, limit)
    fun getAllOpenCreditSalesForAging() = db.saleDao().getAllOpenCreditSalesForAging()
    suspend fun getAllOpenCreditSalesForAgingSync() = db.saleDao().getAllOpenCreditSalesForAgingSync()

    fun getSupplierLedger(supplierId: String) = db.supplierLedgerDao().getLedgerForSupplier(supplierId)
    suspend fun getSupplierLedgerSync(supplierId: String) = db.supplierLedgerDao().getLedgerForSupplierSync(supplierId)

    // Sales, Purchases, Returns & Void Operations (delegated to StoreSalesReturnsDelegate)
    suspend fun voidSale(
        saleId: String,
        reason: String,
        currentUser: UserEntity?,
        depositAction: OrderDepositCancelAction = OrderDepositCancelAction.REFUND_CASH,
        depositRefundAccountId: String? = null
    ): String =
        salesReturnsDelegate.voidSale(saleId, reason, currentUser, depositAction, depositRefundAccountId)

    suspend fun voidPurchase(purchaseId: String, reason: String, currentUser: UserEntity?) =
        salesReturnsDelegate.voidPurchase(purchaseId, reason, currentUser)

    suspend fun deleteExpenseSafe(expense: ExpenseEntity, currentUser: UserEntity?) =
        salesReturnsDelegate.deleteExpenseSafe(expense, currentUser)

    suspend fun deleteIncomeSafe(income: IncomeEntity, currentUser: UserEntity?) =
        salesReturnsDelegate.deleteIncomeSafe(income, currentUser)

    suspend fun createSale(
        sale: SaleEntity,
        items: List<SaleItemEntity>,
        materialsPerItem: Map<String, List<CustomJobMaterialInput>> = emptyMap(),
        currentUser: UserEntity?,
        paymentLines: List<com.example.util.SalePaymentLine> = emptyList()
    ): SaleEntity = salesReturnsDelegate.createSale(sale, items, materialsPerItem, currentUser, paymentLines)

    suspend fun getSalePaymentBreakdown(saleId: String): List<com.example.util.SalePaymentBreakdownItem> {
        val sale = db.saleDao().getSaleById(saleId)
        val txs = db.accountDao().getTransactionsByReference(TransactionType.SALE_PAYMENT.name, saleId)
        if (txs.isEmpty()) return emptyList()
        val accountsById = db.accountDao().getAllAccountsList().associateBy { it.id }
        return txs.map { tx ->
            com.example.util.SalePaymentBreakdownItem(
                method = com.example.util.SplitPaymentCalculator.resolveTransactionPaymentMethod(
                    paymentMethodColumn = tx.paymentMethod,
                    notes = tx.notes,
                    fallbackMethod = sale?.paymentMethod ?: "نقدي"
                ),
                accountId = tx.accountId,
                accountName = accountsById[tx.accountId]?.name.orEmpty(),
                amount = round2(tx.amount)
            )
        }
    }

    suspend fun getSalesByCustomerTypeSummary(
        startTime: Long,
        endTime: Long
    ): List<com.example.data.local.dao.CustomerTypeSalesSummaryRow> =
        db.saleDao().getSalesByCustomerTypeSummarySync(startTime, endTime)

    suspend fun getSalesByPriceTierSummary(
        startTime: Long,
        endTime: Long
    ): List<com.example.data.local.dao.PriceTierSalesSummaryRow> =
        db.saleDao().getSalesByPriceTierSummarySync(startTime, endTime)

    /**
     * Payment-method sales breakdown for a date range, counting every SALE_PAYMENT transaction
     * of non-voided sales under its actual payment method (splitting mixed invoices accurately)
     * plus credit-at-sale amounts under "آجل (مديونية)".
     */
    suspend fun getSalesPaymentMethodBreakdown(
        startTime: Long,
        endTime: Long
    ): List<com.example.util.PaymentMethodReportRow> {
        val salesInPeriod = db.saleDao().getSalesBetweenSync(startTime, endTime)
            .filter { it.status != SaleStatus.VOIDED.name }
        if (salesInPeriod.isEmpty()) return emptyList()

        val totalsByMethod = linkedMapOf<String, Pair<Double, Int>>()
        fun addAmount(method: String, amount: Double) {
            val amt = round2(amount)
            if (amt <= 0.0) return
            val existing = totalsByMethod[method]
            totalsByMethod[method] = if (existing == null) {
                amt to 1
            } else {
                round2(existing.first + amt) to (existing.second + 1)
            }
        }

        for (sale in salesInPeriod) {
            val txs = db.accountDao().getTransactionsByReference(TransactionType.SALE_PAYMENT.name, sale.id)
            if (txs.isNotEmpty()) {
                for (tx in txs) {
                    val method = com.example.util.SplitPaymentCalculator.resolveTransactionPaymentMethod(
                        paymentMethodColumn = tx.paymentMethod,
                        notes = tx.notes,
                        fallbackMethod = sale.paymentMethod
                    )
                    addAmount(method, tx.amount)
                }
            } else if (sale.paidAtSale > 0.0 || sale.paidAmount > 0.0) {
                val fallbackPaid = if (sale.paidAtSale > 0.0 || sale.creditAtSale > 0.0) sale.paidAtSale else sale.paidAmount
                val cleanMethod = com.example.util.SplitPaymentCalculator.cleanSingleMethodLabel(sale.paymentMethod, "نقدي")
                addAmount(cleanMethod, fallbackPaid)
            }
            val creditAmt = if (sale.paidAtSale > 0.0 || sale.creditAtSale > 0.0) sale.creditAtSale else sale.remainingAmount
            if (creditAmt > 0.001) {
                addAmount(com.example.util.SplitPaymentCalculator.CREDIT_METHOD_LABEL, creditAmt)
            }
        }

        return totalsByMethod.entries
            .map { (method, pair) ->
                com.example.util.PaymentMethodReportRow(
                    method = method,
                    totalAmount = round2(pair.first),
                    count = pair.second
                )
            }
            .sortedByDescending { it.totalAmount }
    }

    suspend fun createPurchase(
        purchase: PurchaseEntity,
        items: List<PurchaseItemEntity>,
        currentUser: UserEntity?
    ): PurchaseEntity = salesReturnsDelegate.createPurchase(purchase, items, currentUser)

    suspend fun getReturnedItemsForSale(saleId: String): List<ReturnItemEntity> =
        salesReturnsDelegate.getReturnedItemsForSale(saleId)

    suspend fun getReturnsForSale(saleId: String): List<ReturnEntity> =
        salesReturnsDelegate.getReturnsForSale(saleId)

    suspend fun createSaleReturn(
        saleId: String,
        itemsToReturn: List<ReturnItemEntity>,
        reason: String,
        refundAccountId: String?,
        currentUser: UserEntity?,
        refundMode: String = "AUTO",
        restoreConsumedMaterials: Boolean = false,
        shippingPolicy: com.example.util.ReturnShippingPolicy = com.example.util.SaleReturnCalculator.DEFAULT_SHIPPING_POLICY,
        autoDistributeRefund: Boolean = false,
        refundAllocations: List<com.example.util.SaleRefundAllocation>? = null
    ) = salesReturnsDelegate.createSaleReturn(
        saleId = saleId,
        itemsToReturn = itemsToReturn,
        reason = reason,
        refundAccountId = refundAccountId,
        currentUser = currentUser,
        refundMode = refundMode,
        restoreConsumedMaterials = restoreConsumedMaterials,
        shippingPolicy = shippingPolicy,
        autoDistributeRefund = autoDistributeRefund,
        refundAllocations = refundAllocations
    )

    suspend fun getReturnedItemsForPurchase(purchaseId: String): List<ReturnItemEntity> =
        salesReturnsDelegate.getReturnedItemsForPurchase(purchaseId)

    suspend fun getReturnsForPurchase(purchaseId: String): List<ReturnEntity> =
        salesReturnsDelegate.getReturnsForPurchase(purchaseId)

    suspend fun getActivePurchaseReturnsForInvoice(purchaseId: String): List<ReturnEntity> =
        salesReturnsDelegate.getActivePurchaseReturnsForInvoice(purchaseId)

    suspend fun createPurchaseReturn(
        purchaseId: String,
        itemsToReturn: List<ReturnItemEntity>,
        reason: String,
        refundAccountId: String?,
        currentUser: UserEntity?,
        refundMode: String = com.example.util.PurchaseReturnCalculator.MODE_AUTO,
        shippingPolicy: com.example.util.ReturnShippingPolicy = com.example.util.PurchaseReturnCalculator.DEFAULT_SHIPPING_POLICY,
        returnId: String = java.util.UUID.randomUUID().toString()
    ): ReturnEntity = salesReturnsDelegate.createPurchaseReturn(
        purchaseId = purchaseId,
        itemsToReturn = itemsToReturn,
        reason = reason,
        refundAccountId = refundAccountId,
        currentUser = currentUser,
        refundMode = refundMode,
        shippingPolicy = shippingPolicy,
        returnId = returnId
    )

    suspend fun voidPurchaseReturn(
        returnId: String,
        reason: String,
        currentUser: UserEntity?
    ) = salesReturnsDelegate.voidPurchaseReturn(returnId, reason, currentUser)

    // Finance, Ledger, Transfers, Expenses & Incomes (delegated to StoreFinanceLedgerDelegate)
    suspend fun payoutCustomerCredit(
        customerId: String,
        amount: Double,
        accountId: String,
        notes: String,
        currentUser: UserEntity?
    ) = financeLedgerDelegate.payoutCustomerCredit(customerId, amount, accountId, notes, currentUser)

    suspend fun adjustCustomerBalance(
        customerId: String,
        newBalance: Double,
        reason: String,
        currentUser: UserEntity?
    ) = financeLedgerDelegate.adjustCustomerBalance(customerId, newBalance, reason, currentUser)

    suspend fun recordCustomerPayment(
        customerId: String,
        amount: Double,
        accountId: String,
        notes: String,
        currentUser: UserEntity?
    ) = financeLedgerDelegate.recordCustomerPayment(customerId, amount, accountId, notes, currentUser)

    suspend fun recordCustomerPaymentWithReceipt(
        customerId: String,
        amount: Double,
        accountId: String,
        notes: String,
        currentUser: UserEntity?,
        paymentDate: Long = System.currentTimeMillis(),
        paymentMethod: String = "",
        targetSaleId: String? = null
    ): CustomerPaymentReceipt = financeLedgerDelegate.recordCustomerPaymentWithReceipt(
        customerId = customerId,
        amount = amount,
        accountId = accountId,
        notes = notes,
        currentUser = currentUser,
        paymentDate = paymentDate,
        paymentMethod = paymentMethod,
        targetSaleId = targetSaleId
    )

    suspend fun getReceiptByNumber(receiptNumber: String): CustomerPaymentReceipt? =
        financeLedgerDelegate.getReceiptByNumber(receiptNumber)

    suspend fun voidCustomerPayment(
        receiptNumber: String,
        reason: String,
        currentUser: UserEntity?
    ) = financeLedgerDelegate.voidCustomerPayment(receiptNumber, reason, currentUser)

    suspend fun recordSupplierPayment(
        supplierId: String,
        amount: Double,
        accountId: String,
        notes: String,
        currentUser: UserEntity?
    ) = financeLedgerDelegate.recordSupplierPayment(supplierId, amount, accountId, notes, currentUser)

    suspend fun recordSupplierPaymentWithReceipt(
        supplierId: String,
        amount: Double,
        accountId: String,
        notes: String,
        currentUser: UserEntity?,
        paymentDate: Long = System.currentTimeMillis(),
        paymentMethod: String = "",
        targetPurchaseId: String? = null
    ): SupplierPaymentReceipt = financeLedgerDelegate.recordSupplierPaymentWithReceipt(
        supplierId = supplierId,
        amount = amount,
        accountId = accountId,
        notes = notes,
        currentUser = currentUser,
        paymentDate = paymentDate,
        paymentMethod = paymentMethod,
        targetPurchaseId = targetPurchaseId
    )

    suspend fun getSupplierPaymentByNumber(voucherNumber: String): SupplierPaymentReceipt? =
        financeLedgerDelegate.getSupplierPaymentByNumber(voucherNumber)

    suspend fun voidSupplierPayment(
        voucherNumber: String,
        reason: String,
        currentUser: UserEntity?
    ) = financeLedgerDelegate.voidSupplierPayment(voucherNumber, reason, currentUser)

    fun getOpenPurchasesForSupplierFlow(supplierId: String) =
        db.purchaseDao().getOpenPurchasesForSupplierFlow(supplierId)

    fun getSupplierPaymentsPaged(supplierId: String, limit: Int = 50) =
        db.supplierLedgerDao().getSupplierPaymentsPaged(supplierId, limit)

    suspend fun recordPersonalWithdrawal(
        amount: Double,
        accountId: String,
        notes: String,
        date: Long = System.currentTimeMillis(),
        currentUser: UserEntity?
    ) = financeLedgerDelegate.recordPersonalWithdrawal(amount, accountId, notes, date, currentUser)

    suspend fun recordPersonalDeposit(
        amount: Double,
        accountId: String,
        notes: String,
        date: Long = System.currentTimeMillis(),
        currentUser: UserEntity?
    ) = financeLedgerDelegate.recordPersonalDeposit(amount, accountId, notes, date, currentUser)

    suspend fun transferBetweenAccounts(
        fromAccountId: String,
        toAccountId: String,
        amount: Double,
        notes: String,
        currentUser: UserEntity?
    ) = financeLedgerDelegate.transferBetweenAccounts(fromAccountId, toAccountId, amount, notes, currentUser)

    suspend fun addExpense(expense: ExpenseEntity, currentUser: UserEntity?) =
        financeLedgerDelegate.addExpense(expense, currentUser)

    suspend fun addIncome(income: IncomeEntity, currentUser: UserEntity?) =
        financeLedgerDelegate.addIncome(income, currentUser)

    // Inventory Adjustment & Count
    suspend fun adjustProductStock(
        productId: String,
        newStock: Double,
        reason: String,
        type: StockMovementType,
        currentUser: UserEntity?
    ) = db.withTransaction {
        val actor = requireAuthorizedActor(currentUser, Permissions.INVENTORY_ADJUST, "تعديل المخزون")
        val prod = db.productDao().getProductById(productId) ?: return@withTransaction
        if (prod.itemType == ItemType.SERVICE.name) {
            throw IllegalArgumentException("الخدمات (${prod.name}) ليس لها مخزون لتعديله")
        }
        if (newStock.isNaN() || newStock.isInfinite()) {
            throw IllegalArgumentException("قيمة المخزون الجديدة غير صالحة")
        }
        val roundedNewStock = UnitPolicy.roundQty(newStock)
        val allowNegativeStock = db.storeSettingsDao().getSettings()?.allowNegativeStock ?: false
        if (!allowNegativeStock && roundedNewStock < -UnitPolicy.QTY_EPSILON) {
            throw IllegalArgumentException("لا يمكن تعيين رصيد مخزون سالب عند إيقاف البيع بالسالب")
        }
        val previousStock = UnitPolicy.roundQty(prod.currentStock)
        val delta = UnitPolicy.roundQty(roundedNewStock - previousStock)
        if (abs(delta) <= UnitPolicy.QTY_EPSILON) return@withTransaction

        db.productDao().adjustStock(productId, delta)
        val updatedProd = db.productDao().getProductById(productId)
        val remainingAfter = UnitPolicy.roundQty(updatedProd?.currentStock ?: (previousStock + delta))
        db.stockMovementDao().insertMovement(
            StockMovementEntity(
                productId = productId,
                productName = prod.name,
                type = type.name,
                quantityChange = delta,
                remainingStockAfter = remainingAfter,
                notes = "تسوية مخزون: $reason",
                userId = actor.id
            )
        )
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = actor.id,
                userName = actor.fullName,
                action = "تسوية مخزون",
                details = "${prod.name}: تعديل من ${UnitPolicy.formatQty(previousStock)} إلى ${UnitPolicy.formatQty(remainingAfter)} ($reason)"
            )
        )
    }

    suspend fun approveInventoryCount(
        lines: List<InventoryCountLineInput>,
        title: String = "جرد فعلي للمخزون",
        notes: String = "",
        currentUser: UserEntity?,
        countId: String = UUID.randomUUID().toString(),
        draftIdToDelete: String? = null,
        categoryId: String? = null
    ): InventoryCountEntity = db.withTransaction {
        approveInventoryCountInternal(
            lines = lines,
            title = title,
            notes = notes,
            currentUser = currentUser,
            countId = countId,
            draftIdToDelete = draftIdToDelete,
            categoryId = categoryId
        )
    }

    suspend fun approveInventoryCount(
        adjustments: Map<String, Double>,
        title: String = "جرد فعلي للمخزون",
        notes: String = "",
        currentUser: UserEntity?
    ): InventoryCountEntity = db.withTransaction {
        if (adjustments.isEmpty()) {
            throw IllegalArgumentException("قائمة الجرد الفعلي فارغة")
        }
        val now = System.currentTimeMillis()
        val productsById = db.productDao().getProductsByIds(adjustments.keys.toList()).associateBy { it.id }
        val lines = adjustments.mapNotNull { (productId, actualQty) ->
            val prod = productsById[productId] ?: return@mapNotNull null
            InventoryCountLineInput(
                productId = productId,
                actualQty = actualQty,
                systemQtyAtCount = UnitPolicy.roundQty(prod.currentStock),
                countedAt = now
            )
        }
        approveInventoryCountInternal(
            lines = lines,
            title = title,
            notes = notes,
            currentUser = currentUser,
            countId = UUID.randomUUID().toString(),
            draftIdToDelete = null,
            categoryId = null
        )
    }

    private suspend fun approveInventoryCountInternal(
        lines: List<InventoryCountLineInput>,
        title: String,
        notes: String,
        currentUser: UserEntity?,
        countId: String,
        draftIdToDelete: String?,
        categoryId: String?
    ): InventoryCountEntity {
        val actor = requireAuthorizedActor(currentUser, Permissions.INVENTORY_ADJUST, "اعتماد الجرد الفعلي للمخزون")

        // Idempotency check inside the transaction
        val existingCount = db.inventoryCountDao().getCountById(countId)
        if (existingCount != null) {
            if (!draftIdToDelete.isNullOrBlank()) {
                db.inventoryCountDao().deleteDraftItemsForDraft(draftIdToDelete)
                db.inventoryCountDao().deleteDraftById(draftIdToDelete)
            }
            return existingCount
        }

        if (lines.isEmpty()) {
            throw IllegalArgumentException("قائمة الجرد الفعلي فارغة")
        }

        // Preserve order and deduplicate by productId (keeping latest entry)
        val dedupedMap = LinkedHashMap<String, InventoryCountLineInput>(lines.size)
        for (line in lines) {
            dedupedMap[line.productId] = line
        }
        val dedupedLines = dedupedMap.values.toList()

        for (line in dedupedLines) {
            if (line.actualQty.isNaN() || line.actualQty.isInfinite() || line.actualQty < 0.0 ||
                line.systemQtyAtCount.isNaN() || line.systemQtyAtCount.isInfinite()
            ) {
                throw IllegalArgumentException("الكمية الفعلية للجرد لا يمكن أن تكون سالبة أو غير صالحة")
            }
        }

        val productsById = db.productDao().getProductsByIds(dedupedLines.map { it.productId }).associateBy { it.id }
        val allowNegativeStock = db.storeSettingsDao().getSettings()?.allowNegativeStock ?: false

        data class PreparedLine(
            val product: ProductEntity,
            val systemQtyAtCount: Double,
            val actualQty: Double,
            val delta: Double
        )

        val prepared = mutableListOf<PreparedLine>()
        val negativeViolations = mutableListOf<String>()

        for (line in dedupedLines) {
            val prod = productsById[line.productId] ?: continue
            if (prod.itemType == ItemType.SERVICE.name) continue
            val roundedActual = UnitPolicy.roundQty(line.actualQty)
            val roundedSystemAtCount = UnitPolicy.roundQty(line.systemQtyAtCount)
            val delta = UnitPolicy.roundQty(roundedActual - roundedSystemAtCount)

            val projectedStock = UnitPolicy.roundQty(prod.currentStock + delta)
            if (!allowNegativeStock && abs(delta) > UnitPolicy.QTY_EPSILON && projectedStock < -UnitPolicy.QTY_EPSILON) {
                negativeViolations.add(
                    "${prod.name} (الحالي: ${UnitPolicy.formatQty(prod.currentStock)}، التسوية: ${UnitPolicy.formatSignedQty(delta)}، الناتج: ${UnitPolicy.formatQty(projectedStock)})"
                )
            }

            prepared.add(
                PreparedLine(
                    product = prod,
                    systemQtyAtCount = roundedSystemAtCount,
                    actualQty = roundedActual,
                    delta = delta
                )
            )
        }

        if (prepared.isEmpty()) {
            throw IllegalArgumentException("لا توجد أصناف مخزنية صالحة لاعتماد الجرد")
        }

        if (negativeViolations.isNotEmpty()) {
            throw IllegalStateException(
                "لا يمكن اعتماد الجرد لأن التسوية ستؤدي لمخزون سالب للأصناف التالية مع إيقاف البيع بالسالب:\n" +
                    negativeViolations.joinToString("\n• ", prefix = "• ")
            )
        }

        val countItems = mutableListOf<InventoryCountItemEntity>()
        var totalSystem = 0.0
        var totalActual = 0.0
        var totalVariance = 0.0
        var totalVarianceCost = 0.0

        for (entry in prepared) {
            val prod = entry.product
            totalSystem = UnitPolicy.roundQty(totalSystem + entry.systemQtyAtCount)
            totalActual = UnitPolicy.roundQty(totalActual + entry.actualQty)
            totalVariance = UnitPolicy.roundQty(totalVariance + entry.delta)
            totalVarianceCost = round2(totalVarianceCost + round2(entry.delta * prod.buyPrice))

            countItems.add(
                InventoryCountItemEntity(
                    countId = countId,
                    productId = prod.id,
                    productName = prod.name,
                    systemQty = entry.systemQtyAtCount,
                    actualQty = entry.actualQty,
                    varianceQty = entry.delta,
                    unitCost = prod.buyPrice
                )
            )

            if (abs(entry.delta) > UnitPolicy.QTY_EPSILON) {
                val movementType = if (entry.delta > 0) StockMovementType.INVENTORY_SURPLUS else StockMovementType.INVENTORY_DEFICIT
                db.productDao().adjustStock(prod.id, entry.delta)
                val updatedProd = db.productDao().getProductById(prod.id)
                val remainingAfter = UnitPolicy.roundQty(updatedProd?.currentStock ?: (prod.currentStock + entry.delta))
                db.stockMovementDao().insertMovement(
                    StockMovementEntity(
                        productId = prod.id,
                        productName = prod.name,
                        type = movementType.name,
                        quantityChange = entry.delta,
                        remainingStockAfter = remainingAfter,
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
            categoryId = categoryId,
            totalSystemQty = totalSystem,
            totalActualQty = totalActual,
            totalVarianceQty = totalVariance,
            status = "APPROVED",
            notes = notes,
            userId = actor.id
        )
        db.inventoryCountDao().insertCount(countEntity)
        db.inventoryCountDao().insertCountItems(countItems)
        if (!draftIdToDelete.isNullOrBlank()) {
            db.inventoryCountDao().deleteDraftItemsForDraft(draftIdToDelete)
            db.inventoryCountDao().deleteDraftById(draftIdToDelete)
        }
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = actor.id,
                userName = actor.fullName,
                action = "اعتماد جرد مخزون",
                details = "$title: عدد الأصناف ${countItems.size}، إجمالي الفروقات ${UnitPolicy.formatSignedQty(totalVariance)}، قيمة الفروقات بالتكلفة ${round2(totalVarianceCost)}"
            )
        )
        return countEntity
    }

    // Orders & Shipments Management (delegated to StoreOrdersDelegate)
    suspend fun getOrderById(id: String) = ordersDelegate.getOrderById(id)
    suspend fun getOrderItems(orderId: String) = ordersDelegate.getOrderItems(orderId)
    suspend fun getOrderItemMaterials(orderId: String): List<OrderItemMaterialEntity> =
        ordersDelegate.getOrderItemMaterials(orderId)
    fun getOrderItemMaterialsFlow(orderId: String): Flow<List<OrderItemMaterialEntity>> =
        ordersDelegate.getOrderItemMaterialsFlow(orderId)

    internal data class StockCheckLine(
        val itemId: String,
        val productId: String,
        val itemType: String,
        val quantity: Double
    )

    fun getReservedStockByProductFlow(): Flow<Map<String, Double>> =
        db.orderDao().getReservedStockByProductFlow().map { rows ->
            rows.associate { it.productId to it.reservedQty }
        }

    suspend fun getReservedStockByProductSync(): Map<String, Double> =
        db.orderDao().getReservedStockByProductSync().associate { it.productId to it.reservedQty }

    suspend fun getReservedStockForProduct(productId: String, excludeOrderId: String = ""): Double =
        db.orderDao().getReservedStockForProductSync(productId, excludeOrderId)

    private fun formatStockQty(value: Double): String {
        val rounded = round2(value)
        val asLong = rounded.toLong()
        return if (kotlin.math.abs(rounded - asLong.toDouble()) < 0.005) {
            asLong.toString()
        } else {
            String.format(java.util.Locale.US, "%.2f", rounded)
        }
    }

    internal suspend fun validateStockAvailabilityIfRequired(
        lines: List<StockCheckLine>,
        materialsPerItem: Map<String, List<CustomJobMaterialInput>>,
        excludeOrderId: String = "",
        actor: UserEntity? = null,
        allowOverrideReserved: Boolean = false,
        checkPhysicalStock: Boolean = true,
        contextLabel: String = "بيع"
    ) {
        val storeSettings = db.storeSettingsDao().getSettings()
        val allowNegativeStock = storeSettings?.allowNegativeStock ?: false
        val allowSellingReservedStock = storeSettings?.allowSellingReservedStock ?: false

        val requiredByProductId = linkedMapOf<String, Double>()
        for (line in lines) {
            when (line.itemType) {
                ItemType.PRODUCT.name, ItemType.MATERIAL.name -> {
                    if (line.productId.isNotBlank()) {
                        requiredByProductId[line.productId] =
                            (requiredByProductId[line.productId] ?: 0.0) + line.quantity
                    }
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
        if (requiredByProductId.isEmpty()) return

        val reservedByProductId = db.orderDao()
            .getReservedStockForProductsSync(requiredByProductId.keys.toList(), excludeOrderId)
            .associate { it.productId to it.reservedQty }

        val reservedOverrides = mutableListOf<String>()

        for ((prodId, totalRequired) in requiredByProductId) {
            val prod = db.productDao().getProductById(prodId) ?: continue
            if (prod.itemType == ItemType.SERVICE.name) continue

            // 1. Existing physical negative-stock guard (untouched behavior for allowNegativeStock)
            if (checkPhysicalStock && !allowNegativeStock && prod.currentStock + 1e-9 < totalRequired) {
                throw IllegalStateException("الرصيد في المخزن (${prod.currentStock}) غير كافٍ لبيع الكمية (${round2(totalRequired)}) للمنتج ${prod.name}")
            }

            // 2. Open-orders stock reservation guard
            val reserved = reservedByProductId[prodId] ?: 0.0
            val available = prod.currentStock - reserved
            if (reserved > 1e-9 && totalRequired > available + 1e-9) {
                if (allowOverrideReserved || allowSellingReservedStock) {
                    reservedOverrides.add(
                        "«${prod.name}»: مطلوب ${formatStockQty(totalRequired)}، المتاح ${formatStockQty(available)}، المحجوز ${formatStockQty(reserved)}، الرصيد ${formatStockQty(prod.currentStock)}"
                    )
                } else {
                    throw IllegalStateException(
                        "المتاح للبيع من «${prod.name}» هو ${formatStockQty(available)} ${prod.unit} (الرصيد: ${formatStockQty(prod.currentStock)}، المحجوز للأوردرات المفتوحة: ${formatStockQty(reserved)}) ولا يكفي للكمية المطلوبة (${formatStockQty(totalRequired)})"
                    )
                }
            }
        }

        if (reservedOverrides.isNotEmpty()) {
            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = actor?.id ?: "",
                    userName = actor?.fullName ?: "النظام",
                    action = "تجاوز المخزون المحجوز",
                    details = "$contextLabel — ${reservedOverrides.joinToString(" | ")}"
                )
            )
        }
    }

    internal data class DiscountValidationLine(
        val productId: String,
        val productName: String,
        val unitPrice: Double,
        val quantity: Double,
        val lineDiscount: Double
    )

    /**
     * Single shared permission rule for discounts (POS_DISCOUNT) and minimum allowed price
     * (POS_BELOW_MIN_PRICE) used by both POS sales (createSale) and Online Orders (createOrder).
     */
    internal suspend fun enforceDiscountAndMinPricePermissions(
        actor: UserEntity,
        lines: List<DiscountValidationLine>,
        orderOrInvoiceLevelDiscount: Double,
        discountActionLabel: String
    ) {
        val roundedLevelDiscount = round2(orderOrInvoiceLevelDiscount.coerceAtLeast(0.0))
        val hasAnyDiscount = roundedLevelDiscount > 0.0 || lines.any { round2(it.lineDiscount) > 0.0 }
        if (hasAnyDiscount) {
            requirePermission(actor, Permissions.POS_DISCOUNT, discountActionLabel)
        }

        val lineNetsAfterItemDisc = lines.map { line ->
            val gross = com.example.util.calcLineGross(line.unitPrice, line.quantity)
            val lineDisc = round2(line.lineDiscount.coerceAtLeast(0.0)).coerceAtMost(gross)
            round2((gross - lineDisc).coerceAtLeast(0.0))
        }
        val totalNetAfterItemDisc = com.example.util.sumMoney(lineNetsAfterItemDisc)

        for ((index, line) in lines.withIndex()) {
            if (line.quantity <= 0.0) continue
            val prod = db.productDao().getProductById(line.productId)
            if (prod != null && prod.minAllowedPrice > 0.0) {
                val lineNetAfterItemDisc = lineNetsAfterItemDisc[index]
                val levelDiscountShareBd = if (roundedLevelDiscount > 0.0 && totalNetAfterItemDisc > 0.0 && lineNetAfterItemDisc > 0.0) {
                    java.math.BigDecimal(roundedLevelDiscount.toString())
                        .multiply(java.math.BigDecimal(lineNetAfterItemDisc.toString()))
                        .divide(java.math.BigDecimal(totalNetAfterItemDisc.toString()), 6, java.math.RoundingMode.HALF_UP)
                } else {
                    java.math.BigDecimal.ZERO
                }
                val effectiveLineTotalBd = java.math.BigDecimal(lineNetAfterItemDisc.toString())
                    .subtract(levelDiscountShareBd)
                    .max(java.math.BigDecimal.ZERO)
                val effectiveUnitPriceBd = effectiveLineTotalBd
                    .divide(java.math.BigDecimal(line.quantity.toString()), 4, java.math.RoundingMode.HALF_UP)
                val minAllowedBd = java.math.BigDecimal(prod.minAllowedPrice.toString())
                if (effectiveUnitPriceBd.add(java.math.BigDecimal("0.001")) < minAllowedBd) {
                    val formattedEff = effectiveUnitPriceBd.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString()
                    requirePermission(
                        actor,
                        Permissions.POS_BELOW_MIN_PRICE,
                        "البيع بأقل من الحد الأدنى للسعر (${prod.minAllowedPrice}) للمنتج ${prod.name} (السعر الفعلي بعد الخصم: $formattedEff)"
                    )
                }
            }
        }
    }

    internal data class PriceTierValidationLine(
        val id: String = "",
        val productId: String,
        val productName: String,
        val itemType: String,
        val unitPrice: Double,
        val priceTier: String
    )

    /**
     * Single shared permission rule for manual price-tier overrides (POS_PRICE_TIER).
     * Applying the customer's resolved default tier requires NO permission.
     * Changing an item away from that default tier (or spoofing another tier's price)
     * requires Permissions.POS_PRICE_TIER.
     */
    internal suspend fun enforcePriceTierPermission(
        actor: UserEntity,
        customerId: String?,
        lines: List<PriceTierValidationLine>,
        existingLinesById: Map<String, PriceTierValidationLine> = emptyMap(),
        actionLabel: String = "تغيير فئة السعر يدوياً"
    ) {
        if (actor.hasPermission(Permissions.POS_PRICE_TIER)) return

        val customer = customerId?.takeIf { it.isNotBlank() }?.let { db.customerDao().getCustomerById(it) }
        val defaultTier = com.example.data.model.CustomerPricing.effectiveTierForCustomer(customer)

        for (line in lines) {
            if (line.itemType == ItemType.CUSTOM_JOB.name || line.productId.isBlank()) continue
            val submittedTier = com.example.data.model.PriceTier.fromString(line.priceTier)
            val prev = existingLinesById[line.id]
            if (prev != null &&
                prev.productId == line.productId &&
                com.example.data.model.PriceTier.fromString(prev.priceTier) == submittedTier &&
                kotlin.math.abs(round2(prev.unitPrice) - round2(line.unitPrice)) <= 0.01
            ) {
                continue
            }
            val prod = db.productDao().getProductById(line.productId) ?: continue
            val resolvedDefault = com.example.data.model.CustomerPricing.resolvePrice(prod, defaultTier)

            if (submittedTier != resolvedDefault.appliedTier) {
                requirePermission(
                    actor,
                    Permissions.POS_PRICE_TIER,
                    "$actionLabel (${line.productName}: ${resolvedDefault.appliedTier.labelAr} ← ${submittedTier.labelAr})"
                )
            }
            val roundedUnit = round2(line.unitPrice)
            val defaultUnit = round2(resolvedDefault.unitPrice)
            if (kotlin.math.abs(roundedUnit - defaultUnit) > 0.01) {
                val matchesOtherTier = (prod.wholesalePrice > 0.0 &&
                    kotlin.math.abs(roundedUnit - round2(prod.wholesalePrice)) <= 0.01 &&
                    kotlin.math.abs(round2(prod.wholesalePrice) - defaultUnit) > 0.01) ||
                    (prod.specialPrice > 0.0 &&
                        kotlin.math.abs(roundedUnit - round2(prod.specialPrice)) <= 0.01 &&
                        kotlin.math.abs(round2(prod.specialPrice) - defaultUnit) > 0.01) ||
                    (resolvedDefault.appliedTier != com.example.data.model.PriceTier.RETAIL &&
                        prod.sellPrice > 0.0 &&
                        kotlin.math.abs(roundedUnit - round2(prod.sellPrice)) <= 0.01)
                if (matchesOtherTier) {
                    requirePermission(
                        actor,
                        Permissions.POS_PRICE_TIER,
                        "$actionLabel (${line.productName}: سعر لا يطابق فئة العميل الافتراضية ${resolvedDefault.appliedTier.labelAr})"
                    )
                }
            }
        }
    }

    suspend fun getOrderBySaleId(saleId: String): OrderEntity? =
        ordersDelegate.getOrderBySaleId(saleId)

    suspend fun createOrder(
        order: OrderEntity,
        items: List<OrderItemEntity>,
        currentUser: UserEntity?,
        itemMaterials: Map<String, List<CustomJobMaterialInput>> = emptyMap(),
        allowOverbookReserved: Boolean = false
    ): OrderEntity = ordersDelegate.createOrder(order, items, currentUser, itemMaterials, allowOverbookReserved)

    suspend fun createOrderWithOutcome(
        order: OrderEntity,
        items: List<OrderItemEntity>,
        currentUser: UserEntity?,
        itemMaterials: Map<String, List<CustomJobMaterialInput>> = emptyMap(),
        allowOverbookReserved: Boolean = false
    ): OrderSaveOutcome = ordersDelegate.createOrderWithOutcome(order, items, currentUser, itemMaterials, allowOverbookReserved)

    suspend fun updateOrder(
        orderId: String,
        updatedOrder: OrderEntity,
        items: List<OrderItemEntity>,
        currentUser: UserEntity?,
        itemMaterials: Map<String, List<CustomJobMaterialInput>> = emptyMap(),
        allowOverbookReserved: Boolean = false
    ): OrderEntity = ordersDelegate.updateOrder(orderId, updatedOrder, items, currentUser, itemMaterials, allowOverbookReserved)

    suspend fun updateOrderWithOutcome(
        orderId: String,
        updatedOrder: OrderEntity,
        items: List<OrderItemEntity>,
        currentUser: UserEntity?,
        itemMaterials: Map<String, List<CustomJobMaterialInput>> = emptyMap(),
        allowOverbookReserved: Boolean = false
    ): OrderSaveOutcome = ordersDelegate.updateOrderWithOutcome(orderId, updatedOrder, items, currentUser, itemMaterials, allowOverbookReserved)

    suspend fun updateOrderStatus(
        orderId: String,
        newStatus: OrderStatus,
        currentUser: UserEntity?,
        deliveryAccountId: String? = null,
        actualShippingCost: Double? = null,
        shippingExpenseAccountId: String? = null,
        cancelDepositAction: OrderDepositCancelAction? = null,
        cancelRefundAccountId: String? = null
    ) = ordersDelegate.updateOrderStatus(
        orderId = orderId,
        newStatus = newStatus,
        currentUser = currentUser,
        deliveryAccountId = deliveryAccountId,
        actualShippingCost = actualShippingCost,
        shippingExpenseAccountId = shippingExpenseAccountId,
        cancelDepositAction = cancelDepositAction,
        cancelRefundAccountId = cancelRefundAccountId
    )

    suspend fun recordOrderCancelDeliverCorrection(
        orderId: String,
        currentUser: UserEntity?
    ): String = ordersDelegate.recordOrderCancelDeliverCorrection(orderId, currentUser)

    suspend fun resolveDoubleDepositRefundConflict(
        orderId: String,
        keepRefundCash: Boolean,
        currentUser: UserEntity?
    ): String = ordersDelegate.resolveDoubleDepositRefundConflict(orderId, keepRefundCash, currentUser)

    suspend fun correctFalseDuplicateDeliveryReversals(
        orderId: String,
        currentUser: UserEntity?
    ): String = ordersDelegate.correctFalseDuplicateDeliveryReversals(orderId, currentUser)

    suspend fun getShipmentForOrder(orderId: String): ShipmentEntity? =
        ordersDelegate.getShipmentForOrder(orderId)

    fun getShipmentForOrderFlow(orderId: String): Flow<ShipmentEntity?> =
        ordersDelegate.getShipmentForOrderFlow(orderId)

    suspend fun saveShipment(
        shipment: ShipmentEntity,
        currentUser: UserEntity?
    ): ShipmentEntity = ordersDelegate.saveShipment(shipment, currentUser)

    suspend fun deleteShipment(orderId: String, currentUser: UserEntity?) =
        ordersDelegate.deleteShipment(orderId, currentUser)

    suspend fun markShipmentPrinted(orderId: String, currentUser: UserEntity? = null) =
        ordersDelegate.markShipmentPrinted(orderId, currentUser)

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
        // Never automatically wipe operational data on startup (even if IDs like prod_1 or
        // sampleDataLoaded exist). Any cleanup/reset must be initiated manually from Settings
        // with DATA_WIPE permission, confirmation, and a pre-clear safety backup.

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
        sourceFile: java.io.File? = null,
        resetDriveOnSuccess: Boolean = true
    ): com.example.util.RestoreOutcome {
        requireAuthorizedActor(currentUser, Permissions.BACKUP_RESTORE, "استعادة نسخة احتياطية")
        val outcome = when {
            sourceFile != null -> com.example.util.BackupHelper.restoreBackupFromFileWithDetails(
                db = db,
                file = sourceFile,
                context = context,
                backupPassword = backupPassword
            )
            rawBytes != null -> com.example.util.BackupHelper.restoreBackupBytesWithDetails(
                db = db,
                rawBytes = rawBytes,
                context = context,
                backupPassword = backupPassword
            )
            else -> com.example.util.BackupHelper.restoreBackupJsonWithDetails(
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
    suspend fun clearOperationalData(currentUser: UserEntity?, propagateToOtherDevices: Boolean = false) {
        requireAuthorizedActor(currentUser, Permissions.DATA_WIPE, "مسح وتصفير بيانات المتجر")
        com.example.util.BackupHelper.backupMutex.withLock {
            clearOperationalDataInternal(propagateToOtherDevices = propagateToOtherDevices)
        }
        onAllBiometricsReset?.invoke()
        com.example.core.security.BiometricSettingsManager.peekInstance()?.clearAllPatterns()
        com.example.util.GoogleDriveManager.peekInstance()?.signOut()
        com.example.util.invoice.PrinterPrefs.clearIfInitialized()
        com.example.util.scan.PosPrefs.clearIfInitialized()
    }

    suspend fun clearAllData(currentUser: UserEntity?, propagateToOtherDevices: Boolean = false) {
        requireAuthorizedActor(currentUser, Permissions.DATA_WIPE, "مسح وتصفير بيانات المتجر")
        com.example.util.BackupHelper.backupMutex.withLock {
            clearOperationalDataInternal(propagateToOtherDevices = propagateToOtherDevices)
        }
        onAllBiometricsReset?.invoke()
        com.example.core.security.BiometricSettingsManager.peekInstance()?.clearAllPatterns()
        com.example.util.GoogleDriveManager.peekInstance()?.signOut()
        com.example.util.invoice.PrinterPrefs.clearIfInitialized()
        com.example.util.scan.PosPrefs.clearIfInitialized()
    }

    private suspend fun clearOperationalDataInternal(propagateToOtherDevices: Boolean = false) = db.withTransaction {
        val wasApplyingRemote = db.syncDao().getStateValue(SyncStateEntity.KEY_APPLYING_REMOTE) == "1"
        if (!propagateToOtherDevices) {
            db.syncDao().setApplyingRemote(true)
        }
        try {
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
            db.mediaDao().deleteAllAssets()
            db.mediaDao().deleteAllLocalStates()
            db.orderDao().deleteAllOrderItems()
            db.orderDao().deleteAllOrders()
            db.stockMovementDao().deleteAllStockMovements()
            db.damagedStockDao().deleteAllEntries()
            db.inventoryCountDao().deleteAllInventoryCountItems()
            db.inventoryCountDao().deleteAllInventoryCounts()
            db.inventoryCountDao().deleteAllDraftItems()
            db.inventoryCountDao().deleteAllDrafts()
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

            if (!propagateToOtherDevices) {
                // Clear pending sync records safely so a local wipe never broadcasts to Drive or LAN
                db.syncDao().deleteAllOutbox()
                db.syncDao().deleteAllTombstones()
                db.syncDao().deleteAllEvents()
                db.syncDao().deleteAllConflicts()
                db.lanSyncDao().deleteAllLogs()
                db.syncDao().deleteStateByPrefix(com.example.cloud.SyncLocalApplier.ORIGIN_META_PREFIX)
                db.syncDao().deleteStateByPrefix(com.example.cloud.SyncLocalApplier.RENUM_SALE_PREFIX)
                db.syncDao().deleteStateByPrefix(com.example.cloud.SyncLocalApplier.RENUM_RET_REF_PREFIX)
                db.syncDao().putStateLong(SyncStateEntity.KEY_LOCAL_OUTBOX_UPLOADED_SEQ, 0L)
            }
        } finally {
            if (!propagateToOtherDevices) {
                db.syncDao().setApplyingRemote(wasApplyingRemote)
            }
        }
    }

    // Reconciliation Checks (delegated to StoreFinanceLedgerDelegate)
    suspend fun getCustomerReconciliationDiscrepancies(): List<CustomerDiscrepancy> =
        financeLedgerDelegate.getCustomerReconciliationDiscrepancies()

    suspend fun reconcileCustomer(customerId: String, reason: String, currentUser: UserEntity?) =
        financeLedgerDelegate.reconcileCustomer(customerId, reason, currentUser)

    suspend fun getSupplierReconciliationDiscrepancies(): List<SupplierDiscrepancy> =
        financeLedgerDelegate.getSupplierReconciliationDiscrepancies()

    // Notes (delegated to StoreNotesDelegate)
    fun observeNotes(
        userId: String,
        filter: NoteFilter,
        query: String,
        limit: Int = 100
    ): Flow<List<NoteEntity>> = notesDelegate.observeNotes(userId, filter, query, limit)

    suspend fun queryNotesSync(
        userId: String,
        filter: NoteFilter,
        query: String = "",
        limit: Int = 100
    ): List<NoteEntity> = notesDelegate.queryNotesSync(userId, filter, query, limit)

    fun observeDueRemindersCount(userId: String, now: Long): Flow<Int> =
        notesDelegate.observeDueRemindersCount(userId, now)

    suspend fun getNoteByIdForUser(noteId: String, userId: String): NoteEntity? =
        notesDelegate.getNoteByIdForUser(noteId, userId)

    suspend fun saveNote(note: NoteEntity, actor: UserEntity): NoteEntity =
        notesDelegate.saveNote(note, actor)

    suspend fun toggleNotePin(noteId: String, actor: UserEntity): NoteEntity =
        notesDelegate.toggleNotePin(noteId, actor)

    suspend fun toggleNoteArchive(noteId: String, actor: UserEntity): NoteEntity =
        notesDelegate.toggleNoteArchive(noteId, actor)

    suspend fun softDeleteNote(noteId: String, actor: UserEntity, now: Long = System.currentTimeMillis()) =
        notesDelegate.softDeleteNote(noteId, actor, now)

    suspend fun restoreNote(noteId: String, actor: UserEntity, now: Long = System.currentTimeMillis()) =
        notesDelegate.restoreNote(noteId, actor, now)

    suspend fun deleteNotePermanently(noteId: String, actor: UserEntity) =
        notesDelegate.deleteNotePermanently(noteId, actor)

    suspend fun purgeExpiredTrashNotes(
        now: Long = System.currentTimeMillis(),
        retentionDays: Long = 30L
    ): Int = notesDelegate.purgeExpiredTrashNotes(now, retentionDays)

    // -------------------------------------------------------------------------
    // Products Excel Import / Export & Duplicate / Internal Barcode Management
    // -------------------------------------------------------------------------

    suspend fun exportProductsToExcel(
        outputDir: java.io.File,
        baseFileName: String = com.example.util.excel.ProductExcelManager.defaultExportFileName(),
        currentUser: UserEntity?,
        maxRowsPerSheet: Int = com.example.util.excel.ProductExcelManager.DEFAULT_MAX_ROWS_PER_SHEET,
        splitIntoSeparateFiles: Boolean = false,
        isCancelled: () -> Boolean = { false },
        onProgress: ((exportedRows: Int, totalRows: Int) -> Unit)? = null
    ): com.example.util.excel.ProductExportResult {
        return com.example.util.excel.ProductExcelManager.exportProductsStreaming(
            db = db,
            repository = this,
            outputDir = outputDir,
            baseFileName = baseFileName,
            actor = currentUser,
            maxRowsPerSheet = maxRowsPerSheet,
            splitIntoSeparateFiles = splitIntoSeparateFiles,
            isCancelled = isCancelled,
            onProgress = onProgress
        )
    }

    suspend fun previewProductsExcelImport(
        file: java.io.File,
        fileNameHint: String? = null,
        currentUser: UserEntity?,
        options: com.example.util.excel.ProductImportOptions = com.example.util.excel.ProductImportOptions(),
        errorReportOutputFile: java.io.File? = null,
        isCancelled: () -> Boolean = { false },
        onProgress: ((processedRows: Int) -> Unit)? = null
    ): com.example.util.excel.ProductImportPreview {
        return com.example.util.excel.ProductExcelManager.previewImport(
            db = db,
            repository = this,
            file = file,
            fileNameHint = fileNameHint,
            actor = currentUser,
            options = options,
            errorReportOutputFile = errorReportOutputFile,
            isCancelled = isCancelled,
            onProgress = onProgress
        )
    }

    suspend fun importProductsFromExcel(
        context: android.content.Context,
        file: java.io.File,
        fileNameHint: String? = null,
        currentUser: UserEntity?,
        options: com.example.util.excel.ProductImportOptions = com.example.util.excel.ProductImportOptions(),
        totalRowsEstimate: Int = 0,
        errorReportOutputFile: java.io.File? = null,
        safetyBackupCreator: (suspend () -> java.io.File?)? = null,
        cloudSyncManager: com.example.cloud.CloudSyncManager? = null,
        syncScope: kotlinx.coroutines.CoroutineScope? = null,
        isCancelled: () -> Boolean = { false },
        onProgress: ((com.example.util.excel.ProductImportProgress) -> Unit)? = null
    ): com.example.util.excel.ProductImportResult {
        return com.example.util.excel.ProductExcelManager.executeImport(
            context = context,
            db = db,
            repository = this,
            file = file,
            fileNameHint = fileNameHint,
            actor = currentUser,
            options = options,
            totalRowsEstimate = totalRowsEstimate,
            errorReportOutputFile = errorReportOutputFile,
            safetyBackupCreator = safetyBackupCreator,
            cloudSyncManager = cloudSyncManager,
            syncScope = syncScope,
            isCancelled = isCancelled,
            onProgress = onProgress
        )
    }

    suspend fun findDuplicateBarcodes(currentUser: UserEntity?): List<DuplicateBarcodeGroup> {
        requireAuthorizedActor(currentUser, Permissions.PRODUCTS_VIEW, "فحص الباركودات المكررة")
        val duplicates = db.productDao().getProductsWithDuplicateBarcodes()
        return duplicates
            .groupBy { it.barcode.trim() }
            .entries
            .filter { it.key.isNotEmpty() && it.value.size > 1 }
            .map { (barcode, list) -> DuplicateBarcodeGroup(barcode = barcode, products = list) }
    }

    suspend fun resolveDuplicateBarcode(
        productId: String,
        newBarcode: String,
        currentUser: UserEntity?
    ) = db.withTransaction {
        val actor = requireAuthorizedActor(currentUser, Permissions.PRODUCTS_EDIT, "تعديل باركود منتج")
        val product = db.productDao().getProductById(productId)
            ?: throw IllegalArgumentException("المنتج غير موجود")
        val cleaned = newBarcode.trim()
        if (cleaned.isNotEmpty()) {
            val conflicting = db.productDao().getAllProductsByBarcode(cleaned)
                .firstOrNull { it.id != productId }
            if (conflicting != null) {
                throw DuplicateEntityException("الباركود ($cleaned) مستخدم بالفعل للمنتج: ${conflicting.name}")
            }
        }
        val now = System.currentTimeMillis()
        db.productDao().updateProductBarcode(productId, cleaned, maxOf(now, product.updatedAt + 1L))
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = actor.id,
                userName = actor.fullName,
                action = "تعديل باركود منتج",
                details = "${product.name}: '${product.barcode}' ← '$cleaned'"
            )
        )
    }

    suspend fun getProductsWithoutBarcode(currentUser: UserEntity?): List<ProductEntity> {
        requireAuthorizedActor(currentUser, Permissions.PRODUCTS_VIEW, "عرض المنتجات بدون باركود")
        return db.productDao().getProductsWithoutBarcode()
    }

    suspend fun getAllNonEmptyBarcodes(): Set<String> =
        db.productDao().getAllNonEmptyBarcodes().toSet()

    suspend fun assignGeneratedBarcodes(
        assignments: Map<String, String>,
        currentUser: UserEntity?
    ): Int {
        val actor = requireAuthorizedActor(currentUser, Permissions.PRODUCTS_EDIT, "توليد وحفظ باركودات داخلية للمنتجات")
        if (assignments.isEmpty()) return 0
        var updatedCount = 0
        db.withTransaction {
            val now = System.currentTimeMillis()
            val existingBarcodes = db.productDao().getAllNonEmptyBarcodes().toMutableSet()
            for ((productId, rawBarcode) in assignments) {
                val cleaned = rawBarcode.trim()
                if (cleaned.isEmpty()) continue
                if (cleaned in existingBarcodes) {
                    throw DuplicateEntityException("تعارض باركود أثناء الحفظ: $cleaned موجود بالفعل")
                }
                val product = db.productDao().getProductById(productId) ?: continue
                db.productDao().updateProductBarcode(productId, cleaned, maxOf(now, product.updatedAt + 1L))
                existingBarcodes.add(cleaned)
                updatedCount++
            }
            if (updatedCount > 0) {
                db.auditLogDao().insertLog(
                    AuditLogEntity(
                        userId = actor.id,
                        userName = actor.fullName,
                        action = "توليد باركود داخلي للمنتجات",
                        details = "تم توليد وحفظ باركود داخلي لعدد $updatedCount منتج"
                    )
                )
            }
        }
        return updatedCount
    }

    // -------------------------------------------------------------------------
    // Damaged Stock Ledger («رصيد التالف»)
    // -------------------------------------------------------------------------
    private val damagedStockDelegate by lazy { StoreDamagedStockDelegate(db, this) }

    suspend fun markStockDamaged(
        productId: String,
        quantity: Double,
        reason: String,
        notes: String = "",
        currentUser: UserEntity?,
        entryId: String = java.util.UUID.randomUUID().toString(),
        deviceId: String = ""
    ): DamagedStockEntryEntity = damagedStockDelegate.markStockDamaged(
        productId = productId,
        quantity = quantity,
        reason = reason,
        notes = notes,
        currentUser = currentUser,
        entryId = entryId,
        deviceId = deviceId
    )

    suspend fun restoreDamagedStock(
        productId: String,
        quantity: Double,
        notes: String = "",
        sourceEntryId: String? = null,
        currentUser: UserEntity?,
        entryId: String = java.util.UUID.randomUUID().toString(),
        deviceId: String = ""
    ): DamagedStockEntryEntity = damagedStockDelegate.restoreDamagedStock(
        productId = productId,
        quantity = quantity,
        notes = notes,
        sourceEntryId = sourceEntryId,
        currentUser = currentUser,
        entryId = entryId,
        deviceId = deviceId
    )

    suspend fun writeOffDamagedStock(
        productId: String,
        quantity: Double,
        reason: String,
        notes: String = "",
        sourceEntryId: String? = null,
        currentUser: UserEntity?,
        entryId: String = java.util.UUID.randomUUID().toString(),
        deviceId: String = ""
    ): DamagedStockEntryEntity = damagedStockDelegate.writeOffDamagedStock(
        productId = productId,
        quantity = quantity,
        reason = reason,
        notes = notes,
        sourceEntryId = sourceEntryId,
        currentUser = currentUser,
        entryId = entryId,
        deviceId = deviceId
    )

    suspend fun writeOffDirectly(
        productId: String,
        quantity: Double,
        reason: String,
        notes: String = "",
        currentUser: UserEntity?,
        damageEntryId: String = java.util.UUID.randomUUID().toString(),
        writeOffEntryId: String = java.util.UUID.randomUUID().toString(),
        deviceId: String = ""
    ): Pair<DamagedStockEntryEntity, DamagedStockEntryEntity> = damagedStockDelegate.writeOffDirectly(
        productId = productId,
        quantity = quantity,
        reason = reason,
        notes = notes,
        currentUser = currentUser,
        damageEntryId = damageEntryId,
        writeOffEntryId = writeOffEntryId,
        deviceId = deviceId
    )

    fun getDamagedBalancesFlow() = db.damagedStockDao().getDamagedBalancesFlow()
    fun getAllDamagedEntriesFlow() = db.damagedStockDao().getAllEntriesFlow()
    fun getDamagedEntriesForProductFlow(productId: String) = db.damagedStockDao().getEntriesForProductFlow(productId)
    suspend fun getDamagedBalancesSync() = db.damagedStockDao().getDamagedBalancesSync()
    suspend fun getDamagedWriteOffSummaryBetween(startTime: Long, endTime: Long) =
        db.damagedStockDao().getWriteOffSummaryBetweenSync(startTime, endTime)
    fun getDamagedWriteOffSummaryBetweenFlow(startTime: Long, endTime: Long) =
        db.damagedStockDao().getWriteOffSummaryBetween(startTime, endTime)
    suspend fun getDamagedWriteOffByReason(startTime: Long, endTime: Long) =
        db.damagedStockDao().getWriteOffSummaryByReasonSync(startTime, endTime)
    suspend fun getDamagedWriteOffByProduct(startTime: Long, endTime: Long) =
        db.damagedStockDao().getWriteOffSummaryByProductSync(startTime, endTime)

    suspend fun generateUniqueSku(excludeProductId: String? = null): String {
        val existingProducts = db.productDao().getAllProductsList()
        return generateUniqueSku(
            existingProducts = existingProducts,
            deviceIndex = currentDeviceIndex(),
            excludeProductId = excludeProductId
        )
    }

    companion object {
        private const val INITIAL_AUTO_SKU_BASE = 1000L
        val AUTO_SKU_REGEX = Regex("^SKU-(?:D\\d{1,2}-)?\\d{3,}$")
        private val DEVICE0_SKU_SEQ_REGEX = Regex("^sku-(\\d+)$")

        fun generateUniqueSku(
            existingProducts: List<ProductEntity>,
            deviceIndex: Int,
            excludeProductId: String? = null
        ): String {
            val idx = deviceIndex.coerceIn(
                com.example.util.InvoiceNumbering.MIN_DEVICE_INDEX,
                com.example.util.InvoiceNumbering.MAX_DEVICE_INDEX
            )
            val prefix = if (idx == 0) "SKU-" else "SKU-D$idx-"
            val seqRegex = if (idx == 0) {
                DEVICE0_SKU_SEQ_REGEX
            } else {
                Regex("^sku-d$idx-(\\d+)$")
            }

            val occupiedNormalized = HashSet<String>(existingProducts.size)
            var maxSeq = INITIAL_AUTO_SKU_BASE
            for (existing in existingProducts) {
                if (excludeProductId != null && existing.id == excludeProductId) continue
                val norm = DuplicateGuard.normalizeCode(existing.sku)
                if (norm.isEmpty()) continue
                occupiedNormalized.add(norm)
                val match = seqRegex.matchEntire(norm)
                val parsed = match?.groupValues?.get(1)?.toLongOrNull()
                if (parsed != null && parsed in (INITIAL_AUTO_SKU_BASE + 1) until Long.MAX_VALUE && parsed > maxSeq) {
                    maxSeq = parsed
                }
            }

            var candidateSeq = maxSeq + 1L
            while (true) {
                val candidate = "$prefix$candidateSeq"
                if (DuplicateGuard.normalizeCode(candidate) !in occupiedNormalized) {
                    return candidate
                }
                candidateSeq++
            }
        }
    }
}

data class DuplicateBarcodeGroup(
    val barcode: String,
    val products: List<ProductEntity>
)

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
