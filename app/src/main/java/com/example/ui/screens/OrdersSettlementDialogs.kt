package com.example.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.data.model.AccountEntity
import com.example.data.model.AccountType
import com.example.data.model.OrderDepositCancelAction
import com.example.data.model.OrderEntity
import com.example.data.model.OrderStatus
import com.example.ui.components.dialogMaxWidth
import com.example.util.InvoiceNumbering
import com.example.util.UnitPolicy
import com.example.util.round2
import java.util.Locale

internal fun orderAccountTypeShortLabel(type: String): String = when (type) {
    AccountType.CASH_DRAWER.name -> "نقدي"
    AccountType.WALLET.name -> "محفظة"
    AccountType.BANK.name -> "بنك"
    AccountType.SHIPPING_COMPANY.name -> "شركة شحن"
    else -> "أخرى"
}

internal fun orderPaymentStatusLabel(status: String): String = when (status) {
    "PAID" -> "مدفوع"
    "PARTIAL" -> "مدفوع جزئياً"
    "REFUNDED" -> "مُرتد"
    "CREDITED" -> "رصيد للعميل"
    else -> "غير مدفوع"
}

internal fun orderStatusArabicLabel(status: String): String = when (status) {
    OrderStatus.NEW.name -> "جديد"
    OrderStatus.PREPARING.name -> "قيد التجهيز"
    OrderStatus.SHIPPED.name -> "تم الشحن"
    OrderStatus.DELIVERED.name -> "تم التسليم"
    OrderStatus.CANCELLED.name -> "ملغي"
    OrderStatus.RETURNED.name -> "مرتجع"
    else -> status
}

internal fun orderDepositStatusLabel(order: OrderEntity): String? {
    if (order.depositAmount <= 0.005) return null
    return when (order.depositResolution) {
        "APPLIED" -> "خُصم عند التسليم"
        "REFUNDED" -> "تم رده نقداً"
        "CREDITED" -> "تحوّل رصيد للعميل"
        else -> if (!order.depositTxId.isNullOrBlank()) "مستلم بالخزينة" else "مسجل"
    }
}

internal fun orderHasUnresolvedDeposit(order: OrderEntity): Boolean {
    return round2(order.depositAmount) > 0.0 &&
        !order.depositTxId.isNullOrBlank() &&
        order.depositResolution.isBlank()
}

@Composable
fun OrderDeliverDialog(
    order: OrderEntity,
    accounts: List<AccountEntity>,
    currency: String,
    onDismiss: () -> Unit,
    onConfirm: (deliveryAccountId: String?, actualShippingCost: Double?, shippingExpenseAccountId: String?) -> Unit
) {
    val defaultAccountId = remember(accounts) {
        accounts.firstOrNull { it.isDefault }?.id ?: accounts.firstOrNull()?.id
    }
    var selectedDeliveryAccountId by remember(order.id, accounts) { mutableStateOf(defaultAccountId) }
    var actualShippingInput by remember(order.id) { mutableStateOf("") }
    var selectedShippingAccountId by remember(order.id, accounts) { mutableStateOf(defaultAccountId) }

    val normalizedMethod = order.paymentMethod.trim()
    val isCredit = (normalizedMethod == "آجل" || normalizedMethod.equals("CREDIT", ignoreCase = true)) &&
        order.paymentStatus != "PAID"
    val roundedFinal = round2(order.finalAmount)
    val hasRecordedDeposit = orderHasUnresolvedDeposit(order)
    val appliedDeposit = if (hasRecordedDeposit) round2(order.depositAmount).coerceAtMost(roundedFinal) else 0.0
    val remainingAfterDeposit = round2((roundedFinal - appliedDeposit).coerceAtLeast(0.0))
    val needsCollectionAccount = !isCredit && remainingAfterDeposit > 0.005

    val parsedActualShipping: Double? = if (actualShippingInput.isBlank()) {
        null
    } else {
        UnitPolicy.parseStrictPaymentAmountOrNull(actualShippingInput)
    }
    val shippingError: String? = when {
        actualShippingInput.isNotBlank() && parsedActualShipping == null ->
            "صيغة تكلفة الشحن غير صالحة (بدون فواصل آلاف مثل 1,000)"
        parsedActualShipping != null && parsedActualShipping < 0.0 ->
            "تكلفة الشحن لا يمكن أن تكون سالبة"
        else -> null
    }
    val needsShippingAccount = parsedActualShipping != null && parsedActualShipping > 0.0
    val hasShippingCompanyAccount = remember(accounts) {
        accounts.any { it.type == AccountType.SHIPPING_COMPANY.name }
    }

    val accountError: String? = when {
        needsCollectionAccount && selectedDeliveryAccountId.isNullOrBlank() ->
            "يرجى اختيار الحساب الذي استلم قيمة الطلب"
        needsShippingAccount && (selectedShippingAccountId ?: selectedDeliveryAccountId).isNullOrBlank() ->
            "يرجى اختيار الحساب الذي دُفعت منه تكلفة الشحن الفعلية"
        else -> null
    }

    val canConfirm = shippingError == null && accountError == null

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier
                .fillMaxWidth()
                .dialogMaxWidth()
                .testTag("order_deliver_dialog")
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
                    Text(
                        text = "تسليم الطلب #${InvoiceNumbering.format(order.orderNumber)}",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "إغلاق")
                    }
                }

                // Financial summary card
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("إجمالي الطلب:", style = MaterialTheme.typography.bodySmall)
                            Text(String.format(Locale.US, "%.2f %s", roundedFinal, currency), fontWeight = FontWeight.SemiBold)
                        }
                        if (hasRecordedDeposit) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("عربون مستلم مسبقاً:", style = MaterialTheme.typography.bodySmall, color = Color(0xFF2E7D32))
                                Text(
                                    text = String.format(Locale.US, "-%.2f %s", appliedDeposit, currency),
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFF2E7D32),
                                    modifier = Modifier.testTag("order_deliver_deposit_amount")
                                )
                            }
                        }
                        HorizontalDivider()
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(
                                text = if (isCredit) "سيُسجَّل كمديونية على العميل:" else "المطلوب تحصيله الآن:",
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                text = String.format(Locale.US, "%.2f %s", remainingAfterDeposit, currency),
                                fontWeight = FontWeight.Bold,
                                color = if (isCredit) Color(0xFFE65100) else MaterialTheme.colorScheme.primary,
                                modifier = Modifier.testTag("order_deliver_remaining_amount")
                            )
                        }
                    }
                }

                if (needsCollectionAccount) {
                    Text(
                        text = "الحساب المستلم للمبلغ:",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold
                    )
                    if (accounts.isEmpty()) {
                        Text(
                            text = "لا توجد حسابات خزينة مسجلة. يرجى إضافة حساب أولاً.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    } else {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(accounts, key = { it.id }) { acc ->
                                FilterChip(
                                    selected = selectedDeliveryAccountId == acc.id,
                                    onClick = {
                                        selectedDeliveryAccountId = acc.id
                                        if (selectedShippingAccountId == null) {
                                            selectedShippingAccountId = acc.id
                                        }
                                    },
                                    label = { Text("${acc.name} (${orderAccountTypeShortLabel(acc.type)})", fontSize = 11.sp) },
                                    modifier = Modifier.testTag("order_deliver_account_${acc.id}")
                                )
                            }
                        }
                        if (!hasShippingCompanyAccount) {
                            Text(
                                text = "ملاحظة: يمكنك إضافة حساب بنوع «شركة شحن» من شاشة الحسابات لتتبع المبالغ مع شركة الشحن.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else if (hasRecordedDeposit && remainingAfterDeposit <= 0.005) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = Color(0xFFE8F5E9),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "الطلب مدفوع بالكامل عبر العربون ولن يُحصَّل أي مبلغ إضافي عند التسليم.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF1B5E20),
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                // Optional actual shipping cost expense
                OutlinedTextField(
                    value = actualShippingInput,
                    onValueChange = { actualShippingInput = it },
                    label = { Text("تكلفة الشحن الفعلية ($currency) — اختياري") },
                    supportingText = {
                        Text(
                            text = shippingError ?: "تُسجَّل كمصروف «شحن طلبات» مربوط بهذا الطلب لحساب صافي الربح.",
                            color = if (shippingError != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    isError = shippingError != null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("order_delivery_actual_shipping_input")
                )

                if (needsShippingAccount && accounts.isNotEmpty()) {
                    Text(
                        text = "حساب سداد تكلفة الشحن الفعلية:",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(accounts, key = { "ship_${it.id}" }) { acc ->
                            FilterChip(
                                selected = (selectedShippingAccountId ?: selectedDeliveryAccountId) == acc.id,
                                onClick = { selectedShippingAccountId = acc.id },
                                label = { Text("${acc.name} (${orderAccountTypeShortLabel(acc.type)})", fontSize = 11.sp) },
                                modifier = Modifier.testTag("order_shipping_expense_account_${acc.id}")
                            )
                        }
                    }
                }

                if (accountError != null) {
                    Text(
                        text = accountError,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Bold
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                        Text("إلغاء")
                    }
                    Button(
                        onClick = {
                            if (!canConfirm) return@Button
                            onConfirm(
                                if (needsCollectionAccount) selectedDeliveryAccountId else null,
                                parsedActualShipping?.takeIf { it > 0.0 },
                                if (needsShippingAccount) (selectedShippingAccountId ?: selectedDeliveryAccountId) else null
                            )
                        },
                        enabled = canConfirm,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32)),
                        modifier = Modifier
                            .weight(1.4f)
                            .testTag("confirm_order_deliver_button")
                    ) {
                        Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("تأكيد التسليم", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
fun CancelOrderWithDepositDialog(
    order: OrderEntity,
    accounts: List<AccountEntity>,
    currency: String,
    onDismiss: () -> Unit,
    onConfirm: (action: OrderDepositCancelAction, refundAccountId: String?) -> Unit
) {
    val canKeepAsCredit = !order.customerId.isNullOrBlank()
    var selectedAction by remember(order.id) {
        mutableStateOf(OrderDepositCancelAction.REFUND_CASH)
    }
    var selectedRefundAccountId by remember(order.id, accounts) {
        mutableStateOf(
            order.depositAccountId?.takeIf { id -> accounts.any { it.id == id } }
                ?: accounts.firstOrNull { it.isDefault }?.id
                ?: accounts.firstOrNull()?.id
        )
    }
    val roundedDeposit = round2(order.depositAmount)
    val canConfirm = when (selectedAction) {
        OrderDepositCancelAction.REFUND_CASH -> !selectedRefundAccountId.isNullOrBlank()
        OrderDepositCancelAction.CUSTOMER_CREDIT -> canKeepAsCredit
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier
                .fillMaxWidth()
                .dialogMaxWidth()
                .testTag("cancel_order_deposit_dialog")
        ) {
            Column(
                modifier = Modifier
                    .padding(18.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                    Text(
                        text = "إلغاء الطلب #${InvoiceNumbering.format(order.orderNumber)}",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                }

                Text(
                    text = "هذا الطلب يحتوي على عربون مستلم بقيمة ${String.format(Locale.US, "%.2f %s", roundedDeposit, currency)}. كيف تريد تسوية العربون؟",
                    style = MaterialTheme.typography.bodySmall
                )

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = selectedAction == OrderDepositCancelAction.REFUND_CASH,
                        onClick = { selectedAction = OrderDepositCancelAction.REFUND_CASH },
                        label = { Text("رد نقدي للعميل", fontSize = 11.sp) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("cancel_deposit_refund_cash_chip")
                    )
                    FilterChip(
                        selected = selectedAction == OrderDepositCancelAction.CUSTOMER_CREDIT,
                        onClick = { if (canKeepAsCredit) selectedAction = OrderDepositCancelAction.CUSTOMER_CREDIT },
                        enabled = canKeepAsCredit,
                        label = { Text("رصيد للعميل", fontSize = 11.sp) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("cancel_deposit_customer_credit_chip")
                    )
                }

                if (!canKeepAsCredit) {
                    Text(
                        text = "تحويل العربون لرصيد عميل يتطلب ارتباط الطلب بعميل مسجل.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (selectedAction == OrderDepositCancelAction.REFUND_CASH) {
                    Text("الحساب الذي سيُرد منه العربون:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    if (accounts.isEmpty()) {
                        Text(
                            text = "لا توجد حسابات خزينة متاحة لرد العربون.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    } else {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(accounts, key = { "ref_${it.id}" }) { acc ->
                                FilterChip(
                                    selected = selectedRefundAccountId == acc.id,
                                    onClick = { selectedRefundAccountId = acc.id },
                                    label = { Text("${acc.name} (${orderAccountTypeShortLabel(acc.type)})", fontSize = 11.sp) },
                                    modifier = Modifier.testTag("cancel_deposit_refund_account_${acc.id}")
                                )
                            }
                        }
                    }
                } else {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = Color(0xFFE8F5E9),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "سيبقى المبلغ في الخزينة ويُسجَّل كرصيد دائن لصالح العميل «${order.customerName}».",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF1B5E20),
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                        Text("تراجع")
                    }
                    Button(
                        onClick = {
                            if (!canConfirm) return@Button
                            onConfirm(
                                selectedAction,
                                if (selectedAction == OrderDepositCancelAction.REFUND_CASH) selectedRefundAccountId else null
                            )
                        },
                        enabled = canConfirm,
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier
                            .weight(1.4f)
                            .testTag("confirm_cancel_order_deposit_button")
                    ) {
                        Text("تأكيد الإلغاء والتسوية", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
fun ShippedOrderCancelOrReturnDialog(
    order: OrderEntity,
    accounts: List<AccountEntity>,
    currency: String,
    onDismiss: () -> Unit,
    onConfirm: (
        targetStatus: OrderStatus,
        depositAction: OrderDepositCancelAction?,
        refundAccountId: String?,
        returnShippingCost: Double?,
        returnShippingAccountId: String?
    ) -> Unit
) {
    val hasDeposit = orderHasUnresolvedDeposit(order)
    val canKeepAsCredit = !order.customerId.isNullOrBlank()
    val defaultAccountId = remember(accounts) {
        accounts.firstOrNull { it.isDefault }?.id ?: accounts.firstOrNull()?.id
    }

    var targetStatus by remember(order.id) { mutableStateOf(OrderStatus.RETURNED) }
    var selectedDepositAction by remember(order.id) { mutableStateOf(OrderDepositCancelAction.REFUND_CASH) }
    var selectedRefundAccountId by remember(order.id, accounts) {
        mutableStateOf(
            order.depositAccountId?.takeIf { id -> accounts.any { it.id == id } } ?: defaultAccountId
        )
    }
    var returnShippingInput by remember(order.id) { mutableStateOf("") }
    var selectedShippingAccountId by remember(order.id, accounts) { mutableStateOf(defaultAccountId) }

    val parsedReturnShipping: Double? = if (returnShippingInput.isBlank()) {
        null
    } else {
        UnitPolicy.parseStrictPaymentAmountOrNull(returnShippingInput)
    }
    val shippingError: String? = when {
        targetStatus != OrderStatus.RETURNED -> null
        returnShippingInput.isNotBlank() && parsedReturnShipping == null ->
            "صيغة تكلفة الشحن غير صالحة (بدون فواصل آلاف مثل 1,000)"
        parsedReturnShipping != null && parsedReturnShipping < 0.0 ->
            "تكلفة الشحن لا يمكن أن تكون سالبة"
        else -> null
    }
    val needsShippingAccount = targetStatus == OrderStatus.RETURNED &&
        parsedReturnShipping != null && parsedReturnShipping > 0.0

    val roundedDeposit = round2(order.depositAmount)
    val depositValid = !hasDeposit || when (selectedDepositAction) {
        OrderDepositCancelAction.REFUND_CASH -> !selectedRefundAccountId.isNullOrBlank()
        OrderDepositCancelAction.CUSTOMER_CREDIT -> canKeepAsCredit
    }
    val shippingAccountValid = !needsShippingAccount || accounts.isEmpty() || !selectedShippingAccountId.isNullOrBlank()
    val canConfirm = shippingError == null && depositValid && shippingAccountValid

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier
                .fillMaxWidth()
                .dialogMaxWidth()
                .testTag("shipped_cancel_or_return_dialog")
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
                            imageVector = if (targetStatus == OrderStatus.RETURNED) Icons.Default.AssignmentReturn else Icons.Default.Warning,
                            contentDescription = null,
                            tint = if (targetStatus == OrderStatus.RETURNED) Color(0xFFD84315) else MaterialTheme.colorScheme.error
                        )
                        Text(
                            text = "إلغاء / مرتجع الطلب #${InvoiceNumbering.format(order.orderNumber)}",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "إغلاق")
                    }
                }

                // Mode selector: Cancelled vs Returned from Shipping
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = targetStatus == OrderStatus.RETURNED,
                        onClick = { targetStatus = OrderStatus.RETURNED },
                        label = { Text("مرتجع من الشحن", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("cancel_mode_returned_chip")
                    )
                    FilterChip(
                        selected = targetStatus == OrderStatus.CANCELLED,
                        onClick = { targetStatus = OrderStatus.CANCELLED },
                        label = { Text("إلغاء الطلب (ملغي)", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("cancel_mode_cancelled_chip")
                    )
                }

                if (targetStatus == OrderStatus.RETURNED) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = Color(0xFFFBE9E7),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "سيتم تسجيل الطلب بحالة «مرتجع» وتحرير المخزون المحجوز تلقائياً دون تسجيل حركة مخزون وهمية. متاح قبل إصدار الفاتورة فقط.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFBF360C),
                            modifier = Modifier.padding(10.dp)
                        )
                    }

                    OutlinedTextField(
                        value = returnShippingInput,
                        onValueChange = { returnShippingInput = it },
                        label = { Text("تكلفة الشحن المدفوعة ($currency) — اختياري") },
                        supportingText = {
                            Text(
                                text = shippingError ?: "تُسجَّل كمصروف «شحن طلبات مرتجعة» مرة واحدة مربوطة بهذا الطلب.",
                                color = if (shippingError != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        },
                        isError = shippingError != null,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("order_return_shipping_cost_input")
                    )

                    if (needsShippingAccount) {
                        Text(
                            text = "الحساب الذي دُفعت منه تكلفة الشحن (اختياري):",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold
                        )
                        if (accounts.isEmpty()) {
                            Text(
                                text = "لا توجد حسابات خزينة متاحة لتسجيل مصروف الشحن.",
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall
                            )
                        } else {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(accounts, key = { "ret_ship_${it.id}" }) { acc ->
                                    FilterChip(
                                        selected = selectedShippingAccountId == acc.id,
                                        onClick = { selectedShippingAccountId = acc.id },
                                        label = { Text("${acc.name} (${orderAccountTypeShortLabel(acc.type)})", fontSize = 11.sp) },
                                        modifier = Modifier.testTag("order_return_shipping_account_${acc.id}")
                                    )
                                }
                            }
                        }
                    }
                } else {
                    Text(
                        text = "سيتم حفظ الطلب بحالة «ملغي» في السجل مع الاحتفاظ بكافة بياناته وتاريخه.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (hasDeposit) {
                    HorizontalDivider()
                    Text(
                        text = "هذا الطلب يحتوي على عربون مستلم بقيمة ${String.format(Locale.US, "%.2f %s", roundedDeposit, currency)}. كيف تريد تسوية العربون؟",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold
                    )

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = selectedDepositAction == OrderDepositCancelAction.REFUND_CASH,
                            onClick = { selectedDepositAction = OrderDepositCancelAction.REFUND_CASH },
                            label = { Text("رد نقدي للعميل", fontSize = 11.sp) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("shipped_cancel_deposit_refund_cash_chip")
                        )
                        FilterChip(
                            selected = selectedDepositAction == OrderDepositCancelAction.CUSTOMER_CREDIT,
                            onClick = { if (canKeepAsCredit) selectedDepositAction = OrderDepositCancelAction.CUSTOMER_CREDIT },
                            enabled = canKeepAsCredit,
                            label = { Text("رصيد للعميل", fontSize = 11.sp) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("shipped_cancel_deposit_customer_credit_chip")
                        )
                    }

                    if (!canKeepAsCredit) {
                        Text(
                            text = "تحويل العربون لرصيد عميل يتطلب ارتباط الطلب بعميل مسجل.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    if (selectedDepositAction == OrderDepositCancelAction.REFUND_CASH && accounts.isNotEmpty()) {
                        Text("الحساب الذي سيُرد منه العربون:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(accounts, key = { "ship_ref_${it.id}" }) { acc ->
                                FilterChip(
                                    selected = selectedRefundAccountId == acc.id,
                                    onClick = { selectedRefundAccountId = acc.id },
                                    label = { Text("${acc.name} (${orderAccountTypeShortLabel(acc.type)})", fontSize = 11.sp) },
                                    modifier = Modifier.testTag("shipped_cancel_deposit_refund_account_${acc.id}")
                                )
                            }
                        }
                    } else if (selectedDepositAction == OrderDepositCancelAction.CUSTOMER_CREDIT) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFFE8F5E9),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "سيبقى المبلغ في الخزينة ويُسجَّل كرصيد دائن لصالح العميل «${order.customerName}».",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFF1B5E20),
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                        Text("تراجع")
                    }
                    Button(
                        onClick = {
                            if (!canConfirm) return@Button
                            onConfirm(
                                targetStatus,
                                if (hasDeposit) selectedDepositAction else null,
                                if (hasDeposit && selectedDepositAction == OrderDepositCancelAction.REFUND_CASH) selectedRefundAccountId else null,
                                if (targetStatus == OrderStatus.RETURNED) parsedReturnShipping?.takeIf { it > 0.0 } else null,
                                if (needsShippingAccount) selectedShippingAccountId else null
                            )
                        },
                        enabled = canConfirm && (!needsShippingAccount || accounts.isNotEmpty()),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (targetStatus == OrderStatus.RETURNED) Color(0xFFD84315) else MaterialTheme.colorScheme.error
                        ),
                        modifier = Modifier
                            .weight(1.4f)
                            .testTag("confirm_cancel_or_return_order_button")
                    ) {
                        Text(
                            text = if (targetStatus == OrderStatus.RETURNED) "تأكيد المرتجع" else "تأكيد الإلغاء",
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}
