package com.example.util

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale
import kotlin.math.abs

/**
 * مصدر الحقيقة الوحيد لوحدات القياس، وتقريب الكميات، وتطبيع المدخلات العشرية (بما فيها الأرقام العربية والفاصلة العشرية).
 */
object UnitPolicy {

    const val QTY_SCALE: Int = 3
    const val QTY_EPSILON: Double = 1e-6

    val DECIMAL_UNITS: Set<String> = setOf(
        "كجم", "كيلو", "كيلوجرام", "كيلو جرام", "kg", "kgs", "kilogram",
        "جرام", "جم", "g", "gm", "gram",
        "لتر", "l", "liter", "litre",
        "مل", "ملل", "مليلتر", "ml",
        "متر", "م", "m", "meter", "metre",
        "سم", "cm",
        "رول", "roll",
        "طن", "ton", "tonne"
    )

    val SUGGESTED_UNITS: List<String> = listOf(
        "قطعة", "علبة", "كرتونة", "باكو", "كيس", "زجاجة",
        "كجم", "كيلو", "جم", "جرام",
        "لتر", "مل",
        "متر", "سم", "رول", "طن",
        "خدمة"
    )

    fun allowsDecimal(unit: String?): Boolean {
        val normalized = unit?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (normalized.isEmpty()) return false
        return normalized in DECIMAL_UNITS
    }

    fun roundQty(value: Double): Double {
        if (value.isNaN() || value.isInfinite()) return 0.0
        val rounded = BigDecimal(value.toString())
            .setScale(QTY_SCALE, RoundingMode.HALF_UP)
            .toDouble()
        return if (rounded == 0.0) 0.0 else rounded
    }

    fun isZeroQty(value: Double): Boolean = abs(roundQty(value)) < QTY_EPSILON

    fun hasFractionalPart(value: Double): Boolean {
        val r = roundQty(value)
        return abs(r - r.toLong().toDouble()) > QTY_EPSILON
    }

    fun formatQty(value: Double): String {
        val rounded = roundQty(value)
        if (rounded == 0.0) return "0"
        val bd = BigDecimal(rounded.toString())
            .setScale(QTY_SCALE, RoundingMode.HALF_UP)
            .stripTrailingZeros()
        return if (bd.compareTo(BigDecimal.ZERO) == 0) "0" else bd.toPlainString()
    }

    fun formatSignedQty(value: Double): String {
        val rounded = roundQty(value)
        return when {
            rounded > QTY_EPSILON -> "+${formatQty(rounded)}"
            rounded < -QTY_EPSILON -> formatQty(rounded)
            else -> "0"
        }
    }

    /**
     * يطبّع الأرقام العربية/الفارسية والفاصلة العشرية إلى صيغة رقمية قياسية (0-9 و '.').
     */
    fun normalizeDecimalInput(raw: String): String {
        if (raw.isEmpty()) return ""
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            when (ch) {
                in '٠'..'٩' -> sb.append(('0'.code + (ch.code - '٠'.code)).toChar())
                in '۰'..'۹' -> sb.append(('0'.code + (ch.code - '۰'.code)).toChar())
                '٫', '،', ',' -> sb.append('.')
                '\u200E', '\u200F', '\u202A', '\u202B', '\u202C', '\u202D', '\u202E', '\u061C' -> Unit
                else -> sb.append(ch)
            }
        }
        return sb.toString().trim()
    }

    /**
     * ينظف نص حقل الإدخال أثناء الكتابة مع احترام السماح بالكسور أو منعه وحد أقصى [maxDecimals] منازل عشرية.
     */
    fun sanitizeDecimalFieldInput(
        raw: String,
        allowDecimals: Boolean,
        maxDecimals: Int = QTY_SCALE
    ): String {
        val normalized = normalizeDecimalInput(raw)
        val sb = StringBuilder()
        var hasDot = false
        var decimalsCount = 0
        for (ch in normalized) {
            when {
                ch in '0'..'9' -> {
                    if (!hasDot) {
                        sb.append(ch)
                    } else if (decimalsCount < maxDecimals) {
                        sb.append(ch)
                        decimalsCount++
                    }
                }
                ch == '.' && allowDecimals && !hasDot -> {
                    if (sb.isEmpty()) sb.append('0')
                    sb.append('.')
                    hasDot = true
                }
            }
        }
        return sb.toString()
    }

    /**
     * يحلّل الكمية المدخلة ويقربها إلى 3 منازل عشرية، أو يرجع null إذا كانت غير صالحة أو تحتوي كسوراً لمنتج لا يقبل الكسور.
     */
    fun parseQtyOrNull(raw: String, allowDecimals: Boolean = true): Double? {
        val normalized = normalizeDecimalInput(raw)
        if (normalized.isEmpty()) return null
        val candidate = if (normalized.startsWith(".")) "0$normalized" else normalized
        if (!Regex("^[0-9]+(\\.[0-9]+)?$").matches(candidate)) return null
        val parsed = candidate.toDoubleOrNull() ?: return null
        if (parsed.isNaN() || parsed.isInfinite()) return null
        val rounded = roundQty(parsed)
        if (!allowDecimals && hasFractionalPart(rounded)) return null
        return rounded
    }

    /**
     * يحلّل المبلغ المدخل (مع تطبيع الأرقام العربية/الفارسية والفاصلة العشرية)،
     * أو يرجع null إذا كان النص غير صالح أو سالباً أو غير منتهٍ، بدون تحويل الإدخال الخاطئ إلى صفر.
     */
    fun parseNonNegativeAmountOrNull(raw: String): Double? {
        val normalized = normalizeDecimalInput(raw)
        if (normalized.isEmpty()) return null
        val candidate = if (normalized.startsWith(".")) "0$normalized" else normalized
        if (!Regex("^[0-9]+(\\.[0-9]+)?$").matches(candidate)) return null
        val parsed = candidate.toDoubleOrNull() ?: return null
        if (parsed.isNaN() || parsed.isInfinite() || parsed < 0.0) return null
        return parsed
    }
}
