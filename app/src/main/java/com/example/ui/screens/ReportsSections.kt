package com.example.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.dao.CustomerTypeSalesSummaryRow
import com.example.data.local.dao.PriceTierSalesSummaryRow
import com.example.data.local.dao.SaleReturnByReasonRow
import com.example.data.model.DamagedStockReason
import com.example.data.model.PriceTier
import com.example.data.model.TransactionType
import com.example.ui.MainViewModel
import com.example.util.ExcelExportHelper
import com.example.util.PaymentMethodReportRow
import com.example.util.ShareHelper
import com.example.util.SplitPaymentCalculator
import com.example.util.UnitPolicy
import com.example.util.round2
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReportsTopBar(
    canViewSalesReports: Boolean,
    onBack: () -> Unit,
    onExportClick: () -> Unit
) {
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
                    onClick = onExportClick,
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

@Composable
internal fun ReportsSimpleSummarySection(
    data: ReportsDataState,
    periodState: ReportsPeriodState,
    dialogState: ReportsDialogState,
    isWide: Boolean
) {
    val context = LocalContext.current
    val simplePeriods = remember {
        listOf(
            ReportPeriod.TODAY,
            ReportPeriod.THIS_WEEK,
            ReportPeriod.THIS_MONTH,
            ReportPeriod.THIS_YEAR,
            ReportPeriod.CUSTOM
        )
    }
    val report = data.metrics.unifiedReport
    val currency = data.currency

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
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
                        periodLabel = periodState.selectedPeriod.label,
                        report = data.metrics.unifiedReportState,
                        capitalSnapshot = data.capitalSnapshot,
                        topExpenses = data.metrics.expensesByCategory,
                        currency = currency
                    )
                    ShareHelper.shareText(context, text, "مشاركة الملخص")
                },
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier.testTag("simple_summary_share_button")
            ) {
                Icon(Icons.Default.Share, contentDescription = "مشاركة الملخص", modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("مشاركة الملخص", fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }

        ReportsPeriodChipsRow(
            periods = simplePeriods,
            selectedPeriod = periodState.selectedPeriod,
            onSelect = { periodState.selectedPeriod = it },
            modifier = Modifier.fillMaxWidth().testTag("simple_summary_period_chips")
        )

        if (periodState.selectedPeriod == ReportPeriod.CUSTOM) {
            ReportsCustomDatePickers(periodState = periodState)
        }

        if (isWide) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SimpleSummarySalesCard(
                    isLoaded = data.metrics.isReportLoaded,
                    netSales = report.netSales,
                    invoiceCount = report.invoiceCount,
                    currency = currency,
                    onHelpClick = { dialogState.activeHelpTopic = SimpleSummaryHelpTopic.SALES },
                    modifier = Modifier.weight(1f).testTag("simple_summary_sales")
                )
                SimpleSummaryProfitCard(
                    isLoaded = data.metrics.isReportLoaded,
                    netProfit = report.netProfit,
                    grossProfit = report.grossProfit,
                    expensesTotal = report.expensesTotal,
                    otherIncomeTotal = report.otherIncomeTotal,
                    currency = currency,
                    onHelpClick = { dialogState.activeHelpTopic = SimpleSummaryHelpTopic.PROFIT },
                    modifier = Modifier.weight(1f).testTag("simple_summary_profit")
                )
            }
            SimpleSummaryExpensesCard(
                isLoaded = data.metrics.isReportLoaded,
                expensesTotal = report.expensesTotal,
                topCategories = data.metrics.expensesByCategory.take(3),
                currency = currency,
                onHelpClick = { dialogState.activeHelpTopic = SimpleSummaryHelpTopic.EXPENSES },
                modifier = Modifier.fillMaxWidth().testTag("simple_summary_expenses")
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SimpleSummaryCapitalCard(
                    snapshot = data.capitalSnapshot,
                    currency = currency,
                    onHelpClick = { dialogState.activeHelpTopic = SimpleSummaryHelpTopic.CAPITAL },
                    modifier = Modifier.weight(1f).testTag("simple_summary_capital")
                )
                SimpleSummaryInventoryCard(
                    snapshot = data.capitalSnapshot,
                    currency = currency,
                    onHelpClick = { dialogState.activeHelpTopic = SimpleSummaryHelpTopic.INVENTORY },
                    modifier = Modifier.weight(1f).testTag("simple_summary_inventory")
                )
            }
        } else {
            SimpleSummarySalesCard(
                isLoaded = data.metrics.isReportLoaded,
                netSales = report.netSales,
                invoiceCount = report.invoiceCount,
                currency = currency,
                onHelpClick = { dialogState.activeHelpTopic = SimpleSummaryHelpTopic.SALES },
                modifier = Modifier.fillMaxWidth().testTag("simple_summary_sales")
            )
            SimpleSummaryProfitCard(
                isLoaded = data.metrics.isReportLoaded,
                netProfit = report.netProfit,
                grossProfit = report.grossProfit,
                expensesTotal = report.expensesTotal,
                otherIncomeTotal = report.otherIncomeTotal,
                currency = currency,
                onHelpClick = { dialogState.activeHelpTopic = SimpleSummaryHelpTopic.PROFIT },
                modifier = Modifier.fillMaxWidth().testTag("simple_summary_profit")
            )
            SimpleSummaryExpensesCard(
                isLoaded = data.metrics.isReportLoaded,
                expensesTotal = report.expensesTotal,
                topCategories = data.metrics.expensesByCategory.take(3),
                currency = currency,
                onHelpClick = { dialogState.activeHelpTopic = SimpleSummaryHelpTopic.EXPENSES },
                modifier = Modifier.fillMaxWidth().testTag("simple_summary_expenses")
            )
            SimpleSummaryCapitalCard(
                snapshot = data.capitalSnapshot,
                currency = currency,
                onHelpClick = { dialogState.activeHelpTopic = SimpleSummaryHelpTopic.CAPITAL },
                modifier = Modifier.fillMaxWidth().testTag("simple_summary_capital")
            )
            SimpleSummaryInventoryCard(
                snapshot = data.capitalSnapshot,
                currency = currency,
                onHelpClick = { dialogState.activeHelpTopic = SimpleSummaryHelpTopic.INVENTORY },
                modifier = Modifier.fillMaxWidth().testTag("simple_summary_inventory")
            )
        }
    }
}

@Composable
internal fun ReportsMoreDetailsToggle(
    expanded: Boolean,
    onToggle: () -> Unit
) {
    OutlinedCard(
        onClick = onToggle,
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
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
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
                text = if (expanded) "إخفاء التفاصيل" else "عرض كل التقارير والجداول",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
internal fun ReportsPeriodSelectorSection(periodState: ReportsPeriodState) {
    val allPeriods = remember { ReportPeriod.entries }
    Column {
        ReportsPeriodChipsRow(
            periods = allPeriods,
            selectedPeriod = periodState.selectedPeriod,
            onSelect = { periodState.selectedPeriod = it },
            modifier = Modifier.fillMaxWidth()
        )
        if (periodState.selectedPeriod == ReportPeriod.CUSTOM) {
            Spacer(modifier = Modifier.height(10.dp))
            ReportsCustomDatePickers(periodState = periodState)
        }
    }
}

@Composable
private fun ReportsPeriodChipsRow(
    periods: List<ReportPeriod>,
    selectedPeriod: ReportPeriod,
    onSelect: (ReportPeriod) -> Unit,
    modifier: Modifier = Modifier
) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = modifier) {
        items(periods, key = { it.name }) { period ->
            val isSelected = selectedPeriod == period
            FilterChip(
                selected = isSelected,
                onClick = { onSelect(period) },
                label = {
                    Text(
                        text = period.label,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                    )
                },
                leadingIcon = if (isSelected) {
                    { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                } else null,
                shape = RoundedCornerShape(12.dp)
            )
        }
    }
}

@Composable
private fun ReportsCustomDatePickers(periodState: ReportsPeriodState) {
    val context = LocalContext.current
    val dateFormat = remember { SimpleDateFormat("yyyy/MM/dd", Locale.getDefault()) }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        OutlinedCard(
            onClick = { showDatePickerDialog(context, periodState.customStartDate) { periodState.updateCustomStart(it) } },
            modifier = Modifier.weight(1f),
            shape = RoundedCornerShape(12.dp)
        ) {
            Column(modifier = Modifier.padding(10.dp)) {
                Text("من تاريخ:", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(modifier = Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.CalendarToday, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(dateFormat.format(Date(periodState.customStartDate)), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
            }
        }
        OutlinedCard(
            onClick = { showDatePickerDialog(context, periodState.customEndDate) { periodState.updateCustomEnd(it) } },
            modifier = Modifier.weight(1f),
            shape = RoundedCornerShape(12.dp)
        ) {
            Column(modifier = Modifier.padding(10.dp)) {
                Text("إلى تاريخ:", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(modifier = Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.CalendarMonth, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(dateFormat.format(Date(periodState.customEndDate)), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
internal fun ReportsProjectCashSection(
    cash: ReportsCashData,
    currency: String,
    canManagePersonalTx: Boolean,
    dialogState: ReportsDialogState
) {
    val expectedProjectCash = cash.cumCashSummary.expectedProjectCash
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
                    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp)) {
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
                TextButton(onClick = { dialogState.showExpectedCashDetails = true }) {
                    Text("تفاصيل الحساب", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    Spacer(modifier = Modifier.width(2.dp))
                    Icon(Icons.Default.Info, contentDescription = null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.55f),
                modifier = Modifier.fillMaxWidth().clickable { dialogState.showExpectedCashDetails = true }
            ) {
                Column(modifier = Modifier.padding(14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("المفروض يكون معايا من فلوس المشروع", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = if (cash.isCumulativeLoaded) formatCurrency(expectedProjectCash, currency) else "—",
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

            if (cash.isCumulativeLoaded) {
                Spacer(modifier = Modifier.height(10.dp))
                CashReconciliationBanner(
                    cash = cash,
                    currency = currency,
                    onClickDetails = { dialogState.showCashReconciliation = true }
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CashMiniStat("دخل نقدي", "+${formatCurrency(cash.periodCashSummary.moneyIn, currency)}", Color(0xFF2E7D32), Modifier.weight(1f))
                CashMiniStat("خرج نقدي", "-${formatCurrency(cash.periodCashSummary.moneyOut, currency)}", Color(0xFFD32F2F), Modifier.weight(1f))
                CashMiniStat("سحب شخصي", "-${formatCurrency(cash.periodCashSummary.personalWithdrawals, currency)}", Color(0xFFE65100), Modifier.weight(1f))
                CashMiniStat("إيداع شخصي", "+${formatCurrency(cash.periodCashSummary.personalDeposits, currency)}", Color(0xFF0288D1), Modifier.weight(1f))
            }

            Spacer(modifier = Modifier.height(12.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { dialogState.showCashAudit = true },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Default.PriceCheck, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("جرد النقدية", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
                if (canManagePersonalTx) {
                    OutlinedButton(
                        onClick = { dialogState.showAddPersonalTx = true },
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

@Composable
private fun CashReconciliationBanner(
    cash: ReportsCashData,
    currency: String,
    onClickDetails: () -> Unit
) {
    val recon = cash.cashReconciliation
    val matched = recon.isMatched
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (matched) Color(0xFFE8F5E9) else Color(0xFFFFF3E0),
        modifier = Modifier.fillMaxWidth().testTag("reports_cash_reconciliation_card")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                Icon(
                    imageVector = if (matched) Icons.Default.CheckCircle else Icons.Default.WarningAmber,
                    contentDescription = null,
                    tint = if (matched) Color(0xFF2E7D32) else Color(0xFFE65100),
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Column {
                    Text(
                        text = "الرصيد الفعلي للحسابات = المفروض يكون معايا",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (matched) Color(0xFF1B5E20) else Color(0xFFBF360C)
                    )
                    Text(
                        text = if (matched) {
                            "مطابق تماماً (${formatCurrency(recon.actualAccountsBalance, currency)})"
                        } else {
                            val sign = if (recon.difference > 0) "+" else "-"
                            "الفعلي: ${formatCurrency(recon.actualAccountsBalance, currency)} • الفرق: $sign${formatCurrency(abs(recon.difference), currency)}"
                        },
                        fontSize = 11.sp,
                        color = if (matched) Color(0xFF2E7D32) else Color(0xFFE65100)
                    )
                }
            }
            TextButton(
                onClick = onClickDetails,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                modifier = Modifier.testTag("reports_cash_reconciliation_reason_btn")
            ) {
                Text(
                    text = if (matched) "التفاصيل" else "إظهار السبب",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (matched) Color(0xFF2E7D32) else Color(0xFFBF360C)
                )
            }
        }
    }
}

@Composable
private fun CashMiniStat(label: String, value: String, color: Color, modifier: Modifier) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.4f),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(8.dp)) {
            Text(label, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, fontWeight = FontWeight.Bold, fontSize = 11.sp, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun ReportsMainMetricsSection(
    data: ReportsDataState,
    canViewProfit: Boolean,
    dialogState: ReportsDialogState
) {
    val report = data.metrics.unifiedReport
    val returnsTotal = data.metrics.returnsSummary.saleReturnsTotal
    val expensesSummary = data.metrics.expensesSummary
    val currency = data.currency

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ReportMetricCard(
                title = "المبيعات",
                value = formatCurrency(report.netSales, currency),
                subtitle = if (returnsTotal > 0) "مرتجع: -${formatCurrency(returnsTotal, currency)}" else null,
                icon = Icons.Default.Payments,
                iconColor = Color(0xFF2E7D32),
                modifier = Modifier.weight(1f).clickable { dialogState.showInvoicesList = true }
            )
            if (canViewProfit) {
                ReportMetricCard(
                    title = "صافي أرباح النشاط",
                    value = formatCurrency(report.netProfit, currency),
                    subtitle = if (report.hasMissingCost) "⚠️ اضغط لعرض تفاصيل الحساب" else "المبيعات - التكلفة - المصروفات",
                    icon = Icons.Default.TrendingUp,
                    iconColor = if (report.netProfit >= 0) Color(0xFF1B5E20) else Color(0xFFD32F2F),
                    isWarning = report.hasMissingCost,
                    modifier = Modifier.weight(1f).clickable { dialogState.showProfitDetails = true }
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
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ReportMetricCard(
                title = "المصروفات",
                value = formatCurrency(expensesSummary.total, currency),
                subtitle = "${expensesSummary.count} عملية صرف",
                icon = Icons.Default.ReceiptLong,
                iconColor = Color(0xFFD32F2F),
                modifier = Modifier.weight(1f)
            )
            ReportMetricCard(
                title = "الفواتير",
                value = "${report.invoiceCount}",
                subtitle = "فواتير مكتملة",
                icon = Icons.Default.Receipt,
                iconColor = Color(0xFF673AB7),
                modifier = Modifier.weight(1f).clickable { dialogState.showInvoicesList = true }
            )
        }
    }
}

@Composable
internal fun ReportsEmptyPeriodCard() {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(18.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Default.HourglassEmpty, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(32.dp))
            Spacer(modifier = Modifier.height(6.dp))
            Text("لا توجد مبيعات أو مصروفات في هذه الفترة", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            Text("اختر فترة زمنية أخرى لمعاينة حركة متجرك", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun ReportsSalesSection(
    data: ReportsDataState,
    dialogState: ReportsDialogState
) {
    val report = data.metrics.unifiedReport
    val currency = data.currency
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
                        text = formatCurrency(report.netSales, currency),
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.primary
                    )
                    if (report.invoiceCount > 0) {
                        Spacer(modifier = Modifier.height(2.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("نقدي: ${formatCurrency(report.cashSales, currency)}", fontSize = 11.sp, color = Color(0xFF2E7D32), fontWeight = FontWeight.SemiBold)
                            if (report.creditSales > 0) {
                                Text("• آجل: ${formatCurrency(report.creditSales, currency)}", fontSize = 11.sp, color = Color(0xFF0288D1), fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
                FilledTonalButton(onClick = { dialogState.showInvoicesList = true }, shape = RoundedCornerShape(10.dp)) {
                    Text("عرض الفواتير (${report.invoiceCount})", fontSize = 12.sp)
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(Icons.Default.ChevronLeft, contentDescription = null, modifier = Modifier.size(16.dp))
                }
            }

            if (data.breakdowns.paymentMethodBreakdown.isNotEmpty()) {
                ReportsPaymentMethodBreakdown(data.breakdowns.paymentMethodBreakdown, currency)
            }
            if (data.breakdowns.salesByCustomerType.isNotEmpty()) {
                ReportsCustomerTypeBreakdown(
                    rows = data.breakdowns.salesByCustomerType,
                    priceTierRows = data.breakdowns.salesByPriceTier,
                    invoiceCount = report.invoiceCount,
                    selectedFilter = dialogState.selectedSalesCustomerTypeFilter,
                    onSelectFilter = { dialogState.selectedSalesCustomerTypeFilter = it },
                    currency = currency
                )
            }
            if (data.metrics.topSellingItems.isNotEmpty()) {
                ReportsTopSellingItemsList(
                    items = data.metrics.topSellingItems,
                    currency = currency,
                    onSelectItem = { dialogState.selectedTopItemForDetails = it }
                )
            }
            if (data.breakdowns.saleReturnsByReason.isNotEmpty()) {
                ReportsSaleReturnsByReasonBreakdown(
                    rows = data.breakdowns.saleReturnsByReason,
                    currency = currency
                )
            }
        }
    }
}

@Composable
private fun ReportsSaleReturnsByReasonBreakdown(
    rows: List<SaleReturnByReasonRow>,
    currency: String
) {
    Spacer(modifier = Modifier.height(12.dp))
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    Spacer(modifier = Modifier.height(8.dp))
    Text(
        text = "مرتجعات المبيعات حسب السبب:",
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Bold
    )
    Spacer(modifier = Modifier.height(6.dp))
    Column(
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.testTag("reports_sale_returns_by_reason")
    ) {
        rows.forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${row.reason} (${row.returnCount})",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = formatCurrency(row.totalAmount, currency),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFFE65100)
                )
            }
        }
    }
}

@Composable
private fun ReportsPaymentMethodBreakdown(rows: List<PaymentMethodReportRow>, currency: String) {
    Spacer(modifier = Modifier.height(12.dp))
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    Spacer(modifier = Modifier.height(8.dp))
    Text("توزيع المبيعات حسب طريقة الدفع:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
    Spacer(modifier = Modifier.height(6.dp))
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.testTag("reports_payment_method_breakdown")) {
        rows.forEach { pm ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("${pm.method} (${pm.count})", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    text = formatCurrency(pm.totalAmount, currency),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold,
                    color = if (pm.method == SplitPaymentCalculator.CREDIT_METHOD_LABEL) Color(0xFF0288D1) else Color(0xFF2E7D32)
                )
            }
        }
    }
}

@Composable
private fun ReportsCustomerTypeBreakdown(
    rows: List<CustomerTypeSalesSummaryRow>,
    priceTierRows: List<PriceTierSalesSummaryRow>,
    invoiceCount: Int,
    selectedFilter: String,
    onSelectFilter: (String) -> Unit,
    currency: String
) {
    Spacer(modifier = Modifier.height(12.dp))
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    Spacer(modifier = Modifier.height(8.dp))
    Text("توزيع المبيعات حسب نوع العميل:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
    Spacer(modifier = Modifier.height(6.dp))

    val retailSummary = rows.firstOrNull { it.customerType == "RETAIL" }
    val merchantSummary = rows.firstOrNull { it.customerType == "MERCHANT" }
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
                selected = selectedFilter == key,
                onClick = { onSelectFilter(key) },
                label = { Text("$label ($count)", fontSize = 11.sp, maxLines = 1) },
                modifier = Modifier.testTag("reports_customer_type_chip_$key")
            )
        }
    }

    Spacer(modifier = Modifier.height(6.dp))
    val rowsToShow = when (selectedFilter) {
        "RETAIL" -> listOfNotNull(retailSummary)
        "MERCHANT" -> listOfNotNull(merchantSummary)
        else -> listOfNotNull(retailSummary, merchantSummary)
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.testTag("reports_customer_type_breakdown")) {
        if (rowsToShow.isEmpty()) {
            Text("لا توجد فواتير لهذا التصنيف خلال الفترة", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            rowsToShow.forEach { row ->
                val isMerchant = row.customerType == "MERCHANT"
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (isMerchant) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
                    else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(if (isMerchant) "تجار (جملة/خاص)" else "عملاء تجزئة / نقدي", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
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
                            color = if (isMerchant) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
        if (priceTierRows.any { it.priceTier != "RETAIL" }) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "حسب فئة السعر: " + priceTierRows.joinToString(" • ") { tierRow ->
                    val label = PriceTier.fromString(tierRow.priceTier).labelAr
                    "$label ${formatCurrency(tierRow.totalAmount, currency)}"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ReportsTopSellingItemsList(
    items: List<TopItemSummary>,
    currency: String,
    onSelectItem: (TopItemSummary) -> Unit
) {
    Spacer(modifier = Modifier.height(14.dp))
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    Spacer(modifier = Modifier.height(10.dp))
    Text("الأكثر مبيعاً خلال الفترة:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
    Spacer(modifier = Modifier.height(8.dp))
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items.forEachIndexed { index, topItem ->
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                modifier = Modifier.fillMaxWidth().clickable { onSelectItem(topItem) }
            ) {
                Row(
                    modifier = Modifier.padding(10.dp).fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primary.copy(alpha = 0.15f), modifier = Modifier.size(24.dp)) {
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
                        Text("${formatQuantity(topItem.quantity)} قطعة", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        Text(formatCurrency(topItem.totalRevenue, currency), fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
}

@Composable
internal fun ReportsInventorySection(
    catalog: ReportsCatalogData,
    onShowLowStock: (String) -> Unit
) {
    val hasLowProd = catalog.lowStockProducts.isNotEmpty()
    val hasLowMat = catalog.lowStockMaterials.isNotEmpty()
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("الحالة الحالية للمخزون", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                    Text(
                        text = "إجمالي: ${catalog.allActiveCatalog.size} صنف",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LowStockStatusCard(
                    title = "منتجات قليلة",
                    countLabel = "${catalog.lowStockProducts.size} منتج",
                    hasLow = hasLowProd,
                    icon = Icons.Default.Inventory2,
                    alertColor = Color(0xFFED6C02),
                    onClick = { if (hasLowProd) onShowLowStock("PRODUCT") },
                    modifier = Modifier.weight(1f)
                )
                LowStockStatusCard(
                    title = "خامات ومواد قليلة",
                    countLabel = "${catalog.lowStockMaterials.size} خامة",
                    hasLow = hasLowMat,
                    icon = Icons.Default.Layers,
                    alertColor = Color(0xFFD32F2F),
                    onClick = { if (hasLowMat) onShowLowStock("MATERIAL") },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun LowStockStatusCard(
    title: String,
    countLabel: String,
    hasLow: Boolean,
    icon: ImageVector,
    alertColor: Color,
    onClick: () -> Unit,
    modifier: Modifier
) {
    OutlinedCard(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.outlinedCardColors(
            containerColor = if (hasLow) alertColor.copy(alpha = 0.08f) else MaterialTheme.colorScheme.surface
        ),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = if (hasLow) alertColor else Color(0xFF2E7D32), modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(title, style = MaterialTheme.typography.labelSmall)
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(countLabel, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = if (hasLow) alertColor else MaterialTheme.colorScheme.onSurface)
            Text(if (hasLow) "اضغط لمعاينتها" else "الرصيد كافٍ", fontSize = 10.sp, color = if (hasLow) alertColor else Color(0xFF2E7D32))
        }
    }
}

@Composable
internal fun ReportsDamagedSection(
    data: ReportsDataState
) {
    val damagedMap = data.catalog.damagedBalancesMap
    val summary = data.breakdowns.damagedWriteOffSummary
    val byReason = data.breakdowns.damagedWriteOffByReason
    val byProduct = data.breakdowns.damagedWriteOffByProduct
    val currency = data.currency

    val pendingQty = remember(damagedMap) { UnitPolicy.roundQty(damagedMap.values.sumOf { it.damagedQty }) }
    val pendingCost = remember(damagedMap) { round2(damagedMap.values.sumOf { it.valueAtCost }) }

    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier.fillMaxWidth().testTag("reports_damaged_section_card")
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.BrokenImage, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(20.dp))
                    Text("التالف والهالك", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                }
                Text("${damagedMap.size} صنف", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f), modifier = Modifier.weight(1f)) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text("تالف قيد المعالجة", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("${UnitPolicy.formatQty(pendingQty)} وحدة", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        Text("بالتكلفة: ${formatCurrency(pendingCost, currency)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f), modifier = Modifier.weight(1f)) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text("خسائر الهالك (الفترة)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onErrorContainer)
                        Text(formatCurrency(summary.totalLoss, currency), fontWeight = FontWeight.Bold, fontSize = 14.sp, color = MaterialTheme.colorScheme.error)
                        Text("${UnitPolicy.formatQty(summary.totalQty)} وحدة • ${summary.entryCount} حركة", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (byReason.isNotEmpty()) {
                Text("حسب السبب:", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                byReason.forEach { row ->
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("${DamagedStockReason.fromString(row.reason).labelAr} (${UnitPolicy.formatQty(row.totalQty)})", style = MaterialTheme.typography.labelSmall)
                        Text(formatCurrency(row.totalLoss, currency), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            if (byProduct.isNotEmpty()) {
                Text("أعلى الأصناف هالكاً:", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                byProduct.take(5).forEach { row ->
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(
                            text = "${row.productName.ifBlank { row.productId }} (${UnitPolicy.formatQty(row.totalQty)})",
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(formatCurrency(row.totalLoss, currency), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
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

@Composable
internal fun ReportsDebtsSection(
    data: ReportsDataState,
    dialogState: ReportsDialogState
) {
    val creditSalesTotal = data.metrics.unifiedReport.creditSales
    val currency = data.currency
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        DebtSummaryCard(
            title = "لي عند العملاء",
            amount = formatCurrency(data.totalCustDebt, currency),
            subtitle = buildString {
                append("${data.catalog.customersWithDebt.size} عملاء متبقي عليهم")
                if (creditSalesTotal > 0) append(" • آجل الفترة: ${formatCurrency(creditSalesTotal, currency)}")
            },
            color = Color(0xFF0288D1),
            icon = Icons.Default.CreditCard,
            onClick = { dialogState.showCustomerDebts = true },
            modifier = Modifier.weight(1f)
        )
        DebtSummaryCard(
            title = "عليّ للموردين",
            amount = formatCurrency(data.totalSuppDebt, currency),
            subtitle = "${data.catalog.suppliersWithDebt.size} موردين مستحق لهم",
            color = Color(0xFFE65100),
            icon = Icons.Default.LocalShipping,
            onClick = { dialogState.showSupplierDebts = true },
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun DebtSummaryCard(
    title: String,
    amount: String,
    subtitle: String,
    color: Color,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier
) {
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = modifier.clickable { onClick() }
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(shape = CircleShape, color = color.copy(alpha = 0.15f), modifier = Modifier.size(32.dp)) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(title, style = MaterialTheme.typography.labelMedium)
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(amount, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold), color = color)
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun ReportsPersonalTransactionsSection(
    data: ReportsDataState,
    canManagePersonalTx: Boolean,
    onAddClick: () -> Unit
) {
    val transactions = data.cash.recentPersonalTransactions
    val currency = data.currency
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("السحوبات والإيداعات الخاصة بك", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                if (canManagePersonalTx) {
                    TextButton(onClick = onAddClick) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("إضافة حركة", fontSize = 12.sp)
                    }
                }
            }
            if (transactions.isEmpty()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "لا توجد حركات سحب أو إيداع شخصي مسجلة بعد. سجّل مسحوباتك الشخصية هنا لضمان عدم اختلاط أموالك الخاصة بمال المشروع.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                val df = remember { SimpleDateFormat("yyyy/MM/dd", Locale.getDefault()) }
                Spacer(modifier = Modifier.height(8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    transactions.forEach { tx ->
                        val isDeposit = tx.type == TransactionType.PERSONAL_DEPOSIT.name
                        val color = if (isDeposit) Color(0xFF0288D1) else Color(0xFFE65100)
                        Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f), modifier = Modifier.fillMaxWidth()) {
                            Row(modifier = Modifier.padding(10.dp).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Surface(shape = CircleShape, color = color.copy(alpha = 0.15f), modifier = Modifier.size(28.dp)) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(if (isDeposit) Icons.Default.ArrowDownward else Icons.Default.ArrowUpward, contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
                                        }
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Column {
                                        Text(if (isDeposit) "إيداع شخصي" else "سحب شخصي", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                        Text("${df.format(Date(tx.date))}${if (tx.notes.isNotBlank()) " • ${tx.notes}" else ""}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                                Text("${if (isDeposit) "+" else "-"}${formatCurrency(tx.amount, currency)}", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = color)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ReportsExpensesSection(
    data: ReportsDataState,
    onCategoryClick: (String) -> Unit
) {
    val total = data.metrics.expensesSummary.total
    val categories = data.metrics.expensesByCategory
    val currency = data.currency
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("إجمالي المصروفات:", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(formatCurrency(total, currency), style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold), color = Color(0xFFD32F2F))
            }
            if (categories.isNotEmpty()) {
                Spacer(modifier = Modifier.height(12.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                Spacer(modifier = Modifier.height(10.dp))
                Text("توزيع المصروفات حسب النوع:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                Spacer(modifier = Modifier.height(8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    categories.forEach { (category, amount) ->
                        val percent = if (total > 0) (amount / total * 100).toInt() else 0
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            modifier = Modifier.fillMaxWidth().clickable { onCategoryClick(category) }
                        ) {
                            Row(modifier = Modifier.padding(10.dp).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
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

@Composable
internal fun ReportsExcelExportHeader() {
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

@Composable
internal fun ReportsExcelExportSection(
    viewModel: MainViewModel,
    data: ReportsDataState,
    scope: CoroutineScope
) {
    val context = LocalContext.current
    val catalog = data.catalog
    val currency = data.currency

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ExcelExportActionCard(
            title = "سحب جرد وتقييم المخزون",
            subtitle = "جدول منسق للأصناف والأرصدة وأسعار الشراء والبيع والتقييم المخزني",
            icon = Icons.Default.Inventory2,
            iconBg = Color(0xFFE8F5E9),
            iconTint = Color(0xFF2E7D32),
            whatsAppTag = "export_inventory_whatsapp_button",
            onExport = {
                val file = ExcelExportHelper.exportInventoryToExcel(context, catalog.products, catalog.categories, currency)
                ShareHelper.shareXlsxFile(context, file, "جرد المخزون وتقييم البضاعة")
            },
            onWhatsApp = {
                val file = ExcelExportHelper.exportInventoryToExcel(context, catalog.products, catalog.categories, currency)
                ShareHelper.shareXlsxToWhatsApp(context, file, "جرد المخزون وتقييم البضاعة")
            }
        )
        ExcelExportActionCard(
            title = "سحب داتا وحسابات العملاء",
            subtitle = "جدول تفصيلي للعملاء، الهواتف، العناوين، المديونيات الحالية والحدود الائتمانية",
            icon = Icons.Default.People,
            iconBg = Color(0xFFE3F2FD),
            iconTint = Color(0xFF1565C0),
            whatsAppTag = "export_customers_whatsapp_button",
            onExport = {
                val file = ExcelExportHelper.exportCustomersToExcel(context, catalog.allCustomers, currency)
                ShareHelper.shareXlsxFile(context, file, "داتا وحسابات العملاء")
            },
            onWhatsApp = {
                val file = ExcelExportHelper.exportCustomersToExcel(context, catalog.allCustomers, currency)
                ShareHelper.shareXlsxToWhatsApp(context, file, "داتا وحسابات العملاء")
            }
        )
        ExcelExportActionCard(
            title = "سحب سجل فواتير المبيعات",
            subtitle = "جدول الفواتير، التواريخ بنظام 12 ساعة، العملاء، الإجماليات، المدفوع، الآجل والحالة",
            icon = Icons.Default.ReceiptLong,
            iconBg = Color(0xFFFFF3E0),
            iconTint = Color(0xFFE65100),
            whatsAppTag = "export_sales_whatsapp_button",
            onExport = {
                scope.launch {
                    val (sales, items) = withContext(Dispatchers.IO) {
                        Pair(
                            viewModel.getSalesBetweenSync(0L, Long.MAX_VALUE),
                            viewModel.getSaleItemsForSalesBetweenSync(0L, Long.MAX_VALUE)
                        )
                    }
                    val file = ExcelExportHelper.exportSalesInvoicesToExcel(context, sales, items, catalog.allCustomers, currency)
                    ShareHelper.shareXlsxFile(context, file, "سجل فواتير المبيعات")
                }
            },
            onWhatsApp = {
                scope.launch {
                    val (sales, items) = withContext(Dispatchers.IO) {
                        Pair(
                            viewModel.getSalesBetweenSync(0L, Long.MAX_VALUE),
                            viewModel.getSaleItemsForSalesBetweenSync(0L, Long.MAX_VALUE)
                        )
                    }
                    val file = ExcelExportHelper.exportSalesInvoicesToExcel(context, sales, items, catalog.allCustomers, currency)
                    ShareHelper.shareXlsxToWhatsApp(context, file, "سجل فواتير المبيعات")
                }
            }
        )
    }
}

@Composable
private fun ExcelExportActionCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    iconBg: Color,
    iconTint: Color,
    whatsAppTag: String,
    onExport: () -> Unit,
    onWhatsApp: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(12.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(modifier = Modifier.padding(14.dp).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                Surface(shape = RoundedCornerShape(8.dp), color = iconBg, modifier = Modifier.size(40.dp)) {
                    Box(contentAlignment = Alignment.Center) { Icon(icon, contentDescription = null, tint = iconTint) }
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(title, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Text(subtitle, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = onExport, shape = RoundedCornerShape(8.dp), contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)) {
                    Icon(Icons.Default.FileDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("سحب XLSX", fontSize = 12.sp)
                }
                IconButton(onClick = onWhatsApp, modifier = Modifier.testTag(whatsAppTag)) {
                    Icon(Icons.Default.Send, contentDescription = "إرسال عبر واتساب", tint = Color(0xFF25D366))
                }
            }
        }
    }
}
