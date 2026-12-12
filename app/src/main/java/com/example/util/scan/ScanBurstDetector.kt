package com.example.util.scan

import com.example.data.model.ItemType
import com.example.data.model.ProductEntity
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.round

/**
 * Pure detector for external HID barcode scanners (USB or Bluetooth in keyboard mode).
 *
 * External barcode scanners send a burst of rapid keystrokes (< 60ms average and last interval)
 * terminated by Enter or Tab. Normal human typing has larger intervals or pauses.
 */
class ScanBurstDetector(
    val minLength: Int = 4,
    val maxAvgIntervalMs: Long = 60L,
    val maxLastIntervalMs: Long = 60L,
    val idleResetMs: Long = 250L
) {
    private val charBuffer = StringBuilder()
    private val timestamps = mutableListOf<Long>()

    val currentBufferLength: Int
        get() = charBuffer.length

    fun reset() {
        charBuffer.clear()
        timestamps.clear()
    }

    /**
     * Records a printable character typed at [nowMs].
     * If more than [idleResetMs] elapsed since the previous character, the buffer is reset first.
     */
    fun onChar(char: Char, nowMs: Long) {
        if (char.isISOControl() || char == '\n' || char == '\r' || char == '\t') {
            return
        }
        val lastTime = timestamps.lastOrNull()
        if (lastTime != null && (nowMs - lastTime) > idleResetMs) {
            reset()
        }
        charBuffer.append(char)
        timestamps.add(nowMs)
    }

    /**
     * Called when a terminator key (Enter or Tab) is pressed at [nowMs].
     * Returns the scanned barcode string if the accumulated characters form a valid rapid burst,
     * or `null` if it looks like manual typing or is too short. Always resets the buffer.
     */
    fun onTerminator(nowMs: Long): String? {
        if (charBuffer.isEmpty() || timestamps.isEmpty()) {
            reset()
            return null
        }

        val lastCharTime = timestamps.last()
        val terminatorDelay = nowMs - lastCharTime
        if (terminatorDelay > idleResetMs) {
            reset()
            return null
        }

        val raw = cleanScannedCode(charBuffer.toString())
        val times = timestamps.toList()
        reset()

        if (raw.length < minLength || times.size < minLength) {
            return null
        }

        val intervals = mutableListOf<Long>()
        for (i in 1 until times.size) {
            val delta = (times[i] - times[i - 1]).coerceAtLeast(0L)
            intervals.add(delta)
        }

        if (intervals.isEmpty()) {
            return null
        }

        val avgInterval = intervals.sum().toDouble() / intervals.size.toDouble()
        val lastCharInterval = intervals.last()

        // Verify burst speed: average interval between keys <= maxAvgIntervalMs,
        // last key-to-key interval <= maxLastIntervalMs, and terminator key arrived promptly
        if (avgInterval <= maxAvgIntervalMs &&
            lastCharInterval <= maxLastIntervalMs &&
            terminatorDelay <= maxLastIntervalMs
        ) {
            return raw
        }

        return null
    }
}

/**
 * Trims whitespace and removes any control characters from a scanned barcode/SKU string.
 */
fun cleanScannedCode(code: String): String {
    return buildString(code.length) {
        for (ch in code.trim()) {
            if (!ch.isISOControl()) {
                append(ch)
            }
        }
    }.trim()
}

/**
 * Detailed pure result for looking up a scanned barcode/SKU in the POS product catalog.
 */
sealed class ProductScanLookupResult {
    data class Found(val product: ProductEntity) : ProductScanLookupResult()
    data class NotSellable(val product: ProductEntity) : ProductScanLookupResult()
    data object NotFound : ProductScanLookupResult()
}

/**
 * Pure helper that classifies a scanned barcode/SKU into:
 * - [ProductScanLookupResult.Found]: Active sellable product/service (`itemType != MATERIAL`).
 * - [ProductScanLookupResult.NotSellable]: Matches an active raw material (`itemType == MATERIAL`) only.
 * - [ProductScanLookupResult.NotFound]: No active item matches the code.
 */
fun resolveProductByCode(products: List<ProductEntity>, code: String): ProductScanLookupResult {
    val cleaned = cleanScannedCode(code)
    if (cleaned.isEmpty()) return ProductScanLookupResult.NotFound

    fun matchesCode(product: ProductEntity): Boolean {
        return (product.barcode.isNotBlank() && cleanScannedCode(product.barcode).equals(cleaned, ignoreCase = true)) ||
            (product.sku.isNotBlank() && cleanScannedCode(product.sku).equals(cleaned, ignoreCase = true))
    }

    val activeSellableMatch = products.firstOrNull { product ->
        product.isActive &&
            product.itemType != ItemType.MATERIAL.name &&
            matchesCode(product)
    }
    if (activeSellableMatch != null) {
        return ProductScanLookupResult.Found(activeSellableMatch)
    }

    val activeMaterialMatch = products.firstOrNull { product ->
        product.isActive &&
            product.itemType == ItemType.MATERIAL.name &&
            matchesCode(product)
    }
    if (activeMaterialMatch != null) {
        return ProductScanLookupResult.NotSellable(activeMaterialMatch)
    }

    return ProductScanLookupResult.NotFound
}

/**
 * Pure helper to find a sellable product by barcode or SKU (case-insensitive, trimmed).
 * Never returns a raw material (`ItemType.MATERIAL`); if the code matches a material only, returns `null`.
 */
fun findProductByCode(products: List<ProductEntity>, code: String): ProductEntity? {
    return when (val res = resolveProductByCode(products, code)) {
        is ProductScanLookupResult.Found -> res.product
        is ProductScanLookupResult.NotSellable,
        ProductScanLookupResult.NotFound -> null
    }
}

/**
 * Pure helper that suggests up to 4 ascending cash denominations strictly greater than [total]
 * by rounding [total] up (`ceil`) to the nearest 5, 10, 50, 100, 200, 500, 1000.
 *
 * Example: `87.5` -> `[90.0, 100.0, 200.0, 500.0]`.
 * For `total <= 0.0`, returns `emptyList()`.
 */
fun suggestCashAmounts(total: Double): List<Double> {
    if (total <= 0.0 || total.isNaN() || total.isInfinite()) return emptyList()
    val steps = listOf(5.0, 10.0, 50.0, 100.0, 200.0, 500.0, 1000.0)
    val candidates = mutableListOf<Double>()
    for (step in steps) {
        val roundedUp = ceil(total / step) * step
        val candidate = com.example.util.round2(roundedUp)
        if (candidate > total + 0.001 && candidates.none { abs(it - candidate) < 0.001 }) {
            candidates.add(candidate)
        }
    }
    return candidates.sorted().take(4)
}

/**
 * Pure helper for calculating change due (`tendered - total`) rounded to 2 decimal places.
 * Positive or zero means change to return to the customer; negative means amount still short.
 */
fun calculateChangeDue(total: Double, tendered: Double): Double {
    return com.example.util.round2(com.example.util.round2(tendered) - com.example.util.round2(total))
}
