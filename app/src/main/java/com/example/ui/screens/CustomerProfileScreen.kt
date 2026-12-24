package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.dao.CustomerProfileAggregate
import com.example.data.model.*
import com.example.data.repository.CustomerPaymentReceipt
import com.example.ui.MainViewModel
import com.example.ui.components.StatusBadge
import com.example.util.CustomerAccountUtils
import com.example.util.CustomerReceiptGenerator
import com.example.util.InvoiceNumbering
import com.example.util.ShareHelper
import com.example.util.WhatsAppLauncher
import com.example.util.round2
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomerProfileScreen(
    customer: CustomerEntity,
    viewModel: MainViewModel,
    accounts: List<AccountEntity>,
    settings: StoreSettingsEntity,
    canCollect: Boolean,
    canAdjustBalance: Boolean,
    canManageCustomers: Boolean,
    onEditCustomer: (CustomerEntity) -> Unit,
    onRequestCollectPayment: (CustomerEntity, SaleEntity?) -> Unit,
    onRequestPayoutCredit: (CustomerEntity) -> Unit,
    onRequestAdjustBalance: (CustomerEntity) -> Unit,
    onBack: () -> Unit
) {
    BackHandler { onBack() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currency = settings.currencySymbol.ifBlank { "ج.م" }

    var selectedTab by remember { mutableIntStateOf(0) } // 0=فواتير مفتوحة, 1=الإيصالات, 2=كشف الحساب, 3=المبيعات والطلبات, 4=المرتجعات
    var aggregate by remember(customer.id) { mutableStateOf(CustomerProfileAggregate()) }
    var refreshTick by remember { mutableIntStateOf(0) }

    // SQL-paginated customer statement state
    val pageSize = 50
    var ledgerEntries by remember(customer.id) { mutableStateOf<List<CustomerLedgerEntryEntity>>(emptyList()) }
    var ledgerOffset by remember(customer.id) { mutableIntStateOf(0) }
    var hasMoreLedger by remember(customer.id) { mutableStateOf(false) }

    LaunchedEffect(customer.id, customer.balance, refreshTick) {
        aggregate = viewModel.getCustomerProfileAggregate(customer.id)
        val firstPage = viewModel.getCustomerLedgerPaged(customer.id, pageSize, 0)
        ledgerEntries = firstPage
        ledgerOffset = firstPage.size
        hasMoreLedger = firstPage.size >= pageSize
    }

    val openInvoices by remember(customer.id) {
        viewModel.getOpenInvoicesForCustomerFlow(customer.id, 50)
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    val receipts by remember(customer.id) {
        viewModel.getCustomerReceiptsPaged(customer.id, 50)
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    val recentSales by remember(customer.id) {
        viewModel.getSalesByCustomerPaged(customer.id, 30)
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    val recentOrders by remember(customer.id) {
        viewModel.getOrdersByCustomerPaged(customer.id, 30)
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    val recentReturns by remember(customer.id) {
        viewModel.getReturnsForCustomerPaged(customer.id, 30)
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    var receiptToView by remember { mutableStateOf<CustomerPaymentReceipt?>(null) }
    var receiptToVoid by remember { mutableStateOf<CustomerPaymentReceipt?>(null) }
    var isExporting by remember { mutableStateOf(false) }
    var showCatalogDialog by remember { mutableStateOf(false) }

    val overdueDays = remember(aggregate.oldestOverdueDueDate) {
        CustomerAccountUtils.daysOverdueFromDueDate(aggregate.oldestOverdueDueDate)
    }
    val availableCredit = remember(customer.creditLimit, customer.balance) {
        if (customer.creditLimit > 0.0) round2(maxOf(0.0, customer.creditLimit - maxOf(0.0, customer.balance))) else null
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(customer.name, fontWeight = FontWeight.Bold, maxLines = 1)
                        if (customer.phone.isNotBlank()) {
                            Text(customer.phone, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع")
                    }
                },
                actions = {
                    if (canManageCustomers) {
                        IconButton(onClick = { onEditCustomer(customer) }) {
                            Icon(Icons.Default.Edit, contentDescription = "تعديل بيانات العميل")
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 14.dp, vertical = 8.dp)
                .testTag("customer_profile_screen"),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Badges row
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (com.example.data.model.CustomerPricing.isMerchant(customer)) {
                    StatusBadge(
                        text = "تاجر • ${com.example.data.model.CustomerPricing.effectiveTierForCustomer(customer).labelAr}",
                        color = Color(0xFF1565C0)
                    )
                }
                if (customer.defaultDiscountPercent > 0.0) {
                    StatusBadge(
                        text = "خصم افتراضي ${customer.defaultDiscountPercent}%",
                        color = Color(0xFF6A1B9A)
                    )
                }
                if (customer.isUnreliable) {
                    StatusBadge(text = "⚠️ عميل غير ملتزم", color = Color(0xFFD97706))
                }
                if (!customer.isActive) {
                    StatusBadge(text = "معطل", color = Color.Gray)
                }
                if (overdueDays > 0) {
                    StatusBadge(text = "متأخر $overdueDays يوم", color = MaterialTheme.colorScheme.error)
                }
                if (customer.creditDays > 0) {
                    StatusBadge(text = "سماح ${customer.creditDays} يوم", color = MaterialTheme.colorScheme.primary)
                }
            }

            // Financial Summary Cards
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val balColor = when {
                    customer.balance > 0.005 -> MaterialTheme.colorScheme.error
                    customer.balance < -0.005 -> Color(0xFF0288D1)
                    else -> Color(0xFF2E7D32)
                }
                val balLabel = when {
                    customer.balance > 0.005 -> "عليه مديونية"
                    customer.balance < -0.005 -> "له رصيد دائن"
                    else -> "حساب متزن"
                }
                ProfileMetricCard(
                    title = balLabel,
                    value = "%.2f %s".format(Locale.US, kotlin.math.abs(customer.balance), currency),
                    color = balColor,
                    modifier = Modifier.weight(1f)
                )
                ProfileMetricCard(
                    title = if (availableCredit != null) "المتاح من الائتمان" else "الحد الائتماني",
                    value = if (availableCredit != null) "%.2f %s".format(Locale.US, availableCredit, currency) else "غير محدد",
                    subtitle = if (customer.creditLimit > 0) "الحد: %.0f".format(Locale.US, customer.creditLimit) else null,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f)
                )
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ProfileMetricCard(
                    title = "إجمالي المبيعات (${aggregate.salesCount})",
                    value = "%.2f %s".format(Locale.US, aggregate.totalSalesAmount, currency),
                    color = Color(0xFF37474F),
                    modifier = Modifier.weight(1f)
                )
                ProfileMetricCard(
                    title = "فواتير مفتوحة / متأخرة",
                    value = "${aggregate.openInvoicesCount} / ${aggregate.overdueInvoicesCount}",
                    subtitle = if (aggregate.overdueAmount > 0.005) "متأخر: %.2f".format(Locale.US, aggregate.overdueAmount) else null,
                    color = if (aggregate.overdueInvoicesCount > 0) MaterialTheme.colorScheme.error else Color(0xFF2E7D32),
                    modifier = Modifier.weight(1f)
                )
            }

            // Action Buttons Bar (gated by permissions)
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (canCollect) {
                    Button(
                        onClick = { onRequestCollectPayment(customer, null) },
                        modifier = Modifier.testTag("profile_collect_payment_btn")
                    ) {
                        Icon(Icons.Default.Payments, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("تحصيل دفعة", fontSize = 12.sp)
                    }
                }
                if (customer.balance > 0.005 && customer.phone.isNotBlank()) {
                    FilledTonalButton(
                        onClick = {
                            val oldest = openInvoices.firstOrNull { CustomerAccountUtils.daysOverdue(it) > 0 } ?: openInvoices.firstOrNull()
                            val msg = CustomerAccountUtils.formatPaymentReminderMessage(
                                template = settings.whatsappPaymentReminderTemplate,
                                customerName = customer.name,
                                dueAmount = customer.balance,
                                currency = currency,
                                storeName = settings.storeName,
                                oldestOverdueInvoiceNumber = oldest?.invoiceNumber,
                                oldestOverdueDays = oldest?.let { CustomerAccountUtils.daysOverdue(it) } ?: 0
                            )
                            WhatsAppLauncher.openChat(
                                context = context,
                                rawPhone = customer.phone,
                                message = msg,
                                defaultCountryCode = settings.defaultCountryCode,
                                allowEmptyPhone = false,
                                onError = { viewModel.showMessage(it) }
                            )
                        },
                        modifier = Modifier.testTag("profile_payment_reminder_btn")
                    ) {
                        Icon(Icons.Default.NotificationsActive, contentDescription = null, modifier = Modifier.size(16.dp), tint = Color(0xFF1B5E20))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("تذكير بالدفع", fontSize = 12.sp)
                    }
                }
                if (customer.phone.isNotBlank()) {
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:${customer.phone.trim()}")))
                            }
                        }
                    ) {
                        Icon(Icons.Default.Call, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("اتصال", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = {
                            WhatsAppLauncher.openChat(
                                context = context,
                                rawPhone = customer.phone,
                                defaultCountryCode = settings.defaultCountryCode,
                                allowEmptyPhone = false,
                                onError = { viewModel.showMessage(it) }
                            )
                        }
                    ) {
                        Icon(Icons.Default.Chat, contentDescription = null, modifier = Modifier.size(16.dp), tint = Color(0xFF1B5E20))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("واتساب", fontSize = 12.sp)
                    }
                }
                if (canCollect && customer.balance < -0.005) {
                    OutlinedButton(onClick = { onRequestPayoutCredit(customer) }) {
                        Text("صرف رصيد دائن", fontSize = 12.sp)
                    }
                }
                if (canAdjustBalance) {
                    OutlinedButton(onClick = { onRequestAdjustBalance(customer) }) {
                        Text("تسوية رصيد", fontSize = 12.sp)
                    }
                }
                OutlinedButton(
                    onClick = { showCatalogDialog = true },
                    modifier = Modifier.testTag("customer_send_catalog_btn")
                ) {
                    Icon(Icons.Default.PictureAsPdf, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("إرسال كتالوج", fontSize = 12.sp)
                }
                OutlinedButton(
                    enabled = !isExporting,
                    onClick = {
                        isExporting = true
                        scope.launch {
                            try {
                                val file = CustomerReceiptGenerator.generateCustomerStatementPdf(
                                    context = context,
                                    customer = customer,
                                    settings = settings,
                                    pageFetcher = { lim, off -> viewModel.getCustomerLedgerAscPaged(customer.id, lim, off) }
                                )
                                if (file != null && file.exists() && file.length() > 0L) ShareHelper.shareFile(context, file, "application/pdf", "كشف حساب ${customer.name}")
                                else viewModel.showMessage("تعذر حفظ كشف الحساب PDF — تم تسجيل الخطأ في سجل الأعطال")
                            } finally {
                                isExporting = false
                            }
                        }
                    }
                ) {
                    Icon(Icons.Default.PictureAsPdf, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("كشف PDF", fontSize = 12.sp)
                }
                OutlinedButton(
                    enabled = !isExporting,
                    onClick = {
                        isExporting = true
                        scope.launch {
                            try {
                                val file = CustomerReceiptGenerator.exportCustomerStatementExcel(
                                    context = context,
                                    customer = customer,
                                    settings = settings,
                                    pageFetcher = { lim, off -> viewModel.getCustomerLedgerAscPaged(customer.id, lim, off) }
                                )
                                ShareHelper.shareFile(
                                    context,
                                    file,
                                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                                    "كشف حساب ${customer.name}"
                                )
                            } catch (e: Exception) {
                                viewModel.showMessage("تعذر تصدير كشف الحساب Excel: ${e.message}")
                            } finally {
                                isExporting = false
                            }
                        }
                    }
                ) {
                    Icon(Icons.Default.TableChart, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Excel", fontSize = 12.sp)
                }
            }

            if (customer.notes.isNotBlank() || customer.address.isNotBlank()) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Column(modifier = Modifier.padding(10.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        if (customer.address.isNotBlank()) {
                            Text("العنوان: ${customer.address}", style = MaterialTheme.typography.bodySmall)
                        }
                        if (customer.notes.isNotBlank()) {
                            Text("ملاحظات: ${customer.notes}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }

            // Section Tabs
            ScrollableTabRow(selectedTabIndex = selectedTab, edgePadding = 0.dp) {
                Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("مفتوحة (${aggregate.openInvoicesCount})") })
                Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("الإيصالات (${receipts.size})") })
                Tab(selected = selectedTab == 2, onClick = { selectedTab = 2 }, text = { Text("كشف الحساب (${aggregate.ledgerCount})") })
                Tab(selected = selectedTab == 3, onClick = { selectedTab = 3 }, text = { Text("المبيعات والطلبات") })
                Tab(selected = selectedTab == 4, onClick = { selectedTab = 4 }, text = { Text("المرتجعات (${aggregate.returnsCount})") })
            }

            val dateFmt = remember { SimpleDateFormat("yyyy/MM/dd", Locale.US) }

            LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when (selectedTab) {
                    0 -> {
                        if (openInvoices.isEmpty()) {
                            item { EmptyTabNote("لا توجد فواتير مفتوحة على هذا العميل") }
                        } else {
                            items(openInvoices, key = { it.id }) { sale ->
                                val openAmt = CustomerAccountUtils.effectiveOpenRemaining(sale)
                                val od = CustomerAccountUtils.daysOverdue(sale)
                                Card(shape = RoundedCornerShape(10.dp)) {
                                    Row(
                                        modifier = Modifier.padding(12.dp).fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text("فاتورة #${InvoiceNumbering.format(sale.invoiceNumber)}", fontWeight = FontWeight.Bold)
                                            Text("التاريخ: ${dateFmt.format(Date(sale.createdAt))}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            sale.dueDate?.let { d ->
                                                Text("الاستحقاق: ${dateFmt.format(Date(d))}", fontSize = 11.sp, color = if (od > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                            if (od > 0) {
                                                Spacer(modifier = Modifier.height(2.dp))
                                                StatusBadge(text = "متأخر $od يوم", color = MaterialTheme.colorScheme.error)
                                            }
                                        }
                                        Column(horizontalAlignment = Alignment.End) {
                                            Text("%.2f %s".format(Locale.US, openAmt, currency), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error)
                                            if (canCollect) {
                                                TextButton(
                                                    onClick = { onRequestCollectPayment(customer, sale) },
                                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                                ) {
                                                    Text("سداد هذه الفاتورة", fontSize = 11.sp)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    1 -> {
                        if (receipts.isEmpty()) {
                            item { EmptyTabNote("لا توجد إيصالات تحصيل مسجلة") }
                        } else {
                            items(receipts, key = { it.refNumber }) { row ->
                                Card(shape = RoundedCornerShape(10.dp)) {
                                    Row(
                                        modifier = Modifier.padding(12.dp).fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                Text(row.refNumber, fontWeight = FontWeight.Bold)
                                                if (row.isVoided > 0) StatusBadge(text = "ملغي", color = MaterialTheme.colorScheme.error)
                                            }
                                            Text(dateFmt.format(Date(row.date)), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        Column(horizontalAlignment = Alignment.End) {
                                            Text("%.2f %s".format(Locale.US, row.totalAmount, currency), fontWeight = FontWeight.Bold, color = Color(0xFF2E7D32))
                                            TextButton(
                                                onClick = {
                                                    scope.launch {
                                                        receiptToView = viewModel.getReceiptByNumber(row.refNumber)
                                                    }
                                                },
                                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                                            ) {
                                                Text("عرض الإيصال", fontSize = 11.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    2 -> {
                        if (ledgerEntries.isEmpty()) {
                            item { EmptyTabNote("لا توجد قيود في كشف الحساب") }
                        } else {
                            items(ledgerEntries, key = { it.id }) { entry ->
                                Card(shape = RoundedCornerShape(10.dp)) {
                                    Row(
                                        modifier = Modifier.padding(10.dp).fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(entry.notes.ifBlank { entry.type }, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                                            Text(
                                                "${dateFmt.format(Date(entry.date))} • ${entry.refNumber.ifBlank { entry.type }}",
                                                fontSize = 11.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Column(horizontalAlignment = Alignment.End) {
                                            if (entry.debit > 0) {
                                                Text("+%.2f".format(Locale.US, entry.debit), color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                            }
                                            if (entry.credit > 0) {
                                                Text("-%.2f".format(Locale.US, entry.credit), color = Color(0xFF2E7D32), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                            }
                                            Text("الرصيد: %.2f".format(Locale.US, entry.runningBalance), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                }
                            }
                            if (hasMoreLedger) {
                                item {
                                    OutlinedButton(
                                        onClick = {
                                            scope.launch {
                                                val nextPage = viewModel.getCustomerLedgerPaged(customer.id, pageSize, ledgerOffset)
                                                ledgerEntries = ledgerEntries + nextPage
                                                ledgerOffset += nextPage.size
                                                hasMoreLedger = nextPage.size >= pageSize
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text("عرض المزيد من القيود")
                                    }
                                }
                            }
                        }
                    }
                    3 -> {
                        if (recentSales.isEmpty() && recentOrders.isEmpty()) {
                            item { EmptyTabNote("لا توجد مبيعات أو طلبات مرتبطة") }
                        } else {
                            if (recentSales.isNotEmpty()) {
                                item { Text("آخر المبيعات", fontWeight = FontWeight.Bold, fontSize = 13.sp) }
                                items(recentSales, key = { "sale_${it.id}" }) { sale ->
                                    Card(shape = RoundedCornerShape(10.dp)) {
                                        Row(modifier = Modifier.padding(10.dp).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Column {
                                                Text("فاتورة #${InvoiceNumbering.format(sale.invoiceNumber)}", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                                Text(dateFmt.format(Date(sale.createdAt)), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                            Text("%.2f %s".format(Locale.US, sale.finalAmount, currency), fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                            if (recentOrders.isNotEmpty()) {
                                item { Text("الطلبات الأونلاين", fontWeight = FontWeight.Bold, fontSize = 13.sp) }
                                items(recentOrders, key = { "order_${it.id}" }) { ord ->
                                    Card(shape = RoundedCornerShape(10.dp)) {
                                        Row(modifier = Modifier.padding(10.dp).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Column {
                                                Text("طلب #${InvoiceNumbering.format(ord.orderNumber)} (${ord.status})", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                                Text(dateFmt.format(Date(ord.createdAt)), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                            Text("%.2f %s".format(Locale.US, ord.finalAmount, currency), fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    4 -> {
                        if (recentReturns.isEmpty()) {
                            item { EmptyTabNote("لا توجد مرتجعات لهذا العميل") }
                        } else {
                            items(recentReturns, key = { it.id }) { ret ->
                                Card(shape = RoundedCornerShape(10.dp)) {
                                    Row(modifier = Modifier.padding(10.dp).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Column {
                                            Text("مرتجع #${InvoiceNumbering.format(ret.returnNumber)}", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                            Text(ret.reason.ifBlank { dateFmt.format(Date(ret.createdAt)) }, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        Text("%.2f %s".format(Locale.US, ret.totalAmount, currency), fontWeight = FontWeight.Bold, color = Color(0xFFE65100))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    receiptToView?.let { r ->
        CustomerPaymentReceiptDialog(
            receipt = r,
            settings = settings,
            canVoid = canAdjustBalance,
            onDismiss = { receiptToView = null },
            onVoidRequested = {
                receiptToVoid = r
                receiptToView = null
            },
            onMessage = { viewModel.showMessage(it) }
        )
    }

    receiptToVoid?.let { r ->
        VoidPaymentReasonDialog(
            receiptNumber = r.receiptNumber,
            totalAmount = r.totalAmount,
            currency = currency,
            onDismiss = { receiptToVoid = null },
            onConfirm = { reason ->
                viewModel.voidCustomerPayment(r.receiptNumber, reason) {
                    receiptToVoid = null
                    refreshTick++
                }
            }
        )
    }

    if (showCatalogDialog) {
        val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
        val suggestedTier = when (com.example.data.model.CustomerPricing.effectiveTierForCustomer(customer)) {
            com.example.data.model.PriceTier.WHOLESALE -> com.example.util.media.CardPriceTier.WHOLESALE
            com.example.data.model.PriceTier.SPECIAL -> com.example.util.media.CardPriceTier.SPECIAL
            com.example.data.model.PriceTier.RETAIL -> com.example.util.media.CardPriceTier.RETAIL
        }
        com.example.ui.components.CatalogBuilderDialog(
            viewModel = viewModel,
            currentUser = currentUser,
            customerPhone = customer.phone.takeIf { it.isNotBlank() },
            initialPriceTier = suggestedTier,
            onDismiss = { showCatalogDialog = false }
        )
    }
}

@Composable
private fun ProfileMetricCard(
    title: String,
    value: String,
    color: Color,
    modifier: Modifier = Modifier,
    subtitle: String? = null
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = color.copy(alpha = 0.08f))
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Text(title, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold), color = color)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun EmptyTabNote(text: String) {
    Box(modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp), contentAlignment = Alignment.Center) {
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
}
