package com.example.cloud

import kotlin.math.abs

/**
 * طابع زمني من نوع Hybrid Logical Clock (HLC): `(physicalMs, counter, deviceId)`.
 * قابل للمقارنة والترتيب الحتمي حتى مع فروقات الساعة بين الأجهزة.
 */
data class HlcTimestamp(
    val physicalMs: Long,
    val counter: Int,
    val deviceId: String
) : Comparable<HlcTimestamp> {

    override fun compareTo(other: HlcTimestamp): Int {
        val pCmp = physicalMs.compareTo(other.physicalMs)
        if (pCmp != 0) return pCmp
        val cCmp = counter.compareTo(other.counter)
        if (cCmp != 0) return cCmp
        return deviceId.compareTo(other.deviceId)
    }

    /**
     * تمثيل نصي قابل للترتيب المعجمي: `<15-digit-ms>-<6-digit-counter>-<deviceId>`.
     */
    fun encode(): String {
        val pStr = physicalMs.coerceAtLeast(0L).toString().padStart(15, '0')
        val cStr = counter.coerceAtLeast(0).toString().padStart(6, '0')
        return "$pStr-$cStr-$deviceId"
    }

    companion object {
        val ZERO = HlcTimestamp(0L, 0, "")

        fun parse(encoded: String?): HlcTimestamp? {
            if (encoded.isNullOrBlank()) return null
            val firstDash = encoded.indexOf('-')
            if (firstDash <= 0) return null
            val secondDash = encoded.indexOf('-', firstDash + 1)
            if (secondDash <= firstDash + 1) return null
            val p = encoded.substring(0, firstDash).toLongOrNull() ?: return null
            val c = encoded.substring(firstDash + 1, secondDash).toIntOrNull() ?: return null
            val dev = encoded.substring(secondDash + 1)
            return HlcTimestamp(p, c, dev)
        }

        fun compareEncoded(a: String?, b: String?): Int {
            val ta = parse(a)
            val tb = parse(b)
            if (ta != null && tb != null) return ta.compareTo(tb)
            if (ta != null) return 1
            if (tb != null) return -1
            return (a ?: "").compareTo(b ?: "")
        }
    }
}

data class HlcReceiveResult(
    val timestamp: HlcTimestamp,
    val clockSkewMs: Long,
    val clockSkewExceeded: Boolean
)

/**
 * ساعة منطقية هجينة (Hybrid Logical Clock) لكل جهاز، مع كشف انحراف الساعة والتحذير منه.
 */
class HybridLogicalClock(
    private val deviceId: String,
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
    private val maxClockSkewMs: Long = MAX_CLOCK_SKEW_MS
) {
    private var lastPhysicalMs: Long = 0L
    private var lastCounter: Int = 0

    @Synchronized
    fun restore(encoded: String?) {
        val parsed = HlcTimestamp.parse(encoded) ?: return
        if (parsed.physicalMs > lastPhysicalMs ||
            (parsed.physicalMs == lastPhysicalMs && parsed.counter > lastCounter)
        ) {
            lastPhysicalMs = parsed.physicalMs
            lastCounter = parsed.counter
        }
    }

    @Synchronized
    fun current(): HlcTimestamp = HlcTimestamp(lastPhysicalMs, lastCounter, deviceId)

    @Synchronized
    fun tick(): HlcTimestamp {
        val now = nowProvider()
        if (now > lastPhysicalMs) {
            lastPhysicalMs = now
            lastCounter = 0
        } else {
            lastCounter += 1
        }
        return HlcTimestamp(lastPhysicalMs, lastCounter, deviceId)
    }

    @Synchronized
    fun receive(remote: HlcTimestamp): HlcReceiveResult {
        val now = nowProvider()
        val skew = abs(remote.physicalMs - now)
        val skewExceeded = skew > maxClockSkewMs

        // منع القفز غير المنطقي للمستقبل إذا تجاوز الانحراف الحد الأقصى
        val clampedRemotePhysical = if (remote.physicalMs > now + maxClockSkewMs) {
            now + maxClockSkewMs
        } else {
            remote.physicalMs
        }

        val maxPhysical = maxOf(lastPhysicalMs, clampedRemotePhysical, now)
        lastCounter = when {
            maxPhysical == lastPhysicalMs && maxPhysical == clampedRemotePhysical ->
                maxOf(lastCounter, remote.counter) + 1
            maxPhysical == lastPhysicalMs -> lastCounter + 1
            maxPhysical == clampedRemotePhysical -> remote.counter + 1
            else -> 0
        }
        lastPhysicalMs = maxPhysical

        return HlcReceiveResult(
            timestamp = HlcTimestamp(lastPhysicalMs, lastCounter, deviceId),
            clockSkewMs = skew,
            clockSkewExceeded = skewExceeded
        )
    }

    companion object {
        /** الحد الأقصى لانحراف الساعة المقبول قبل إصدار تحذير (دقيقتان). */
        const val MAX_CLOCK_SKEW_MS = 2L * 60L * 1000L
    }
}
