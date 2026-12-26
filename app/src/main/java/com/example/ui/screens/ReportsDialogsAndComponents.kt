package com.example.ui.screens

import android.app.DatePickerDialog
import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.example.data.model.AccountEntity
import com.example.data.model.TransactionType
import com.example.ui.components.dialogMaxWidth
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs

// ==========================================
// CASH AUDIT DIALOG (جرد النقدية الفعلية ومقارنتها)
// ==========================================
@Composable
fun CashAuditDialog(
    expectedCash: Double,
    currency: String,
    onDismiss: () -> Unit
) {
    var actualCashInput by remember { mutableStateOf("") }
    val actualCash = com.example.util.UnitPolicy.parseNonNegativeAmountOrNull(
        normalizeArabicDigits(actualCashInput)
    )?.let { com.example.util.round2(it) }
    val actualCashError = if (actualCashInput.isNotBlank() && actualCash == null) {
        "صيغة المبلغ غير صالحة"
    } else null
    val difference = if (actualCash != null) com.example.util.round2(actualCash - com.example.util.round2(expectedCash)) else null

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth().dialogMaxWidth().padding(horizontal = 4.dp)
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.size(32.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.PriceCheck, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                            }
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "جرد النقدية الفعلية",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "إغلاق")
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Expected Cash Card
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            text = "المفروض يكون معايا (النقدية المتوقعة):",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = formatCurrency(expectedCash, currency),
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Actual Cash Input Field
                OutlinedTextField(
                    value = actualCashInput,
                    onValueChange = { actualCashInput = it },
                    label = { Text("الموجود فعلياً بالدرج / الخزينة ($currency) *") },
                    placeholder = { Text("مثال: 3200") },
                    isError = actualCashError != null,
                    supportingText = actualCashError?.let { err -> { Text(err) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth().testTag("actual_cash_input"),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp)
                )

                // Comparison & Difference Result
                if (difference != null) {
                    Spacer(modifier = Modifier.height(14.dp))
                    val diffAbs = abs(difference)
                    val isExact = diffAbs < 0.01
                    val isDeficit = difference < -0.01
                    val isSurplus = difference > 0.01

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = when {
                            isExact -> Color(0xFF2E7D32).copy(alpha = 0.12f)
                            isDeficit -> Color(0xFFD32F2F).copy(alpha = 0.12f)
                            else -> Color(0xFF0288D1).copy(alpha = 0.12f)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "الفرق بين المتوقع والفعلي:",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp
                                )
                                Text(
                                    text = "${if (difference > 0) "+" else ""}${formatCurrency(difference, currency)}",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 16.sp,
                                    color = when {
                                        isExact -> Color(0xFF2E7D32)
                                        isDeficit -> Color(0xFFD32F2F)
                                        else -> Color(0xFF0288D1)
                                    }
                                )
                            }

                            Spacer(modifier = Modifier.height(6.dp))

                            Text(
                                text = when {
                                    isExact -> "🟢 الرصيد الفعلي مطابق تماماً للرصيد المتوقع بناءً على الحركات المسجلة."
                                    isDeficit -> "يوجد فرق قدره ${formatCurrency(diffAbs, currency)} أقل من الرصيد المتوقع حسب الحركات المسجلة."
                                    else -> "يوجد فرق قدره ${formatCurrency(diffAbs, currency)} زيادة عن الرصيد المتوقع حسب الحركات المسجلة."
                                },
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))

                Button(
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("تم / إغلاق")
                }
            }
        }
    }
}

// ==========================================
// ADD PERSONAL TRANSACTION DIALOG (سحب شخصي / إيداع شخصي)
// ==========================================
@Composable
fun AddPersonalTransactionDialog(
    accounts: List<AccountEntity>,
    currency: String,
    onDismiss: () -> Unit,
    onConfirm: (TransactionType, Double, String, String, Long) -> Unit
) {
    val context = LocalContext.current
    var selectedType by remember { mutableStateOf(TransactionType.PERSONAL_WITHDRAWAL) }
    var amountInput by remember { mutableStateOf("") }
    var notesInput by remember { mutableStateOf("") }
    var selectedAccountId by remember { mutableStateOf(accounts.firstOrNull { it.isDefault }?.id ?: accounts.firstOrNull()?.id ?: "acc_cash") }
    var selectedDate by remember { mutableLongStateOf(System.currentTimeMillis()) }

    val amount = com.example.util.UnitPolicy.parseNonNegativeAmountOrNull(
        normalizeArabicDigits(amountInput)
    )?.let { com.example.util.round2(it) }
    val amountError = when {
        amountInput.isBlank() -> null
        amount == null -> "صيغة المبلغ غير صالحة"
        amount <= 0.0 -> "المبلغ يجب أن يكون أكبر من الصفر"
        else -> null
    }
    val isValid = amount != null && amount > 0.0
    val dateFormat = remember { SimpleDateFormat("yyyy/MM/dd", Locale.getDefault()) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth().dialogMaxWidth().padding(horizontal = 4.dp)
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "تسجيل حركة شخصية",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "إغلاق")
                    }
                }

                Text(
                    text = "سحب أو إيداع أموال خاصة بصاحب المشروع للفصل بين أموالك الخاصة ومال المشروع",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(14.dp))

                // Type Toggle (سحب شخصي vs إيداع شخصي)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = selectedType == TransactionType.PERSONAL_WITHDRAWAL,
                        onClick = { selectedType = TransactionType.PERSONAL_WITHDRAWAL },
                        label = { Text("👤 سحب شخصي (-)", fontWeight = FontWeight.Bold) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = Color(0xFFE65100).copy(alpha = 0.2f),
                            selectedLabelColor = Color(0xFFE65100)
                        ),
                        modifier = Modifier.weight(1f)
                    )

                    FilterChip(
                        selected = selectedType == TransactionType.PERSONAL_DEPOSIT,
                        onClick = { selectedType = TransactionType.PERSONAL_DEPOSIT },
                        label = { Text("👤 إيداع شخصي (+)", fontWeight = FontWeight.Bold) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = Color(0xFF0288D1).copy(alpha = 0.2f),
                            selectedLabelColor = Color(0xFF0288D1)
                        ),
                        modifier = Modifier.weight(1f)
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Amount
                OutlinedTextField(
                    value = amountInput,
                    onValueChange = { amountInput = it },
                    label = { Text("المبلغ ($currency) *") },
                    placeholder = { Text("مثال: 500") },
                    isError = amountError != null,
                    supportingText = amountError?.let { err -> { Text(err) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth().testTag("personal_tx_amount_input"),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp)
                )

                Spacer(modifier = Modifier.height(10.dp))

                // Date Picker Button
                OutlinedCard(
                    onClick = {
                        showDatePickerDialog(context, selectedDate) { selected ->
                            selectedDate = selected
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp).fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.CalendarToday, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("تاريخ الحركة:", style = MaterialTheme.typography.bodySmall)
                        }
                        Text(dateFormat.format(Date(selectedDate)), fontWeight = FontWeight.Bold)
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Note
                OutlinedTextField(
                    value = notesInput,
                    onValueChange = { notesInput = it },
                    label = { Text("ملاحظة (اختيارية)") },
                    placeholder = { Text(if (selectedType == TransactionType.PERSONAL_WITHDRAWAL) "مثال: مصروف شخصي للبيت" else "مثال: دعم سيولة نقدية") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp)
                )

                if (accounts.size > 1) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text("الحساب / الخزينة:", style = MaterialTheme.typography.labelSmall)
                    Spacer(modifier = Modifier.height(4.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(accounts, key = { it.id }, contentType = { "account" }) { acc ->
                            FilterChip(
                                selected = selectedAccountId == acc.id,
                                onClick = { selectedAccountId = acc.id },
                                label = { Text(acc.name, fontSize = 11.sp) }
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("إلغاء")
                    }

                    Button(
                        onClick = {
                            val validAmount = amount ?: return@Button
                            if (validAmount > 0.0) {
                                onConfirm(selectedType, validAmount, selectedAccountId, notesInput.trim(), selectedDate)
                            }
                        },
                        enabled = isValid,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (selectedType == TransactionType.PERSONAL_WITHDRAWAL) Color(0xFFE65100) else Color(0xFF0288D1)
                        ),
                        modifier = Modifier.weight(1.5f).testTag("save_personal_tx_button"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(if (selectedType == TransactionType.PERSONAL_WITHDRAWAL) "تأكيد السحب" else "تأكيد الإيداع")
                    }
                }
            }
        }
    }
}

// ==========================================
// EXPECTED CASH DETAILS BREAKDOWN DIALOG
// ==========================================
@Composable
fun ExpectedCashDetailsDialog(
    expectedCash: Double,
    cumInitialBalance: Double,
    cumSalesCash: Double,
    cumCustomerCollections: Double,
    cumOtherIncomes: Double,
    cumPersonalDeposits: Double,
    cumPurchasesCash: Double,
    cumExpensesCash: Double,
    cumSupplierPayments: Double,
    cumSaleRefunds: Double,
    cumPersonalWithdrawals: Double,
    currency: String,
    cumPurchaseReturnCollects: Double = 0.0,
    cumCustomerCreditPayouts: Double = 0.0,
    cumAdjustments: Double = 0.0,
    cumTransferIn: Double = 0.0,
    cumTransferOut: Double = 0.0,
    onDismiss: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.fillMaxWidth().dialogMaxWidth().fillMaxHeight(0.85f)
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("تفاصيل رصيد المشروع", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                        Text("كيف تم حساب (المفروض يكون معايا)", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "إغلاق")
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Header Card
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp).fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("الرصيد المتوقع الإجمالي:", fontWeight = FontWeight.Bold)
                                Text(
                                    formatCurrency(expectedCash, currency),
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 16.sp,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }

                    // Section: أموال دخلت (+)
                    item {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text("🟢 الأموال النقدية التي دخلت (+):", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = Color(0xFF2E7D32))
                    }

                    if (cumInitialBalance > 0) {
                        item {
                            CashBreakdownRow("رصيد بداية المشروع", "+${formatCurrency(cumInitialBalance, currency)}", Color(0xFF2E7D32))
                        }
                    }
                    item {
                        CashBreakdownRow("مبيعات نقدية محصلة", "+${formatCurrency(cumSalesCash, currency)}", Color(0xFF2E7D32))
                    }
                    if (cumCustomerCollections > 0) {
                        item {
                            CashBreakdownRow("تحصيلات ديون من العملاء", "+${formatCurrency(cumCustomerCollections, currency)}", Color(0xFF2E7D32))
                        }
                    }
                    if (cumPurchaseReturnCollects > 0) {
                        item {
                            CashBreakdownRow("تحصيلات مرتجعات المشتريات", "+${formatCurrency(cumPurchaseReturnCollects, currency)}", Color(0xFF2E7D32))
                        }
                    }
                    if (cumOtherIncomes > 0) {
                        item {
                            CashBreakdownRow("إيرادات نقدية أخرى", "+${formatCurrency(cumOtherIncomes, currency)}", Color(0xFF2E7D32))
                        }
                    }
                    if (cumPersonalDeposits > 0) {
                        item {
                            CashBreakdownRow("إيداعات شخصية لصاحب المشروع", "+${formatCurrency(cumPersonalDeposits, currency)}", Color(0xFF0288D1))
                        }
                    }

                    // Section: أموال خرجت (-)
                    item {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text("🔴 الأموال النقدية التي خرجت (-):", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = Color(0xFFD32F2F))
                    }

                    item {
                        CashBreakdownRow("مشتريات مدفوعة نقداً", "-${formatCurrency(cumPurchasesCash, currency)}", Color(0xFFD32F2F))
                    }
                    item {
                        CashBreakdownRow("مصروفات مدفوعة نقداً", "-${formatCurrency(cumExpensesCash, currency)}", Color(0xFFD32F2F))
                    }
                    if (cumSupplierPayments > 0) {
                        item {
                            CashBreakdownRow("مدفوعات سداد للموردين", "-${formatCurrency(cumSupplierPayments, currency)}", Color(0xFFD32F2F))
                        }
                    }
                    if (cumSaleRefunds > 0) {
                        item {
                            CashBreakdownRow("مرتجعات نقدية مستردة للعملاء", "-${formatCurrency(cumSaleRefunds, currency)}", Color(0xFFD32F2F))
                        }
                    }
                    if (cumCustomerCreditPayouts > 0) {
                        item {
                            CashBreakdownRow("صرف أرصدة دائنة للعملاء", "-${formatCurrency(cumCustomerCreditPayouts, currency)}", Color(0xFFD32F2F))
                        }
                    }
                    if (cumPersonalWithdrawals > 0) {
                        item {
                            CashBreakdownRow("سحوبات شخصية لصاحب المشروع", "-${formatCurrency(cumPersonalWithdrawals, currency)}", Color(0xFFE65100))
                        }
                    }

                    if (kotlin.math.abs(cumAdjustments) > 0.001) {
                        item {
                            Spacer(modifier = Modifier.height(6.dp))
                            Text("⚖️ تسويات وإلغاءات (صافي):", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = Color(0xFF455A64))
                        }
                        item {
                            val adjSign = if (cumAdjustments >= 0) "+" else "-"
                            val adjColor = if (cumAdjustments >= 0) Color(0xFF2E7D32) else Color(0xFFD32F2F)
                            CashBreakdownRow(
                                title = "إلغاءات فواتير وتسويات أرصدة",
                                amount = "$adjSign${formatCurrency(kotlin.math.abs(cumAdjustments), currency)}",
                                color = adjColor
                            )
                        }
                    }

                    if (cumTransferIn > 0.001 || cumTransferOut > 0.001) {
                        item {
                            CashBreakdownRow(
                                title = "تحويلات داخلية بين الحسابات (مستبعدة — صافيها صفر)",
                                amount = formatCurrency(cumTransferIn, currency),
                                color = Color(0xFF546E7A)
                            )
                        }
                    }

                    item {
                        Spacer(modifier = Modifier.height(6.dp))
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "ملاحظة: هذا الرصيد يحسب النقدية الفعلية فقط بما فيها الإلغاءات والتسويات، ويستبعد التحويلات الداخلية بين الحسابات لأن صافيها صفر، ولا يحسب الديون الآجلة أو المخزون ككاش.",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                Button(
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("إغلاق")
                }
            }
        }
    }
}

@Composable
fun CashReconciliationReasonDialog(
    reconciliation: com.example.util.CashReconciliationReport,
    currency: String,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("cash_reconciliation_reason_dialog"),
        title = {
            Text(
                text = if (reconciliation.isMatched) "تطابق النقدية ✓" else "سبب الفرق في مطابقة النقدية",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                CashBreakdownRow(
                    title = "مجموع أرصدة الحسابات الفعلي الآن",
                    amount = formatCurrency(reconciliation.actualAccountsBalance, currency),
                    color = MaterialTheme.colorScheme.primary
                )
                CashBreakdownRow(
                    title = "المفروض يكون معايا (حتى نهاية الفترة)",
                    amount = formatCurrency(reconciliation.periodExpectedCash, currency),
                    color = MaterialTheme.colorScheme.onSurface
                )
                CashBreakdownRow(
                    title = "المفروض يكون معايا (لكل الحركات حتى الآن)",
                    amount = formatCurrency(reconciliation.allTimeExpectedCash, currency),
                    color = MaterialTheme.colorScheme.onSurface
                )
                val diffSign = if (reconciliation.difference > 0) "+" else if (reconciliation.difference < 0) "-" else ""
                CashBreakdownRow(
                    title = "الفرق (الفعلي − المفروض)",
                    amount = "$diffSign${formatCurrency(kotlin.math.abs(reconciliation.difference), currency)}",
                    color = if (reconciliation.isMatched) Color(0xFF2E7D32) else Color(0xFFD32F2F)
                )
                if (reconciliation.transferIn > 0.001 || reconciliation.transferOut > 0.001) {
                    CashBreakdownRow(
                        title = "فحص التحويلات الداخلية (وارد − صادر)",
                        amount = formatCurrency(reconciliation.transferImbalance, currency),
                        color = if (kotlin.math.abs(reconciliation.transferImbalance) < 0.005) Color(0xFF2E7D32) else Color(0xFFD32F2F)
                    )
                }

                if (reconciliation.isMatched) {
                    Text(
                        text = "الرصيد الفعلي لمجموع الحسابات يطابق «المفروض يكون معايا» تماماً بدون أي فرق.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF2E7D32)
                    )
                } else {
                    reconciliation.reasons.forEach { reason ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFFFFF3E0),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "• $reason",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFFBF360C),
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) {
                Text("حسناً")
            }
        }
    )
}

@Composable
fun CashBreakdownRow(title: String, amount: String, color: Color) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(10.dp).fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(title, fontSize = 12.sp)
            Text(amount, fontWeight = FontWeight.Bold, fontSize = 13.sp, color = color)
        }
    }
}

@Composable
fun ReportSectionHeader(title: String) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.height(4.dp))
        Divider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
    }
}

@Composable
fun ReportMetricCard(
    title: String,
    value: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    iconColor: Color,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    isWarning: Boolean = false
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Surface(
                    shape = CircleShape,
                    color = iconColor.copy(alpha = 0.12f),
                    modifier = Modifier.size(28.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(icon, contentDescription = null, tint = iconColor, modifier = Modifier.size(16.dp))
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                fontSize = 17.sp,
                color = if (isWarning) Color(0xFFED6C02) else MaterialTheme.colorScheme.onSurface
            )

            if (subtitle != null) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 10.sp,
                    color = if (isWarning) Color(0xFFED6C02) else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

fun formatCurrency(amount: Double, currency: String): String {
    return String.format(Locale.US, "%,.2f %s", amount, currency)
}

fun formatQuantity(quantity: Double): String {
    return if (quantity % 1.0 == 0.0) {
        quantity.toLong().toString()
    } else {
        String.format(Locale.US, "%.2f", quantity).trimEnd('0').trimEnd('.')
    }
}

fun showDatePickerDialog(context: Context, initialDate: Long, onDateSelected: (Long) -> Unit) {
    val cal = Calendar.getInstance(com.example.domain.model.DateRangeHelper.CAIRO_TZ).apply { timeInMillis = initialDate }
    DatePickerDialog(
        context,
        { _, year, month, dayOfMonth ->
            val selected = Calendar.getInstance(com.example.domain.model.DateRangeHelper.CAIRO_TZ).apply {
                set(Calendar.YEAR, year)
                set(Calendar.MONTH, month)
                set(Calendar.DAY_OF_MONTH, dayOfMonth)
            }.timeInMillis
            onDateSelected(selected)
        },
        cal.get(Calendar.YEAR),
        cal.get(Calendar.MONTH),
        cal.get(Calendar.DAY_OF_MONTH)
    ).show()
}

@Composable
fun ExactProfitBreakdownDialog(
    grossSales: Double,
    returnsTotal: Double,
    netSales: Double,
    cogs: Double,
    grossProfit: Double,
    expenses: Double,
    otherIncomes: Double,
    damagedWriteOffLoss: Double = 0.0,
    netProfit: Double,
    hasMissingCost: Boolean,
    currency: String,
    periodLabel: String,
    onDismiss: () -> Unit
) {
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
                    Column {
                        Text("📊 تفاصيل حساب الربح الدقيق", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold))
                        Text("الفترة: $periodLabel", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = "إغلاق") }
                }

                Spacer(modifier = Modifier.height(10.dp))

                LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text("معادلة الحساب الدقيق:", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                                Text("صافي الربح = (المبيعات - المرتجعات) - تكلفة البضاعة المباعة (بعد رد المرتجع) + الإيرادات الأخرى - المصروفات التشغيلية - خسائر الهالك", fontSize = 11.sp)
                            }
                        }
                    }

                    item {
                        BreakdownRowItem(title = "1. إجمالي مبيعات الفواتير:", value = "+${formatCurrency(grossSales, currency)}", color = Color(0xFF2E7D32), subtitle = "إجمالي قيمة فواتير البيع المنشأة خلال الفترة")
                    }
                    item {
                        BreakdownRowItem(title = "2. المرتجعات المخصومة:", value = "-${formatCurrency(returnsTotal, currency)}", color = Color(0xFFE65100), subtitle = "قيمة المنتجات المسترجعة المردودة للعملاء")
                    }
                    item {
                        BreakdownRowItem(title = "3. صافي إيراد المبيعات:", value = formatCurrency(netSales, currency), color = MaterialTheme.colorScheme.primary, isBold = true, subtitle = "المبيعات الفعلية بعد استبعاد المرتجعات")
                    }
                    item {
                        BreakdownRowItem(title = "4. تكلفة البضاعة المباعة (COGS):", value = "-${formatCurrency(cogs, currency)}", color = Color(0xFFD32F2F), subtitle = "سعر شراء الأصناف المباعة (مع استبعاد تكلفة المرتجع)")
                    }
                    item {
                        BreakdownRowItem(title = "5. مجمل الربح التجاري:", value = formatCurrency(grossProfit, currency), color = if (grossProfit >= 0) Color(0xFF1B5E20) else Color(0xFFD32F2F), isBold = true, subtitle = "صافي المبيعات ناقص تكلفة البضاعة")
                    }
                    item {
                        BreakdownRowItem(title = "6. المصروفات التشغيلية:", value = "-${formatCurrency(expenses, currency)}", color = Color(0xFFD32F2F), subtitle = "إيجار، رواتب، فواتير، ومصروفات نثرية")
                    }
                    if (otherIncomes > 0) {
                        item {
                            BreakdownRowItem(title = "7. إيرادات أخرى:", value = "+${formatCurrency(otherIncomes, currency)}", color = Color(0xFF0288D1), subtitle = "إيرادات خارج نشاط البيع المباشر")
                        }
                    }
                    if (damagedWriteOffLoss > 0) {
                        item {
                            BreakdownRowItem(
                                title = "8. خسائر الهالك (بدون أثر نقدي):",
                                value = "-${formatCurrency(damagedWriteOffLoss, currency)}",
                                color = Color(0xFFC62828),
                                subtitle = "تكلفة الأصناف التي تم إعدامها فقط — لا تؤثر على الخزينة"
                            )
                        }
                    }
                    item {
                        Divider(modifier = Modifier.padding(vertical = 4.dp))
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (netProfit >= 0) Color(0xFFE8F5E9) else Color(0xFFFFEBEE),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp).fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column {
                                    Text("صافي الربح الدقيق للنشاط", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                                    Text(if (netProfit >= 0) "أرباح محققة للفترة" else "خسائر مسجلة للفترة", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Text(
                                    text = formatCurrency(netProfit, currency),
                                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                                    color = if (netProfit >= 0) Color(0xFF1B5E20) else Color(0xFFD32F2F)
                                )
                            }
                        }
                    }
                    if (hasMissingCost) {
                        item {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = Color(0xFFFFF3E0),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.Warning, contentDescription = null, tint = Color(0xFFE65100), modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("ملاحظة: بعض الأصناف المباعة ليس لها سعر شراء مسجل في كارت الصنف، مما قد يجعل الربح أعلى من الواقع حتى يتم تسجيل سعر الشراء.", fontSize = 11.sp, color = Color(0xFFE65100))
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                Button(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
                    Text("إغلاق")
                }
            }
        }
    }
}

@Composable
fun BreakdownRowItem(
    title: String,
    value: String,
    color: Color,
    subtitle: String,
    isBold: Boolean = false
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)),
        shape = RoundedCornerShape(10.dp)
    ) {
        Row(
            modifier = Modifier.padding(12.dp).fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, fontWeight = if (isBold) FontWeight.Bold else FontWeight.SemiBold, fontSize = 13.sp)
                Text(subtitle, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(value, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = color)
        }
    }
}

fun formatAmount(amount: Double): String {
    return if (amount % 1.0 == 0.0) {
        amount.toLong().toString()
    } else {
        String.format(Locale.US, "%.2f", amount)
    }
}
