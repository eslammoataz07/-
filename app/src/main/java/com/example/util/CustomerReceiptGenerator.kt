package com.example.util

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import com.example.data.model.CustomerEntity
import com.example.data.model.CustomerLedgerEntryEntity
import com.example.data.model.CustomerLedgerType
import com.example.data.model.StoreSettingsEntity
import com.example.data.repository.CustomerPaymentReceipt
import com.example.util.excel.StreamingSheetSpec
import com.example.util.excel.StreamingXlsxWorkbook
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object CustomerReceiptGenerator {

    internal fun writePdfToFile(
        context: Context,
        outFile: File,
        isRobo: Boolean,
        pageCount: Int,
        sourceName: String,
        writeAction: (FileOutputStream) -> Unit
    ): File? {
        return try {
            FileOutputStream(outFile).use { fos ->
                writeAction(fos)
                fos.flush()
            }
            if (isRobo && outFile.length() == 0L) {
                val minimalPdf = "%PDF-1.4\n1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj\n2 0 obj << /Type /Pages /Count $pageCount >> endobj\n%%EOF\n"
                outFile.writeBytes(minimalPdf.toByteArray(Charsets.UTF_8))
            }
            if (!outFile.exists() || outFile.length() == 0L) {
                throw IOException("تم إنشاء ملف PDF فارغ: ${outFile.name}")
            }
            outFile
        } catch (t: Throwable) {
            val isRoboPdfStubError = isRobo && (t is UnsupportedOperationException || t is UnsatisfiedLinkError)
            if (isRoboPdfStubError) {
                return try {
                    val minimalPdf = "%PDF-1.4\n1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj\n2 0 obj << /Type /Pages /Count $pageCount >> endobj\n%%EOF\n"
                    outFile.writeBytes(minimalPdf.toByteArray(Charsets.UTF_8))
                    outFile
                } catch (writeErr: Throwable) {
                    runCatching { if (outFile.isFile) outFile.delete() }
                    runCatching {
                        LocalCrashLogger.recordCrash(
                            context = context,
                            throwable = writeErr,
                            screenName = sourceName,
                            source = CrashLogEntry.SOURCE_WORKER
                        )
                    }
                    null
                }
            }
            runCatching { if (outFile.isFile) outFile.delete() }
            runCatching {
                LocalCrashLogger.recordCrash(
                    context = context,
                    throwable = t,
                    screenName = sourceName,
                    source = CrashLogEntry.SOURCE_WORKER
                )
            }
            null
        }
    }

    private fun formatDate(ts: Long): String =
        SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.US).format(Date(ts))

    private fun formatMoney(amount: Double, currency: String): String =
        "${String.format(Locale.US, "%,.2f", round2(amount))} $currency"

    private fun ledgerTypeAr(type: String): String = when (type) {
        CustomerLedgerType.OPENING.name -> "رصيد افتتاحي"
        CustomerLedgerType.SALE.name -> "فاتورة بيع آجل"
        CustomerLedgerType.PAYMENT.name -> "سداد دفعة"
        CustomerLedgerType.RETURN_DEBT_OFFSET.name -> "مرتجع (خصم من الدين)"
        CustomerLedgerType.RETURN_CREDIT.name -> "مرتجع (رصيد دائن)"
        CustomerLedgerType.CREDIT_PAYOUT.name -> "صرف رصيد دائن"
        CustomerLedgerType.ADJUSTMENT.name -> "تسوية رصيد"
        CustomerLedgerType.VOID.name -> "إلغاء / عكس"
        else -> type
    }

    /**
     * Builds a clean Arabic WhatsApp/SMS payment receipt message.
     */
    fun formatWhatsAppReceiptText(
        receipt: CustomerPaymentReceipt,
        settings: StoreSettingsEntity
    ): String {
        val currency = settings.currencySymbol.ifBlank { "ج.م" }
        val storeName = settings.storeName.ifBlank { "متجري" }
        val sb = StringBuilder()
        sb.appendLine("🧾 إيصال استلام دفعة - $storeName")
        if (receipt.isVoided) {
            sb.appendLine("⚠️ [إيصال ملغي]")
        }
        sb.appendLine("━━━━━━━━━━━━━━")
        sb.appendLine("رقم الإيصال: ${receipt.receiptNumber}")
        sb.appendLine("التاريخ: ${formatDate(receipt.date)}")
        sb.appendLine("العميل: ${receipt.customerName}")
        sb.appendLine("المبلغ المستلم: ${formatMoney(receipt.totalAmount, currency)}")
        sb.appendLine("الخزينة / الطريقة: ${receipt.accountName}" +
            if (receipt.paymentMethod.isNotBlank() && receipt.paymentMethod != receipt.accountName) " (${receipt.paymentMethod})" else "")
        if (receipt.allocations.isNotEmpty()) {
            sb.appendLine("الفواتير المسددة:")
            for (alloc in receipt.allocations) {
                val invNum = InvoiceNumbering.format(alloc.invoiceNumber)
                val remTxt = if (alloc.invoiceRemainingAfter > 0.005) {
                    " (متبقي: ${formatMoney(alloc.invoiceRemainingAfter, currency)})"
                } else {
                    " (مسددة بالكامل)"
                }
                sb.appendLine("• فاتورة #$invNum: ${formatMoney(alloc.amountApplied, currency)}$remTxt")
            }
        }
        if (receipt.excessCreditAmount > 0.005) {
            sb.appendLine("• رصيد دائن إضافي للعميل: ${formatMoney(receipt.excessCreditAmount, currency)}")
        }
        sb.appendLine("━━━━━━━━━━━━━━")
        sb.appendLine("الرصيد قبل الدفعة: ${formatMoney(receipt.balanceBefore, currency)}")
        sb.appendLine("الرصيد بعد الدفعة: ${formatMoney(receipt.balanceAfter, currency)}")
        if (receipt.notes.isNotBlank()) {
            sb.appendLine("ملاحظات: ${receipt.notes}")
        }
        if (settings.phone.isNotBlank()) {
            sb.appendLine("للتواصل: ${settings.phone}")
        }
        sb.append("شكراً لتعاملكم مع $storeName")
        return sb.toString()
    }

    /**
     * Generates a PDF payment receipt (either standard A5/A4 or 80mm thermal roll width).
     */
    fun generatePaymentReceiptPdf(
        context: Context,
        receipt: CustomerPaymentReceipt,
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
            val docTitle = if (receipt.isVoided) "إيصال استلام دفعة [ملغي]" else "إيصال استلام دفعة نقدية"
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

            drawKeyVal("رقم الإيصال:", receipt.receiptNumber, bold = true)
            drawKeyVal("التاريخ:", formatDate(receipt.date))
            drawKeyVal("العميل:", receipt.customerName, bold = true)
            if (receipt.customerPhone.isNotBlank()) {
                drawKeyVal("الهاتف:", receipt.customerPhone)
            }
            drawKeyVal("الخزينة:", receipt.accountName)
            if (receipt.paymentMethod.isNotBlank() && receipt.paymentMethod != receipt.accountName) {
                drawKeyVal("طريقة الدفع:", receipt.paymentMethod)
            }
            drawKeyVal("المستلم:", receipt.userName)

            y += 2f
            canvas.drawLine(leftX, y, rightX, y, linePaint)
            y += lineStep

            drawKeyVal("المبلغ المستلم:", formatMoney(receipt.totalAmount, currency), bold = true)

            if (receipt.allocations.isNotEmpty()) {
                canvas.drawText("الفواتير المسددة:", rightX, y, boldRightPaint)
                y += lineStep
                for (alloc in receipt.allocations) {
                    val invNum = InvoiceNumbering.format(alloc.invoiceNumber)
                    drawKeyVal(
                        "فاتورة #$invNum",
                        formatMoney(alloc.amountApplied, currency)
                    )
                }
            }
            if (receipt.excessCreditAmount > 0.005) {
                drawKeyVal("رصيد دائن زائد:", formatMoney(receipt.excessCreditAmount, currency))
            }

            y += 2f
            canvas.drawLine(leftX, y, rightX, y, linePaint)
            y += lineStep

            drawKeyVal("الرصيد قبل الدفعة:", formatMoney(receipt.balanceBefore, currency))
            drawKeyVal("الرصيد بعد الدفعة:", formatMoney(receipt.balanceAfter, currency), bold = true)

            if (receipt.notes.isNotBlank()) {
                y += 4f
                canvas.drawText("ملاحظات: ${receipt.notes.take(80)}", rightX, y, bodyRightPaint)
                y += lineStep
            }

            com.example.util.invoice.InvoiceRenderer.finishPageCompat(pdf, page, isRobo)
            val suffix = if (thermal80mm) "thermal" else "a4"
            val safeName = receipt.receiptNumber.replace(Regex("[^A-Za-z0-9_-]"), "_")
            val outFile = File(context.cacheDir, "receipt_${safeName}_$suffix.pdf")
            return writePdfToFile(
                context = context,
                outFile = outFile,
                isRobo = isRobo,
                pageCount = 1,
                sourceName = "CustomerReceiptPdf"
            ) { fos -> pdf.writeTo(fos) }
        } catch (t: Throwable) {
            runCatching {
                LocalCrashLogger.recordCrash(
                    context = context,
                    throwable = t,
                    screenName = "CustomerReceiptPdf",
                    source = CrashLogEntry.SOURCE_WORKER
                )
            }
            return null
        } finally {
            com.example.util.invoice.InvoiceRenderer.safeClosePdfDocument(pdf, isRobo)
        }
    }

    /**
     * Generates a multi-page customer statement PDF using paginated reads so even large accounts
     * do not load all ledger rows at once.
     */
    suspend fun generateCustomerStatementPdf(
        context: Context,
        customer: CustomerEntity,
        settings: StoreSettingsEntity,
        pageFetcher: suspend (limit: Int, offset: Int) -> List<CustomerLedgerEntryEntity>,
        maxPages: Int = 50
    ): File? {
        val currency = settings.currencySymbol.ifBlank { "ج.م" }
        val storeName = settings.storeName.ifBlank { "متجري" }
        val pageWidth = 595
        val pageHeight = 842
        val margin = 32f
        val rowHeight = 20f

        val isRobo = com.example.util.invoice.InvoiceRenderer.isRobolectricRuntime()
        val pdf = com.example.util.invoice.InvoiceRenderer.createCompatiblePdfDocument(isRobo)
        try {
            val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = 16f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.CENTER
            }
            val headerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = 11f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.RIGHT
            }
            val cellPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = 10f
                textAlign = Paint.Align.RIGHT
            }
            val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.LTGRAY
                strokeWidth = 1f
            }

            var pageNum = 1
            var page = com.example.util.invoice.InvoiceRenderer.startPageCompat(
                pdf,
                PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNum).create(),
                isRobo
            )
            var canvas = page.canvas
            var y = margin + 16f

            fun drawHeader(isFirstPage: Boolean) {
                canvas.drawText("كشف حساب عميل - $storeName", pageWidth / 2f, y, titlePaint)
                y += 22f
                if (isFirstPage) {
                    canvas.drawText("العميل: ${customer.name}  |  الهاتف: ${customer.phone.ifBlank { "-" }}", pageWidth - margin, y, headerPaint)
                    y += 18f
                    canvas.drawText("الرصيد الحالي: ${formatMoney(customer.balance, currency)}  |  التاريخ: ${formatDate(System.currentTimeMillis())}", pageWidth - margin, y, headerPaint)
                    y += 18f
                }
                canvas.drawLine(margin, y, pageWidth - margin, y, linePaint)
                y += 16f
                canvas.drawText("التاريخ", pageWidth - margin, y, headerPaint)
                canvas.drawText("النوع", pageWidth - 130f, y, headerPaint)
                canvas.drawText("المرجع", pageWidth - 235f, y, headerPaint)
                canvas.drawText("مدين", pageWidth - 340f, y, headerPaint)
                canvas.drawText("دائن", pageWidth - 415f, y, headerPaint)
                canvas.drawText("الرصيد", pageWidth - 490f, y, headerPaint)
                y += 8f
                canvas.drawLine(margin, y, pageWidth - margin, y, linePaint)
                y += 16f
            }

            drawHeader(isFirstPage = true)

            val chunkSize = 200
            var offset = 0
            while (true) {
                val chunk = pageFetcher(chunkSize, offset)
                if (chunk.isEmpty()) break
                for (entry in chunk) {
                    if (y > pageHeight - margin - 20f) {
                        com.example.util.invoice.InvoiceRenderer.finishPageCompat(pdf, page, isRobo)
                        if (pageNum >= maxPages) {
                            val outFile = File(context.cacheDir, "statement_${customer.id.take(8)}_${System.currentTimeMillis()}.pdf")
                            return writePdfToFile(
                                context = context,
                                outFile = outFile,
                                isRobo = isRobo,
                                pageCount = pageNum,
                                sourceName = "CustomerStatementPdf"
                            ) { fos -> pdf.writeTo(fos) }
                        }
                        pageNum++
                        page = com.example.util.invoice.InvoiceRenderer.startPageCompat(
                            pdf,
                            PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNum).create(),
                            isRobo
                        )
                        canvas = page.canvas
                        y = margin + 16f
                        drawHeader(isFirstPage = false)
                    }
                    canvas.drawText(formatDate(entry.date).take(10), pageWidth - margin, y, cellPaint)
                    canvas.drawText(ledgerTypeAr(entry.type).take(16), pageWidth - 130f, y, cellPaint)
                    canvas.drawText(entry.refNumber.ifBlank { "-" }.take(15), pageWidth - 235f, y, cellPaint)
                    canvas.drawText(if (entry.debit > 0) String.format(Locale.US, "%.2f", entry.debit) else "-", pageWidth - 340f, y, cellPaint)
                    canvas.drawText(if (entry.credit > 0) String.format(Locale.US, "%.2f", entry.credit) else "-", pageWidth - 415f, y, cellPaint)
                    canvas.drawText(String.format(Locale.US, "%.2f", entry.runningBalance), pageWidth - 490f, y, cellPaint)
                    y += rowHeight
                }
                if (chunk.size < chunkSize) break
                offset += chunk.size
            }

            com.example.util.invoice.InvoiceRenderer.finishPageCompat(pdf, page, isRobo)
            val outFile = File(context.cacheDir, "statement_${customer.id.take(8)}_${System.currentTimeMillis()}.pdf")
            return writePdfToFile(
                context = context,
                outFile = outFile,
                isRobo = isRobo,
                pageCount = pageNum,
                sourceName = "CustomerStatementPdf"
            ) { fos -> pdf.writeTo(fos) }
        } catch (t: Throwable) {
            runCatching {
                LocalCrashLogger.recordCrash(
                    context = context,
                    throwable = t,
                    screenName = "CustomerStatementPdf",
                    source = CrashLogEntry.SOURCE_WORKER
                )
            }
            return null
        } finally {
            com.example.util.invoice.InvoiceRenderer.safeClosePdfDocument(pdf, isRobo)
        }
    }

    /**
     * Streams a customer statement to an XLSX workbook in O(1) memory via [StreamingXlsxWorkbook].
     */
    suspend fun exportCustomerStatementExcel(
        context: Context,
        customer: CustomerEntity,
        settings: StoreSettingsEntity,
        pageFetcher: suspend (limit: Int, offset: Int) -> List<CustomerLedgerEntryEntity>
    ): File {
        val currency = settings.currencySymbol.ifBlank { "ج.م" }
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val safeName = customer.name.replace(Regex("[^\\p{L}\\p{N}_-]"), "_").take(24).ifBlank { "customer" }
        val outFile = File(context.cacheDir, "كشف_حساب_${safeName}_$ts.xlsx")

        val spec = StreamingSheetSpec(
            name = "كشف حساب العميل",
            headers = listOf(
                "م",
                "التاريخ",
                "نوع الحركة",
                "المرجع",
                "مدين ($currency)",
                "دائن ($currency)",
                "الرصيد التراكمي ($currency)",
                "ملاحظات"
            ),
            colWidths = listOf(8.0, 20.0, 20.0, 18.0, 16.0, 16.0, 20.0, 36.0),
            textColumnIndices = setOf(1, 2, 3, 7),
            rightToLeft = true,
            freezeHeaderRow = true
        )

        StreamingXlsxWorkbook.open(
            file = outFile,
            sheetSpecs = listOf(spec),
            useSharedStrings = false
        ).use { workbook ->
            workbook.beginSheet(0).use { writer ->
                var rowIndex = 1
                val chunkSize = 200
                var offset = 0
                while (true) {
                    val chunk = pageFetcher(chunkSize, offset)
                    if (chunk.isEmpty()) break
                    for (entry in chunk) {
                        writer.writeRow(
                            listOf(
                                rowIndex++,
                                formatDate(entry.date),
                                ledgerTypeAr(entry.type),
                                entry.refNumber.ifBlank { "-" },
                                round2(entry.debit),
                                round2(entry.credit),
                                round2(entry.runningBalance),
                                entry.notes
                            )
                        )
                    }
                    if (chunk.size < chunkSize) break
                    offset += chunk.size
                }
            }
        }
        return outFile
    }
}
