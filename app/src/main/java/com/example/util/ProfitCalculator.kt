package com.example.util

import com.example.data.model.*

/**
 * Pure, isolated, single source of truth for all sales, COGS, tax, and profit calculations.
 * Used by ReportsScreen, DashboardScreen, and Excel export without duplication.
 */
data class ProfitReportData(
    val grossSales: Double,            // إجمالي المبيعات قبل الضريبة (finalAmount - taxAmount)
    val periodReturnsNet: Double,      // صافي المرتجعات قبل الضريبة للفترة
    val priorPeriodReturnsNet: Double, // مرتجعات فواتير فترات سابقة
    val netRevenue: Double,            // صافي الإيرادات التجارية (grossSales - periodReturnsNet)
    val taxLiability: Double,          // ضريبة القيمة المضافة كالتزام (الضريبة المحصلة - ضريبة المرتجع)
    val soldCogs: Double,              // تكلفة البضاعة المباعة الأصلية
    val returnedCogs: Double,          // تكلفة البضاعة المرتجعة (حسب تكلفة وقت البيع ReturnItem.unitCost)
    val netCogs: Double,               // صافي تكلفة البضاعة المباعة (soldCogs - returnedCogs)
    val grossProfit: Double,           // مجمل الربح التجاري (netRevenue - netCogs)
    val operatingExpenses: Double,     // المصروفات التشغيلية
    val otherIncomes: Double,          // الإيرادات التشغيلية الأخرى
    val netProfit: Double,             // صافي الربح النهائي (grossProfit + otherIncomes - operatingExpenses)
    val totalCashSales: Double,        // التحصيل النقدي للمبيعات
    val totalCreditSales: Double,      // المبيعات الآجلة (المتبقي كدين)
    val invoiceCount: Int,
    val returnCount: Int,
    val hasMissingCost: Boolean,       // هل توجد أصناف بيعت بتكلفة شراء غير مسجلة (0)
    val damagedWriteOffLoss: Double = 0.0,
    val damagedWriteOffCount: Int = 0
)

object ProfitCalculator {

    fun calculate(
        periodSales: List<SaleEntity>,
        periodSaleItems: List<SaleItemEntity>,
        periodReturns: List<ReturnEntity>,
        periodReturnItems: List<ReturnItemEntity>,
        periodExpenses: List<ExpenseEntity>,
        periodIncomes: List<IncomeEntity>,
        products: List<ProductEntity> = emptyList(),
        periodStartTime: Long = 0L,
        periodEndTime: Long = Long.MAX_VALUE,
        precomputedProductsById: Map<String, ProductEntity>? = null,
        damagedWriteOffLoss: Double = 0.0,
        damagedWriteOffCount: Int = 0
    ): ProfitReportData {
        val productsById = precomputedProductsById ?: products.associateBy { it.id }
        val activeSales = periodSales.filter { it.status != SaleStatus.VOIDED.name }
        val saleReturns = periodReturns.filter { it.type == ReturnType.SALE_RETURN.name }
        val nonSaleReturnIds = periodReturns.filter { it.type != ReturnType.SALE_RETURN.name }.mapTo(HashSet()) { it.id }
        val saleReturnItems = if (nonSaleReturnIds.isEmpty()) {
            periodReturnItems
        } else {
            periodReturnItems.filter { it.returnId !in nonSaleReturnIds }
        }
        val invoiceCount = activeSales.size
        val returnCount = saleReturns.size

        // 1. Gross Sales (Net of Tax)
        // Revenue = finalAmount - taxAmount
        var grossSalesSum = 0.0
        var totalTaxCollected = 0.0
        var totalCash = 0.0
        var totalCredit = 0.0

        for (sale in activeSales) {
            val netSale = sale.finalAmount - sale.taxAmount
            grossSalesSum += netSale
            totalTaxCollected += sale.taxAmount
            val useLegacyFallback = sale.paidAtSale == 0.0 && sale.creditAtSale == 0.0 && sale.finalAmount > 0.0
            totalCash += if (useLegacyFallback) sale.paidAmount else sale.paidAtSale
            totalCredit += if (useLegacyFallback) sale.remainingAmount else sale.creditAtSale
        }

        // 2. Returns Calculations (SALE_RETURN only — purchase returns do not affect sales revenue/COGS directly)
        var returnsNetSum = 0.0
        var returnTaxSum = 0.0
        var priorPeriodReturnsNet = 0.0

        for (retItem in saleReturnItems) {
            val itemNet = retItem.subtotal - retItem.taxPortion
            returnsNetSum += itemNet
            returnTaxSum += retItem.taxPortion
        }

        // Separate prior period returns: check if original invoice created before periodStartTime
        val originalInvoiceMap = activeSales.associateBy { it.id }
        for (ret in saleReturns) {
            val orig = originalInvoiceMap[ret.originalInvoiceId]
            if (orig == null && periodStartTime > 0L) {
                // Return belongs to an invoice from a prior period
                val retItemsForThis = saleReturnItems.filter { it.returnId == ret.id }
                val netForRet = retItemsForThis.sumOf { it.subtotal - it.taxPortion }
                priorPeriodReturnsNet += if (netForRet > 0.0) netForRet else ret.totalAmount
            }
        }

        // Net Revenue without VAT (NO coerceAtLeast to allow spotting negative discrepancies)
        val netRevenue = round2(grossSalesSum - returnsNetSum)
        val taxLiability = round2(totalTaxCollected - returnTaxSum)

        // 3. Exact COGS (Cost of Goods Sold) for non-voided sales
        var soldCostSum = 0.0
        var hasMissing = false
        val activeSaleIds = activeSales.mapTo(HashSet(activeSales.size)) { it.id }
        val activeSaleItems = if (periodSales.isEmpty()) {
            periodSaleItems
        } else {
            periodSaleItems.filter { it.saleId in activeSaleIds }
        }

        for (item in activeSaleItems) {
            val unitCost = if (item.buyCost > 0.0) {
                item.buyCost
            } else {
                val prod = productsById[item.productId]
                if (prod != null && prod.buyPrice > 0.0) prod.buyPrice else 0.0
            }

            if (unitCost > 0.0) {
                soldCostSum += unitCost * item.quantity
            } else if (item.itemType == ItemType.PRODUCT.name) {
                hasMissing = true
            }
        }

        // 4. Returned COGS using snapshot unitCost from ReturnItem (SALE_RETURN only)
        var returnedCostSum = 0.0
        for (retItem in saleReturnItems) {
            val unitCost = if (retItem.unitCost > 0.0) {
                retItem.unitCost
            } else {
                val prod = productsById[retItem.productId]
                prod?.buyPrice ?: 0.0
            }
            returnedCostSum += unitCost * retItem.quantity
        }

        val netCogs = round2(soldCostSum - returnedCostSum)
        val grossProfit = round2(netRevenue - netCogs)

        // 5. Operating Expenses, Other Incomes & Damaged Write-Off Losses
        val expensesSum = round2(periodExpenses.sumOf { it.amount })
        val incomesSum = round2(periodIncomes.sumOf { it.amount })
        val writeOffLoss = round2(damagedWriteOffLoss.coerceAtLeast(0.0))
        val netProfit = round2(grossProfit + incomesSum - expensesSum - writeOffLoss)

        return ProfitReportData(
            grossSales = round2(grossSalesSum),
            periodReturnsNet = round2(returnsNetSum),
            priorPeriodReturnsNet = round2(priorPeriodReturnsNet),
            netRevenue = netRevenue,
            taxLiability = taxLiability,
            soldCogs = round2(soldCostSum),
            returnedCogs = round2(returnedCostSum),
            netCogs = netCogs,
            grossProfit = grossProfit,
            operatingExpenses = expensesSum,
            otherIncomes = incomesSum,
            netProfit = netProfit,
            totalCashSales = round2(totalCash),
            totalCreditSales = round2(totalCredit),
            invoiceCount = invoiceCount,
            returnCount = returnCount,
            hasMissingCost = hasMissing,
            damagedWriteOffLoss = writeOffLoss,
            damagedWriteOffCount = damagedWriteOffCount
        )
    }

    fun calculateUnifiedReport(
        sales: List<SaleEntity>,
        saleItems: List<SaleItemEntity>,
        returns: List<ReturnEntity>,
        returnItems: List<ReturnItemEntity>,
        expenses: List<ExpenseEntity>,
        incomes: List<IncomeEntity>,
        products: List<ProductEntity>,
        startTime: Long = 0L,
        endTime: Long = Long.MAX_VALUE
    ): com.example.domain.model.UnifiedFinancialReport {
        val productsById = products.associateBy { it.id }
        val filteredSales = sales.filter { it.createdAt in startTime..endTime }
        val filteredSaleIds = filteredSales.map { it.id }.toSet()
        val filteredSaleItems = saleItems.filter { it.saleId in filteredSaleIds }

        val filteredReturns = returns.filter {
            it.createdAt in startTime..endTime && it.type == ReturnType.SALE_RETURN.name
        }
        val filteredReturnIds = filteredReturns.map { it.id }.toSet()
        val filteredReturnItems = returnItems.filter { it.returnId in filteredReturnIds }

        val filteredExpenses = expenses.filter { it.date in startTime..endTime }
        val filteredIncomes = incomes.filter { it.date in startTime..endTime }

        val reportData = calculate(
            periodSales = filteredSales,
            periodSaleItems = filteredSaleItems,
            periodReturns = filteredReturns,
            periodReturnItems = filteredReturnItems,
            periodExpenses = filteredExpenses,
            periodIncomes = filteredIncomes,
            products = products,
            periodStartTime = startTime,
            periodEndTime = endTime,
            precomputedProductsById = productsById
        )

        val margin = if (reportData.netRevenue > 0.0) {
            round2((reportData.grossProfit / reportData.netRevenue) * 100.0)
        } else 0.0

        return com.example.domain.model.UnifiedFinancialReport(
            grossSales = reportData.grossSales,
            returnsTotal = reportData.periodReturnsNet,
            netSales = reportData.netRevenue,
            totalCost = reportData.netCogs,
            grossProfit = reportData.grossProfit,
            expensesTotal = reportData.operatingExpenses,
            otherIncomeTotal = reportData.otherIncomes,
            netProfit = reportData.netProfit,
            taxCollected = reportData.taxLiability,
            totalMarginPercent = margin,
            cashSales = reportData.totalCashSales,
            creditSales = reportData.totalCreditSales,
            invoiceCount = reportData.invoiceCount,
            returnCount = reportData.returnCount,
            hasMissingCost = reportData.hasMissingCost
        )
    }

    /**
     * Builds the exact same UnifiedFinancialReport from lightweight SQLite aggregate rows
     * without loading sales, sale_items, returns, expenses, incomes, or products into JVM RAM.
     */
    fun fromSqlAggregates(
        salesAgg: com.example.data.local.dao.SalesPeriodAggregate,
        cogsAgg: com.example.data.local.dao.SaleItemsCogsAggregate,
        returnsSummary: com.example.data.local.dao.ReturnsPeriodSummary,
        returnItemsAgg: com.example.data.local.dao.ReturnItemsPeriodAggregate,
        expensesSummary: com.example.data.local.dao.PeriodAmountCount,
        incomesSummary: com.example.data.local.dao.PeriodAmountCount,
        damagedWriteOffLoss: Double = 0.0,
        damagedWriteOffCount: Int = 0
    ): com.example.domain.model.UnifiedFinancialReport {
        val grossSales = round2(salesAgg.grossSales)
        val returnsNet = round2(returnItemsAgg.returnsNetSum)
        val netRevenue = round2(salesAgg.grossSales - returnItemsAgg.returnsNetSum)
        val taxLiability = round2(salesAgg.totalTaxCollected - returnItemsAgg.returnTaxSum)
        val netCogs = round2(cogsAgg.soldCogs - returnItemsAgg.returnedCogs)
        val grossProfit = round2(netRevenue - netCogs)
        val expensesSum = round2(expensesSummary.total)
        val incomesSum = round2(incomesSummary.total)
        val writeOffLoss = round2(damagedWriteOffLoss.coerceAtLeast(0.0))
        val netProfit = round2(grossProfit + incomesSum - expensesSum - writeOffLoss)
        val margin = if (netRevenue > 0.0) {
            round2((grossProfit / netRevenue) * 100.0)
        } else 0.0

        return com.example.domain.model.UnifiedFinancialReport(
            grossSales = grossSales,
            returnsTotal = returnsNet,
            netSales = netRevenue,
            totalCost = netCogs,
            grossProfit = grossProfit,
            expensesTotal = expensesSum,
            otherIncomeTotal = incomesSum,
            netProfit = netProfit,
            taxCollected = taxLiability,
            totalMarginPercent = margin,
            cashSales = round2(salesAgg.totalCashSales),
            creditSales = round2(salesAgg.totalCreditSales),
            invoiceCount = salesAgg.invoiceCount,
            returnCount = returnsSummary.returnCount,
            hasMissingCost = cogsAgg.hasMissingCostFlag != 0,
            damagedWriteOffLoss = writeOffLoss,
            damagedWriteOffCount = damagedWriteOffCount
        )
    }
}
