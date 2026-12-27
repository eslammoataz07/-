package com.example.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.*
import com.example.ui.MainViewModel
import com.example.ui.components.EmptyState
import com.example.ui.components.StatusBadge
import com.example.ui.components.UnifiedQuantityStepper
import com.example.ui.components.dialogMaxWidth
import com.example.util.PdfInvoiceGenerator
import com.example.util.ShareHelper
import com.example.util.invoice.InvoiceDocument
import com.example.util.invoice.PrintCoordinator
import com.example.util.scan.calculateChangeDue
import kotlinx.coroutines.flow.flatMapLatest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@Composable
fun InvoicesHistoryView(
    viewModel: MainViewModel,
    currency: String,
    onSelectSale: (SaleEntity) -> Unit,
    onPrintSale: ((SaleEntity) -> Unit)? = null
) {
    var search by remember { mutableStateOf("") }
    var debouncedSearch by remember { mutableStateOf("") }
    var limit by remember { mutableIntStateOf(200) }

    LaunchedEffect(search) {
        val trimmed = search.trim()
        if (trimmed.isEmpty()) {
            debouncedSearch = ""
            limit = 200
        } else {
            kotlinx.coroutines.delay(250)
            debouncedSearch = trimmed
            limit = 200
        }
    }

    val queryState by rememberUpdatedState(Pair(debouncedSearch, limit))
    val filtered by remember(viewModel) {
        snapshotFlow { queryState }
            .flatMapLatest { (q, lim) -> viewModel.getSalesHistoryPaged(q, lim) }
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    val searchState by rememberUpdatedState(debouncedSearch)
    val matchingCount by remember(viewModel) {
        snapshotFlow { searchState }
            .flatMapLatest { q -> viewModel.getSalesHistoryMatchingCount(q) }
    }.collectAsStateWithLifecycle(initialValue = 0)

    Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
        OutlinedTextField(
            value = search,
            onValueChange = { search = it },
            placeholder = { Text("ابحث برقم الفاتورة أو اسم العميل أو الهاتف...") },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            modifier = Modifier.fillMaxWidth().testTag("sales_history_search_input"),
            singleLine = true,
            shape = RoundedCornerShape(12.dp)
        )

        Spacer(modifier = Modifier.height(10.dp))

        if (filtered.isEmpty()) {
            EmptyState(
                icon = Icons.Default.ReceiptLong,
                title = "لا توجد فواتير مطابقة",
                message = "ابدأ بإنشاء أول فاتورة بيع من نقطة البيع POS"
            )
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(filtered, key = { it.id }, contentType = { "sale" }) { sale ->
                    RecentSaleCard(
                        sale = sale,
                        currency = currency,
                        onClick = { onSelectSale(sale) },
                        onPrintClick = if (onPrintSale != null) {
                            { onPrintSale(sale) }
                        } else null
                    )
                }
                if (filtered.size < matchingCount) {
                    item(key = "load_more_sales") {
                        OutlinedButton(
                            onClick = { limit += 200 },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp)
                                .testTag("load_more_sales_button")
                        ) {
                            Text("عرض المزيد (${filtered.size} من $matchingCount)")
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun InvoiceDetailsDialog(
    sale: SaleEntity,
    settings: StoreSettingsEntity,
    viewModel: MainViewModel,
    isReprint: Boolean = false,
    tenderedAmount: Double? = null,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val currentUser by viewModel.currentUser.collectAsStateWithLifecycle()
    val canReturnSale = currentUser?.hasPermission(Permissions.SALES_RETURN) == true
    val canVoidSale = currentUser?.hasPermission(Permissions.SALES_VOID) == true
    val canViewCost = currentUser?.hasPermission(Permissions.PRODUCTS_VIEW_COST) == true
    var items by remember { mutableStateOf<List<SaleItemEntity>>(emptyList()) }
    var materials by remember { mutableStateOf<List<SaleItemMaterialEntity>>(emptyList()) }
    var linkedOrder by remember { mutableStateOf<OrderEntity?>(null) }
    var showReturnDialog by remember { mutableStateOf(false) }
    var showVoidDialog by remember { mutableStateOf(false) }

    LaunchedEffect(sale.id) {
        val details = viewModel.getSaleDetails(sale.id)
        items = details.second
        materials = viewModel.getMaterialsForSale(sale.id)
        linkedOrder = viewModel.getOrderBySaleId(sale.id)
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.92f)
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "فاتورة بيع #${com.example.util.InvoiceNumbering.format(sale.invoiceNumber)}",
                                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            when (sale.status) {
                                "RETURNED" -> StatusBadge(text = "مرتجع كلي", color = Color(0xFFD32F2F))
                                "PARTIALLY_RETURNED" -> StatusBadge(text = "مرتجع جزئي", color = Color(0xFFE65100))
                                "VOIDED" -> StatusBadge(text = "ملغاة", color = Color.Gray)
                                else -> StatusBadge(text = "مكتملة", color = Color(0xFF2E7D32))
                            }
                        }
                        Text(
                            text = SimpleDateFormat("yyyy/MM/dd hh:mm a", Locale.getDefault()).format(Date(sale.createdAt)),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "إغلاق")
                    }
                }

                if (sale.status == "VOIDED") {
                    Spacer(modifier = Modifier.height(6.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Cancel, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "فاتورة ملغاة - تم استرجاع المخزون وعكس التأثير المالي",
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 11.sp
                            )
                        }
                    }
                } else if (sale.status == "RETURNED") {
                    Spacer(modifier = Modifier.height(6.dp))
                    Surface(
                        color = Color(0xFFFFEBEE),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.AssignmentReturn, contentDescription = null, tint = Color(0xFFD32F2F), modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "تم رد الفاتورة بالكامل (مرتجع كلي) - لا يمكن إرجاعها مرة أخرى",
                                color = Color(0xFFD32F2F),
                                fontWeight = FontWeight.Bold,
                                fontSize = 11.sp
                            )
                        }
                    }
                } else if (sale.status == "PARTIALLY_RETURNED") {
                    Spacer(modifier = Modifier.height(6.dp))
                    Surface(
                        color = Color(0xFFFFF3E0),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Info, contentDescription = null, tint = Color(0xFFE65100), modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "فاتورة بها مرتجع جزئي - يمكن إرجاع باقي الأصناف المتبقية",
                                color = Color(0xFFE65100),
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 11.sp
                            )
                        }
                    }
                }

                Divider(modifier = Modifier.padding(vertical = 8.dp))

                // Info Rows
                Text("العميل: ${sale.customerName}", fontWeight = FontWeight.Bold)
                Text("طريقة الدفع: ${sale.paymentMethod} • الكاشير: ${sale.userName}", style = MaterialTheme.typography.bodySmall)
                if (sale.notes.isNotBlank()) {
                    Text("ملاحظة: ${sale.notes}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Items list
                Text("الأصناف والخدمات في الفاتورة:", style = MaterialTheme.typography.labelLarge)
                LazyColumn(modifier = Modifier.weight(1f).padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(items, key = { it.id }, contentType = { "sale_item" }) { item ->
                        val itemMats = remember(materials, item.id) { materials.filter { it.saleItemId == item.id } }
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(8.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(item.productName, fontWeight = FontWeight.SemiBold)
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Surface(
                                            shape = RoundedCornerShape(4.dp),
                                            color = when (item.itemType) {
                                                "CUSTOM_JOB" -> Color(0xFFE65100).copy(alpha = 0.15f)
                                                ItemType.SERVICE.name -> Color(0xFF673AB7).copy(alpha = 0.15f)
                                                else -> MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                                            }
                                        ) {
                                            Text(
                                                text = when (item.itemType) {
                                                    "CUSTOM_JOB" -> "شغل مخصص"
                                                    ItemType.SERVICE.name -> "خدمة"
                                                    else -> "منتج"
                                                },
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = when (item.itemType) {
                                                    "CUSTOM_JOB" -> Color(0xFFE65100)
                                                    ItemType.SERVICE.name -> Color(0xFF673AB7)
                                                    else -> MaterialTheme.colorScheme.primary
                                                },
                                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                            )
                                        }
                                    }
                                    Text(
                                        text = String.format(Locale.US, "%.2f %s", item.subtotal, settings.currencySymbol),
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Text("${item.quantity} × ${item.unitPrice}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

                                // If raw materials were consumed for this item:
                                if (itemMats.isNotEmpty()) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.4f),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(modifier = Modifier.padding(6.dp)) {
                                            Text("الخامات المستهلكة للتنفيذ:", fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                            itemMats.forEach { mat ->
                                                val costSuffix = if (canViewCost) " (تكلفة: %.2f %s)".format(mat.totalCost, settings.currencySymbol) else ""
                                                Text(
                                                    "• ${mat.materialName}: ${mat.quantityConsumed} ${mat.unit}$costSuffix",
                                                    fontSize = 10.sp,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Financial Box
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("المجموع الفرعي:")
                            Text("%.2f %s".format(sale.totalAmount, settings.currencySymbol))
                        }
                        if (sale.discountAmount > 0) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("الخصم:")
                                Text("-%.2f %s".format(sale.discountAmount, settings.currencySymbol))
                            }
                        }
                        if (sale.taxAmount > 0) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("الضريبة:")
                                Text("+%.2f %s".format(sale.taxAmount, settings.currencySymbol))
                            }
                        }
                        Divider(modifier = Modifier.padding(vertical = 4.dp))
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("الصافي النهائي:", fontWeight = FontWeight.Bold)
                            Text(String.format(Locale.US, "%.2f %s", sale.finalAmount, settings.currencySymbol), fontWeight = FontWeight.Bold)
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("المدفوع: %.2f | المتبقي: %.2f".format(sale.paidAmount, sale.remainingAmount), style = MaterialTheme.typography.bodySmall)
                        }
                        if (!isReprint && tenderedAmount != null && tenderedAmount > 0.0) {
                            val changeAmount = calculateChangeDue(sale.finalAmount, tenderedAmount).coerceAtLeast(0.0)
                            Spacer(modifier = Modifier.height(6.dp))
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = Color(0xFFE8F5E9),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = String.format(
                                        Locale.US,
                                        "المستلم: %.2f %s | الباقي: %.2f %s",
                                        tenderedAmount,
                                        settings.currencySymbol,
                                        changeAmount,
                                        settings.currencySymbol
                                    ),
                                    color = Color(0xFF2E7D32),
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .padding(horizontal = 10.dp, vertical = 6.dp)
                                        .testTag("invoice_tendered_change_summary")
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Actions: Print, Share PDF, Share Image, WhatsApp, Return
                val products by viewModel.products.collectAsStateWithLifecycle()
                val customers by viewModel.customers.collectAsStateWithLifecycle()
                var paymentBreakdown by remember(sale.id) {
                    mutableStateOf<List<com.example.util.SalePaymentBreakdownItem>>(emptyList())
                }
                LaunchedEffect(sale.id) {
                    paymentBreakdown = viewModel.getSalePaymentBreakdown(sale.id)
                }
                if (paymentBreakdown.size > 1 || (paymentBreakdown.isNotEmpty() && sale.paymentMethod == com.example.util.SplitPaymentCalculator.MIXED_PAYMENT_LABEL)) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f),
                        modifier = Modifier.fillMaxWidth().testTag("invoice_split_payment_breakdown")
                    ) {
                        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("تفاصيل الدفع المقسّم:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            paymentBreakdown.forEach { pLine ->
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    val accLabel = if (pLine.accountName.isNotBlank()) " (${pLine.accountName})" else ""
                                    Text("• ${pLine.method}$accLabel", style = MaterialTheme.typography.bodySmall)
                                    Text(
                                        String.format(Locale.US, "%.2f %s", pLine.amount, settings.currencySymbol),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                            if (sale.remainingAmount > 0.001) {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("• آجل (متبقي)", style = MaterialTheme.typography.bodySmall, color = Color(0xFFE65100))
                                    Text(
                                        String.format(Locale.US, "%.2f %s", sale.remainingAmount, settings.currencySymbol),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color(0xFFE65100)
                                    )
                                }
                            }
                        }
                    }
                }
                val productsById = remember(products) { products.associateBy { it.id } }
                val customerPhone = remember(customers, sale.customerId) {
                    customers.find { it.id == sale.customerId }?.phone.orEmpty()
                }
                val invoicePaymentLines = remember(paymentBreakdown) {
                    paymentBreakdown.map {
                        com.example.util.invoice.InvoicePaymentLine(
                            method = it.method,
                            accountName = it.accountName,
                            amount = it.amount
                        )
                    }
                }
                val invoiceDocument = remember(sale, items, settings, customerPhone, productsById, isReprint, invoicePaymentLines) {
                    InvoiceDocument.fromSale(
                        sale = sale,
                        items = items,
                        settings = settings,
                        customerPhone = customerPhone,
                        productsById = productsById,
                        isReprint = isReprint,
                        paymentLines = invoicePaymentLines
                    )
                }

                val failedPrintState by PrintCoordinator.failedPrintState.collectAsStateWithLifecycle()

                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 220.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    ThermalPrintingProgressBanner()
                    if (failedPrintState != null) {
                        FailedPrintRetryBanner(
                            failedState = failedPrintState!!,
                            onDismiss = { PrintCoordinator.dismissFailedPrintState() }
                        )
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(
                            onClick = {
                                PrintCoordinator(context, viewModel.customPrinterTransportFactory).print(invoiceDocument, settings) { msg ->
                                    viewModel.showMessage(msg)
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                            modifier = Modifier
                                .weight(1.25f)
                                .testTag("invoice_print_button")
                        ) {
                            Icon(Icons.Default.Print, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = if (!isReprint) "طباعة الفاتورة" else "طباعة",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        OutlinedButton(
                            onClick = {
                                val pdfFile = PdfInvoiceGenerator.generateInvoicePdf(
                                    context = context,
                                    document = invoiceDocument,
                                    settings = settings
                                )
                                if (pdfFile != null) {
                                    ShareHelper.sharePdfFile(context, pdfFile, "فاتورة #${com.example.util.InvoiceNumbering.format(sale.invoiceNumber)}")
                                } else {
                                    viewModel.showMessage("حدث خطأ أثناء إنشاء ملف PDF")
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                            modifier = Modifier
                                .weight(0.85f)
                                .testTag("invoice_pdf_button")
                        ) {
                            Icon(Icons.Default.PictureAsPdf, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(3.dp))
                            Text("PDF", fontSize = 12.sp)
                        }

                        OutlinedButton(
                            onClick = {
                                val pngFile = PdfInvoiceGenerator.generateInvoicePng(
                                    context = context,
                                    document = invoiceDocument,
                                    settings = settings
                                )
                                if (pngFile != null) {
                                    ShareHelper.shareImageFile(context, pngFile, "فاتورة #${com.example.util.InvoiceNumbering.format(sale.invoiceNumber)}")
                                } else {
                                    viewModel.showMessage("حدث خطأ أثناء إنشاء صورة الفاتورة")
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                            modifier = Modifier
                                .weight(1.1f)
                                .testTag("invoice_share_image_button")
                        ) {
                            Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(3.dp))
                            Text("مشاركة كصورة", fontSize = 11.sp)
                        }
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(
                            onClick = {
                                val pdfFile = PdfInvoiceGenerator.generateInvoicePdf(
                                    context = context,
                                    document = invoiceDocument,
                                    settings = settings
                                )
                                if (pdfFile != null) {
                                    ShareHelper.sharePdfToWhatsApp(
                                        context = context,
                                        file = pdfFile,
                                        title = "فاتورة #${com.example.util.InvoiceNumbering.format(sale.invoiceNumber)}",
                                        recipientPhone = customerPhone.ifBlank { null },
                                        defaultCountryCode = settings.defaultCountryCode
                                    )
                                } else {
                                    viewModel.showMessage("حدث خطأ أثناء إنشاء ملف PDF")
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFF1B5E20)),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("invoice_whatsapp_pdf_button")
                        ) {
                            Icon(Icons.Default.PictureAsPdf, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(3.dp))
                            Text("PDF واتساب", fontSize = 11.sp)
                        }

                        OutlinedButton(
                            onClick = {
                                val pngFile = PdfInvoiceGenerator.generateInvoicePng(
                                    context = context,
                                    document = invoiceDocument,
                                    settings = settings
                                )
                                if (pngFile != null) {
                                    ShareHelper.shareImageToWhatsApp(
                                        context = context,
                                        file = pngFile,
                                        title = "فاتورة #${com.example.util.InvoiceNumbering.format(sale.invoiceNumber)}",
                                        recipientPhone = customerPhone.ifBlank { null },
                                        defaultCountryCode = settings.defaultCountryCode
                                    )
                                } else {
                                    viewModel.showMessage("حدث خطأ أثناء إنشاء صورة الفاتورة")
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFF1B5E20)),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("invoice_whatsapp_image_button")
                        ) {
                            Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(3.dp))
                            Text("صورة واتساب", fontSize = 11.sp)
                        }
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(
                            onClick = {
                                ShareHelper.shareInvoiceViaWhatsApp(
                                    context = context,
                                    sale = sale,
                                    items = items,
                                    customerPhone = customerPhone.ifBlank { null },
                                    settings = settings,
                                    paymentLines = paymentBreakdown
                                )
                            },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = Color(0xFF2E7D32)
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("invoice_whatsapp_button")
                        ) {
                            Icon(Icons.Default.Send, contentDescription = null, modifier = Modifier.size(15.dp), tint = Color(0xFF25D366))
                            Spacer(modifier = Modifier.width(3.dp))
                            Text("واتساب", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }

                        if (sale.status != "RETURNED" && sale.status != "VOIDED" && canReturnSale) {
                            FilledTonalButton(
                                onClick = { showReturnDialog = true },
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = Color(0xFFFFF3E0),
                                    contentColor = Color(0xFFE65100)
                                )
                            ) {
                                Icon(Icons.Default.AssignmentReturn, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(modifier = Modifier.width(3.dp))
                                Text("مرتجع", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        } else if (sale.status == "RETURNED") {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = Color(0xFFFFEBEE),
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(6.dp)) {
                                    Text("مرتجع كلي", fontSize = 10.sp, color = Color(0xFFD32F2F), fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }

                    if (sale.status == SaleStatus.COMPLETED.name && sale.returnedAmount <= 0.0 && canVoidSale) {
                        Button(
                            onClick = { showVoidDialog = true },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("invoice_void_button")
                        ) {
                            Icon(Icons.Default.Cancel, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("إلغاء الفاتورة", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }

    if (showReturnDialog) {
        CreateSaleReturnDialog(
            sale = sale,
            items = items,
            viewModel = viewModel,
            currency = settings.currencySymbol,
            onDismiss = { showReturnDialog = false },
            onSuccess = {
                showReturnDialog = false
                onDismiss()
            }
        )
    }

    if (showVoidDialog) {
        VoidSaleConfirmDialog(
            sale = sale,
            linkedOrder = linkedOrder,
            viewModel = viewModel,
            currency = settings.currencySymbol,
            onDismiss = { showVoidDialog = false },
            onConfirmed = {
                showVoidDialog = false
                onDismiss()
            }
        )
    }
}

@Composable
private fun VoidSaleConfirmDialog(
    sale: SaleEntity,
    linkedOrder: OrderEntity?,
    viewModel: MainViewModel,
    currency: String,
    onDismiss: () -> Unit,
    onConfirmed: () -> Unit
) {
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    val hasAppliedDeposit = linkedOrder != null &&
        linkedOrder.depositResolution == "APPLIED" &&
        !linkedOrder.depositTxId.isNullOrBlank() &&
        linkedOrder.depositAmount > 0.0
    val hasCustomerForCredit = !linkedOrder?.customerId.isNullOrBlank() || !sale.customerId.isNullOrBlank()
    var reason by remember { mutableStateOf("") }
    var depositAction by remember { mutableStateOf(OrderDepositCancelAction.REFUND_CASH) }
    var selectedAccountId by remember(accounts, linkedOrder, sale) {
        mutableStateOf(
            linkedOrder?.depositAccountId?.takeIf { id -> id.isNotBlank() && accounts.any { it.id == id } }
                ?: sale.accountId?.takeIf { id -> id.isNotBlank() && accounts.any { it.id == id } }
                ?: accounts.firstOrNull { it.isDefault }?.id
                ?: accounts.firstOrNull()?.id
        )
    }
    var accountMenuExpanded by remember { mutableStateOf(false) }
    val selectedAccount = accounts.firstOrNull { it.id == selectedAccountId }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Default.Cancel,
                contentDescription = "إلغاء الفاتورة",
                tint = MaterialTheme.colorScheme.error
            )
        },
        title = {
            Text(
                text = "تأكيد إلغاء فاتورة #${com.example.util.InvoiceNumbering.format(sale.invoiceNumber)}",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = "سيتم عكس حركة المخزون والمديونية والتحصيل المرتبطة بهذه الفاتورة دون حذف أي سجل تاريخي.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedTextField(
                    value = reason,
                    onValueChange = { reason = it },
                    label = { Text("سبب الإلغاء (اختياري)") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("void_sale_reason_input")
                )
                if (hasAppliedDeposit && linkedOrder != null) {
                    val depAmtText = String.format(Locale.US, "%.2f %s", linkedOrder.depositAmount, currency)
                    HorizontalDivider()
                    Text(
                        text = "الفاتورة مرتبطة بطلب عليه عربون ($depAmtText):",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable { depositAction = OrderDepositCancelAction.REFUND_CASH }
                            .testTag("void_sale_deposit_refund_cash"),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = depositAction == OrderDepositCancelAction.REFUND_CASH,
                            onClick = { depositAction = OrderDepositCancelAction.REFUND_CASH }
                        )
                        Text("رد العربون نقداً", style = MaterialTheme.typography.bodyMedium)
                    }
                    if (depositAction == OrderDepositCancelAction.REFUND_CASH) {
                        Box(modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(
                                onClick = { accountMenuExpanded = true },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("void_sale_deposit_account_selector")
                            ) {
                                Icon(Icons.Default.AccountBalanceWallet, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = selectedAccount?.name ?: "اختر حساب الرد",
                                    modifier = Modifier.weight(1f)
                                )
                                Icon(Icons.Default.ArrowDropDown, contentDescription = null)
                            }
                            DropdownMenu(
                                expanded = accountMenuExpanded,
                                onDismissRequest = { accountMenuExpanded = false }
                            ) {
                                accounts.forEach { acc ->
                                    DropdownMenuItem(
                                        text = { Text("${acc.name} (${String.format(Locale.US, "%.2f", acc.balance)} $currency)") },
                                        onClick = {
                                            selectedAccountId = acc.id
                                            accountMenuExpanded = false
                                        }
                                    )
                                }
                            }
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable(enabled = hasCustomerForCredit) {
                                depositAction = OrderDepositCancelAction.CUSTOMER_CREDIT
                            }
                            .testTag("void_sale_deposit_customer_credit"),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = depositAction == OrderDepositCancelAction.CUSTOMER_CREDIT,
                            onClick = { if (hasCustomerForCredit) depositAction = OrderDepositCancelAction.CUSTOMER_CREDIT },
                            enabled = hasCustomerForCredit
                        )
                        Text(
                            text = if (hasCustomerForCredit) {
                                "تحويل العربون رصيداً للعميل"
                            } else {
                                "تحويل رصيد (غير متاح لعدم وجود عميل مسجّل)"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (hasCustomerForCredit) {
                                MaterialTheme.colorScheme.onSurface
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val effectiveReason = reason.trim().ifBlank { "طلب المستخدم" }
                    viewModel.voidSale(
                        saleId = sale.id,
                        reason = effectiveReason,
                        depositAction = depositAction,
                        depositRefundAccountId = if (hasAppliedDeposit && depositAction == OrderDepositCancelAction.REFUND_CASH) {
                            selectedAccountId
                        } else null,
                        onSuccess = onConfirmed
                    )
                },
                enabled = !hasAppliedDeposit || depositAction == OrderDepositCancelAction.CUSTOMER_CREDIT || !selectedAccountId.isNullOrBlank(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                ),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("void_sale_confirm_btn")
            ) {
                Text("تأكيد الإلغاء", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text("تراجع")
            }
        },
        modifier = Modifier.testTag("void_sale_dialog")
    )
}

@Composable
fun CreateSaleReturnDialog(
    sale: SaleEntity,
    items: List<SaleItemEntity>,
    viewModel: MainViewModel,
    currency: String,
    onDismiss: () -> Unit,
    onSuccess: () -> Unit
) {
    val accounts by viewModel.accounts.collectAsStateWithLifecycle()
    val activeCustomers by viewModel.activeCustomers.collectAsStateWithLifecycle()
    val allProducts by viewModel.products.collectAsStateWithLifecycle()
    val isReturnInProgress by viewModel.isReturnInProgress.collectAsStateWithLifecycle()
    val customer = remember(activeCustomers, sale.customerId) {
        activeCustomers.find { it.id == sale.customerId }
    }
    var selectedAccountId by remember { mutableStateOf(accounts.firstOrNull { it.isDefault }?.id ?: accounts.firstOrNull()?.id) }
    var autoDistributeRefund by remember { mutableStateOf(false) }
    var reason by remember { mutableStateOf("") }
    var refundMode by remember { mutableStateOf("AUTO") }

    var previouslyReturnedItems by remember { mutableStateOf<List<ReturnItemEntity>>(emptyList()) }
    var linkedOrder by remember { mutableStateOf<OrderEntity?>(null) }
    var originalPaymentBreakdown by remember { mutableStateOf<List<com.example.util.SalePaymentBreakdownItem>>(emptyList()) }
    val hasMultiAccountPayments = remember(originalPaymentBreakdown) {
        originalPaymentBreakdown.mapNotNull { it.accountId }.filter { it.isNotBlank() }.distinct().size > 1
    }
    LaunchedEffect(sale.id) {
        previouslyReturnedItems = viewModel.getReturnedItemsForSale(sale.id)
        linkedOrder = viewModel.getOrderBySaleId(sale.id)
        val breakdown = viewModel.getSalePaymentBreakdown(sale.id)
        originalPaymentBreakdown = breakdown
        if (breakdown.mapNotNull { it.accountId }.filter { it.isNotBlank() }.distinct().size > 1) {
            autoDistributeRefund = true
        }
    }

    val returnQuantities = remember {
        mutableStateMapOf<String, Double>().apply {
            items.forEach { this[it.id] = 0.0 }
        }
    }

    val selectedItemsToReturn by remember {
        derivedStateOf { items.filter { (returnQuantities[it.id] ?: 0.0) > 0.0 } }
    }
    val returnCalcResult by remember {
        derivedStateOf {
            runCatching {
                com.example.util.SaleReturnCalculator.calculate(
                    sale = sale,
                    saleItems = items,
                    priorReturnedItems = previouslyReturnedItems,
                    requestedLines = selectedItemsToReturn.map { item ->
                        com.example.util.ReturnLineInput(
                            saleItemId = item.id,
                            requestedQuantity = returnQuantities[item.id] ?: 0.0
                        )
                    },
                    linkedOrder = linkedOrder,
                    shippingPolicy = com.example.util.SaleReturnCalculator.DEFAULT_SHIPPING_POLICY
                )
            }.getOrNull()
        }
    }
    val previewRefundByItemId by remember {
        derivedStateOf {
            returnCalcResult?.lines?.associate { it.saleItemId to it.refundAmount }.orEmpty()
        }
    }
    val totalRefund by remember {
        derivedStateOf { returnCalcResult?.totalRefund ?: 0.0 }
    }
    val shippingAmount = remember(sale, items, linkedOrder) {
        com.example.util.SaleReturnCalculator.resolveShippingAmount(sale, items, linkedOrder)
    }
    val willCompleteFullReturn = returnCalcResult?.willCompleteFullReturn == true
    val shippingRefundedInThisReturn = returnCalcResult?.shippingRefundedInThisReturn ?: 0.0

    Dialog(onDismissRequest = { if (!isReturnInProgress) onDismiss() }) {
        Surface(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.85f)) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("عمل مرتجع للفاتورة #${com.example.util.InvoiceNumbering.format(sale.invoiceNumber)}", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold))
                        Text("حدد الكميات المراد إرجاعها للمخزون ورد قيمتها", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = { if (!isReturnInProgress) onDismiss() }, enabled = !isReturnInProgress) {
                        Icon(Icons.Default.Close, contentDescription = "إغلاق")
                    }
                }

                if (sale.remainingAmount > 0) {
                    Surface(
                        color = Color(0xFFFFF3E0),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Info, contentDescription = null, tint = Color(0xFFE65100), modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "الفاتورة عليها متبقي قدره ${String.format(Locale.US, "%.2f %s", sale.remainingAmount, currency)}. سيتم خصم المرتجع أولاً لتخفيض مديونية العميل بدون كسر رصيده أو سحب كاش غير مدفوع.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFFE65100)
                            )
                        }
                    }
                }

                if (shippingAmount > 0.001) {
                    Surface(
                        color = if (willCompleteFullReturn) Color(0xFFE8F5E9) else Color(0xFFE3F2FD),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp).testTag("sale_return_shipping_banner")
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Default.LocalShipping,
                                contentDescription = null,
                                tint = if (willCompleteFullReturn) Color(0xFF2E7D32) else Color(0xFF1565C0),
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            val shippingMessage = if (willCompleteFullReturn) {
                                "تكلفة الشحن بالفاتورة: ${String.format(Locale.US, "%.2f %s", shippingAmount, currency)} — مشمولة في الاسترجاع (إرجاع كامل الفاتورة)."
                            } else {
                                "تكلفة الشحن بالفاتورة: ${String.format(Locale.US, "%.2f %s", shippingAmount, currency)} — لا تُرد في المرتجع الجزئي وتُرد فقط عند إرجاع كل الأصناف."
                            }
                            Text(
                                text = shippingMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (willCompleteFullReturn) Color(0xFF1B5E20) else Color(0xFF0D47A1)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(items, key = { it.id }, contentType = { "sale_item" }) { item ->
                        val returnedSoFar = previouslyReturnedItems.filter {
                            it.saleItemId == item.id || (it.saleItemId.isBlank() && it.productId == item.productId)
                        }.sumOf { it.quantity }
                        val remainingToReturn = (item.quantity - returnedSoFar).coerceAtLeast(0.0)
                        val currentReturnQty = returnQuantities[item.id] ?: 0.0
                        val isSelected = currentReturnQty > 0.0
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = if (remainingToReturn <= 0.0) MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f)
                                else if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                            )
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    val matchedProd = allProducts.find { it.id == item.productId }
                                    val itemUnit = matchedProd?.unit ?: "قطعة"
                                    val allowItemDecimals = matchedProd?.allowDecimalQty ?: com.example.util.UnitPolicy.hasFractionalPart(item.quantity)
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(item.productName, fontWeight = FontWeight.Bold)
                                        if (remainingToReturn <= 0.0) {
                                            Text(
                                                text = "تم إرجاع كامل الكمية سابقاً (${com.example.util.UnitPolicy.formatQty(item.quantity)} من ${com.example.util.UnitPolicy.formatQty(item.quantity)})",
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = Color(0xFFD32F2F)
                                            )
                                        } else {
                                            Text(
                                                text = "الكمية بالفاتورة: ${com.example.util.UnitPolicy.formatQty(item.quantity)} • المتاح للإرجاع: ${com.example.util.UnitPolicy.formatQty(remainingToReturn)} • سعر الوحدة: ${item.unitPrice} $currency",
                                                fontSize = 11.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    if (remainingToReturn > 0.0) {
                                        UnifiedQuantityStepper(
                                            quantity = currentReturnQty,
                                            onQuantityChange = { newQ ->
                                                if (!isReturnInProgress) {
                                                    returnQuantities[item.id] = com.example.util.UnitPolicy.roundQty(newQ.coerceIn(0.0, remainingToReturn))
                                                }
                                            },
                                            unit = itemUnit,
                                            title = "كمية المرتجع: ${item.productName}",
                                            allowDecimals = allowItemDecimals,
                                            minQuantity = 0.0,
                                            maxStock = remainingToReturn,
                                            allowExceedStock = false,
                                            canDeleteWhenMin = false
                                        )
                                    }
                                }
                                if (currentReturnQty > 0.0) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    val lineRefundPreview = previewRefundByItemId[item.id] ?: com.example.util.calcLineGross(item.unitPrice, currentReturnQty)
                                    Text(
                                        text = "المبلغ المردود: %.2f %s".format(lineRefundPreview, currency),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    }

                    item {
                        Spacer(modifier = Modifier.height(6.dp))
                        OutlinedTextField(
                            value = reason,
                            onValueChange = { reason = it },
                            enabled = !isReturnInProgress,
                            label = { Text("سبب المرتجع أو ملاحظة (اختياري)") },
                            placeholder = { Text("مثال: عيب مصنعي أو استبدال") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                    }

                    if (accounts.isNotEmpty()) {
                        item {
                            Text("خزينة / حساب رد المبلغ النقدي:", style = MaterialTheme.typography.labelMedium)
                            Spacer(modifier = Modifier.height(4.dp))
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (hasMultiAccountPayments) {
                                    item(key = "auto_split_refund") {
                                        FilterChip(
                                            selected = autoDistributeRefund,
                                            onClick = { if (!isReturnInProgress) autoDistributeRefund = true },
                                            enabled = !isReturnInProgress,
                                            label = { Text("توزيع تلقائي على حسابات الدفع") },
                                            modifier = Modifier.testTag("sale_return_auto_distribute_chip")
                                        )
                                    }
                                }
                                items(accounts, key = { it.id }, contentType = { "account" }) { acc ->
                                    FilterChip(
                                        selected = !autoDistributeRefund && selectedAccountId == acc.id,
                                        onClick = {
                                            if (!isReturnInProgress) {
                                                autoDistributeRefund = false
                                                selectedAccountId = acc.id
                                            }
                                        },
                                        enabled = !isReturnInProgress,
                                        label = { Text(acc.name) }
                                    )
                                }
                            }
                        }
                    }

                    // Customer account and refund strategy selector
                    if (customer != null) {
                        item {
                            Spacer(modifier = Modifier.height(6.dp))
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text(
                                        text = "العميل: ${customer.name}",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    val balanceText = when {
                                        customer.balance > 0.001 -> "عليه مديونية حالية: %.2f %s".format(customer.balance, currency)
                                        customer.balance < -0.001 -> "له رصيد دائن حالي: %.2f %s".format(-customer.balance, currency)
                                        else -> "حسابه مسدد وخالص (0.00 %s)".format(currency)
                                    }
                                    val balanceColor = when {
                                        customer.balance > 0.001 -> Color.Red
                                        customer.balance < -0.001 -> Color(0xFF0288D1)
                                        else -> Color(0xFF2E7D32)
                                    }
                                    Text(
                                        text = "رصيد العميل الحالي في النظام: $balanceText",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = balanceColor
                                    )

                                    Spacer(modifier = Modifier.height(8.dp))
                                    Text("طريقة معالجة المرتجع:", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                    Spacer(modifier = Modifier.height(4.dp))

                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        FilterChip(
                                            selected = refundMode == "CASH",
                                            onClick = { if (!isReturnInProgress) refundMode = "CASH" },
                                            enabled = !isReturnInProgress,
                                            label = { Text("رد نقدي للعميل", fontSize = 11.sp) }
                                        )
                                        if (customer.balance > 0.001) {
                                            FilterChip(
                                                selected = refundMode == "DEBT_OFFSET",
                                                onClick = { if (!isReturnInProgress) refundMode = "DEBT_OFFSET" },
                                                enabled = !isReturnInProgress,
                                                label = { Text("خصم من المديونية", fontSize = 11.sp) }
                                            )
                                        }
                                        FilterChip(
                                            selected = refundMode == "CUSTOMER_CREDIT",
                                            onClick = { if (!isReturnInProgress) refundMode = "CUSTOMER_CREDIT" },
                                            enabled = !isReturnInProgress,
                                            label = { Text("رصيد دائن للعميل", fontSize = 11.sp) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                Divider()
                Spacer(modifier = Modifier.height(8.dp))

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (shippingAmount > 0.001) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(
                                text = if (shippingRefundedInThisReturn > 0.0) "الشحن المشمول في المرتجع:" else "الشحن (غير مسترد جزئياً):",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "%.2f %s".format(shippingRefundedInThisReturn, currency),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                color = if (shippingRefundedInThisReturn > 0.0) Color(0xFF2E7D32) else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().testTag("sale_return_expected_refund_row"),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("مبلغ الاسترجاع المتوقع:", fontWeight = FontWeight.Bold)
                        Text("%.2f %s".format(totalRefund, currency), fontWeight = FontWeight.Bold, color = Color(0xFFE65100))
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = onDismiss,
                        enabled = !isReturnInProgress,
                        modifier = Modifier.weight(1f)
                    ) { Text("إلغاء") }
                    Button(
                        onClick = {
                            if (isReturnInProgress) return@Button
                            val itemsToReturn = selectedItemsToReturn.map { item ->
                                val qty = returnQuantities[item.id] ?: 0.0
                                ReturnItemEntity(
                                    returnId = "",
                                    saleItemId = item.id,
                                    productId = item.productId,
                                    productName = item.productName,
                                    quantity = qty,
                                    unitPrice = item.unitPrice,
                                    subtotal = previewRefundByItemId[item.id] ?: com.example.util.calcLineGross(item.unitPrice, qty)
                                )
                            }
                            viewModel.returnSale(
                                saleId = sale.id,
                                itemsToReturn = itemsToReturn,
                                reason = reason.ifBlank { "طلب العميل" },
                                refundAccountId = if (autoDistributeRefund) null else selectedAccountId,
                                refundMode = refundMode,
                                autoDistributeRefund = autoDistributeRefund
                            ) {
                                onSuccess()
                            }
                        },
                        enabled = totalRefund > 0 && !isReturnInProgress,
                        modifier = Modifier.weight(1.5f).testTag("confirm_sale_return_button"),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE65100))
                    ) {
                        if (isReturnInProgress) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("جاري الحفظ...")
                        } else {
                            Text("تأكيد المرتجع")
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun RecentSaleCard(
    sale: SaleEntity,
    currency: String,
    onClick: () -> Unit,
    onPrintClick: (() -> Unit)? = null
) {
    val df = remember { SimpleDateFormat("hh:mm a - yyyy/MM/dd", Locale.getDefault()) }
    Card(
        modifier = Modifier.fillMaxWidth().clickable { onClick() },
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Row(
            modifier = Modifier.padding(14.dp).fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                val isVoided = sale.status == "VOIDED"
                val isPaid = sale.remainingAmount <= 0.001
                val isPartial = sale.paidAmount > 0 && sale.remainingAmount > 0.001
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("فاتورة #${com.example.util.InvoiceNumbering.format(sale.invoiceNumber)}", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.width(8.dp))
                    if (isVoided) {
                        StatusBadge(
                            text = "ملغاة",
                            color = Color.Gray
                        )
                    } else if (sale.status == "RETURNED") {
                        StatusBadge(
                            text = "مرتجع كلي",
                            color = Color(0xFFD32F2F)
                        )
                    } else if (sale.status == "PARTIALLY_RETURNED") {
                        StatusBadge(
                            text = "مرتجع جزئي",
                            color = Color(0xFFE65100)
                        )
                    } else {
                        StatusBadge(
                            text = if (isPaid) "مدفوعة" else if (isPartial) "مدفوع جزئي" else "آجل",
                            color = if (isPaid) Color(0xFF2E7D32) else if (isPartial) Color(0xFFED6C02) else Color(0xFFD32F2F)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text("العميل: ${sale.customerName} • ${sale.paymentMethod}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(df.format(Date(sale.createdAt)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = String.format(Locale.US, "%.2f %s", sale.finalAmount, currency),
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.titleMedium
                    )
                    if (sale.remainingAmount > 0.001) {
                        Text(
                            text = "متبقي: ${String.format(Locale.US, "%.2f", sale.remainingAmount)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.Red
                        )
                    }
                }
                if (onPrintClick != null) {
                    Spacer(modifier = Modifier.width(6.dp))
                    IconButton(
                        onClick = onPrintClick,
                        modifier = Modifier.testTag("history_print_sale_${sale.id}")
                    ) {
                        Icon(
                            Icons.Default.Print,
                            contentDescription = "طباعة الفاتورة",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
    }
}
