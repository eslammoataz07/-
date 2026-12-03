package com.example.util

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Global single source of truth for all monetary and financial rounding.
 * Strictly rounds to 2 decimal places using HALF_UP.
 */
fun round2(value: Double): Double {
    if (value.isNaN() || value.isInfinite()) return 0.0
    return BigDecimal(value.toString())
        .setScale(2, RoundingMode.HALF_UP)
        .toDouble()
}

fun formatCurrencyAmount(value: Double): String {
    val rounded = round2(value)
    return if (rounded == rounded.toLong().toDouble()) {
        rounded.toLong().toString()
    } else {
        String.format(java.util.Locale.US, "%.2f", rounded)
    }
}

