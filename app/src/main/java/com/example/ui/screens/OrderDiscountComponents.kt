package com.example.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.LocalOffer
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
import com.example.data.model.OrderItemEntity
import com.example.util.OrderDiscountCalculator
import com.example.util.OrderDiscountMode
import com.example.util.OrderTotalsSummary
import com.example.util.calcLineGross
import com.example.util.formatCurrencyAmount
import java.util.Locale

@Composable
internal fun DiscountModeSegmentedToggle(
    mode: OrderDiscountMode,
    currency: String,
    onModeChange: (OrderDiscountMode) -> Unit,
    amountTag: String,
    percentTag: String,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = modifier.heightIn(min = 48.dp)
    ) {
        Row(
            modifier = Modifier.padding(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = if (mode == OrderDiscountMode.AMOUNT) MaterialTheme.colorScheme.primary else Color.Transparent,
                modifier = Modifier
                    .heightIn(min = 40.dp)
                    .clickable { onModeChange(OrderDiscountMode.AMOUNT) }
                    .testTag(amountTag)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = currency,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (mode == OrderDiscountMode.AMOUNT) MaterialTheme.colorScheme.onPrimary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = if (mode == OrderDiscountMode.PERCENT) MaterialTheme.colorScheme.primary else Color.Transparent,
                modifier = Modifier
                    .heightIn(min = 40.dp)
                    .clickable { onModeChange(OrderDiscountMode.PERCENT) }
                    .testTag(percentTag)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = "%",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (mode == OrderDiscountMode.PERCENT) MaterialTheme.colorScheme.onPrimary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
internal fun OrderLevelDiscountInputSection(
    discountInput: String,
    discountMode: OrderDiscountMode,
    currency: String,
    computedDiscountAmount: Double,
    hasError: Boolean,
    onDiscountInputChange: (String) -> Unit,
    onDiscountModeChange: (OrderDiscountMode) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = "خصم على الطلب",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            DiscountModeSegmentedToggle(
                mode = discountMode,
                currency = currency,
                onModeChange = onDiscountModeChange,
                amountTag = "order_discount_mode_amount",
                percentTag = "order_discount_mode_percent"
            )
            OutlinedTextField(
                value = discountInput,
                onValueChange = onDiscountInputChange,
                label = {
                    Text(if (discountMode == OrderDiscountMode.PERCENT) "نسبة الخصم (%)" else "مبلغ الخصم ($currency)")
                },
                placeholder = { Text(if (discountMode == OrderDiscountMode.PERCENT) "0%" else "0.0") },
                isError = hasError,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier
                    .weight(1f)
                    .testTag("order_discount_input"),
                singleLine = true
            )
        }
        if (discountMode == OrderDiscountMode.PERCENT && computedDiscountAmount > 0.0 && !hasError) {
            Text(
                text = "قيمة الخصم: ${formatCurrencyAmount(computedDiscountAmount)} $currency (على صافي البنود قبل الشحن)",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
internal fun OrderFinancialSummarySection(
    summary: OrderTotalsSummary,
    currency: String
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("مجموع الأصناف:", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                text = "${formatCurrencyAmount(summary.itemsGrossTotal)} $currency",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.testTag("order_summary_items_gross")
            )
        }
        if (summary.itemsDiscountTotal > 0.0) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("خصم الأصناف:", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                Text(
                    text = "-${formatCurrencyAmount(summary.itemsDiscountTotal)} $currency",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("order_summary_items_discount")
                )
            }
        }
        if (summary.orderDiscountAmount > 0.0) {
            val pctLabel = summary.orderDiscountPercent?.let { " (${formatCurrencyAmount(it)}%)" }.orEmpty()
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("خصم الطلب$pctLabel:", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                Text(
                    text = "-${formatCurrencyAmount(summary.orderDiscountAmount)} $currency",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("order_summary_order_discount")
                )
            }
        }
        if (summary.shippingCost > 0.0) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("الشحن:", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    text = "+${formatCurrencyAmount(summary.shippingCost)} $currency",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.testTag("order_summary_shipping")
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("الإجمالي النهائي:", fontWeight = FontWeight.Bold)
            Text(
                text = String.format(Locale.US, "%.2f %s", summary.finalAmount, currency),
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.testTag("order_grand_total_text")
            )
        }
    }
}

@Composable
internal fun OrderDiscountClippedBanner(
    message: String,
    onDismiss: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.tertiaryContainer,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("order_discount_clipped_notice")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.weight(1f)
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    Icons.Default.Close,
                    contentDescription = "إغلاق التنبيه",
                    tint = MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
internal fun OrderItemDiscountDialog(
    item: OrderItemEntity,
    initialMode: OrderDiscountMode,
    initialPercent: Double?,
    currency: String,
    onApply: (discountAmount: Double, mode: OrderDiscountMode, percent: Double?) -> Unit,
    onDismiss: () -> Unit
) {
    val lineGross = calcLineGross(item.unitPrice, item.quantity)
    var mode by remember(item.id) { mutableStateOf(initialMode) }
    var inputVal by remember(item.id) {
        val initial = if (initialMode == OrderDiscountMode.PERCENT && initialPercent != null && initialPercent > 0.0) {
            formatCurrencyAmount(initialPercent)
        } else if (item.discount > 0.0) {
            formatCurrencyAmount(item.discount)
        } else {
            ""
        }
        mutableStateOf(initial)
    }

    val eval = OrderDiscountCalculator.evaluateItemDiscount(
        unitPrice = item.unitPrice,
        quantity = item.quantity,
        rawDiscountInput = inputVal,
        mode = mode
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.LocalOffer, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = {
            Text(
                text = "خصم على: ${item.productName}",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "إجمالي البند قبل الخصم: ${formatCurrencyAmount(lineGross)} $currency",
                    style = MaterialTheme.typography.bodySmall
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    DiscountModeSegmentedToggle(
                        mode = mode,
                        currency = currency,
                        onModeChange = { mode = it },
                        amountTag = "order_item_discount_mode_amount",
                        percentTag = "order_item_discount_mode_percent"
                    )
                    OutlinedTextField(
                        value = inputVal,
                        onValueChange = { inputVal = it },
                        placeholder = { Text(if (mode == OrderDiscountMode.PERCENT) "0%" else "0.0") },
                        isError = !eval.isValid,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("order_item_discount_input"),
                        singleLine = true
                    )
                }
                if (!eval.isValid && eval.errorMessage != null) {
                    Text(
                        text = eval.errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("order_item_discount_error")
                    )
                } else {
                    Text(
                        text = "قيمة الخصم: ${formatCurrencyAmount(eval.discountAmount)} $currency • الصافي: ${formatCurrencyAmount(eval.subtotal)} $currency",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (eval.isValid) {
                        onApply(eval.discountAmount, mode, eval.discountPercent)
                    }
                },
                enabled = eval.isValid,
                modifier = Modifier.testTag("order_item_discount_apply_btn")
            ) {
                Text("تطبيق الخصم")
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (item.discount > 0.0) {
                    TextButton(
                        onClick = { onApply(0.0, OrderDiscountMode.AMOUNT, null) },
                        modifier = Modifier.testTag("order_item_discount_clear_btn")
                    ) {
                        Text("إلغاء الخصم", color = MaterialTheme.colorScheme.error)
                    }
                }
                OutlinedButton(onClick = onDismiss) {
                    Text("إغلاق")
                }
            }
        }
    )
}
