package com.example.util.reports

import com.example.data.local.AppDatabase
import com.example.data.model.ItemType
import com.example.data.model.Permissions
import com.example.data.model.StoreSettingsEntity
import com.example.data.model.UserEntity
import com.example.data.repository.StoreRepository
import com.example.domain.model.DateRangeBounds
import com.example.domain.model.DateRangeHelper
import com.example.domain.model.DateRangeType
import com.example.util.ProfitCalculator
import com.example.util.ProjectCashCalculator
import com.example.util.round2
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/**
 * مُحمّل بيانات التقارير من نفس استعلامات SQL ومُحسبات التقارير المستخدمة في ReportsScreen
 * لضمان تطابق الأرقام بالقرش بين الشاشة والتقرير المصدّر، مع فرض صلاحيات العرض والتكلفة والربح.
 */
object ReportDataLoader {

    const val DB_KEYSET_PAGE_SIZE = 1000

    fun formatCairoDateTime(millis: Long): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).apply {
            timeZone = DateRangeHelper.CAIRO_TZ
        }
        return sdf.format(Date(millis))
    }

    fun formatCairoDate(millis: Long): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = DateRangeHelper.CAIRO_TZ
        }
        return sdf.format(Date(millis))
    }

    fun formatPeriodRange(bounds: DateRangeBounds): String {
        return if (bounds.type == DateRangeType.ALL_TIME || bounds.startMillis <= 0L && bounds.endMillis >= Long.MAX_VALUE / 2) {
            "جميع الفترات"
        } else {
            "${bounds.label} (${formatCairoDate(bounds.startMillis)} إلى ${formatCairoDate(bounds.endMillis)})"
        }
    }

    suspend fun load(
        db: AppDatabase,
        repository: StoreRepository,
        type: ReportExportType,
        bounds: DateRangeBounds,
        actor: UserEntity?,
        nowMillis: Long = System.currentTimeMillis(),
        onProgress: ((ReportExportProgress) -> Unit)? = null
    ): LoadedReportData {
        // فرض صلاحية تقارير المبيعات داخل طبقة المستودع/المُصدّر (وليس الواجهة فقط)
        val authorizedActor = repository.requireAuthorizedActor(
            actor = actor,
            permission = Permissions.REPORTS_SALES,
            actionName = "تصدير ${type.titleAr}"
        )
        coroutineContext.ensureActive()

        val canViewProfit = authorizedActor.hasPermission(Permissions.REPORTS_PROFIT)
        val canViewCost = authorizedActor.hasPermission(Permissions.PRODUCTS_VIEW_COST)
        val settings = db.storeSettingsDao().getSettings() ?: StoreSettingsEntity()
        val currency = settings.currencySymbol.ifBlank { "ج.م" }
        val start = bounds.startMillis
        val end = bounds.endMillis
        val periodDisplay = formatPeriodRange(bounds)

        onProgress?.invoke(ReportExportProgress(10, "جاري تجميع بيانات ${type.shortTitleAr}..."))

        return when (type) {
            ReportExportType.COMPREHENSIVE_PNL -> {
                val unified = loadUnifiedReport(db, start, end)
                val payments = repository.getSalesPaymentMethodBreakdown(start, end)
                val expByCat = db.expenseDao().getExpensesByCategoryBetweenSync(start, end)
                LoadedReportData(
                    type = type,
                    bounds = bounds,
                    periodDisplayRange = periodDisplay,
                    generatedAtMillis = nowMillis,
                    exportedByName = authorizedActor.fullName.ifBlank { authorizedActor.username },
                    settings = settings,
                    currency = currency,
                    canViewProfit = canViewProfit,
                    canViewCost = canViewCost,
                    unifiedReport = unified,
                    paymentMethodBreakdown = payments,
                    expensesByCategory = expByCat
                )
            }

            ReportExportType.SALES_DETAILED -> {
                val unified = loadUnifiedReport(db, start, end)
                val payments = repository.getSalesPaymentMethodBreakdown(start, end)
                val activeSalesCount = db.saleDao().getSalesCountBetweenSync(start, end)
                val dailyRows = computeDailySalesInCairoTz(db, start, end)
                val productSales = db.saleDao().getProductSalesSummarySync(start, end)
                val categorySales = db.saleDao().getCategorySalesAggregatesSync(start, end)
                val customerSales = db.saleDao().getSalesByCustomerSummarySync(start, end)
                val cashierSales = db.saleDao().getSalesByCashierSummarySync(start, end)
                LoadedReportData(
                    type = type,
                    bounds = bounds,
                    periodDisplayRange = periodDisplay,
                    generatedAtMillis = nowMillis,
                    exportedByName = authorizedActor.fullName.ifBlank { authorizedActor.username },
                    settings = settings,
                    currency = currency,
                    canViewProfit = canViewProfit,
                    canViewCost = canViewCost,
                    unifiedReport = unified,
                    paymentMethodBreakdown = payments,
                    dailySales = dailyRows,
                    productSales = productSales,
                    categorySales = categorySales,
                    customerSales = customerSales,
                    cashierSales = cashierSales,
                    activeSalesCount = activeSalesCount
                )
            }

            ReportExportType.PURCHASES -> {
                val purchases = db.purchaseDao().getPurchasesBetweenSync(start, end)
                LoadedReportData(
                    type = type,
                    bounds = bounds,
                    periodDisplayRange = periodDisplay,
                    generatedAtMillis = nowMillis,
                    exportedByName = authorizedActor.fullName.ifBlank { authorizedActor.username },
                    settings = settings,
                    currency = currency,
                    canViewProfit = canViewProfit,
                    canViewCost = canViewCost,
                    purchases = purchases
                )
            }

            ReportExportType.EXPENSES_AND_INCOMES -> {
                val expenses = db.expenseDao().getExpensesBetweenSync(start, end)
                val expByCat = db.expenseDao().getExpensesByCategoryBetweenSync(start, end)
                val incomes = db.incomeDao().getIncomesBetweenSync(start, end)
                LoadedReportData(
                    type = type,
                    bounds = bounds,
                    periodDisplayRange = periodDisplay,
                    generatedAtMillis = nowMillis,
                    exportedByName = authorizedActor.fullName.ifBlank { authorizedActor.username },
                    settings = settings,
                    currency = currency,
                    canViewProfit = canViewProfit,
                    canViewCost = canViewCost,
                    expenses = expenses,
                    expensesByCategory = expByCat,
                    incomes = incomes
                )
            }

            ReportExportType.RETURNS -> {
                val voidedPurchaseReturnIds = db.returnDao().getVoidedPurchaseReturnIds().toSet()
                val returns = db.returnDao().getReturnsBetweenSync(start, end)
                    .filterNot { it.type == com.example.data.model.ReturnType.PURCHASE_RETURN.name && it.id in voidedPurchaseReturnIds }
                LoadedReportData(
                    type = type,
                    bounds = bounds,
                    periodDisplayRange = periodDisplay,
                    generatedAtMillis = nowMillis,
                    exportedByName = authorizedActor.fullName.ifBlank { authorizedActor.username },
                    settings = settings,
                    currency = currency,
                    canViewProfit = canViewProfit,
                    canViewCost = canViewCost,
                    returns = returns
                )
            }

            ReportExportType.INVENTORY_AND_LOW_STOCK -> {
                val products = db.productDao().getAllProductsList()
                val categories = db.categoryDao().getAllCategoriesList().associate { it.id to it.name }
                val reservedMap = db.orderDao().getReservedStockByProductSync()
                    .associate { it.productId to it.reservedQty }
                val damagedMap = db.damagedStockDao().getDamagedBalancesSync()
                    .associateBy { it.productId }

                val showCost = canViewCost && canViewProfit
                var damagedTotalQty = 0.0
                var damagedTotalCost = 0.0
                val inventoryRows = products
                    .filter { it.isActive && it.itemType != ItemType.SERVICE.name }
                    .sortedBy { it.name.lowercase(Locale.getDefault()) }
                    .map { p ->
                        val physical = round2(p.currentStock)
                        val reserved = round2(reservedMap[p.id] ?: 0.0)
                        val available = round2(physical - reserved)
                        val isLow = available <= p.minStock
                        val dmgRow = damagedMap[p.id]
                        val dmgSummary = com.example.data.repository.DamagedProductSummary.fromRaw(
                            productId = p.id,
                            rawQty = dmgRow?.rawBalance ?: 0.0,
                            rawValue = dmgRow?.damagedValueRaw ?: 0.0,
                            fallbackUnitCost = p.buyPrice
                        )
                        if (dmgSummary.damagedQty > 0.0) {
                            damagedTotalQty += dmgSummary.damagedQty
                            damagedTotalCost += dmgSummary.valueAtCost
                        }
                        val costVal = if (showCost) {
                            round2(maxOf(0.0, physical) * p.buyPrice)
                        } else {
                            null
                        }
                        val retailVal = round2(maxOf(0.0, physical) * p.sellPrice)
                        InventoryReportRow(
                            product = p,
                            categoryName = p.categoryId?.let { categories[it] } ?: "بدون تصنيف",
                            physicalStock = physical,
                            reservedStock = reserved,
                            availableStock = available,
                            isLowStock = isLow,
                            costValue = costVal,
                            retailValue = retailVal,
                            damagedPendingQty = dmgSummary.damagedQty,
                            damagedPendingCostValue = if (showCost) dmgSummary.valueAtCost else null
                        )
                    }
                val lowRows = inventoryRows.filter { it.isLowStock }

                LoadedReportData(
                    type = type,
                    bounds = bounds,
                    periodDisplayRange = periodDisplay,
                    generatedAtMillis = nowMillis,
                    exportedByName = authorizedActor.fullName.ifBlank { authorizedActor.username },
                    settings = settings,
                    currency = currency,
                    canViewProfit = canViewProfit,
                    canViewCost = canViewCost,
                    inventoryRows = inventoryRows,
                    lowStockRows = lowRows,
                    damagedPendingTotalQty = round2(damagedTotalQty),
                    damagedPendingTotalCostValue = if (showCost) round2(damagedTotalCost) else null
                )
            }

            ReportExportType.PARTIES_BALANCES_AND_AGING -> {
                val customers = db.customerDao().getAllCustomersList()
                val suppliers = db.supplierDao().getAllSuppliersList()
                val openCreditSales = db.saleDao().getAllOpenCreditSalesForAgingSync()
                val agingRows = buildCustomerAgingRows(customers, openCreditSales, nowMillis)
                LoadedReportData(
                    type = type,
                    bounds = bounds,
                    periodDisplayRange = periodDisplay,
                    generatedAtMillis = nowMillis,
                    exportedByName = authorizedActor.fullName.ifBlank { authorizedActor.username },
                    settings = settings,
                    currency = currency,
                    canViewProfit = canViewProfit,
                    canViewCost = canViewCost,
                    customers = customers,
                    suppliers = suppliers,
                    customerAgingRows = agingRows
                )
            }

            ReportExportType.ACCOUNTS_AND_CASH_RECONCILIATION -> {
                val accounts = db.accountDao().getAllAccountsList()
                val accountNameMap = accounts.associate { it.id to it.name }
                val actualBalance = round2(accounts.sumOf { it.balance })

                val cumMap = db.accountDao().getCumulativeTotalsByTypeUntilSync(end)
                    .associate { it.type to it.total }
                val allTimeMap = db.accountDao().getCumulativeTotalsByTypeUntilSync(Long.MAX_VALUE)
                    .associate { it.type to it.total }
                val periodMap = db.accountDao().getPeriodTotalsByTypeSync(start, end)
                    .associate { it.type to it.total }

                val cumCash = ProjectCashCalculator.calculateCumulative(cumMap)
                val allTimeCash = ProjectCashCalculator.calculateCumulative(allTimeMap)
                val periodCash = ProjectCashCalculator.calculatePeriod(periodMap)
                val recon = ProjectCashCalculator.reconcile(
                    actualAccountsBalance = actualBalance,
                    periodExpectedCash = cumCash.expectedProjectCash,
                    allTimeExpectedCash = allTimeCash.expectedProjectCash,
                    transferIn = allTimeCash.transferIn,
                    transferOut = allTimeCash.transferOut
                )
                val txs = db.accountDao().getTransactionsBetweenSync(start, end)

                LoadedReportData(
                    type = type,
                    bounds = bounds,
                    periodDisplayRange = periodDisplay,
                    generatedAtMillis = nowMillis,
                    exportedByName = authorizedActor.fullName.ifBlank { authorizedActor.username },
                    settings = settings,
                    currency = currency,
                    canViewProfit = canViewProfit,
                    canViewCost = canViewCost,
                    accounts = accounts,
                    accountNameMap = accountNameMap,
                    cumulativeCash = cumCash,
                    periodCash = periodCash,
                    cashReconciliation = recon,
                    transactions = txs
                )
            }

            ReportExportType.DAMAGED_AND_WRITEOFF -> {
                val showCost = canViewCost && canViewProfit
                val entries = db.damagedStockDao().getEntriesBetweenSync(start, end)
                val byReason = db.damagedStockDao().getWriteOffSummaryByReasonSync(start, end)
                val byProduct = db.damagedStockDao().getWriteOffSummaryByProductSync(start, end)
                val writeOffSummary = db.damagedStockDao().getWriteOffSummaryBetweenSync(start, end)
                val productsById = db.productDao().getAllProductsList().associateBy { it.id }
                val balances = db.damagedStockDao().getDamagedBalancesSync()
                var pendingQty = 0.0
                var pendingCost = 0.0
                balances.forEach { row ->
                    val s = com.example.data.repository.DamagedProductSummary.fromRaw(
                        row.productId, row.rawBalance, row.damagedValueRaw, productsById[row.productId]?.buyPrice ?: 0.0
                    )
                    if (s.damagedQty > 0.0) {
                        pendingQty += s.damagedQty
                        pendingCost += s.valueAtCost
                    }
                }
                val damageImageCounts = db.mediaDao()
                    .getOwnerMediaCounts(com.example.data.model.MediaOwnerType.DAMAGE.name)
                    .associate { it.ownerId to it.docCount }
                LoadedReportData(
                    type = type,
                    bounds = bounds,
                    periodDisplayRange = periodDisplay,
                    generatedAtMillis = nowMillis,
                    exportedByName = authorizedActor.fullName.ifBlank { authorizedActor.username },
                    settings = settings,
                    currency = currency,
                    canViewProfit = canViewProfit,
                    canViewCost = canViewCost,
                    damagedEntries = entries,
                    damagedWriteOffByReason = byReason,
                    damagedWriteOffByProduct = byProduct,
                    damagedWriteOffSummary = writeOffSummary,
                    damagedPendingTotalQty = round2(pendingQty),
                    damagedPendingTotalCostValue = if (showCost) round2(pendingCost) else null,
                    damagedImageCounts = damageImageCounts
                )
            }
        }
    }

    private suspend fun loadUnifiedReport(
        db: AppDatabase,
        start: Long,
        end: Long
    ): com.example.domain.model.UnifiedFinancialReport {
        val writeOff = db.damagedStockDao().getWriteOffSummaryBetweenSync(start, end)
        return ProfitCalculator.fromSqlAggregates(
            salesAgg = db.saleDao().getSalesPeriodAggregateSync(start, end),
            cogsAgg = db.saleDao().getSaleItemsCogsAggregateSync(start, end),
            returnsSummary = db.returnDao().getReturnsPeriodSummarySync(start, end),
            returnItemsAgg = db.returnDao().getReturnItemsPeriodAggregateSync(start, end),
            expensesSummary = db.expenseDao().getExpensesPeriodSummarySync(start, end),
            incomesSummary = db.incomeDao().getIncomesPeriodSummarySync(start, end),
            damagedWriteOffLoss = writeOff.totalLoss,
            damagedWriteOffCount = writeOff.entryCount
        )
    }

    /**
     * يحسب مبيعات كل يوم وفق تقويم القاهرة (Africa/Cairo) بما يراعي التوقيت الصيفي/الشتوي بدقة.
     */
    private suspend fun computeDailySalesInCairoTz(
        db: AppDatabase,
        start: Long,
        end: Long
    ): List<DailySalesReportRow> {
        val tzOffsetAtStart = DateRangeHelper.CAIRO_TZ.getOffset(
            if (start > 0L) start else System.currentTimeMillis()
        ).toLong()
        val tzOffsetAtEnd = DateRangeHelper.CAIRO_TZ.getOffset(
            if (end < Long.MAX_VALUE / 2) end else System.currentTimeMillis()
        ).toLong()

        // المسار السريع بـ SQL GROUP BY عندما يكون فارق التوقيت ثابتاً خلال الفترة
        if (tzOffsetAtStart == tzOffsetAtEnd) {
            val sqlRows = db.saleDao().getDailySalesAggregatesSync(start, end, tzOffsetAtStart)
            return sqlRows.map { row ->
                val dayStartUtc = row.dayBucket * 86_400_000L - tzOffsetAtStart + 43_200_000L
                DailySalesReportRow(
                    dateLabel = formatCairoDate(dayStartUtc),
                    invoiceCount = row.invoiceCount,
                    grossSales = round2(row.grossSales),
                    finalSales = round2(row.finalSales)
                )
            }
        }

        // مسار دقيق يتعامل مع انتقال التوقيت الصيفي/الشتوي في القاهرة بدون تحميل كامل في الذاكرة
        val buckets = linkedMapOf<String, MutableDailyAcc>()
        var lastCreatedAt = Long.MIN_VALUE
        var lastId = ""
        val cal = Calendar.getInstance(DateRangeHelper.CAIRO_TZ)
        while (true) {
            coroutineContext.ensureActive()
            val page = db.saleDao().getActiveSalesBetweenKeysetPage(
                startTime = start,
                endTime = end,
                lastCreatedAt = lastCreatedAt,
                lastId = lastId,
                limit = DB_KEYSET_PAGE_SIZE
            )
            if (page.isEmpty()) break
            for (sale in page) {
                cal.timeInMillis = sale.createdAt
                val key = String.format(
                    Locale.US,
                    "%04d-%02d-%02d",
                    cal.get(Calendar.YEAR),
                    cal.get(Calendar.MONTH) + 1,
                    cal.get(Calendar.DAY_OF_MONTH)
                )
                val acc = buckets.getOrPut(key) { MutableDailyAcc() }
                acc.count++
                acc.gross += (sale.finalAmount - sale.taxAmount)
                acc.finalTotal += sale.finalAmount
            }
            val last = page.last()
            lastCreatedAt = last.createdAt
            lastId = last.id
            if (page.size < DB_KEYSET_PAGE_SIZE) break
        }
        return buckets.entries.sortedBy { it.key }.map { (dateStr, acc) ->
            DailySalesReportRow(
                dateLabel = dateStr,
                invoiceCount = acc.count,
                grossSales = round2(acc.gross),
                finalSales = round2(acc.finalTotal)
            )
        }
    }

    private class MutableDailyAcc(
        var count: Int = 0,
        var gross: Double = 0.0,
        var finalTotal: Double = 0.0
    )

    private fun buildCustomerAgingRows(
        customers: List<com.example.data.model.CustomerEntity>,
        openSales: List<com.example.data.model.SaleEntity>,
        nowMillis: Long
    ): List<CustomerAgingRow> {
        val salesByCust = openSales.groupBy { it.customerId ?: "" }
        val dayMs = 86_400_000L
        return customers
            .filter { it.balance > 0.005 || !salesByCust[it.id].isNullOrEmpty() }
            .sortedByDescending { it.balance }
            .map { c ->
                val list = salesByCust[c.id].orEmpty()
                var b0 = 0.0
                var b31 = 0.0
                var b61 = 0.0
                var b90 = 0.0
                for (sale in list) {
                    val rem = sale.effectiveRemaining
                    if (rem <= 0.001) continue
                    val refTime = sale.dueDate ?: sale.createdAt
                    val ageDays = ((nowMillis - refTime).coerceAtLeast(0L) / dayMs).toInt()
                    when {
                        ageDays <= 30 -> b0 += rem
                        ageDays <= 60 -> b31 += rem
                        ageDays <= 90 -> b61 += rem
                        else -> b90 += rem
                    }
                }
                CustomerAgingRow(
                    customerId = c.id,
                    customerName = c.name,
                    phone = c.phone,
                    currentBalance = round2(c.balance),
                    bucket0To30 = round2(b0),
                    bucket31To60 = round2(b31),
                    bucket61To90 = round2(b61),
                    bucketOver90 = round2(b90),
                    openInvoicesCount = list.size
                )
            }
    }
}
