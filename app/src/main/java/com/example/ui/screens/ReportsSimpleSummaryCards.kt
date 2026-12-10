package com.example.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.domain.model.UnifiedFinancialReport
import com.example.ui.CapitalSnapshot

enum class SimpleSummaryHelpTopic(val title: String, val explanation: String) {
    SALES(
        title = "كيف يُحسب «بعت بكام»؟",
        explanation = "هو صافي مبيعاتك الفعلية خلال الفترة المختارة (إجمالي فواتير البيع بعد خصم أي مرتجعات مبيعات في نفس الفترة)."
    ),
    PROFIT(
        title = "كيف يُحسب «كسبت كام»؟",
        explanation = "صافي الربح = ربح البيع (سعر البيع ناقص تكلفة شراء البضاعة المباعة والخامات المستهلكة) ناقص المصروفات زائد الإيرادات الأخرى خلال الفترة."
    ),
    EXPENSES(
        title = "كيف يُحسب «صرفت كام»؟",
        explanation = "مجموع كل مصروفات المحل المسجلة في الفترة المختارة (مثل الإيجار، الكهرباء، اليوميات، والشحن)، مرتبة حسب أعلى البنود."
    ),
    CAPITAL(
        title = "كيف يُحسب «رأس مالي دلوقتي»؟",
        explanation = "رأس مال المشروع الحالي = الفلوس الموجودة في الخزن والحسابات + قيمة البضاعة والخامات في المخزن بسعر الشراء + المبالغ المستحقة لك عند العملاء + سلف الموردين − المبالغ المستحقة عليك للموردين − الأرصدة الدائنة للعملاء."
    ),
    INVENTORY(
        title = "كيف يُحسب تقييم المخزون والربح المتوقع؟",
        explanation = "تكلفة المخزون تشمل كل الأصناف والخامات المتوفرة (بكمية أكبر من صفر) مضروبة في سعر الشراء.\nأما قيمة المخزون بسعر البيع والربح المتوقع فيُحسبان للمنتجات القابلة للبيع (PRODUCT) فقط بدون الخامات."
    )
}

fun buildSimpleSummaryShareText(
    periodLabel: String,
    report: UnifiedFinancialReport?,
    capitalSnapshot: CapitalSnapshot?,
    topExpenses: List<Pair<String, Double>>,
    currency: String
): String {
    return buildString {
        appendLine("📊 *ملخص المتجر البسيط*")
        appendLine("📅 الفترة: $periodLabel")
        appendLine("━━━━━━━━━━━━━━")
        if (report != null) {
            appendLine("💰 *بعت بكام:* ${formatCurrency(report.netSales, currency)} (${report.invoiceCount} فاتورة)")
            appendLine("📈 *كسبت كام:* ${formatCurrency(report.netProfit, currency)}")
            appendLine("   • ربح البيع ${formatCurrency(report.grossProfit, currency)} − المصروفات ${formatCurrency(report.expensesTotal, currency)} + إيرادات أخرى ${formatCurrency(report.otherIncomeTotal, currency)}")
            appendLine("💸 *صرفت كام:* ${formatCurrency(report.expensesTotal, currency)}")
            if (topExpenses.isNotEmpty()) {
                val topStr = topExpenses.take(3).joinToString(" ، ") { "${it.first}: ${formatCurrency(it.second, currency)}" }
                appendLine("   • أعلى البنود: $topStr")
            }
        } else {
            appendLine("💰 *بعت بكام:* —")
            appendLine("📈 *كسبت كام:* —")
            appendLine("💸 *صرفت كام:* —")
        }
        appendLine("━━━━━━━━━━━━━━")
        if (capitalSnapshot != null) {
            appendLine("🏦 *رأس مالي دلوقتي:* ${formatCurrency(capitalSnapshot.capital, currency)}")
            appendLine("   + فلوس في الخزن والحسابات: ${formatCurrency(capitalSnapshot.cash, currency)}")
            appendLine("   + بضاعة في المخزن (بسعر الشراء): ${formatCurrency(capitalSnapshot.inventoryCost, currency)}")
            appendLine("   + لي عند العملاء: ${formatCurrency(capitalSnapshot.receivables, currency)}")
            if (capitalSnapshot.supplierAdvances > 0.0) {
                appendLine("   + سلف عند الموردين: ${formatCurrency(capitalSnapshot.supplierAdvances, currency)}")
            }
            appendLine("   − عليّ للموردين: ${formatCurrency(capitalSnapshot.payables, currency)}")
            if (capitalSnapshot.customerCredits > 0.0) {
                appendLine("   − رصيد دائن للعملاء: ${formatCurrency(capitalSnapshot.customerCredits, currency)}")
            }
            appendLine("━━━━━━━━━━━━━━")
            appendLine("📦 *المخزون:*")
            appendLine("   • تكلفة المخزون (بسعر الشراء): ${formatCurrency(capitalSnapshot.inventoryCost, currency)}")
            appendLine("   • قيمة المخزون (بسعر البيع): ${formatCurrency(capitalSnapshot.inventoryRetail, currency)}")
            appendLine("   • الربح المتوقع لو بعت المخزون كله: ${formatCurrency(capitalSnapshot.expectedInventoryProfit, currency)} (${formatAmount(capitalSnapshot.expectedMarginPercent)}%)")
            appendLine("   • الأصناف المتوفرة: ${capitalSnapshot.itemsCount} صنف، ${formatQuantity(capitalSnapshot.totalUnits)} قطعة")
        } else {
            appendLine("🏦 *رأس مالي دلوقتي:* —")
            appendLine("📦 *المخزون:* —")
        }
    }.trim()
}

@Composable
private fun SimpleSummaryHelpButton(
    contentDescription: String,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
        modifier = Modifier.size(28.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = "؟",
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
fun SimpleSummarySalesCard(
    isLoaded: Boolean,
    netSales: Double,
    invoiceCount: Int,
    currency: String,
    onHelpClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                        modifier = Modifier.size(34.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Default.PointOfSale,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "بعت بكام",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                }
                SimpleSummaryHelpButton(
                    contentDescription = "شرح بعت بكام",
                    onClick = onHelpClick
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = if (isLoaded) formatCurrency(netSales, currency) else "—",
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.primary
            )

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = if (isLoaded) "$invoiceCount فاتورة" else "—",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun SimpleSummaryProfitCard(
    isLoaded: Boolean,
    netProfit: Double,
    grossProfit: Double,
    expensesTotal: Double,
    otherIncomeTotal: Double,
    currency: String,
    onHelpClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val profitColor = if (!isLoaded) {
        MaterialTheme.colorScheme.onSurface
    } else if (netProfit >= 0.0) {
        Color(0xFF2E7D32)
    } else {
        Color(0xFFD32F2F)
    }

    Card(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = CircleShape,
                        color = profitColor.copy(alpha = 0.12f),
                        modifier = Modifier.size(34.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (!isLoaded || netProfit >= 0.0) Icons.Default.TrendingUp else Icons.Default.TrendingDown,
                                contentDescription = null,
                                tint = profitColor,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "كسبت كام",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                }
                SimpleSummaryHelpButton(
                    contentDescription = "شرح كسبت كام",
                    onClick = onHelpClick
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = if (isLoaded) formatCurrency(netProfit, currency) else "—",
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = profitColor
            )

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = if (isLoaded) {
                    "ربح البيع ${formatCurrency(grossProfit, currency)} − المصروفات ${formatCurrency(expensesTotal, currency)} + إيرادات أخرى ${formatCurrency(otherIncomeTotal, currency)}"
                } else {
                    "—"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun SimpleSummaryExpensesCard(
    isLoaded: Boolean,
    expensesTotal: Double,
    topCategories: List<Pair<String, Double>>,
    currency: String,
    onHelpClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val expenseColor = Color(0xFFD32F2F)
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = CircleShape,
                        color = expenseColor.copy(alpha = 0.12f),
                        modifier = Modifier.size(34.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Default.MoneyOff,
                                contentDescription = null,
                                tint = expenseColor,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "صرفت كام",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                }
                SimpleSummaryHelpButton(
                    contentDescription = "شرح صرفت كام",
                    onClick = onHelpClick
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = if (isLoaded) formatCurrency(expensesTotal, currency) else "—",
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = expenseColor
            )

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = when {
                    !isLoaded -> "—"
                    topCategories.isEmpty() -> "لا توجد مصروفات مسجلة في هذه الفترة"
                    else -> topCategories.joinToString(" • ") { "${it.first}: ${formatCurrency(it.second, currency)}" }
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun SimpleSummaryCapitalCard(
    snapshot: CapitalSnapshot?,
    currency: String,
    onHelpClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isLoaded = snapshot != null
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = CircleShape,
                        color = Color(0xFF0288D1).copy(alpha = 0.12f),
                        modifier = Modifier.size(34.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Default.AccountBalanceWallet,
                                contentDescription = null,
                                tint = Color(0xFF0288D1),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "رأس مالي دلوقتي",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                }
                SimpleSummaryHelpButton(
                    contentDescription = "شرح رأس مالي دلوقتي",
                    onClick = onHelpClick
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = if (isLoaded) formatCurrency(snapshot!!.capital, currency) else "—",
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = Color(0xFF0288D1)
            )

            Spacer(modifier = Modifier.height(10.dp))
            Divider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Spacer(modifier = Modifier.height(8.dp))

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SimpleSummaryBreakdownRow(
                    label = "+ فلوس في الخزن والحسابات",
                    value = if (isLoaded) formatCurrency(snapshot!!.cash, currency) else "—",
                    valueColor = Color(0xFF2E7D32)
                )
                SimpleSummaryBreakdownRow(
                    label = "+ بضاعة في المخزن (بسعر الشراء)",
                    value = if (isLoaded) formatCurrency(snapshot!!.inventoryCost, currency) else "—",
                    valueColor = Color(0xFF2E7D32)
                )
                SimpleSummaryBreakdownRow(
                    label = "+ لي عند العملاء",
                    value = if (isLoaded) formatCurrency(snapshot!!.receivables, currency) else "—",
                    valueColor = Color(0xFF0288D1)
                )
                if (isLoaded && snapshot!!.supplierAdvances > 0.0) {
                    SimpleSummaryBreakdownRow(
                        label = "+ سلف عند الموردين",
                        value = formatCurrency(snapshot.supplierAdvances, currency),
                        valueColor = Color(0xFF0288D1)
                    )
                }
                SimpleSummaryBreakdownRow(
                    label = "− عليّ للموردين",
                    value = if (isLoaded) formatCurrency(snapshot!!.payables, currency) else "—",
                    valueColor = Color(0xFFE65100)
                )
                if (isLoaded && snapshot!!.customerCredits > 0.0) {
                    SimpleSummaryBreakdownRow(
                        label = "− رصيد دائن للعملاء",
                        value = formatCurrency(snapshot.customerCredits, currency),
                        valueColor = Color(0xFFE65100)
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = "رأس المال = فلوس + بضاعة بسعر الشراء + لي عند العملاء − عليّ للموردين",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun SimpleSummaryInventoryCard(
    snapshot: CapitalSnapshot?,
    currency: String,
    onHelpClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isLoaded = snapshot != null
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = CircleShape,
                        color = Color(0xFF2E7D32).copy(alpha = 0.12f),
                        modifier = Modifier.size(34.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Default.Inventory2,
                                contentDescription = null,
                                tint = Color(0xFF2E7D32),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "المخزون",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                    )
                }
                SimpleSummaryHelpButton(
                    contentDescription = "شرح المخزون",
                    onClick = onHelpClick
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SimpleSummaryBreakdownRow(
                    label = "تكلفة المخزون (بسعر الشراء)",
                    value = if (isLoaded) formatCurrency(snapshot!!.inventoryCost, currency) else "—",
                    valueColor = MaterialTheme.colorScheme.onSurface
                )
                SimpleSummaryBreakdownRow(
                    label = "قيمة المخزون (بسعر البيع)",
                    value = if (isLoaded) formatCurrency(snapshot!!.inventoryRetail, currency) else "—",
                    valueColor = MaterialTheme.colorScheme.primary
                )
                SimpleSummaryBreakdownRow(
                    label = "الربح المتوقع لو بعت المخزون كله",
                    value = if (isLoaded) {
                        "${formatCurrency(snapshot!!.expectedInventoryProfit, currency)} (${formatAmount(snapshot.expectedMarginPercent)}%)"
                    } else {
                        "—"
                    },
                    valueColor = Color(0xFF2E7D32)
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = if (isLoaded) {
                    "${snapshot!!.itemsCount} صنف، ${formatQuantity(snapshot.totalUnits)} قطعة"
                } else {
                    "—"
                },
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (isLoaded && (snapshot!!.missingCostCount > 0 || snapshot.negativeStockCount > 0)) {
                Spacer(modifier = Modifier.height(8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (snapshot.missingCostCount > 0) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFFED6C02).copy(alpha = 0.12f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Default.Warning,
                                    contentDescription = null,
                                    tint = Color(0xFFED6C02),
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "${snapshot.missingCostCount} صنف بدون سعر شراء — الربح المتوقع تقديري",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color(0xFFED6C02)
                                )
                            }
                        }
                    }

                    if (snapshot.negativeStockCount > 0) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFFD32F2F).copy(alpha = 0.12f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Default.ErrorOutline,
                                    contentDescription = null,
                                    tint = Color(0xFFD32F2F),
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "${snapshot.negativeStockCount} صنف مخزونه بالسالب",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color(0xFFD32F2F)
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = "الخامات تُحسب في التكلفة فقط",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SimpleSummaryBreakdownRow(
    label: String,
    value: String,
    valueColor: Color
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
            color = valueColor
        )
    }
}
