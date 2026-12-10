package com.example.util

/**
 * ترقيم الفواتير والمشتريات والمرتجعات والطلبات لكل جهاز على حدة لمنع تصادم الأرقام بين الأجهزة:
 * - كل جهاز له نطاق سعته RANGE_SIZE = 10,000,000.
 * - الجهاز الأساسي (deviceIndex = 0) يحتفظ بنفس الأرقام المعتادة تماماً (مثل 1001، 2001، 5001، 8001).
 * - الأجهزة الأخرى (1..35) تُعرض بصيغة D{deviceIndex}-{seq} مثل D2-1001، مع قبول البحث بكلتا الصيغتين.
 */
object InvoiceNumbering {

    const val RANGE_SIZE: Long = 10_000_000L
    const val CONFLICT_SUBRANGE_OFFSET: Long = 9_000_000L
    const val MIN_DEVICE_INDEX: Int = 0
    const val MAX_DEVICE_INDEX: Int = 35

    private val PREFIXED_REGEX = Regex("^[dD](\\d{1,2})-(\\d+)$")
    private val DIGITS_ONLY_REGEX = Regex("^\\d+$")

    fun compose(deviceIndex: Int, seq: Long): Long {
        require(deviceIndex in MIN_DEVICE_INDEX..MAX_DEVICE_INDEX) {
            "deviceIndex must be in $MIN_DEVICE_INDEX..$MAX_DEVICE_INDEX, got $deviceIndex"
        }
        require(seq in 0 until RANGE_SIZE) {
            "seq must be in 0 until $RANGE_SIZE, got $seq"
        }
        return deviceIndex.toLong() * RANGE_SIZE + seq
    }

    fun deviceIndexOf(n: Long): Int {
        if (n < 0L) return 0
        return (n / RANGE_SIZE).toInt()
    }

    fun seqOf(n: Long): Long {
        if (n < 0L) return n
        return n % RANGE_SIZE
    }

    fun rangeStart(deviceIndex: Int): Long {
        val idx = deviceIndex.coerceIn(MIN_DEVICE_INDEX, MAX_DEVICE_INDEX)
        return idx.toLong() * RANGE_SIZE
    }

    fun rangeEnd(deviceIndex: Int): Long {
        return rangeStart(deviceIndex) + RANGE_SIZE - 1L
    }

    /**
     * نهاية النطاق العادي لإصدار الفواتير والمرتجعات الجديدة (0 .. 8,999,999 داخل نطاق الجهاز)،
     * مع حجز آخر مليون رقم (9,000,000 .. 9,999,999) كاحتياطي حتمي لإعادة الترقيم عند تعارض الأرقام.
     */
    fun normalRangeEnd(deviceIndex: Int): Long {
        return rangeStart(deviceIndex) + CONFLICT_SUBRANGE_OFFSET - 1L
    }

    fun conflictRangeStart(deviceIndex: Int): Long {
        return rangeStart(deviceIndex) + CONFLICT_SUBRANGE_OFFSET
    }

    /**
     * يحسب الرقم التالي داخل نطاق الجهاز [deviceIndex]:
     * - للجهاز 0: يحافظ على نقطة البداية الأصلية (defaultDevice0Base + 1) لعدم تغيير أي رقم حالي.
     * - للأجهزة 1..35: يبدأ من بداية نطاق الجهاز + 1 (مثلاً 20,000,001 -> D2-1).
     */
    fun nextNumber(deviceIndex: Int, maxInRange: Long?, defaultDevice0Base: Long): Long {
        val idx = deviceIndex.coerceIn(MIN_DEVICE_INDEX, MAX_DEVICE_INDEX)
        if (maxInRange != null) {
            return maxInRange + 1L
        }
        return if (idx == 0) {
            defaultDevice0Base + 1L
        } else {
            rangeStart(idx) + 1L
        }
    }

    fun format(n: Long): String {
        val idx = deviceIndexOf(n)
        return if (idx == 0) {
            n.toString()
        } else {
            "D$idx-${seqOf(n)}"
        }
    }

    /**
     * يقرأ رقم فاتورة/طلب سواء كان رقماً مباشراً ("1001" أو "#1001" أو "20001001")
     * أو بصيغة الجهاز ("D2-1001" أو "d2-1001" أو "#D2-1001")، مع دعم الأرقام العربية.
     */
    fun parse(text: String): Long? {
        val normalized = normalizeDigits(text)
            .trim()
            .removePrefix("#")
            .trim()
        if (normalized.isEmpty()) return null

        val prefixed = PREFIXED_REGEX.matchEntire(normalized)
        if (prefixed != null) {
            val idx = prefixed.groupValues[1].toIntOrNull() ?: return null
            val seq = prefixed.groupValues[2].toLongOrNull() ?: return null
            if (idx !in MIN_DEVICE_INDEX..MAX_DEVICE_INDEX) return null
            if (seq !in 0 until RANGE_SIZE) return null
            return compose(idx, seq)
        }

        if (DIGITS_ONLY_REGEX.matches(normalized)) {
            return normalized.toLongOrNull()
        }

        return null
    }

    private fun normalizeDigits(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when (ch) {
                in '\u0660'..'\u0669' -> sb.append(('0'.code + (ch.code - '\u0660'.code)).toChar())
                in '\u06F0'..'\u06F9' -> sb.append(('0'.code + (ch.code - '\u06F0'.code)).toChar())
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }
}
