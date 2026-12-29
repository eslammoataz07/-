package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.AccountEntity
import com.example.data.model.CustomerEntity
import com.example.data.model.CustomerPricing
import com.example.util.SplitPaymentCalculator
import com.example.util.UnitPolicy
import com.example.util.calcPercentAmount
import com.example.util.formatCurrencyAmount
import com.example.util.round2
import com.example.util.scan.calculateChangeDue
import com.example.util.scan.suggestCashAmounts
import com.example.util.sumMoney
import java.util.Locale

internal data class SplitPaymentDraftRow(
    val rowId: Int,
    val method: String,
    val accountId: String?,
    val amountInput: String,
    val tenderedInput: String
)

/**
 * رأس ثابت مضغوط للسلة: العنوان، عدد الأصناف، زر تعليق، وزر إغلاق.
 */
@Composable
internal fun CartHeaderBar(
    itemCount: Int,
    showHoldButton: Boolean,
    holdEnabled: Boolean,
    showCloseButton: Boolean,
    isCompactWidth: Boolean,
    onHoldClick: () -> Unit,
    onCloseClick: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = if (showCloseButton) 4.dp else 12.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = if (isCompactWidth) "سلة البيع" else "سلة البيع وإتمام الفاتورة",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.primaryContainer
                        ) {
                            Text(
                                text = "$itemCount",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Text(
                        text = "$itemCount أصناف مختارة",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (showHoldButton) {
                    OutlinedButton(
                        onClick = onHoldClick,
                        enabled = holdEnabled,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("hold_cart_button")
                    ) {
                        Icon(
                            Icons.Default.Pause,
                            contentDescription = "تعليق الفاتورة",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("تعليق", fontWeight = FontWeight.Bold, fontSize = 12.sp, maxLines = 1)
                    }
                }

                if (showCloseButton) {
                    IconButton(onClick = onCloseClick) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "إغلاق",
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
        }
    }
}

/**
 * شريط العميل في سطر واحد مضغوط مع زر «تغيير» (وإلغاء عند وجود عميل مسجّل).
 */
@Composable
internal fun CompactCustomerBar(
    selectedCustomer: CustomerEntity?,
    currency: String,
    onChangeClick: () -> Unit,
    onClearClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .clickable(onClick = onChangeClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Person,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = selectedCustomer?.name ?: "عميل نقدي (عام)",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (CustomerPricing.isMerchant(selectedCustomer)) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            modifier = Modifier.testTag("pos_selected_merchant_badge")
                        ) {
                            Text(
                                text = "تاجر • ${CustomerPricing.effectiveTierForCustomer(selectedCustomer).labelAr}",
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                            )
                        }
                    }
                    if (selectedCustomer?.isUnreliable == true) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = MaterialTheme.colorScheme.errorContainer,
                            modifier = Modifier.testTag("pos_selected_unreliable_badge")
                        ) {
                            Text(
                                text = "⚠ غير ملتزم",
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                            )
                        }
                    }
                }
                if (selectedCustomer != null) {
                    val subtitle = buildString {
                        if (selectedCustomer.phone.isNotBlank()) {
                            append(selectedCustomer.phone)
                            append(" • ")
                        }
                        append("الرصيد: ")
                        append(String.format(Locale.US, "%.2f %s", selectedCustomer.balance, currency))
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (selectedCustomer != null) {
                IconButton(onClick = onClearClick) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "إلغاء",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            TextButton(
                onClick = onChangeClick,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text("تغيير", fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            }
        }
    }
}

/**
 * قسم مطوي لـ «خصم وضريبة» يعرض ملخصاً واضحاً عند تفعيل خصم أو ضريبة أو وجود خصم أصناف.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DiscountTaxCollapsibleCard(
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    currency: String,
    grossAmount: Double,
    itemDiscountsTotal: Double,
    totalDiscount: Double,
    preInvoiceDiscountBase: Double,
    discountInput: String,
    discountInputError: String?,
    isDiscountPercent: Boolean,
    effectiveTaxEnabled: Boolean,
    taxEnabled: Boolean,
    taxPercent: Double,
    taxAmount: Double,
    notes: String,
    onNotesChange: (String) -> Unit,
    onSelectDiscountMode: (percent: Boolean) -> Unit,
    onDiscountInputChange: (String) -> Unit,
    onToggleTax: (Boolean) -> Unit
) {
    val hasActiveSummary = totalDiscount > 0.005 || effectiveTaxEnabled || notes.isNotBlank() || discountInputError != null
    val summaryParts = remember(totalDiscount, effectiveTaxEnabled, taxAmount, currency, notes, discountInputError) {
        buildList {
            if (discountInputError != null) {
                add("خطأ في الخصم")
            } else if (totalDiscount > 0.005) {
                add("خصم -${String.format(Locale.US, "%.2f", totalDiscount)}")
            }
            if (effectiveTaxEnabled) {
                add("ضريبة +${String.format(Locale.US, "%.2f", taxAmount)}")
            }
            if (notes.isNotBlank()) {
                add("ملاحظة")
            }
        }
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (hasActiveSummary) {
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.4f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        border = BorderStroke(
            width = 1.dp,
            color = if (discountInputError != null) {
                MaterialTheme.colorScheme.error
            } else if (hasActiveSummary) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)
            }
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable(onClick = onToggleExpand)
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .testTag("pos_discount_tax_toggle"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.Percent,
                        contentDescription = null,
                        tint = if (hasActiveSummary) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "خصم وضريبة",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (summaryParts.isNotEmpty()) {
                            Text(
                                text = summaryParts.joinToString(" • "),
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = if (discountInputError != null) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.primary
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "طي" else "توسيع",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(spring()) + fadeIn(),
                exit = shrinkVertically(spring()) + fadeOut()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                    // Gross amount summary
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("الإجمالي:", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            String.format(Locale.US, "%.2f %s", grossAmount, currency),
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold)
                        )
                    }

                    // Invoice discount row
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Column(modifier = Modifier.align(Alignment.CenterVertically)) {
                            Text("الخصم على الفاتورة:", style = MaterialTheme.typography.bodyMedium)
                            if (itemDiscountsTotal > 0) {
                                Text(
                                    text = "خصم أصناف: %.2f %s".format(itemDiscountsTotal, currency),
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant
                            ) {
                                Row(modifier = Modifier.padding(2.dp)) {
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = if (!isDiscountPercent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .clickable { onSelectDiscountMode(false) }
                                    ) {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp)
                                        ) {
                                            Text(
                                                text = currency,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (!isDiscountPercent) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = if (isDiscountPercent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .clickable { onSelectDiscountMode(true) }
                                    ) {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                                        ) {
                                            Text(
                                                text = "%",
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (isDiscountPercent) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                            OutlinedTextField(
                                value = discountInput,
                                onValueChange = onDiscountInputChange,
                                placeholder = { Text("0.0") },
                                isError = discountInputError != null,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier
                                    .widthIn(min = 84.dp, max = 112.dp)
                                    .heightIn(min = 48.dp)
                                    .testTag("pos_discount_input"),
                                singleLine = true,
                                shape = RoundedCornerShape(8.dp)
                            )
                        }
                    }

                    if (discountInputError != null) {
                        Text(
                            text = discountInputError,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("pos_discount_error")
                        )
                    }

                    if (totalDiscount > 0) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "إجمالي الخصومات:",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                            Text(
                                String.format(Locale.US, "-%.2f %s", totalDiscount, currency),
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }

                    // Tax toggle row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilterChip(
                            selected = effectiveTaxEnabled,
                            onClick = { onToggleTax(!taxEnabled) },
                            label = {
                                Text(
                                    "تطبيق الضريبة (${formatCurrencyAmount(taxPercent)}%)",
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("pos_tax_toggle")
                        )
                        if (effectiveTaxEnabled) {
                            Text(
                                text = String.format(Locale.US, "+%.2f %s", taxAmount, currency),
                                fontWeight = FontWeight.SemiBold,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    // Invoice Notes (kept clean inside collapsible section)
                    OutlinedTextField(
                        value = notes,
                        onValueChange = onNotesChange,
                        label = { Text("ملاحظات الفاتورة (اختياري)") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        shape = RoundedCornerShape(8.dp)
                    )
                }
            }
        }
    }
}

@Composable
internal fun MerchantDiscountBanner(
    suggestedPercent: Double,
    preInvoiceDiscountBase: Double,
    currency: String,
    isApplied: Boolean,
    canApplyDiscount: Boolean,
    onApply: () -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit
) {
    val sugAmount = calcPercentAmount(preInvoiceDiscountBase, suggestedPercent)
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.65f),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("pos_merchant_discount_banner")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (isApplied) {
                        "خصم تاجر مقترح مطبّق ${formatCurrencyAmount(suggestedPercent)}% (= ${String.format(Locale.US, "%.2f", sugAmount)} $currency)"
                    } else {
                        "خصم التاجر المقترح ${formatCurrencyAmount(suggestedPercent)}% (= ${String.format(Locale.US, "%.2f", sugAmount)} $currency)"
                    },
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onTertiaryContainer
                )
                if (!canApplyDiscount) {
                    Text(
                        text = "يتطلب صلاحية تطبيق الخصومات",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (isApplied) {
                    TextButton(
                        onClick = onClear,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("pos_merchant_discount_clear")
                    ) {
                        Text("إلغاء", fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                    }
                } else {
                    TextButton(
                        onClick = onApply,
                        enabled = canApplyDiscount,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("pos_merchant_discount_apply")
                    ) {
                        Text("تطبيق", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("pos_merchant_discount_dismiss")
                    ) {
                        Text("تجاهل", fontSize = 11.sp)
                    }
                }
            }
        }
    }
}

/**
 * صف واحد لطرق الدفع ومعها خيار «دفع مقسّم»، ثم المدفوع والمتبقي تحتها مباشرةً.
 */
@Composable
internal fun PaymentMethodsRow(
    paymentMethods: List<String>,
    selectedMethod: String,
    isSplitPaymentMode: Boolean,
    isCurrentCustomerCash: Boolean,
    dimens: PosDimens,
    onSelectMethod: (String) -> Unit,
    onToggleSplit: () -> Unit
) {
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("pos_payment_methods_row")
    ) {
        items(paymentMethods, key = { it }, contentType = { "payment_method" }) { method ->
            val isMethodSelected = !isSplitPaymentMode && selectedMethod == method
            val isDeferredOption = method == "آجل (مديونية)"
            FilterChip(
                selected = isMethodSelected,
                onClick = { onSelectMethod(method) },
                modifier = Modifier.heightIn(min = maxOf(48.dp, dimens.chipHeight)),
                label = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (isDeferredOption && isCurrentCustomerCash) {
                            Icon(
                                Icons.Default.Lock,
                                contentDescription = null,
                                modifier = Modifier.size(12.dp),
                                tint = MaterialTheme.colorScheme.error
                            )
                            Spacer(modifier = Modifier.width(3.dp))
                        }
                        Text(
                            text = if (isDeferredOption && isCurrentCustomerCash) "آجل (عميل)" else method,
                            fontSize = 12.sp,
                            maxLines = 1,
                            color = if (isDeferredOption && isCurrentCustomerCash) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                androidx.compose.ui.graphics.Color.Unspecified
                            }
                        )
                    }
                }
            )
        }
        item(key = "split_toggle") {
            FilterChip(
                selected = isSplitPaymentMode,
                onClick = onToggleSplit,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.CallSplit,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp)
                    )
                },
                label = { Text("دفع مقسّم", fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1) },
                modifier = Modifier
                    .heightIn(min = maxOf(48.dp, dimens.chipHeight))
                    .testTag("pos_split_payment_toggle")
            )
        }
    }
}

@Composable
internal fun SinglePaymentInputs(
    paidAmountInput: String,
    paidAmountError: String?,
    hasInvalidSinglePaid: Boolean,
    remaining: Double,
    currency: String,
    onPaidAmountChange: (String) -> Unit,
    onFullPayClick: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = paidAmountInput,
                onValueChange = onPaidAmountChange,
                label = { Text("المدفوع", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                isError = paidAmountError != null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier
                    .weight(1f)
                    .testTag("paid_amount_input"),
                singleLine = true,
                shape = RoundedCornerShape(8.dp)
            )
            OutlinedTextField(
                value = if (hasInvalidSinglePaid) "-" else String.format(Locale.US, "%.2f %s", remaining, currency),
                onValueChange = {},
                label = { Text("المتبقي (آجل)", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                readOnly = true,
                modifier = Modifier.weight(1f),
                singleLine = true,
                shape = RoundedCornerShape(8.dp)
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (paidAmountError != null) {
                Text(
                    text = paidAmountError,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("pos_paid_amount_error")
                )
            } else {
                Spacer(modifier = Modifier.weight(1f))
            }
            TextButton(
                onClick = onFullPayClick,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .heightIn(min = 48.dp)
                    .testTag("pos_full_pay_button")
            ) {
                Icon(Icons.Default.Payments, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("دفع كامل", fontWeight = FontWeight.Bold, fontSize = 12.sp, maxLines = 1)
            }
        }
    }
}

@Composable
internal fun SplitPaymentSection(
    splitLines: List<SplitPaymentDraftRow>,
    splitPaidMethods: List<String>,
    accounts: List<AccountEntity>,
    grandTotal: Double,
    splitDraftPaidSum: Double,
    splitRemaining: Double,
    splitExceedsTotal: Boolean,
    currency: String,
    onSplitLinesChange: (List<SplitPaymentDraftRow>) -> Unit,
    onAddLine: () -> Unit
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("pos_split_payment_section")
    ) {
        splitLines.forEachIndexed { idx, row ->
            val parsedRowAmount = UnitPolicy.parseStrictPaymentAmountOrNull(row.amountInput)
            val rowAmountError = when {
                row.amountInput.isBlank() -> "يرجى إدخال المبلغ"
                parsedRowAmount == null -> "صيغة المبلغ غير صالحة"
                parsedRowAmount <= 0.0 -> "يجب أن يكون أكبر من الصفر"
                else -> null
            }
            val rowAmount = parsedRowAmount ?: 0.0
            val otherLinesSum = sumMoney(
                splitLines.filterIndexed { i, _ -> i != idx }.map {
                    val v = UnitPolicy.parseStrictPaymentAmountOrNull(it.amountInput) ?: 0.0
                    if (v > 0.0) round2(v) else 0.0
                }
            )
            val remainingForThisRow = round2((grandTotal - otherLinesSum).coerceAtLeast(0.0))
            val isCashRow = SplitPaymentCalculator.isCashMethod(row.method)
            val rowTendered = if (row.tenderedInput.isBlank()) null
            else UnitPolicy.parseNonNegativeAmountOrNull(row.tenderedInput)
            val rowTenderedError = if (isCashRow && row.tenderedInput.isNotBlank() && rowTendered == null) {
                "صيغة المبلغ غير صالحة"
            } else null

            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "دفعة #${idx + 1}",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.primary
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (remainingForThisRow > 0.001) {
                                TextButton(
                                    onClick = {
                                        onSplitLinesChange(
                                            splitLines.mapIndexed { i, r ->
                                                if (i == idx) r.copy(amountInput = String.format(Locale.US, "%.2f", remainingForThisRow)) else r
                                            }
                                        )
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text("الباقي (${String.format(Locale.US, "%.2f", remainingForThisRow)})", fontSize = 11.sp)
                                }
                            }
                            if (splitLines.size > 1) {
                                IconButton(
                                    onClick = {
                                        onSplitLinesChange(splitLines.filterIndexed { i, _ -> i != idx })
                                    },
                                    modifier = Modifier.testTag("pos_split_remove_line_$idx")
                                ) {
                                    Icon(
                                        Icons.Default.Delete,
                                        contentDescription = "حذف السطر",
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }

                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(splitPaidMethods, key = { "${row.rowId}_$it" }) { method ->
                            FilterChip(
                                selected = row.method == method,
                                onClick = {
                                    onSplitLinesChange(
                                        splitLines.mapIndexed { i, r ->
                                            if (i == idx) r.copy(method = method) else r
                                        }
                                    )
                                },
                                modifier = Modifier.heightIn(min = 48.dp),
                                label = { Text(method, fontSize = 11.sp, maxLines = 1) }
                            )
                        }
                    }

                    if (accounts.isNotEmpty()) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(accounts, key = { "${row.rowId}_${it.id}" }) { acc ->
                                FilterChip(
                                    selected = row.accountId == acc.id,
                                    onClick = {
                                        onSplitLinesChange(
                                            splitLines.mapIndexed { i, r ->
                                                if (i == idx) r.copy(accountId = acc.id) else r
                                            }
                                        )
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                    label = { Text(acc.name, fontSize = 11.sp, maxLines = 1) }
                                )
                            }
                        }
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(
                            value = row.amountInput,
                            onValueChange = { txt ->
                                val clean = normalizeArabicDigits(txt)
                                onSplitLinesChange(
                                    splitLines.mapIndexed { i, r ->
                                        if (i == idx) r.copy(amountInput = clean) else r
                                    }
                                )
                            },
                            label = { Text("المبلغ ($currency)", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            isError = row.amountInput.isNotBlank() && rowAmountError != null,
                            supportingText = rowAmountError?.let { err -> { Text(err) } },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("pos_split_amount_$idx"),
                            shape = RoundedCornerShape(8.dp)
                        )
                        if (isCashRow) {
                            OutlinedTextField(
                                value = row.tenderedInput,
                                onValueChange = { txt ->
                                    val clean = normalizeArabicDigits(txt)
                                    onSplitLinesChange(
                                        splitLines.mapIndexed { i, r ->
                                            if (i == idx) r.copy(tenderedInput = clean) else r
                                        }
                                    )
                                },
                                label = { Text("المستلم", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                isError = rowTenderedError != null,
                                supportingText = rowTenderedError?.let { err -> { Text(err) } },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                singleLine = true,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("pos_split_tendered_$idx"),
                                shape = RoundedCornerShape(8.dp)
                            )
                        }
                    }

                    if (isCashRow && rowTendered != null && rowAmount > 0.0 && rowTendered > rowAmount + 0.001) {
                        val changeDue = round2(rowTendered - rowAmount)
                        Text(
                            text = "الباقي للعميل (فكة): ${String.format(Locale.US, "%.2f %s", changeDue, currency)} — يُحفظ فقط ${String.format(Locale.US, "%.2f %s", rowAmount, currency)}",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }

        OutlinedButton(
            onClick = onAddLine,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("pos_split_add_line_button"),
            shape = RoundedCornerShape(8.dp)
        ) {
            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text("إضافة دفعة أخرى")
        }

        Surface(
            shape = RoundedCornerShape(8.dp),
            color = if (splitExceedsTotal) {
                MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f)
            } else {
                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("مجموع الدفعات:", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                    Text(
                        String.format(Locale.US, "%.2f %s", splitDraftPaidSum, currency),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Bold,
                        color = if (splitExceedsTotal) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                    )
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("المتبقي (آجل):", style = MaterialTheme.typography.bodySmall)
                    Text(
                        String.format(Locale.US, "%.2f %s", splitRemaining, currency),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (splitRemaining > 0.001) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary
                    )
                }
                if (splitExceedsTotal) {
                    Text(
                        text = "مجموع الدفعات يتجاوز إجمالي الفاتورة بمقدار ${String.format(Locale.US, "%.2f %s", round2(splitDraftPaidSum - grandTotal), currency)}",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}

@Composable
internal fun CashTenderedSection(
    grandTotal: Double,
    currency: String,
    tenderedAmountInput: String,
    parsedTendered: Double?,
    tenderedAmountError: String?,
    dimens: PosDimens,
    haptic: HapticFeedback,
    onTenderedChange: (String) -> Unit
) {
    val quickAmounts = remember(grandTotal) { suggestCashAmounts(grandTotal) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = "فئات نقدية سريعة وحاسبة الباقي:",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            item(key = "exact") {
                OutlinedButton(
                    onClick = {
                        runCatching { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
                        onTenderedChange(String.format(Locale.US, "%.2f", grandTotal))
                    },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .heightIn(min = maxOf(48.dp, dimens.quickCashButtonHeight))
                        .testTag("quick_cash_exact")
                ) {
                    Text("بالظبط", fontWeight = FontWeight.Bold, fontSize = 12.sp, maxLines = 1)
                }
            }
            items(quickAmounts, key = { it }) { amount ->
                val amountInt = amount.toInt()
                val isWhole = kotlin.math.abs(amount - amountInt.toDouble()) < 0.001
                val displayText = if (isWhole) amountInt.toString() else String.format(Locale.US, "%.2f", amount)
                OutlinedButton(
                    onClick = {
                        runCatching { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
                        onTenderedChange(displayText)
                    },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .heightIn(min = maxOf(48.dp, dimens.quickCashButtonHeight))
                        .testTag("quick_cash_$amountInt")
                ) {
                    Text("$displayText $currency", fontWeight = FontWeight.Bold, fontSize = 12.sp, maxLines = 1)
                }
            }
        }

        OutlinedTextField(
            value = tenderedAmountInput,
            onValueChange = { onTenderedChange(normalizeArabicDigits(it)) },
            label = { Text("المبلغ المستلم من العميل", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            placeholder = { Text(String.format(Locale.US, "%.2f", grandTotal)) },
            isError = tenderedAmountError != null,
            supportingText = tenderedAmountError?.let { err -> { Text(err) } },
            trailingIcon = {
                if (tenderedAmountInput.isNotEmpty()) {
                    IconButton(onClick = { onTenderedChange("") }) {
                        Icon(Icons.Default.Close, contentDescription = "مسح")
                    }
                }
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("tendered_amount_input"),
            singleLine = true,
            shape = RoundedCornerShape(8.dp)
        )

        if (tenderedAmountInput.isNotBlank() && parsedTendered != null) {
            val changeDiff = calculateChangeDue(grandTotal, parsedTendered)
            val isEnough = parsedTendered >= grandTotal - 0.001
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = if (isEnough) {
                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                } else {
                    MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.75f)
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = if (isEnough) {
                        "الباقي للعميل: ${String.format(Locale.US, "%.2f %s", changeDiff.coerceAtLeast(0.0), currency)}"
                    } else {
                        val shortage = calculateChangeDue(parsedTendered, grandTotal).coerceAtLeast(0.0)
                        "ناقص ${String.format(Locale.US, "%.2f %s", shortage, currency)}"
                    },
                    color = if (isEnough) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onErrorContainer
                    },
                    fontSize = if (isEnough) 20.sp else 15.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .testTag("change_due_text")
                )
            }
        }
    }
}

@Composable
internal fun DeferredCustomerNotice(
    isDeferredWithoutCustomer: Boolean,
    hasInvalidSinglePaid: Boolean,
    isCurrentCustomerCash: Boolean,
    remaining: Double,
    selectedCustomer: CustomerEntity?,
    currency: String,
    onPickCustomer: () -> Unit
) {
    if (isDeferredWithoutCustomer) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.75f),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(
                        Icons.Default.Warning,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.size(20.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "يوجد متبقي آجل (${String.format(Locale.US, "%.2f %s", remaining, currency)})",
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Text(
                            text = "لا يمكن البيع الآجل لعميل نقدي. يُشترط تحديد عميل مسجّل لتسجيل المديونية.",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
                Button(
                    onClick = onPickCustomer,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.PersonSearch, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("تحديد / تسجيل عميل", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    } else if (!hasInvalidSinglePaid && !isCurrentCustomerCash && remaining > 0.001 && selectedCustomer != null) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    Icons.Default.AccountBalance,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "مديونية متبقية ${String.format(Locale.US, "%.2f %s", remaining, currency)} على: ${selectedCustomer.name}",
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    val newBalance = selectedCustomer.balance + remaining
                    Text(
                        text = "الرصيد: ${String.format(Locale.US, "%.2f", selectedCustomer.balance)} ← ${String.format(Locale.US, "%.2f %s", newBalance, currency)}",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                    )
                }
            }
        }
    }
}

/**
 * شريط سفلي ثابت: الصافي المطلوب وزر إتمام البيع مع مراعاة الشاشات الصغيرة وتكبير الخط والـ safe area.
 */
@Composable
internal fun StickyCheckoutBar(
    grandTotal: Double,
    remaining: Double,
    currency: String,
    paymentMethodLabel: String,
    dimens: PosDimens,
    selectedCustomer: CustomerEntity?,
    isCheckoutInProgress: Boolean,
    hasInvalidSinglePaid: Boolean,
    isDeferredWithoutCustomer: Boolean,
    enabled: Boolean,
    isCompactWidth: Boolean,
    isLargeFont: Boolean,
    onCheckoutClick: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 4.dp,
        shadowElevation = 6.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))

            val shortMethodLabel = when (paymentMethodLabel) {
                "آجل (مديونية)" -> "آجل"
                else -> paymentMethodLabel
            }
            val showRemainingCredit = !hasInvalidSinglePaid && remaining > 0.001
            val checkoutButtonLabel = when {
                isCheckoutInProgress -> "جارٍ الحفظ…"
                hasInvalidSinglePaid -> "أدخل مدفوعاً صالحاً"
                isDeferredWithoutCustomer -> "سجّل عميلاً للآجل"
                else -> "إتمام البيع - $shortMethodLabel"
            }

            if (isCompactWidth || isLargeFont) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "الصافي المطلوب:",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                            if (showRemainingCredit) {
                                Text(
                                    text = "متبقي آجل: ${String.format(Locale.US, "%.2f %s", remaining, currency)}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = if (isDeferredWithoutCustomer) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.testTag("pos_sticky_remaining_credit_text")
                                )
                            }
                        }
                        Text(
                            text = String.format(Locale.US, "%.2f %s", grandTotal, currency),
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontSize = dimens.grandTotalFontSize,
                                fontWeight = FontWeight.Bold
                            ),
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("pos_grand_total_text")
                        )
                    }
                    CheckoutActionButton(
                        label = checkoutButtonLabel,
                        isCheckoutInProgress = isCheckoutInProgress,
                        hasInvalidSinglePaid = hasInvalidSinglePaid,
                        isDeferredWithoutCustomer = isDeferredWithoutCustomer,
                        hasCreditRemaining = remaining > 0.001 && selectedCustomer != null,
                        enabled = enabled,
                        onClick = onCheckoutClick,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(0.95f)) {
                        Text(
                            text = "الصافي المطلوب",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                        Text(
                            text = String.format(Locale.US, "%.2f %s", grandTotal, currency),
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontSize = dimens.grandTotalFontSize,
                                fontWeight = FontWeight.Bold
                            ),
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("pos_grand_total_text")
                        )
                        if (showRemainingCredit) {
                            Text(
                                text = "متبقي آجل: ${String.format(Locale.US, "%.2f %s", remaining, currency)}",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = if (isDeferredWithoutCustomer) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("pos_sticky_remaining_credit_text")
                            )
                        }
                    }
                    CheckoutActionButton(
                        label = checkoutButtonLabel,
                        isCheckoutInProgress = isCheckoutInProgress,
                        hasInvalidSinglePaid = hasInvalidSinglePaid,
                        isDeferredWithoutCustomer = isDeferredWithoutCustomer,
                        hasCreditRemaining = remaining > 0.001 && selectedCustomer != null,
                        enabled = enabled,
                        onClick = onCheckoutClick,
                        modifier = Modifier.weight(1.25f)
                    )
                }
            }
        }
    }
}

@Composable
private fun CheckoutActionButton(
    label: String,
    isCheckoutInProgress: Boolean,
    hasInvalidSinglePaid: Boolean,
    isDeferredWithoutCustomer: Boolean,
    hasCreditRemaining: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(12.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        modifier = modifier
            .heightIn(min = 48.dp)
            .testTag("confirm_checkout_button")
    ) {
        if (isCheckoutInProgress) {
            CircularProgressIndicator(
                modifier = Modifier
                    .size(18.dp)
                    .testTag("checkout_progress_indicator"),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.onPrimary
            )
        } else {
            Icon(
                imageVector = when {
                    hasInvalidSinglePaid -> Icons.Default.ErrorOutline
                    isDeferredWithoutCustomer -> Icons.Default.Lock
                    hasCreditRemaining -> Icons.Default.AccountBalance
                    else -> Icons.Default.CheckCircle
                },
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
        }
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            fontWeight = FontWeight.Bold,
            fontSize = 14.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
