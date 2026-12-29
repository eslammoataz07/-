package com.example.ui.screens

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.dao.*
import com.example.data.model.*
import com.example.domain.model.DateRangeBounds
import com.example.domain.model.DateRangeHelper
import com.example.domain.model.DateRangeType
import com.example.domain.model.UnifiedFinancialReport
import com.example.data.repository.DamagedProductSummary
import com.example.ui.CapitalSnapshot
import com.example.ui.MainViewModel
import com.example.util.CashReconciliationReport
import com.example.util.PaymentMethodReportRow
import com.example.util.PeriodCashSummary
import com.example.util.ProjectCashCalculator
import com.example.util.ProjectCashSummary
import com.example.util.reports.ReportExportCoordinator
import com.example.util.reports.ReportExportFormat
import com.example.util.reports.ReportExportProgress
import com.example.util.reports.ReportExportRequest
import com.example.util.reports.ReportExportResult
import com.example.util.reports.ReportExportType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.concurrent.atomic.AtomicBoolean

data class ReportsPermissions(
    val currentUser: UserEntity? = null,
    val canViewSalesReports: Boolean = false,
    val canViewProfit: Boolean = false,
    val canViewCost: Boolean = false,
    val canManagePersonalTx: Boolean = false
)

@Stable
class ReportsPeriodState(
    initialPeriod: ReportPeriod = ReportPeriod.THIS_MONTH,
    initialStart: Long = defaultStartOfTodayCairo(),
    initialEnd: Long = defaultEndOfTodayCairo()
) {
    var selectedPeriod by mutableStateOf(initialPeriod)
    var customStartDate by mutableLongStateOf(initialStart)
    var customEndDate by mutableLongStateOf(initialEnd)

    val dateRangeType: DateRangeType
        get() = when (selectedPeriod) {
            ReportPeriod.TODAY -> DateRangeType.TODAY
            ReportPeriod.YESTERDAY -> DateRangeType.YESTERDAY
            ReportPeriod.THIS_WEEK -> DateRangeType.THIS_WEEK
            ReportPeriod.THIS_MONTH -> DateRangeType.THIS_MONTH
            ReportPeriod.THIS_YEAR -> DateRangeType.THIS_YEAR
            ReportPeriod.CUSTOM -> DateRangeType.CUSTOM
        }

    fun currentBounds(): DateRangeBounds = DateRangeHelper.getBounds(
        type = dateRangeType,
        customStart = customStartDate,
        customEnd = customEndDate
    )

    fun updateCustomStart(selected: Long) {
        customStartDate = selected
        if (customEndDate < selected) {
            customEndDate = selected
        }
    }

    fun updateCustomEnd(selected: Long) {
        customEndDate = selected
        if (customStartDate > selected) {
            customStartDate = selected
        }
    }
}

@Stable
class ReportsDialogState {
    var showMoreDetails by mutableStateOf(false)
    var activeHelpTopic by mutableStateOf<SimpleSummaryHelpTopic?>(null)
    var showInvoicesList by mutableStateOf(false)
    var selectedSaleForDetails by mutableStateOf<SaleEntity?>(null)
    var selectedTopItemForDetails by mutableStateOf<TopItemSummary?>(null)
    var showCustomerDebts by mutableStateOf(false)
    var showSupplierDebts by mutableStateOf(false)
    var showLowStockType by mutableStateOf<String?>(null) // "PRODUCT" or "MATERIAL"
    var selectedExpenseCategory by mutableStateOf<String?>(null)
    var showProfitDetails by mutableStateOf(false)
    var showCashAudit by mutableStateOf(false)
    var showAddPersonalTx by mutableStateOf(false)
    var showExpectedCashDetails by mutableStateOf(false)
    var showCashReconciliation by mutableStateOf(false)
    var selectedSalesCustomerTypeFilter by mutableStateOf("ALL")
}

@Stable
class ReportsExportState(
    private val viewModel: MainViewModel,
    private val context: Context,
    private val scope: CoroutineScope
) {
    var showPicker by mutableStateOf(false)
    var progress by mutableStateOf<ReportExportProgress?>(null)
    var completedResult by mutableStateOf<ReportExportResult?>(null)
    var activeJob by mutableStateOf<Job?>(null)
    var cancelFlag by mutableStateOf<AtomicBoolean?>(null)

    fun startExport(reportType: ReportExportType, format: ReportExportFormat, bounds: DateRangeBounds) {
        showPicker = false
        val flag = AtomicBoolean(false)
        cancelFlag = flag
        progress = ReportExportProgress(5, "جاري بدء التصدير...")
        activeJob = scope.launch {
            try {
                val res = viewModel.exportManualReport(
                    context = context,
                    request = ReportExportRequest(
                        type = reportType,
                        format = format,
                        bounds = bounds
                    ),
                    isCancelled = flag,
                    onProgress = { prog -> progress = prog }
                )
                progress = null
                completedResult = res
            } catch (_: CancellationException) {
                progress = null
                Toast.makeText(context, "تم إلغاء التصدير", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                progress = null
                Toast.makeText(context, e.message ?: "تعذر تصدير التقرير", Toast.LENGTH_LONG).show()
            } finally {
                activeJob = null
                cancelFlag = null
            }
        }
    }

    fun cancelActiveExport() {
        cancelFlag?.set(true)
        activeJob?.cancel()
    }
}

data class ReportsCashData(
    val isCumulativeLoaded: Boolean,
    val cumCashSummary: ProjectCashSummary,
    val allTimeCashSummary: ProjectCashSummary,
    val cashReconciliation: CashReconciliationReport,
    val periodCashSummary: PeriodCashSummary,
    val recentPersonalTransactions: List<FinancialTransactionEntity>
)

data class ReportsPeriodMetrics(
    val bounds: DateRangeBounds,
    val returnsSummary: ReturnsPeriodSummary,
    val expensesSummary: PeriodAmountCount,
    val incomesSummary: PeriodAmountCount,
    val unifiedReportState: UnifiedFinancialReport?,
    val topSellingItems: List<TopItemSummary>,
    val expensesByCategory: List<Pair<String, Double>>
) {
    val isReportLoaded: Boolean get() = unifiedReportState != null
    val unifiedReport: UnifiedFinancialReport get() = unifiedReportState ?: UnifiedFinancialReport()
    val isPeriodEmpty: Boolean
        get() = unifiedReport.invoiceCount == 0 &&
            expensesSummary.count == 0 &&
            returnsSummary.saleReturnsCount == 0
}

data class ReportsBreakdowns(
    val paymentMethodBreakdown: List<PaymentMethodReportRow> = emptyList(),
    val salesByCustomerType: List<CustomerTypeSalesSummaryRow> = emptyList(),
    val salesByPriceTier: List<PriceTierSalesSummaryRow> = emptyList(),
    val damagedWriteOffSummary: DamagedWriteOffSummary = DamagedWriteOffSummary(0.0, 0, 0.0),
    val damagedWriteOffByReason: List<DamagedWriteOffByReasonRow> = emptyList(),
    val damagedWriteOffByProduct: List<DamagedWriteOffByProductRow> = emptyList(),
    val saleReturnsByReason: List<SaleReturnByReasonRow> = emptyList()
)

data class ReportsCatalogData(
    val accounts: List<AccountEntity>,
    val products: List<ProductEntity>,
    val categories: List<CategoryEntity>,
    val allCustomers: List<CustomerEntity>,
    val customersWithDebt: List<CustomerEntity>,
    val suppliers: List<SupplierEntity>,
    val suppliersWithDebt: List<SupplierEntity>,
    val allActiveCatalog: List<ProductEntity>,
    val lowStockProducts: List<ProductEntity>,
    val lowStockMaterials: List<ProductEntity>,
    val reservedStockMap: Map<String, Double>,
    val damagedBalancesMap: Map<String, DamagedProductSummary>
)

data class ReportsDataState(
    val settings: StoreSettingsEntity?,
    val currency: String,
    val capitalSnapshot: CapitalSnapshot?,
    val totalCustDebt: Double,
    val totalSuppDebt: Double,
    val cash: ReportsCashData,
    val metrics: ReportsPeriodMetrics,
    val breakdowns: ReportsBreakdowns,
    val catalog: ReportsCatalogData
)

@Composable
fun rememberReportsPermissions(viewModel: MainViewModel): ReportsPermissions {
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    return remember(currentUser) {
        ReportsPermissions(
            currentUser = currentUser,
            canViewSalesReports = currentUser?.hasPermission(Permissions.REPORTS_SALES) == true,
            canViewProfit = currentUser?.hasPermission(Permissions.REPORTS_PROFIT) == true,
            canViewCost = currentUser?.hasPermission(Permissions.PRODUCTS_VIEW_COST) == true,
            canManagePersonalTx = currentUser?.hasPermission(Permissions.ACCOUNTS_TRANSFER) == true
        )
    }
}

@Composable
fun rememberReportsPeriodState(): ReportsPeriodState = remember { ReportsPeriodState() }

@Composable
fun rememberReportsDialogState(): ReportsDialogState = remember { ReportsDialogState() }

@Composable
fun rememberReportsExportState(
    viewModel: MainViewModel,
    context: Context,
    scope: CoroutineScope
): ReportsExportState = remember(viewModel, context, scope) {
    ReportsExportState(viewModel, context, scope)
}

@Composable
fun rememberReportsSaveSafLauncher(
    exportState: ReportsExportState,
    context: Context,
    scope: CoroutineScope
) = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.CreateDocument("*/*")
) { uri ->
    val pending = exportState.completedResult
    if (uri != null && pending != null) {
        scope.launch {
            val ok = ReportExportCoordinator.copyFileToSafUri(context, pending.file, uri)
            Toast.makeText(
                context,
                if (ok) "تم حفظ التقرير في الجهاز بنجاح" else "تعذر حفظ الملف",
                Toast.LENGTH_SHORT
            ).show()
        }
    }
}

@Composable
fun rememberReportsData(
    viewModel: MainViewModel,
    periodState: ReportsPeriodState,
    showMoreDetails: Boolean
): ReportsDataState {
    val bounds = remember(
        periodState.selectedPeriod,
        periodState.customStartDate,
        periodState.customEndDate
    ) { periodState.currentBounds() }

    val boundsFlow = remember { MutableStateFlow(bounds) }
    LaunchedEffect(bounds) { boundsFlow.value = bounds }

    val settings by viewModel.storeSettings.collectAsStateWithLifecycle()
    val capitalSnapshot by viewModel.capitalSnapshot.collectAsStateWithLifecycle()
    val totalCustDebt by viewModel.totalCustomerDebt.collectAsStateWithLifecycle()
    val totalSuppDebt by viewModel.totalSupplierDebt.collectAsStateWithLifecycle()
    val totalAccountsBalance by viewModel.totalAccountsBalance.collectAsStateWithLifecycle()

    val cash = rememberReportsCashData(viewModel, boundsFlow, totalAccountsBalance ?: 0.0)
    val metrics = rememberReportsPeriodMetrics(viewModel, bounds, boundsFlow)
    val breakdowns = rememberReportsBreakdowns(viewModel, bounds, metrics.unifiedReport, metrics.returnsSummary)
    val catalog = rememberReportsCatalogData(viewModel, showMoreDetails)

    return ReportsDataState(
        settings = settings,
        currency = settings?.currencySymbol ?: "ج.م",
        capitalSnapshot = capitalSnapshot,
        totalCustDebt = totalCustDebt ?: 0.0,
        totalSuppDebt = totalSuppDebt ?: 0.0,
        cash = cash,
        metrics = metrics,
        breakdowns = breakdowns,
        catalog = catalog
    )
}

@OptIn(ExperimentalCoroutinesApi::class)
@Composable
private fun rememberReportsCashData(
    viewModel: MainViewModel,
    boundsFlow: MutableStateFlow<DateRangeBounds>,
    actualAccountsBalance: Double
): ReportsCashData {
    val cumulativeTotalsByType by remember(viewModel) {
        viewModel.cumulativeCashTotalsFor(boundsFlow.map { it.endMillis })
    }.collectAsStateWithLifecycle(initialValue = null)
    val allTimeTotalsByType by remember(viewModel) {
        viewModel.cumulativeCashTotalsFor(flowOf(Long.MAX_VALUE))
    }.collectAsStateWithLifecycle(initialValue = null)
    val periodTxTotals by remember(viewModel) {
        viewModel.periodTransactionTotalsFor(boundsFlow)
    }.collectAsStateWithLifecycle(initialValue = emptyMap())
    val recentPersonalTransactions by remember(viewModel) {
        boundsFlow.flatMapLatest { b ->
            viewModel.getRecentPersonalTransactionsBetween(b.startMillis, b.endMillis, limit = 10)
        }
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    val cumCashSummary = remember(cumulativeTotalsByType) {
        ProjectCashCalculator.calculateCumulative(cumulativeTotalsByType ?: emptyMap())
    }
    val allTimeCashSummary = remember(allTimeTotalsByType) {
        ProjectCashCalculator.calculateCumulative(allTimeTotalsByType ?: emptyMap())
    }
    val periodCashSummary = remember(periodTxTotals) {
        ProjectCashCalculator.calculatePeriod(periodTxTotals)
    }
    val reconciliation = remember(actualAccountsBalance, cumCashSummary, allTimeCashSummary) {
        ProjectCashCalculator.reconcile(
            actualAccountsBalance = actualAccountsBalance,
            periodExpectedCash = cumCashSummary.expectedProjectCash,
            allTimeExpectedCash = allTimeCashSummary.expectedProjectCash,
            transferIn = allTimeCashSummary.transferIn,
            transferOut = allTimeCashSummary.transferOut
        )
    }

    return ReportsCashData(
        isCumulativeLoaded = cumulativeTotalsByType != null,
        cumCashSummary = cumCashSummary,
        allTimeCashSummary = allTimeCashSummary,
        cashReconciliation = reconciliation,
        periodCashSummary = periodCashSummary,
        recentPersonalTransactions = recentPersonalTransactions
    )
}

@OptIn(ExperimentalCoroutinesApi::class)
@Composable
private fun rememberReportsPeriodMetrics(
    viewModel: MainViewModel,
    bounds: DateRangeBounds,
    boundsFlow: MutableStateFlow<DateRangeBounds>
): ReportsPeriodMetrics {
    val returnsPeriodSummary by remember(viewModel) {
        boundsFlow.flatMapLatest { b -> viewModel.getReturnsPeriodSummary(b.startMillis, b.endMillis) }
    }.collectAsStateWithLifecycle(initialValue = ReturnsPeriodSummary())
    val expensesPeriodSummary by remember(viewModel) {
        boundsFlow.flatMapLatest { b -> viewModel.getExpensesPeriodSummary(b.startMillis, b.endMillis) }
    }.collectAsStateWithLifecycle(initialValue = PeriodAmountCount())
    val incomesPeriodSummary by remember(viewModel) {
        boundsFlow.flatMapLatest { b -> viewModel.getIncomesPeriodSummary(b.startMillis, b.endMillis) }
    }.collectAsStateWithLifecycle(initialValue = PeriodAmountCount())
    val unifiedReportState by remember(viewModel) {
        viewModel.unifiedReportFor(boundsFlow)
    }.collectAsStateWithLifecycle(initialValue = null)
    val topSellingRows by remember(viewModel) {
        boundsFlow.flatMapLatest { b -> viewModel.getTopSellingItemsBetween(b.startMillis, b.endMillis, limit = 5) }
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val expensesByCategoryRows by remember(viewModel) {
        boundsFlow.flatMapLatest { b -> viewModel.getExpensesByCategoryBetween(b.startMillis, b.endMillis) }
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    val topSellingItems = remember(topSellingRows) {
        topSellingRows.map { row ->
            TopItemSummary(
                productId = row.productId,
                productName = row.productName,
                itemType = row.itemType,
                quantity = row.quantity,
                totalRevenue = row.totalRevenue,
                salesCount = row.salesCount
            )
        }
    }
    val expensesByCategory = remember(expensesByCategoryRows) {
        expensesByCategoryRows.map { Pair(it.category, it.total) }
    }

    return ReportsPeriodMetrics(
        bounds = bounds,
        returnsSummary = returnsPeriodSummary,
        expensesSummary = expensesPeriodSummary,
        incomesSummary = incomesPeriodSummary,
        unifiedReportState = unifiedReportState,
        topSellingItems = topSellingItems,
        expensesByCategory = expensesByCategory
    )
}

@Composable
private fun rememberReportsBreakdowns(
    viewModel: MainViewModel,
    bounds: DateRangeBounds,
    unifiedReport: UnifiedFinancialReport,
    returnsSummary: ReturnsPeriodSummary
): ReportsBreakdowns {
    var breakdowns by remember { mutableStateOf(ReportsBreakdowns()) }
    LaunchedEffect(
        bounds.startMillis,
        bounds.endMillis,
        unifiedReport.invoiceCount,
        unifiedReport.netSales,
        unifiedReport.damagedWriteOffLoss,
        returnsSummary.saleReturnsCount,
        returnsSummary.saleReturnsTotal
    ) {
        breakdowns = ReportsBreakdowns(
            paymentMethodBreakdown = viewModel.getSalesPaymentMethodBreakdown(bounds.startMillis, bounds.endMillis),
            salesByCustomerType = viewModel.getSalesByCustomerTypeSummary(bounds.startMillis, bounds.endMillis),
            salesByPriceTier = viewModel.getSalesByPriceTierSummary(bounds.startMillis, bounds.endMillis),
            damagedWriteOffSummary = viewModel.getDamagedWriteOffSummaryBetween(bounds.startMillis, bounds.endMillis),
            damagedWriteOffByReason = viewModel.getDamagedWriteOffByReason(bounds.startMillis, bounds.endMillis),
            damagedWriteOffByProduct = viewModel.getDamagedWriteOffByProduct(bounds.startMillis, bounds.endMillis),
            saleReturnsByReason = viewModel.getSaleReturnsByReason(bounds.startMillis, bounds.endMillis)
        )
    }
    return breakdowns
}

@Composable
private fun rememberReportsCatalogData(
    viewModel: MainViewModel,
    showMoreDetails: Boolean
): ReportsCatalogData {
    val accounts by remember(viewModel, showMoreDetails) {
        if (showMoreDetails) viewModel.accounts else flowOf(emptyList())
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val products by remember(viewModel, showMoreDetails) {
        if (showMoreDetails) viewModel.products else flowOf(emptyList())
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val categories by remember(viewModel, showMoreDetails) {
        if (showMoreDetails) viewModel.categories else flowOf(emptyList())
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val allCustomers by remember(viewModel, showMoreDetails) {
        if (showMoreDetails) viewModel.customers else flowOf(emptyList())
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val customersWithDebt by remember(viewModel, showMoreDetails) {
        if (showMoreDetails) viewModel.customersWithDebt else flowOf(emptyList())
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val suppliers by remember(viewModel, showMoreDetails) {
        if (showMoreDetails) viewModel.suppliers else flowOf(emptyList())
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val reservedStockMap by viewModel.reservedStockMap.collectAsStateWithLifecycle()
    val damagedBalancesMap by viewModel.damagedBalancesMap.collectAsStateWithLifecycle()

    val allActiveCatalog = remember(products) {
        products.filter { it.isActive && it.itemType != ItemType.SERVICE.name }
    }
    val lowStockProducts = remember(products, reservedStockMap) {
        products.filter {
            it.isActive &&
                it.itemType == ItemType.PRODUCT.name &&
                (it.currentStock - (reservedStockMap[it.id] ?: 0.0)) <= it.minStock
        }
    }
    val lowStockMaterials = remember(products, reservedStockMap) {
        products.filter {
            it.isActive &&
                it.itemType == ItemType.MATERIAL.name &&
                (it.currentStock - (reservedStockMap[it.id] ?: 0.0)) <= it.minStock
        }
    }
    val suppliersWithDebt = remember(suppliers) {
        suppliers.filter { it.balance > 0 }
    }

    return ReportsCatalogData(
        accounts = accounts,
        products = products,
        categories = categories,
        allCustomers = allCustomers,
        customersWithDebt = customersWithDebt,
        suppliers = suppliers,
        suppliersWithDebt = suppliersWithDebt,
        allActiveCatalog = allActiveCatalog,
        lowStockProducts = lowStockProducts,
        lowStockMaterials = lowStockMaterials,
        reservedStockMap = reservedStockMap,
        damagedBalancesMap = damagedBalancesMap
    )
}

private fun defaultStartOfTodayCairo(): Long =
    Calendar.getInstance(DateRangeHelper.CAIRO_TZ).apply {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

private fun defaultEndOfTodayCairo(): Long =
    Calendar.getInstance(DateRangeHelper.CAIRO_TZ).apply {
        set(Calendar.HOUR_OF_DAY, 23)
        set(Calendar.MINUTE, 59)
        set(Calendar.SECOND, 59)
        set(Calendar.MILLISECOND, 999)
    }.timeInMillis
