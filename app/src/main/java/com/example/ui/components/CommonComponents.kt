package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.window.Dialog
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import java.util.Locale

@Composable
fun StatCard(
    title: String,
    value: String,
    subtitle: String? = null,
    icon: ImageVector,
    color: Color,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Row(
            modifier = Modifier
                .padding(14.dp)
                .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(color.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = color,
                    modifier = Modifier.size(24.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = value,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
                    )
                }
            }
        }
    }
}

@Composable
fun SectionHeader(
    title: String,
    actionText: String? = null,
    onActionClick: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onSurface
        )
        if (actionText != null && onActionClick != null) {
            TextButton(
                onClick = onActionClick,
                modifier = Modifier.testTag("section_action_$title")
            ) {
                Text(
                    text = actionText,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

@Composable
fun StatusBadge(
    text: String,
    color: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        color = color.copy(alpha = 0.14f)
    ) {
        Text(
            text = text,
            color = color,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    message: String,
    actionText: String? = null,
    onActionClick: (() -> Unit)? = null
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(72.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.1f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(36.dp)
            )
        }
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        if (actionText != null && onActionClick != null) {
            Spacer(modifier = Modifier.height(16.dp))
            Button(
                onClick = onActionClick,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.testTag("empty_state_action")
            ) {
                Text(actionText)
            }
        }
    }
}

@Composable
fun UserSwitchBadge(
    user: UserEntity?,
    onSwitchClick: () -> Unit,
    onLockClick: () -> Unit = {}
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier
                .clickable { onSwitchClick() }
                .testTag("user_switch_badge")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.AccountCircle,
                    contentDescription = "User",
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer
                )
                Spacer(modifier = Modifier.width(6.dp))
                Column {
                    Text(
                        text = user?.fullName ?: "مستخدم",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 1
                    )
                    user?.let {
                        Text(
                            text = UserRole.getArabicNameFor(it.role),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                            maxLines = 1
                        )
                    }
                }
            }
        }
        Spacer(modifier = Modifier.width(4.dp))
        IconButton(
            onClick = onLockClick,
            modifier = Modifier
                .size(36.dp)
                .testTag("quick_lock_btn")
        ) {
            Icon(
                Icons.Default.Lock,
                contentDescription = "قفل سريع",
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.primary
            )
        }
    }
}

/**
 * Unified Quantity Stepper Component adhering to UX rules 39-47, 51-53:
 * Shape: [−] [ 10 ] [+]
 * - [−]: decrements quantity by step. If qty <= minQuantity, triggers onDelete if provided or clamps to minQuantity.
 * - [+]: increments quantity by step.
 * - [ 10 ]: clickable number pill. Clicking it opens a rapid direct typing dialog allowing writing 25, 200, 500, etc.
 * Supports decimal numbers when allowDecimals is true (e.g. 0.5, 1.25 meters or kg), validation against <= 0,
 * and stock limits with clear user warnings ("المتاح حالياً X فقط").
 */
@Composable
fun UnifiedQuantityStepper(
    quantity: Double,
    onQuantityChange: (Double) -> Unit,
    modifier: Modifier = Modifier,
    unit: String = "قطعة",
    title: String? = null,
    allowDecimals: Boolean = false,
    step: Double = 1.0,
    minQuantity: Double = 1.0,
    maxStock: Double? = null,
    allowExceedStock: Boolean = true,
    canDeleteWhenMin: Boolean = true,
    onDelete: (() -> Unit)? = null,
    buttonSize: androidx.compose.ui.unit.Dp = 32.dp
) {
    var showDirectInputDialog by remember { mutableStateOf(false) }

    fun formatNumber(value: Double): String {
        return if (allowDecimals || value % 1.0 != 0.0) {
            if (value == value.toLong().toDouble()) {
                value.toLong().toString()
            } else {
                String.format(Locale.US, "%.2f", value).trimEnd('0').trimEnd('.')
            }
        } else {
            value.toLong().toString()
        }
    }

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Minus Button
        IconButton(
            onClick = {
                if (quantity > minQuantity) {
                    val next = (quantity - step).coerceAtLeast(minQuantity)
                    onQuantityChange(next)
                } else if (canDeleteWhenMin && onDelete != null) {
                    onDelete()
                }
            },
            modifier = Modifier
                .size(buttonSize)
                .testTag("stepper_minus_button")
        ) {
            val isAtMin = quantity <= minQuantity
            if (isAtMin && canDeleteWhenMin && onDelete != null) {
                Icon(
                    Icons.Default.Delete,
                    contentDescription = "حذف",
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(17.dp)
                )
            } else {
                Icon(
                    Icons.Default.Remove,
                    contentDescription = "تقليل",
                    tint = if (isAtMin && !canDeleteWhenMin) Color.Gray else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(17.dp)
                )
            }
        }

        Spacer(modifier = Modifier.width(4.dp))

        // Clickable Quantity Display Box [ 10 ]
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
            border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .height(34.dp)
                .widthIn(min = 44.dp)
                .clip(RoundedCornerShape(8.dp))
                .clickable { showDirectInputDialog = true }
                .testTag("stepper_number_box")
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.padding(horizontal = 8.dp)
            ) {
                Text(
                    text = formatNumber(quantity),
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center
                )
            }
        }

        Spacer(modifier = Modifier.width(4.dp))

        // Plus Button
        IconButton(
            onClick = {
                val next = quantity + step
                if (maxStock != null && !allowExceedStock && next > maxStock) {
                    onQuantityChange(maxStock)
                } else {
                    onQuantityChange(next)
                }
            },
            modifier = Modifier
                .size(buttonSize)
                .testTag("stepper_plus_button")
        ) {
            Icon(
                Icons.Default.Add,
                contentDescription = "زيادة",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(17.dp)
            )
        }
    }

    if (showDirectInputDialog) {
        QuantityInputDialog(
            currentQuantity = quantity,
            title = title ?: "تعديل الكمية",
            unit = unit,
            allowDecimals = allowDecimals,
            minQuantity = minQuantity,
            maxStock = maxStock,
            allowExceedStock = allowExceedStock,
            onDismiss = { showDirectInputDialog = false },
            onConfirm = { newQty ->
                onQuantityChange(newQty)
                showDirectInputDialog = false
            }
        )
    }
}

/**
 * Direct Keyboard Quantity Input Dialog.
 * Allows instant direct typing of any quantity (e.g. 25, 200, 500, 1000, 0.5, 1.25)
 * without having to click '+' multiple times.
 */
@Composable
fun QuantityInputDialog(
    currentQuantity: Double,
    title: String,
    unit: String = "قطعة",
    allowDecimals: Boolean = false,
    minQuantity: Double = 1.0,
    maxStock: Double? = null,
    allowExceedStock: Boolean = true,
    onDismiss: () -> Unit,
    onConfirm: (Double) -> Unit
) {
    val initialText = if (allowDecimals || currentQuantity % 1.0 != 0.0) {
        if (currentQuantity == currentQuantity.toLong().toDouble()) currentQuantity.toLong().toString()
        else String.format(Locale.US, "%.2f", currentQuantity).trimEnd('0').trimEnd('.')
    } else {
        currentQuantity.toLong().toString()
    }

    var textValue by remember {
        mutableStateOf(
            TextFieldValue(
                text = initialText,
                selection = TextRange(0, initialText.length)
            )
        )
    }

    val parsedNumber = textValue.text.toDoubleOrNull()
    val isValidNumber = parsedNumber != null && parsedNumber >= minQuantity
    val exceedsStock = maxStock != null && parsedNumber != null && parsedNumber > maxStock

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .dialogMaxWidth()
                .testTag("quantity_input_dialog")
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                        Text(
                            text = "الوحدة: $unit",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "إلغاء")
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Quantity Input Field
                OutlinedTextField(
                    value = textValue,
                    onValueChange = { newValue ->
                        if (allowDecimals) {
                            if (newValue.text.isEmpty() || newValue.text.matches(Regex("^\\d*\\.?\\d*$"))) {
                                textValue = newValue
                            }
                        } else {
                            if (newValue.text.isEmpty() || newValue.text.matches(Regex("^\\d*$"))) {
                                textValue = newValue
                            }
                        }
                    },
                    label = { Text("الكمية المطلوبة ($unit) *") },
                    placeholder = { Text("مثال: 100") },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (allowDecimals) KeyboardType.Decimal else KeyboardType.Number,
                        imeAction = ImeAction.Done
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (isValidNumber && (!exceedsStock || allowExceedStock)) {
                                onConfirm(parsedNumber!!)
                            }
                        }
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("direct_quantity_text_field"),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp)
                )

                // Stock warning banner
                if (exceedsStock) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = Color(0xFFED6C02).copy(alpha = 0.15f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Warning, contentDescription = null, tint = Color(0xFFED6C02), modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "تنبيه: المتاح حالياً بالمخزن هو $maxStock $unit فقط.",
                                color = Color(0xFFED6C02),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Quick Increment Shortcuts (+5, +10, +50, +100)
                Text(
                    text = "زيادة سريعة:",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(5, 10, 50, 100).forEach { inc ->
                        OutlinedButton(
                            onClick = {
                                val current = textValue.text.toDoubleOrNull() ?: 0.0
                                val newVal = current + inc
                                val str = if (allowDecimals || newVal % 1.0 != 0.0) newVal.toString() else newVal.toLong().toString()
                                textValue = TextFieldValue(text = str, selection = TextRange(str.length))
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(34.dp)
                        ) {
                            Text("+$inc", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Actions
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("إلغاء")
                    }
                    Button(
                        onClick = {
                            if (isValidNumber && (!exceedsStock || allowExceedStock)) {
                                onConfirm(parsedNumber!!)
                            }
                        },
                        enabled = isValidNumber && (!exceedsStock || allowExceedStock),
                        modifier = Modifier
                            .weight(1.4f)
                            .testTag("confirm_quantity_button")
                    ) {
                        Text("حفظ الكمية")
                    }
                }
            }
        }
    }
}
