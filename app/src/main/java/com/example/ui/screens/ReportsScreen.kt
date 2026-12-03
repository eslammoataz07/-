package com.example.ui.screens

import android.app.DatePickerDialog
import android.content.Context
import androidx.activity.compose.BackHandler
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

enum class SimpleSummaryHelpTopic(val title: String, val explanation: String) {
    SALES(
        title = "كيف يُحسب «بعت بكام»؟",
        explanation = "هو صافي مبيعاتك الفعلية خلال الفترة المختارة (إجمالي فواتير البيع بعد خصم أي مرتجعات مبيعات في نفس الفترة)."
    ),
    PROFIT(
        title = "كيف يُحسب «كسبت كام»؟",
        explanation = "صافي الربح = ربح البيع (سعر البيع ناقص تكلفة شراء البضاعة المباعة والخامات المستهلكة) ناقص المصروفات زائد الإيرادات الأخرى خلال الفترة."
    ),
    EXPENSES(
        title = "كيف يُحسب «صرفت كام»؟",
        explanation = "مجموع كل مصروفات المحل المسجلة في الفترة المختارة (مثل الإيجار، الكهرباء، اليوميات، والشحن)، مرتبة حسب أعلى البنود."
    ),
    CAPITAL(
        title = "كيف يُحسب «رأس مالي دلوقتي»؟",
        explanation = "رأس مال المشروع الحالي = الفلوس الموجودة في الخزن والحسابات + قيمة البضاعة والخامات في المخزن بسعر الشراء + المبالغ المستحقة لك عند العملاء + سلف الموردين − المبالغ المستحقة عليك للموردين − الأرصدة الدائنة للعملاء."
    ),
    INVENTORY(
        title = "كيف يُحسب تقييم المخزون والربح المتوقع؟",
        explanation = "تكلفة المخزون تشمل كل الأصناف والخامات المتوفرة (بكمية أكبر من صفر) مضروبة في سعر الشراء.\nأما قيمة المخزون بسعر البيع والربح المتوقع فيُحسبان للمنتجات القابلة للبيع (PRODUCT) فقط بدون الخامات."
    )
}

fun buildSimpleSummaryShareText(
    periodLabel: String,
    report: UnifiedFinancialReport?,
    capitalSnapshot: CapitalSnapshot?,
    topExpenses: List<Pair<String, Double>>,
    currency: String
): String {
    return buildString {
        appendLine("📊 *ملخص المتجر البسيط*")
        appendLine("📅 الفترة: $periodLabel")
        appendLine("━━━━━━━━━━━━━━")
        if (report != null) {
            appendLine("💰 *بعت بكام:* ${formatCurrency(report.netSales, currency)} (${report.invoiceCount} فاتورة)")
            appendLine("📈 *كسبت كام:* ${formatCurrency(report.netProfit, currency)}")
            appendLine("   • ربح البيع ${formatCurrency(report.grossProfit, currency)} − المصروفات ${formatCurrency(report.expensesTotal, currency)} + إيرادات أخرى ${formatCurrency(report.otherIncomeTotal, currency)}")
            appendLine("💸 *صرفت كام:* ${formatCurrency(report.expensesTotal, currency)}")
            if (topExpenses.isNotEmpty()) {
                val topStr = topExpenses.take(3).joinToString(" ، ") { "${it.first}: ${formatCurrency(it.second, currency)}" }
                appendLine("   • أعلى البنود: $topStr")
            }
        } else {
            appendLine("💰 *بعت بكام:* —")
            appendLine("📈 *كسبت كام:* —")
            appendLine("💸 *صرفت كام:* —")
        }
        appendLine("━━━━━━━━━━━━━━")
        if (capitalSnapshot != null) {
            appendLine("🏦 *رأس مالي دلوقتي:* ${formatCurrency(capitalSnapshot.capital, currency)}")
            appendLine("   + فلوس في الخزن والحسابات: ${formatCurrency(capitalSnapshot.cash, currency)}")
            appendLine("   + بضاعة في المخزن (بسعر الشراء): ${formatCurrency(capitalSnapshot.inventoryCost, currency)}")
            appendLine("   + لي عند العملاء: ${formatCurrency(capitalSnapshot.receivables, currency)}")
            if (capitalSnapshot.supplierAdvances > 0.0) {
                appendLine("   + سلف عند الموردين: ${formatCurrency(capitalSnapshot.supplierAdvances, currency)}")
            }
            appendLine("   − عليّ للموردين: ${formatCurrency(capitalSnapshot.payables, currency)}")
            if (capitalSnapshot.customerCredits > 0.0) {
                appendLine("   − رصيد دائن للعملاء: ${formatCurrency(capitalSnapshot.customerCredits, currency)}")
            }
            appendLine("━━━━━━━━━━━━━━")
            appendLine("📦 *المخزون:*")
            appendLine("   • تكلفة المخزون (بسعر الشراء): ${formatCurrency(capitalSnapshot.inventoryCost, currency)}")
            appendLine("   • قيمة المخزون (بسعر البيع): ${formatCurrency(capitalSnapshot.inventoryRetail, currency)}")
            appendLine("   • الربح المتوقع لو بعت المخزون كله: ${formatCurrency(capitalSnapshot.expectedInventoryProfit, currency)} (${formatAmount(capitalSnapshot.expectedMarginPercent)}%)")
            appendLine("   • الأصناف المتوفرة: ${capitalSnapshot.itemsCount} صنف، ${formatQuantity(capitalSnapshot.totalUnits)} قطعة")
        } else {
            appendLine("🏦 *رأس مالي دلوقتي:* —")
            appendLine("📦 *المخزون:* —")
        }
    }.trim()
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
    val canViewProfit = currentUser?.hasPermission(Permissions.REPORTS_PROFIT) == true
    val canManagePersonalTx = currentUser?.hasPermission(Permissions.ACCOUNTS_TRANSFER) == true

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
    boundsFlow.value = bounds

    // ==========================================
    // 1. CUMULATIVE PROJECT CASH (المفروض يكون معايا)
    // Up to endTime of selected period (SQL Aggregated by type)
    // ==========================================
    val cumulativeTotalsByType by remember(viewModel) {
        viewModel.cumulativeCashTotalsFor(boundsFlow.map { it.endMillis })
    }.collectAsStateWithLifecycle(initialValue = null)
    val isCumulativeLoaded = cumulativeTotalsByType != null
    val cumTotals = cumulativeTotalsByType ?: emptyMap()

    // Money In Breakdown (Cumulative)
    val cumSalesCash = cumTotals[TransactionType.SALE_PAYMENT.name] ?: 0.0
    val cumCustomerCollections = cumTotals[TransactionType.CUSTOMER_PAYMENT.name] ?: 0.0
    val cumOtherIncomes = cumTotals[TransactionType.INCOME.name] ?: 0.0
    val cumPersonalDeposits = cumTotals[TransactionType.PERSONAL_DEPOSIT.name] ?: 0.0
    val cumInitialBalance = cumTotals[TransactionType.INITIAL_BALANCE.name] ?: 0.0

    // Total Money In
    val cumTotalMoneyIn = cumSalesCash + cumCustomerCollections + cumOtherIncomes + cumPersonalDeposits + cumInitialBalance

    // Money Out Breakdown (Cumulative)
    val cumPurchasesCash = cumTotals[TransactionType.PURCHASE_PAYMENT.name] ?: 0.0
    val cumExpensesCash = cumTotals[TransactionType.EXPENSE.name] ?: 0.0
    val cumSupplierPayments = cumTotals[TransactionType.SUPPLIER_PAYMENT.name] ?: 0.0
    val cumSaleRefunds = cumTotals[TransactionType.SALE_RETURN_REFUND.name] ?: 0.0
    val cumPersonalWithdrawals = cumTotals[TransactionType.PERSONAL_WITHDRAWAL.name] ?: 0.0

    // Total Money Out
    val cumTotalMoneyOut = cumPurchasesCash + cumExpensesCash + cumSupplierPayments + cumSaleRefunds + cumPersonalWithdrawals

    // Expected Project Cash Balance (المفروض يكون معايا)
    val expectedProjectCash = cumTotalMoneyIn - cumTotalMoneyOut

    // Period-specific Transactions (Bounded by startTime..endTime)
    val periodTx by remember(viewModel) {
        boundsFlow
            .flatMapLatest { b -> viewModel.getTransactionsBetween(b.startMillis, b.endMillis) }
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    val periodPersonalWithdrawals = remember(periodTx) {
        periodTx.filter { it.type == TransactionType.PERSONAL_WITHDRAWAL.name }.sumOf { it.amount }
    }
    val periodPersonalDeposits = remember(periodTx) {
        periodTx.filter { it.type == TransactionType.PERSONAL_DEPOSIT.name }.sumOf { it.amount }
    }
    val periodMoneyIn = remember(periodTx) {
        periodTx.filter {
            it.type in listOf(
                TransactionType.SALE_PAYMENT.name,
                TransactionType.CUSTOMER_PAYMENT.name,
                TransactionType.INCOME.name,
                TransactionType.PERSONAL_DEPOSIT.name
            )
        }.sumOf { it.amount }
    }
    val periodMoneyOut = remember(periodTx) {
        periodTx.filter {
            it.type in listOf(
                TransactionType.PURCHASE_PAYMENT.name,
                TransactionType.EXPENSE.name,
                TransactionType.SUPPLIER_PAYMENT.name,
                TransactionType.SALE_RETURN_REFUND.name,
                TransactionType.PERSONAL_WITHDRAWAL.name
            )
        }.sumOf { it.amount }
    }

    // Recent Personal Transactions in the selected range (up to 10 latest)
    val recentPersonalTransactions = remember(periodTx) {
        periodTx
            .filter { it.type == TransactionType.PERSONAL_WITHDRAWAL.name || it.type == TransactionType.PERSONAL_DEPOSIT.name }
            .sortedByDescending { it.date }
            .take(10)
    }

    // ==========================================
    // 2. PERIOD SALES & EXPENSES (Bounded by startTime..endTime)
    // ==========================================

    val periodSales by remember(viewModel) {
        boundsFlow
            .flatMapLatest { b ->
                viewModel.getSalesBetween(b.startMillis, b.endMillis)
                    .map { list -> list.filter { it.status != SaleStatus.VOIDED.name } }
            }
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    val periodReturns by remember(viewModel) {
        boundsFlow
            .flatMapLatest { b ->
                viewModel.getReturnsBetween(b.startMillis, b.endMillis)
                    .map { list -> list.filter { it.type == ReturnType.SALE_RETURN.name } }
            }
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val periodReturnsTotal = remember(periodReturns) { periodReturns.sumOf { it.totalAmount } }

    val periodExpenses by remember(viewModel) {
        boundsFlow
            .flatMapLatest { b -> viewModel.getExpensesBetween(b.startMillis, b.endMillis) }
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val periodExpensesTotal = remember(periodExpenses) { periodExpenses.sumOf { it.amount } }

    val periodIncomes by remember(viewModel) {
        boundsFlow
            .flatMapLatest { b -> viewModel.getIncomesBetween(b.startMillis, b.endMillis) }
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val periodIncomesTotal = remember(periodIncomes) { periodIncomes.sumOf { it.amount } }

    val rawPeriodItems by remember(viewModel) {
        boundsFlow
            .flatMapLatest { b -> viewModel.getSaleItemsForSalesBetween(b.startMillis, b.endMillis) }
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    val periodItems = remember(rawPeriodItems, periodSales) {
        val saleIds = periodSales.asSequence().map { it.id }.toHashSet()
        rawPeriodItems.filter { it.saleId in saleIds }
    }

    // Unified Single Source of Truth Profit & Metrics Calculation via ProfitCalculator on bounded queries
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

    // Top Selling Items in Period
    val topSellingItems = remember(periodItems) {
        periodItems
            .groupBy { it.productId.ifBlank { it.productName } }
            .map { (_, items) ->
                val first = items.first()
                TopItemSummary(
                    productId = first.productId,
                    productName = first.productName,
                    itemType = first.itemType,
                    quantity = items.sumOf { it.quantity },
                    totalRevenue = items.sumOf { it.subtotal },
                    salesCount = items.map { it.saleId }.distinct().size
                )
            }
            .sortedByDescending { it.quantity }
            .take(5)
    }

    // Current Stock Status (Always shows current inventory)
    val allActiveCatalog = remember(products) {
        products.filter { it.isActive && it.itemType != ItemType.SERVICE.name }
    }
    val lowStockProducts = remember(products) {
        products.filter { it.isActive && it.itemType == ItemType.PRODUCT.name && it.currentStock <= it.minStock }
    }
    val lowStockMaterials = remember(products) {
        products.filter { it.isActive && it.itemType == ItemType.MATERIAL.name && it.currentStock <= it.minStock }
    }

    // Current Debts
    val suppliersWithDebt = remember(suppliers) {
        suppliers.filter { it.balance > 0 }
    }

    // Expenses by Category
    val expensesByCategory = remember(periodExpenses) {
        periodExpenses
            .groupBy { it.category.ifBlank { "مصروفات عامة" } }
            .map { (cat, list) ->
                Pair(cat, list.sumOf { it.amount })
            }
            .sortedByDescending { it.second }
    }

    val dateFormat = remember { SimpleDateFormat("yyyy/MM/dd", Locale.getDefault()) }
    val isPeriodEmpty = periodSales.isEmpty() && periodExpenses.isEmpty() && periodReturns.isEmpty()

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
                            subtitle = "${periodExpenses.size} عملية صرف",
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
                                if (periodSales.isNotEmpty()) {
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
                            Button(
                                onClick = {
                                    val file = ExcelExportHelper.exportInventoryToExcel(context, products, categories, currency)
                                    ShareHelper.shareXlsxFile(context, file, "جرد المخزون وتقييم البضاعة")
                                },
                                shape = RoundedCornerShape(8.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Icon(Icons.Default.FileDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("سحب XLSX", fontSize = 12.sp)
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
                            Button(
                                onClick = {
                                    val file = ExcelExportHelper.exportCustomersToExcel(context, allCustomers, currency)
                                    ShareHelper.shareXlsxFile(context, file, "داتا وحسابات العملاء")
                                },
                                shape = RoundedCornerShape(8.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Icon(Icons.Default.FileDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("سحب XLSX", fontSize = 12.sp)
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
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Icon(Icons.Default.FileDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("سحب XLSX", fontSize = 12.sp)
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
            cumPurchasesCash = cumPurchasesCash,
            cumExpensesCash = cumExpensesCash,
            cumSupplierPayments = cumSupplierPayments,
            cumSaleRefunds = cumSaleRefunds,
            cumPersonalWithdrawals = cumPersonalWithdrawals,
            currency = currency,
            onDismiss = { showExpectedCashDetailsDialog = false }
        )
    }

    // 4. Invoices List Dialog for Selected Period
    if (showInvoicesListDialog) {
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

                    if (periodSales.isEmpty()) {
                        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Text("لا توجد فواتير لهذه الفترة", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    } else {
                        val timeFormat = SimpleDateFormat("hh:mm a - yyyy/MM/dd", Locale.getDefault())
                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(periodSales, key = { it.id }, contentType = { "sale" }) { sale ->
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

    // 6. Item Sales History Dialog
    selectedTopItemForDetails?.let { item ->
        val itemTransactions = remember(periodItems, item) {
            periodItems.filter { (it.productId.isNotBlank() && it.productId == item.productId) || it.productName == item.productName }
        }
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
                            val parentSale = periodSales.find { it.id == lineItem.saleId }
                            val df = SimpleDateFormat("yyyy/MM/dd hh:mm a", Locale.getDefault())
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        if (parentSale != null) {
                                            selectedSaleForDetails = parentSale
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
                                            text = if (parentSale != null) "فاتورة #${com.example.util.InvoiceNumbering.format(parentSale.invoiceNumber)} (${parentSale.customerName})" else "فاتورة بيع",
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 12.sp
                                        )
                                        if (parentSale != null) {
                                            Text(df.format(Date(parentSale.createdAt)), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                    Column(horizontalAlignment = Alignment.End) {
                                        Text("${formatQuantity(lineItem.quantity)} × ${formatCurrency(lineItem.unitPrice, currency)}", fontSize = 11.sp)
                                        Text(formatCurrency(lineItem.subtotal, currency), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                                    }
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
                            val isOut = item.currentStock <= 0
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
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = if (isOut) Color.Red.copy(alpha = 0.15f) else Color(0xFFED6C02).copy(alpha = 0.15f)
                                    ) {
                                        Text(
                                            text = if (isOut) "نفد (0)" else "${item.currentStock} ${item.unit}",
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
        Dialog(onDismissRequest = { showCustomerDebtsDialog = false }) {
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
                            Text("مبالغ مستحقة من العملاء (لي)", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                            Text("الإجمالي: ${formatCurrency(totalCustDebt ?: 0.0, currency)}", style = MaterialTheme.typography.bodySmall, color = Color(0xFF0288D1), fontWeight = FontWeight.SemiBold)
                        }
                        IconButton(onClick = { showCustomerDebtsDialog = false }) {
                            Icon(Icons.Default.Close, contentDescription = null)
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
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp).fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column {
                                            Text(cust.name, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                            if (cust.phone.isNotBlank()) {
                                                Text(cust.phone, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                        }
                                        Text(
                                            text = formatCurrency(cust.balance, currency),
                                            fontWeight = FontWeight.Bold,
                                            color = Color(0xFF0288D1),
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

    // 10. Expense Category Details Dialog
    selectedExpenseCategoryForDetails?.let { cat ->
        val list = remember(periodExpenses, cat) {
            periodExpenses.filter { it.category.ifBlank { "مصروفات عامة" } == cat }
        }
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
                            Text("إجمالي: ${formatCurrency(list.sumOf { it.amount }, currency)}", style = MaterialTheme.typography.bodySmall, color = Color(0xFFD32F2F))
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
                    }
                }
            }
        }
    }
}

// ==========================================
// CASH AUDIT DIALOG (جرد النقدية الفعلية ومقارنتها)
// ==========================================
@Composable
fun CashAuditDialog(
    expectedCash: Double,
    currency: String,
    onDismiss: () -> Unit
) {
    var actualCashInput by remember { mutableStateOf("") }
    val actualCash = actualCashInput.toDoubleOrNull()
    val difference = if (actualCash != null) actualCash - expectedCash else null

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth().dialogMaxWidth().padding(horizontal = 4.dp)
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.size(32.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.PriceCheck, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                            }
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "جرد النقدية الفعلية",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "إغلاق")
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Expected Cash Card
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            text = "المفروض يكون معايا (النقدية المتوقعة):",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = formatCurrency(expectedCash, currency),
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Actual Cash Input Field
                OutlinedTextField(
                    value = actualCashInput,
                    onValueChange = { actualCashInput = it },
                    label = { Text("الموجود فعلياً بالدرج / الخزينة ($currency) *") },
                    placeholder = { Text("مثال: 3200") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth().testTag("actual_cash_input"),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp)
                )

                // Comparison & Difference Result
                if (difference != null) {
                    Spacer(modifier = Modifier.height(14.dp))
                    val diffAbs = abs(difference)
                    val isExact = diffAbs < 0.01
                    val isDeficit = difference < -0.01
                    val isSurplus = difference > 0.01

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = when {
                            isExact -> Color(0xFF2E7D32).copy(alpha = 0.12f)
                            isDeficit -> Color(0xFFD32F2F).copy(alpha = 0.12f)
                            else -> Color(0xFF0288D1).copy(alpha = 0.12f)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "الفرق بين المتوقع والفعلي:",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp
                                )
                                Text(
                                    text = "${if (difference > 0) "+" else ""}${formatCurrency(difference, currency)}",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 16.sp,
                                    color = when {
                                        isExact -> Color(0xFF2E7D32)
                                        isDeficit -> Color(0xFFD32F2F)
                                        else -> Color(0xFF0288D1)
                                    }
                                )
                            }

                            Spacer(modifier = Modifier.height(6.dp))

                            Text(
                                text = when {
                                    isExact -> "🟢 الرصيد الفعلي مطابق تماماً للرصيد المتوقع بناءً على الحركات المسجلة."
                                    isDeficit -> "يوجد فرق قدره ${formatCurrency(diffAbs, currency)} أقل من الرصيد المتوقع حسب الحركات المسجلة."
                                    else -> "يوجد فرق قدره ${formatCurrency(diffAbs, currency)} زيادة عن الرصيد المتوقع حسب الحركات المسجلة."
                                },
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))

                Button(
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("تم / إغلاق")
                }
            }
        }
    }
}

// ==========================================
// ADD PERSONAL TRANSACTION DIALOG (سحب شخصي / إيداع شخصي)
// ==========================================
@Composable
fun AddPersonalTransactionDialog(
    accounts: List<AccountEntity>,
    currency: String,
    onDismiss: () -> Unit,
    onConfirm: (TransactionType, Double, String, String, Long) -> Unit
) {
    val context = LocalContext.current
    var selectedType by remember { mutableStateOf(TransactionType.PERSONAL_WITHDRAWAL) }
    var amountInput by remember { mutableStateOf("") }
    var notesInput by remember { mutableStateOf("") }
    var selectedAccountId by remember { mutableStateOf(accounts.firstOrNull { it.isDefault }?.id ?: accounts.firstOrNull()?.id ?: "acc_cash") }
    var selectedDate by remember { mutableLongStateOf(System.currentTimeMillis()) }

    val amount = amountInput.toDoubleOrNull()
    val isValid = amount != null && amount > 0
    val dateFormat = remember { SimpleDateFormat("yyyy/MM/dd", Locale.getDefault()) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth().dialogMaxWidth().padding(horizontal = 4.dp)
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "تسجيل حركة شخصية",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "إغلاق")
                    }
                }

                Text(
                    text = "سحب أو إيداع أموال خاصة بصاحب المشروع للفصل بين أموالك الخاصة ومال المشروع",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(14.dp))

                // Type Toggle (سحب شخصي vs إيداع شخصي)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = selectedType == TransactionType.PERSONAL_WITHDRAWAL,
                        onClick = { selectedType = TransactionType.PERSONAL_WITHDRAWAL },
                        label = { Text("👤 سحب شخصي (-)", fontWeight = FontWeight.Bold) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = Color(0xFFE65100).copy(alpha = 0.2f),
                            selectedLabelColor = Color(0xFFE65100)
                        ),
                        modifier = Modifier.weight(1f)
                    )

                    FilterChip(
                        selected = selectedType == TransactionType.PERSONAL_DEPOSIT,
                        onClick = { selectedType = TransactionType.PERSONAL_DEPOSIT },
                        label = { Text("👤 إيداع شخصي (+)", fontWeight = FontWeight.Bold) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = Color(0xFF0288D1).copy(alpha = 0.2f),
                            selectedLabelColor = Color(0xFF0288D1)
                        ),
                        modifier = Modifier.weight(1f)
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Amount
                OutlinedTextField(
                    value = amountInput,
                    onValueChange = { amountInput = it },
                    label = { Text("المبلغ ($currency) *") },
                    placeholder = { Text("مثال: 500") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth().testTag("personal_tx_amount_input"),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp)
                )

                Spacer(modifier = Modifier.height(10.dp))

                // Date Picker Button
                OutlinedCard(
                    onClick = {
                        showDatePickerDialog(context, selectedDate) { selected ->
                            selectedDate = selected
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp).fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.CalendarToday, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("تاريخ الحركة:", style = MaterialTheme.typography.bodySmall)
                        }
                        Text(dateFormat.format(Date(selectedDate)), fontWeight = FontWeight.Bold)
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Note
                OutlinedTextField(
                    value = notesInput,
                    onValueChange = { notesInput = it },
                    label = { Text("ملاحظة (اختيارية)") },
                    placeholder = { Text(if (selectedType == TransactionType.PERSONAL_WITHDRAWAL) "مثال: مصروف شخصي للبيت" else "مثال: دعم سيولة نقدية") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp)
                )

                if (accounts.size > 1) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text("الحساب / الخزينة:", style = MaterialTheme.typography.labelSmall)
                    Spacer(modifier = Modifier.height(4.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(accounts, key = { it.id }, contentType = { "account" }) { acc ->
                            FilterChip(
                                selected = selectedAccountId == acc.id,
                                onClick = { selectedAccountId = acc.id },
                                label = { Text(acc.name, fontSize = 11.sp) }
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("إلغاء")
                    }

                    Button(
                        onClick = {
                            if (isValid) {
                                onConfirm(selectedType, amount!!, selectedAccountId, notesInput.trim(), selectedDate)
                            }
                        },
                        enabled = isValid,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (selectedType == TransactionType.PERSONAL_WITHDRAWAL) Color(0xFFE65100) else Color(0xFF0288D1)
                        ),
                        modifier = Modifier.weight(1.5f).testTag("save_personal_tx_button"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(if (selectedType == TransactionType.PERSONAL_WITHDRAWAL) "تأكيد السحب" else "تأكيد الإيداع")
                    }
                }
            }
        }
    }
}

// ==========================================
// EXPECTED CASH DETAILS BREAKDOWN DIALOG
// ==========================================
@Composable
fun ExpectedCashDetailsDialog(
    expectedCash: Double,
    cumInitialBalance: Double,
    cumSalesCash: Double,
    cumCustomerCollections: Double,
    cumOtherIncomes: Double,
    cumPersonalDeposits: Double,
    cumPurchasesCash: Double,
    cumExpensesCash: Double,
    cumSupplierPayments: Double,
    cumSaleRefunds: Double,
    cumPersonalWithdrawals: Double,
    currency: String,
    onDismiss: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.85f)
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("تفاصيل رصيد المشروع", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                        Text("كيف تم حساب (المفروض يكون معايا)", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "إغلاق")
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Header Card
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp).fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("الرصيد المتوقع الإجمالي:", fontWeight = FontWeight.Bold)
                                Text(
                                    formatCurrency(expectedCash, currency),
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 16.sp,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }

                    // Section: أموال دخلت (+)
                    item {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text("🟢 الأموال النقدية التي دخلت (+):", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = Color(0xFF2E7D32))
                    }

                    if (cumInitialBalance > 0) {
                        item {
                            CashBreakdownRow("رصيد بداية المشروع", "+${formatCurrency(cumInitialBalance, currency)}", Color(0xFF2E7D32))
                        }
                    }
                    item {
                        CashBreakdownRow("مبيعات نقدية محصلة", "+${formatCurrency(cumSalesCash, currency)}", Color(0xFF2E7D32))
                    }
                    if (cumCustomerCollections > 0) {
                        item {
                            CashBreakdownRow("تحصيلات ديون من العملاء", "+${formatCurrency(cumCustomerCollections, currency)}", Color(0xFF2E7D32))
                        }
                    }
                    if (cumOtherIncomes > 0) {
                        item {
                            CashBreakdownRow("إيرادات نقدية أخرى", "+${formatCurrency(cumOtherIncomes, currency)}", Color(0xFF2E7D32))
                        }
                    }
                    if (cumPersonalDeposits > 0) {
                        item {
                            CashBreakdownRow("إيداعات شخصية لصاحب المشروع", "+${formatCurrency(cumPersonalDeposits, currency)}", Color(0xFF0288D1))
                        }
                    }

                    // Section: أموال خرجت (-)
                    item {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text("🔴 الأموال النقدية التي خرجت (-):", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = Color(0xFFD32F2F))
                    }

                    item {
                        CashBreakdownRow("مشتريات مدفوعة نقداً", "-${formatCurrency(cumPurchasesCash, currency)}", Color(0xFFD32F2F))
                    }
                    item {
                        CashBreakdownRow("مصروفات مدفوعة نقداً", "-${formatCurrency(cumExpensesCash, currency)}", Color(0xFFD32F2F))
                    }
                    if (cumSupplierPayments > 0) {
                        item {
                            CashBreakdownRow("مدفوعات سداد للموردين", "-${formatCurrency(cumSupplierPayments, currency)}", Color(0xFFD32F2F))
                        }
                    }
                    if (cumSaleRefunds > 0) {
                        item {
                            CashBreakdownRow("مرتجعات نقدية مستردة للعملاء", "-${formatCurrency(cumSaleRefunds, currency)}", Color(0xFFD32F2F))
                        }
                    }
                    if (cumPersonalWithdrawals > 0) {
                        item {
                            CashBreakdownRow("سحوبات شخصية لصاحب المشروع", "-${formatCurrency(cumPersonalWithdrawals, currency)}", Color(0xFFE65100))
                        }
                    }

                    item {
                        Spacer(modifier = Modifier.height(6.dp))
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "ملاحظة: هذا الرصيد يحسب النقدية الفعلية فقط، ولا يحسب المبيعات الآجلة أو ديون العملاء كأنها دخلت، ولا يعتبر المخزون كأنه كاش موجود.",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                Button(
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("إغلاق")
                }
            }
        }
    }
}

@Composable
fun CashBreakdownRow(title: String, amount: String, color: Color) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(10.dp).fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(title, fontSize = 12.sp)
            Text(amount, fontWeight = FontWeight.Bold, fontSize = 13.sp, color = color)
        }
    }
}

@Composable
fun ReportSectionHeader(title: String) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.height(4.dp))
        Divider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
    }
}

@Composable
fun ReportMetricCard(
    title: String,
    value: String,
    subtitle: String? = null,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    iconColor: Color,
    modifier: Modifier = Modifier,
    isWarning: Boolean = false
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Surface(
                    shape = CircleShape,
                    color = iconColor.copy(alpha = 0.12f),
                    modifier = Modifier.size(28.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(icon, contentDescription = null, tint = iconColor, modifier = Modifier.size(16.dp))
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                fontSize = 17.sp,
                color = if (isWarning) Color(0xFFED6C02) else MaterialTheme.colorScheme.onSurface
            )

            if (subtitle != null) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 10.sp,
                    color = if (isWarning) Color(0xFFED6C02) else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

fun formatCurrency(amount: Double, currency: String): String {
    return String.format(Locale.US, "%,.2f %s", amount, currency)
}

fun formatQuantity(quantity: Double): String {
    return if (quantity % 1.0 == 0.0) {
        quantity.toLong().toString()
    } else {
        String.format(Locale.US, "%.2f", quantity).trimEnd('0').trimEnd('.')
    }
}

fun showDatePickerDialog(context: Context, initialDate: Long, onDateSelected: (Long) -> Unit) {
    val cal = Calendar.getInstance(com.example.domain.model.DateRangeHelper.CAIRO_TZ).apply { timeInMillis = initialDate }
    DatePickerDialog(
        context,
        { _, year, month, dayOfMonth ->
            val selected = Calendar.getInstance(com.example.domain.model.DateRangeHelper.CAIRO_TZ).apply {
                set(Calendar.YEAR, year)
                set(Calendar.MONTH, month)
                set(Calendar.DAY_OF_MONTH, dayOfMonth)
            }.timeInMillis
            onDateSelected(selected)
        },
        cal.get(Calendar.YEAR),
        cal.get(Calendar.MONTH),
        cal.get(Calendar.DAY_OF_MONTH)
    ).show()
}

@Composable
fun ExactProfitBreakdownDialog(
    grossSales: Double,
    returnsTotal: Double,
    netSales: Double,
    cogs: Double,
    grossProfit: Double,
    expenses: Double,
    otherIncomes: Double,
    netProfit: Double,
    hasMissingCost: Boolean,
    currency: String,
    periodLabel: String,
    onDismiss: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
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
                        Text("📊 تفاصيل حساب الربح الدقيق", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold))
                        Text("الفترة: $periodLabel", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = "إغلاق") }
                }

                Spacer(modifier = Modifier.height(10.dp))

                LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text("معادلة الحساب الدقيق:", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                                Text("صافي الربح = (المبيعات - المرتجعات) - تكلفة البضاعة المباعة (بعد رد المرتجع) + الإيرادات الأخرى - المصروفات التشغيلية", fontSize = 11.sp)
                            }
                        }
                    }

                    item {
                        BreakdownRowItem(title = "1. إجمالي مبيعات الفواتير:", value = "+${formatCurrency(grossSales, currency)}", color = Color(0xFF2E7D32), subtitle = "إجمالي قيمة فواتير البيع المنشأة خلال الفترة")
                    }
                    item {
                        BreakdownRowItem(title = "2. المرتجعات المخصومة:", value = "-${formatCurrency(returnsTotal, currency)}", color = Color(0xFFE65100), subtitle = "قيمة المنتجات المسترجعة المردودة للعملاء")
                    }
                    item {
                        BreakdownRowItem(title = "3. صافي إيراد المبيعات:", value = formatCurrency(netSales, currency), color = MaterialTheme.colorScheme.primary, isBold = true, subtitle = "المبيعات الفعلية بعد استبعاد المرتجعات")
                    }
                    item {
                        BreakdownRowItem(title = "4. تكلفة البضاعة المباعة (COGS):", value = "-${formatCurrency(cogs, currency)}", color = Color(0xFFD32F2F), subtitle = "سعر شراء الأصناف المباعة (مع استبعاد تكلفة المرتجع)")
                    }
                    item {
                        BreakdownRowItem(title = "5. مجمل الربح التجاري:", value = formatCurrency(grossProfit, currency), color = if (grossProfit >= 0) Color(0xFF1B5E20) else Color(0xFFD32F2F), isBold = true, subtitle = "صافي المبيعات ناقص تكلفة البضاعة")
                    }
                    item {
                        BreakdownRowItem(title = "6. المصروفات التشغيلية:", value = "-${formatCurrency(expenses, currency)}", color = Color(0xFFD32F2F), subtitle = "إيجار، رواتب، فواتير، ومصروفات نثرية")
                    }
                    if (otherIncomes > 0) {
                        item {
                            BreakdownRowItem(title = "7. إيرادات أخرى:", value = "+${formatCurrency(otherIncomes, currency)}", color = Color(0xFF0288D1), subtitle = "إيرادات خارج نشاط البيع المباشر")
                        }
                    }
                    item {
                        Divider(modifier = Modifier.padding(vertical = 4.dp))
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (netProfit >= 0) Color(0xFFE8F5E9) else Color(0xFFFFEBEE),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp).fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column {
                                    Text("صافي الربح الدقيق للنشاط", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                                    Text(if (netProfit >= 0) "أرباح محققة للفترة" else "خسائر مسجلة للفترة", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Text(
                                    text = formatCurrency(netProfit, currency),
                                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                                    color = if (netProfit >= 0) Color(0xFF1B5E20) else Color(0xFFD32F2F)
                                )
                            }
                        }
                    }
                    if (hasMissingCost) {
                        item {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = Color(0xFFFFF3E0),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.Warning, contentDescription = null, tint = Color(0xFFE65100), modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("ملاحظة: بعض الأصناف المباعة ليس لها سعر شراء مسجل في كارت الصنف، مما قد يجعل الربح أعلى من الواقع حتى يتم تسجيل سعر الشراء.", fontSize = 11.sp, color = Color(0xFFE65100))
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                Button(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
                    Text("إغلاق")
                }
            }
        }
    }
}

@Composable
fun BreakdownRowItem(
    title: String,
    value: String,
    color: Color,
    subtitle: String,
    isBold: Boolean = false
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)),
        shape = RoundedCornerShape(10.dp)
    ) {
        Row(
            modifier = Modifier.padding(12.dp).fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, fontWeight = if (isBold) FontWeight.Bold else FontWeight.SemiBold, fontSize = 13.sp)
                Text(subtitle, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(value, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = color)
        }
    }
}

fun formatAmount(amount: Double): String {
    return if (amount % 1.0 == 0.0) {
        amount.toLong().toString()
    } else {
        String.format(Locale.US, "%.2f", amount)
    }
}

@Composable
private fun SimpleSummaryHelpButton(
    contentDescription: String,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
        modifier = Modifier.size(28.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = "؟",
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
fun SimpleSummarySalesCard(
    isLoaded: Boolean,
    netSales: Double,
    invoiceCount: Int,
    currency: String,
    onHelpClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                        modifier = Modifier.size(34.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Default.PointOfSale,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "بعت بكام",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                }
                SimpleSummaryHelpButton(
                    contentDescription = "شرح بعت بكام",
                    onClick = onHelpClick
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = if (isLoaded) formatCurrency(netSales, currency) else "—",
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.primary
            )

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = if (isLoaded) "$invoiceCount فاتورة" else "—",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun SimpleSummaryProfitCard(
    isLoaded: Boolean,
    netProfit: Double,
    grossProfit: Double,
    expensesTotal: Double,
    otherIncomeTotal: Double,
    currency: String,
    onHelpClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val profitColor = if (!isLoaded) {
        MaterialTheme.colorScheme.onSurface
    } else if (netProfit >= 0.0) {
        Color(0xFF2E7D32)
    } else {
        Color(0xFFD32F2F)
    }

    Card(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = CircleShape,
                        color = profitColor.copy(alpha = 0.12f),
                        modifier = Modifier.size(34.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (!isLoaded || netProfit >= 0.0) Icons.Default.TrendingUp else Icons.Default.TrendingDown,
                                contentDescription = null,
                                tint = profitColor,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "كسبت كام",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                }
                SimpleSummaryHelpButton(
                    contentDescription = "شرح كسبت كام",
                    onClick = onHelpClick
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = if (isLoaded) formatCurrency(netProfit, currency) else "—",
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = profitColor
            )

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = if (isLoaded) {
                    "ربح البيع ${formatCurrency(grossProfit, currency)} − المصروفات ${formatCurrency(expensesTotal, currency)} + إيرادات أخرى ${formatCurrency(otherIncomeTotal, currency)}"
                } else {
                    "—"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun SimpleSummaryExpensesCard(
    isLoaded: Boolean,
    expensesTotal: Double,
    topCategories: List<Pair<String, Double>>,
    currency: String,
    onHelpClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val expenseColor = Color(0xFFD32F2F)
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = CircleShape,
                        color = expenseColor.copy(alpha = 0.12f),
                        modifier = Modifier.size(34.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Default.MoneyOff,
                                contentDescription = null,
                                tint = expenseColor,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "صرفت كام",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                }
                SimpleSummaryHelpButton(
                    contentDescription = "شرح صرفت كام",
                    onClick = onHelpClick
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = if (isLoaded) formatCurrency(expensesTotal, currency) else "—",
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = expenseColor
            )

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = when {
                    !isLoaded -> "—"
                    topCategories.isEmpty() -> "لا توجد مصروفات مسجلة في هذه الفترة"
                    else -> topCategories.joinToString(" • ") { "${it.first}: ${formatCurrency(it.second, currency)}" }
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun SimpleSummaryCapitalCard(
    snapshot: CapitalSnapshot?,
    currency: String,
    onHelpClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isLoaded = snapshot != null
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = CircleShape,
                        color = Color(0xFF0288D1).copy(alpha = 0.12f),
                        modifier = Modifier.size(34.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Default.AccountBalanceWallet,
                                contentDescription = null,
                                tint = Color(0xFF0288D1),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "رأس مالي دلوقتي",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                }
                SimpleSummaryHelpButton(
                    contentDescription = "شرح رأس مالي دلوقتي",
                    onClick = onHelpClick
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = if (isLoaded) formatCurrency(snapshot!!.capital, currency) else "—",
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = Color(0xFF0288D1)
            )

            Spacer(modifier = Modifier.height(10.dp))
            Divider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Spacer(modifier = Modifier.height(8.dp))

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SimpleSummaryBreakdownRow(
                    label = "+ فلوس في الخزن والحسابات",
                    value = if (isLoaded) formatCurrency(snapshot!!.cash, currency) else "—",
                    valueColor = Color(0xFF2E7D32)
                )
                SimpleSummaryBreakdownRow(
                    label = "+ بضاعة في المخزن (بسعر الشراء)",
                    value = if (isLoaded) formatCurrency(snapshot!!.inventoryCost, currency) else "—",
                    valueColor = Color(0xFF2E7D32)
                )
                SimpleSummaryBreakdownRow(
                    label = "+ لي عند العملاء",
                    value = if (isLoaded) formatCurrency(snapshot!!.receivables, currency) else "—",
                    valueColor = Color(0xFF0288D1)
                )
                if (isLoaded && snapshot!!.supplierAdvances > 0.0) {
                    SimpleSummaryBreakdownRow(
                        label = "+ سلف عند الموردين",
                        value = formatCurrency(snapshot.supplierAdvances, currency),
                        valueColor = Color(0xFF0288D1)
                    )
                }
                SimpleSummaryBreakdownRow(
                    label = "− عليّ للموردين",
                    value = if (isLoaded) formatCurrency(snapshot!!.payables, currency) else "—",
                    valueColor = Color(0xFFE65100)
                )
                if (isLoaded && snapshot!!.customerCredits > 0.0) {
                    SimpleSummaryBreakdownRow(
                        label = "− رصيد دائن للعملاء",
                        value = formatCurrency(snapshot.customerCredits, currency),
                        valueColor = Color(0xFFE65100)
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = "رأس المال = فلوس + بضاعة بسعر الشراء + لي عند العملاء − عليّ للموردين",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun SimpleSummaryInventoryCard(
    snapshot: CapitalSnapshot?,
    currency: String,
    onHelpClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isLoaded = snapshot != null
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = CircleShape,
                        color = Color(0xFF2E7D32).copy(alpha = 0.12f),
                        modifier = Modifier.size(34.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Default.Inventory2,
                                contentDescription = null,
                                tint = Color(0xFF2E7D32),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "المخزون",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                }
                SimpleSummaryHelpButton(
                    contentDescription = "شرح المخزون",
                    onClick = onHelpClick
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SimpleSummaryBreakdownRow(
                    label = "تكلفة المخزون (بسعر الشراء)",
                    value = if (isLoaded) formatCurrency(snapshot!!.inventoryCost, currency) else "—",
                    valueColor = MaterialTheme.colorScheme.onSurface
                )
                SimpleSummaryBreakdownRow(
                    label = "قيمة المخزون (بسعر البيع)",
                    value = if (isLoaded) formatCurrency(snapshot!!.inventoryRetail, currency) else "—",
                    valueColor = MaterialTheme.colorScheme.primary
                )
                SimpleSummaryBreakdownRow(
                    label = "الربح المتوقع لو بعت المخزون كله",
                    value = if (isLoaded) {
                        "${formatCurrency(snapshot!!.expectedInventoryProfit, currency)} (${formatAmount(snapshot.expectedMarginPercent)}%)"
                    } else {
                        "—"
                    },
                    valueColor = Color(0xFF2E7D32)
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = if (isLoaded) {
                    "${snapshot!!.itemsCount} صنف، ${formatQuantity(snapshot.totalUnits)} قطعة"
                } else {
                    "—"
                },
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (isLoaded && (snapshot!!.missingCostCount > 0 || snapshot.negativeStockCount > 0)) {
                Spacer(modifier = Modifier.height(8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (snapshot.missingCostCount > 0) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFFED6C02).copy(alpha = 0.12f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Default.Warning,
                                    contentDescription = null,
                                    tint = Color(0xFFED6C02),
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "${snapshot.missingCostCount} صنف بدون سعر شراء — الربح المتوقع تقديري",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color(0xFFED6C02)
                                )
                            }
                        }
                    }

                    if (snapshot.negativeStockCount > 0) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFFD32F2F).copy(alpha = 0.12f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Default.ErrorOutline,
                                    contentDescription = null,
                                    tint = Color(0xFFD32F2F),
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "${snapshot.negativeStockCount} صنف مخزونه بالسالب",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color(0xFFD32F2F)
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = "الخامات تُحسب في التكلفة فقط",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SimpleSummaryBreakdownRow(
    label: String,
    value: String,
    valueColor: Color
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
            color = valueColor
        )
    }
}

