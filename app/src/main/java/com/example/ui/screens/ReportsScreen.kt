package com.example.ui.screens

import android.app.DatePickerDialog
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.*
import com.example.domain.model.UnifiedFinancialReport
import com.example.ui.CapitalSnapshot
import com.example.ui.MainViewModel
import com.example.ui.components.WidthClass
import com.example.ui.components.dialogMaxWidth
import com.example.ui.components.rememberWidthClass
import com.example.util.ExcelExportHelper
import com.example.util.ShareHelper
import com.example.util.round2
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs

enum class ReportPeriod(val label: String) {
    TODAY("اليوم"),
    YESTERDAY("أمس"),
    THIS_WEEK("الأسبوع"),
    THIS_MONTH("الشهر"),
    THIS_YEAR("السنة"),
    CUSTOM("مخصص")
}

data class TopItemSummary(
    val productId: String,
    val productName: String,
    val itemType: String,
    val quantity: Double,
    val totalRevenue: Double,
    val salesCount: Int
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalCoroutinesApi::class)
@Composable
fun ReportsScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit
) {
    BackHandler { onBack() }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val canViewSalesReports = currentUser?.hasPermission(Permissions.REPORTS_SALES) == true
    val canViewProfit = currentUser?.hasPermission(Permissions.REPORTS_PROFIT) == true
    val canViewCost = currentUser?.hasPermission(Permissions.PRODUCTS_VIEW_COST) == true
    val canManagePersonalTx = currentUser?.hasPermission(Permissions.ACCOUNTS_TRANSFER) == true

    // Manual Report Export State (PDF & Excel — no scheduled reports)
    var showReportExportPicker by remember { mutableStateOf(false) }
    var exportProgress by remember { mutableStateOf<com.example.util.reports.ReportExportProgress?>(null) }
    var completedExportResult by remember { mutableStateOf<com.example.util.reports.ReportExportResult?>(null) }
    var activeExportJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var activeExportCancelFlag by remember { mutableStateOf<java.util.concurrent.atomic.AtomicBoolean?>(null) }

    val saveExportSafLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*")
    ) { uri ->
        val pending = completedExportResult
        if (uri != null && pending != null) {
            scope.launch {
                val ok = com.example.util.reports.ReportExportCoordinator.copyFileToSafUri(context, pending.file, uri)
                Toast.makeText(
                    context,
                    if (ok) "تم حفظ التقرير في الجهاز بنجاح" else "تعذر حفظ الملف",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    val widthClass = rememberWidthClass()
    val isWide = widthClass != WidthClass.COMPACT

    var showMoreDetails by remember { mutableStateOf(false) }
    var activeHelpTopic by remember { mutableStateOf<SimpleSummaryHelpTopic?>(null) }

    val capitalSnapshot by viewModel.capitalSnapshot.collectAsStateWithLifecycle()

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
    val totalCustDebt by viewModel.totalCustomerDebt.collectAsStateWithLifecycle()
    val totalSuppDebt by viewModel.totalSupplierDebt.collectAsStateWithLifecycle()
    val totalAccountsBalance by viewModel.totalAccountsBalance.collectAsStateWithLifecycle()
    val settings by viewModel.storeSettings.collectAsStateWithLifecycle()
    val currency = settings?.currencySymbol ?: "ج.م"

    // Period Selection State (Default: THIS_MONTH "الشهر")
    var selectedPeriod by remember { mutableStateOf(ReportPeriod.THIS_MONTH) }
    var customStartDate by remember {
        mutableLongStateOf(
            Calendar.getInstance(com.example.domain.model.DateRangeHelper.CAIRO_TZ).apply {
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
        )
    }
    var customEndDate by remember {
        mutableLongStateOf(
            Calendar.getInstance(com.example.domain.model.DateRangeHelper.CAIRO_TZ).apply {
                set(Calendar.HOUR_OF_DAY, 23)
                set(Calendar.MINUTE, 59)
                set(Calendar.SECOND, 59)
                set(Calendar.MILLISECOND, 999)
            }.timeInMillis
        )
    }

    // Modal Details States
    var showInvoicesListDialog by remember { mutableStateOf(false) }
    var selectedSaleForDetails by remember { mutableStateOf<SaleEntity?>(null) }
    var selectedTopItemForDetails by remember { mutableStateOf<TopItemSummary?>(null) }
    var showCustomerDebtsDialog by remember { mutableStateOf(false) }
    var showSupplierDebtsDialog by remember { mutableStateOf(false) }
    var showLowStockDialog by remember { mutableStateOf<String?>(null) } // "PRODUCT" or "MATERIAL"
    var selectedExpenseCategoryForDetails by remember { mutableStateOf<String?>(null) }
    var showProfitDetailsDialog by remember { mutableStateOf(false) }

    // New Cash Flow & Personal Transaction Modals
    var showCashAuditDialog by remember { mutableStateOf(false) }
    var showAddPersonalTxDialog by remember { mutableStateOf(false) }
    var showExpectedCashDetailsDialog by remember { mutableStateOf(false) }
    var showCashReconciliationDialog by remember { mutableStateOf(false) }

    // Date Range Timestamps using Cairo TimeZone DateRangeHelper
    val dateRangeType = when (selectedPeriod) {
        ReportPeriod.TODAY -> com.example.domain.model.DateRangeType.TODAY
        ReportPeriod.YESTERDAY -> com.example.domain.model.DateRangeType.YESTERDAY
        ReportPeriod.THIS_WEEK -> com.example.domain.model.DateRangeType.THIS_WEEK
        ReportPeriod.THIS_MONTH -> com.example.domain.model.DateRangeType.THIS_MONTH
        ReportPeriod.THIS_YEAR -> com.example.domain.model.DateRangeType.THIS_YEAR
        ReportPeriod.CUSTOM -> com.example.domain.model.DateRangeType.CUSTOM
    }
    val bounds = remember(selectedPeriod, customStartDate, customEndDate) {
        com.example.domain.model.DateRangeHelper.getBounds(
            type = dateRangeType,
            customStart = customStartDate,
            customEnd = customEndDate
        )
    }
    val startTime = bounds.startMillis
    val endTime = bounds.endMillis
    val boundsFlow = remember { kotlinx.coroutines.flow.MutableStateFlow(bounds) }
    LaunchedEffect(bounds) {
        boundsFlow.value = bounds
    }

    // ==========================================
    // 1. CUMULATIVE PROJECT CASH (المفروض يكون معايا)
    // Up to endTime of selected period (SQL Aggregated by type)
    // ==========================================
    val cumulativeTotalsByType by remember(viewModel) {
        viewModel.cumulativeCashTotalsFor(boundsFlow.map { it.endMillis })
    }.collectAsStateWithLifecycle(initialValue = null)
    val allTimeTotalsByType by remember(viewModel) {
        viewModel.cumulativeCashTotalsFor(flowOf(Long.MAX_VALUE))
    }.collectAsStateWithLifecycle(initialValue = null)
    val isCumulativeLoaded = cumulativeTotalsByType != null
    val cumTotals = cumulativeTotalsByType ?: emptyMap()

    val cumCashSummary = remember(cumTotals) {
        com.example.util.ProjectCashCalculator.calculateCumulative(cumTotals)
    }
    val allTimeCashSummary = remember(allTimeTotalsByType) {
        com.example.util.ProjectCashCalculator.calculateCumulative(allTimeTotalsByType ?: emptyMap())
    }

    val cumSalesCash = cumCashSummary.salesCash
    val cumCustomerCollections = cumCashSummary.customerCollections
    val cumOtherIncomes = cumCashSummary.otherIncomes
    val cumPersonalDeposits = cumCashSummary.personalDeposits
    val cumInitialBalance = cumCashSummary.initialBalance
    val cumPurchaseReturnCollects = cumCashSummary.purchaseReturnCollects

    val cumPurchasesCash = cumCashSummary.purchasesCash
    val cumExpensesCash = cumCashSummary.expensesCash
    val cumSupplierPayments = cumCashSummary.supplierPayments
    val cumSaleRefunds = cumCashSummary.saleRefunds
    val cumPersonalWithdrawals = cumCashSummary.personalWithdrawals
    val cumCustomerCreditPayouts = cumCashSummary.customerCreditPayouts
    val cumAdjustments = cumCashSummary.adjustments

    // Expected Project Cash Balance (المفروض يكون معايا)
    val expectedProjectCash = cumCashSummary.expectedProjectCash

    // Reconciliation check: actual accounts balance vs expected project cash
    val cashReconciliation = remember(totalAccountsBalance, cumCashSummary, allTimeCashSummary) {
        com.example.util.ProjectCashCalculator.reconcile(
            actualAccountsBalance = totalAccountsBalance ?: 0.0,
            periodExpectedCash = cumCashSummary.expectedProjectCash,
            allTimeExpectedCash = allTimeCashSummary.expectedProjectCash,
            transferIn = allTimeCashSummary.transferIn,
            transferOut = allTimeCashSummary.transferOut
        )
    }

    // Period-specific Transaction Totals (SQL Aggregated by type — zero full-list load)
    val periodTxTotals by remember(viewModel) {
        viewModel.periodTransactionTotalsFor(boundsFlow)
    }.collectAsStateWithLifecycle(initialValue = emptyMap())

    val periodCashSummary = remember(periodTxTotals) {
        com.example.util.ProjectCashCalculator.calculatePeriod(periodTxTotals)
    }
    val periodPersonalWithdrawals = periodCashSummary.personalWithdrawals
    val periodPersonalDeposits = periodCashSummary.personalDeposits
    val periodMoneyIn = periodCashSummary.moneyIn
    val periodMoneyOut = periodCashSummary.moneyOut

    // Recent Personal Transactions in the selected range (SQL LIMIT 10)
    val recentPersonalTransactions by remember(viewModel) {
        boundsFlow
            .flatMapLatest { b -> viewModel.getRecentPersonalTransactionsBetween(b.startMillis, b.endMillis, limit = 10) }
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    // ==========================================
    // 2. PERIOD SALES & EXPENSES (SQL Aggregated — zero full-table memory loads)
    // ==========================================

    val returnsPeriodSummary by remember(viewModel) {
        boundsFlow
            .flatMapLatest { b -> viewModel.getReturnsPeriodSummary(b.startMillis, b.endMillis) }
    }.collectAsStateWithLifecycle(initialValue = com.example.data.local.dao.ReturnsPeriodSummary())
    val periodReturnsTotal = returnsPeriodSummary.saleReturnsTotal

    val expensesPeriodSummary by remember(viewModel) {
        boundsFlow
            .flatMapLatest { b -> viewModel.getExpensesPeriodSummary(b.startMillis, b.endMillis) }
    }.collectAsStateWithLifecycle(initialValue = com.example.data.local.dao.PeriodAmountCount())
    val periodExpensesTotal = expensesPeriodSummary.total
    val periodExpensesCount = expensesPeriodSummary.count

    val incomesPeriodSummary by remember(viewModel) {
        boundsFlow
            .flatMapLatest { b -> viewModel.getIncomesPeriodSummary(b.startMillis, b.endMillis) }
    }.collectAsStateWithLifecycle(initialValue = com.example.data.local.dao.PeriodAmountCount())
    val periodIncomesTotal = incomesPeriodSummary.total

    // Unified Single Source of Truth Profit & Metrics Calculation via SQL Period Aggregates
    val unifiedReportState by remember(viewModel) {
        viewModel.unifiedReportFor(boundsFlow)
    }.collectAsStateWithLifecycle(initialValue = null)
    val isReportLoaded = unifiedReportState != null
    val unifiedReport = unifiedReportState ?: UnifiedFinancialReport()

    val grossSalesTotal = unifiedReport.grossSales
    val netSalesTotal = unifiedReport.netSales
    val exactCogsTotal = unifiedReport.totalCost
    val grossTradingProfit = unifiedReport.grossProfit
    val exactNetProfit = unifiedReport.netProfit
    val periodCashSalesTotal = unifiedReport.cashSales
    val periodCreditSalesTotal = unifiedReport.creditSales
    val hasMissingCost = unifiedReport.hasMissingCost
    val invoiceCount = unifiedReport.invoiceCount

    // Top Selling Items in Period (SQL GROUP BY + LIMIT 5)
    val topSellingRows by remember(viewModel) {
        boundsFlow
            .flatMapLatest { b -> viewModel.getTopSellingItemsBetween(b.startMillis, b.endMillis, limit = 5) }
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

    var paymentMethodBreakdown by remember { mutableStateOf<List<com.example.util.PaymentMethodReportRow>>(emptyList()) }
    var salesByCustomerType by remember { mutableStateOf<List<com.example.data.local.dao.CustomerTypeSalesSummaryRow>>(emptyList()) }
    var salesByPriceTier by remember { mutableStateOf<List<com.example.data.local.dao.PriceTierSalesSummaryRow>>(emptyList()) }
    var selectedSalesCustomerTypeFilter by remember { mutableStateOf("ALL") }
    var damagedWriteOffSummary by remember { mutableStateOf(com.example.data.local.dao.DamagedWriteOffSummary(0.0, 0, 0.0)) }
    var damagedWriteOffByReason by remember { mutableStateOf<List<com.example.data.local.dao.DamagedWriteOffByReasonRow>>(emptyList()) }
    var damagedWriteOffByProduct by remember { mutableStateOf<List<com.example.data.local.dao.DamagedWriteOffByProductRow>>(emptyList()) }
    val damagedBalancesMap by viewModel.damagedBalancesMap.collectAsStateWithLifecycle()
    LaunchedEffect(bounds.startMillis, bounds.endMillis, invoiceCount, netSalesTotal, unifiedReport.damagedWriteOffLoss) {
        paymentMethodBreakdown = viewModel.getSalesPaymentMethodBreakdown(bounds.startMillis, bounds.endMillis)
        salesByCustomerType = viewModel.getSalesByCustomerTypeSummary(bounds.startMillis, bounds.endMillis)
        salesByPriceTier = viewModel.getSalesByPriceTierSummary(bounds.startMillis, bounds.endMillis)
        damagedWriteOffSummary = viewModel.getDamagedWriteOffSummaryBetween(bounds.startMillis, bounds.endMillis)
        damagedWriteOffByReason = viewModel.getDamagedWriteOffByReason(bounds.startMillis, bounds.endMillis)
        damagedWriteOffByProduct = viewModel.getDamagedWriteOffByProduct(bounds.startMillis, bounds.endMillis)
    }

    val reservedStockMap by viewModel.reservedStockMap.collectAsStateWithLifecycle()

    // Current Stock Status (Always shows current inventory; low-stock alert uses available = currentStock - reserved)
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

    // Current Debts
    val suppliersWithDebt = remember(suppliers) {
        suppliers.filter { it.balance > 0 }
    }

    // Expenses by Category (SQL GROUP BY category)
    val expensesByCategoryRows by remember(viewModel) {
        boundsFlow
            .flatMapLatest { b -> viewModel.getExpensesByCategoryBetween(b.startMillis, b.endMillis) }
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val expensesByCategory = remember(expensesByCategoryRows) {
        expensesByCategoryRows.map { Pair(it.category, it.total) }
    }

    val dateFormat = remember { SimpleDateFormat("yyyy/MM/dd", Locale.getDefault()) }
    val isPeriodEmpty = invoiceCount == 0 && periodExpensesCount == 0 && returnsPeriodSummary.saleReturnsCount == 0

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "التقارير",
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع")
                    }
                },
                actions = {
                    if (canViewSalesReports) {
                        FilledTonalButton(
                            onClick = { showReportExportPicker = true },
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier
                                .padding(end = 8.dp)
                                .testTag("export_reports_top_btn")
                        ) {
                            Icon(
                                imageVector = Icons.Default.FileDownload,
                                contentDescription = "تصدير التقارير",
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("تصدير PDF / Excel", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { padding ->
        LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .testTag("reports_screen")
        ) {
            // ==========================================
            // 0. الملخص البسيط (Simple Summary at Top)
            // ==========================================
            item {
                val simplePeriods = remember {
                    listOf(
                        ReportPeriod.TODAY,
                        ReportPeriod.THIS_WEEK,
                        ReportPeriod.THIS_MONTH,
                        ReportPeriod.THIS_YEAR,
                        ReportPeriod.CUSTOM
                    )
                }

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Header & Share Button
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = "ملخص بسيط",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                            )
                            Text(
                                text = "إجابة سريعة لأهم أرقام المحل",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        OutlinedButton(
                            onClick = {
                                val text = buildSimpleSummaryShareText(
                                    periodLabel = selectedPeriod.label,
                                    report = unifiedReportState,
                                    capitalSnapshot = capitalSnapshot,
                                    topExpenses = expensesByCategory,
                                    currency = currency
                                )
                                ShareHelper.shareText(context, text, "مشاركة الملخص")
                            },
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier.testTag("simple_summary_share_button")
                        ) {
                            Icon(
                                Icons.Default.Share,
                                contentDescription = "مشاركة الملخص",
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("مشاركة الملخص", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    // Period Selector Chips: اليوم / الأسبوع / الشهر / السنة / مخصص
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("simple_summary_period_chips")
                    ) {
                        items(simplePeriods, key = { it.name }) { period ->
                            val isSelected = selectedPeriod == period
                            FilterChip(
                                selected = isSelected,
                                onClick = { selectedPeriod = period },
                                label = {
                                    Text(
                                        text = period.label,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                                    )
                                },
                                leadingIcon = if (isSelected) {
                                    {
                                        Icon(
                                            Icons.Default.Check,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                } else null,
                                shape = RoundedCornerShape(12.dp)
                            )
                        }
                    }

                    // Custom Date Pickers (compatible with rest of screen)
                    if (selectedPeriod == ReportPeriod.CUSTOM) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedCard(
                                onClick = {
                                    showDatePickerDialog(context, customStartDate) { selected ->
                                        customStartDate = selected
                                        if (customEndDate < selected) {
                                            customEndDate = selected
                                        }
                                    }
                                },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text("من تاريخ:", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.CalendarToday, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(dateFormat.format(Date(customStartDate)), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                    }
                                }
                            }

                            OutlinedCard(
                                onClick = {
                                    showDatePickerDialog(context, customEndDate) { selected ->
                                        customEndDate = selected
                                        if (customStartDate > selected) {
                                            customStartDate = selected
                                        }
                                    }
                                },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text("إلى تاريخ:", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.CalendarMonth, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(dateFormat.format(Date(customEndDate)), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                    }
                                }
                            }
                        }
                    }

                    // 3 Period Cards: بعت بكام / كسبت كام / صرفت كام
                    val salesCardContent: @Composable (Modifier) -> Unit = { cardModifier ->
                        SimpleSummarySalesCard(
                            isLoaded = isReportLoaded,
                            netSales = netSalesTotal,
                            invoiceCount = invoiceCount,
                            currency = currency,
                            onHelpClick = { activeHelpTopic = SimpleSummaryHelpTopic.SALES },
                            modifier = cardModifier.testTag("simple_summary_sales")
                        )
                    }

                    val profitCardContent: @Composable (Modifier) -> Unit = { cardModifier ->
                        SimpleSummaryProfitCard(
                            isLoaded = isReportLoaded,
                            netProfit = exactNetProfit,
                            grossProfit = grossTradingProfit,
                            expensesTotal = unifiedReport.expensesTotal,
                            otherIncomeTotal = unifiedReport.otherIncomeTotal,
                            currency = currency,
                            onHelpClick = { activeHelpTopic = SimpleSummaryHelpTopic.PROFIT },
                            modifier = cardModifier.testTag("simple_summary_profit")
                        )
                    }

                    val expensesCardContent: @Composable (Modifier) -> Unit = { cardModifier ->
                        SimpleSummaryExpensesCard(
                            isLoaded = isReportLoaded,
                            expensesTotal = unifiedReport.expensesTotal,
                            topCategories = expensesByCategory.take(3),
                            currency = currency,
                            onHelpClick = { activeHelpTopic = SimpleSummaryHelpTopic.EXPENSES },
                            modifier = cardModifier.testTag("simple_summary_expenses")
                        )
                    }

                    val capitalCardContent: @Composable (Modifier) -> Unit = { cardModifier ->
                        SimpleSummaryCapitalCard(
                            snapshot = capitalSnapshot,
                            currency = currency,
                            onHelpClick = { activeHelpTopic = SimpleSummaryHelpTopic.CAPITAL },
                            modifier = cardModifier.testTag("simple_summary_capital")
                        )
                    }

                    val inventoryCardContent: @Composable (Modifier) -> Unit = { cardModifier ->
                        SimpleSummaryInventoryCard(
                            snapshot = capitalSnapshot,
                            currency = currency,
                            onHelpClick = { activeHelpTopic = SimpleSummaryHelpTopic.INVENTORY },
                            modifier = cardModifier.testTag("simple_summary_inventory")
                        )
                    }

                    if (isWide) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            salesCardContent(Modifier.weight(1f))
                            profitCardContent(Modifier.weight(1f))
                        }
                        expensesCardContent(Modifier.fillMaxWidth())
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            capitalCardContent(Modifier.weight(1f))
                            inventoryCardContent(Modifier.weight(1f))
                        }
                    } else {
                        salesCardContent(Modifier.fillMaxWidth())
                        profitCardContent(Modifier.fillMaxWidth())
                        expensesCardContent(Modifier.fillMaxWidth())
                        capitalCardContent(Modifier.fillMaxWidth())
                        inventoryCardContent(Modifier.fillMaxWidth())
                    }
                }
            }

            // Collapsible "تفاصيل أكتر" Toggle Button (collapsed by default)
            item {
                OutlinedCard(
                    onClick = { showMoreDetails = !showMoreDetails },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("simple_summary_details_toggle")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = if (showMoreDetails) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = "تفاصيل أكتر",
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "تفاصيل أكتر",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Text(
                            text = if (showMoreDetails) "إخفاء التفاصيل" else "عرض كل التقارير والجداول",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (showMoreDetails) {
            // ==========================================
            // 1. Period Selector (اختيار الفترة)
            // ==========================================
            item {
                Column {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        items(ReportPeriod.values(), key = { it.name }) { period ->
                            val isSelected = selectedPeriod == period
                            FilterChip(
                                selected = isSelected,
                                onClick = { selectedPeriod = period },
                                label = {
                                    Text(
                                        text = period.label,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                                    )
                                },
                                leadingIcon = if (isSelected) {
                                    {
                                        Icon(
                                            Icons.Default.Check,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                } else null,
                                shape = RoundedCornerShape(12.dp)
                            )
                        }
                    }

                    // Custom Date Pickers
                    if (selectedPeriod == ReportPeriod.CUSTOM) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedCard(
                                onClick = {
                                    showDatePickerDialog(context, customStartDate) { selected ->
                                        customStartDate = selected
                                        if (customEndDate < selected) {
                                            customEndDate = selected
                                        }
                                    }
                                },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text("من تاريخ:", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.CalendarToday, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(dateFormat.format(Date(customStartDate)), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                    }
                                }
                            }

                            OutlinedCard(
                                onClick = {
                                    showDatePickerDialog(context, customEndDate) { selected ->
                                        customEndDate = selected
                                        if (customStartDate > selected) {
                                            customStartDate = selected
                                        }
                                    }
                                },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text("إلى تاريخ:", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.CalendarMonth, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(dateFormat.format(Date(customEndDate)), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // ==========================================
            // 2. تقرير رصيد المشروع (المفروض يكون معايا)
            // ==========================================
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                    elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
                ) {
                    Column(modifier = Modifier.padding(18.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(Icons.Default.AccountBalanceWallet, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(18.dp))
                                    }
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "💰 رصيد المشروع",
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }

                            TextButton(onClick = { showExpectedCashDetailsDialog = true }) {
                                Text(
                                    text = "تفاصيل الحساب",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Spacer(modifier = Modifier.width(2.dp))
                                Icon(Icons.Default.Info, contentDescription = null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        // Big Prominent Balance
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.55f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showExpectedCashDetailsDialog = true }
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = "المفروض يكون معايا من فلوس المشروع",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = if (isCumulativeLoaded) formatCurrency(expectedProjectCash, currency) else "—",
                                    style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                                    color = if (expectedProjectCash >= 0) MaterialTheme.colorScheme.primary else Color(0xFFD32F2F)
                                )
                                Text(
                                    text = "النقدية المفترضة بالخزينة حتى نهاية الفترة بناءً على الحركات المسجلة",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
                                )
                            }
                        }

                        // Visible Reconciliation Check: الرصيد الفعلي للحسابات = المفروض يكون معايا
                        if (isCumulativeLoaded) {
                            Spacer(modifier = Modifier.height(10.dp))
                            val reconMatched = cashReconciliation.isMatched
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (reconMatched) Color(0xFFE8F5E9) else Color(0xFFFFF3E0),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("reports_cash_reconciliation_card")
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Icon(
                                                imageVector = if (reconMatched) Icons.Default.CheckCircle else Icons.Default.WarningAmber,
                                                contentDescription = null,
                                                tint = if (reconMatched) Color(0xFF2E7D32) else Color(0xFFE65100),
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Column {
                                                Text(
                                                    text = "الرصيد الفعلي للحسابات = المفروض يكون معايا",
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = if (reconMatched) Color(0xFF1B5E20) else Color(0xFFBF360C)
                                                )
                                                Text(
                                                    text = if (reconMatched) {
                                                        "مطابق تماماً (${formatCurrency(cashReconciliation.actualAccountsBalance, currency)})"
                                                    } else {
                                                        val sign = if (cashReconciliation.difference > 0) "+" else "-"
                                                        "الفعلي: ${formatCurrency(cashReconciliation.actualAccountsBalance, currency)} • الفرق: $sign${formatCurrency(kotlin.math.abs(cashReconciliation.difference), currency)}"
                                                    },
                                                    fontSize = 11.sp,
                                                    color = if (reconMatched) Color(0xFF2E7D32) else Color(0xFFE65100)
                                                )
                                            }
                                        }
                                        if (!reconMatched) {
                                            TextButton(
                                                onClick = { showCashReconciliationDialog = true },
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                                modifier = Modifier.testTag("reports_cash_reconciliation_reason_btn")
                                            ) {
                                                Text(
                                                    text = "إظهار السبب",
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = Color(0xFFBF360C)
                                                )
                                            }
                                        } else {
                                            TextButton(
                                                onClick = { showCashReconciliationDialog = true },
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                                modifier = Modifier.testTag("reports_cash_reconciliation_reason_btn")
                                            ) {
                                                Text(
                                                    text = "التفاصيل",
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = Color(0xFF2E7D32)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        // 4 Sub-indicators: دخل، خرج، سحب شخصي، إيداع شخصي
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.4f),
                                modifier = Modifier.weight(1f)
                            ) {
                                Column(modifier = Modifier.padding(8.dp)) {
                                    Text("دخل نقدي", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(
                                        text = "+${formatCurrency(periodMoneyIn, currency)}",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 11.sp,
                                        color = Color(0xFF2E7D32),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.4f),
                                modifier = Modifier.weight(1f)
                            ) {
                                Column(modifier = Modifier.padding(8.dp)) {
                                    Text("خرج نقدي", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(
                                        text = "-${formatCurrency(periodMoneyOut, currency)}",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 11.sp,
                                        color = Color(0xFFD32F2F),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.4f),
                                modifier = Modifier.weight(1f)
                            ) {
                                Column(modifier = Modifier.padding(8.dp)) {
                                    Text("سحب شخصي", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(
                                        text = "-${formatCurrency(periodPersonalWithdrawals, currency)}",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 11.sp,
                                        color = Color(0xFFE65100),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.4f),
                                modifier = Modifier.weight(1f)
                            ) {
                                Column(modifier = Modifier.padding(8.dp)) {
                                    Text("إيداع شخصي", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(
                                        text = "+${formatCurrency(periodPersonalDeposits, currency)}",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 11.sp,
                                        color = Color(0xFF0288D1),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        // Action Buttons: جرد النقدية & + حركة شخصية
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = { showCashAuditDialog = true },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Icon(Icons.Default.PriceCheck, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("جرد النقدية", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            }

                            if (canManagePersonalTx) {
                                OutlinedButton(
                                    onClick = { showAddPersonalTxDialog = true },
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(12.dp)
                                ) {
                                    Icon(Icons.Default.Person, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("+ حركة شخصية", fontSize = 13.sp)
                                }
                            }
                        }
                    }
                }
            }

            // ==========================================
            // 3. Main 4 Key Numbers (الملخص الرئيسي للنشاط التجاري)
            // ==========================================
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        ReportMetricCard(
                            title = "المبيعات",
                            value = formatCurrency(netSalesTotal, currency),
                            subtitle = if (periodReturnsTotal > 0) "مرتجع: -${formatCurrency(periodReturnsTotal, currency)}" else null,
                            icon = Icons.Default.Payments,
                            iconColor = Color(0xFF2E7D32),
                            modifier = Modifier
                                .weight(1f)
                                .clickable { showInvoicesListDialog = true }
                        )

                        if (canViewProfit) {
                            ReportMetricCard(
                                title = "صافي أرباح النشاط",
                                value = formatCurrency(exactNetProfit, currency),
                                subtitle = if (hasMissingCost) "⚠️ اضغط لعرض تفاصيل الحساب" else "المبيعات - التكلفة - المصروفات",
                                icon = Icons.Default.TrendingUp,
                                iconColor = if (exactNetProfit >= 0) Color(0xFF1B5E20) else Color(0xFFD32F2F),
                                isWarning = hasMissingCost,
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable { showProfitDetailsDialog = true }
                            )
                        } else {
                            ReportMetricCard(
                                title = "صافي أرباح النشاط",
                                value = "🔒 غير متاح",
                                subtitle = "يتطلب صلاحية تقارير الأرباح",
                                icon = Icons.Default.Lock,
                                iconColor = Color.Gray,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        ReportMetricCard(
                            title = "المصروفات",
                            value = formatCurrency(periodExpensesTotal, currency),
                            subtitle = "$periodExpensesCount عملية صرف",
                            icon = Icons.Default.ReceiptLong,
                            iconColor = Color(0xFFD32F2F),
                            modifier = Modifier.weight(1f)
                        )

                        ReportMetricCard(
                            title = "الفواتير",
                            value = "$invoiceCount",
                            subtitle = "فواتير مكتملة",
                            icon = Icons.Default.Receipt,
                            iconColor = Color(0xFF673AB7),
                            modifier = Modifier
                                .weight(1f)
                                .clickable { showInvoicesListDialog = true }
                        )
                    }
                }
            }

            // Empty state for period if no activities
            if (isPeriodEmpty) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp).fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(Icons.Default.HourglassEmpty, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(32.dp))
                            Spacer(modifier = Modifier.height(6.dp))
                            Text("لا توجد مبيعات أو مصروفات في هذه الفترة", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                            Text("اختر فترة زمنية أخرى لمعاينة حركة متجرك", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }

            // ==========================================
            // 4. قسم المبيعات (Sales Section)
            // ==========================================
            item {
                ReportSectionHeader(title = "المبيعات")
            }

            item {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text("إجمالي المبيعات:", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(
                                    text = formatCurrency(netSalesTotal, currency),
                                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.primary
                                )
                                if (invoiceCount > 0) {
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text(
                                            text = "نقدي: ${formatCurrency(periodCashSalesTotal, currency)}",
                                            fontSize = 11.sp,
                                            color = Color(0xFF2E7D32),
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        if (periodCreditSalesTotal > 0) {
                                            Text(
                                                text = "• آجل: ${formatCurrency(periodCreditSalesTotal, currency)}",
                                                fontSize = 11.sp,
                                                color = Color(0xFF0288D1),
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                    }
                                }
                            }

                            FilledTonalButton(
                                onClick = { showInvoicesListDialog = true },
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text("عرض الفواتير ($invoiceCount)", fontSize = 12.sp)
                                Spacer(modifier = Modifier.width(4.dp))
                                Icon(Icons.Default.ChevronLeft, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                        }

                        if (paymentMethodBreakdown.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(12.dp))
                            Divider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "توزيع المبيعات حسب طريقة الدفع:",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Column(
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.testTag("reports_payment_method_breakdown")
                            ) {
                                paymentMethodBreakdown.forEach { pm ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "${pm.method} (${pm.count})",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Text(
                                            text = formatCurrency(pm.totalAmount, currency),
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.Bold,
                                            color = if (pm.method == com.example.util.SplitPaymentCalculator.CREDIT_METHOD_LABEL) Color(0xFF0288D1) else Color(0xFF2E7D32)
                                        )
                                    }
                                }
                            }
                        }

                        if (salesByCustomerType.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(12.dp))
                            Divider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "توزيع المبيعات حسب نوع العميل:",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            val retailSummary = salesByCustomerType.firstOrNull { it.customerType == "RETAIL" }
                            val merchantSummary = salesByCustomerType.firstOrNull { it.customerType == "MERCHANT" }
                            Row(
                                modifier = Modifier.fillMaxWidth().testTag("reports_customer_type_filter_row"),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                listOf(
                                    Triple("ALL", "الكل", invoiceCount),
                                    Triple("RETAIL", "عملاء تجزئة", retailSummary?.invoiceCount ?: 0),
                                    Triple("MERCHANT", "تجار", merchantSummary?.invoiceCount ?: 0)
                                ).forEach { (key, label, count) ->
                                    FilterChip(
                                        selected = selectedSalesCustomerTypeFilter == key,
                                        onClick = { selectedSalesCustomerTypeFilter = key },
                                        label = { Text("$label ($count)", fontSize = 11.sp, maxLines = 1) },
                                        modifier = Modifier.testTag("reports_customer_type_chip_$key")
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            val rowsToShow = when (selectedSalesCustomerTypeFilter) {
                                "RETAIL" -> listOfNotNull(retailSummary)
                                "MERCHANT" -> listOfNotNull(merchantSummary)
                                else -> listOfNotNull(retailSummary, merchantSummary)
                            }
                            Column(
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.testTag("reports_customer_type_breakdown")
                            ) {
                                if (rowsToShow.isEmpty()) {
                                    Text(
                                        text = "لا توجد فواتير لهذا التصنيف خلال الفترة",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                } else {
                                    rowsToShow.forEach { row ->
                                        val isMerchantRow = row.customerType == "MERCHANT"
                                        val rowLabel = if (isMerchantRow) "تجار (جملة/خاص)" else "عملاء تجزئة / نقدي"
                                        Surface(
                                            shape = RoundedCornerShape(10.dp),
                                            color = if (isMerchantRow) {
                                                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
                                            } else {
                                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                                            },
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Column {
                                                    Text(rowLabel, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                                                    Text(
                                                        text = "${row.invoiceCount} فاتورة • مدفوع: ${formatCurrency(row.paidAmount, currency)}" +
                                                            if (row.remainingAmount > 0.0) " • آجل: ${formatCurrency(row.remainingAmount, currency)}" else "",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                                Text(
                                                    text = formatCurrency(row.totalAmount, currency),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    fontWeight = FontWeight.Bold,
                                                    color = if (isMerchantRow) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary
                                                )
                                            }
                                        }
                                    }
                                }
                                if (salesByPriceTier.any { it.priceTier != "RETAIL" }) {
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = "حسب فئة السعر: " + salesByPriceTier.joinToString(" • ") { tierRow ->
                                            val label = com.example.data.model.PriceTier.fromString(tierRow.priceTier).labelAr
                                            "$label ${formatCurrency(tierRow.totalAmount, currency)}"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }

                        if (topSellingItems.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(14.dp))
                            Divider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                            Spacer(modifier = Modifier.height(10.dp))

                            Text("الأكثر مبيعاً خلال الفترة:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            Spacer(modifier = Modifier.height(8.dp))

                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                topSellingItems.forEachIndexed { index, topItem ->
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { selectedTopItemForDetails = topItem }
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(10.dp).fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                                Surface(
                                                    shape = CircleShape,
                                                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.15f),
                                                    modifier = Modifier.size(24.dp)
                                                ) {
                                                    Box(contentAlignment = Alignment.Center) {
                                                        Text("${index + 1}", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                                                    }
                                                }
                                                Spacer(modifier = Modifier.width(8.dp))
                                                Column {
                                                    Text(topItem.productName, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                    Text("${topItem.salesCount} عمليات بيع", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                }
                                            }

                                            Column(horizontalAlignment = Alignment.End) {
                                                Text(
                                                    text = "${formatQuantity(topItem.quantity)} قطعة",
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 13.sp
                                                )
                                                Text(
                                                    text = formatCurrency(topItem.totalRevenue, currency),
                                                    fontSize = 11.sp,
                                                    color = MaterialTheme.colorScheme.primary
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // ==========================================
            // 5. قسم المخزون (Inventory Section)
            // ==========================================
            item {
                ReportSectionHeader(title = "المخزون")
            }

            item {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("الحالة الحالية للمخزون", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer
                            ) {
                                Text(
                                    text = "إجمالي: ${allActiveCatalog.size} صنف",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            val hasLowProd = lowStockProducts.isNotEmpty()
                            OutlinedCard(
                                onClick = { if (hasLowProd) showLowStockDialog = "PRODUCT" },
                                shape = RoundedCornerShape(12.dp),
                                colors = CardDefaults.outlinedCardColors(
                                    containerColor = if (hasLowProd) Color(0xFFED6C02).copy(alpha = 0.08f) else MaterialTheme.colorScheme.surface
                                ),
                                modifier = Modifier.weight(1f)
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            Icons.Default.Inventory2,
                                            contentDescription = null,
                                            tint = if (hasLowProd) Color(0xFFED6C02) else Color(0xFF2E7D32),
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("منتجات قليلة", style = MaterialTheme.typography.labelSmall)
                                    }
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = "${lowStockProducts.size} منتج",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 16.sp,
                                        color = if (hasLowProd) Color(0xFFED6C02) else MaterialTheme.colorScheme.onSurface
                                    )
                                    if (hasLowProd) {
                                        Text("اضغط لمعاينتها", fontSize = 10.sp, color = Color(0xFFED6C02))
                                    } else {
                                        Text("الرصيد كافٍ", fontSize = 10.sp, color = Color(0xFF2E7D32))
                                    }
                                }
                            }

                            val hasLowMat = lowStockMaterials.isNotEmpty()
                            OutlinedCard(
                                onClick = { if (hasLowMat) showLowStockDialog = "MATERIAL" },
                                shape = RoundedCornerShape(12.dp),
                                colors = CardDefaults.outlinedCardColors(
                                    containerColor = if (hasLowMat) Color(0xFFD32F2F).copy(alpha = 0.08f) else MaterialTheme.colorScheme.surface
                                ),
                                modifier = Modifier.weight(1f)
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            Icons.Default.Layers,
                                            contentDescription = null,
                                            tint = if (hasLowMat) Color(0xFFD32F2F) else Color(0xFF2E7D32),
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("خامات ومواد قليلة", style = MaterialTheme.typography.labelSmall)
                                    }
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = "${lowStockMaterials.size} خامة",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 16.sp,
                                        color = if (hasLowMat) Color(0xFFD32F2F) else MaterialTheme.colorScheme.onSurface
                                    )
                                    if (hasLowMat) {
                                        Text("اضغط لمعاينتها", fontSize = 10.sp, color = Color(0xFFD32F2F))
                                    } else {
                                        Text("الرصيد كافٍ", fontSize = 10.sp, color = Color(0xFF2E7D32))
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // ==========================================
            // 5.5 قسم التالف والهالك (Damaged & Write-off Section)
            // ==========================================
            item {
                val pendingDamagedQty = remember(damagedBalancesMap) {
                    com.example.util.UnitPolicy.roundQty(damagedBalancesMap.values.sumOf { it.damagedQty })
                }
                val pendingDamagedCost = remember(damagedBalancesMap) {
                    com.example.util.round2(damagedBalancesMap.values.sumOf { it.valueAtCost })
                }
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                    modifier = Modifier.fillMaxWidth().testTag("reports_damaged_section_card")
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Default.BrokenImage, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(20.dp))
                                Text("التالف والهالك", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                            }
                            Text(
                                text = "${damagedBalancesMap.size} صنف",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                modifier = Modifier.weight(1f)
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text("تالف قيد المعالجة", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(
                                        text = "${com.example.util.UnitPolicy.formatQty(pendingDamagedQty)} وحدة",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp
                                    )
                                    Text(
                                        text = "بالتكلفة: ${formatCurrency(pendingDamagedCost, currency)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f),
                                modifier = Modifier.weight(1f)
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text("خسائر الهالك (الفترة)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onErrorContainer)
                                    Text(
                                        text = formatCurrency(damagedWriteOffSummary.totalLoss, currency),
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                    Text(
                                        text = "${com.example.util.UnitPolicy.formatQty(damagedWriteOffSummary.totalQty)} وحدة • ${damagedWriteOffSummary.entryCount} حركة",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                        if (damagedWriteOffByReason.isNotEmpty()) {
                            Text("حسب السبب:", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                            damagedWriteOffByReason.forEach { row ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "${com.example.data.model.DamagedStockReason.fromString(row.reason).labelAr} (${com.example.util.UnitPolicy.formatQty(row.totalQty)})",
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                    Text(
                                        text = formatCurrency(row.totalLoss, currency),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                        if (damagedWriteOffByProduct.isNotEmpty()) {
                            Text("أعلى الأصناف هالكاً:", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                            damagedWriteOffByProduct.take(5).forEach { row ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "${row.productName.ifBlank { row.productId }} (${com.example.util.UnitPolicy.formatQty(row.totalQty)})",
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = formatCurrency(row.totalLoss, currency),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                        Text(
                            text = "تحويل المخزون لتالف لا يخفض الربح حتى يتم إعدامه (WRITE_OFF)، وخسارة الهالك ليس لها أثر نقدي. تقييم المخزون يستبعد التالف.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // ==========================================
            // 6. قسم الديون (Debts Section)
            // ==========================================
            item {
                ReportSectionHeader(title = "الديون")
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                        modifier = Modifier
                            .weight(1f)
                            .clickable { showCustomerDebtsDialog = true }
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Surface(
                                    shape = CircleShape,
                                    color = Color(0xFF0288D1).copy(alpha = 0.15f),
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(Icons.Default.CreditCard, contentDescription = null, tint = Color(0xFF0288D1), modifier = Modifier.size(18.dp))
                                    }
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("لي عند العملاء", style = MaterialTheme.typography.labelMedium)
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = formatCurrency(totalCustDebt ?: 0.0, currency),
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = Color(0xFF0288D1)
                            )
                            Text(
                                text = buildString {
                                    append("${customersWithDebt.size} عملاء متبقي عليهم")
                                    if (periodCreditSalesTotal > 0) {
                                        append(" • آجل الفترة: ${formatCurrency(periodCreditSalesTotal, currency)}")
                                    }
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                        modifier = Modifier
                            .weight(1f)
                            .clickable { showSupplierDebtsDialog = true }
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Surface(
                                    shape = CircleShape,
                                    color = Color(0xFFE65100).copy(alpha = 0.15f),
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(Icons.Default.LocalShipping, contentDescription = null, tint = Color(0xFFE65100), modifier = Modifier.size(18.dp))
                                    }
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("عليّ للموردين", style = MaterialTheme.typography.labelMedium)
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = formatCurrency(totalSuppDebt ?: 0.0, currency),
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = Color(0xFFE65100)
                            )
                            Text("${suppliersWithDebt.size} موردين مستحق لهم", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }

            // ==========================================
            // 7. قسم آخر الحركات الشخصية (Personal Transactions Section)
            // ==========================================
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ReportSectionHeader(title = "آخر الحركات الشخصية")
                }
            }

            item {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("السحوبات والإيداعات الخاصة بك", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            if (canManagePersonalTx) {
                                TextButton(onClick = { showAddPersonalTxDialog = true }) {
                                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("إضافة حركة", fontSize = 12.sp)
                                }
                            }
                        }

                        if (recentPersonalTransactions.isEmpty()) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "لا توجد حركات سحب أو إيداع شخصي مسجلة بعد. سجّل مسحوباتك الشخصية هنا لضمان عدم اختلاط أموالك الخاصة بمال المشروع.",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            val df = SimpleDateFormat("yyyy/MM/dd", Locale.getDefault())
                            Spacer(modifier = Modifier.height(8.dp))
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                recentPersonalTransactions.forEach { tx ->
                                    val isDeposit = tx.type == TransactionType.PERSONAL_DEPOSIT.name
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(10.dp).fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Surface(
                                                    shape = CircleShape,
                                                    color = if (isDeposit) Color(0xFF0288D1).copy(alpha = 0.15f) else Color(0xFFE65100).copy(alpha = 0.15f),
                                                    modifier = Modifier.size(28.dp)
                                                ) {
                                                    Box(contentAlignment = Alignment.Center) {
                                                        Icon(
                                                            imageVector = if (isDeposit) Icons.Default.ArrowDownward else Icons.Default.ArrowUpward,
                                                            contentDescription = null,
                                                            tint = if (isDeposit) Color(0xFF0288D1) else Color(0xFFE65100),
                                                            modifier = Modifier.size(16.dp)
                                                        )
                                                    }
                                                }
                                                Spacer(modifier = Modifier.width(8.dp))
                                                Column {
                                                    Text(
                                                        text = if (isDeposit) "إيداع شخصي" else "سحب شخصي",
                                                        fontWeight = FontWeight.SemiBold,
                                                        fontSize = 13.sp
                                                    )
                                                    Text(
                                                        text = "${df.format(Date(tx.date))}${if (tx.notes.isNotBlank()) " • ${tx.notes}" else ""}",
                                                        fontSize = 11.sp,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                            }

                                            Text(
                                                text = "${if (isDeposit) "+" else "-"}${formatCurrency(tx.amount, currency)}",
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 13.sp,
                                                color = if (isDeposit) Color(0xFF0288D1) else Color(0xFFE65100)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // ==========================================
            // 8. قسم المصروفات (Expenses Section)
            // ==========================================
            item {
                ReportSectionHeader(title = "المصروفات")
            }

            item {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("إجمالي المصروفات:", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(
                                text = formatCurrency(periodExpensesTotal, currency),
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = Color(0xFFD32F2F)
                            )
                        }

                        if (expensesByCategory.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(12.dp))
                            Divider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                            Spacer(modifier = Modifier.height(10.dp))

                            Text("توزيع المصروفات حسب النوع:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            Spacer(modifier = Modifier.height(8.dp))

                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                expensesByCategory.forEach { (category, amount) ->
                                    val percent = if (periodExpensesTotal > 0) (amount / periodExpensesTotal * 100).toInt() else 0
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { selectedExpenseCategoryForDetails = category }
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(10.dp).fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Icon(Icons.Default.Label, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                                                Spacer(modifier = Modifier.width(8.dp))
                                                Text(category, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                            }
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Text("$percent%", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                Spacer(modifier = Modifier.width(8.dp))
                                                Text(formatCurrency(amount, currency), fontWeight = FontWeight.Bold, fontSize = 13.sp, color = Color(0xFFD32F2F))
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            Spacer(modifier = Modifier.height(6.dp))
                            Text("لا توجد مصروفات مسجلة لهذه الفترة", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }

            // ==========================================
            // EXCEL EXPORT SECTION (سحب البيانات وتحويلها إلى جداول Excel .xlsx)
            // ==========================================
            item {
                Text(
                    text = "📊 سحب البيانات وتحويلها إلى جداول Excel (.xlsx)",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    modifier = Modifier.padding(top = 8.dp)
                )
                Text(
                    text = "تصدير ملفات إكسل بصيغة XLSX منظمة في جداول منسقة بصفوف ملونة، تجميد لصف العناوين، وخلايا رقمية تقبل الحسابات والجمع، مع دعم كامل للغة العربية (RTL)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    // 1. Export Inventory
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        shape = RoundedCornerShape(12.dp),
                        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp).fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = Color(0xFFE8F5E9),
                                    modifier = Modifier.size(40.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(Icons.Default.Inventory2, contentDescription = null, tint = Color(0xFF2E7D32))
                                    }
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Column {
                                    Text("سحب جرد وتقييم المخزون", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                    Text("جدول منسق للأصناف والأرصدة وأسعار الشراء والبيع والتقييم المخزني", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Button(
                                    onClick = {
                                        val file = ExcelExportHelper.exportInventoryToExcel(context, products, categories, currency)
                                        ShareHelper.shareXlsxFile(context, file, "جرد المخزون وتقييم البضاعة")
                                    },
                                    shape = RoundedCornerShape(8.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Icon(Icons.Default.FileDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("سحب XLSX", fontSize = 12.sp)
                                }
                                IconButton(
                                    onClick = {
                                        val file = ExcelExportHelper.exportInventoryToExcel(context, products, categories, currency)
                                        ShareHelper.shareXlsxToWhatsApp(context, file, "جرد المخزون وتقييم البضاعة")
                                    },
                                    modifier = Modifier.testTag("export_inventory_whatsapp_button")
                                ) {
                                    Icon(Icons.Default.Send, contentDescription = "إرسال عبر واتساب", tint = Color(0xFF25D366))
                                }
                            }
                        }
                    }

                    // 2. Export Customers
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        shape = RoundedCornerShape(12.dp),
                        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp).fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = Color(0xFFE3F2FD),
                                    modifier = Modifier.size(40.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(Icons.Default.People, contentDescription = null, tint = Color(0xFF1565C0))
                                    }
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Column {
                                    Text("سحب داتا وحسابات العملاء", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                    Text("جدول تفصيلي للعملاء، الهواتف، العناوين، المديونيات الحالية والحدود الائتمانية", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Button(
                                    onClick = {
                                        val file = ExcelExportHelper.exportCustomersToExcel(context, allCustomers, currency)
                                        ShareHelper.shareXlsxFile(context, file, "داتا وحسابات العملاء")
                                    },
                                    shape = RoundedCornerShape(8.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Icon(Icons.Default.FileDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("سحب XLSX", fontSize = 12.sp)
                                }
                                IconButton(
                                    onClick = {
                                        val file = ExcelExportHelper.exportCustomersToExcel(context, allCustomers, currency)
                                        ShareHelper.shareXlsxToWhatsApp(context, file, "داتا وحسابات العملاء")
                                    },
                                    modifier = Modifier.testTag("export_customers_whatsapp_button")
                                ) {
                                    Icon(Icons.Default.Send, contentDescription = "إرسال عبر واتساب", tint = Color(0xFF25D366))
                                }
                            }
                        }
                    }

                    // 3. Export Sales Invoices
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        shape = RoundedCornerShape(12.dp),
                        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp).fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = Color(0xFFFFF3E0),
                                    modifier = Modifier.size(40.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(Icons.Default.ReceiptLong, contentDescription = null, tint = Color(0xFFE65100))
                                    }
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Column {
                                    Text("سحب سجل فواتير المبيعات", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                    Text("جدول الفواتير، التواريخ بنظام 12 ساعة، العملاء، الإجماليات، المدفوع، الآجل والحالة", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Button(
                                    onClick = {
                                        scope.launch {
                                            val (allSalesExport, allSaleItemsExport) = withContext(Dispatchers.IO) {
                                                Pair(
                                                    viewModel.getSalesBetweenSync(0L, Long.MAX_VALUE),
                                                    viewModel.getSaleItemsForSalesBetweenSync(0L, Long.MAX_VALUE)
                                                )
                                            }
                                            val file = ExcelExportHelper.exportSalesInvoicesToExcel(context, allSalesExport, allSaleItemsExport, allCustomers, currency)
                                            ShareHelper.shareXlsxFile(context, file, "سجل فواتير المبيعات")
                                        }
                                    },
                                    shape = RoundedCornerShape(8.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Icon(Icons.Default.FileDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("سحب XLSX", fontSize = 12.sp)
                                }
                                IconButton(
                                    onClick = {
                                        scope.launch {
                                            val (allSalesExport, allSaleItemsExport) = withContext(Dispatchers.IO) {
                                                Pair(
                                                    viewModel.getSalesBetweenSync(0L, Long.MAX_VALUE),
                                                    viewModel.getSaleItemsForSalesBetweenSync(0L, Long.MAX_VALUE)
                                                )
                                            }
                                            val file = ExcelExportHelper.exportSalesInvoicesToExcel(context, allSalesExport, allSaleItemsExport, allCustomers, currency)
                                            ShareHelper.shareXlsxToWhatsApp(context, file, "سجل فواتير المبيعات")
                                        }
                                    },
                                    modifier = Modifier.testTag("export_sales_whatsapp_button")
                                ) {
                                    Icon(Icons.Default.Send, contentDescription = "إرسال عبر واتساب", tint = Color(0xFF25D366))
                                }
                            }
                        }
                    }
                }
            }

            item {
                Spacer(modifier = Modifier.height(16.dp))
            }
            } // end if (showMoreDetails)
        }
    }

    // Simple Summary Help Dialog ("؟")
    activeHelpTopic?.let { topic ->
        AlertDialog(
            onDismissRequest = { activeHelpTopic = null },
            title = {
                Text(
                    text = topic.title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
            },
            text = {
                Text(
                    text = topic.explanation,
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                TextButton(onClick = { activeHelpTopic = null }) {
                    Text("فهمت", fontWeight = FontWeight.Bold)
                }
            }
        )
    }

    // ==========================================
    // DIALOGS & DETAILS
    // ==========================================

    // 0. Exact Profit Details Breakdown Dialog
    if (showProfitDetailsDialog) {
        ExactProfitBreakdownDialog(
            grossSales = grossSalesTotal,
            returnsTotal = periodReturnsTotal,
            netSales = netSalesTotal,
            cogs = exactCogsTotal,
            grossProfit = grossTradingProfit,
            expenses = periodExpensesTotal,
            otherIncomes = periodIncomesTotal,
            damagedWriteOffLoss = unifiedReport.damagedWriteOffLoss,
            netProfit = exactNetProfit,
            hasMissingCost = hasMissingCost,
            currency = currency,
            periodLabel = selectedPeriod.label,
            onDismiss = { showProfitDetailsDialog = false }
        )
    }

    // 1. Cash Audit Dialog (جرد النقدية الفعلية)
    if (showCashAuditDialog) {
        CashAuditDialog(
            expectedCash = expectedProjectCash,
            currency = currency,
            onDismiss = { showCashAuditDialog = false }
        )
    }

    // 2. Add Personal Transaction Dialog (إضافة سحب / إيداع شخصي)
    if (showAddPersonalTxDialog) {
        AddPersonalTransactionDialog(
            accounts = accounts,
            currency = currency,
            onDismiss = { showAddPersonalTxDialog = false },
            onConfirm = { type, amount, accountId, notes, date ->
                viewModel.addPersonalTransaction(type, amount, accountId, notes, date) {
                    showAddPersonalTxDialog = false
                }
            }
        )
    }

    // 3. Expected Cash Balance Details Dialog (تفاصيل رصيد المشروع)
    if (showExpectedCashDetailsDialog) {
        ExpectedCashDetailsDialog(
            expectedCash = expectedProjectCash,
            cumInitialBalance = cumInitialBalance,
            cumSalesCash = cumSalesCash,
            cumCustomerCollections = cumCustomerCollections,
            cumOtherIncomes = cumOtherIncomes,
            cumPersonalDeposits = cumPersonalDeposits,
            cumPurchaseReturnCollects = cumPurchaseReturnCollects,
            cumPurchasesCash = cumPurchasesCash,
            cumExpensesCash = cumExpensesCash,
            cumSupplierPayments = cumSupplierPayments,
            cumSaleRefunds = cumSaleRefunds,
            cumPersonalWithdrawals = cumPersonalWithdrawals,
            cumCustomerCreditPayouts = cumCustomerCreditPayouts,
            cumAdjustments = cumAdjustments,
            cumTransferIn = cumCashSummary.transferIn,
            cumTransferOut = cumCashSummary.transferOut,
            currency = currency,
            onDismiss = { showExpectedCashDetailsDialog = false }
        )
    }

    // 3b. Cash Reconciliation Reason Dialog
    if (showCashReconciliationDialog) {
        CashReconciliationReasonDialog(
            reconciliation = cashReconciliation,
            currency = currency,
            onDismiss = { showCashReconciliationDialog = false }
        )
    }

    // 3c. Manual Report Export Dialogs (PDF & Excel)
    if (showReportExportPicker && canViewSalesReports) {
        ReportExportPickerDialog(
            periodDisplayLabel = com.example.util.reports.ReportDataLoader.formatPeriodRange(bounds),
            canViewProfitAndCost = canViewProfit && canViewCost,
            onDismiss = { showReportExportPicker = false },
            onConfirmExport = { reportType, format ->
                showReportExportPicker = false
                val cancelFlag = java.util.concurrent.atomic.AtomicBoolean(false)
                activeExportCancelFlag = cancelFlag
                exportProgress = com.example.util.reports.ReportExportProgress(5, "جاري بدء التصدير...")
                activeExportJob = scope.launch {
                    try {
                        val res = viewModel.exportManualReport(
                            context = context,
                            request = com.example.util.reports.ReportExportRequest(
                                type = reportType,
                                format = format,
                                bounds = bounds
                            ),
                            isCancelled = cancelFlag,
                            onProgress = { prog ->
                                exportProgress = prog
                            }
                        )
                        exportProgress = null
                        completedExportResult = res
                    } catch (_: kotlinx.coroutines.CancellationException) {
                        exportProgress = null
                        Toast.makeText(context, "تم إلغاء التصدير", Toast.LENGTH_SHORT).show()
                    } catch (e: Exception) {
                        exportProgress = null
                        Toast.makeText(context, e.message ?: "تعذر تصدير التقرير", Toast.LENGTH_LONG).show()
                    } finally {
                        activeExportJob = null
                        activeExportCancelFlag = null
                    }
                }
            }
        )
    }

    exportProgress?.let { prog ->
        ReportExportProgressDialog(
            progress = prog,
            onCancel = {
                activeExportCancelFlag?.set(true)
                activeExportJob?.cancel()
            }
        )
    }

    completedExportResult?.let { res ->
        ReportExportCompletedDialog(
            result = res,
            onPreview = {
                com.example.util.reports.ReportExportCoordinator.openFileForPreview(context, res.file, res.format)
            },
            onShare = {
                com.example.util.reports.ReportExportCoordinator.shareExportedFile(context, res)
            },
            onSaveToDevice = {
                saveExportSafLauncher.launch(res.file.name)
            },
            onPrintPdf = if (res.format == com.example.util.reports.ReportExportFormat.PDF) {
                {
                    val ok = com.example.util.reports.ReportExportCoordinator.printExportedPdf(context, res)
                    if (!ok) {
                        Toast.makeText(context, "تعذر فتح خدمة الطباعة", Toast.LENGTH_SHORT).show()
                    }
                }
            } else null,
            onDismiss = { completedExportResult = null }
        )
    }

    // 4. Invoices List Dialog for Selected Period (On-demand Paged)
    if (showInvoicesListDialog) {
        var salesPageLimit by remember(startTime, endTime) { mutableIntStateOf(50) }
        val pagedSales by remember(viewModel, startTime, endTime, salesPageLimit) {
            viewModel.getActiveSalesBetweenPaged(startTime, endTime, limit = salesPageLimit, offset = 0)
        }.collectAsStateWithLifecycle(initialValue = emptyList())

        Dialog(onDismissRequest = { showInvoicesListDialog = false }) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.85f)
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("فواتير المبيعات ($invoiceCount)", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                            Text("الفترة: ${selectedPeriod.label}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { showInvoicesListDialog = false }) {
                            Icon(Icons.Default.Close, contentDescription = "إغلاق")
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    if (pagedSales.isEmpty()) {
                        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Text("لا توجد فواتير لهذه الفترة", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    } else {
                        val timeFormat = SimpleDateFormat("hh:mm a - yyyy/MM/dd", Locale.getDefault())
                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(pagedSales, key = { it.id }, contentType = { "sale" }) { sale ->
                                Card(
                                    shape = RoundedCornerShape(10.dp),
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { selectedSaleForDetails = sale }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp).fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text("فاتورة #${com.example.util.InvoiceNumbering.format(sale.invoiceNumber)} • ${sale.customerName}", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                            Text(timeFormat.format(Date(sale.createdAt)), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            Text("طريقة الدفع: ${sale.paymentMethod}", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                                        }
                                        Text(
                                            text = formatCurrency(sale.finalAmount, currency),
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.primary,
                                            fontSize = 14.sp
                                        )
                                    }
                                }
                            }
                            if (pagedSales.size < invoiceCount) {
                                item {
                                    OutlinedButton(
                                        onClick = { salesPageLimit += 50 },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .testTag("reports_load_more_sales_btn")
                                    ) {
                                        Text("عرض المزيد (${pagedSales.size} / $invoiceCount)")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // 5. Invoice Details Dialog (Reuses PosScreen's InvoiceDetailsDialog)
    selectedSaleForDetails?.let { sale ->
        InvoiceDetailsDialog(
            sale = sale,
            settings = settings ?: StoreSettingsEntity(),
            viewModel = viewModel,
            onDismiss = { selectedSaleForDetails = null }
        )
    }

    // 6. Item Sales History Dialog (On-demand Paged)
    selectedTopItemForDetails?.let { item ->
        var itemPageLimit by remember(item, startTime, endTime) { mutableIntStateOf(50) }
        val itemTransactions by remember(viewModel, item, startTime, endTime, itemPageLimit) {
            viewModel.getSaleItemsForProductBetweenPaged(
                productId = item.productId,
                productName = item.productName,
                startTime = startTime,
                endTime = endTime,
                limit = itemPageLimit,
                offset = 0
            )
        }.collectAsStateWithLifecycle(initialValue = emptyList())
        Dialog(onDismissRequest = { selectedTopItemForDetails = null }) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.8f)
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(item.productName, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                            Text("إجمالي المبيعات: ${formatQuantity(item.quantity)} قطعة • ${formatCurrency(item.totalRevenue, currency)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        }
                        IconButton(onClick = { selectedTopItemForDetails = null }) {
                            Icon(Icons.Default.Close, contentDescription = "إغلاق")
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    Text("العمليات في هذه الفترة:", style = MaterialTheme.typography.labelMedium)
                    Spacer(modifier = Modifier.height(6.dp))

                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(itemTransactions, key = { it.id }, contentType = { "sale_item" }) { lineItem ->
                            val df = SimpleDateFormat("yyyy/MM/dd hh:mm a", Locale.getDefault())
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        scope.launch {
                                            val parentSale = viewModel.getSaleDetails(lineItem.saleId).first
                                            if (parentSale != null) {
                                                selectedSaleForDetails = parentSale
                                            }
                                        }
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp).fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column {
                                        Text(
                                            text = "فاتورة #${com.example.util.InvoiceNumbering.format(lineItem.invoiceNumber)} (${lineItem.customerName})",
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 12.sp
                                        )
                                        Text(df.format(Date(lineItem.saleCreatedAt)), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Column(horizontalAlignment = Alignment.End) {
                                        Text("${formatQuantity(lineItem.quantity)} × ${formatCurrency(lineItem.unitPrice, currency)}", fontSize = 11.sp)
                                        Text(formatCurrency(lineItem.subtotal, currency), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                                    }
                                }
                            }
                        }
                        if (itemTransactions.size >= itemPageLimit) {
                            item {
                                OutlinedButton(
                                    onClick = { itemPageLimit += 50 },
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                ) {
                                    Text("عرض المزيد")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // 7. Low Stock Dialog
    showLowStockDialog?.let { type ->
        val list = if (type == "PRODUCT") lowStockProducts else lowStockMaterials
        val title = if (type == "PRODUCT") "المنتجات قليلة المخزون" else "المواد والخامات قليلة المخزون"
        Dialog(onDismissRequest = { showLowStockDialog = null }) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.75f)
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(title, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                            Text("أصناف وصلت للحد الأدنى أو نفدت", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { showLowStockDialog = null }) {
                            Icon(Icons.Default.Close, contentDescription = null)
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(list, key = { it.id }, contentType = { "low_stock_item" }) { item ->
                            val reserved = reservedStockMap[item.id] ?: 0.0
                            val available = item.currentStock - reserved
                            val isOut = available <= 0
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp).fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(item.name, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                        Text("الحد الأدنى المطلوب: ${item.minStock} ${item.unit}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        if (reserved > 0.001) {
                                            Text(
                                                "الرصيد: ${item.currentStock} • محجوز: $reserved • متاح: $available ${item.unit}",
                                                fontSize = 11.sp,
                                                color = Color(0xFFED6C02),
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = if (isOut) Color.Red.copy(alpha = 0.15f) else Color(0xFFED6C02).copy(alpha = 0.15f)
                                    ) {
                                        Text(
                                            text = if (reserved > 0.001) "متاح $available ${item.unit}" else if (isOut) "نفد (0)" else "${item.currentStock} ${item.unit}",
                                            color = if (isOut) Color.Red else Color(0xFFED6C02),
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 12.sp,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // 8. Customer Debts Dialog (لي عند العملاء)
    if (showCustomerDebtsDialog) {
        val openSalesForAging by remember(viewModel) {
            viewModel.getAllOpenCreditSalesForAging()
        }.collectAsStateWithLifecycle(initialValue = emptyList())
        val agingSummary = remember(openSalesForAging) {
            com.example.util.CustomerAccountUtils.computeDebtAging(openSalesForAging)
        }
        val activeSettings = settings ?: com.example.data.model.StoreSettingsEntity()

        Dialog(onDismissRequest = { showCustomerDebtsDialog = false }) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.80f)
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("مبالغ مستحقة من العملاء (لي)", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                            Text("الإجمالي: ${formatCurrency(totalCustDebt ?: 0.0, currency)}", style = MaterialTheme.typography.bodySmall, color = Color(0xFF0288D1), fontWeight = FontWeight.SemiBold)
                        }
                        IconButton(onClick = { showCustomerDebtsDialog = false }) {
                            Icon(Icons.Default.Close, contentDescription = null)
                        }
                    }

                    if (agingSummary.items.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text("أعمار الديون (الفواتير المفتوحة):", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(
                                Triple("0-30 ي", agingSummary.bucket0To30, Color(0xFF2E7D32)),
                                Triple("31-60 ي", agingSummary.bucket31To60, Color(0xFFF57C00)),
                                Triple("61-90 ي", agingSummary.bucket61To90, Color(0xFFE65100)),
                                Triple("+90 ي", agingSummary.bucketOver90, Color(0xFFC62828))
                            ).forEach { (label, amount, col) ->
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = col.copy(alpha = 0.12f),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Column(modifier = Modifier.padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text(label, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = col)
                                        Text(
                                            text = "%.0f".format(java.util.Locale.US, amount),
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = col,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    if (customersWithDebt.isEmpty()) {
                        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Text("لا توجد مديونيات متأخرة على العملاء 🎉", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    } else {
                        LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(customersWithDebt, key = { it.id }, contentType = { "customer_debt" }) { cust ->
                                val oldestSale = remember(openSalesForAging, cust.id) {
                                    openSalesForAging.filter { it.customerId == cust.id }
                                        .minByOrNull { it.dueDate ?: it.createdAt }
                                }
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp).fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(cust.name, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                            if (cust.phone.isNotBlank()) {
                                                Text(cust.phone, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                        }
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Text(
                                                text = formatCurrency(cust.balance, currency),
                                                fontWeight = FontWeight.Bold,
                                                color = Color(0xFF0288D1),
                                                fontSize = 14.sp
                                            )
                                            if (cust.phone.isNotBlank()) {
                                                IconButton(
                                                    onClick = {
                                                        val overdueDays = oldestSale?.let {
                                                            com.example.util.CustomerAccountUtils.daysOverdue(it)
                                                        } ?: 0
                                                        val msg = com.example.util.CustomerAccountUtils.formatPaymentReminderMessage(
                                                            template = activeSettings.whatsappPaymentReminderTemplate,
                                                            customerName = cust.name,
                                                            dueAmount = cust.balance,
                                                            currency = currency,
                                                            storeName = activeSettings.storeName,
                                                            oldestOverdueInvoiceNumber = oldestSale?.invoiceNumber,
                                                            oldestOverdueDays = overdueDays
                                                        )
                                                        com.example.util.WhatsAppLauncher.openChat(
                                                            context = context,
                                                            rawPhone = cust.phone,
                                                            message = msg,
                                                            defaultCountryCode = activeSettings.defaultCountryCode,
                                                            allowEmptyPhone = false,
                                                            onError = { viewModel.showMessage(it) }
                                                        )
                                                    },
                                                    modifier = Modifier.size(36.dp).testTag("report_debt_reminder_${cust.id}")
                                                ) {
                                                    Icon(
                                                        Icons.Default.Send,
                                                        contentDescription = "تذكير بالدفع",
                                                        tint = Color(0xFF1B5E20),
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // 9. Supplier Payables Dialog (عليّ للموردين)
    if (showSupplierDebtsDialog) {
        Dialog(onDismissRequest = { showSupplierDebtsDialog = false }) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.75f)
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("مبالغ مستحقة للموردين (عليّ)", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                            Text("الإجمالي: ${formatCurrency(totalSuppDebt ?: 0.0, currency)}", style = MaterialTheme.typography.bodySmall, color = Color(0xFFE65100), fontWeight = FontWeight.SemiBold)
                        }
                        IconButton(onClick = { showSupplierDebtsDialog = false }) {
                            Icon(Icons.Default.Close, contentDescription = null)
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    if (suppliersWithDebt.isEmpty()) {
                        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Text("لا توجد مبالغ مستحقة عليك للموردين 🎉", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    } else {
                        LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(suppliersWithDebt, key = { it.id }, contentType = { "supplier_debt" }) { supp ->
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp).fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column {
                                            Text(supp.name, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                            if (supp.phone.isNotBlank()) {
                                                Text(supp.phone, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                        }
                                        Text(
                                            text = formatCurrency(supp.balance, currency),
                                            fontWeight = FontWeight.Bold,
                                            color = Color(0xFFE65100),
                                            fontSize = 14.sp
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // 10. Expense Category Details Dialog (On-demand Paged)
    selectedExpenseCategoryForDetails?.let { cat ->
        var expensePageLimit by remember(cat, startTime, endTime) { mutableIntStateOf(50) }
        val categoryTotal = remember(expensesByCategory, cat) {
            expensesByCategory.firstOrNull { it.first == cat }?.second ?: 0.0
        }
        val list by remember(viewModel, cat, startTime, endTime, expensePageLimit) {
            viewModel.getExpensesByCategoryBetweenPaged(cat, startTime, endTime, limit = expensePageLimit, offset = 0)
        }.collectAsStateWithLifecycle(initialValue = emptyList())
        Dialog(onDismissRequest = { selectedExpenseCategoryForDetails = null }) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.75f)
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text("مصروفات: $cat", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                            Text("إجمالي: ${formatCurrency(categoryTotal, currency)}", style = MaterialTheme.typography.bodySmall, color = Color(0xFFD32F2F))
                        }
                        IconButton(onClick = { selectedExpenseCategoryForDetails = null }) {
                            Icon(Icons.Default.Close, contentDescription = null)
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    val df = SimpleDateFormat("yyyy/MM/dd hh:mm a", Locale.getDefault())
                    LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(list, key = { it.id }, contentType = { "expense" }) { exp ->
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp).fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(exp.notes.ifBlank { exp.category }, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                        Text(df.format(Date(exp.date)), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        if (exp.accountName.isNotBlank()) {
                                            Text("من: ${exp.accountName}", fontSize = 10.sp, color = MaterialTheme.colorScheme.primary)
                                        }
                                    }
                                    Text(
                                        text = formatCurrency(exp.amount, currency),
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFFD32F2F),
                                        fontSize = 13.sp
                                    )
                                }
                            }
                        }
                        if (list.size >= expensePageLimit) {
                            item(key = "load_more_expenses") {
                                OutlinedButton(
                                    onClick = { expensePageLimit += 50 },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("reports_expenses_load_more_btn")
                                ) {
                                    Text("عرض المزيد (${list.size})")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}



