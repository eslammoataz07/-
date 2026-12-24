package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.ui.MainViewModel
import com.example.ui.components.WidthClass
import com.example.ui.components.rememberWidthClass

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

/**
 * شاشة التقارير (مُقسَّمة إلى state holders وأقسام وحوارات مستقلة لتفادي تجاوز حدود السجلات في ART).
 */
@Composable
fun ReportsScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit
) {
    BackHandler { onBack() }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isWide = rememberWidthClass() != WidthClass.COMPACT

    val permissions = rememberReportsPermissions(viewModel)
    val periodState = rememberReportsPeriodState()
    val dialogState = rememberReportsDialogState()
    val exportState = rememberReportsExportState(viewModel, context, scope)
    val saveExportSafLauncher = rememberReportsSaveSafLauncher(exportState, context, scope)
    val data = rememberReportsData(viewModel, periodState, dialogState.showMoreDetails)

    Scaffold(
        topBar = {
            ReportsTopBar(
                canViewSalesReports = permissions.canViewSalesReports,
                onBack = onBack,
                onExportClick = { exportState.showPicker = true }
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
            item {
                ReportsSimpleSummarySection(
                    data = data,
                    periodState = periodState,
                    dialogState = dialogState,
                    isWide = isWide
                )
            }
            item {
                ReportsMoreDetailsToggle(
                    expanded = dialogState.showMoreDetails,
                    onToggle = { dialogState.showMoreDetails = !dialogState.showMoreDetails }
                )
            }
            if (dialogState.showMoreDetails) {
                item { ReportsPeriodSelectorSection(periodState = periodState) }
                item {
                    ReportsProjectCashSection(
                        cash = data.cash,
                        currency = data.currency,
                        canManagePersonalTx = permissions.canManagePersonalTx,
                        dialogState = dialogState
                    )
                }
                item {
                    ReportsMainMetricsSection(
                        data = data,
                        canViewProfit = permissions.canViewProfit,
                        dialogState = dialogState
                    )
                }
                if (data.metrics.isPeriodEmpty) {
                    item { ReportsEmptyPeriodCard() }
                }
                item { ReportSectionHeader(title = "المبيعات") }
                item { ReportsSalesSection(data = data, dialogState = dialogState) }
                item { ReportSectionHeader(title = "المخزون") }
                item {
                    ReportsInventorySection(
                        catalog = data.catalog,
                        onShowLowStock = { dialogState.showLowStockType = it }
                    )
                }
                item { ReportsDamagedSection(data = data) }
                item { ReportSectionHeader(title = "الديون") }
                item { ReportsDebtsSection(data = data, dialogState = dialogState) }
                item { ReportSectionHeader(title = "آخر الحركات الشخصية") }
                item {
                    ReportsPersonalTransactionsSection(
                        data = data,
                        canManagePersonalTx = permissions.canManagePersonalTx,
                        onAddClick = { dialogState.showAddPersonalTx = true }
                    )
                }
                item { ReportSectionHeader(title = "المصروفات") }
                item {
                    ReportsExpensesSection(
                        data = data,
                        onCategoryClick = { dialogState.selectedExpenseCategory = it }
                    )
                }
                item { ReportsExcelExportHeader() }
                item { ReportsExcelExportSection(viewModel = viewModel, data = data, scope = scope) }
                item { Spacer(modifier = Modifier.height(16.dp)) }
            }
        }
    }

    ReportsDialogsHost(
        viewModel = viewModel,
        data = data,
        periodState = periodState,
        permissions = permissions,
        dialogState = dialogState,
        scope = scope
    )
    ReportsExportDialogsHost(
        exportState = exportState,
        data = data,
        permissions = permissions,
        context = context,
        onSaveToDevice = { fileName -> saveExportSafLauncher.launch(fileName) }
    )
}
