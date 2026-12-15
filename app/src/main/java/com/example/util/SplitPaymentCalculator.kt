package com.example.util

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

data class SalePaymentLine(
    val method: String,
    val accountId: String?,
    val amount: Double,
    val tenderedAmount: Double? = null
)

data class SalePaymentBreakdownItem(
    val method: String,
    val accountId: String?,
    val accountName: String,
    val amount: Double
)

data class SaleRefundAllocation(
    val accountId: String,
    val accountName: String = "",
    val method: String = "",
    val amount: Double
)

data class NormalizedSplitPayment(
    val paidLines: List<SalePaymentLine>,
    val explicitCreditAmount: Double,
    val totalPaid: Double,
    val remainingAmount: Double,
    val effectivePaymentMethod: String,
    val primaryAccountId: String?,
    val totalCashChangeDue: Double
)

data class PaymentMethodReportRow(
    val method: String,
    val totalAmount: Double,
    val count: Int
)

/**
 * Pure calculator and serializer for Split Payments (الدفع المقسّم) and proportional refunds.
 * Uses BigDecimal / round2 everywhere so sums match penny-to-penny.
 */
object SplitPaymentCalculator {

    const val MIXED_PAYMENT_LABEL = "مختلط"
    const val CREDIT_METHOD_LABEL = "آجل (مديونية)"
    private const val METHOD_MARKER = "| الطريقة: "

    fun isCreditMethod(method: String): Boolean {
        val m = method.trim()
        return m == "آجل" || m == CREDIT_METHOD_LABEL || m.startsWith("آجل")
    }

    fun isCashMethod(method: String): Boolean {
        val m = method.trim()
        return m == "نقدي" || m.equals("CASH", ignoreCase = true)
    }

    fun validateAndNormalize(
        lines: List<SalePaymentLine>,
        finalAmount: Double
    ): NormalizedSplitPayment {
        if (lines.isEmpty()) {
            throw IllegalArgumentException("يجب إدخال سطر دفع واحد على الأقل")
        }
        val roundedFinal = round2(finalAmount)
        if (roundedFinal < 0.0) {
            throw IllegalArgumentException("إجمالي الفاتورة لا يمكن أن يكون سالباً")
        }

        val normalizedPaid = mutableListOf<SalePaymentLine>()
        var explicitCreditTotal = 0.0
        var totalCashChangeDue = 0.0

        for (rawLine in lines) {
            val cleanMethod = rawLine.method.trim().ifBlank { "نقدي" }
            val roundedAmount = round2(rawLine.amount)
            if (roundedAmount <= 0.0) {
                throw IllegalArgumentException("مبلغ سطر الدفع ($cleanMethod) يجب أن يكون أكبر من الصفر")
            }

            if (isCreditMethod(cleanMethod)) {
                explicitCreditTotal = round2(explicitCreditTotal + roundedAmount)
            } else {
                val accId = rawLine.accountId?.trim().orEmpty()
                if (accId.isEmpty()) {
                    throw IllegalArgumentException("يجب تحديد الخزينة أو الحساب لسطر الدفع ($cleanMethod)")
                }
                val tendered = rawLine.tenderedAmount?.let { round2(it) }
                if (tendered != null) {
                    if (tendered < 0.0) {
                        throw IllegalArgumentException("المبلغ المستلم لسطر الدفع ($cleanMethod) لا يمكن أن يكون سالباً")
                    }
                    if (isCashMethod(cleanMethod) && tendered > roundedAmount) {
                        totalCashChangeDue = round2(totalCashChangeDue + round2(tendered - roundedAmount))
                    }
                }
                normalizedPaid.add(
                    SalePaymentLine(
                        method = cleanMethod,
                        accountId = accId,
                        amount = roundedAmount,
                        tenderedAmount = tendered
                    )
                )
            }
        }

        val totalPaid = sumMoney(normalizedPaid.map { it.amount })
        val totalDeclared = round2(totalPaid + explicitCreditTotal)

        if (totalPaid > roundedFinal + 0.0001) {
            throw IllegalArgumentException("مجموع الدفعات ($totalPaid) أكبر من إجمالي الفاتورة ($roundedFinal)")
        }
        if (totalDeclared > roundedFinal + 0.0001) {
            throw IllegalArgumentException("مجموع سطور الدفع والآجل ($totalDeclared) أكبر من إجمالي الفاتورة ($roundedFinal)")
        }

        val remaining = round2((roundedFinal - totalPaid).coerceAtLeast(0.0))
        if (round2(totalPaid + remaining) != roundedFinal) {
            throw IllegalArgumentException("مجموع المدفوع ($totalPaid) والمتبقي ($remaining) لا يطابق الإجمالي ($roundedFinal)")
        }

        // Compatibility primaryAccountId: account with the largest single paid line (or largest aggregated account)
        val primaryAccountId = normalizedPaid
            .groupBy { it.accountId!! }
            .maxByOrNull { (_, accLines) -> sumMoney(accLines.map { it.amount }) }
            ?.key

        val hasMultipleLines = lines.size > 1 || normalizedPaid.size > 1
        val effectiveMethod = when {
            hasMultipleLines -> MIXED_PAYMENT_LABEL
            normalizedPaid.isEmpty() -> CREDIT_METHOD_LABEL
            remaining > 0.001 -> "${normalizedPaid.first().method} (متبقي آجل)"
            else -> normalizedPaid.first().method
        }

        return NormalizedSplitPayment(
            paidLines = normalizedPaid,
            explicitCreditAmount = explicitCreditTotal,
            totalPaid = totalPaid,
            remainingAmount = remaining,
            effectivePaymentMethod = effectiveMethod,
            primaryAccountId = primaryAccountId,
            totalCashChangeDue = totalCashChangeDue
        )
    }

    fun formatSalePaymentNote(
        invoiceNumber: Long,
        method: String,
        customerName: String
    ): String {
        val cleanMethod = method.trim().ifBlank { "نقدي" }
        val cleanCustomer = customerName.trim().ifBlank { "عميل نقدي" }
        return "تحصيل فاتورة بيع رقم $invoiceNumber $METHOD_MARKER$cleanMethod | العميل: $cleanCustomer"
    }

    /**
     * Extracts ONLY an explicitly tagged payment method from `notes` (`| الطريقة: ...`).
     * Returns empty string when no explicit marker is present (used for migration backfill,
     * legacy sync/backup decoding, and non-sale transaction types).
     */
    fun extractExplicitMethodFromNote(notes: String): String {
        val markerIdx = notes.indexOf(METHOD_MARKER)
        if (markerIdx >= 0) {
            val afterMarker = notes.substring(markerIdx + METHOD_MARKER.length)
            val endIdx = afterMarker.indexOf('|')
            val extracted = (if (endIdx >= 0) afterMarker.substring(0, endIdx) else afterMarker).trim()
            if (extracted.isNotEmpty()) return extracted
        }
        return ""
    }

    /**
     * Resolves a transaction's payment method prioritizing the dedicated `paymentMethod` column,
     * falling back to legacy `notes` / [fallbackMethod] ONLY when the column is blank.
     */
    fun resolveTransactionPaymentMethod(
        paymentMethodColumn: String,
        notes: String,
        fallbackMethod: String = "نقدي"
    ): String {
        val explicitCol = paymentMethodColumn.trim()
        if (explicitCol.isNotEmpty()) return explicitCol
        return extractPaymentMethodFromNote(notes = notes, fallbackMethod = fallbackMethod)
    }

    fun cleanSingleMethodLabel(rawMethod: String, defaultIfBlank: String = "نقدي"): String {
        val clean = rawMethod
            .replace("(متبقي آجل)", "")
            .trim()
        return if (clean.isBlank() || clean == MIXED_PAYMENT_LABEL || isCreditMethod(clean)) {
            defaultIfBlank
        } else {
            clean
        }
    }

    fun extractPaymentMethodFromNote(notes: String, fallbackMethod: String = "نقدي"): String {
        val explicit = extractExplicitMethodFromNote(notes)
        if (explicit.isNotEmpty()) return explicit
        return cleanSingleMethodLabel(fallbackMethod, defaultIfBlank = "نقدي")
    }

    /**
     * Proportionally distributes [cashToCustomer] across [originalPaidLines] grouped by accountId.
     * Any rounding remainder (e.g., 0.01) is assigned to the last account so the sum equals
     * round2(cashToCustomer) exactly.
     */
    fun allocateProportionalRefund(
        cashToCustomer: Double,
        originalPaidLines: List<SalePaymentBreakdownItem>
    ): List<SaleRefundAllocation> {
        val target = round2(cashToCustomer)
        if (target <= 0.0) return emptyList()

        // Preserve insertion order while aggregating multiple lines on the same account
        val grouped = LinkedHashMap<String, SalePaymentBreakdownItem>()
        for (line in originalPaidLines) {
            val accId = line.accountId?.trim().orEmpty()
            val amt = round2(line.amount)
            if (accId.isEmpty() || amt <= 0.0) continue
            val existing = grouped[accId]
            if (existing == null) {
                grouped[accId] = line.copy(accountId = accId, amount = amt)
            } else {
                grouped[accId] = existing.copy(amount = round2(existing.amount + amt))
            }
        }

        val entries = grouped.values.toList()
        if (entries.isEmpty()) return emptyList()
        if (entries.size == 1) {
            val only = entries.first()
            return listOf(
                SaleRefundAllocation(
                    accountId = only.accountId!!,
                    accountName = only.accountName,
                    method = only.method,
                    amount = target
                )
            )
        }

        val totalOriginal = sumMoney(entries.map { it.amount })
        if (totalOriginal <= 0.0) return emptyList()

        val targetBd = BigDecimal.valueOf(target)
        val totalOrigBd = BigDecimal.valueOf(totalOriginal)
        var allocatedSoFar = BigDecimal.ZERO
        val results = mutableListOf<SaleRefundAllocation>()

        for (i in entries.indices) {
            val entry = entries[i]
            val shareBd = if (i == entries.lastIndex) {
                targetBd.subtract(allocatedSoFar).setScale(2, RoundingMode.HALF_UP)
            } else {
                targetBd
                    .multiply(BigDecimal.valueOf(entry.amount))
                    .divide(totalOrigBd, 2, RoundingMode.HALF_UP)
            }
            val safeShare = if (shareBd < BigDecimal.ZERO) BigDecimal.ZERO else shareBd
            allocatedSoFar = allocatedSoFar.add(safeShare)
            val amtDouble = safeShare.toDouble().let { if (it == 0.0) 0.0 else it }
            if (amtDouble > 0.0) {
                results.add(
                    SaleRefundAllocation(
                        accountId = entry.accountId!!,
                        accountName = entry.accountName,
                        method = entry.method,
                        amount = amtDouble
                    )
                )
            }
        }

        // Guard against edge-case rounding residual if last item was rounded to 0
        val actualSum = sumMoney(results.map { it.amount })
        val diff = round2(target - actualSum)
        if (kotlin.math.abs(diff) >= 0.005 && results.isNotEmpty()) {
            val lastIdx = results.lastIndex
            val adjusted = round2((results[lastIdx].amount + diff).coerceAtLeast(0.0))
            results[lastIdx] = results[lastIdx].copy(amount = adjusted)
        }

        return results.filter { it.amount > 0.0 }
    }

    fun formatPaymentBreakdownForWhatsApp(
        lines: List<SalePaymentBreakdownItem>,
        remainingAmount: Double,
        currency: String
    ): String {
        val parts = mutableListOf<String>()
        for (line in lines) {
            val accSuffix = if (line.accountName.isNotBlank()) " (${line.accountName})" else ""
            parts.add("• ${line.method}$accSuffix: ${String.format(Locale.US, "%.2f", line.amount)} $currency")
        }
        val roundedRem = round2(remainingAmount)
        if (roundedRem > 0.001) {
            parts.add("• آجل (متبقي): ${String.format(Locale.US, "%.2f", roundedRem)} $currency")
        }
        return parts.joinToString("\n")
    }
}
