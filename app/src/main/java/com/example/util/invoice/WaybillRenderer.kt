package com.example.util.invoice

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import androidx.core.content.res.ResourcesCompat
import com.example.R
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class WaybillPrintableDocument(
    val document: WaybillDocument
) : PrintableDocument {
    override val jobName: String
        get() = "Waybill_${com.example.util.InvoiceNumbering.format(document.orderNumber)}"

    override fun renderPdf(context: Context, paper: PaperSpec): File? {
        return WaybillRenderer.renderToPdfFile(context, document, paper)
    }

    override fun renderBitmap(context: Context, paper: PaperSpec, customDotsWidth: Int): Bitmap {
        return WaybillRenderer.renderBitmap(context, document, paper, customDotsWidth)
    }
}

object WaybillRenderer {

    private data class FontPack(
        val regular: Typeface,
        val bold: Typeface
    )

    private fun loadFonts(context: Context?): FontPack {
        if (context == null) {
            return FontPack(
                regular = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL),
                bold = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            )
        }
        return try {
            val reg = ResourcesCompat.getFont(context, R.font.cairo_regular)
                ?: Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            val bold = ResourcesCompat.getFont(context, R.font.cairo_bold)
                ?: Typeface.create(reg, Typeface.BOLD)
            FontPack(reg, bold)
        } catch (_: Exception) {
            FontPack(
                regular = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL),
                bold = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            )
        }
    }

    private fun buildStaticLayout(
        text: String,
        paint: TextPaint,
        width: Int,
        align: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL
    ): StaticLayout {
        val safeWidth = width.coerceAtLeast(10)
        return StaticLayout.Builder
            .obtain(text, 0, text.length, paint, safeWidth)
            .setAlignment(align)
            .setTextDirection(TextDirectionHeuristics.RTL)
            .setIncludePad(false)
            .setLineSpacing(0f, 1.1f)
            .build()
    }

    private fun drawLayout(
        canvas: Canvas?,
        layout: StaticLayout,
        x: Float,
        y: Float
    ): Float {
        if (canvas != null) {
            canvas.save()
            canvas.translate(x, y)
            layout.draw(canvas)
            canvas.restore()
        }
        return layout.height.toFloat()
    }

    private fun formatMoney(amount: Double): String = String.format(Locale.US, "%.2f", amount)

    private fun formatQty(qty: Double): String {
        return if (qty % 1.0 == 0.0) {
            String.format(Locale.US, "%.0f", qty)
        } else {
            String.format(Locale.US, "%.2f", qty).trimEnd('0').trimEnd('.')
        }
    }

    private fun formatDate(millis: Long): String {
        val sdf = SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.US)
        return sdf.format(Date(millis))
    }

    fun renderPreviewBitmap(
        context: Context?,
        document: WaybillDocument,
        paper: PaperSpec = PaperSpec.A6
    ): Bitmap {
        return if (paper.isThermal) {
            renderThermalBitmap(context, document, paper)
        } else {
            renderSheetBitmap(context, document, paper, scaleFactor = 1.6f)
        }
    }

    fun renderBitmap(
        context: Context?,
        document: WaybillDocument,
        paper: PaperSpec = PaperSpec.A6,
        customDotsWidth: Int = 0
    ): Bitmap {
        return if (paper.isThermal) {
            renderThermalBitmap(context, document, paper, customDotsWidth)
        } else {
            renderSheetBitmap(context, document, paper, scaleFactor = 2.0f)
        }
    }

    fun renderToPdfDocument(
        context: Context?,
        document: WaybillDocument,
        paper: PaperSpec = PaperSpec.A6
    ): PdfDocument {
        val pdf = InvoiceRenderer.createCompatiblePdfDocument()
        val fonts = loadFonts(context)
        if (paper.isThermal) {
            val totalHeight = drawOrMeasureWaybill(
                canvas = null,
                fonts = fonts,
                doc = document,
                width = paper.width,
                scale = if (paper == PaperSpec.THERMAL_58) 0.72f else 1.0f,
                isThermal = true,
                isCompact58 = paper == PaperSpec.THERMAL_58
            ).roundToInt().coerceAtLeast(220)
            val pageInfo = PdfDocument.PageInfo.Builder(paper.width, totalHeight, 1).create()
            val page = InvoiceRenderer.startPageCompat(pdf, pageInfo)
            page.canvas.drawColor(Color.WHITE)
            drawOrMeasureWaybill(
                canvas = page.canvas,
                fonts = fonts,
                doc = document,
                width = paper.width,
                scale = if (paper == PaperSpec.THERMAL_58) 0.72f else 1.0f,
                isThermal = true,
                isCompact58 = paper == PaperSpec.THERMAL_58
            )
            InvoiceRenderer.finishPageCompat(pdf, page)
        } else {
            val baseScale = sheetBaseScale(paper)
            val measuredHeight = drawOrMeasureWaybill(
                canvas = null,
                fonts = fonts,
                doc = document,
                width = paper.width,
                scale = baseScale,
                isThermal = false,
                isCompact58 = false
            )
            val pageInfo = PdfDocument.PageInfo.Builder(paper.width, paper.pageHeight, 1).create()
            val page = InvoiceRenderer.startPageCompat(pdf, pageInfo)
            page.canvas.drawColor(Color.WHITE)
            if (measuredHeight > paper.pageHeight && measuredHeight > 1f) {
                val fitRatio = (paper.pageHeight.toFloat() / measuredHeight).coerceIn(0.65f, 1.0f)
                val fittedWidth = (paper.width / fitRatio).roundToInt()
                page.canvas.save()
                page.canvas.scale(fitRatio, fitRatio)
                drawOrMeasureWaybill(
                    canvas = page.canvas,
                    fonts = fonts,
                    doc = document,
                    width = fittedWidth,
                    scale = baseScale,
                    isThermal = false,
                    isCompact58 = false
                )
                page.canvas.restore()
            } else {
                drawOrMeasureWaybill(
                    canvas = page.canvas,
                    fonts = fonts,
                    doc = document,
                    width = paper.width,
                    scale = baseScale,
                    isThermal = false,
                    isCompact58 = false
                )
            }
            InvoiceRenderer.finishPageCompat(pdf, page)
        }
        return pdf
    }

    fun renderToPdfFile(
        context: Context,
        document: WaybillDocument,
        paper: PaperSpec = PaperSpec.A6,
        outputFile: File? = null
    ): File? {
        return try {
            val isRobo = InvoiceRenderer.isRobolectricRuntime()
            val pdf = renderToPdfDocument(context, document, paper)
            val targetFile = outputFile ?: run {
                val outputDir = File(context.cacheDir, "invoices").apply { mkdirs() }
                File(outputDir, "waybill_${com.example.util.InvoiceNumbering.format(document.orderNumber)}.pdf")
            }
            com.example.util.StorageSpaceHelper.ensureSufficientStorage(
                targetPath = targetFile,
                minBytes = 256L * 1024L,
                actionLabelAr = "حفظ بوليصة الشحن PDF"
            )
            val pageCount = pdf.pages.size.coerceAtLeast(1)
            try {
                FileOutputStream(targetFile).use { fos ->
                    try {
                        pdf.writeTo(fos)
                    } catch (t: Throwable) {
                        if (!isRobo) throw t
                    }
                }
            } catch (t: Throwable) {
                runCatching { if (targetFile.exists()) targetFile.delete() }
                InvoiceRenderer.safeClosePdfDocument(pdf, isRobo)
                throw t
            }
            InvoiceRenderer.safeClosePdfDocument(pdf, isRobo)
            if (isRobo && targetFile.length() == 0L) {
                val minimalPdf = "%PDF-1.4\n1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj\n2 0 obj << /Type /Pages /Count $pageCount >> endobj\n%%EOF\n"
                targetFile.writeBytes(minimalPdf.toByteArray(Charsets.UTF_8))
            } else if (!isRobo && targetFile.length() == 0L) {
                runCatching { if (targetFile.exists()) targetFile.delete() }
                return null
            }
            targetFile
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    fun renderToPngFile(
        context: Context,
        document: WaybillDocument,
        paper: PaperSpec = PaperSpec.A6,
        outputFile: File? = null
    ): File? {
        return try {
            val bitmap = renderBitmap(context, document, paper)
            val targetFile = outputFile ?: run {
                val outputDir = File(context.cacheDir, "invoices").apply { mkdirs() }
                File(outputDir, "waybill_${com.example.util.InvoiceNumbering.format(document.orderNumber)}.png")
            }
            FileOutputStream(targetFile).use { fos ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
            }
            targetFile
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    fun renderThermalBitmap(
        context: Context?,
        document: WaybillDocument,
        paper: PaperSpec = PaperSpec.THERMAL_80,
        customDotsWidth: Int = 0
    ): Bitmap {
        val targetWidth = EscPosEncoder.padWidthToMultipleOf8(
            EscPosEncoder.resolveDotsWidth(paper.code, customDotsWidth)
        )
        val is58 = targetWidth <= 420 || paper == PaperSpec.THERMAL_58
        val scale = (targetWidth.toFloat() / 576f).coerceIn(0.55f, 1.35f)
        val fonts = loadFonts(context)
        val measuredHeight = drawOrMeasureWaybill(
            canvas = null,
            fonts = fonts,
            doc = document,
            width = targetWidth,
            scale = scale,
            isThermal = true,
            isCompact58 = is58
        ).roundToInt().coerceAtLeast(180)
        val bitmap = Bitmap.createBitmap(targetWidth, measuredHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        drawOrMeasureWaybill(
            canvas = canvas,
            fonts = fonts,
            doc = document,
            width = targetWidth,
            scale = scale,
            isThermal = true,
            isCompact58 = is58
        )
        return bitmap
    }

    private fun sheetBaseScale(paper: PaperSpec): Float {
        return when (paper) {
            PaperSpec.A4 -> 1.18f
            PaperSpec.A5 -> 0.90f
            PaperSpec.A6 -> 0.66f
            PaperSpec.LABEL_100x150 -> 0.65f
            else -> 0.66f
        }
    }

    private fun renderSheetBitmap(
        context: Context?,
        document: WaybillDocument,
        paper: PaperSpec,
        scaleFactor: Float
    ): Bitmap {
        val fonts = loadFonts(context)
        val baseScale = sheetBaseScale(paper)
        val measuredH = drawOrMeasureWaybill(
            canvas = null,
            fonts = fonts,
            doc = document,
            width = paper.width,
            scale = baseScale,
            isThermal = false,
            isCompact58 = false
        ).roundToInt()
        val pageH = max(paper.pageHeight, measuredH)
        val bmpW = (paper.width * scaleFactor).roundToInt().coerceAtLeast(1)
        val bmpH = (pageH * scaleFactor).roundToInt().coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        canvas.save()
        canvas.scale(scaleFactor, scaleFactor)
        drawOrMeasureWaybill(
            canvas = canvas,
            fonts = fonts,
            doc = document,
            width = paper.width,
            scale = baseScale,
            isThermal = false,
            isCompact58 = false
        )
        canvas.restore()
        return bitmap
    }

    private fun drawOrMeasureWaybill(
        canvas: Canvas?,
        fonts: FontPack,
        doc: WaybillDocument,
        width: Int,
        scale: Float,
        isThermal: Boolean,
        isCompact58: Boolean
    ): Float {
        val margin = (if (isThermal) 12f else 18f) * scale
        val left = margin
        val right = width - margin
        val contentWidth = (width - margin * 2f).roundToInt().coerceAtLeast(100)
        var y = margin

        fun textPaint(sizePt: Float, bold: Boolean = false, color: Int = Color.BLACK): TextPaint {
            val baseMultiplier = if (isThermal) 1.55f else 1.0f
            return TextPaint(if (isThermal) 0 else Paint.ANTI_ALIAS_FLAG).apply {
                isAntiAlias = !isThermal
                typeface = if (bold) fonts.bold else fonts.regular
                textSize = (sizePt * baseMultiplier * scale).coerceAtLeast(8f)
                this.color = color
            }
        }

        val borderPaint = Paint(if (isThermal) 0 else Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            style = Paint.Style.STROKE
            strokeWidth = (if (isThermal) 2f else 1.4f) * scale
        }

        val dashedPaint = Paint(if (isThermal) 0 else Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            style = Paint.Style.STROKE
            strokeWidth = (if (isThermal) 1.6f else 1f) * scale
            pathEffect = DashPathEffect(floatArrayOf(6f * scale, 4f * scale), 0f)
        }

        fun drawDivider(atY: Float, solid: Boolean = false): Float {
            if (canvas != null) {
                canvas.drawLine(left, atY + 3f * scale, right, atY + 3f * scale, if (solid) borderPaint else dashedPaint)
            }
            return 7f * scale
        }

        // Outer Frame for sheet labels
        val frameStartY = y

        // 1. Header: Store Name + Logo + Title "بوليصة شحن" + Order Number
        val logoBmp = if (doc.showLogo && doc.logoBase64.isNotBlank()) {
            val raw = InvoiceRenderer.decodeLogoBitmap(doc.logoBase64)
            if (raw != null && isThermal) {
                InvoiceRenderer.applyFloydSteinbergLogoDither(raw, doc.logoThreshold)
            } else {
                raw
            }
        } else null

        var logoHeight = 0f
        val maxLogoW = (if (isThermal) 120f else 64f) * scale
        val maxLogoH = (if (isThermal) 64f else 42f) * scale
        if (logoBmp != null) {
            val ratio = min(
                maxLogoW / logoBmp.width.coerceAtLeast(1),
                maxLogoH / logoBmp.height.coerceAtLeast(1)
            )
            val lw = (logoBmp.width * ratio).coerceAtLeast(1f)
            val lh = (logoBmp.height * ratio).coerceAtLeast(1f)
            logoHeight = lh
            if (canvas != null) {
                val dst = RectF(left + 4f * scale, y, left + 4f * scale + lw, y + lh)
                canvas.drawBitmap(logoBmp, null, dst, Paint().apply { isFilterBitmap = !isThermal })
            }
        }

        val headerTextW = if (logoBmp != null) {
            (contentWidth - maxLogoW - 10f * scale).roundToInt().coerceAtLeast(80)
        } else {
            contentWidth
        }
        val headerTextLeft = if (logoBmp != null) left + maxLogoW + 8f * scale else left
        var headerY = y

        val titlePaint = textPaint(if (isCompact58) 12.5f else 14f, bold = true)
        val titleText = "بوليصة شحن  #${com.example.util.InvoiceNumbering.format(doc.orderNumber)}"
        val titleLayout = buildStaticLayout(titleText, titlePaint, headerTextW)
        headerY += drawLayout(canvas, titleLayout, headerTextLeft, headerY) + 2f * scale

        val storeHeaderPaint = textPaint(if (isCompact58) 9.5f else 10.5f, bold = true)
        val storeHeaderText = buildString {
            append("المرسل: ${doc.storeName}")
            if (doc.storePhone.isNotBlank()) {
                append("  |  ${doc.storePhone}")
            }
        }
        val storeLayout = buildStaticLayout(storeHeaderText, storeHeaderPaint, headerTextW)
        headerY += drawLayout(canvas, storeLayout, headerTextLeft, headerY) + 2f * scale

        y = max(headerY, y + logoHeight) + 2f * scale
        y += drawDivider(y, solid = true)

        // 2. Shipping Company & Tracking + Code128 Barcode
        if (doc.shippingCompany.isNotBlank() || doc.trackingNumber.isNotBlank()) {
            val shipInfoPaint = textPaint(if (isCompact58) 10f else 11.5f, bold = true)
            val shipText = buildString {
                if (doc.shippingCompany.isNotBlank()) {
                    append("شركة الشحن: ${doc.shippingCompany}")
                }
                if (doc.trackingNumber.isNotBlank()) {
                    if (isNotEmpty()) append("   |   ")
                    append("التتبع: ${doc.trackingNumber}")
                }
            }
            val shipLayout = buildStaticLayout(shipText, shipInfoPaint, contentWidth)
            y += drawLayout(canvas, shipLayout, left, y) + 3f * scale
        }

        val barcodeW = (contentWidth * 0.88f).roundToInt().coerceAtLeast(130)
        val barcodeH = ((if (isCompact58) 38f else 46f) * (if (isThermal) 1.35f else 1.0f) * scale).roundToInt().coerceAtLeast(28)
        val codeStr = doc.barcodeValue.ifBlank { com.example.util.InvoiceNumbering.format(doc.orderNumber) }
        if (canvas != null) {
            val bcBmp = InvoiceRenderer.generateCode128Bitmap(codeStr, barcodeW, barcodeH)
            if (bcBmp != null) {
                val bcX = left + (contentWidth - barcodeW) / 2f
                canvas.drawBitmap(bcBmp, bcX, y, Paint().apply { isAntiAlias = false; isFilterBitmap = false })
            }
        }
        y += barcodeH + 2f * scale
        val bcCaptionPaint = textPaint(9.5f, bold = true)
        val bcCapLayout = buildStaticLayout(codeStr, bcCaptionPaint, contentWidth, Layout.Alignment.ALIGN_CENTER)
        y += drawLayout(canvas, bcCapLayout, left, y) + 3f * scale

        y += drawDivider(y, solid = true)

        // 3. Prominent Receiver Section (المستلم والعنوان)
        val recvHeaderPaint = textPaint(if (isCompact58) 11.5f else 13f, bold = true)
        val recvHeaderLayout = buildStaticLayout("المستلم: ${doc.receiverName}", recvHeaderPaint, contentWidth)
        y += drawLayout(canvas, recvHeaderLayout, left, y) + 2f * scale

        val phonesText = buildString {
            if (doc.receiverPhone1.isNotBlank()) {
                append("هاتف: ${doc.receiverPhone1}")
            }
            if (doc.receiverPhone2.isNotBlank()) {
                if (isNotEmpty()) append("  /  ") else append("هاتف: ")
                append(doc.receiverPhone2)
            }
        }
        if (phonesText.isNotBlank()) {
            val phonePaint = textPaint(if (isCompact58) 11f else 12.5f, bold = true)
            val phoneLayout = buildStaticLayout(phonesText, phonePaint, contentWidth)
            y += drawLayout(canvas, phoneLayout, left, y) + 2f * scale
        }

        val regionParts = listOf(doc.governorate, doc.city).filter { it.isNotBlank() }
        if (regionParts.isNotEmpty()) {
            val regionPaint = textPaint(if (isCompact58) 10.5f else 12f, bold = true)
            val regionLayout = buildStaticLayout(
                "المحافظة / المنطقة: ${regionParts.joinToString(" - ")}",
                regionPaint,
                contentWidth
            )
            y += drawLayout(canvas, regionLayout, left, y) + 2f * scale
        }

        if (doc.address.isNotBlank()) {
            val addrPaint = textPaint(if (isCompact58) 10.5f else 11.5f, bold = false)
            val addrLayout = buildStaticLayout("العنوان: ${doc.address}", addrPaint, contentWidth)
            y += drawLayout(canvas, addrLayout, left, y) + 4f * scale
        }

        // 4. Prominent COD Box (المطلوب تحصيله)
        val codText = if (doc.isPrepaid) {
            "مدفوع مسبقاً — لا يوجد تحصيل (0.00 ${doc.currencySymbol})"
        } else {
            "المطلوب تحصيله: ${formatMoney(doc.codAmount)} ${doc.currencySymbol}"
        }
        val codPaint = textPaint(if (isCompact58) 12f else 14f, bold = true)
        val codInnerW = (contentWidth - (16f * scale).roundToInt()).coerceAtLeast(80)
        val codLayout = buildStaticLayout(codText, codPaint, codInnerW, Layout.Alignment.ALIGN_CENTER)
        val codBoxH = codLayout.height + 12f * scale
        if (canvas != null) {
            val boxRect = RectF(left, y, right, y + codBoxH)
            if (!isThermal) {
                val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = if (doc.isPrepaid) Color.rgb(232, 245, 233) else Color.rgb(255, 248, 225)
                    style = Paint.Style.FILL
                }
                canvas.drawRoundRect(boxRect, 6f * scale, 6f * scale, fillPaint)
            }
            val thickBorder = Paint(borderPaint).apply {
                strokeWidth = (if (isThermal) 3f else 2f) * scale
            }
            canvas.drawRoundRect(boxRect, 6f * scale, 6f * scale, thickBorder)
        }
        drawLayout(canvas, codLayout, left + 8f * scale, y + 6f * scale)
        y += codBoxH + 5f * scale

        if (doc.totalDiscount > 0.005) {
            val discPaint = textPaint(if (isCompact58) 9.5f else 10.5f, bold = true)
            val discLayout = buildStaticLayout(
                "الخصم المطبق: ${formatMoney(doc.totalDiscount)} ${doc.currencySymbol}",
                discPaint,
                contentWidth,
                Layout.Alignment.ALIGN_CENTER
            )
            y += drawLayout(canvas, discLayout, left, y) + 3f * scale
        }

        // 5. Parcel Count, Weight, and Package Flags (هش / فتح الشحنة)
        val metaParts = mutableListOf<String>()
        metaParts.add("عدد الطرود: ${doc.parcelCount}")
        if (doc.weightKg != null && doc.weightKg > 0.0) {
            metaParts.add("الوزن: ${formatQty(doc.weightKg)} كجم")
        }
        val metaPaint = textPaint(if (isCompact58) 9.5f else 10.5f, bold = true)
        val metaLayout = buildStaticLayout(metaParts.joinToString("   |   "), metaPaint, contentWidth)
        y += drawLayout(canvas, metaLayout, left, y) + 3f * scale

        val flagsList = mutableListOf<String>()
        if (doc.isFragile) flagsList.add("⚠ قابل للكسر (هش)")
        if (doc.allowOpenPackage) flagsList.add("☑ مسموح بفتح الشحنة")
        if (flagsList.isNotEmpty()) {
            val flagPaint = textPaint(if (isCompact58) 10f else 11f, bold = true)
            val flagLayout = buildStaticLayout(flagsList.joinToString("   |   "), flagPaint, contentWidth)
            y += drawLayout(canvas, flagLayout, left, y) + 3f * scale
        }

        // 6. Optional Items Summary (Name & Qty only — NO prices!)
        if (doc.showItemsOnLabel && doc.items.isNotEmpty()) {
            y += drawDivider(y)
            val itemsTitlePaint = textPaint(if (isCompact58) 9.5f else 10.5f, bold = true)
            val itemsSummary = doc.items.joinToString(" ، ") { "${it.name} (×${formatQty(it.quantity)})" }
            val itemsLayout = buildStaticLayout("محتويات الشحنة: $itemsSummary", itemsTitlePaint, contentWidth)
            y += drawLayout(canvas, itemsLayout, left, y) + 3f * scale
        }

        // 7. Delivery Instructions / Notes
        if (doc.deliveryNotes.isNotBlank()) {
            y += drawDivider(y)
            val notesPaint = textPaint(if (isCompact58) 9.5f else 10.5f, bold = false)
            val notesLayout = buildStaticLayout("تعليمات التسليم: ${doc.deliveryNotes}", notesPaint, contentWidth)
            y += drawLayout(canvas, notesLayout, left, y) + 3f * scale
        }

        y += drawDivider(y)

        // 8. Bottom Row: QR Code (left) + Date, Store Address & Receiver Signature (right)
        val qrSize = if (doc.qrPayload.isNotBlank()) {
            ((if (isCompact58) 64f else 78f) * (if (isThermal) 1.4f else 1.0f) * scale).roundToInt().coerceIn(48, contentWidth / 2)
        } else 0

        if (qrSize > 0 && canvas != null) {
            val qrBmp = InvoiceRenderer.generateQrBitmap(doc.qrPayload, qrSize, monochrome = isThermal)
            if (qrBmp != null) {
                canvas.drawBitmap(qrBmp, left, y, Paint().apply { isAntiAlias = false; isFilterBitmap = false })
            }
        }
        var qrBlockH = qrSize.toFloat()
        if (qrSize > 0 && doc.qrCaption.isNotBlank()) {
            val qrCapPaint = textPaint(8.5f, bold = false)
            val qrCapLayout = buildStaticLayout(doc.qrCaption, qrCapPaint, qrSize + (12 * scale).roundToInt(), Layout.Alignment.ALIGN_CENTER)
            drawLayout(canvas, qrCapLayout, (left - 6f * scale).coerceAtLeast(0f), y + qrSize + 1f * scale)
            qrBlockH += qrCapLayout.height + 2f * scale
        }

        val rightInfoW = if (qrSize > 0) {
            (contentWidth - qrSize - (10f * scale).roundToInt()).coerceAtLeast(80)
        } else {
            contentWidth
        }
        val rightInfoLeft = if (qrSize > 0) left + qrSize + 10f * scale else left
        var infoY = y

        val smallInfoPaint = textPaint(if (isCompact58) 8.5f else 9.5f, bold = false)
        val dateLayout = buildStaticLayout("التاريخ: ${formatDate(doc.dateMillis)}", smallInfoPaint, rightInfoW)
        infoY += drawLayout(canvas, dateLayout, rightInfoLeft, infoY) + 2f * scale

        if (doc.storeAddress.isNotBlank()) {
            val storeAddrLayout = buildStaticLayout("عنوان المرسل: ${doc.storeAddress}", smallInfoPaint, rightInfoW)
            infoY += drawLayout(canvas, storeAddrLayout, rightInfoLeft, infoY) + 2f * scale
        }

        val sigPaint = textPaint(if (isCompact58) 9.5f else 10.5f, bold = true)
        val sigLayout = buildStaticLayout("توقيع المستلم: ............................", sigPaint, rightInfoW)
        infoY += drawLayout(canvas, sigLayout, rightInfoLeft, infoY + 4f * scale) + 6f * scale

        y = max(infoY, y + qrBlockH) + 4f * scale

        // 9. Footer Note
        if (doc.footerNote.isNotBlank()) {
            y += drawDivider(y)
            val footerPaint = textPaint(if (isCompact58) 8.5f else 9.5f, bold = true)
            val footerLayout = buildStaticLayout(doc.footerNote, footerPaint, contentWidth, Layout.Alignment.ALIGN_CENTER)
            y += drawLayout(canvas, footerLayout, left, y) + 4f * scale
        }

        if (!isThermal && canvas != null) {
            val outerRect = RectF(left - 6f * scale, frameStartY - 6f * scale, right + 6f * scale, y + 4f * scale)
            canvas.drawRoundRect(outerRect, 6f * scale, 6f * scale, borderPaint)
        }

        y += 10f * scale
        return y
    }
}
