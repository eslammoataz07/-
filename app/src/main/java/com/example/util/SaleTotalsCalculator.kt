package com.example.util

import com.example.data.model.StoreSettingsEntity
import java.math.BigDecimal
import java.math.RoundingMode

data class SaleLineInput(
    val unitPrice: Double,
    val quantity: Double,
    val discount: Double = 0.0
)

data class SaleTotalsResult(
    val grossAmount: Double,
    val itemDiscounts: Double,
    val invoiceDiscount: Double,
    val totalDiscount: Double,
    val netBeforeTax: Double,
    val taxEnabled: Boolean,
    val taxPercent: Double,
    val taxAmount: Double,
    val finalAmount: Double,
    val paidAmount: Double,
    val remainingAmount: Double
)

/**
 * Single source of truth for computing POS/sale invoice totals, tax, paid, and remaining amounts.
 * Shared across PosCartPanel, MainViewModel.checkoutSale, and invoice previews so displayed
 * values and persisted SaleEntity values match to the exact penny (HALF_UP, 2 decimal places).
 */
object SaleTotalsCalculator {

    fun resolveTaxEnabled(posTaxEnabled: Boolean, settings: StoreSettingsEntity?): Boolean {
        return posTaxEnabled || (settings?.showTax == true)
    }

    fun resolveTaxPercent(settings: StoreSettingsEntity?): Double {
        val raw = settings?.defaultTaxPercent ?: 0.0
        if (raw.isNaN() || raw.isInfinite() || raw < 0.0) return 0.0
        return raw
    }

    fun calculate(
        lines: List<SaleLineInput>,
        invoiceDiscount: Double,
        posTaxEnabled: Boolean,
        settings: StoreSettingsEntity?,
        paidAmount: Double? = null
    ): SaleTotalsResult {
        val taxEnabled = resolveTaxEnabled(posTaxEnabled, settings)
        val taxPercent = resolveTaxPercent(settings)
        return calculateWithRate(
            lines = lines,
            invoiceDiscount = invoiceDiscount,
            taxEnabled = taxEnabled,
            taxPercent = taxPercent,
            paidAmount = paidAmount
        )
    }

    fun calculateWithRate(
        lines: List<SaleLineInput>,
        invoiceDiscount: Double,
        taxEnabled: Boolean,
        taxPercent: Double,
        paidAmount: Double? = null
    ): SaleTotalsResult {
        val safeTaxPercent = if (taxPercent.isNaN() || taxPercent.isInfinite() || taxPercent < 0.0) {
            0.0
        } else {
            taxPercent
        }
        val effectiveRate = if (taxEnabled) safeTaxPercent else 0.0

        val lineGrossAmounts = lines.map { calcLineGross(it.unitPrice, it.quantity) }
        val lineDiscounts = lines.map { it.discount }
        val totals = calculateInvoiceTotals(
            lineGrossAmounts = lineGrossAmounts,
            lineDiscounts = lineDiscounts,
            invoiceDiscount = invoiceDiscount,
            taxPercent = effectiveRate
        )

        val resolvedPaid = round2((paidAmount ?: totals.finalAmount).coerceAtLeast(0.0))
        val remainingRaw = BigDecimal(totals.finalAmount.toString())
            .subtract(BigDecimal(resolvedPaid.toString()))
            .max(BigDecimal.ZERO)
            .setScale(2, RoundingMode.HALF_UP)
            .toDouble()
        val remaining = if (remainingRaw == 0.0) 0.0 else remainingRaw

        return SaleTotalsResult(
            grossAmount = totals.grossAmount,
            itemDiscounts = totals.itemDiscounts,
            invoiceDiscount = totals.invoiceDiscount,
            totalDiscount = totals.totalDiscount,
            netBeforeTax = totals.netBeforeTax,
            taxEnabled = taxEnabled,
            taxPercent = safeTaxPercent,
            taxAmount = totals.taxAmount,
            finalAmount = totals.finalAmount,
            paidAmount = resolvedPaid,
            remainingAmount = remaining
        )
    }
}
