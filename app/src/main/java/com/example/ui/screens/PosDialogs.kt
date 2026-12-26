package com.example.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.data.model.CustomerEntity
import com.example.ui.components.EmptyState
import com.example.ui.components.dialogMaxWidth
import com.example.util.DuplicateGuard
import com.example.util.pos.HeldSaleSummary
import java.util.Locale

private fun formatHeldRelativeTime(createdAt: Long, nowMs: Long): String {
    val diffMs = (nowMs - createdAt).coerceAtLeast(0L)
    val minutes = diffMs / 60_000L
    return when {
        minutes < 1L -> "الآن"
        minutes < 60L -> "منذ $minutes د"
        minutes < 1440L -> "منذ ${minutes / 60L} س"
        else -> "منذ ${minutes / 1440L} يوم"
    }
}

@Composable
fun HeldSalesDialog(
    heldSales: List<HeldSaleSummary>,
    currency: String,
    nowMs: Long = System.currentTimeMillis(),
    onResume: (String) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var pendingDeleteId by remember { mutableStateOf<String?>(null) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier
                .fillMaxWidth()
                .dialogMaxWidth(620.dp)
                .fillMaxHeight(0.85f)
                .testTag("held_sales_dialog")
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "الفواتير المعلّقة (${heldSales.size})",
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "تُحفظ محلياً على هذا الجهاز لمدة 7 أيام (بحد أقصى 20 فاتورة)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "إغلاق")
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                if (heldSales.isEmpty()) {
                    Box(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        EmptyState(
                            icon = Icons.Default.PauseCircleOutline,
                            title = "لا توجد فواتير معلّقة",
                            message = "يمكنك تعليق أي سلة بيع نشطة بالضغط على زر «تعليق» للرجوع إليها لاحقاً"
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(heldSales, key = { it.id }, contentType = { "held_sale" }) { summary ->
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("held_sale_card_${summary.id}"),
                                shape = RoundedCornerShape(12.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                                )
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = summary.label,
                                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                            modifier = Modifier.weight(1f)
                                        )
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = MaterialTheme.colorScheme.primaryContainer
                                        ) {
                                            Text(
                                                text = formatHeldRelativeTime(summary.createdAt, nowMs),
                                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                            )
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(6.dp))

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "الأصناف: ${summary.itemCount} • العميل: ${summary.customerName.ifBlank { "عميل نقدي" }}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Text(
                                            text = String.format(Locale.US, "%.2f %s", summary.approximateTotal, currency),
                                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }

                                    Text(
                                        text = "بواسطة: ${summary.createdByName}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )

                                    Spacer(modifier = Modifier.height(8.dp))

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Button(
                                            onClick = { onResume(summary.id) },
                                            modifier = Modifier
                                                .weight(1.6f)
                                                .testTag("held_resume_${summary.id}"),
                                            shape = RoundedCornerShape(10.dp)
                                        ) {
                                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text("استرجاع", fontWeight = FontWeight.Bold)
                                        }
                                        OutlinedButton(
                                            onClick = { pendingDeleteId = summary.id },
                                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                                            modifier = Modifier
                                                .weight(1f)
                                                .testTag("held_delete_${summary.id}"),
                                            shape = RoundedCornerShape(10.dp)
                                        ) {
                                            Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text("حذف")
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

    pendingDeleteId?.let { idToDelete ->
        AlertDialog(
            onDismissRequest = { pendingDeleteId = null },
            title = { Text("حذف الفاتورة المعلّقة", fontWeight = FontWeight.Bold) },
            text = { Text("هل أنت متأكد من حذف هذه الفاتورة المعلّقة نهائياً؟") },
            confirmButton = {
                Button(
                    onClick = {
                        pendingDeleteId = null
                        onDelete(idToDelete)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("confirm_delete_held_$idToDelete")
                ) {
                    Text("تأكيد الحذف")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteId = null }) {
                    Text("إلغاء")
                }
            }
        )
    }
}

@Composable
fun CustomerPickerDialog(
    customers: List<CustomerEntity>,
    forDeferredPayment: Boolean = false,
    canManageCustomers: Boolean = true,
    isCustomerSaving: Boolean = false,
    onSelect: (CustomerEntity?) -> Unit,
    onAddNewCustomer: ((CustomerEntity) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    var showAddDialog by remember { mutableStateOf(false) }

    val filtered = remember(customers, query, forDeferredPayment) {
        val activeCustomers = customers.filter { it.isActive && (!forDeferredPayment || !isCashCustomer(it)) }
        if (query.isBlank()) activeCustomers else activeCustomers.filter { it.name.contains(query, ignoreCase = true) || it.phone.contains(query) }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.82f)) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (forDeferredPayment) "تحديد عميل للدفع الآجل" else "اختيار العميل",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        if (forDeferredPayment) {
                            Text(
                                text = "يُشترط تسجيل عميل لربط المديونية بحسابه",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    if (onAddNewCustomer != null) {
                        Button(
                            onClick = { showAddDialog = true },
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.testTag("add_new_customer_btn")
                        ) {
                            Icon(Icons.Default.PersonAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("+ إضافة عميل جديد", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("ابحث بالاسم أو الهاتف...") },
                    modifier = Modifier.fillMaxWidth().testTag("customer_search_input"),
                    singleLine = true
                )

                Spacer(modifier = Modifier.height(8.dp))

                // Default Cash Customer (Only when NOT forDeferredPayment)
                if (!forDeferredPayment) {
                    Card(
                        modifier = Modifier.fillMaxWidth().clickable { onSelect(null) },
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f))
                    ) {
                        Text(
                            text = "عميل نقدي (افتراضي)",
                            modifier = Modifier.padding(12.dp),
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }

                if (filtered.isEmpty()) {
                    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(16.dp)) {
                            Icon(
                                if (forDeferredPayment) Icons.Default.Lock else Icons.Default.PersonSearch,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(40.dp)
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = if (forDeferredPayment) "لا يوجد عملاء مسجلون حالياً. يجب تسجيل عميل جديد أولاً لتسجيل المديونية في حسابه." else "لا توجد نتائج مطابقة",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 12.sp,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center
                            )
                            if (onAddNewCustomer != null) {
                                Spacer(modifier = Modifier.height(12.dp))
                                Button(onClick = { showAddDialog = true }) {
                                    Icon(Icons.Default.PersonAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("+ تسجيل عميل جديد الآن")
                                }
                            }
                        }
                    }
                } else {
                    LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(filtered, key = { it.id }, contentType = { "customer" }) { c ->
                            Card(
                                modifier = Modifier.fillMaxWidth().clickable { onSelect(c) },
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp).fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(c.name, fontWeight = FontWeight.Bold)
                                            if (com.example.data.model.CustomerPricing.isMerchant(c)) {
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Surface(
                                                    shape = RoundedCornerShape(6.dp),
                                                    color = Color(0xFFE3F2FD),
                                                    modifier = Modifier.testTag("picker_merchant_badge_${c.id}")
                                                ) {
                                                    Text(
                                                        text = "تاجر",
                                                        color = Color(0xFF1565C0),
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                    )
                                                }
                                            }
                                            if (c.isUnreliable) {
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Surface(
                                                    shape = RoundedCornerShape(6.dp),
                                                    color = Color(0xFFFFEBEE),
                                                    modifier = Modifier.testTag("picker_unreliable_badge_${c.id}")
                                                ) {
                                                    Text(
                                                        text = "⚠️ غير ملتزم",
                                                        color = Color(0xFFC62828),
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                    )
                                                }
                                            }
                                        }
                                        Text(c.phone.ifBlank { "بدون هاتف" }, style = MaterialTheme.typography.bodySmall)
                                    }
                                    if (c.balance > 0) {
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = Color(0xFFFFEBEE)
                                        ) {
                                            Text(
                                                text = "مديونية سابقة: %.2f".format(c.balance),
                                                color = Color(0xFFD32F2F),
                                                style = MaterialTheme.typography.bodySmall,
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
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

    if (showAddDialog && onAddNewCustomer != null) {
        QuickAddCustomerDialog(
            existingCustomers = customers,
            canManageCustomers = canManageCustomers,
            isSaving = isCustomerSaving,
            onDismiss = { showAddDialog = false },
            onSaveAndSelect = { newCust ->
                showAddDialog = false
                onAddNewCustomer(newCust)
            }
        )
    }
}

@Composable
fun QuickAddCustomerDialog(
    existingCustomers: List<CustomerEntity>,
    canManageCustomers: Boolean = true,
    isSaving: Boolean = false,
    onDismiss: () -> Unit,
    onSaveAndSelect: (CustomerEntity) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    var initialBalance by remember { mutableStateOf("0") }
    var creditLimit by remember { mutableStateOf("5000") }
    var customerType by remember { mutableStateOf(com.example.data.model.CustomerType.RETAIL.name) }

    var duplicateCustomer by remember { mutableStateOf<CustomerEntity?>(null) }
    var showDuplicateAlert by remember { mutableStateOf(false) }

    val parsedInitialBalance = if (initialBalance.isBlank()) {
        0.0
    } else {
        com.example.util.UnitPolicy.parseSignedAmountOrNull(initialBalance)
    }
    val initialBalanceError = if (initialBalance.isNotBlank() && parsedInitialBalance == null) {
        "صيغة الرصيد غير صالحة"
    } else null

    val parsedCreditLimit = if (creditLimit.isBlank()) {
        0.0
    } else {
        com.example.util.UnitPolicy.parseNonNegativeAmountOrNull(creditLimit)
    }
    val creditLimitError = if (creditLimit.isNotBlank() && parsedCreditLimit == null) {
        "صيغة الحد الائتماني غير صالحة"
    } else null
    val hasNumericError = initialBalanceError != null || creditLimitError != null

    fun proceedSave(forceNew: Boolean = false) {
        if (isSaving || hasNumericError) return
        val finalBalance = parsedInitialBalance ?: return
        val finalCreditLimit = parsedCreditLimit ?: return
        val trimmedPhone = phone.trim()
        if (!forceNew && trimmedPhone.isNotBlank()) {
            val targetNorm = com.example.util.PhoneNumberFormatter.normalizeForMatching(trimmedPhone)
            val duplicate = existingCustomers.find { c ->
                val cNorm = c.phoneNormalized.ifBlank {
                    com.example.util.PhoneNumberFormatter.normalizeForMatching(c.phone, c.whatsapp)
                }
                cNorm.isNotEmpty() && cNorm == targetNorm
            }
            if (duplicate != null) {
                duplicateCustomer = duplicate
                showDuplicateAlert = true
                return
            }
        }
        val effectiveType = if (canManageCustomers) customerType else com.example.data.model.CustomerType.RETAIL.name
        val newCustomer = CustomerEntity(
            name = name.trim(),
            phone = trimmedPhone,
            whatsapp = trimmedPhone,
            address = address.trim(),
            notes = notes.trim(),
            balance = finalBalance,
            creditLimit = finalCreditLimit,
            customerType = effectiveType,
            defaultPriceTier = com.example.data.model.CustomerType.defaultPriceTierFor(effectiveType).name,
            isActive = true
        )
        onSaveAndSelect(newCustomer)
    }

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
                    Text(
                        text = "إضافة عميل جديد",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "إلغاء")
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item {
                        OutlinedTextField(
                            value = name,
                            onValueChange = { name = it },
                            label = { Text("اسم العميل *") },
                            modifier = Modifier.fillMaxWidth().testTag("quick_customer_name_input"),
                            singleLine = true
                        )
                    }

                    item {
                        OutlinedTextField(
                            value = phone,
                            onValueChange = { phone = it },
                            label = { Text("رقم الهاتف / واتساب *") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                            modifier = Modifier.fillMaxWidth().testTag("quick_customer_phone_input"),
                            singleLine = true
                        )
                    }

                    item {
                        OutlinedTextField(
                            value = address,
                            onValueChange = { address = it },
                            label = { Text("العنوان") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                    }

                    item {
                        OutlinedTextField(
                            value = notes,
                            onValueChange = { notes = it },
                            label = { Text("ملاحظات") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                    }

                    item {
                        Text("نوع العميل", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            com.example.data.model.CustomerType.entries.forEach { type ->
                                FilterChip(
                                    selected = customerType == type.name,
                                    enabled = canManageCustomers,
                                    onClick = { customerType = type.name },
                                    label = { Text(type.labelAr) },
                                    modifier = Modifier.testTag("quick_customer_type_${type.name}")
                                )
                            }
                        }
                    }

                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = initialBalance,
                                onValueChange = { initialBalance = it },
                                label = { Text("رصيد افتتاحي (عليه)") },
                                isError = initialBalanceError != null,
                                supportingText = initialBalanceError?.let { err -> { Text(err) } },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f).testTag("quick_customer_initial_balance_input"),
                                singleLine = true
                            )
                            OutlinedTextField(
                                value = creditLimit,
                                onValueChange = { creditLimit = it },
                                label = { Text("حد الائتمان") },
                                placeholder = { Text("0 (بدون حد)") },
                                isError = creditLimitError != null,
                                supportingText = {
                                    Text(creditLimitError ?: "اتركها فارغة أو 0 = بدون حد ائتماني")
                                },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f).testTag("quick_customer_credit_limit_input"),
                                singleLine = true
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                        Text("إلغاء")
                    }
                    Button(
                        onClick = { proceedSave(false) },
                        enabled = name.isNotBlank() && !hasNumericError && !isSaving,
                        modifier = Modifier.weight(1.5f).testTag("save_quick_customer_btn")
                    ) {
                        if (isSaving) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("جاري الحفظ...", fontWeight = FontWeight.Bold)
                        } else {
                            Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("حفظ واختيار العميل", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }

    val dupCust = duplicateCustomer
    if (showDuplicateAlert && dupCust != null) {
        AlertDialog(
            onDismissRequest = { showDuplicateAlert = false },
            title = { Text("العميل مسجل من قبل", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "رقم الهاتف ($phone) مسجل مسبقاً للعميل «${dupCust.name}».\n\nلا يمكن تسجيل عميلين بنفس رقم الموبايل. هل تريد اختيار هذا العميل المسجل بالفعل؟"
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDuplicateAlert = false
                        onSaveAndSelect(dupCust)
                    }
                ) {
                    Text("اختيار العميل السابق (${dupCust.name})")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showDuplicateAlert = false
                    }
                ) {
                    Text("إلغاء")
                }
            }
        )
    }
}
