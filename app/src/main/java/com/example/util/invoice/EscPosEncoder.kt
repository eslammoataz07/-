package com.example.util.invoice

import java.io.ByteArrayOutputStream
import kotlin.math.min
import kotlin.math.roundToInt

enum class RasterCommandMode(val code: String) {
    GS_V_0("GS_V_0"),
    ESC_STAR_24("ESC_STAR_24");

    companion object {
        fun fromCode(code: String?): RasterCommandMode {
            if (code.isNullOrBlank()) return GS_V_0
            return entries.firstOrNull { it.code.equals(code.trim(), ignoreCase = true) } ?: GS_V_0
        }
    }
}

/**
 * Pure Kotlin ESC/POS encoder with zero Android dependencies.
 * Encodes 1-bit raster bitmaps (GS v 0 and legacy ESC * 33 24-dot bands),
 * printer initialization (ESC @), alignment (ESC a), paper feed (ESC d),
 * paper cut (GS V 1), and cash drawer kick (ESC p 0 25 250).
 */
object EscPosEncoder {

    const val DOTS_WIDTH_58MM = 384
    const val DOTS_WIDTH_80MM = 576
    const val MIN_DOTS_WIDTH = 320
    const val MAX_DOTS_WIDTH = 832
    const val DEFAULT_SLICE_ROWS = 128
    const val DEFAULT_FEED_LINES = 4
    const val DEFAULT_BLE_MTU = 247
    const val FALLBACK_BLE_MTU = 23

    enum class Alignment(val code: Byte) {
        LEFT(0x00),
        CENTER(0x01),
        RIGHT(0x02)
    }

    data class PackedMonochromeImage(
        val originalWidthPx: Int,
        val paddedWidthPx: Int,
        val widthBytes: Int,
        val heightPx: Int,
        val data: ByteArray
    ) {
        fun isBlackAt(x: Int, y: Int): Boolean {
            if (x !in 0 until paddedWidthPx || y !in 0 until heightPx) return false
            val byteIndex = y * widthBytes + (x shr 3)
            val bitMask = 1 shl (7 - (x and 7))
            return (data[byteIndex].toInt() and bitMask) != 0
        }

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is PackedMonochromeImage) return false
            return originalWidthPx == other.originalWidthPx &&
                paddedWidthPx == other.paddedWidthPx &&
                widthBytes == other.widthBytes &&
                heightPx == other.heightPx &&
                data.contentEquals(other.data)
        }

        override fun hashCode(): Int {
            var result = originalWidthPx
            result = 31 * result + paddedWidthPx
            result = 31 * result + widthBytes
            result = 31 * result + heightPx
            result = 31 * result + data.contentHashCode()
            return result
        }
    }

    data class EncodedEscPosJob(
        val headerBytes: ByteArray,
        val rasterSlices: List<ByteArray>,
        val footerBytes: ByteArray
    ) {
        fun toByteArray(): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(headerBytes)
            for (slice in rasterSlices) {
                out.write(slice)
            }
            out.write(footerBytes)
            return out.toByteArray()
        }
    }

    /**
     * Resolves dot width from paper spec code + optional custom override (320..832).
     */
    fun resolveDotsWidth(paperSizeCode: String?, customDotsWidth: Int = 0): Int {
        if (customDotsWidth > 0) {
            return customDotsWidth.coerceIn(MIN_DOTS_WIDTH, MAX_DOTS_WIDTH)
        }
        return if (paperSizeCode?.trim()?.equals("THERMAL_58", ignoreCase = true) == true) {
            DOTS_WIDTH_58MM
        } else {
            DOTS_WIDTH_80MM
        }
    }

    fun padWidthToMultipleOf8(width: Int): Int {
        val safe = width.coerceAtLeast(1)
        return ((safe + 7) / 8) * 8
    }

    /** ESC @ (0x1B 0x40) - Initialize printer */
    fun initCommand(): ByteArray = byteArrayOf(0x1B, 0x40)

    /** ESC a n (0x1B 0x61 n) - Select justification (0=left, 1=center, 2=right) */
    fun alignCommand(alignment: Alignment): ByteArray = byteArrayOf(0x1B, 0x61, alignment.code)

    /** ESC d n (0x1B 0x64 n) - Print and feed n lines */
    fun feedLinesCommand(lines: Int): ByteArray {
        val n = lines.coerceIn(0, 255)
        return byteArrayOf(0x1B, 0x64, (n and 0xFF).toByte())
    }

    /** GS V 1 (0x1D 0x56 0x01) - Select cut mode and partial cut */
    fun cutPaperCommand(): ByteArray = byteArrayOf(0x1D, 0x56, 0x01)

    /** ESC p 0 25 250 (0x1B 0x70 0x00 0x19 0xFA) - Generate pulse to open cash drawer */
    fun openCashDrawerCommand(): ByteArray =
        byteArrayOf(0x1B, 0x70, 0x00, 0x19, 0xFA.toByte())

    /** ESC 3 n (0x1B 0x33 n) - Set line spacing to n dots (24 for ESC * 33 bands) */
    fun setLineSpacingDotsCommand(dots: Int = 24): ByteArray =
        byteArrayOf(0x1B, 0x33, (dots.coerceIn(0, 255) and 0xFF).toByte())

    /** ESC 2 (0x1B 0x32) - Restore default line spacing */
    fun resetLineSpacingCommand(): ByteArray = byteArrayOf(0x1B, 0x32)

    /**
     * GS v 0 m xL xH yL yH d1...dk
     * Prints raster bit image slice.
     */
    fun buildRasterSliceCommand(
        widthBytes: Int,
        sliceHeight: Int,
        sliceData: ByteArray,
        mode: Int = 0
    ): ByteArray {
        val expectedLen = widthBytes * sliceHeight
        require(sliceData.size == expectedLen) {
            "Expected sliceData of $expectedLen bytes ($widthBytes x $sliceHeight), got ${sliceData.size}"
        }
        val out = ByteArray(8 + sliceData.size)
        out[0] = 0x1D
        out[1] = 0x76
        out[2] = 0x30
        out[3] = (mode and 0xFF).toByte()
        out[4] = (widthBytes and 0xFF).toByte()
        out[5] = ((widthBytes ushr 8) and 0xFF).toByte()
        out[6] = (sliceHeight and 0xFF).toByte()
        out[7] = ((sliceHeight ushr 8) and 0xFF).toByte()
        System.arraycopy(sliceData, 0, out, 8, sliceData.size)
        return out
    }

    /**
     * Encodes a packed monochrome image using legacy ESC * 33 (24-dot double density) bands.
     * Each band of 24 rows starts with: ESC * 33 nL nH (0x1B 0x2A 0x21 nL nH),
     * followed by 3 vertical bytes per column (MSB = top dot, LSB = bottom dot),
     * and ends with LF (0x0A).
     */
    fun encodeEscStar24Bands(
        monoImage: PackedMonochromeImage,
        useOriginalWidth: Boolean = false
    ): List<ByteArray> {
        val cols = (if (useOriginalWidth) monoImage.originalWidthPx else monoImage.paddedWidthPx).coerceAtLeast(1)
        val nL = (cols and 0xFF).toByte()
        val nH = ((cols ushr 8) and 0xFF).toByte()
        val bands = mutableListOf<ByteArray>()

        var yBand = 0
        while (yBand < monoImage.heightPx) {
            // 5 header bytes (ESC * 33 nL nH) + 3 bytes per column + 1 byte LF (0x0A)
            val bandBytes = ByteArray(5 + cols * 3 + 1)
            bandBytes[0] = 0x1B
            bandBytes[1] = 0x2A
            bandBytes[2] = 33.toByte()
            bandBytes[3] = nL
            bandBytes[4] = nH

            var offset = 5
            for (x in 0 until cols) {
                for (byteIdx in 0 until 3) {
                    var b = 0
                    val baseRow = yBand + byteIdx * 8
                    for (bit in 0 until 8) {
                        val y = baseRow + bit
                        if (y < monoImage.heightPx && monoImage.isBlackAt(x, y)) {
                            b = b or (1 shl (7 - bit))
                        }
                    }
                    bandBytes[offset++] = b.toByte()
                }
            }
            bandBytes[offset] = 0x0A // LF
            bands.add(bandBytes)
            yBand += 24
        }
        return bands
    }

    /**
     * Full ESC_STAR_24 stream including ESC 3 24 before bands and ESC 2 at the end.
     */
    fun encodeEscStar24Stream(
        monoImage: PackedMonochromeImage,
        useOriginalWidth: Boolean = false
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(setLineSpacingDotsCommand(24))
        for (band in encodeEscStar24Bands(monoImage, useOriginalWidth)) {
            out.write(band)
        }
        out.write(resetLineSpacingCommand())
        return out.toByteArray()
    }

    /**
     * Pure helper to split a byte payload into BLE GATT packets of size (MTU - 3).
     * Falls back to MTU = 23 (20-byte payload) if MTU < 23.
     */
    fun splitBlePackets(data: ByteArray, mtu: Int = DEFAULT_BLE_MTU): List<ByteArray> {
        if (data.isEmpty()) return emptyList()
        val effectiveMtu = if (mtu >= FALLBACK_BLE_MTU) mtu else FALLBACK_BLE_MTU
        val maxPayload = (effectiveMtu - 3).coerceAtLeast(1)
        val packets = mutableListOf<ByteArray>()
        var offset = 0
        while (offset < data.size) {
            val end = min(offset + maxPayload, data.size)
            packets.add(data.copyOfRange(offset, end))
            offset = end
        }
        return packets
    }

    /**
     * Applies Floyd-Steinberg error-diffusion dithering to an ARGB pixel array (used for logos).
     * Returns a new ARGB pixel array containing only pure black (0xFF000000) and pure white (0xFFFFFFFF).
     */
    fun floydSteinbergDitherArgb(
        argbPixels: IntArray,
        width: Int,
        height: Int,
        thresholdPercent: Int = 55
    ): IntArray {
        if (width <= 0 || height <= 0 || argbPixels.size < width * height) {
            return IntArray(0)
        }
        val threshold = ((thresholdPercent.coerceIn(20, 90) * 255) / 100).coerceIn(1, 254).toFloat()
        val lum = FloatArray(width * height)
        for (i in 0 until width * height) {
            val c = argbPixels[i]
            val a = (c ushr 24) and 0xFF
            if (a < 128) {
                lum[i] = 255f
            } else {
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                val rawLum = 0.299f * r + 0.587f * g + 0.114f * b
                val alphaFactor = a / 255f
                lum[i] = rawLum * alphaFactor + 255f * (1f - alphaFactor)
            }
        }

        val out = IntArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val idx = y * width + x
                val oldVal = lum[idx].coerceIn(0f, 255f)
                val isBlack = oldVal < threshold
                val newVal = if (isBlack) 0f else 255f
                out[idx] = if (isBlack) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
                val err = oldVal - newVal

                if (x + 1 < width) {
                    lum[idx + 1] += err * (7f / 16f)
                }
                if (y + 1 < height) {
                    val nextRow = (y + 1) * width
                    if (x - 1 >= 0) {
                        lum[nextRow + x - 1] += err * (3f / 16f)
                    }
                    lum[nextRow + x] += err * (5f / 16f)
                    if (x + 1 < width) {
                        lum[nextRow + x + 1] += err * (1f / 16f)
                    }
                }
            }
        }
        return out
    }

    /**
     * Converts an ARGB pixel matrix into 1-bit monochrome packed bytes (1 = black dot, 0 = white),
     * padding the width to the nearest multiple of 8 with white (0) bits.
     */
    fun convertArgbTo1BitRaster(
        argbPixels: IntArray,
        width: Int,
        height: Int,
        threshold: Int = 128
    ): PackedMonochromeImage {
        val safeW = width.coerceAtLeast(1)
        val safeH = height.coerceAtLeast(1)
        val paddedW = padWidthToMultipleOf8(safeW)
        val widthBytes = paddedW / 8
        val data = ByteArray(widthBytes * safeH)
        val clampedThreshold = threshold.coerceIn(1, 254)

        for (y in 0 until safeH) {
            val srcRowOffset = y * safeW
            val dstRowOffset = y * widthBytes
            for (x in 0 until safeW) {
                val idx = srcRowOffset + x
                if (idx >= argbPixels.size) break
                val c = argbPixels[idx]
                val a = (c ushr 24) and 0xFF
                if (a >= 128) {
                    val r = (c shr 16) and 0xFF
                    val g = (c shr 8) and 0xFF
                    val b = c and 0xFF
                    val lum = ((299 * r + 587 * g + 114 * b) / 1000.0).roundToInt()
                    if (lum < clampedThreshold) {
                        val byteIndex = dstRowOffset + (x shr 3)
                        val bitMask = 1 shl (7 - (x and 7))
                        data[byteIndex] = (data[byteIndex].toInt() or bitMask).toByte()
                    }
                }
            }
        }

        return PackedMonochromeImage(
            originalWidthPx = safeW,
            paddedWidthPx = paddedW,
            widthBytes = widthBytes,
            heightPx = safeH,
            data = data
        )
    }

    /**
     * Splits a packed 1-bit monochrome image into GS v 0 raster slices (default 128 rows per slice).
     */
    fun encodeRasterSlices(
        monoImage: PackedMonochromeImage,
        maxSliceRows: Int = DEFAULT_SLICE_ROWS,
        mode: Int = 0
    ): List<ByteArray> {
        val step = maxSliceRows.coerceIn(1, 1024)
        val slices = mutableListOf<ByteArray>()
        var y = 0
        while (y < monoImage.heightPx) {
            val sliceH = min(step, monoImage.heightPx - y)
            val sliceLen = sliceH * monoImage.widthBytes
            val startByte = y * monoImage.widthBytes
            val sliceData = monoImage.data.copyOfRange(startByte, startByte + sliceLen)
            slices.add(
                buildRasterSliceCommand(
                    widthBytes = monoImage.widthBytes,
                    sliceHeight = sliceH,
                    sliceData = sliceData,
                    mode = mode
                )
            )
            y += sliceH
        }
        return slices
    }

    /**
     * Streaming ESC/POS raster encoder with constant O(maxSliceRows * widthBytes) memory.
     * Emits byte-for-byte identical header, raster slices, and footer as [encodeJob] without
     * ever holding the full-height bitmap or ARGB array in memory.
     */
    class StreamingRasterEncoder(
        widthPx: Int,
        maxSliceRows: Int = DEFAULT_SLICE_ROWS,
        private val feedLines: Int = DEFAULT_FEED_LINES,
        private val cutPaper: Boolean = true,
        private val openCashDrawer: Boolean = false,
        threshold: Int = 128,
        private val alignment: Alignment = Alignment.CENTER,
        private val rasterMode: RasterCommandMode = RasterCommandMode.GS_V_0
    ) {
        val originalWidthPx: Int = widthPx.coerceAtLeast(1)
        val paddedWidthPx: Int = padWidthToMultipleOf8(originalWidthPx)
        val widthBytes: Int = paddedWidthPx / 8
        private val clampedThreshold: Int = threshold.coerceIn(1, 254)
        private val gsStepRows: Int = maxSliceRows.coerceIn(1, 1024)
        private val bandCapacityRows: Int = if (rasterMode == RasterCommandMode.ESC_STAR_24) 24 else gsStepRows
        private val rowBuffer: ByteArray = ByteArray(bandCapacityRows * widthBytes)
        private var bufferedRows: Int = 0

        fun buildHeaderBytes(): ByteArray {
            val headerOut = ByteArrayOutputStream()
            headerOut.write(initCommand())
            if (openCashDrawer) {
                headerOut.write(openCashDrawerCommand())
            }
            headerOut.write(alignCommand(alignment))
            if (rasterMode == RasterCommandMode.ESC_STAR_24) {
                headerOut.write(setLineSpacingDotsCommand(24))
            }
            return headerOut.toByteArray()
        }

        fun buildFooterBytes(): ByteArray {
            val footerOut = ByteArrayOutputStream()
            if (rasterMode == RasterCommandMode.ESC_STAR_24) {
                footerOut.write(resetLineSpacingCommand())
            }
            if (feedLines > 0) {
                footerOut.write(feedLinesCommand(feedLines))
            }
            if (cutPaper) {
                footerOut.write(cutPaperCommand())
            }
            return footerOut.toByteArray()
        }

        fun appendArgbStrip(
            argbPixels: IntArray,
            stripWidth: Int,
            stripHeight: Int,
            onSliceReady: (ByteArray) -> Unit
        ) {
            if (stripHeight <= 0 || stripWidth <= 0) return
            val usableW = min(stripWidth, originalWidthPx)
            for (y in 0 until stripHeight) {
                val srcRowOffset = y * stripWidth
                val dstRowOffset = bufferedRows * widthBytes
                rowBuffer.fill(0, dstRowOffset, dstRowOffset + widthBytes)
                for (x in 0 until usableW) {
                    val idx = srcRowOffset + x
                    if (idx >= argbPixels.size) break
                    val c = argbPixels[idx]
                    val a = (c ushr 24) and 0xFF
                    if (a >= 128) {
                        val r = (c shr 16) and 0xFF
                        val g = (c shr 8) and 0xFF
                        val b = c and 0xFF
                        val lum = ((299 * r + 587 * g + 114 * b) / 1000.0).roundToInt()
                        if (lum < clampedThreshold) {
                            val byteIndex = dstRowOffset + (x shr 3)
                            val bitMask = 1 shl (7 - (x and 7))
                            rowBuffer[byteIndex] = (rowBuffer[byteIndex].toInt() or bitMask).toByte()
                        }
                    }
                }
                bufferedRows++
                if (bufferedRows == bandCapacityRows) {
                    emitBufferedBand(paddedToFullBand = false, onSliceReady = onSliceReady)
                }
            }
        }

        fun finish(onSliceReady: (ByteArray) -> Unit) {
            if (bufferedRows > 0) {
                emitBufferedBand(paddedToFullBand = true, onSliceReady = onSliceReady)
            }
        }

        private fun emitBufferedBand(paddedToFullBand: Boolean, onSliceReady: (ByteArray) -> Unit) {
            val rowsToEmit = bufferedRows
            if (rowsToEmit <= 0) return
            when (rasterMode) {
                RasterCommandMode.GS_V_0 -> {
                    val data = if (rowsToEmit == rowBuffer.size / widthBytes) {
                        rowBuffer.copyOf()
                    } else {
                        rowBuffer.copyOfRange(0, rowsToEmit * widthBytes)
                    }
                    onSliceReady(
                        buildRasterSliceCommand(
                            widthBytes = widthBytes,
                            sliceHeight = rowsToEmit,
                            sliceData = data,
                            mode = 0
                        )
                    )
                }
                RasterCommandMode.ESC_STAR_24 -> {
                    if (paddedToFullBand && rowsToEmit < 24) {
                        rowBuffer.fill(0, rowsToEmit * widthBytes, 24 * widthBytes)
                    }
                    val cols = paddedWidthPx
                    val nL = (cols and 0xFF).toByte()
                    val nH = ((cols ushr 8) and 0xFF).toByte()
                    val bandBytes = ByteArray(5 + cols * 3 + 1)
                    bandBytes[0] = 0x1B
                    bandBytes[1] = 0x2A
                    bandBytes[2] = 33.toByte()
                    bandBytes[3] = nL
                    bandBytes[4] = nH

                    var outIdx = 5
                    for (x in 0 until cols) {
                        val xByteOffset = x shr 3
                        val bitMask = 1 shl (7 - (x and 7))
                        for (byteIdx in 0 until 3) {
                            var b = 0
                            val baseRow = byteIdx * 8
                            for (bit in 0 until 8) {
                                val r = baseRow + bit
                                if ((rowBuffer[r * widthBytes + xByteOffset].toInt() and bitMask) != 0) {
                                    b = b or (1 shl (7 - bit))
                                }
                            }
                            bandBytes[outIdx++] = b.toByte()
                        }
                    }
                    bandBytes[outIdx] = 0x0A
                    onSliceReady(bandBytes)
                }
            }
            bufferedRows = 0
        }
    }

    /**
     * Full ESC/POS job encoder from ARGB pixels supporting both GS_V_0 and ESC_STAR_24 modes.
     */
    fun encodeJob(
        argbPixels: IntArray,
        width: Int,
        height: Int,
        maxSliceRows: Int = DEFAULT_SLICE_ROWS,
        feedLines: Int = DEFAULT_FEED_LINES,
        cutPaper: Boolean = true,
        openCashDrawer: Boolean = false,
        threshold: Int = 128,
        alignment: Alignment = Alignment.CENTER,
        rasterMode: RasterCommandMode = RasterCommandMode.GS_V_0
    ): EncodedEscPosJob {
        val headerOut = ByteArrayOutputStream()
        headerOut.write(initCommand())
        if (openCashDrawer) {
            headerOut.write(openCashDrawerCommand())
        }
        headerOut.write(alignCommand(alignment))

        val mono = convertArgbTo1BitRaster(argbPixels, width, height, threshold)
        val slices = when (rasterMode) {
            RasterCommandMode.GS_V_0 -> encodeRasterSlices(mono, maxSliceRows)
            RasterCommandMode.ESC_STAR_24 -> {
                headerOut.write(setLineSpacingDotsCommand(24))
                encodeEscStar24Bands(mono, useOriginalWidth = false)
            }
        }

        val footerOut = ByteArrayOutputStream()
        if (rasterMode == RasterCommandMode.ESC_STAR_24) {
            footerOut.write(resetLineSpacingCommand())
        }
        if (feedLines > 0) {
            footerOut.write(feedLinesCommand(feedLines))
        }
        if (cutPaper) {
            footerOut.write(cutPaperCommand())
        }

        return EncodedEscPosJob(
            headerBytes = headerOut.toByteArray(),
            rasterSlices = slices,
            footerBytes = footerOut.toByteArray()
        )
    }
}
