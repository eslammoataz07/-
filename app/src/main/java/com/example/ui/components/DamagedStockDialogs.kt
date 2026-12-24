package com.example.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BrokenImage
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.DamagedStockReason
import com.example.data.model.ProductEntity
import com.example.util.UnitPolicy
import com.example.util.formatCurrencyAmount
import com.example.util.round2

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MarkDamagedDialog(
    product: ProductEntity,
    currency: String,
    canViewCost: Boolean,
    allowNegativeStock: Boolean,
    canWriteOff: Boolean = true,
    onDismiss: () -> Unit,
    onConfirm: (qty: Double, reason: String, notes: String, writeOffNow: Boolean) -> Unit
) {
    var qtyText by remember { mutableStateOf("1") }
    var selectedReason by remember { mutableStateOf(DamagedStockReason.BROKEN) }
    var notes by remember { mutableStateOf("") }
    var writeOffNow by remember { mutableStateOf(false) }

    val parsedQty = qtyText.trim().replace(',', '.').toDoubleOrNull() ?: 0.0
    val roundedQty = UnitPolicy.roundQty(parsedQty)
    val qtyInvalid = roundedQty <= 0.0 || (!allowNegativeStock && roundedQty > product.currentStock + 1e-6)
    val estimatedLoss = round2(roundedQty.coerceAtLeast(0.0) * product.buyPrice.coerceAtLeast(0.0))

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = if (writeOffNow) Icons.Default.DeleteForever else Icons.Default.BrokenImage,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error
            )
        },
        title = {
            Text(
                text = if (writeOffNow) "إعدام مباشر (هالك)" else "تحويل مخزون إلى تالف",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "${product.name} — الرصيد القابل للبيع: ${UnitPolicy.formatQty(product.currentStock)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = qtyText,
                    onValueChange = { qtyText = it },
                    label = { Text("الكمية") },
                    singleLine = true,
                    isError = qtyText.isNotBlank() && qtyInvalid,
                    supportingText = {
                        if (qtyText.isNotBlank() && qtyInvalid) {
                            Text(
                                if (roundedQty <= 0.0) "أدخل كمية أكبر من صفر"
                                else "الكمية أكبر من الرصيد المتاح للبيع"
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (product.allowDecimalQty) KeyboardType.Decimal else KeyboardType.Number
                    ),
                    modifier = Modifier.fillMaxWidth().testTag("damaged_qty_input")
                )

                Text("السبب:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    DamagedStockReason.entries.forEach { reason ->
                        FilterChip(
                            selected = selectedReason == reason,
                            onClick = { selectedReason = reason },
                            label = { Text(reason.labelAr, fontSize = 11.sp) }
                        )
                    }
                }

                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text("ملاحظات (اختياري)") },
                    maxLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("إعدام مباشر كخسارة هالك", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = when {
                                !canWriteOff -> "يتطلب صلاحية إعدام المخزون التالف (هالك)"
                                writeOffNow -> "يُخصم من المخزون ويُحتسب خسارة فوراً (بدون أثر نقدي)"
                                else -> "يُنقل لرصيد التالف قيد المعالجة دون أثر على الربح الآن"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = canWriteOff && writeOffNow,
                        enabled = canWriteOff,
                        onCheckedChange = { if (canWriteOff) writeOffNow = it },
                        modifier = Modifier.testTag("damaged_writeoff_now_switch")
                    )
                }

                if (canViewCost && roundedQty > 0.0) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (writeOffNow) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f)
                        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text(
                                text = if (writeOffNow) {
                                    "خسارة الهالك المسجلة: ${formatCurrencyAmount(estimatedLoss)} $currency"
                                } else {
                                    "قيمة التالف قيد المعالجة بالتكلفة: ${formatCurrencyAmount(estimatedLoss)} $currency"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "لا يوجد أي أثر على الخزينة أو النقدية.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(roundedQty, selectedReason.name, notes.trim(), writeOffNow) },
                enabled = !qtyInvalid,
                colors = if (writeOffNow) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                else ButtonDefaults.buttonColors(),
                modifier = Modifier.testTag("damaged_confirm_button")
            ) {
                Text(if (writeOffNow) "تأكيد الإعدام" else "تحويل لتالف")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("إلغاء")
            }
        }
    )
}

@Composable
fun RestoreDamagedDialog(
    productName: String,
    availableDamagedQty: Double,
    allowDecimalQty: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (qty: Double, notes: String) -> Unit
) {
    var qtyText by remember { mutableStateOf(UnitPolicy.formatQty(availableDamagedQty)) }
    var notes by remember { mutableStateOf("") }

    val parsedQty = qtyText.trim().replace(',', '.').toDoubleOrNull() ?: 0.0
    val roundedQty = UnitPolicy.roundQty(parsedQty)
    val invalid = roundedQty <= 0.0 || roundedQty > availableDamagedQty + 1e-6

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.Restore, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text("إعادة تالف إلى المخزون", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "$productName — المتاح في رصيد التالف: ${UnitPolicy.formatQty(availableDamagedQty)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = qtyText,
                    onValueChange = { qtyText = it },
                    label = { Text("الكمية المعادة") },
                    singleLine = true,
                    isError = qtyText.isNotBlank() && invalid,
                    supportingText = {
                        if (qtyText.isNotBlank() && invalid) {
                            Text("أدخل كمية بين 0 و ${UnitPolicy.formatQty(availableDamagedQty)}")
                        }
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (allowDecimalQty) KeyboardType.Decimal else KeyboardType.Number
                    ),
                    modifier = Modifier.fillMaxWidth().testTag("restore_damaged_qty_input")
                )
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text("ملاحظات (اختياري)") },
                    maxLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(roundedQty, notes.trim()) },
                enabled = !invalid,
                modifier = Modifier.testTag("restore_damaged_confirm_button")
            ) {
                Text("إعادة للمخزون")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("إلغاء") }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WriteOffDamagedDialog(
    productName: String,
    availableDamagedQty: Double,
    avgUnitCost: Double,
    currency: String,
    canViewCost: Boolean,
    allowDecimalQty: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (qty: Double, reason: String, notes: String) -> Unit
) {
    var qtyText by remember { mutableStateOf(UnitPolicy.formatQty(availableDamagedQty)) }
    var selectedReason by remember { mutableStateOf(DamagedStockReason.BROKEN) }
    var notes by remember { mutableStateOf("") }

    val parsedQty = qtyText.trim().replace(',', '.').toDoubleOrNull() ?: 0.0
    val roundedQty = UnitPolicy.roundQty(parsedQty)
    val invalid = roundedQty <= 0.0 || roundedQty > availableDamagedQty + 1e-6
    val lossAmount = round2(roundedQty.coerceAtLeast(0.0) * avgUnitCost.coerceAtLeast(0.0))

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.DeleteForever, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
        title = { Text("تأكيد إعدام التالف", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "$productName — المتاح في رصيد التالف: ${UnitPolicy.formatQty(availableDamagedQty)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = qtyText,
                    onValueChange = { qtyText = it },
                    label = { Text("الكمية المراد إعدامها") },
                    singleLine = true,
                    isError = qtyText.isNotBlank() && invalid,
                    supportingText = {
                        if (qtyText.isNotBlank() && invalid) {
                            Text("أدخل كمية بين 0 و ${UnitPolicy.formatQty(availableDamagedQty)}")
                        }
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (allowDecimalQty) KeyboardType.Decimal else KeyboardType.Number
                    ),
                    modifier = Modifier.fillMaxWidth().testTag("writeoff_damaged_qty_input")
                )
                Text("السبب:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    DamagedStockReason.entries.forEach { reason ->
                        FilterChip(
                            selected = selectedReason == reason,
                            onClick = { selectedReason = reason },
                            label = { Text(reason.labelAr, fontSize = 11.sp) }
                        )
                    }
                }
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text("ملاحظات (اختياري)") },
                    maxLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
                if (canViewCost && roundedQty > 0.0) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text(
                                text = "الأثر المالي: خسائر هالك ${formatCurrencyAmount(lossAmount)} $currency",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Text(
                                text = "يُخصم من صافي الربح ولا يؤثر على النقدية أو الخزينة. هذه الحركة نهائية.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.85f)
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(roundedQty, selectedReason.name, notes.trim()) },
                enabled = !invalid,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.testTag("writeoff_damaged_confirm_button")
            ) {
                Text("تأكيد الإعدام")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("إلغاء") }
        }
    )
}
