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
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.example.data.model.Permissions
import com.example.data.model.ProductEntity
import com.example.data.model.StoreSettingsEntity
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

enum class CardPriceTier(val labelAr: String) {
    RETAIL("سعر البيع"),
    WHOLESALE("سعر الجملة"),
    SPECIAL("سعر خاص")
}

data class ProductCardOptions(
    val showImages: Boolean = true,
    val showName: Boolean = true,
    val showPrice: Boolean = true,
    val priceTier: CardPriceTier = CardPriceTier.RETAIL,
    val showDescription: Boolean = true,
    val showUnit: Boolean = true,
    val showBrand: Boolean = true,
    val showAvailability: Boolean = true,
    val showStoreInfo: Boolean = true,
    val maxImages: Int = 3
)

/**
 * مولّد بطاقة المنتج (1080 × 1350) بتنسيق RTL لمشاركتها مع العملاء:
 * - لا يُظهر سعر الشراء/التكلفة (`buyPrice`) إطلاقاً تحت أي ظرف.
 * - سعرا الجملة والخاص مقيدان بصلاحية `PRODUCTS_EDIT` (وإلا يُعرض سعر البيع العادي فقط).
 * - حالة التوفر تُحسب من المتاح الفعلي (`currentStock - reservedStock`).
 */
object ProductCardGenerator {

    const val CARD_WIDTH = 1080
    const val CARD_HEIGHT = 1350

    fun canUseRestrictedPriceTier(user: UserEntity?): Boolean {
        if (user == null || !user.isActive) return false
        return user.role == UserRole.ADMIN.name || user.hasPermission(Permissions.PRODUCTS_EDIT)
    }

    fun resolveEffectivePriceTier(requested: CardPriceTier, user: UserEntity?): CardPriceTier {
        if (requested == CardPriceTier.RETAIL) return CardPriceTier.RETAIL
        return if (canUseRestrictedPriceTier(user)) requested else CardPriceTier.RETAIL
    }

    fun resolvePriceForTier(product: ProductEntity, requested: CardPriceTier, user: UserEntity?): Pair<CardPriceTier, Double> {
        val tier = resolveEffectivePriceTier(requested, user)
        val price = when (tier) {
            CardPriceTier.RETAIL -> product.sellPrice
            CardPriceTier.WHOLESALE -> if (product.wholesalePrice > 0.0) product.wholesalePrice else product.sellPrice
            CardPriceTier.SPECIAL -> if (product.specialPrice > 0.0) product.specialPrice else product.sellPrice
        }
        return tier to price
    }

    fun resolveAvailabilityLabel(currentStock: Double, reservedStock: Double): Pair<String, Boolean> {
        val available = currentStock - reservedStock
        return when {
            available <= 0.0 -> "غير متوفر حالياً" to false
            available <= 5.0 -> "كمية محدودة" to true
            else -> "متوفر" to true
        }
    }

    fun buildShareCaption(
        product: ProductEntity,
        reservedStock: Double,
        settings: StoreSettingsEntity,
        options: ProductCardOptions,
        currentUser: UserEntity?
    ): String {
        val sb = StringBuilder()
        val currency = settings.currencySymbol.ifBlank { "ج.م" }
        if (options.showName && product.name.isNotBlank()) {
            sb.appendLine(product.name)
        }
        if (options.showBrand && product.brand.isNotBlank()) {
            sb.appendLine("الماركة: ${product.brand}")
        }
        if (options.showPrice) {
            val (tier, price) = resolvePriceForTier(product, options.priceTier, currentUser)
            val priceText = formatMoney(price)
            val unitPart = if (options.showUnit && product.unit.isNotBlank()) " / ${product.unit}" else ""
            sb.appendLine("${tier.labelAr}: $priceText $currency$unitPart")
        }
        if (options.showAvailability) {
            val (availText, _) = resolveAvailabilityLabel(product.currentStock, reservedStock)
            sb.appendLine("التوفر: $availText")
        }
        if (options.showDescription && product.description.isNotBlank()) {
            sb.appendLine(product.description.take(240))
        }
        if (options.showStoreInfo && settings.storeName.isNotBlank()) {
            sb.append(settings.storeName)
            if (settings.phone.isNotBlank()) sb.append(" • ${settings.phone}")
        }
        return sb.toString().trim()
    }

    fun renderCardToBitmap(
        product: ProductEntity,
        imageFiles: List<File>,
        reservedStock: Double,
        settings: StoreSettingsEntity,
        options: ProductCardOptions,
        currentUser: UserEntity?
    ): Bitmap {
        val bmp = Bitmap.createBitmap(CARD_WIDTH, CARD_HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val currency = settings.currencySymbol.ifBlank { "ج.م" }

        // Background
        canvas.drawColor(Color.parseColor("#F8FAFC"))

        val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        canvas.drawRoundRect(RectF(36f, 36f, CARD_WIDTH - 36f, CARD_HEIGHT - 36f), 40f, 40f, cardPaint)

        // Accent header band
        val headerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#0F766E") }
        canvas.drawRoundRect(RectF(36f, 36f, CARD_WIDTH - 36f, 168f), 40f, 40f, headerPaint)
        canvas.drawRect(36f, 110f, CARD_WIDTH - 36f, 168f, headerPaint)

        var y = 112f
        if (options.showStoreInfo) {
            val storePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 42f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.RIGHT
            }
            val storeTitle = settings.storeName.ifBlank { "متجري" }.take(38)
            canvas.drawText(storeTitle, CARD_WIDTH - 78f, y, storePaint)

            if (settings.phone.isNotBlank()) {
                val phonePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.parseColor("#CCFBF1")
                    textSize = 26f
                    textAlign = Paint.Align.LEFT
                }
                canvas.drawText(settings.phone.take(24), 78f, y, phonePaint)
            }
        }

        // Image area (1 / 2 / 3 images or styled fallback)
        val imgTop = 200f
        val imgHeight = 560f
        val imgLeft = 72f
        val imgRight = CARD_WIDTH - 72f
        val imgRect = RectF(imgLeft, imgTop, imgRight, imgTop + imgHeight)

        val validFiles = if (options.showImages) {
            imageFiles.filter { it.exists() && it.length() > 0L }.take(options.maxImages.coerceIn(1, 3))
        } else emptyList()

        if (validFiles.isEmpty()) {
            val placeholderBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#E2E8F0") }
            canvas.drawRoundRect(imgRect, 28f, 28f, placeholderBg)
            val initials = product.name.trim().take(2).ifBlank { "؟" }
            val txtPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#0F766E")
                textSize = 128f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText(initials, imgRect.centerX(), imgRect.centerY() + 42f, txtPaint)
        } else {
            drawImagesGrid(canvas, validFiles, imgRect)
        }

        y = imgTop + imgHeight + 46f

        // Availability pill & Brand
        if (options.showAvailability || (options.showBrand && product.brand.isNotBlank())) {
            if (options.showAvailability) {
                val (availLabel, inStock) = resolveAvailabilityLabel(product.currentStock, reservedStock)
                val pillBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = if (inStock) Color.parseColor("#DCFCE7") else Color.parseColor("#FEE2E2")
                }
                val pillTextColor = if (inStock) Color.parseColor("#166534") else Color.parseColor("#991B1B")
                val pillText = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = pillTextColor
                    textSize = 26f
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    textAlign = Paint.Align.RIGHT
                }
                val tw = pillText.measureText(availLabel)
                val pillRight = CARD_WIDTH - 76f
                val pillRect = RectF(pillRight - tw - 44f, y - 34f, pillRight, y + 18f)
                canvas.drawRoundRect(pillRect, 26f, 26f, pillBg)
                canvas.drawText(availLabel, pillRight - 22f, y + 2f, pillText)
            }
            if (options.showBrand && product.brand.isNotBlank()) {
                val brandPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.parseColor("#475569")
                    textSize = 28f
                    textAlign = Paint.Align.LEFT
                }
                canvas.drawText(product.brand.take(28), 76f, y + 2f, brandPaint)
            }
            y += 66f
        }

        // Product Name (wrapped cleanly for long Arabic names)
        if (options.showName && product.name.isNotBlank()) {
            val namePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#0F172A")
                textSize = 50f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            y = drawWrappedRtlText(canvas, product.name, namePaint, 76f, y, CARD_WIDTH - 152, maxLines = 2) + 22f
        }

        // Description (wrapped cleanly)
        if (options.showDescription && product.description.isNotBlank()) {
            val descPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#475569")
                textSize = 30f
            }
            y = drawWrappedRtlText(canvas, product.description.take(220), descPaint, 76f, y, CARD_WIDTH - 152, maxLines = 3) + 24f
        }

        // Price Card at bottom (NEVER shows buyPrice/cost!)
        if (options.showPrice) {
            val (effectiveTier, price) = resolvePriceForTier(product, options.priceTier, currentUser)
            val priceBoxTop = (CARD_HEIGHT - 242f).coerceAtLeast(y + 12f)
            val priceBox = RectF(72f, priceBoxTop, CARD_WIDTH - 72f, CARD_HEIGHT - 118f)
            val priceBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#F0FDFA") }
            canvas.drawRoundRect(priceBox, 28f, 28f, priceBg)

            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#99F6E4")
                style = Paint.Style.STROKE
                strokeWidth = 3f
            }
            canvas.drawRoundRect(priceBox, 28f, 28f, borderPaint)

            val tierPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#0F766E")
                textSize = 28f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.RIGHT
            }
            val unitSuffix = if (options.showUnit && product.unit.isNotBlank()) " / ${product.unit}" else ""
            canvas.drawText("${effectiveTier.labelAr}$unitSuffix", priceBox.right - 36f, priceBox.centerY() + 10f, tierPaint)

            val amountPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#0F766E")
                textSize = 54f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.LEFT
            }
            canvas.drawText("${formatMoney(price)} $currency", priceBox.left + 36f, priceBox.centerY() + 18f, amountPaint)
        }

        // Store address/footer line
        if (options.showStoreInfo && settings.address.isNotBlank()) {
            val footerPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#64748B")
                textSize = 24f
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText(settings.address.take(64), CARD_WIDTH / 2f, CARD_HEIGHT - 64f, footerPaint)
        }

        return bmp
    }

    suspend fun generateCardJpegFile(
        context: Context,
        product: ProductEntity,
        imageFiles: List<File>,
        reservedStock: Double,
        settings: StoreSettingsEntity,
        options: ProductCardOptions,
        currentUser: UserEntity?
    ): File = withContext(Dispatchers.IO) {
        val bmp = renderCardToBitmap(product, imageFiles, reservedStock, settings, options, currentUser)
        try {
            val dir = File(context.cacheDir, "shared_cards").apply { mkdirs() }
            val safeId = product.id.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(32)
            val file = File(dir, "card_${safeId}_${System.currentTimeMillis()}.jpg")
            FileOutputStream(file).use { out ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 90, out)
            }
            file
        } finally {
            bmp.recycle()
        }
    }

    private fun drawImagesGrid(canvas: Canvas, files: List<File>, area: RectF) {
        val gap = 14f
        val rects = when (files.size) {
            1 -> listOf(area)
            2 -> {
                val halfW = (area.width() - gap) / 2f
                listOf(
                    RectF(area.left, area.top, area.left + halfW, area.bottom),
                    RectF(area.left + halfW + gap, area.top, area.right, area.bottom)
                )
            }
            else -> {
                val leftW = area.width() * 0.60f
                val halfH = (area.height() - gap) / 2f
                listOf(
                    RectF(area.left + area.width() - leftW, area.top, area.right, area.bottom),
                    RectF(area.left, area.top, area.left + area.width() - leftW - gap, area.top + halfH),
                    RectF(area.left, area.top + halfH + gap, area.left + area.width() - leftW - gap, area.bottom)
                )
            }
        }
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#F1F5F9") }
        for (i in rects.indices) {
            val r = rects[i]
            canvas.drawRoundRect(r, 24f, 24f, bgPaint)
            val bmp = decodeBoundedBitmap(files[i], r.width().toInt().coerceAtLeast(100), r.height().toInt().coerceAtLeast(100))
            if (bmp != null) {
                try {
                    drawBitmapCenterCrop(canvas, bmp, r)
                } finally {
                    bmp.recycle()
                }
            }
        }
    }

    private fun decodeBoundedBitmap(file: File, reqW: Int, reqH: Int): Bitmap? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            val sample = MediaProcessor.calculateInSampleSize(
                bounds.outWidth.coerceAtLeast(1),
                bounds.outHeight.coerceAtLeast(1),
                maxOf(reqW, reqH)
            )
            BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
        }.getOrNull()
    }

    private fun drawBitmapCenterCrop(canvas: Canvas, bmp: Bitmap, dest: RectF) {
        val srcRatio = bmp.width.toFloat() / bmp.height.coerceAtLeast(1).toFloat()
        val dstRatio = dest.width() / dest.height().coerceAtLeast(1f)
        val srcRect = if (srcRatio > dstRatio) {
            val newW = (bmp.height * dstRatio).toInt().coerceAtLeast(1)
            val xOff = ((bmp.width - newW) / 2).coerceAtLeast(0)
            Rect(xOff, 0, xOff + newW, bmp.height)
        } else {
            val newH = (bmp.width / dstRatio).toInt().coerceAtLeast(1)
            val yOff = ((bmp.height - newH) / 2).coerceAtLeast(0)
            Rect(0, yOff, bmp.width, yOff + newH)
        }
        canvas.drawBitmap(bmp, srcRect, dest, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
    }

    private fun drawWrappedRtlText(
        canvas: Canvas,
        text: String,
        paint: TextPaint,
        x: Float,
        y: Float,
        widthPx: Int,
        maxLines: Int
    ): Float {
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, widthPx.coerceAtLeast(64))
            .setAlignment(Layout.Alignment.ALIGN_OPPOSITE)
            .setMaxLines(maxLines)
            .setLineSpacing(6f, 1f)
            .build()
        canvas.save()
        canvas.translate(x, y)
        layout.draw(canvas)
        canvas.restore()
        return y + layout.height
    }

    internal fun formatMoney(value: Double): String {
        return if (value % 1.0 == 0.0) {
            String.format(Locale.US, "%.0f", value)
        } else {
            String.format(Locale.US, "%.2f", value)
        }
    }
}
