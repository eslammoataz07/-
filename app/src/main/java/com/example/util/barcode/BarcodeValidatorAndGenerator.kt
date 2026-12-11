package com.example.util.barcode

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Color
import com.example.cloud.DeviceIdentity
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatWriter
import java.util.EnumMap
import java.util.Locale

enum class BarcodeSymbology(val labelAr: String, val zxingFormat: BarcodeFormat) {
    CODE_128("Code 128 (عام)", BarcodeFormat.CODE_128),
    EAN_13("EAN-13 (تجاري / داخلي)", BarcodeFormat.EAN_13),
    EAN_8("EAN-8 (قصير)", BarcodeFormat.EAN_8),
    CODE_39("Code 39", BarcodeFormat.CODE_39),
    QR_CODE("QR Code", BarcodeFormat.QR_CODE)
}

data class BarcodeValidationResult(
    val isValid: Boolean,
    val normalizedValue: String,
    val wasAutoFixed: Boolean = false,
    val errorMessageAr: String? = null
)

data class BarcodeEncodeResult(
    val bitmap: Bitmap?,
    val effectiveSymbology: BarcodeSymbology,
    val encodedValue: String,
    val usedFallback: Boolean = false,
    val warningMessageAr: String? = null
)

/**
 * التحقق من صحة باركودات EAN-13 / EAN-8 / Code39 / Code128 / QR وحساب رقم التحقق القياسي (GS1 Modulo-10).
 */
object BarcodeValidator {

    private val DIGITS_ONLY = Regex("^\\d+$")
    private val CODE39_ALLOWED = Regex("^[0-9A-Z\\-. $/+%]+$")

    fun normalizeArabicDigits(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw.trim()) {
            when (ch) {
                in '٠'..'٩' -> sb.append(('0'.code + (ch - '٠')).toChar())
                in '۰'..'۹' -> sb.append(('0'.code + (ch - '۰')).toChar())
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    /**
     * يحسب رقم التحقق (Check Digit) لـ EAN-13 من أول 12 رقماً وفق معيار GS1.
     */
    fun computeEan13CheckDigit(first12Digits: String): Int {
        require(first12Digits.length == 12 && DIGITS_ONLY.matches(first12Digits)) {
            "EAN-13 يتطلب 12 رقماً بالضبط لحساب رقم التحقق"
        }
        var sum = 0
        for (i in 0 until 12) {
            val d = first12Digits[i] - '0'
            sum += if (i % 2 == 0) d else d * 3
        }
        return (10 - (sum % 10)) % 10
    }

    fun isValidEan13(code: String): Boolean {
        val clean = normalizeArabicDigits(code)
        if (clean.length != 13 || !DIGITS_ONLY.matches(clean)) return false
        val expected = computeEan13CheckDigit(clean.substring(0, 12))
        return (clean[12] - '0') == expected
    }

    /**
     * يتحقق من EAN-13 ويصلح تلقائياً:
     * - 12 رقماً -> يضيف رقم التحقق الصحيح.
     * - 13 رقماً برقم تحقق خاطئ -> يصحح الرقم الأخير مع wasAutoFixed = true.
     */
    fun validateOrFixEan13(raw: String): BarcodeValidationResult {
        val clean = normalizeArabicDigits(raw)
        if (!DIGITS_ONLY.matches(clean)) {
            return BarcodeValidationResult(false, clean, false, "باركود EAN-13 يقبل أرقاماً فقط.")
        }
        return when (clean.length) {
            12 -> {
                val fixed = clean + computeEan13CheckDigit(clean)
                BarcodeValidationResult(true, fixed, wasAutoFixed = true)
            }
            13 -> {
                val expected = computeEan13CheckDigit(clean.substring(0, 12))
                val actual = clean[12] - '0'
                if (actual == expected) {
                    BarcodeValidationResult(true, clean, wasAutoFixed = false)
                } else {
                    val fixed = clean.substring(0, 12) + expected
                    BarcodeValidationResult(
                        isValid = true,
                        normalizedValue = fixed,
                        wasAutoFixed = true,
                        errorMessageAr = "تم تصحيح رقم التحقق الأخير لـ EAN-13 إلى ($expected)."
                    )
                }
            }
            else -> BarcodeValidationResult(
                false,
                clean,
                false,
                "باركود EAN-13 يجب أن يكون 12 أو 13 رقماً (الحالي: ${clean.length})."
            )
        }
    }

    /**
     * يحسب رقم التحقق (Check Digit) لـ EAN-8 من أول 7 أرقام وفق معيار GS1.
     */
    fun computeEan8CheckDigit(first7Digits: String): Int {
        require(first7Digits.length == 7 && DIGITS_ONLY.matches(first7Digits)) {
            "EAN-8 يتطلب 7 أرقام بالضبط لحساب رقم التحقق"
        }
        var sum = 0
        for (i in 0 until 7) {
            val d = first7Digits[i] - '0'
            sum += if (i % 2 == 0) d * 3 else d
        }
        return (10 - (sum % 10)) % 10
    }

    fun isValidEan8(code: String): Boolean {
        val clean = normalizeArabicDigits(code)
        if (clean.length != 8 || !DIGITS_ONLY.matches(clean)) return false
        val expected = computeEan8CheckDigit(clean.substring(0, 7))
        return (clean[7] - '0') == expected
    }

    fun validateOrFixEan8(raw: String): BarcodeValidationResult {
        val clean = normalizeArabicDigits(raw)
        if (!DIGITS_ONLY.matches(clean)) {
            return BarcodeValidationResult(false, clean, false, "باركود EAN-8 يقبل أرقاماً فقط.")
        }
        return when (clean.length) {
            7 -> {
                val fixed = clean + computeEan8CheckDigit(clean)
                BarcodeValidationResult(true, fixed, wasAutoFixed = true)
            }
            8 -> {
                val expected = computeEan8CheckDigit(clean.substring(0, 7))
                val actual = clean[7] - '0'
                if (actual == expected) {
                    BarcodeValidationResult(true, clean, wasAutoFixed = false)
                } else {
                    val fixed = clean.substring(0, 7) + expected
                    BarcodeValidationResult(
                        isValid = true,
                        normalizedValue = fixed,
                        wasAutoFixed = true,
                        errorMessageAr = "تم تصحيح رقم التحقق الأخير لـ EAN-8 إلى ($expected)."
                    )
                }
            }
            else -> BarcodeValidationResult(
                false,
                clean,
                false,
                "باركود EAN-8 يجب أن يكون 7 أو 8 أرقام (الحالي: ${clean.length})."
            )
        }
    }

    fun validateForSymbology(raw: String, symbology: BarcodeSymbology): BarcodeValidationResult {
        val clean = normalizeArabicDigits(raw)
        if (clean.isBlank()) {
            return BarcodeValidationResult(false, "", false, "قيمة الباركود فارغة.")
        }
        return when (symbology) {
            BarcodeSymbology.EAN_13 -> validateOrFixEan13(clean)
            BarcodeSymbology.EAN_8 -> validateOrFixEan8(clean)
            BarcodeSymbology.CODE_39 -> {
                val upper = clean.uppercase(Locale.US)
                if (CODE39_ALLOWED.matches(upper) && upper.length <= 40) {
                    BarcodeValidationResult(true, upper)
                } else {
                    BarcodeValidationResult(false, upper, false, "Code 39 يدعم الحروف الإنجليزية الكبيرة والأرقام فقط.")
                }
            }
            BarcodeSymbology.CODE_128 -> {
                // Code 128 يقبل ASCII القياسي 32..126
                if (clean.all { it.code in 32..126 }) {
                    BarcodeValidationResult(true, clean)
                } else {
                    BarcodeValidationResult(false, clean, false, "Code 128 يدعم المحارف الإنجليزية والأرقام فقط.")
                }
            }
            BarcodeSymbology.QR_CODE -> BarcodeValidationResult(true, clean)
        }
    }
}

/**
 * مولّد الباركود الداخلي القياسي EAN-13 الفريد عالمياً بين أجهزة المتجر دون تعارض:
 *
 * البنية الدقيقة (13 رقماً):
 *   [2]  +  [DD]  +  [SSSSSSSSS]  +  [C]
 *    │        │           │          └── رقم التحقق القياسي (GS1 EAN-13 Check Digit)
 *    │        │           └───────────── عدّاد محلي متزايد (9 خانات: 000000001..999999999 = مليار صنف لكل جهاز)
 *    │        └───────────────────────── فهرس الجهاز deviceIndex (خانتان: 00..35 من DeviceIdentity)
 *    └────────────────────────────────── بادئة GS1 المحجوزة للاستخدام الداخلي للمتاجر (Prefix 2)
 *
 * ضمان عدم التعارض:
 * 1. بين جهازين مختلفين (حتى بدون إنترنت): كل جهاز له `deviceIndex` مختلف (00..35) -> نطاقات منفصلة رياضياً 100%.
 * 2. على نفس الجهاز: عدّاد رتيب محفوظ في SharedPreferences + تحقق صريح من مجموعة الباركودات الموجودة في قاعدة البيانات.
 */
class InternalBarcodeGenerator(
    private val prefs: SharedPreferences,
    private val deviceIndexProvider: () -> Int
) {
    constructor(context: Context, deviceIndexProvider: () -> Int = { DeviceIdentity(context).deviceIndex }) : this(
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        deviceIndexProvider = deviceIndexProvider
    )

    @Synchronized
    fun generateNext(existingBarcodes: Set<String>): String {
        val devIdx = deviceIndexProvider().coerceIn(DeviceIdentity.MIN_DEVICE_INDEX, DeviceIdentity.MAX_DEVICE_INDEX)
        val key = counterKeyForDevice(devIdx)
        var seq = prefs.getLong(key, 0L)
        while (true) {
            seq++
            if (seq > MAX_SEQUENCE) {
                throw IllegalStateException("نفد نطاق الباركود الداخلي لهذا الجهاز (#$devIdx)")
            }
            val candidate = formatInternalEan13(devIdx, seq)
            if (candidate !in existingBarcodes) {
                prefs.edit().putLong(key, seq).apply()
                return candidate
            }
        }
    }

    @Synchronized
    fun generateBatch(
        productIds: List<String>,
        existingBarcodes: Set<String>
    ): Map<String, String> {
        if (productIds.isEmpty()) return emptyMap()
        val devIdx = deviceIndexProvider().coerceIn(DeviceIdentity.MIN_DEVICE_INDEX, DeviceIdentity.MAX_DEVICE_INDEX)
        val key = counterKeyForDevice(devIdx)
        var seq = prefs.getLong(key, 0L)
        val occupied = existingBarcodes.toMutableSet()
        val result = LinkedHashMap<String, String>(productIds.size)

        for (pid in productIds) {
            while (true) {
                seq++
                if (seq > MAX_SEQUENCE) {
                    throw IllegalStateException("نفد نطاق الباركود الداخلي لهذا الجهاز (#$devIdx)")
                }
                val candidate = formatInternalEan13(devIdx, seq)
                if (occupied.add(candidate)) {
                    result[pid] = candidate
                    break
                }
            }
        }
        prefs.edit().putLong(key, seq).apply()
        return result
    }

    companion object {
        const val PREFS_NAME = "matgari_internal_barcode_gen_prefs"
        const val INTERNAL_PREFIX = "2"
        const val MAX_SEQUENCE = 999_999_999L

        private fun counterKeyForDevice(deviceIndex: Int): String = "ean13_seq_dev_$deviceIndex"

        fun formatInternalEan13(deviceIndex: Int, sequence: Long): String {
            require(deviceIndex in 0..99) { "deviceIndex خارج النطاق: $deviceIndex" }
            require(sequence in 1L..MAX_SEQUENCE) { "التسلسل خارج النطاق: $sequence" }
            val first12 = String.format(Locale.US, "%s%02d%09d", INTERNAL_PREFIX, deviceIndex, sequence)
            val checkDigit = BarcodeValidator.computeEan13CheckDigit(first12)
            return first12 + checkDigit
        }
    }
}

/**
 * ترميز صور الباركود عبر ZXing (`MultiFormatWriter`) بأبيض وأسود نقي مع quiet zone ودعم fallback آمن إلى Code128.
 */
object BarcodeBitmapEncoder {

    fun encode(
        rawValue: String,
        requestedSymbology: BarcodeSymbology,
        widthPx: Int,
        heightPx: Int,
        quietZoneModules: Int = 4,
        allowFallbackToCode128: Boolean = true
    ): BarcodeEncodeResult {
        val safeWidth = widthPx.coerceIn(60, 2400)
        val safeHeight = heightPx.coerceIn(30, 2400)

        val validation = BarcodeValidator.validateForSymbology(rawValue, requestedSymbology)
        var targetSymbology = requestedSymbology
        var targetValue = validation.normalizedValue
        var usedFallback = false
        var warning: String? = validation.errorMessageAr

        if (!validation.isValid) {
            if (allowFallbackToCode128 && requestedSymbology != BarcodeSymbology.CODE_128) {
                val c128Check = BarcodeValidator.validateForSymbology(rawValue, BarcodeSymbology.CODE_128)
                if (c128Check.isValid) {
                    targetSymbology = BarcodeSymbology.CODE_128
                    targetValue = c128Check.normalizedValue
                    usedFallback = true
                    warning = "تعذر الترميز بصيغة ${requestedSymbology.labelAr} (${validation.errorMessageAr}) — تم التحويل تلقائياً إلى Code 128."
                } else {
                    return BarcodeEncodeResult(null, requestedSymbology, rawValue, false, validation.errorMessageAr)
                }
            } else {
                return BarcodeEncodeResult(null, requestedSymbology, rawValue, false, validation.errorMessageAr)
            }
        }

        val hints = EnumMap<EncodeHintType, Any>(EncodeHintType::class.java).apply {
            put(EncodeHintType.MARGIN, quietZoneModules.coerceIn(0, 20))
            put(EncodeHintType.CHARACTER_SET, "UTF-8")
        }

        return try {
            val encodeWidth = if (targetSymbology == BarcodeSymbology.QR_CODE) minOf(safeWidth, safeHeight) else safeWidth
            val encodeHeight = if (targetSymbology == BarcodeSymbology.QR_CODE) encodeWidth else safeHeight
            val bitMatrix = MultiFormatWriter().encode(
                targetValue,
                targetSymbology.zxingFormat,
                encodeWidth,
                encodeHeight,
                hints
            )
            val w = bitMatrix.width
            val h = bitMatrix.height
            val pixels = IntArray(w * h)
            for (y in 0 until h) {
                val rowOffset = y * w
                for (x in 0 until w) {
                    pixels[rowOffset + x] = if (bitMatrix[x, y]) Color.BLACK else Color.WHITE
                }
            }
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
            BarcodeEncodeResult(
                bitmap = bitmap,
                effectiveSymbology = targetSymbology,
                encodedValue = targetValue,
                usedFallback = usedFallback,
                warningMessageAr = warning
            )
        } catch (e: Exception) {
            BarcodeEncodeResult(
                bitmap = null,
                effectiveSymbology = targetSymbology,
                encodedValue = targetValue,
                usedFallback = usedFallback,
                warningMessageAr = "فشل توليد صورة الباركود: ${e.message ?: "قيمة غير مدعومة"}"
            )
        }
    }
}
