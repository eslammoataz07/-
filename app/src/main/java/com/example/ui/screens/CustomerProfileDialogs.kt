package com.example.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.data.model.CustomerEntity
import com.example.data.model.SaleEntity
import com.example.data.model.StoreSettingsEntity
import com.example.data.repository.CustomerPaymentReceipt
import com.example.ui.components.StatusBadge
import com.example.ui.components.dialogMaxWidth
import com.example.util.CustomerAccountUtils
import com.example.util.CustomerReceiptGenerator
import com.example.util.InvoiceNumbering
import com.example.util.PhoneNumberFormatter
import com.example.util.ShareHelper
import com.example.util.WhatsAppLauncher
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun CustomerPaymentReceiptDialog(
    receipt: CustomerPaymentReceipt,
    settings: StoreSettingsEntity,
    canVoid: Boolean = false,
    onDismiss: () -> Unit,
    onVoidRequested: (() -> Unit)? = null,
    onMessage: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val currency = settings.currencySymbol.ifBlank { "ج.م" }
    val dateStr = remember(receipt.date) {
        SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.US).format(Date(receipt.date))
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier
                .fillMaxWidth()
                .dialogMaxWidth()
                .testTag("customer_payment_receipt_dialog")
        ) {
            Column(
                modifier = Modifier
                    .padding(18.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            Icons.Default.ReceiptLong,
                            contentDescription = null,
                            tint = if (receipt.isVoided) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                        )
                        Column {
                            Text(
                                text = "إيصال استلام دفعة",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                            )
                            Text(
                                text = receipt.receiptNumber,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    if (receipt.isVoided) {
                        StatusBadge(text = "ملغي", color = MaterialTheme.colorScheme.error)
                    } else {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Default.Close, contentDescription = "إغلاق")
                        }
                    }
                }

                HorizontalDivider()

                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        ReceiptInfoRow("العميل", receipt.customerName)
                        if (receipt.customerPhone.isNotBlank()) ReceiptInfoRow("الهاتف", receipt.customerPhone)
                        ReceiptInfoRow("التاريخ", dateStr)
                        ReceiptInfoRow("الخزينة", receipt.accountName)
                        if (receipt.paymentMethod.isNotBlank() && receipt.paymentMethod != receipt.accountName) {
                            ReceiptInfoRow("طريقة الدفع", receipt.paymentMethod)
                        }
                        ReceiptInfoRow("المستلم", receipt.userName)
                        HorizontalDivider()
                        ReceiptInfoRow(
                            "المبلغ المستلم",
                            "%.2f %s".format(Locale.US, receipt.totalAmount, currency),
                            highlight = true
                        )
                        ReceiptInfoRow("الرصيد قبل الدفعة", "%.2f %s".format(Locale.US, receipt.balanceBefore, currency))
                        ReceiptInfoRow("الرصيد بعد الدفعة", "%.2f %s".format(Locale.US, receipt.balanceAfter, currency), highlight = true)
                    }
                }

                if (receipt.allocations.isNotEmpty()) {
                    Text("الفواتير المسددة:", style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold))
                    receipt.allocations.forEach { alloc ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "فاتورة #${InvoiceNumbering.format(alloc.invoiceNumber)}",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                text = "%.2f %s".format(Locale.US, alloc.amountApplied, currency),
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                color = Color(0xFF2E7D32)
                            )
                        }
                    }
                }

                if (receipt.excessCreditAmount > 0.005) {
                    Text(
                        text = "رصيد دائن زائد للعميل: %.2f %s".format(Locale.US, receipt.excessCreditAmount, currency),
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                        color = Color(0xFF0288D1)
                    )
                }

                if (receipt.notes.isNotBlank()) {
                    Text(
                        text = "ملاحظات: ${receipt.notes}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            val msg = CustomerReceiptGenerator.formatWhatsAppReceiptText(receipt, settings)
                            WhatsAppLauncher.openChat(
                                context = context,
                                rawPhone = receipt.customerPhone,
                                message = msg,
                                defaultCountryCode = settings.defaultCountryCode,
                                allowEmptyPhone = true,
                                onError = onMessage
                            )
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1B5E20)),
                        modifier = Modifier.weight(1f).testTag("receipt_whatsapp_btn")
                    ) {
                        Icon(Icons.Default.Chat, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("واتساب", fontSize = 12.sp)
                    }

                    OutlinedButton(
                        onClick = {
                            val file = CustomerReceiptGenerator.generatePaymentReceiptPdf(context, receipt, settings, thermal80mm = false)
                            if (file != null && file.exists() && file.length() > 0L) {
                                ShareHelper.shareFile(context, file, "application/pdf", "إيصال ${receipt.receiptNumber}")
                            } else {
                                onMessage("تعذر حفظ ملف PDF للإيصال — تم تسجيل الخطأ في سجل الأعطال")
                            }
                        },
                        modifier = Modifier.weight(1f).testTag("receipt_pdf_btn")
                    ) {
                        Icon(Icons.Default.PictureAsPdf, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("PDF", fontSize = 12.sp)
                    }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            val file = CustomerReceiptGenerator.generatePaymentReceiptPdf(context, receipt, settings, thermal80mm = true)
                            if (file != null && file.exists() && file.length() > 0L) {
                                ShareHelper.shareFile(context, file, "application/pdf", "إيصال حراري ${receipt.receiptNumber}")
                            } else {
                                onMessage("تعذر حفظ الإيصال الحراري — تم تسجيل الخطأ في سجل الأعطال")
                            }
                        },
                        modifier = Modifier.weight(1f).testTag("receipt_thermal_btn")
                    ) {
                        Icon(Icons.Default.Print, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("حراري 80mm", fontSize = 12.sp)
                    }

                    if (canVoid && !receipt.isVoided && onVoidRequested != null) {
                        OutlinedButton(
                            onClick = onVoidRequested,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                            modifier = Modifier.weight(1f).testTag("receipt_void_btn")
                        ) {
                            Icon(Icons.Default.Cancel, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("إلغاء الإيصال", fontSize = 12.sp)
                        }
                    } else {
                        OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                            Text("إغلاق")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReceiptInfoRow(label: String, value: String, highlight: Boolean = false) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            text = value,
            style = if (highlight) MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold) else MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
            color = if (highlight) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
fun VoidPaymentReasonDialog(
    receiptNumber: String,
    totalAmount: Double,
    currency: String,
    onDismiss: () -> Unit,
    onConfirm: (reason: String) -> Unit
) {
    var reason by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("void_payment_reason_dialog"),
        icon = { Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
        title = { Text("إلغاء إيصال التحصيل ($receiptNumber)", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "سيتم عكس مبلغ %.2f %s من الخزينة وإعادة فتح الفواتير المسددة وتسجيل قيد عكسي في كشف الحساب.".format(Locale.US, totalAmount, currency),
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedTextField(
                    value = reason,
                    onValueChange = { reason = it },
                    label = { Text("سبب الإلغاء (إجباري) *") },
                    singleLine = false,
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth().testTag("void_payment_reason_input")
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { if (reason.isNotBlank()) onConfirm(reason.trim()) },
                enabled = reason.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.testTag("void_payment_confirm_btn")
            ) {
                Text("تأكيد الإلغاء")
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text("تراجع") }
        }
    )
}

@Composable
fun DuplicateCustomersMergeDialog(
    customers: List<CustomerEntity>,
    defaultCountryCode: String,
    currency: String,
    preloadedGroups: List<com.example.util.DuplicateCustomerGroup>? = null,
    onDismiss: () -> Unit,
    onMerge: (sourceId: String, targetId: String, adminPin: String) -> Unit
) {
    val groups = remember(customers, defaultCountryCode, preloadedGroups) {
        preloadedGroups ?: CustomerAccountUtils.findDuplicateCustomerGroups(customers, defaultCountryCode)
    }
    var selectedTargetId by remember { mutableStateOf<String?>(null) }
    var selectedSourceId by remember { mutableStateOf<String?>(null) }
    var adminPin by remember { mutableStateOf("") }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier
                .fillMaxWidth()
                .dialogMaxWidth()
                .fillMaxHeight(0.82f)
                .testTag("duplicate_customers_merge_dialog")
        ) {
            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "دمج العملاء المكررين",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "إغلاق")
                    }
                }

                if (groups.isEmpty()) {
                    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Default.CheckCircle, contentDescription = null, tint = Color(0xFF2E7D32), modifier = Modifier.size(44.dp))
                            Text("لا يوجد عملاء مكررون بنفس رقم الهاتف", fontWeight = FontWeight.Bold)
                        }
                    }
                } else {
                    Text(
                        text = "اختر العميل الأساسي (الذي سيبقى) والعميل المكرر (الذي سيُدمج فيه ثم يُعطّل). تُنقل كل الفواتير والطلبات والقيود في معاملة واحدة.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(groups, key = { it.normalizedPhone }) { group ->
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = "الرقم المشترك: ${group.displayPhone} (${group.customers.size} حسابات)",
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    group.customers.forEach { c ->
                                        val isTarget = selectedTargetId == c.id
                                        val isSource = selectedSourceId == c.id
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(c.name, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                                Text(
                                                    text = "الرصيد: %.2f %s".format(Locale.US, c.balance, currency),
                                                    fontSize = 11.sp,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                FilterChip(
                                                    selected = isTarget,
                                                    onClick = {
                                                        selectedTargetId = c.id
                                                        if (selectedSourceId == c.id) selectedSourceId = null
                                                    },
                                                    label = { Text("أساسي", fontSize = 11.sp) }
                                                )
                                                FilterChip(
                                                    selected = isSource,
                                                    onClick = {
                                                        selectedSourceId = c.id
                                                        if (selectedTargetId == c.id) selectedTargetId = null
                                                    },
                                                    label = { Text("دمج", fontSize = 11.sp) }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (selectedTargetId != null && selectedSourceId != null) {
                        OutlinedTextField(
                            value = adminPin,
                            onValueChange = { adminPin = it },
                            label = { Text("رمز PIN للمدير العام للتأكيد *") },
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("merge_admin_pin_input")
                        )
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("إلغاء") }
                        Button(
                            onClick = {
                                val src = selectedSourceId
                                val dst = selectedTargetId
                                if (src != null && dst != null && adminPin.isNotBlank()) {
                                    onMerge(src, dst, adminPin)
                                }
                            },
                            enabled = selectedSourceId != null && selectedTargetId != null && adminPin.isNotBlank(),
                            modifier = Modifier.weight(1.5f).testTag("confirm_merge_customers_btn")
                        ) {
                            Text("تأكيد الدمج")
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun DebtAgingDialog(
    openSales: List<SaleEntity>,
    customersById: Map<String, CustomerEntity>,
    settings: StoreSettingsEntity,
    onDismiss: () -> Unit,
    onSendReminder: (CustomerEntity, SaleEntity, Int) -> Unit
) {
    val currency = settings.currencySymbol.ifBlank { "ج.م" }
    val aging = remember(openSales) { CustomerAccountUtils.computeDebtAging(openSales) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier
                .fillMaxWidth()
                .dialogMaxWidth()
                .fillMaxHeight(0.84f)
                .testTag("debt_aging_dialog")
        ) {
            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("تقرير أعمار الديون", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                        Text(
                            text = "إجمالي الفواتير المفتوحة: %.2f %s".format(Locale.US, aging.total, currency),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "إغلاق")
                    }
                }

                // 4 Aging Buckets
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AgingBucketCard("0-30 يوم", aging.bucket0To30, aging.count0To30, Color(0xFF2E7D32), Modifier.weight(1f))
                    AgingBucketCard("31-60 يوم", aging.bucket31To60, aging.count31To60, Color(0xFFF57C00), Modifier.weight(1f))
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AgingBucketCard("61-90 يوم", aging.bucket61To90, aging.count61To90, Color(0xFFE65100), Modifier.weight(1f))
                    AgingBucketCard("+90 يوم", aging.bucketOver90, aging.countOver90, Color(0xFFC62828), Modifier.weight(1f))
                }

                HorizontalDivider()

                if (aging.items.isEmpty()) {
                    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text("لا توجد فواتير آجلة مفتوحة", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(aging.items, key = { it.sale.id }) { item ->
                            val cust = item.sale.customerId?.let { customersById[it] }
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp).fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "${item.sale.customerName} • فاتورة #${InvoiceNumbering.format(item.sale.invoiceNumber)}",
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 13.sp
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                            Text(item.bucket.labelAr, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            if (item.isOverdue) {
                                                StatusBadge(text = "متأخر ${item.overdueDays} يوم", color = MaterialTheme.colorScheme.error)
                                            }
                                        }
                                    }
                                    Column(horizontalAlignment = Alignment.End) {
                                        Text(
                                            text = "%.2f %s".format(Locale.US, item.openAmount, currency),
                                            fontWeight = FontWeight.Bold,
                                            color = if (item.isOverdue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                                            fontSize = 13.sp
                                        )
                                        if (cust != null && cust.phone.isNotBlank()) {
                                            TextButton(
                                                onClick = { onSendReminder(cust, item.sale, item.overdueDays) },
                                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                                            ) {
                                                Icon(Icons.Default.Chat, contentDescription = null, modifier = Modifier.size(14.dp), tint = Color(0xFF1B5E20))
                                                Spacer(modifier = Modifier.width(4.dp))
                                                Text("تذكير", fontSize = 11.sp, color = Color(0xFF1B5E20))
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
private fun AgingBucketCard(
    title: String,
    amount: Double,
    count: Int,
    color: Color,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.cardColors(containerColor = color.copy(alpha = 0.1f))
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Text(title, style = MaterialTheme.typography.labelSmall, color = color, fontWeight = FontWeight.Bold)
            Text("%.2f".format(Locale.US, amount), style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold), color = color)
            Text("$count فاتورة", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
