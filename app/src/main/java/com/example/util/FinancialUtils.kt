package com.example.util

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Global single source of truth for all monetary and financial rounding.
 * Strictly rounds to 2 decimal places using HALF_UP and normalizes -0.0 to 0.0.
 */
fun round2(value: Double): Double {
    if (value.isNaN() || value.isInfinite()) return 0.0
    val rounded = BigDecimal(value.toString())
        .setScale(2, RoundingMode.HALF_UP)
        .toDouble()
    return if (rounded == 0.0) 0.0 else rounded
}

/**
 * Exact BigDecimal sum of monetary amounts rounded with HALF_UP to 2 decimal places.
 * Eliminates cumulative IEEE 754 binary floating-point drift across multi-item invoices and ledgers.
 */
fun sumMoney(values: Iterable<Double>): Double {
    var acc = BigDecimal.ZERO
    for (v in values) {
        if (!v.isNaN() && !v.isInfinite()) {
            acc = acc.add(BigDecimal(round2(v).toString()))
        }
    }
    val res = acc.setScale(2, RoundingMode.HALF_UP).toDouble()
    return if (res == 0.0) 0.0 else res
}

/**
 * Computes line gross amount (`unitPrice * quantity`) using exact BigDecimal HALF_UP to 2 decimals.
 */
fun calcLineGross(unitPrice: Double, quantity: Double): Double {
    if (unitPrice.isNaN() || unitPrice.isInfinite() || quantity.isNaN() || quantity.isInfinite()) return 0.0
    val res = BigDecimal(unitPrice.toString())
        .multiply(BigDecimal(quantity.toString()))
        .setScale(2, RoundingMode.HALF_UP)
        .toDouble()
    return if (res == 0.0) 0.0 else res
}

/**
 * Computes net line subtotal (`calcLineGross(unitPrice, quantity) - round2(discount)`), coerced >= 0.0.
 */
fun calcLineSubtotal(unitPrice: Double, quantity: Double, discount: Double = 0.0): Double {
    val gross = BigDecimal(calcLineGross(unitPrice, quantity).toString())
    val disc = BigDecimal(round2(discount).toString()).max(BigDecimal.ZERO)
    val net = gross.subtract(disc).max(BigDecimal.ZERO)
    val res = net.setScale(2, RoundingMode.HALF_UP).toDouble()
    return if (res == 0.0) 0.0 else res
}

/**
 * Computes a percentage of a monetary base (`base * percent / 100`) using exact BigDecimal HALF_UP.
 */
fun calcPercentAmount(base: Double, percent: Double): Double {
    if (base.isNaN() || base.isInfinite() || percent.isNaN() || percent.isInfinite()) return 0.0
    val res = BigDecimal(round2(base).toString())
        .multiply(BigDecimal(percent.toString()))
        .divide(BigDecimal("100"), 2, RoundingMode.HALF_UP)
        .toDouble()
    return if (res == 0.0) 0.0 else res
}

data class InvoiceTotalsCalculation(
    val grossAmount: Double,
    val itemDiscounts: Double,
    val invoiceDiscount: Double,
    val totalDiscount: Double,
    val netBeforeTax: Double,
    val taxAmount: Double,
    val finalAmount: Double
)

/**
 * Single source of truth for computing invoice totals across POS UI, ViewModel, and Repository.
 */
fun calculateInvoiceTotals(
    lineGrossAmounts: List<Double>,
    lineDiscounts: List<Double>,
    invoiceDiscount: Double,
    taxPercent: Double
): InvoiceTotalsCalculation {
    val gross = sumMoney(lineGrossAmounts)
    val itemDisc = sumMoney(lineDiscounts.map { it.coerceAtLeast(0.0) })
    val invDisc = round2(invoiceDiscount.coerceAtLeast(0.0))
    val totalDisc = round2(itemDisc + invDisc).coerceAtMost(gross)
    val netBeforeTax = round2((gross - totalDisc).coerceAtLeast(0.0))
    val tax = if (taxPercent > 0.0) calcPercentAmount(netBeforeTax, taxPercent) else 0.0
    val finalAmt = round2((netBeforeTax + tax).coerceAtLeast(0.0))
    return InvoiceTotalsCalculation(
        grossAmount = gross,
        itemDiscounts = itemDisc,
        invoiceDiscount = invDisc,
        totalDiscount = totalDisc,
        netBeforeTax = netBeforeTax,
        taxAmount = tax,
        finalAmount = finalAmt
    )
}

fun formatCurrencyAmount(value: Double): String {
    val rounded = round2(value)
    return if (rounded == rounded.toLong().toDouble()) {
        rounded.toLong().toString()
    } else {
        String.format(java.util.Locale.US, "%.2f", rounded)
    }
}


