package com.example.util

import com.example.data.model.CustomerEntity
import com.example.data.model.SaleEntity
import com.example.data.model.StoreSettingsEntity
import java.util.Locale

enum class DebtAgingBucket(val labelAr: String) {
    DAYS_0_30("0 - 30 يوم"),
    DAYS_31_60("31 - 60 يوم"),
    DAYS_61_90("61 - 90 يوم"),
    DAYS_OVER_90("أكثر من 90 يوم")
}

data class DebtAgingItem(
    val sale: SaleEntity,
    val openAmount: Double,
    val ageDays: Int,
    val bucket: DebtAgingBucket,
    val isOverdue: Boolean,
    val overdueDays: Int
)

data class DebtAgingSummary(
    val bucket0To30: Double = 0.0,
    val bucket31To60: Double = 0.0,
    val bucket61To90: Double = 0.0,
    val bucketOver90: Double = 0.0,
    val total: Double = 0.0,
    val count0To30: Int = 0,
    val count31To60: Int = 0,
    val count61To90: Int = 0,
    val countOver90: Int = 0,
    val overdueTotal: Double = 0.0,
    val overdueCount: Int = 0,
    val items: List<DebtAgingItem> = emptyList()
)

data class DuplicateCustomerGroup(
    val normalizedPhone: String,
    val displayPhone: String,
    val customers: List<CustomerEntity>
)

object CustomerAccountUtils {
    const val MILLIS_PER_DAY = 86_400_000L

    /**
     * Computes dueDate for a credit invoice when customer has creditDays > 0 and remainingAmount > 0.
     */
    fun computeDueDate(createdAt: Long, creditDays: Int, remainingAmount: Double): Long? {
        if (creditDays <= 0 || round2(remainingAmount) <= 0.005) return null
        return createdAt + creditDays.toLong() * MILLIS_PER_DAY
    }

    fun effectiveOpenRemaining(sale: SaleEntity): Double =
        round2(maxOf(0.0, sale.remainingAmount - sale.debtOffsetAmount))

    /**
     * Returns positive number of overdue days when a credit invoice has an explicit dueDate in the past.
     * Returns 0 if not overdue or no dueDate set.
     */
    fun daysOverdue(sale: SaleEntity, nowMs: Long = System.currentTimeMillis()): Int {
        if (effectiveOpenRemaining(sale) <= 0.005) return 0
        return daysOverdueFromDueDate(sale.dueDate, nowMs)
    }

    fun daysOverdueFromDueDate(dueDate: Long?, nowMs: Long = System.currentTimeMillis()): Int {
        if (dueDate == null || nowMs <= dueDate) return 0
        val diffDays = ((nowMs - dueDate) / MILLIS_PER_DAY).toInt()
        return diffDays.coerceAtLeast(1)
    }

    /**
     * Computes Debt Aging across open invoices using `(dueDate ?: createdAt)` so legacy invoices
     * without `dueDate` fall back gracefully to `createdAt`.
     */
    fun computeDebtAging(
        openSales: List<SaleEntity>,
        nowMs: Long = System.currentTimeMillis()
    ): DebtAgingSummary {
        var b0 = 0.0
        var b31 = 0.0
        var b61 = 0.0
        var b90 = 0.0
        var c0 = 0
        var c31 = 0
        var c61 = 0
        var c90 = 0
        var overdueTotal = 0.0
        var overdueCount = 0
        val items = mutableListOf<DebtAgingItem>()

        for (sale in openSales) {
            val openAmt = effectiveOpenRemaining(sale)
            if (openAmt <= 0.005) continue
            val referenceDate = sale.dueDate ?: sale.createdAt
            val ageDays = if (nowMs > referenceDate) {
                ((nowMs - referenceDate) / MILLIS_PER_DAY).toInt()
            } else {
                0
            }
            val bucket = when {
                ageDays <= 30 -> DebtAgingBucket.DAYS_0_30
                ageDays <= 60 -> DebtAgingBucket.DAYS_31_60
                ageDays <= 90 -> DebtAgingBucket.DAYS_61_90
                else -> DebtAgingBucket.DAYS_OVER_90
            }
            when (bucket) {
                DebtAgingBucket.DAYS_0_30 -> { b0 = round2(b0 + openAmt); c0++ }
                DebtAgingBucket.DAYS_31_60 -> { b31 = round2(b31 + openAmt); c31++ }
                DebtAgingBucket.DAYS_61_90 -> { b61 = round2(b61 + openAmt); c61++ }
                DebtAgingBucket.DAYS_OVER_90 -> { b90 = round2(b90 + openAmt); c90++ }
            }
            val odDays = daysOverdue(sale, nowMs)
            val isOverdue = odDays > 0
            if (isOverdue) {
                overdueTotal = round2(overdueTotal + openAmt)
                overdueCount++
            }
            items.add(
                DebtAgingItem(
                    sale = sale,
                    openAmount = openAmt,
                    ageDays = ageDays,
                    bucket = bucket,
                    isOverdue = isOverdue,
                    overdueDays = odDays
                )
            )
        }

        val total = round2(b0 + b31 + b61 + b90)
        return DebtAgingSummary(
            bucket0To30 = b0,
            bucket31To60 = b31,
            bucket61To90 = b61,
            bucketOver90 = b90,
            total = total,
            count0To30 = c0,
            count31To60 = c31,
            count61To90 = c61,
            countOver90 = c90,
            overdueTotal = overdueTotal,
            overdueCount = overdueCount,
            items = items.sortedByDescending { it.ageDays }
        )
    }

    /**
     * Renders the editable WhatsApp payment reminder template with placeholders:
     * `{الاسم}`, `{المبلغ}`, `{العملة}`, `{المتجر}`, `{أقدم_فاتورة}`.
     */
    fun formatPaymentReminderMessage(
        template: String?,
        customerName: String,
        dueAmount: Double,
        currency: String,
        storeName: String,
        oldestOverdueInvoiceNumber: Long? = null,
        oldestOverdueDays: Int = 0
    ): String {
        val effectiveTemplate = template?.trim().takeIf { !it.isNullOrEmpty() }
            ?: StoreSettingsEntity.DEFAULT_WHATSAPP_PAYMENT_REMINDER_TEMPLATE
        val formattedAmount = String.format(Locale.US, "%,.2f", round2(dueAmount))
        val oldestInvoiceLabel = if (oldestOverdueInvoiceNumber != null) {
            val invNum = InvoiceNumbering.format(oldestOverdueInvoiceNumber)
            if (oldestOverdueDays > 0) "#$invNum (متأخرة $oldestOverdueDays يوم)" else "#$invNum"
        } else {
            "غير محددة"
        }
        return effectiveTemplate
            .replace("{الاسم}", customerName.ifBlank { "عميلنا العزيز" })
            .replace("{المبلغ}", formattedAmount)
            .replace("{العملة}", currency.ifBlank { "ج.م" })
            .replace("{المتجر}", storeName.ifBlank { "متجري" })
            .replace("{أقدم_فاتورة}", oldestInvoiceLabel)
    }

    /**
     * Finds groups of active customers sharing the same normalized phone number.
     */
    fun findDuplicateCustomerGroups(
        customers: List<CustomerEntity>,
        defaultCountryCode: String = PhoneNumberFormatter.DEFAULT_COUNTRY_CODE
    ): List<DuplicateCustomerGroup> {
        val grouped = linkedMapOf<String, MutableList<CustomerEntity>>()
        for (customer in customers) {
            if (!customer.isActive) continue
            val normalized = customer.phoneNormalized.ifBlank {
                PhoneNumberFormatter.normalizeForMatching(
                    rawPhone = customer.phone,
                    rawWhatsapp = customer.whatsapp,
                    defaultCountryCode = defaultCountryCode
                )
            }
            if (normalized.isEmpty()) continue
            grouped.getOrPut(normalized) { mutableListOf() }.add(customer)
        }
        return grouped.entries
            .filter { it.value.size > 1 }
            .map { (norm, list) ->
                val sorted = list.sortedWith(
                    compareByDescending<CustomerEntity> { it.balance != 0.0 }
                        .thenBy { it.createdAt }
                )
                val display = PhoneNumberFormatter.formatForDisplay(
                    sorted.first().phone.ifBlank { sorted.first().whatsapp },
                    defaultCountryCode
                ) ?: "+$norm"
                DuplicateCustomerGroup(
                    normalizedPhone = norm,
                    displayPhone = display,
                    customers = sorted
                )
            }
            .sortedByDescending { it.customers.size }
    }
}
