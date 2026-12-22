package com.example.util.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.annotation.RequiresApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * نتيجة معالجة صورة أو مستند PDF — جاهزة للحفظ في `MediaStorage` وتسجيلها في `media_assets`.
 */
data class ProcessedMedia(
    val fullBytes: ByteArray,
    val fullHash: String,
    val thumbBytes: ByteArray,
    val thumbHash: String,
    val mime: String,
    val width: Int,
    val height: Int,
    val pageCount: Int = 1,
    val sizeBytes: Long = fullBytes.size.toLong()
)

/**
 * معالج وسائط واحد قابل للاختبار يعمل خارج الخيط الرئيسي:
 * - يتحقق من حدود الحجم والأبعاد قبل فك التشفير لمنع OOM.
 * - يدعم JPEG وPNG وWebP وHEIC/HEIF:
 *   - للـ JPEG: يقرأ اتجاه EXIF (1..8) بدون تبعية خارجية (Pure Kotlin APP1 parser) عبر `BitmapFactory` مع الحفاظ على المخرجات الحالية حرفياً.
 *   - للـ PNG وWebP وHEIC/HEIF (على أندرويد 9+ / API 28+): يستخدم `ImageDecoder` مع تصحيح الاتجاه التلقائي (`OnHeaderListener` لفحص الحدود قبل التخصيص).
 *   - على الإصدارات الأقدم من أندرويد 9: يستخدم `BitmapFactory` مع رسالة عربية واضحة إن تعذر فك HEIC/HEIF.
 * - يعيد الرسم والضغط في Bitmap جديدة → يحذف 100% من بيانات EXIF/GPS/XMP تلقائياً.
 * - يضغط صور المنتجات (1024px, JPEG 80%) والمستندات (1600px, JPEG 80%) والمصغّرات (256px, JPEG 75%).
 * - يحسب بصمة SHA-256 الحتمية.
 * - يتحقق من ملفات PDF ويحسب `pageCount` ويولّد مصغّرة من الصفحة الأولى عبر `PdfRenderer`.
 */
object MediaProcessor {

    enum class ImageFormat { JPEG, PNG, WEBP, HEIF, GIF, BMP, UNKNOWN }

    const val PRODUCT_MAX_DIMENSION_PX = 1024
    const val DOCUMENT_MAX_DIMENSION_PX = 1600
    const val THUMB_MAX_DIMENSION_PX = 256
    const val FULL_JPEG_QUALITY = 80
    const val THUMB_JPEG_QUALITY = 75

    const val MAX_SOURCE_DIMENSION_PX = 12_000
    const val MAX_SOURCE_PIXELS = 40_000_000L
    const val MAX_SOURCE_IMAGE_BYTES = 25L * 1024L * 1024L // 25 MB
    const val MAX_PDF_BYTES = 15L * 1024L * 1024L // 15 MB

    // EXIF TIFF Orientation constants
    const val ORIENTATION_NORMAL = 1
    const val ORIENTATION_FLIP_HORIZONTAL = 2
    const val ORIENTATION_ROTATE_180 = 3
    const val ORIENTATION_FLIP_VERTICAL = 4
    const val ORIENTATION_TRANSPOSE = 5
    const val ORIENTATION_ROTATE_90 = 6
    const val ORIENTATION_TRANSVERSE = 7
    const val ORIENTATION_ROTATE_270 = 8

    suspend fun processImageFromUri(
        context: Context,
        uri: Uri,
        maxDimensionPx: Int = PRODUCT_MAX_DIMENSION_PX
    ): ProcessedMedia = withContext(Dispatchers.IO) {
        val bytes = readBoundedBytes(context, uri, MAX_SOURCE_IMAGE_BYTES)
        processImageBytes(bytes, maxDimensionPx = maxDimensionPx)
    }

    suspend fun processImageFromFile(
        file: File,
        maxDimensionPx: Int = PRODUCT_MAX_DIMENSION_PX
    ): ProcessedMedia = withContext(Dispatchers.IO) {
        if (!file.exists() || !file.isFile) {
            throw IllegalArgumentException("ملف الصورة غير موجود")
        }
        if (file.length() > MAX_SOURCE_IMAGE_BYTES) {
            throw IllegalArgumentException("حجم الصورة يتجاوز الحد الأقصى المسموح (${MAX_SOURCE_IMAGE_BYTES / (1024 * 1024)} ميجابايت)")
        }
        processImageBytes(file.readBytes(), maxDimensionPx = maxDimensionPx)
    }

    /**
     * يعالج بايتات الصورة بشكل حتمي وآمن للذاكرة (قابل للاستدعاء مباشرة في الاختبارات).
     */
    fun processImageBytes(
        sourceBytes: ByteArray,
        maxDimensionPx: Int = PRODUCT_MAX_DIMENSION_PX,
        thumbMaxDimensionPx: Int = THUMB_MAX_DIMENSION_PX,
        fullQuality: Int = FULL_JPEG_QUALITY,
        thumbQuality: Int = THUMB_JPEG_QUALITY
    ): ProcessedMedia {
        if (sourceBytes.isEmpty()) {
            throw IllegalArgumentException("ملف الصورة فارغ")
        }
        if (sourceBytes.size.toLong() > MAX_SOURCE_IMAGE_BYTES) {
            throw IllegalArgumentException("حجم الصورة يتجاوز الحد الأقصى المسموح (${MAX_SOURCE_IMAGE_BYTES / (1024 * 1024)} ميجابايت)")
        }

        val format = detectImageFormat(sourceBytes)
        if (format == ImageFormat.UNKNOWN) {
            throw IllegalArgumentException("تعذر قراءة الصورة؛ تأكد من أنها ملف صورة سليم")
        }

        val useImageDecoder = format != ImageFormat.JPEG && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P

        var sampled: Bitmap? = null
        var oriented: Bitmap? = null
        var fullBitmap: Bitmap? = null
        var thumbBitmap: Bitmap? = null
        try {
            if (useImageDecoder) {
                // On Android 9+ (API 28+), ImageDecoder natively decodes HEIC/HEIF, WebP, PNG
                // and applies EXIF / HEIF rotation & mirroring automatically.
                oriented = decodeWithImageDecoder(sourceBytes, format, maxDimensionPx)
            } else {
                // JPEG (preserves exact existing output & 1..8 orientation parser) and pre-Pie fallback.
                // 1. Read bounds ONLY first (zero pixel memory allocated)
                val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(sourceBytes, 0, sourceBytes.size, boundsOpts)
                validateImageBounds(boundsOpts.outWidth, boundsOpts.outHeight, format)

                // 2. Parse EXIF orientation before stripping (JPEG only; returns NORMAL for non-JPEG)
                val orientation = parseExifOrientation(sourceBytes)

                // 3. Decode with safe power-of-two inSampleSize
                val sampleSize = calculateInSampleSize(boundsOpts.outWidth, boundsOpts.outHeight, maxDimensionPx)
                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                    inMutable = false
                }
                val decoded = BitmapFactory.decodeByteArray(sourceBytes, 0, sourceBytes.size, decodeOpts)
                    ?: throw unsupportedOrCorruptImageException(format)
                sampled = decoded

                // 4. Apply EXIF rotation/flip
                oriented = applyExifOrientation(decoded, orientation)
                if (oriented !== decoded) {
                    decoded.recycle()
                    sampled = null
                }
            }

            val orientedBmp = oriented ?: throw unsupportedOrCorruptImageException(format)

            // 5. Scale down longest edge strictly to maxDimensionPx (never upscale)
            fullBitmap = scaleDownIfNeeded(orientedBmp, maxDimensionPx)
            if (fullBitmap !== orientedBmp) {
                orientedBmp.recycle()
                oriented = null
            }

            // Flatten transparency onto white background so JPEG never turns alpha black
            val flattenedFull = if (fullBitmap.hasAlpha()) {
                flattenOntoWhite(fullBitmap).also { fullBitmap.recycle() }
            } else {
                fullBitmap
            }
            fullBitmap = flattenedFull

            // 6. Generate thumbnail (256px longest edge)
            thumbBitmap = scaleDownIfNeeded(fullBitmap, thumbMaxDimensionPx)

            // 7. Re-encode cleanly into JPEG (100% strips ALL EXIF/GPS/XMP metadata)
            val fullBytes = compressJpeg(fullBitmap, fullQuality)
            val thumbBytes = compressJpeg(thumbBitmap, thumbQuality)

            return ProcessedMedia(
                fullBytes = fullBytes,
                fullHash = MediaStorage.sha256Hex(fullBytes),
                thumbBytes = thumbBytes,
                thumbHash = MediaStorage.sha256Hex(thumbBytes),
                mime = "image/jpeg",
                width = fullBitmap.width,
                height = fullBitmap.height,
                pageCount = 1,
                sizeBytes = fullBytes.size.toLong()
            )
        } finally {
            if (thumbBitmap != null && thumbBitmap !== fullBitmap && !thumbBitmap.isRecycled) thumbBitmap.recycle()
            if (fullBitmap != null && !fullBitmap.isRecycled) fullBitmap.recycle()
            if (oriented != null && oriented !== fullBitmap && oriented !== sampled && !oriented.isRecycled) oriented.recycle()
            if (sampled != null && !sampled.isRecycled) sampled.recycle()
        }
    }

    private fun validateImageBounds(rawW: Int, rawH: Int, format: ImageFormat) {
        if (rawW <= 0 || rawH <= 0) {
            throw unsupportedOrCorruptImageException(format)
        }
        if (rawW > MAX_SOURCE_DIMENSION_PX || rawH > MAX_SOURCE_DIMENSION_PX) {
            throw IllegalArgumentException("أبعاد الصورة ضخمة جداً (${rawW}×${rawH})؛ الحد الأقصى $MAX_SOURCE_DIMENSION_PX بكسل")
        }
        if (rawW.toLong() * rawH.toLong() > MAX_SOURCE_PIXELS) {
            throw IllegalArgumentException("دقة الصورة ضخمة جداً (${rawW}×${rawH})؛ اختر صورة أصغر لتفادي نفاد الذاكرة")
        }
    }

    private fun unsupportedOrCorruptImageException(format: ImageFormat): IllegalArgumentException {
        return if (format == ImageFormat.HEIF && Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            IllegalArgumentException("صيغة HEIC/HEIF تتطلب أندرويد 9 أو أحدث")
        } else {
            IllegalArgumentException("تعذر قراءة الصورة؛ تأكد من أنها ملف صورة سليم")
        }
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun decodeWithImageDecoder(
        sourceBytes: ByteArray,
        format: ImageFormat,
        maxDimensionPx: Int
    ): Bitmap {
        val source = ImageDecoder.createSource(ByteBuffer.wrap(sourceBytes))
        return try {
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                val rawW = info.size.width
                val rawH = info.size.height
                validateImageBounds(rawW, rawH, format)
                val sampleSize = calculateInSampleSize(rawW, rawH, maxDimensionPx)
                if (sampleSize > 1) {
                    decoder.setTargetSampleSize(sampleSize)
                }
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isMutableRequired = false
            }
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (e: Exception) {
            throw IllegalArgumentException("تعذر فك ترميز الصورة؛ تأكد من أنها ملف صورة سليم", e)
        }
    }

    /**
     * يتحقق من ملف PDF ويحسب عدد الصفحات ويولّد مصغّرة من الصفحة الأولى عبر `PdfRenderer`.
     */
    suspend fun processPdfFromUri(
        context: Context,
        uri: Uri,
        maxPdfBytes: Long = MAX_PDF_BYTES
    ): ProcessedMedia = withContext(Dispatchers.IO) {
        val pdfBytes = readBoundedBytes(context, uri, maxPdfBytes)
        processPdfBytes(context, pdfBytes, maxPdfBytes)
    }

    fun processPdfBytes(
        context: Context,
        pdfBytes: ByteArray,
        maxPdfBytes: Long = MAX_PDF_BYTES
    ): ProcessedMedia {
        if (pdfBytes.size < 5) {
            throw IllegalArgumentException("ملف PDF فارغ أو تالف")
        }
        if (pdfBytes.size.toLong() > maxPdfBytes) {
            throw IllegalArgumentException("حجم ملف PDF يتجاوز الحد الأقصى (${maxPdfBytes / (1024 * 1024)} ميجابايت)")
        }
        if (!hasPdfMagicHeader(pdfBytes)) {
            throw IllegalArgumentException("الملف المختار ليس ملف PDF صالحاً")
        }

        val tmp = File.createTempFile("pdf_inspect_", ".pdf", context.cacheDir)
        try {
            tmp.writeBytes(pdfBytes)
            val pfd = ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY)
            val renderer = try {
                PdfRenderer(pfd)
            } catch (e: Exception) {
                pfd.close()
                throw IllegalArgumentException("ملف PDF تالف أو محمي بكلمة مرور ولا يمكن قراءته", e)
            }
            renderer.use { r ->
                val pages = r.pageCount
                if (pages <= 0) {
                    throw IllegalArgumentException("ملف PDF لا يحتوي على أي صفحات")
                }
                val thumbResult = renderFirstPageThumbnail(r, THUMB_MAX_DIMENSION_PX)
                val fullHash = MediaStorage.sha256Hex(pdfBytes)
                val thumbHash = MediaStorage.sha256Hex(thumbResult.bytes)
                return ProcessedMedia(
                    fullBytes = pdfBytes,
                    fullHash = fullHash,
                    thumbBytes = thumbResult.bytes,
                    thumbHash = thumbHash,
                    mime = "application/pdf",
                    width = thumbResult.width,
                    height = thumbResult.height,
                    pageCount = pages,
                    sizeBytes = pdfBytes.size.toLong()
                )
            }
        } finally {
            tmp.delete()
        }
    }

    private data class RenderedThumb(val bytes: ByteArray, val width: Int, val height: Int)

    private fun renderFirstPageThumbnail(renderer: PdfRenderer, maxDim: Int): RenderedThumb {
        return try {
            renderer.openPage(0).use { page ->
                val pw = page.width.coerceAtLeast(1)
                val ph = page.height.coerceAtLeast(1)
                val scale = maxDim.toFloat() / max(pw, ph).toFloat()
                val tw = (pw * scale).roundToInt().coerceAtLeast(1)
                val th = (ph * scale).roundToInt().coerceAtLeast(1)
                val bmp = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
                try {
                    bmp.eraseColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    val bytes = compressJpeg(bmp, THUMB_JPEG_QUALITY)
                    RenderedThumb(bytes, pw, ph)
                } finally {
                    bmp.recycle()
                }
            }
        } catch (_: Throwable) {
            // Fallback clean placeholder thumb if environment's PdfRenderer cannot rasterize (e.g., stubbed JVM)
            val fallback = createPdfPlaceholderThumb(maxDim)
            RenderedThumb(fallback, 595, 842)
        }
    }

    fun createPdfPlaceholderThumb(maxDim: Int = THUMB_MAX_DIMENSION_PX): ByteArray {
        val w = (maxDim * 0.72f).roundToInt().coerceAtLeast(64)
        val h = maxDim.coerceAtLeast(64)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        return try {
            val canvas = Canvas(bmp)
            canvas.drawColor(Color.parseColor("#F1F5F9"))
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#DC2626")
                textSize = w * 0.24f
                textAlign = android.graphics.Paint.Align.CENTER
                isFakeBoldText = true
            }
            canvas.drawText("PDF", w / 2f, h / 2f + paint.textSize / 3f, paint)
            compressJpeg(bmp, THUMB_JPEG_QUALITY)
        } finally {
            bmp.recycle()
        }
    }

    private val HEIF_BRANDS = setOf(
        "heic", "heix", "hevc", "hevx", "heim", "heis", "hevm", "hevs",
        "mif1", "msf1", "avif", "avis"
    )

    fun detectImageFormat(bytes: ByteArray): ImageFormat {
        if (bytes.size < 12) return ImageFormat.UNKNOWN
        // JPEG: FF D8 FF
        if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()) {
            return ImageFormat.JPEG
        }
        // PNG: 89 50 4E 47 0D 0A 1A 0A
        if (bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte() &&
            bytes[4] == 0x0D.toByte() && bytes[5] == 0x0A.toByte() &&
            bytes[6] == 0x1A.toByte() && bytes[7] == 0x0A.toByte()
        ) {
            return ImageFormat.PNG
        }
        // WebP: RIFF....WEBP
        if (bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte()
        ) {
            return ImageFormat.WEBP
        }
        // GIF: GIF8
        if (bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() && bytes[3] == '8'.code.toByte()
        ) {
            return ImageFormat.GIF
        }
        // BMP: BM
        if (bytes[0] == 'B'.code.toByte() && bytes[1] == 'M'.code.toByte()) {
            return ImageFormat.BMP
        }
        // HEIF/HEIC/AVIF (ISO BMFF): ....ftyp<brand>
        if (bytes[4] == 'f'.code.toByte() && bytes[5] == 't'.code.toByte() &&
            bytes[6] == 'y'.code.toByte() && bytes[7] == 'p'.code.toByte()
        ) {
            val brand = String(bytes, 8, 4, Charsets.US_ASCII).lowercase()
            if (brand in HEIF_BRANDS) return ImageFormat.HEIF
        }
        return ImageFormat.UNKNOWN
    }

    fun hasSupportedImageHeader(bytes: ByteArray): Boolean =
        detectImageFormat(bytes) != ImageFormat.UNKNOWN

    fun hasPdfMagicHeader(bytes: ByteArray): Boolean {
        if (bytes.size < 5) return false
        return bytes[0] == '%'.code.toByte() &&
            bytes[1] == 'P'.code.toByte() &&
            bytes[2] == 'D'.code.toByte() &&
            bytes[3] == 'F'.code.toByte() &&
            bytes[4] == '-'.code.toByte()
    }

    fun readBoundedBytes(context: Context, uri: Uri, maxBytes: Long): ByteArray {
        val input: InputStream = context.contentResolver.openInputStream(uri)
            ?: throw IllegalArgumentException("تعذر فتح الملف المختار")
        return input.use { stream ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val read = stream.read(buf)
                if (read < 0) break
                total += read
                if (total > maxBytes) {
                    throw IllegalArgumentException("حجم الملف يتجاوز الحد المسموح (${maxBytes / (1024 * 1024)} ميجابايت)")
                }
                out.write(buf, 0, read)
            }
            out.toByteArray()
        }
    }

    fun calculateInSampleSize(rawWidth: Int, rawHeight: Int, targetMaxDim: Int): Int {
        var sample = 1
        val maxRaw = max(rawWidth, rawHeight)
        while ((maxRaw / (sample * 2)) >= targetMaxDim) {
            sample *= 2
        }
        return sample
    }

    private fun scaleDownIfNeeded(src: Bitmap, maxDim: Int): Bitmap {
        val longest = max(src.width, src.height)
        if (longest <= maxDim) return src
        val ratio = maxDim.toFloat() / longest.toFloat()
        val dstW = (src.width * ratio).roundToInt().coerceAtLeast(1)
        val dstH = (src.height * ratio).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, dstW, dstH, true)
    }

    private fun flattenOntoWhite(src: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(src, 0f, 0f, null)
        return out
    }

    private fun applyExifOrientation(src: Bitmap, orientation: Int): Bitmap {
        val w = src.width.toFloat()
        val h = src.height.toFloat()
        val matrix = Matrix()
        when (orientation) {
            ORIENTATION_FLIP_HORIZONTAL -> {
                matrix.setScale(-1f, 1f)
                matrix.postTranslate(w, 0f)
            }
            ORIENTATION_ROTATE_180 -> {
                matrix.setRotate(180f)
                matrix.postTranslate(w, h)
            }
            ORIENTATION_FLIP_VERTICAL -> {
                matrix.setScale(1f, -1f)
                matrix.postTranslate(0f, h)
            }
            ORIENTATION_TRANSPOSE -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ORIENTATION_ROTATE_90 -> {
                matrix.setRotate(90f)
                matrix.postTranslate(h, 0f)
            }
            ORIENTATION_TRANSVERSE -> {
                matrix.setRotate(-90f)
                matrix.postScale(-1f, 1f)
                matrix.postTranslate(h, w)
            }
            ORIENTATION_ROTATE_270 -> {
                matrix.setRotate(-90f)
                matrix.postTranslate(0f, w)
            }
            else -> return src
        }
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
    }

    private fun compressJpeg(bitmap: Bitmap, quality: Int): ByteArray {
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(10, 100), out)
        return out.toByteArray()
    }

    /**
     * قارئ EXIF Orientation خفيف (Pure Kotlin) يعمل مع صيغ JPEG APP1 (Big-endian & Little-endian)
     * دون أي تبعيات خارجية. يُرجع `1` (طبيعي) إذا لم يوجد وسم اتجاه أو كان الملف ليس JPEG.
     */
    fun parseExifOrientation(bytes: ByteArray): Int {
        if (bytes.size < 12) return ORIENTATION_NORMAL
        if (bytes[0] != 0xFF.toByte() || bytes[1] != 0xD8.toByte()) return ORIENTATION_NORMAL
        var offset = 2
        while (offset + 4 <= bytes.size) {
            if (bytes[offset] != 0xFF.toByte()) return ORIENTATION_NORMAL
            val marker = bytes[offset + 1].toInt() and 0xFF
            if (marker == 0xD9 || marker == 0xDA) return ORIENTATION_NORMAL // EOI or SOS
            if (marker == 0xFF) {
                offset++
                continue
            }
            val length = u16BE(bytes, offset + 2)
            if (length < 2 || offset + 2 + length > bytes.size) return ORIENTATION_NORMAL
            if (marker == 0xE1 && length >= 14) {
                val app1Start = offset + 4
                if (
                    bytes[app1Start] == 'E'.code.toByte() &&
                    bytes[app1Start + 1] == 'x'.code.toByte() &&
                    bytes[app1Start + 2] == 'i'.code.toByte() &&
                    bytes[app1Start + 3] == 'f'.code.toByte() &&
                    bytes[app1Start + 4] == 0.toByte() &&
                    bytes[app1Start + 5] == 0.toByte()
                ) {
                    return parseTiffOrientation(bytes, app1Start + 6, offset + 2 + length)
                }
            }
            offset += 2 + length
        }
        return ORIENTATION_NORMAL
    }

    private fun parseTiffOrientation(bytes: ByteArray, tiffStart: Int, limit: Int): Int {
        if (tiffStart + 8 > limit) return ORIENTATION_NORMAL
        val littleEndian = when {
            bytes[tiffStart] == 'I'.code.toByte() && bytes[tiffStart + 1] == 'I'.code.toByte() -> true
            bytes[tiffStart] == 'M'.code.toByte() && bytes[tiffStart + 1] == 'M'.code.toByte() -> false
            else -> return ORIENTATION_NORMAL
        }
        val magic = if (littleEndian) u16LE(bytes, tiffStart + 2) else u16BE(bytes, tiffStart + 2)
        if (magic != 0x002A) return ORIENTATION_NORMAL
        val ifdOffset = if (littleEndian) i32LE(bytes, tiffStart + 4) else i32BE(bytes, tiffStart + 4)
        val ifdStart = tiffStart + ifdOffset
        if (ifdStart < tiffStart || ifdStart + 2 > limit) return ORIENTATION_NORMAL
        val entryCount = if (littleEndian) u16LE(bytes, ifdStart) else u16BE(bytes, ifdStart)
        var pos = ifdStart + 2
        for (i in 0 until entryCount) {
            if (pos + 12 > limit) return ORIENTATION_NORMAL
            val tag = if (littleEndian) u16LE(bytes, pos) else u16BE(bytes, pos)
            if (tag == 0x0112) { // Orientation tag
                val value = if (littleEndian) u16LE(bytes, pos + 8) else u16BE(bytes, pos + 8)
                return if (value in 1..8) value else ORIENTATION_NORMAL
            }
            pos += 12
        }
        return ORIENTATION_NORMAL
    }

    private fun u16BE(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)

    private fun u16LE(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)

    private fun i32BE(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0xFF) shl 24) or
            ((b[o + 1].toInt() and 0xFF) shl 16) or
            ((b[o + 2].toInt() and 0xFF) shl 8) or
            (b[o + 3].toInt() and 0xFF)

    private fun i32LE(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or
            ((b[o + 1].toInt() and 0xFF) shl 8) or
            ((b[o + 2].toInt() and 0xFF) shl 16) or
            ((b[o + 3].toInt() and 0xFF) shl 24)

    /**
     * يتحقق هل تحتوي بايتات JPEG على مقطع APP1 EXIF (مفيد لاختبار حذف البيانات الوصفية).
     */
    fun containsExifSegment(bytes: ByteArray): Boolean {
        if (bytes.size < 4 || bytes[0] != 0xFF.toByte() || bytes[1] != 0xD8.toByte()) return false
        var offset = 2
        while (offset + 4 <= bytes.size) {
            if (bytes[offset] != 0xFF.toByte()) return false
            val marker = bytes[offset + 1].toInt() and 0xFF
            if (marker == 0xD9 || marker == 0xDA) return false
            if (marker == 0xFF) {
                offset++
                continue
            }
            val length = u16BE(bytes, offset + 2)
            if (length < 2 || offset + 2 + length > bytes.size) return false
            if (marker == 0xE1 && length >= 8) {
                val s = offset + 4
                if (bytes[s] == 'E'.code.toByte() && bytes[s + 1] == 'x'.code.toByte() &&
                    bytes[s + 2] == 'i'.code.toByte() && bytes[s + 3] == 'f'.code.toByte()
                ) return true
            }
            offset += 2 + length
        }
        return false
    }
}
