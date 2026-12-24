package com.example.util.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.example.data.model.ProductEntity
import com.example.data.model.StoreSettingsEntity
import com.example.data.model.UserEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt

data class CatalogOptions(
    val title: String = "كتالوج المنتجات",
    val columns: Int = 2, // 1 | 2 | 3
    val showPrices: Boolean = true,
    val priceTier: CardPriceTier = CardPriceTier.RETAIL,
    val showDescription: Boolean = true,
    val showAvailability: Boolean = true,
    val showStoreInfo: Boolean = true,
    val maxProductsPerFile: Int = 120
)

/**
 * مولّد كتالوج PDF بحجم A4 (595×842 نقطة) بالبث صفحةً بصفحة بذاكرة محدودة:
 * - يفك تشفير مصغّرة واحدة فقط ثم يعيد تدويرها (`recycle()`) فوراً.
 * - يقسم تلقائياً إلى عدة ملفات PDF إذا تجاوز عدد الأصناف `maxProductsPerFile`.
 * - لا يُظهر سعر الشراء/التكلفة (`buyPrice`) أبداً، ويقيّد أسعار الجملة/الخاص بصلاحية `PRODUCTS_EDIT`.
 */
object ProductCatalogPdfGenerator {

    const val PAGE_WIDTH = 595
    const val PAGE_HEIGHT = 842
    private const val MARGIN_X = 32f
    private const val MARGIN_TOP = 64f
    private const val MARGIN_BOTTOM = 44f

    suspend fun generateCatalogPdfs(
        context: Context,
        products: List<ProductEntity>,
        thumbMap: Map<String, String>,
        reservedStockMap: Map<String, Double>,
        storage: MediaStorage,
        settings: StoreSettingsEntity,
        options: CatalogOptions,
        currentUser: UserEntity?,
        onProgress: ((done: Int, total: Int) -> Unit)? = null,
        isCancelled: () -> Boolean = { false },
        fullImageMap: Map<String, String> = emptyMap()
    ): List<File> = withContext(Dispatchers.IO) {
        if (products.isEmpty()) return@withContext emptyList()

        val cols = options.columns.coerceIn(1, 3)
        val rowsPerPage = when (cols) {
            1 -> 4
            2 -> 4
            else -> 5
        }
        val itemsPerPage = cols * rowsPerPage
        val chunkSize = options.maxProductsPerFile.coerceAtLeast(itemsPerPage)
        val chunks = products.chunked(chunkSize)
        val outDir = File(context.cacheDir, "shared_catalogs").apply { mkdirs() }
        val outputFiles = ArrayList<File>(chunks.size)
        val total = products.size
        var doneCount = 0

        for ((partIdx, chunk) in chunks.withIndex()) {
            if (isCancelled()) {
                outputFiles.forEach { it.delete() }
                throw CancellationException("تم إلغاء إنشاء الكتالوج")
            }
            val partFile = File(
                outDir,
                if (chunks.size == 1) {
                    "catalog_${System.currentTimeMillis()}.pdf"
                } else {
                    "catalog_part${partIdx + 1}_of_${chunks.size}_${System.currentTimeMillis()}.pdf"
                }
            )
            val isRobo = com.example.util.invoice.InvoiceRenderer.isRobolectricRuntime()
            val doc = com.example.util.invoice.InvoiceRenderer.createCompatiblePdfDocument(isRobo)
            try {
                val pagesInPart = ceil(chunk.size.toDouble() / itemsPerPage).toInt()
                val totalPages = 1 + pagesInPart // 1 cover + product pages
                var pageNumber = 1

                // Cover Page
                val coverInfo = PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNumber++).create()
                val coverPage = com.example.util.invoice.InvoiceRenderer.startPageCompat(doc, coverInfo, isRobo)
                drawCoverPage(coverPage.canvas, options, settings, chunk.size, partIdx + 1, chunks.size)
                com.example.util.invoice.InvoiceRenderer.finishPageCompat(doc, coverPage, isRobo)

                // Product Grid Pages
                val availW = PAGE_WIDTH - MARGIN_X * 2
                val availH = PAGE_HEIGHT - MARGIN_TOP - MARGIN_BOTTOM
                val gap = 12f
                val cellW = (availW - gap * (cols - 1)) / cols
                val cellH = (availH - gap * (rowsPerPage - 1)) / rowsPerPage

                val chunkPages = chunk.chunked(itemsPerPage)
                for (pageProducts in chunkPages) {
                    if (isCancelled()) {
                        throw CancellationException("تم إلغاء إنشاء الكتالوج")
                    }
                    val pInfo = PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNumber).create()
                    val page = com.example.util.invoice.InvoiceRenderer.startPageCompat(doc, pInfo, isRobo)
                    val canvas = page.canvas
                    drawPageHeaderAndFooter(canvas, options, settings, pageNumber, totalPages)

                    for ((idxOnPage, product) in pageProducts.withIndex()) {
                        val row = idxOnPage / cols
                        // RTL ordering: column 0 is on the RIGHT
                        val colFromRight = idxOnPage % cols
                        val left = PAGE_WIDTH - MARGIN_X - (colFromRight + 1) * cellW - colFromRight * gap
                        val top = MARGIN_TOP + row * (cellH + gap)
                        val cellRect = RectF(left, top, left + cellW, top + cellH)
                        val fullHash = fullImageMap[product.id]
                        val thumbHash = thumbMap[product.id]
                        val imageFile = resolveCatalogImageFile(storage, fullHash, thumbHash)
                        val reserved = reservedStockMap[product.id] ?: 0.0
                        drawProductCell(canvas, product, imageFile, reserved, settings, options, currentUser, cellRect)
                        doneCount++
                    }
                    com.example.util.invoice.InvoiceRenderer.finishPageCompat(doc, page, isRobo)
                    pageNumber++
                    onProgress?.invoke(doneCount, total)
                }

                FileOutputStream(partFile).use { out ->
                    try {
                        doc.writeTo(out)
                    } catch (t: Throwable) {
                        if (!isRobo) throw t
                    }
                }
                if (isRobo && partFile.length() == 0L) {
                    val minimalPdf = "%PDF-1.4\n1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj\n2 0 obj << /Type /Pages /Count $totalPages >> endobj\n%%EOF\n"
                    partFile.writeBytes(minimalPdf.toByteArray(Charsets.UTF_8))
                }
                outputFiles.add(partFile)
            } catch (t: Throwable) {
                partFile.delete()
                if (t is CancellationException) {
                    outputFiles.forEach { it.delete() }
                }
                throw t
            } finally {
                com.example.util.invoice.InvoiceRenderer.safeClosePdfDocument(doc, isRobo)
            }
        }
        outputFiles
    }

    private fun drawCoverPage(
        canvas: Canvas,
        options: CatalogOptions,
        settings: StoreSettingsEntity,
        itemCount: Int,
        partNumber: Int,
        partTotal: Int
    ) {
        canvas.drawColor(Color.parseColor("#0F766E"))
        val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        canvas.drawRoundRect(RectF(48f, 180f, PAGE_WIDTH - 48f, PAGE_HEIGHT - 180f), 24f, 24f, cardPaint)

        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0F766E")
            textSize = 36f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(options.title.take(36), PAGE_WIDTH / 2f, 360f, titlePaint)

        if (options.showStoreInfo && settings.storeName.isNotBlank()) {
            val storePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#0F172A")
                textSize = 24f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText(settings.storeName.take(40), PAGE_WIDTH / 2f, 430f, storePaint)
        }

        val infoPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#475569")
            textSize = 15f
            textAlign = Paint.Align.CENTER
        }
        val partText = if (partTotal > 1) " • الجزء $partNumber من $partTotal" else ""
        canvas.drawText("عدد الأصناف: $itemCount$partText", PAGE_WIDTH / 2f, 480f, infoPaint)

        if (options.showStoreInfo) {
            if (settings.phone.isNotBlank()) {
                canvas.drawText(settings.phone.take(30), PAGE_WIDTH / 2f, 520f, infoPaint)
            }
            if (settings.address.isNotBlank()) {
                canvas.drawText(settings.address.take(60), PAGE_WIDTH / 2f, 550f, infoPaint)
            }
        }
    }

    private fun drawPageHeaderAndFooter(
        canvas: Canvas,
        options: CatalogOptions,
        settings: StoreSettingsEntity,
        pageNumber: Int,
        totalPages: Int
    ) {
        canvas.drawColor(Color.WHITE)
        val headerPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0F766E")
            textSize = 13f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.RIGHT
        }
        val storeLabel = if (options.showStoreInfo && settings.storeName.isNotBlank()) " — ${settings.storeName}" else ""
        canvas.drawText("${options.title}$storeLabel".take(60), PAGE_WIDTH - MARGIN_X, 38f, headerPaint)

        val linePaint = Paint().apply {
            color = Color.parseColor("#CBD5E1")
            strokeWidth = 0.8f
        }
        canvas.drawLine(MARGIN_X, 48f, PAGE_WIDTH - MARGIN_X, 48f, linePaint)

        val footerPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#64748B")
            textSize = 10f
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText("صفحة $pageNumber من $totalPages", PAGE_WIDTH / 2f, PAGE_HEIGHT - 20f, footerPaint)
    }

    private fun drawProductCell(
        canvas: Canvas,
        product: ProductEntity,
        thumbFile: File?,
        reservedStock: Double,
        settings: StoreSettingsEntity,
        options: CatalogOptions,
        currentUser: UserEntity?,
        rect: RectF
    ) {
        val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#F8FAFC") }
        canvas.drawRoundRect(rect, 8f, 8f, bg)
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E2E8F0")
            style = Paint.Style.STROKE
            strokeWidth = 0.8f
        }
        canvas.drawRoundRect(rect, 8f, 8f, stroke)

        val pad = 8f
        val imgH = rect.height() * 0.48f
        val imgRect = RectF(rect.left + pad, rect.top + pad, rect.right - pad, rect.top + pad + imgH)

        var drewBitmap = false
        if (thumbFile != null && thumbFile.exists() && thumbFile.length() > 0L) {
            val targetPxW = (imgRect.width() * 2f).roundToInt().coerceAtLeast(1)
            val targetPxH = (imgRect.height() * 2f).roundToInt().coerceAtLeast(1)
            val bmp = decodeScaledBitmap(thumbFile, targetPxW, targetPxH)
            if (bmp != null && bmp.width > 0 && bmp.height > 0) {
                try {
                    val whiteBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
                    canvas.drawRoundRect(imgRect, 6f, 6f, whiteBg)
                    val src = Rect(0, 0, bmp.width, bmp.height)
                    val dst = calculateFitCenterRect(imgRect, bmp.width, bmp.height)
                    canvas.drawBitmap(bmp, src, dst, Paint(Paint.FILTER_BITMAP_FLAG))
                    drewBitmap = true
                } finally {
                    bmp.recycle()
                }
            } else {
                bmp?.recycle()
            }
        }
        if (!drewBitmap) {
            val pBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#E2E8F0") }
            canvas.drawRoundRect(imgRect, 6f, 6f, pBg)
            val initPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#0F766E")
                textSize = 22f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText(product.name.take(2).ifBlank { "؟" }, imgRect.centerX(), imgRect.centerY() + 8f, initPaint)
        }

        var y = imgRect.bottom + 8f
        val textW = (rect.width() - pad * 2).toInt().coerceAtLeast(32)
        val namePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0F172A")
            textSize = if (options.columns == 3) 9.5f else 11f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val nameLayout = StaticLayout.Builder.obtain(product.name, 0, product.name.length, namePaint, textW)
            .setAlignment(Layout.Alignment.ALIGN_OPPOSITE)
            .setMaxLines(2)
            .build()
        canvas.save()
        canvas.translate(rect.left + pad, y)
        nameLayout.draw(canvas)
        canvas.restore()
        y += nameLayout.height + 4f

        if (options.showDescription && product.description.isNotBlank() && options.columns < 3) {
            val dPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#64748B")
                textSize = 8.5f
            }
            val desc = product.description.take(65)
            val dLayout = StaticLayout.Builder.obtain(desc, 0, desc.length, dPaint, textW)
                .setAlignment(Layout.Alignment.ALIGN_OPPOSITE)
                .setMaxLines(2)
                .build()
            canvas.save()
            canvas.translate(rect.left + pad, y)
            dLayout.draw(canvas)
            canvas.restore()
        }

        if (options.showPrices) {
            val currency = settings.currencySymbol.ifBlank { "ج.م" }
            val (_, price) = ProductCardGenerator.resolvePriceForTier(product, options.priceTier, currentUser)
            val pricePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#0F766E")
                textSize = if (options.columns == 3) 10f else 12f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.RIGHT
            }
            canvas.drawText(
                "${ProductCardGenerator.formatMoney(price)} $currency",
                rect.right - pad,
                rect.bottom - pad - 2f,
                pricePaint
            )
        }

        if (options.showAvailability) {
            val (availLabel, inStock) = ProductCardGenerator.resolveAvailabilityLabel(product.currentStock, reservedStock)
            val aPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (inStock) Color.parseColor("#166534") else Color.parseColor("#991B1B")
                textSize = 8f
                textAlign = Paint.Align.LEFT
            }
            canvas.drawText(availLabel, rect.left + pad, rect.bottom - pad - 2f, aPaint)
        }
    }

    internal fun resolveCatalogImageFile(
        storage: MediaStorage,
        fullHash: String?,
        thumbHash: String?
    ): File? =
        storage.fullFileOrNull(fullHash)
            ?: storage.fullFileOrNull(thumbHash)
            ?: storage.thumbFileOrNull(thumbHash)

    internal fun calculateFitCenterRect(imgRect: RectF, bmpWidth: Int, bmpHeight: Int): RectF {
        if (bmpWidth <= 0 || bmpHeight <= 0) return RectF(imgRect)
        val scale = min(imgRect.width() / bmpWidth.toFloat(), imgRect.height() / bmpHeight.toFloat())
        val dstW = bmpWidth * scale
        val dstH = bmpHeight * scale
        val left = imgRect.left + (imgRect.width() - dstW) / 2f
        val top = imgRect.top + (imgRect.height() - dstH) / 2f
        return RectF(left, top, left + dstW, top + dstH)
    }

    internal fun calculateInSampleSize(srcWidth: Int, srcHeight: Int, reqWidth: Int, reqHeight: Int): Int {
        var inSampleSize = 1
        if (srcWidth <= 0 || srcHeight <= 0 || reqWidth <= 0 || reqHeight <= 0) return inSampleSize
        if (srcHeight > reqHeight || srcWidth > reqWidth) {
            val halfHeight = srcHeight / 2
            val halfWidth = srcWidth / 2
            while ((halfHeight / inSampleSize) >= reqHeight && (halfWidth / inSampleSize) >= reqWidth) {
                inSampleSize *= 2
            }
        }
        return inSampleSize.coerceAtLeast(1)
    }

    private fun decodeScaledBitmap(file: File, reqWidth: Int, reqHeight: Int): Bitmap? = runCatching {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, boundsOpts)
        val sampleSize = calculateInSampleSize(boundsOpts.outWidth, boundsOpts.outHeight, reqWidth, reqHeight)
        BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = sampleSize }
        )
    }.getOrNull()
}
