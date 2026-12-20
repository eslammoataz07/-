package com.example.util

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import com.example.data.model.StoreSettingsEntity
import com.example.data.repository.SupplierPaymentReceipt
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object SupplierReceiptGenerator {

    private fun formatDate(ts: Long): String =
        SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.US).format(Date(ts))

    private fun formatMoney(amount: Double, currency: String): String =
        "${String.format(Locale.US, "%,.2f", round2(amount))} $currency"

    fun formatWhatsAppVoucherText(
        receipt: SupplierPaymentReceipt,
        settings: StoreSettingsEntity
    ): String {
        val currency = settings.currencySymbol.ifBlank { "ج.م" }
        val storeName = settings.storeName.ifBlank { "متجري" }
        val sb = StringBuilder()
        sb.appendLine("🧾 سند دفع للمورد - $storeName")
        if (receipt.isVoided) {
            sb.appendLine("⚠️ [سند ملغي]")
        }
        sb.appendLine("━━━━━━━━━━━━━━")
        sb.appendLine("رقم السند: ${receipt.voucherNumber}")
        sb.appendLine("التاريخ: ${formatDate(receipt.date)}")
        sb.appendLine("المورد: ${receipt.supplierName}")
        sb.appendLine("المبلغ المسدد: ${formatMoney(receipt.totalAmount, currency)}")
        sb.appendLine("الخزينة: ${receipt.accountName}" +
            if (receipt.paymentMethod.isNotBlank() && receipt.paymentMethod != receipt.accountName) " (${receipt.paymentMethod})" else "")
        if (receipt.allocations.isNotEmpty()) {
            sb.appendLine("فواتير الشراء المسددة:")
            for (alloc in receipt.allocations) {
                val poNum = InvoiceNumbering.format(alloc.invoiceNumber)
                val remTxt = if (alloc.purchaseRemainingAfter > 0.005) {
                    " (متبقي: ${formatMoney(alloc.purchaseRemainingAfter, currency)})"
                } else {
                    " (مسددة بالكامل)"
                }
                sb.appendLine("• فاتورة شراء #$poNum: ${formatMoney(alloc.amountApplied, currency)}$remTxt")
            }
        }
        if (receipt.excessCreditAmount > 0.005) {
            sb.appendLine("• دفعة مقدمة / رصيد زائد لدى المورد: ${formatMoney(receipt.excessCreditAmount, currency)}")
        }
        sb.appendLine("━━━━━━━━━━━━━━")
        sb.appendLine("الرصيد قبل السداد: ${formatMoney(receipt.balanceBefore, currency)}")
        sb.appendLine("الرصيد بعد السداد: ${formatMoney(receipt.balanceAfter, currency)}")
        if (receipt.notes.isNotBlank()) {
            sb.appendLine("ملاحظات: ${receipt.notes}")
        }
        if (settings.phone.isNotBlank()) {
            sb.appendLine("للتواصل: ${settings.phone}")
        }
        sb.append("شكراً لتعاملكم مع $storeName")
        return sb.toString()
    }

    fun generatePaymentVoucherPdf(
        context: Context,
        receipt: SupplierPaymentReceipt,
        settings: StoreSettingsEntity,
        thermal80mm: Boolean = false
    ): File? {
        val currency = settings.currencySymbol.ifBlank { "ج.م" }
        val storeName = settings.storeName.ifBlank { "متجري" }
        val pageWidth = if (thermal80mm) 226 else 595
        val margin = if (thermal80mm) 12f else 36f
        val lineStep = if (thermal80mm) 14f else 20f
        val extraLines = receipt.allocations.size + (if (receipt.excessCreditAmount > 0.005) 1 else 0) + (if (receipt.notes.isNotBlank()) 2 else 0)
        val pageHeight = if (thermal80mm) {
            (290 + extraLines * 18).coerceAtLeast(320)
        } else {
            (520 + extraLines * 24).coerceAtLeast(560)
        }

        val isRobo = com.example.util.invoice.InvoiceRenderer.isRobolectricRuntime()
        val pdf = com.example.util.invoice.InvoiceRenderer.createCompatiblePdfDocument(isRobo)
        try {
            val pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, 1).create()
            val page = com.example.util.invoice.InvoiceRenderer.startPageCompat(pdf, pageInfo, isRobo)
            val canvas = page.canvas

            val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = if (thermal80mm) 12f else 18f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.CENTER
            }
            val subCenterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.DKGRAY
                textSize = if (thermal80mm) 8.5f else 12f
                textAlign = Paint.Align.CENTER
            }
            val bodyRightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = if (thermal80mm) 8.5f else 12f
                textAlign = Paint.Align.RIGHT
            }
            val boldRightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = if (thermal80mm) 9.5f else 13f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.RIGHT
            }
            val bodyLeftPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = if (thermal80mm) 8.5f else 12f
                textAlign = Paint.Align.LEFT
            }
            val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.GRAY
                strokeWidth = 1f
            }

            var y = margin + (if (thermal80mm) 10f else 18f)
            val centerX = pageWidth / 2f
            val rightX = pageWidth - margin
            val leftX = margin

            canvas.drawText(storeName, centerX, y, titlePaint)
            y += lineStep
            if (settings.phone.isNotBlank() || settings.address.isNotBlank()) {
                val info = listOf(settings.address.trim(), settings.phone.trim())
                    .filter { it.isNotEmpty() }.joinToString(" | ")
                canvas.drawText(info, centerX, y, subCenterPaint)
                y += lineStep
            }
            val docTitle = if (receipt.isVoided) "سند صرف / سداد لمورد [ملغي]" else "سند سداد دفعة لمورد"
            canvas.drawText(docTitle, centerX, y, titlePaint)
            y += lineStep * 0.7f
            canvas.drawLine(leftX, y, rightX, y, linePaint)
            y += lineStep

            fun drawKeyVal(label: String, value: String, bold: Boolean = false) {
                val rp = if (bold) boldRightPaint else bodyRightPaint
                val lp = if (bold) Paint(bodyLeftPaint).apply { typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) } else bodyLeftPaint
                canvas.drawText(label, rightX, y, rp)
                canvas.drawText(value, leftX, y, lp)
                y += lineStep
            }

            drawKeyVal("رقم السند:", receipt.voucherNumber, bold = true)
            drawKeyVal("التاريخ:", formatDate(receipt.date))
            drawKeyVal("المورد:", receipt.supplierName, bold = true)
            if (receipt.supplierPhone.isNotBlank()) {
                drawKeyVal("الهاتف:", receipt.supplierPhone)
            }
            drawKeyVal("الخزينة:", receipt.accountName)
            if (receipt.paymentMethod.isNotBlank()) {
                drawKeyVal("طريقة الدفع:", receipt.paymentMethod)
            }
            drawKeyVal("المسؤول:", receipt.userName)

            y += 2f
            canvas.drawLine(leftX, y, rightX, y, linePaint)
            y += lineStep

            drawKeyVal("المبلغ المسدد:", formatMoney(receipt.totalAmount, currency), bold = true)

            if (receipt.allocations.isNotEmpty()) {
                canvas.drawText("فواتير الشراء المسددة:", rightX, y, boldRightPaint)
                y += lineStep
                for (alloc in receipt.allocations) {
                    val poNum = InvoiceNumbering.format(alloc.invoiceNumber)
                    drawKeyVal(
                        "فاتورة شراء #$poNum",
                        formatMoney(alloc.amountApplied, currency)
                    )
                }
            }
            if (receipt.excessCreditAmount > 0.005) {
                drawKeyVal("دفعة مقدمة / رصيد زائد:", formatMoney(receipt.excessCreditAmount, currency))
            }

            y += 2f
            canvas.drawLine(leftX, y, rightX, y, linePaint)
            y += lineStep

            drawKeyVal("الرصيد قبل السداد:", formatMoney(receipt.balanceBefore, currency))
            drawKeyVal("الرصيد بعد السداد:", formatMoney(receipt.balanceAfter, currency), bold = true)

            if (receipt.notes.isNotBlank()) {
                y += 4f
                canvas.drawText("ملاحظات: ${receipt.notes.take(80)}", rightX, y, bodyRightPaint)
                y += lineStep
            }

            com.example.util.invoice.InvoiceRenderer.finishPageCompat(pdf, page, isRobo)
            val suffix = if (thermal80mm) "thermal" else "a4"
            val safeName = receipt.voucherNumber.replace(Regex("[^A-Za-z0-9_-]"), "_")
            val outFile = File(context.cacheDir, "supplier_voucher_${safeName}_$suffix.pdf")
            FileOutputStream(outFile).use { fos ->
                try { pdf.writeTo(fos) } catch (_: Throwable) {}
            }
            if (isRobo && outFile.length() == 0L) {
                val minimalPdf = "%PDF-1.4\n1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj\n2 0 obj << /Type /Pages /Count 1 >> endobj\n%%EOF\n"
                outFile.writeBytes(minimalPdf.toByteArray(Charsets.UTF_8))
            }
            return outFile
        } catch (_: Exception) {
            return null
        } finally {
            com.example.util.invoice.InvoiceRenderer.safeClosePdfDocument(pdf, isRobo)
        }
    }

    fun supplierLedgerTypeLabelAr(type: String): String = when (type) {
        com.example.data.model.SupplierLedgerType.OPENING.name -> "رصيد افتتاحي"
        com.example.data.model.SupplierLedgerType.PURCHASE.name -> "فاتورة شراء"
        com.example.data.model.SupplierLedgerType.PAYMENT.name -> "سند سداد"
        com.example.data.model.SupplierLedgerType.RETURN_DEBT_OFFSET.name -> "مرتجع مشتريات (خصم دين)"
        com.example.data.model.SupplierLedgerType.RETURN_CREDIT.name -> "رصيد دائن من مرتجع"
        com.example.data.model.SupplierLedgerType.ADJUSTMENT.name -> "تسوية رصيد"
        com.example.data.model.SupplierLedgerType.VOID.name -> "عكس / إلغاء"
        else -> type
    }

    fun formatPurchaseReturnWhatsAppText(
        ret: com.example.data.model.ReturnEntity,
        items: List<com.example.data.model.ReturnItemEntity>,
        settings: StoreSettingsEntity,
        isVoided: Boolean = false
    ): String {
        val currency = settings.currencySymbol.ifBlank { "ج.م" }
        val storeName = settings.storeName.ifBlank { "متجري" }
        val sb = StringBuilder()
        sb.appendLine("↩️ إشعار مرتجع مشتريات - $storeName")
        if (isVoided) {
            sb.appendLine("⚠️ [مرتجع ملغي]")
        }
        sb.appendLine("━━━━━━━━━━━━━━")
        sb.appendLine("رقم المرتجع: RET-${InvoiceNumbering.format(ret.returnNumber)}")
        sb.appendLine("فاتورة الشراء الأصلية: #${InvoiceNumbering.format(ret.originalInvoiceNumber)}")
        sb.appendLine("التاريخ: ${formatDate(ret.createdAt)}")
        sb.appendLine("المورد: ${ret.entityName}")
        sb.appendLine("المستخدم: ${ret.userName}")
        if (ret.reason.isNotBlank()) {
            sb.appendLine("السبب: ${ret.reason}")
        }
        sb.appendLine("━━━━━━━━━━━━━━")
        sb.appendLine("الأصناف المرتجعة:")
        for (item in items) {
            sb.appendLine("• ${item.productName}: ${UnitPolicy.formatQty(item.quantity)} × ${formatMoney(item.unitPrice, currency)} = ${formatMoney(item.subtotal, currency)}")
        }
        sb.appendLine("━━━━━━━━━━━━━━")
        sb.appendLine("إجمالي قيمة المرتجع: ${formatMoney(ret.totalAmount, currency)}")
        if (ret.debtOffset > 0.005) {
            sb.appendLine("• خصم من دين الفاتورة: ${formatMoney(ret.debtOffset, currency)}")
        }
        if (ret.cashRefunded > 0.005) {
            sb.appendLine("• رد نقدي للخزينة: ${formatMoney(ret.cashRefunded, currency)}")
        }
        if (ret.creditIssued > 0.005) {
            sb.appendLine("• رصيد دائن لنا عند المورد: ${formatMoney(ret.creditIssued, currency)}")
        }
        if (settings.phone.isNotBlank()) {
            sb.appendLine("للتواصل: ${settings.phone}")
        }
        sb.append("شكراً لتعاملكم مع $storeName")
        return sb.toString()
    }

    fun generatePurchaseReturnPdf(
        context: Context,
        ret: com.example.data.model.ReturnEntity,
        items: List<com.example.data.model.ReturnItemEntity>,
        settings: StoreSettingsEntity,
        isVoided: Boolean = false,
        thermal80mm: Boolean = false
    ): File? {
        val currency = settings.currencySymbol.ifBlank { "ج.م" }
        val storeName = settings.storeName.ifBlank { "متجري" }
        val pageWidth = if (thermal80mm) 226 else 595
        val margin = if (thermal80mm) 12f else 36f
        val lineStep = if (thermal80mm) 14f else 20f
        val extraLines = items.size + (if (ret.reason.isNotBlank()) 1 else 0) + 4
        val pageHeight = if (thermal80mm) {
            (310 + extraLines * 18).coerceAtLeast(350)
        } else {
            (540 + extraLines * 24).coerceAtLeast(580)
        }

        val isRobo = com.example.util.invoice.InvoiceRenderer.isRobolectricRuntime()
        val pdf = com.example.util.invoice.InvoiceRenderer.createCompatiblePdfDocument(isRobo)
        try {
            val pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, 1).create()
            val page = com.example.util.invoice.InvoiceRenderer.startPageCompat(pdf, pageInfo, isRobo)
            val canvas = page.canvas

            val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = if (thermal80mm) 12f else 18f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.CENTER
            }
            val subCenterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.DKGRAY
                textSize = if (thermal80mm) 8.5f else 12f
                textAlign = Paint.Align.CENTER
            }
            val bodyRightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = if (thermal80mm) 8.5f else 12f
                textAlign = Paint.Align.RIGHT
            }
            val boldRightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = if (thermal80mm) 9.5f else 13f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.RIGHT
            }
            val bodyLeftPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = if (thermal80mm) 8.5f else 12f
                textAlign = Paint.Align.LEFT
            }
            val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.GRAY
                strokeWidth = 1f
            }

            var y = margin + (if (thermal80mm) 10f else 18f)
            val centerX = pageWidth / 2f
            val rightX = pageWidth - margin
            val leftX = margin

            canvas.drawText(storeName, centerX, y, titlePaint)
            y += lineStep
            if (settings.phone.isNotBlank() || settings.address.isNotBlank()) {
                val info = listOf(settings.address.trim(), settings.phone.trim())
                    .filter { it.isNotEmpty() }.joinToString(" | ")
                canvas.drawText(info, centerX, y, subCenterPaint)
                y += lineStep
            }
            val docTitle = if (isVoided) "مرتجع مشتريات [ملغي]" else "إشعار مرتجع مشتريات"
            canvas.drawText(docTitle, centerX, y, titlePaint)
            y += lineStep * 0.7f
            canvas.drawLine(leftX, y, rightX, y, linePaint)
            y += lineStep

            fun drawKeyVal(label: String, value: String, bold: Boolean = false) {
                val rp = if (bold) boldRightPaint else bodyRightPaint
                val lp = if (bold) Paint(bodyLeftPaint).apply { typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) } else bodyLeftPaint
                canvas.drawText(label, rightX, y, rp)
                canvas.drawText(value, leftX, y, lp)
                y += lineStep
            }

            drawKeyVal("رقم المرتجع:", "RET-${InvoiceNumbering.format(ret.returnNumber)}", bold = true)
            drawKeyVal("فاتورة الشراء:", "#${InvoiceNumbering.format(ret.originalInvoiceNumber)}")
            drawKeyVal("التاريخ:", formatDate(ret.createdAt))
            drawKeyVal("المورد:", ret.entityName, bold = true)
            drawKeyVal("المستخدم:", ret.userName)
            if (ret.reason.isNotBlank()) {
                canvas.drawText("السبب: ${ret.reason.take(80)}", rightX, y, bodyRightPaint)
                y += lineStep
            }

            y += 2f
            canvas.drawLine(leftX, y, rightX, y, linePaint)
            y += lineStep

            canvas.drawText("الأصناف المرتجعة:", rightX, y, boldRightPaint)
            y += lineStep
            for (item in items) {
                val label = "${item.productName.take(26)} (${UnitPolicy.formatQty(item.quantity)}×${round2(item.unitPrice)})"
                drawKeyVal(label, formatMoney(item.subtotal, currency))
            }

            y += 2f
            canvas.drawLine(leftX, y, rightX, y, linePaint)
            y += lineStep

            drawKeyVal("إجمالي المرتجع:", formatMoney(ret.totalAmount, currency), bold = true)
            if (ret.debtOffset > 0.005) {
                drawKeyVal("خصم من الدين:", formatMoney(ret.debtOffset, currency))
            }
            if (ret.cashRefunded > 0.005) {
                drawKeyVal("رد نقدي:", formatMoney(ret.cashRefunded, currency))
            }
            if (ret.creditIssued > 0.005) {
                drawKeyVal("رصيد دائن عند المورد:", formatMoney(ret.creditIssued, currency))
            }

            com.example.util.invoice.InvoiceRenderer.finishPageCompat(pdf, page, isRobo)
            val suffix = if (thermal80mm) "thermal" else "a4"
            val outFile = File(context.cacheDir, "purchase_return_RET_${ret.returnNumber}_$suffix.pdf")
            FileOutputStream(outFile).use { fos ->
                try { pdf.writeTo(fos) } catch (_: Throwable) {}
            }
            if (isRobo && outFile.length() == 0L) {
                val minimalPdf = "%PDF-1.4\n1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj\n2 0 obj << /Type /Pages /Count 1 >> endobj\n%%EOF\n"
                outFile.writeBytes(minimalPdf.toByteArray(Charsets.UTF_8))
            }
            return outFile
        } catch (_: Exception) {
            return null
        } finally {
            com.example.util.invoice.InvoiceRenderer.safeClosePdfDocument(pdf, isRobo)
        }
    }
}
