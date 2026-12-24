package com.example.ui.screens

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.ProductEntity
import com.example.data.model.SaleEntity
import com.example.data.model.StoreSettingsEntity
import com.example.ui.MainViewModel
import com.example.ui.components.dialogMaxWidth
import com.example.util.CustomerAccountUtils
import com.example.util.InvoiceNumbering
import com.example.util.WhatsAppLauncher
import com.example.util.reports.ReportDataLoader
import com.example.util.reports.ReportExportCoordinator
import com.example.util.reports.ReportExportFormat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun ReportsDialogsHost(
    viewModel: MainViewModel,
    data: ReportsDataState,
    periodState: ReportsPeriodState,
    permissions: ReportsPermissions,
    dialogState: ReportsDialogState,
    scope: CoroutineScope
) {
    val report = data.metrics.unifiedReport
    val cash = data.cash.cumCashSummary

    dialogState.activeHelpTopic?.let { topic ->
        ReportsHelpDialog(topic = topic, onDismiss = { dialogState.activeHelpTopic = null })
    }
    if (dialogState.showProfitDetails) {
        ExactProfitBreakdownDialog(
            grossSales = report.grossSales,
            returnsTotal = data.metrics.returnsSummary.saleReturnsTotal,
            netSales = report.netSales,
            cogs = report.totalCost,
            grossProfit = report.grossProfit,
            expenses = data.metrics.expensesSummary.total,
            otherIncomes = data.metrics.incomesSummary.total,
            damagedWriteOffLoss = report.damagedWriteOffLoss,
            netProfit = report.netProfit,
            hasMissingCost = report.hasMissingCost,
            currency = data.currency,
            periodLabel = periodState.selectedPeriod.label,
            onDismiss = { dialogState.showProfitDetails = false }
        )
    }
    if (dialogState.showCashAudit) {
        CashAuditDialog(
            expectedCash = cash.expectedProjectCash,
            currency = data.currency,
            onDismiss = { dialogState.showCashAudit = false }
        )
    }
    if (dialogState.showAddPersonalTx) {
        AddPersonalTransactionDialog(
            accounts = data.catalog.accounts,
            currency = data.currency,
            onDismiss = { dialogState.showAddPersonalTx = false },
            onConfirm = { type, amount, accountId, notes, date ->
                viewModel.addPersonalTransaction(type, amount, accountId, notes, date) {
                    dialogState.showAddPersonalTx = false
                }
            }
        )
    }
    if (dialogState.showExpectedCashDetails) {
        ExpectedCashDetailsDialog(
            expectedCash = cash.expectedProjectCash,
            cumInitialBalance = cash.initialBalance,
            cumSalesCash = cash.salesCash,
            cumCustomerCollections = cash.customerCollections,
            cumOtherIncomes = cash.otherIncomes,
            cumPersonalDeposits = cash.personalDeposits,
            cumPurchaseReturnCollects = cash.purchaseReturnCollects,
            cumPurchasesCash = cash.purchasesCash,
            cumExpensesCash = cash.expensesCash,
            cumSupplierPayments = cash.supplierPayments,
            cumSaleRefunds = cash.saleRefunds,
            cumPersonalWithdrawals = cash.personalWithdrawals,
            cumCustomerCreditPayouts = cash.customerCreditPayouts,
            cumAdjustments = cash.adjustments,
            cumTransferIn = cash.transferIn,
            cumTransferOut = cash.transferOut,
            currency = data.currency,
            onDismiss = { dialogState.showExpectedCashDetails = false }
        )
    }
    if (dialogState.showCashReconciliation) {
        CashReconciliationReasonDialog(
            reconciliation = data.cash.cashReconciliation,
            currency = data.currency,
            onDismiss = { dialogState.showCashReconciliation = false }
        )
    }
    if (dialogState.showInvoicesList) {
        ReportsInvoicesListDialog(
            viewModel = viewModel,
            startTime = data.metrics.bounds.startMillis,
            endTime = data.metrics.bounds.endMillis,
            invoiceCount = report.invoiceCount,
            periodLabel = periodState.selectedPeriod.label,
            currency = data.currency,
            onSelectSale = { dialogState.selectedSaleForDetails = it },
            onDismiss = { dialogState.showInvoicesList = false }
        )
    }
    dialogState.selectedSaleForDetails?.let { sale ->
        InvoiceDetailsDialog(
            sale = sale,
            settings = data.settings ?: StoreSettingsEntity(),
            viewModel = viewModel,
            onDismiss = { dialogState.selectedSaleForDetails = null }
        )
    }
    dialogState.selectedTopItemForDetails?.let { item ->
        ReportsTopItemHistoryDialog(
            viewModel = viewModel,
            item = item,
            startTime = data.metrics.bounds.startMillis,
            endTime = data.metrics.bounds.endMillis,
            currency = data.currency,
            scope = scope,
            onSelectSale = { dialogState.selectedSaleForDetails = it },
            onDismiss = { dialogState.selectedTopItemForDetails = null }
        )
    }
    dialogState.showLowStockType?.let { type ->
        val list = if (type == "PRODUCT") data.catalog.lowStockProducts else data.catalog.lowStockMaterials
        val title = if (type == "PRODUCT") "المنتجات قليلة المخزون" else "المواد والخامات قليلة المخزون"
        ReportsLowStockDialog(
            title = title,
            items = list,
            reservedStockMap = data.catalog.reservedStockMap,
            onDismiss = { dialogState.showLowStockType = null }
        )
    }
    if (dialogState.showCustomerDebts) {
        ReportsCustomerDebtsDialog(
            viewModel = viewModel,
            customersWithDebt = data.catalog.customersWithDebt,
            totalCustDebt = data.totalCustDebt,
            settings = data.settings ?: StoreSettingsEntity(),
            currency = data.currency,
            onDismiss = { dialogState.showCustomerDebts = false }
        )
    }
    if (dialogState.showSupplierDebts) {
        ReportsSupplierDebtsDialog(
            suppliersWithDebt = data.catalog.suppliersWithDebt,
            totalSuppDebt = data.totalSuppDebt,
            currency = data.currency,
            onDismiss = { dialogState.showSupplierDebts = false }
        )
    }
    dialogState.selectedExpenseCategory?.let { cat ->
        val categoryTotal = remember(data.metrics.expensesByCategory, cat) {
            data.metrics.expensesByCategory.firstOrNull { it.first == cat }?.second ?: 0.0
        }
        ReportsExpenseCategoryDetailsDialog(
            viewModel = viewModel,
            category = cat,
            categoryTotal = categoryTotal,
            startTime = data.metrics.bounds.startMillis,
            endTime = data.metrics.bounds.endMillis,
            currency = data.currency,
            onDismiss = { dialogState.selectedExpenseCategory = null }
        )
    }
}

@Composable
internal fun ReportsExportDialogsHost(
    exportState: ReportsExportState,
    data: ReportsDataState,
    permissions: ReportsPermissions,
    context: Context,
    onSaveToDevice: (String) -> Unit
) {
    if (exportState.showPicker && permissions.canViewSalesReports) {
        ReportExportPickerDialog(
            periodDisplayLabel = ReportDataLoader.formatPeriodRange(data.metrics.bounds),
            canViewProfitAndCost = permissions.canViewProfit && permissions.canViewCost,
            onDismiss = { exportState.showPicker = false },
            onConfirmExport = { reportType, format ->
                exportState.startExport(reportType, format, data.metrics.bounds)
            }
        )
    }
    exportState.progress?.let { prog ->
        ReportExportProgressDialog(
            progress = prog,
            onCancel = { exportState.cancelActiveExport() }
        )
    }
    exportState.completedResult?.let { res ->
        ReportExportCompletedDialog(
            result = res,
            onPreview = { ReportExportCoordinator.openFileForPreview(context, res.file, res.format) },
            onShare = { ReportExportCoordinator.shareExportedFile(context, res) },
            onSaveToDevice = { onSaveToDevice(res.file.name) },
            onPrintPdf = if (res.format == ReportExportFormat.PDF) {
                {
                    val ok = ReportExportCoordinator.printExportedPdf(context, res)
                    if (!ok) Toast.makeText(context, "تعذر فتح خدمة الطباعة", Toast.LENGTH_SHORT).show()
                }
            } else null,
            onDismiss = { exportState.completedResult = null }
        )
    }
}

@Composable
private fun ReportsHelpDialog(topic: SimpleSummaryHelpTopic, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(topic.title, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)) },
        text = { Text(topic.explanation, style = MaterialTheme.typography.bodyMedium) },
        confirmButton = { TextButton(onClick = onDismiss) { Text("فهمت", fontWeight = FontWeight.Bold) } }
    )
}

@Composable
private fun ReportsInvoicesListDialog(
    viewModel: MainViewModel,
    startTime: Long,
    endTime: Long,
    invoiceCount: Int,
    periodLabel: String,
    currency: String,
    onSelectSale: (SaleEntity) -> Unit,
    onDismiss: () -> Unit
) {
    var salesPageLimit by remember(startTime, endTime) { mutableIntStateOf(50) }
    val pagedSales by remember(viewModel, startTime, endTime, salesPageLimit) {
        viewModel.getActiveSalesBetweenPaged(startTime, endTime, limit = salesPageLimit, offset = 0)
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.85f)) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column {
                        Text("فواتير المبيعات ($invoiceCount)", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                        Text("الفترة: $periodLabel", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = "إغلاق") }
                }
                Spacer(modifier = Modifier.height(10.dp))
                if (pagedSales.isEmpty()) {
                    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text("لا توجد فواتير لهذه الفترة", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    val timeFormat = remember { SimpleDateFormat("hh:mm a - yyyy/MM/dd", Locale.getDefault()) }
                    LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(pagedSales, key = { it.id }, contentType = { "sale" }) { sale ->
                            Card(
                                shape = RoundedCornerShape(10.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                                modifier = Modifier.fillMaxWidth().clickable { onSelectSale(sale) }
                            ) {
                                Row(modifier = Modifier.padding(12.dp).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("فاتورة #${InvoiceNumbering.format(sale.invoiceNumber)} • ${sale.customerName}", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                        Text(timeFormat.format(Date(sale.createdAt)), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text("طريقة الدفع: ${sale.paymentMethod}", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                                    }
                                    Text(formatCurrency(sale.finalAmount, currency), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary, fontSize = 14.sp)
                                }
                            }
                        }
                        if (pagedSales.size < invoiceCount) {
                            item {
                                OutlinedButton(
                                    onClick = { salesPageLimit += 50 },
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("reports_load_more_sales_btn")
                                ) { Text("عرض المزيد (${pagedSales.size} / $invoiceCount)") }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReportsTopItemHistoryDialog(
    viewModel: MainViewModel,
    item: TopItemSummary,
    startTime: Long,
    endTime: Long,
    currency: String,
    scope: CoroutineScope,
    onSelectSale: (SaleEntity) -> Unit,
    onDismiss: () -> Unit
) {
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

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.8f)) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(item.productName, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                        Text("إجمالي المبيعات: ${formatQuantity(item.quantity)} قطعة • ${formatCurrency(item.totalRevenue, currency)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = "إغلاق") }
                }
                Spacer(modifier = Modifier.height(10.dp))
                Text("العمليات في هذه الفترة:", style = MaterialTheme.typography.labelMedium)
                Spacer(modifier = Modifier.height(6.dp))

                val df = remember { SimpleDateFormat("yyyy/MM/dd hh:mm a", Locale.getDefault()) }
                LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(itemTransactions, key = { it.id }, contentType = { "sale_item" }) { lineItem ->
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                            modifier = Modifier.fillMaxWidth().clickable {
                                scope.launch {
                                    viewModel.getSaleDetails(lineItem.saleId).first?.let { onSelectSale(it) }
                                }
                            }
                        ) {
                            Row(modifier = Modifier.padding(10.dp).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Column {
                                    Text("فاتورة #${InvoiceNumbering.format(lineItem.invoiceNumber)} (${lineItem.customerName})", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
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
                            OutlinedButton(onClick = { itemPageLimit += 50 }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                                Text("عرض المزيد")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReportsLowStockDialog(
    title: String,
    items: List<ProductEntity>,
    reservedStockMap: Map<String, Double>,
    onDismiss: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.75f)) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column {
                        Text(title, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                        Text("أصناف وصلت للحد الأدنى أو نفدت", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = null) }
                }
                Spacer(modifier = Modifier.height(10.dp))
                LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(items, key = { it.id }, contentType = { "low_stock_item" }) { item ->
                        val reserved = reservedStockMap[item.id] ?: 0.0
                        val available = item.currentStock - reserved
                        val isOut = available <= 0
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))) {
                            Row(modifier = Modifier.padding(12.dp).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(item.name, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                    Text("الحد الأدنى المطلوب: ${item.minStock} ${item.unit}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    if (reserved > 0.001) {
                                        Text("الرصيد: ${item.currentStock} • محجوز: $reserved • متاح: $available ${item.unit}", fontSize = 11.sp, color = Color(0xFFED6C02), fontWeight = FontWeight.SemiBold)
                                    }
                                }
                                Surface(shape = RoundedCornerShape(8.dp), color = if (isOut) Color.Red.copy(alpha = 0.15f) else Color(0xFFED6C02).copy(alpha = 0.15f)) {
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

@Composable
private fun ReportsCustomerDebtsDialog(
    viewModel: MainViewModel,
    customersWithDebt: List<com.example.data.model.CustomerEntity>,
    totalCustDebt: Double,
    settings: StoreSettingsEntity,
    currency: String,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val openSalesForAging by remember(viewModel) {
        viewModel.getAllOpenCreditSalesForAging()
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val agingSummary = remember(openSalesForAging) {
        CustomerAccountUtils.computeDebtAging(openSalesForAging)
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.80f)) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column {
                        Text("مبالغ مستحقة من العملاء (لي)", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                        Text("الإجمالي: ${formatCurrency(totalCustDebt, currency)}", style = MaterialTheme.typography.bodySmall, color = Color(0xFF0288D1), fontWeight = FontWeight.SemiBold)
                    }
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = null) }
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
                            Surface(shape = RoundedCornerShape(8.dp), color = col.copy(alpha = 0.12f), modifier = Modifier.weight(1f)) {
                                Column(modifier = Modifier.padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(label, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = col)
                                    Text("%.0f".format(Locale.US, amount), fontSize = 11.sp, fontWeight = FontWeight.Bold, color = col, maxLines = 1)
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
                                openSalesForAging.filter { it.customerId == cust.id }.minByOrNull { it.dueDate ?: it.createdAt }
                            }
                            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))) {
                                Row(modifier = Modifier.padding(12.dp).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(cust.name, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                        if (cust.phone.isNotBlank()) Text(cust.phone, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(formatCurrency(cust.balance, currency), fontWeight = FontWeight.Bold, color = Color(0xFF0288D1), fontSize = 14.sp)
                                        if (cust.phone.isNotBlank()) {
                                            IconButton(
                                                onClick = {
                                                    val overdueDays = oldestSale?.let { CustomerAccountUtils.daysOverdue(it) } ?: 0
                                                    val msg = CustomerAccountUtils.formatPaymentReminderMessage(
                                                        template = settings.whatsappPaymentReminderTemplate,
                                                        customerName = cust.name,
                                                        dueAmount = cust.balance,
                                                        currency = currency,
                                                        storeName = settings.storeName,
                                                        oldestOverdueInvoiceNumber = oldestSale?.invoiceNumber,
                                                        oldestOverdueDays = overdueDays
                                                    )
                                                    WhatsAppLauncher.openChat(
                                                        context = context,
                                                        rawPhone = cust.phone,
                                                        message = msg,
                                                        defaultCountryCode = settings.defaultCountryCode,
                                                        allowEmptyPhone = false,
                                                        onError = { viewModel.showMessage(it) }
                                                    )
                                                },
                                                modifier = Modifier.size(36.dp).testTag("report_debt_reminder_${cust.id}")
                                            ) {
                                                Icon(Icons.Default.Send, contentDescription = "تذكير بالدفع", tint = Color(0xFF1B5E20), modifier = Modifier.size(18.dp))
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

@Composable
private fun ReportsSupplierDebtsDialog(
    suppliersWithDebt: List<com.example.data.model.SupplierEntity>,
    totalSuppDebt: Double,
    currency: String,
    onDismiss: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.75f)) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column {
                        Text("مبالغ مستحقة للموردين (عليّ)", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                        Text("الإجمالي: ${formatCurrency(totalSuppDebt, currency)}", style = MaterialTheme.typography.bodySmall, color = Color(0xFFE65100), fontWeight = FontWeight.SemiBold)
                    }
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = null) }
                }
                Spacer(modifier = Modifier.height(10.dp))
                if (suppliersWithDebt.isEmpty()) {
                    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text("لا توجد مبالغ مستحقة عليك للموردين 🎉", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(suppliersWithDebt, key = { it.id }, contentType = { "supplier_debt" }) { supp ->
                            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))) {
                                Row(modifier = Modifier.padding(12.dp).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Column {
                                        Text(supp.name, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                        if (supp.phone.isNotBlank()) Text(supp.phone, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Text(formatCurrency(supp.balance, currency), fontWeight = FontWeight.Bold, color = Color(0xFFE65100), fontSize = 14.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReportsExpenseCategoryDetailsDialog(
    viewModel: MainViewModel,
    category: String,
    categoryTotal: Double,
    startTime: Long,
    endTime: Long,
    currency: String,
    onDismiss: () -> Unit
) {
    var expensePageLimit by remember(category, startTime, endTime) { mutableIntStateOf(50) }
    val list by remember(viewModel, category, startTime, endTime, expensePageLimit) {
        viewModel.getExpensesByCategoryBetweenPaged(category, startTime, endTime, limit = expensePageLimit, offset = 0)
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.75f)) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column {
                        Text("مصروفات: $category", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                        Text("إجمالي: ${formatCurrency(categoryTotal, currency)}", style = MaterialTheme.typography.bodySmall, color = Color(0xFFD32F2F))
                    }
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = null) }
                }
                Spacer(modifier = Modifier.height(10.dp))
                val df = remember { SimpleDateFormat("yyyy/MM/dd hh:mm a", Locale.getDefault()) }
                LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(list, key = { it.id }, contentType = { "expense" }) { exp ->
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))) {
                            Row(modifier = Modifier.padding(12.dp).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(exp.notes.ifBlank { exp.category }, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                    Text(df.format(Date(exp.date)), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    if (exp.accountName.isNotBlank()) Text("من: ${exp.accountName}", fontSize = 10.sp, color = MaterialTheme.colorScheme.primary)
                                }
                                Text(formatCurrency(exp.amount, currency), fontWeight = FontWeight.Bold, color = Color(0xFFD32F2F), fontSize = 13.sp)
                            }
                        }
                    }
                    if (list.size >= expensePageLimit) {
                        item(key = "load_more_expenses") {
                            OutlinedButton(
                                onClick = { expensePageLimit += 50 },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("reports_expenses_load_more_btn")
                            ) { Text("عرض المزيد (${list.size})") }
                        }
                    }
                }
            }
        }
    }
}
