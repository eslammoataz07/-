package com.example.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.util.CalculatorEngine

@Composable
fun CalculatorDialog(
    onDismiss: () -> Unit
) {
    var engineStateString by rememberSaveable { mutableStateOf("") }
    val engine = remember(engineStateString) {
        CalculatorEngine(engineStateString)
    }

    fun updateEngine(block: CalculatorEngine.() -> Unit) {
        val current = CalculatorEngine(engineStateString)
        current.block()
        engineStateString = current.saveState()
    }

    fun handleDismiss() {
        engineStateString = ""
        onDismiss()
    }

    Dialog(onDismissRequest = { handleDismiss() }) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 6.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .dialogMaxWidth()
                    .testTag("calculator_dialog")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Header (RTL)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "آلة حاسبة سريعة",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        IconButton(
                            onClick = { handleDismiss() },
                            modifier = Modifier.testTag("calculator_close_btn")
                        ) {
                            Icon(Icons.Default.Close, contentDescription = "إغلاق الآلة الحاسبة")
                        }
                    }

                    // Display Box (LTR with English digits 0-9)
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("calculator_display_container")
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                horizontalAlignment = Alignment.End
                            ) {
                                Text(
                                    text = engine.expressionPreview,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.End,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("calculator_expression")
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = engine.displayValue,
                                    style = MaterialTheme.typography.headlineMedium.copy(
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 28.sp
                                    ),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    textAlign = TextAlign.End,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("calculator_display")
                                )
                            }
                        }
                    }

                    // Keypad (LTR layout for standard calculator keypad layout)
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            // Row 1: C, ±, %, ÷
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CalcKeyButton(
                                    label = "C",
                                    tag = "calc_btn_clear",
                                    containerColor = MaterialTheme.colorScheme.errorContainer,
                                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.weight(1f)
                                ) { updateEngine { clear() } }

                                CalcKeyButton(
                                    label = "±",
                                    tag = "calc_btn_sign",
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.weight(1f)
                                ) { updateEngine { toggleSign() } }

                                CalcKeyButton(
                                    label = "%",
                                    tag = "calc_btn_percent",
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.weight(1f)
                                ) { updateEngine { inputPercent() } }

                                CalcKeyButton(
                                    label = "÷",
                                    tag = "calc_btn_div",
                                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.weight(1f)
                                ) { updateEngine { inputOperator("÷") } }
                            }

                            // Row 2: 7, 8, 9, ×
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CalcKeyButton("7", "calc_btn_7", Modifier.weight(1f)) { updateEngine { inputDigit('7') } }
                                CalcKeyButton("8", "calc_btn_8", Modifier.weight(1f)) { updateEngine { inputDigit('8') } }
                                CalcKeyButton("9", "calc_btn_9", Modifier.weight(1f)) { updateEngine { inputDigit('9') } }
                                CalcKeyButton(
                                    label = "×",
                                    tag = "calc_btn_mul",
                                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.weight(1f)
                                ) { updateEngine { inputOperator("×") } }
                            }

                            // Row 3: 4, 5, 6, -
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CalcKeyButton("4", "calc_btn_4", Modifier.weight(1f)) { updateEngine { inputDigit('4') } }
                                CalcKeyButton("5", "calc_btn_5", Modifier.weight(1f)) { updateEngine { inputDigit('5') } }
                                CalcKeyButton("6", "calc_btn_6", Modifier.weight(1f)) { updateEngine { inputDigit('6') } }
                                CalcKeyButton(
                                    label = "-",
                                    tag = "calc_btn_sub",
                                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.weight(1f)
                                ) { updateEngine { inputOperator("-") } }
                            }

                            // Row 4: 1, 2, 3, +
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CalcKeyButton("1", "calc_btn_1", Modifier.weight(1f)) { updateEngine { inputDigit('1') } }
                                CalcKeyButton("2", "calc_btn_2", Modifier.weight(1f)) { updateEngine { inputDigit('2') } }
                                CalcKeyButton("3", "calc_btn_3", Modifier.weight(1f)) { updateEngine { inputDigit('3') } }
                                CalcKeyButton(
                                    label = "+",
                                    tag = "calc_btn_add",
                                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.weight(1f)
                                ) { updateEngine { inputOperator("+") } }
                            }

                            // Row 5: 0, ., ⌫, =
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CalcKeyButton("0", "calc_btn_0", Modifier.weight(1f)) { updateEngine { inputDigit('0') } }
                                CalcKeyButton(".", "calc_btn_dot", Modifier.weight(1f)) { updateEngine { inputDecimal() } }
                                CalcKeyButton(
                                    label = "⌫",
                                    tag = "calc_btn_backspace",
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.weight(1f)
                                ) { updateEngine { backspace() } }
                                CalcKeyButton(
                                    label = "=",
                                    tag = "calc_btn_eq",
                                    containerColor = MaterialTheme.colorScheme.primary,
                                    contentColor = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.weight(1f)
                                ) { updateEngine { evaluate() } }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CalcKeyButton(
    label: String,
    tag: String,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceVariant,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = containerColor,
            contentColor = contentColor
        ),
        contentPadding = PaddingValues(vertical = 12.dp),
        modifier = modifier
            .height(52.dp)
            .testTag(tag)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium.copy(
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp
            )
        )
    }
}
