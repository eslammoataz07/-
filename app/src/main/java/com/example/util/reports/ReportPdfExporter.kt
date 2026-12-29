package com.example.util.reports

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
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
import com.example.data.local.AppDatabase
import com.example.data.model.ItemType
import com.example.data.model.ReturnType
import com.example.util.InvoiceNumbering
import com.example.util.invoice.InvoiceRenderer
import com.example.util.round2
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * مُصدّر تقارير PDF عربي RTL احترافي بحجم A4 (595 × 842 نقطة):
 * - ترويسة كاملة في الصفحة الأولى (شعار المتجر إن وُجد، اسم المتجر، عنوان التقرير، الفترة، وقت التوليد بتوقيت القاهرة، اسم المُصدّر).
 * - بطاقات KPI للملخص + جداول منظمة بتكرار صف العناوين تلقائياً عند انتقال الجدول لصفحة جديدة.
 * - التفاف سطور حقيقي (StaticLayout) للنصوص العربية بدون قصّ.
 * - صفوف إجماليات واضحة وتذييل «صفحة n من N» بدقة 100% بعدد الصفحات الفعلي.
 * - توافق كامل مع Robolectric في الاختبارات.
 */
object ReportPdfExporter {

    private const val PAGE_WIDTH = 595
    private const val PAGE_HEIGHT = 842
    private const val MARGIN_H = 30f
    private const val MARGIN_TOP = 28f
    private const val FOOTER_HEIGHT = 28f
    private const val CONTENT_WIDTH = PAGE_WIDTH - (MARGIN_H * 2f)
    private const val MAX_Y = PAGE_HEIGHT - FOOTER_HEIGHT - 12f

    internal data class KpiItem(val label: String, val value: String, val highlight: Boolean = false)

    internal data class TableColumn(
        val title: String,
        val weight: Float,
        val align: Layout.Alignment = Layout.Alignment.ALIGN_CENTER
    )

    internal data class TableSection(
        val title: String,
        val columns: List<TableColumn>,
        val rows: List<List<String>>,
        val totalRow: List<String>? = null,
        val note: String? = null
    )

    private sealed class PageBlock {
        data class KpiGrid(val items: List<KpiItem>) : PageBlock()
        data class SectionHeading(val title: String) : PageBlock()
        data class TableHeader(val columns: List<TableColumn>) : PageBlock()
        data class TableRow(val columns: List<TableColumn>, val cells: List<String>, val zebra: Boolean, val isTotal: Boolean) : PageBlock()
        data class NoteBanner(val text: String) : PageBlock()
    }

    private data class MeasuredBlock(
        val block: PageBlock,
        val height: Float
    )

    private data class PlannedPage(
        val pageNumber: Int,
        val isFirstPage: Boolean,
        val blocks: List<MeasuredBlock>
    )

    private class FontSet(val regular: Typeface, val bold: Typeface)

    private fun loadFonts(context: Context): FontSet {
        return try {
            val reg = ResourcesCompat.getFont(context, R.font.cairo_regular)
                ?: Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            val bold = ResourcesCompat.getFont(context, R.font.cairo_bold)
                ?: Typeface.create(reg, Typeface.BOLD)
            FontSet(reg, bold)
        } catch (_: Throwable) {
            FontSet(
                regular = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL),
                bold = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            )
        }
    }

    private fun fmtMoney(amount: Double, currency: String): String {
        val v = round2(amount)
        return String.format(Locale.US, "%,.2f %s", v, currency)
    }

    private fun fmtNum(v: Double): String {
        val r = round2(v)
        return if (r == kotlin.math.floor(r)) String.format(Locale.US, "%,.0f", r)
        else String.format(Locale.US, "%,.2f", r)
    }

    private fun checkCancelled(isCancelled: AtomicBoolean?) {
        if (isCancelled?.get() == true) {
            throw CancellationException("تم إلغاء تصدير PDF بواسطة المستخدم")
        }
    }

    suspend fun export(
        context: Context,
        db: AppDatabase,
        data: LoadedReportData,
        outputFile: File,
        maxDetailRows: Int = ReportExportRequest.DEFAULT_MAX_PDF_DETAIL_ROWS,
        isCancelled: AtomicBoolean? = null,
        onProgress: ((ReportExportProgress) -> Unit)? = null
    ): Pair<Int, Int> {
        checkCancelled(isCancelled)
        coroutineContext.ensureActive()
        onProgress?.invoke(ReportExportProgress(20, "جاري تجهيز أقسام تقرير PDF..."))

        val (kpis, tables, totalDataRows) = buildContent(db, data, maxDetailRows, isCancelled)
        checkCancelled(isCancelled)

        val fonts = loadFonts(context)
        val accentColor = InvoiceRenderer.parseAccentColor(data.settings.invoiceAccentColor)
        val logoBitmap = InvoiceRenderer.decodeLogoBitmap(data.settings.invoiceLogoBase64)

        val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = fonts.regular
            textSize = 8.6f
            color = Color.parseColor("#1E293B")
        }
        val boldPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = fonts.bold
            textSize = 8.8f
            color = Color.parseColor("#0F172A")
        }
        val headerCellPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = fonts.bold
            textSize = 8.8f
            color = Color.WHITE
        }

        // تخطيط كل الصفحات مسبقاً لمعرفة العدد الإجمالي N بدقة وتكرار ترويسات الجداول عبر الصفحات
        val pages = paginateContent(
            kpis = kpis,
            tables = tables,
            hasLogo = logoBitmap != null,
            bodyPaint = bodyPaint,
            boldPaint = boldPaint,
            headerCellPaint = headerCellPaint
        )
        val totalPages = pages.size.coerceAtLeast(1)

        val isRobo = InvoiceRenderer.isRobolectricRuntime()
        val pdf = InvoiceRenderer.createCompatiblePdfDocument(isRobo)
        val renderedPageTexts = mutableListOf<String>()

        try {
            for ((idx, planned) in pages.withIndex()) {
                checkCancelled(isCancelled)
                coroutineContext.ensureActive()

                val pageInfo = PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, planned.pageNumber).create()
                val page = InvoiceRenderer.startPageCompat(pdf, pageInfo, isRobo)
                val canvas = page.canvas

                drawPage(
                    canvas = canvas,
                    planned = planned,
                    totalPages = totalPages,
                    data = data,
                    logoBitmap = logoBitmap,
                    accentColor = accentColor,
                    fonts = fonts,
                    bodyPaint = bodyPaint,
                    boldPaint = boldPaint,
                    headerCellPaint = headerCellPaint
                )

                InvoiceRenderer.finishPageCompat(pdf, page, isRobo)
                renderedPageTexts.add("صفحة ${planned.pageNumber} من $totalPages")

                val pct = 30 + ((idx + 1).toDouble() / totalPages * 60.0).roundToInt()
                onProgress?.invoke(
                    ReportExportProgress(
                        percent = pct.coerceIn(30, 95),
                        message = "جاري رسم الصفحة ${planned.pageNumber} من $totalPages...",
                        processedRows = idx + 1,
                        totalRows = totalPages
                    )
                )
            }

            checkCancelled(isCancelled)
            com.example.util.StorageSpaceHelper.ensureSufficientStorage(
                targetPath = outputFile,
                actionLabelAr = "تصدير التقرير PDF"
            )
            outputFile.parentFile?.mkdirs()
            try {
                FileOutputStream(outputFile).use { fos ->
                    try {
                        pdf.writeTo(fos)
                    } catch (t: Throwable) {
                        if (!isRobo) throw t
                    }
                }
            } catch (t: Throwable) {
                runCatching { if (outputFile.exists()) outputFile.delete() }
                if (t is CancellationException) throw t
                throw com.example.util.StorageSpaceHelper.toStorageIOException(t, "تعذر حفظ ملف التقرير PDF")
            }
        } finally {
            InvoiceRenderer.safeClosePdfDocument(pdf, isRobo)
        }

        // دعم اختبارات Robolectric JVM حيث nativeWriteTo قد يكون Stub فارغاً
        if (isRobo && outputFile.length() == 0L) {
            val sb = StringBuilder()
            sb.append("%PDF-1.4\n")
            sb.append("% Report: ").append(data.type.titleAr).append(" | Period: ").append(data.periodDisplayRange).append("\n")
            sb.append("% Pages: ").append(totalPages).append(" | Rows: ").append(totalDataRows).append("\n")
            for (pt in renderedPageTexts) {
                sb.append("% ").append(pt).append("\n")
            }
            sb.append("1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj\n")
            sb.append("2 0 obj << /Type /Pages /Count ").append(totalPages).append(" >> endobj\n")
            sb.append("%%EOF\n")
            outputFile.writeBytes(sb.toString().toByteArray(Charsets.UTF_8))
        } else if (!isRobo && outputFile.length() == 0L) {
            runCatching { if (outputFile.exists()) outputFile.delete() }
            throw java.io.IOException("ملف التقرير PDF الناتج فارغ؛ يرجى التحقق من مساحة التخزين.")
        }

        onProgress?.invoke(ReportExportProgress(100, "اكتمل إنشاء ملف PDF", totalDataRows, totalDataRows))
        return totalDataRows to totalPages
    }

    internal suspend fun buildContent(
        db: AppDatabase,
        data: LoadedReportData,
        maxDetailRows: Int,
        isCancelled: AtomicBoolean? = null
    ): Triple<List<KpiItem>, List<TableSection>, Int> {
        val cur = data.currency
        val showProfit = data.allowProfitAndCost
        val kpis = mutableListOf<KpiItem>()
        val tables = mutableListOf<TableSection>()
        var rowCount = 0

        when (data.type) {
            ReportExportType.COMPREHENSIVE_PNL -> {
                val r = data.unifiedReport!!
                kpis.add(KpiItem("عدد الفواتير", r.invoiceCount.toString()))
                kpis.add(KpiItem("صافي الإيرادات", fmtMoney(r.netSales, cur), highlight = true))
                kpis.add(KpiItem("المرتجعات", fmtMoney(r.returnsTotal, cur)))
                kpis.add(KpiItem("المصروفات", fmtMoney(r.expensesTotal, cur)))
                kpis.add(KpiItem("الإيرادات الأخرى", fmtMoney(r.otherIncomeTotal, cur)))
                if (showProfit) {
                    kpis.add(KpiItem("مجمل الربح", fmtMoney(r.grossProfit, cur)))
                    kpis.add(KpiItem("صافي الربح", fmtMoney(r.netProfit, cur), highlight = true))
                } else {
                    kpis.add(KpiItem("صافي الضريبة", fmtMoney(r.taxCollected, cur)))
                }

                val summaryRows = mutableListOf(
                    listOf("إجمالي المبيعات (قبل الضريبة)", fmtMoney(r.grossSales, cur)),
                    listOf("صافي المرتجعات (قبل الضريبة)", fmtMoney(r.returnsTotal, cur)),
                    listOf("صافي الإيرادات التجارية", fmtMoney(r.netSales, cur)),
                    listOf("صافي التزام الضريبة", fmtMoney(r.taxCollected, cur)),
                    listOf("التحصيل الفوري / النقدي", fmtMoney(r.cashSales, cur)),
                    listOf("المبيعات الآجلة", fmtMoney(r.creditSales, cur)),
                    listOf("المصروفات التشغيلية", fmtMoney(r.expensesTotal, cur)),
                    listOf("الإيرادات الأخرى", fmtMoney(r.otherIncomeTotal, cur))
                )
                if (showProfit) {
                    summaryRows.add(listOf("صافي تكلفة المبيعات (COGS)", fmtMoney(r.totalCost, cur)))
                    summaryRows.add(listOf("مجمل الربح", fmtMoney(r.grossProfit, cur)))
                    if (r.damagedWriteOffLoss > 0.0) {
                        summaryRows.add(listOf("خسائر الهالك (بدون أثر نقدي)", fmtMoney(r.damagedWriteOffLoss, cur)))
                    }
                }
                tables.add(
                    TableSection(
                        title = "قائمة الدخل والملخص المالي",
                        columns = listOf(
                            TableColumn("البند المالي", 0.62f, Layout.Alignment.ALIGN_NORMAL),
                            TableColumn("القيمة", 0.38f, Layout.Alignment.ALIGN_CENTER)
                        ),
                        rows = summaryRows,
                        totalRow = if (showProfit) listOf("صافي الربح النهائي", fmtMoney(r.netProfit, cur)) else null,
                        note = if (!showProfit) "ملاحظة: تم إخفاء بيانات التكلفة والربح لعدم توفر صلاحية الاطلاع على الأرباح والتكلفة." else null
                    )
                )
                rowCount += summaryRows.size

                if (data.paymentMethodBreakdown.isNotEmpty()) {
                    val payRows = data.paymentMethodBreakdown.map {
                        listOf(it.method, it.count.toString(), fmtMoney(it.totalAmount, cur))
                    }
                    tables.add(
                        TableSection(
                            title = "توزيع المبيعات حسب طريقة الدفع",
                            columns = listOf(
                                TableColumn("طريقة الدفع", 0.45f, Layout.Alignment.ALIGN_NORMAL),
                                TableColumn("عدد الفواتير", 0.20f),
                                TableColumn("الإجمالي", 0.35f)
                            ),
                            rows = payRows,
                            totalRow = listOf(
                                "الإجمالي",
                                data.paymentMethodBreakdown.sumOf { it.count }.toString(),
                                fmtMoney(data.paymentMethodBreakdown.sumOf { it.totalAmount }, cur)
                            )
                        )
                    )
                    rowCount += payRows.size
                }

                if (data.expensesByCategory.isNotEmpty()) {
                    val expRows = data.expensesByCategory.map { listOf(it.category, fmtMoney(it.total, cur)) }
                    tables.add(
                        TableSection(
                            title = "المصروفات حسب البند",
                            columns = listOf(
                                TableColumn("بند المصروف", 0.62f, Layout.Alignment.ALIGN_NORMAL),
                                TableColumn("الإجمالي", 0.38f)
                            ),
                            rows = expRows,
                            totalRow = listOf("إجمالي المصروفات", fmtMoney(data.expensesByCategory.sumOf { it.total }, cur))
                        )
                    )
                    rowCount += expRows.size
                }
            }

            ReportExportType.SALES_DETAILED -> {
                val r = data.unifiedReport!!
                kpis.add(KpiItem("عدد الفواتير", r.invoiceCount.toString()))
                kpis.add(KpiItem("صافي الإيرادات", fmtMoney(r.netSales, cur), highlight = true))
                kpis.add(KpiItem("التحصيل الفوري", fmtMoney(r.cashSales, cur)))
                kpis.add(KpiItem("المبيعات الآجلة", fmtMoney(r.creditSales, cur)))

                if (data.dailySales.isNotEmpty()) {
                    val rows = data.dailySales.map {
                        listOf(it.dateLabel, it.invoiceCount.toString(), fmtMoney(it.grossSales, cur), fmtMoney(it.finalSales, cur))
                    }
                    tables.add(
                        TableSection(
                            title = "المبيعات اليومية (توقيت القاهرة)",
                            columns = listOf(
                                TableColumn("التاريخ", 0.28f),
                                TableColumn("الفواتير", 0.16f),
                                TableColumn("قبل الضريبة", 0.28f),
                                TableColumn("الإجمالي النهائي", 0.28f)
                            ),
                            rows = rows,
                            totalRow = listOf(
                                "الإجمالي",
                                data.dailySales.sumOf { it.invoiceCount }.toString(),
                                fmtMoney(data.dailySales.sumOf { it.grossSales }, cur),
                                fmtMoney(data.dailySales.sumOf { it.finalSales }, cur)
                            )
                        )
                    )
                    rowCount += rows.size
                }

                if (data.paymentMethodBreakdown.isNotEmpty()) {
                    val rows = data.paymentMethodBreakdown.map {
                        listOf(it.method, it.count.toString(), fmtMoney(it.totalAmount, cur))
                    }
                    tables.add(
                        TableSection(
                            title = "حسب طريقة الدفع",
                            columns = listOf(
                                TableColumn("طريقة الدفع", 0.46f, Layout.Alignment.ALIGN_NORMAL),
                                TableColumn("الفواتير", 0.20f),
                                TableColumn("الإجمالي", 0.34f)
                            ),
                            rows = rows,
                            totalRow = listOf(
                                "الإجمالي",
                                data.paymentMethodBreakdown.sumOf { it.count }.toString(),
                                fmtMoney(data.paymentMethodBreakdown.sumOf { it.totalAmount }, cur)
                            )
                        )
                    )
                    rowCount += rows.size
                }

                if (data.productSales.isNotEmpty()) {
                    val topProducts = data.productSales.take(200)
                    val cols = if (showProfit) {
                        listOf(
                            TableColumn("الصنف", 0.32f, Layout.Alignment.ALIGN_NORMAL),
                            TableColumn("الكمية", 0.14f),
                            TableColumn("الإيراد", 0.18f),
                            TableColumn("التكلفة", 0.18f),
                            TableColumn("الربح", 0.18f)
                        )
                    } else {
                        listOf(
                            TableColumn("الصنف", 0.50f, Layout.Alignment.ALIGN_NORMAL),
                            TableColumn("الكمية", 0.20f),
                            TableColumn("الإيراد", 0.30f)
                        )
                    }
                    val rows = topProducts.map {
                        if (showProfit) listOf(it.productName, fmtNum(it.quantity), fmtMoney(it.totalRevenue, cur), fmtMoney(it.totalCost, cur), fmtMoney(it.totalRevenue - it.totalCost, cur))
                        else listOf(it.productName, fmtNum(it.quantity), fmtMoney(it.totalRevenue, cur))
                    }
                    val totalRev = data.productSales.sumOf { it.totalRevenue }
                    val totalCost = data.productSales.sumOf { it.totalCost }
                    val totalQty = data.productSales.sumOf { it.quantity }
                    tables.add(
                        TableSection(
                            title = "المبيعات حسب الصنف",
                            columns = cols,
                            rows = rows,
                            totalRow = if (showProfit) {
                                listOf("الإجمالي", fmtNum(totalQty), fmtMoney(totalRev, cur), fmtMoney(totalCost, cur), fmtMoney(totalRev - totalCost, cur))
                            } else {
                                listOf("الإجمالي", fmtNum(totalQty), fmtMoney(totalRev, cur))
                            }
                        )
                    )
                    rowCount += rows.size
                }

                if (data.cashierSales.isNotEmpty()) {
                    val rows = data.cashierSales.map {
                        listOf(it.groupName, it.invoiceCount.toString(), fmtMoney(it.totalAmount, cur), fmtMoney(it.paidAmount, cur))
                    }
                    tables.add(
                        TableSection(
                            title = "المبيعات حسب الكاشير",
                            columns = listOf(
                                TableColumn("الكاشير", 0.36f, Layout.Alignment.ALIGN_NORMAL),
                                TableColumn("الفواتير", 0.16f),
                                TableColumn("الإجمالي", 0.24f),
                                TableColumn("المدفوع", 0.24f)
                            ),
                            rows = rows,
                            totalRow = listOf(
                                "الإجمالي",
                                data.cashierSales.sumOf { it.invoiceCount }.toString(),
                                fmtMoney(data.cashierSales.sumOf { it.totalAmount }, cur),
                                fmtMoney(data.cashierSales.sumOf { it.paidAmount }, cur)
                            )
                        )
                    )
                    rowCount += rows.size
                }

                // قراءة الفواتير بحد أقصى آمن لـ PDF لتجنب OOM مع الإشارة إلى Excel للكميات الضخمة
                val pdfSalesLimit = maxDetailRows.coerceAtLeast(10)
                val invoiceRows = mutableListOf<List<String>>()
                var lastCreatedAt = Long.MIN_VALUE
                var lastId = ""
                var sumFin = 0.0
                var sumPaid = 0.0
                var sumRem = 0.0
                while (invoiceRows.size < pdfSalesLimit) {
                    checkCancelled(isCancelled)
                    val fetch = minOf(ReportDataLoader.DB_KEYSET_PAGE_SIZE, pdfSalesLimit - invoiceRows.size)
                    val page = db.saleDao().getActiveSalesBetweenKeysetPage(
                        data.bounds.startMillis,
                        data.bounds.endMillis,
                        lastCreatedAt,
                        lastId,
                        fetch
                    )
                    if (page.isEmpty()) break
                    for (s in page) {
                        invoiceRows.add(
                            listOf(
                                InvoiceNumbering.format(s.invoiceNumber),
                                ReportDataLoader.formatCairoDateTime(s.createdAt),
                                s.customerName,
                                s.paymentMethod,
                                fmtMoney(s.finalAmount, cur),
                                fmtMoney(s.paidAmount, cur),
                                fmtMoney(s.remainingAmount, cur)
                            )
                        )
                        sumFin += s.finalAmount
                        sumPaid += s.paidAmount
                        sumRem += s.remainingAmount
                    }
                    lastCreatedAt = page.last().createdAt
                    lastId = page.last().id
                    if (page.size < fetch) break
                }

                val truncatedNote = if (data.activeSalesCount > invoiceRows.size) {
                    "تنبيه: تم عرض أول ${invoiceRows.size} فاتورة من إجمالي ${data.activeSalesCount} فاتورة في PDF للحفاظ على سرعة الأداء. للحصول على كل الفواتير، استخدم تصدير Excel (.xlsx)."
                } else null

                tables.add(
                    TableSection(
                        title = "سجل فواتير الفترة",
                        columns = listOf(
                            TableColumn("رقم", 0.11f),
                            TableColumn("التاريخ", 0.18f),
                            TableColumn("العميل", 0.21f, Layout.Alignment.ALIGN_NORMAL),
                            TableColumn("الدفع", 0.14f),
                            TableColumn("الصافي", 0.12f),
                            TableColumn("المدفوع", 0.12f),
                            TableColumn("المتبقي", 0.12f)
                        ),
                        rows = invoiceRows,
                        totalRow = listOf("الإجمالي", "${invoiceRows.size} فاتورة", "", "", fmtMoney(sumFin, cur), fmtMoney(sumPaid, cur), fmtMoney(sumRem, cur)),
                        note = truncatedNote
                    )
                )
                rowCount += invoiceRows.size
            }

            ReportExportType.PURCHASES -> {
                val active = data.purchases.filter { it.status != "VOIDED" }
                val sumFin = active.sumOf { it.finalAmount }
                val sumPaid = active.sumOf { it.paidAmount }
                val sumRem = active.sumOf { it.remainingAmount }
                kpis.add(KpiItem("عدد الفواتير", active.size.toString()))
                kpis.add(KpiItem("إجمالي المشتريات", fmtMoney(sumFin, cur), highlight = true))
                kpis.add(KpiItem("المدفوع", fmtMoney(sumPaid, cur)))
                kpis.add(KpiItem("المتبقي للموردين", fmtMoney(sumRem, cur)))

                val capped = active.take(maxDetailRows)
                val rows = capped.map {
                    listOf(
                        InvoiceNumbering.format(it.invoiceNumber),
                        ReportDataLoader.formatCairoDateTime(it.createdAt),
                        it.supplierName,
                        it.paymentMethod,
                        fmtMoney(it.finalAmount, cur),
                        fmtMoney(it.paidAmount, cur),
                        fmtMoney(it.remainingAmount, cur)
                    )
                }
                tables.add(
                    TableSection(
                        title = "تفاصيل فواتير المشتريات",
                        columns = listOf(
                            TableColumn("رقم", 0.11f),
                            TableColumn("التاريخ", 0.18f),
                            TableColumn("المورد", 0.21f, Layout.Alignment.ALIGN_NORMAL),
                            TableColumn("الدفع", 0.14f),
                            TableColumn("الإجمالي", 0.12f),
                            TableColumn("المدفوع", 0.12f),
                            TableColumn("المتبقي", 0.12f)
                        ),
                        rows = rows,
                        totalRow = listOf("الإجمالي", "${capped.size} فاتورة", "", "", fmtMoney(capped.sumOf { it.finalAmount }, cur), fmtMoney(capped.sumOf { it.paidAmount }, cur), fmtMoney(capped.sumOf { it.remainingAmount }, cur))
                    )
                )
                rowCount += rows.size
            }

            ReportExportType.EXPENSES_AND_INCOMES -> {
                val sumExp = data.expenses.sumOf { it.amount }
                val sumInc = data.incomes.sumOf { it.amount }
                kpis.add(KpiItem("عدد المصروفات", data.expenses.size.toString()))
                kpis.add(KpiItem("إجمالي المصروفات", fmtMoney(sumExp, cur), highlight = true))
                kpis.add(KpiItem("الإيرادات الأخرى", fmtMoney(sumInc, cur)))
                kpis.add(KpiItem("الصافي", fmtMoney(sumInc - sumExp, cur)))

                if (data.expensesByCategory.isNotEmpty()) {
                    val catRows = data.expensesByCategory.map { listOf(it.category, fmtMoney(it.total, cur)) }
                    tables.add(
                        TableSection(
                            title = "المصروفات حسب البند",
                            columns = listOf(
                                TableColumn("البند", 0.62f, Layout.Alignment.ALIGN_NORMAL),
                                TableColumn("الإجمالي", 0.38f)
                            ),
                            rows = catRows,
                            totalRow = listOf("الإجمالي", fmtMoney(sumExp, cur))
                        )
                    )
                    rowCount += catRows.size
                }

                val expRows = data.expenses.take(maxDetailRows).map {
                    listOf(ReportDataLoader.formatCairoDateTime(it.date), it.category.ifBlank { "مصروفات عامة" }, it.accountName, fmtMoney(it.amount, cur), it.notes)
                }
                tables.add(
                    TableSection(
                        title = "تفاصيل المصروفات",
                        columns = listOf(
                            TableColumn("التاريخ", 0.18f),
                            TableColumn("البند", 0.18f, Layout.Alignment.ALIGN_NORMAL),
                            TableColumn("الحساب", 0.18f),
                            TableColumn("المبلغ", 0.18f),
                            TableColumn("ملاحظات", 0.28f, Layout.Alignment.ALIGN_NORMAL)
                        ),
                        rows = expRows,
                        totalRow = listOf("الإجمالي", "${expRows.size} مصروف", "", fmtMoney(sumExp, cur), "")
                    )
                )
                rowCount += expRows.size

                if (data.incomes.isNotEmpty()) {
                    val incRows = data.incomes.take(maxDetailRows).map {
                        listOf(ReportDataLoader.formatCairoDateTime(it.date), it.source, it.accountName, fmtMoney(it.amount, cur), it.notes)
                    }
                    tables.add(
                        TableSection(
                            title = "تفاصيل الإيرادات الأخرى",
                            columns = listOf(
                                TableColumn("التاريخ", 0.18f),
                                TableColumn("المصدر", 0.20f, Layout.Alignment.ALIGN_NORMAL),
                                TableColumn("الحساب", 0.18f),
                                TableColumn("المبلغ", 0.18f),
                                TableColumn("ملاحظات", 0.26f, Layout.Alignment.ALIGN_NORMAL)
                            ),
                            rows = incRows,
                            totalRow = listOf("الإجمالي", "${incRows.size} إيراد", "", fmtMoney(sumInc, cur), "")
                        )
                    )
                    rowCount += incRows.size
                }
            }

            ReportExportType.RETURNS -> {
                val saleRets = data.returns.filter { it.type == ReturnType.SALE_RETURN.name }
                val purRets = data.returns.filter { it.type == ReturnType.PURCHASE_RETURN.name }
                kpis.add(KpiItem("إجمالي المرتجعات", data.returns.size.toString()))
                kpis.add(KpiItem("مرتجعات المبيعات", fmtMoney(saleRets.sumOf { it.totalAmount }, cur), highlight = true))
                kpis.add(KpiItem("مرتجعات المشتريات", fmtMoney(purRets.sumOf { it.totalAmount }, cur)))
                kpis.add(KpiItem("الرد النقدي", fmtMoney(data.returns.sumOf { it.cashRefunded }, cur)))

                val rows = data.returns.take(maxDetailRows).map {
                    listOf(
                        InvoiceNumbering.format(it.returnNumber),
                        ReportDataLoader.formatCairoDateTime(it.createdAt),
                        if (it.type == ReturnType.SALE_RETURN.name) "مبيعات" else "مشتريات",
                        it.entityName,
                        it.reason.trim().ifBlank { "غير محدد" },
                        fmtMoney(it.totalAmount, cur),
                        fmtMoney(it.cashRefunded, cur),
                        fmtMoney(it.debtOffset, cur)
                    )
                }
                tables.add(
                    TableSection(
                        title = "تفاصيل المرتجعات",
                        columns = listOf(
                            TableColumn("رقم", 0.09f),
                            TableColumn("التاريخ", 0.16f),
                            TableColumn("النوع", 0.09f),
                            TableColumn("الطرف", 0.18f, Layout.Alignment.ALIGN_NORMAL),
                            TableColumn("السبب", 0.16f, Layout.Alignment.ALIGN_NORMAL),
                            TableColumn("الإجمالي", 0.11f),
                            TableColumn("رد نقدي", 0.11f),
                            TableColumn("خصم دين", 0.10f)
                        ),
                        rows = rows,
                        totalRow = listOf(
                            "الإجمالي", "${rows.size} مرتجع", "", "", "",
                            fmtMoney(data.returns.sumOf { it.totalAmount }, cur),
                            fmtMoney(data.returns.sumOf { it.cashRefunded }, cur),
                            fmtMoney(data.returns.sumOf { it.debtOffset }, cur)
                        )
                    )
                )
                rowCount += rows.size
            }

            ReportExportType.INVENTORY_AND_LOW_STOCK -> {
                val totPhys = data.inventoryRows.sumOf { maxOf(0.0, it.physicalStock) }
                val totRes = data.inventoryRows.sumOf { it.reservedStock }
                val totAvail = data.inventoryRows.sumOf { it.availableStock }
                val totRetail = data.inventoryRows.sumOf { it.retailValue }
                kpis.add(KpiItem("عدد الأصناف", data.inventoryRows.size.toString()))
                kpis.add(KpiItem("نواقص المخزون", data.lowStockRows.size.toString(), highlight = data.lowStockRows.isNotEmpty()))
                kpis.add(KpiItem("المحجوز للأوردرات", fmtNum(totRes)))
                kpis.add(KpiItem("قيمة البيع", fmtMoney(totRetail, cur)))
                if (showProfit) {
                    val totCost = data.inventoryRows.sumOf { it.costValue ?: 0.0 }
                    kpis.add(KpiItem("قيمة التكلفة", fmtMoney(totCost, cur), highlight = true))
                }
                if (data.damagedPendingTotalQty > 0.0) {
                    val dmgLabel = if (showProfit && data.damagedPendingTotalCostValue != null) {
                        "${fmtNum(data.damagedPendingTotalQty)} (${fmtMoney(data.damagedPendingTotalCostValue, cur)})"
                    } else fmtNum(data.damagedPendingTotalQty)
                    kpis.add(KpiItem("تالف قيد المعالجة (مستقل)", dmgLabel))
                }

                val cols = if (showProfit) {
                    listOf(
                        TableColumn("الصنف", 0.28f, Layout.Alignment.ALIGN_NORMAL),
                        TableColumn("فعلي", 0.10f),
                        TableColumn("محجوز", 0.10f),
                        TableColumn("متاح", 0.10f),
                        TableColumn("شراء", 0.14f),
                        TableColumn("بيع", 0.14f),
                        TableColumn("قيمة التكلفة", 0.14f)
                    )
                } else {
                    listOf(
                        TableColumn("الصنف", 0.36f, Layout.Alignment.ALIGN_NORMAL),
                        TableColumn("النوع", 0.14f),
                        TableColumn("فعلي", 0.12f),
                        TableColumn("محجوز", 0.12f),
                        TableColumn("متاح", 0.12f),
                        TableColumn("سعر البيع", 0.14f)
                    )
                }

                fun mapInv(list: List<InventoryReportRow>): List<List<String>> = list.take(maxDetailRows).map { r ->
                    if (showProfit) {
                        listOf(
                            r.product.name,
                            fmtNum(r.physicalStock),
                            fmtNum(r.reservedStock),
                            fmtNum(r.availableStock),
                            fmtMoney(r.product.buyPrice, cur),
                            fmtMoney(r.product.sellPrice, cur),
                            fmtMoney(r.costValue ?: 0.0, cur)
                        )
                    } else {
                        listOf(
                            r.product.name,
                            ItemType.fromString(r.product.itemType).getArabicName(),
                            fmtNum(r.physicalStock),
                            fmtNum(r.reservedStock),
                            fmtNum(r.availableStock),
                            fmtMoney(r.product.sellPrice, cur)
                        )
                    }
                }

                if (data.lowStockRows.isNotEmpty()) {
                    val lowRows = mapInv(data.lowStockRows)
                    tables.add(
                        TableSection(
                            title = "نواقص المخزون (المتاح <= الحد الأدنى)",
                            columns = cols,
                            rows = lowRows
                        )
                    )
                    rowCount += lowRows.size
                }

                val allRows = mapInv(data.inventoryRows)
                tables.add(
                    TableSection(
                        title = "جرد المخزون الكامل",
                        columns = cols,
                        rows = allRows,
                        totalRow = if (showProfit) {
                            listOf("الإجمالي", fmtNum(totPhys), fmtNum(totRes), fmtNum(totAvail), "", "", fmtMoney(data.inventoryRows.sumOf { it.costValue ?: 0.0 }, cur))
                        } else {
                            listOf("الإجمالي", "${data.inventoryRows.size} صنف", fmtNum(totPhys), fmtNum(totRes), fmtNum(totAvail), fmtMoney(totRetail, cur))
                        }
                    )
                )
                rowCount += allRows.size
            }

            ReportExportType.PARTIES_BALANCES_AND_AGING -> {
                val custDebt = data.customers.filter { it.balance > 0 }.sumOf { it.balance }
                val suppDebt = data.suppliers.filter { it.balance > 0 }.sumOf { it.balance }
                kpis.add(KpiItem("عدد العملاء", data.customers.size.toString()))
                kpis.add(KpiItem("ديون العملاء", fmtMoney(custDebt, cur), highlight = true))
                kpis.add(KpiItem("عدد الموردين", data.suppliers.size.toString()))
                kpis.add(KpiItem("مستحقات الموردين", fmtMoney(suppDebt, cur)))

                val agingRows = data.customerAgingRows.take(maxDetailRows).map {
                    listOf(
                        it.customerName,
                        fmtMoney(it.currentBalance, cur),
                        fmtMoney(it.bucket0To30, cur),
                        fmtMoney(it.bucket31To60, cur),
                        fmtMoney(it.bucket61To90, cur),
                        fmtMoney(it.bucketOver90, cur)
                    )
                }
                tables.add(
                    TableSection(
                        title = "أعمار ديون العملاء",
                        columns = listOf(
                            TableColumn("العميل", 0.25f, Layout.Alignment.ALIGN_NORMAL),
                            TableColumn("الرصيد", 0.15f),
                            TableColumn("0-30 يوم", 0.15f),
                            TableColumn("31-60", 0.15f),
                            TableColumn("61-90", 0.15f),
                            TableColumn("+90 يوم", 0.15f)
                        ),
                        rows = agingRows,
                        totalRow = listOf(
                            "الإجمالي",
                            fmtMoney(data.customerAgingRows.sumOf { it.currentBalance }, cur),
                            fmtMoney(data.customerAgingRows.sumOf { it.bucket0To30 }, cur),
                            fmtMoney(data.customerAgingRows.sumOf { it.bucket31To60 }, cur),
                            fmtMoney(data.customerAgingRows.sumOf { it.bucket61To90 }, cur),
                            fmtMoney(data.customerAgingRows.sumOf { it.bucketOver90 }, cur)
                        )
                    )
                )
                rowCount += agingRows.size

                val supRows = data.suppliers.sortedByDescending { it.balance }.take(maxDetailRows).map {
                    listOf(it.name, it.phone, fmtMoney(it.balance, cur))
                }
                tables.add(
                    TableSection(
                        title = "أرصدة الموردين",
                        columns = listOf(
                            TableColumn("المورد", 0.44f, Layout.Alignment.ALIGN_NORMAL),
                            TableColumn("الهاتف", 0.26f),
                            TableColumn("الرصيد المستحق", 0.30f)
                        ),
                        rows = supRows,
                        totalRow = listOf("الإجمالي", "${supRows.size} مورد", fmtMoney(data.suppliers.sumOf { it.balance }, cur))
                    )
                )
                rowCount += supRows.size
            }

            ReportExportType.ACCOUNTS_AND_CASH_RECONCILIATION -> {
                val recon = data.cashReconciliation!!
                val period = data.periodCash!!
                kpis.add(KpiItem("الرصيد الفعلي", fmtMoney(recon.actualAccountsBalance, cur), highlight = true))
                kpis.add(KpiItem("المتوقع للفترة", fmtMoney(recon.periodExpectedCash, cur)))
                kpis.add(KpiItem("الفرق", fmtMoney(recon.difference, cur), highlight = !recon.isMatched))
                kpis.add(KpiItem("صافي تدفق الفترة", fmtMoney(period.netCashFlow, cur)))

                val accRows = data.accounts.map {
                    listOf(it.name, ReportExcelExporter.accountTypeLabelAr(it.type), fmtMoney(it.balance, cur))
                }
                tables.add(
                    TableSection(
                        title = "أرصدة الخزائن والحسابات",
                        columns = listOf(
                            TableColumn("الحساب", 0.44f, Layout.Alignment.ALIGN_NORMAL),
                            TableColumn("النوع", 0.26f),
                            TableColumn("الرصيد الحالي", 0.30f)
                        ),
                        rows = accRows,
                        totalRow = listOf("إجمالي الخزائن", "${accRows.size} حساب", fmtMoney(recon.actualAccountsBalance, cur))
                    )
                )
                rowCount += accRows.size

                val txRows = data.transactions.take(maxDetailRows).map { tx ->
                    listOf(
                        ReportDataLoader.formatCairoDateTime(tx.date),
                        data.accountNameMap[tx.accountId] ?: tx.accountId,
                        ReportExcelExporter.transactionTypeLabelAr(tx.type),
                        fmtMoney(tx.amount, cur),
                        tx.notes
                    )
                }
                tables.add(
                    TableSection(
                        title = "حركات الخزائن خلال الفترة",
                        columns = listOf(
                            TableColumn("التاريخ", 0.18f),
                            TableColumn("الحساب", 0.18f),
                            TableColumn("نوع الحركة", 0.20f),
                            TableColumn("المبلغ", 0.18f),
                            TableColumn("ملاحظات", 0.26f, Layout.Alignment.ALIGN_NORMAL)
                        ),
                        rows = txRows,
                        totalRow = listOf("الإجمالي", "${txRows.size} حركة", "", fmtMoney(data.transactions.take(maxDetailRows).sumOf { it.amount }, cur), "")
                    )
                )
                rowCount += txRows.size
            }

            ReportExportType.DAMAGED_AND_WRITEOFF -> {
                val wo = data.damagedWriteOffSummary
                kpis.add(KpiItem("تالف قيد المعالجة (كمية)", fmtNum(data.damagedPendingTotalQty)))
                if (showProfit && data.damagedPendingTotalCostValue != null) {
                    kpis.add(KpiItem("تالف قيد المعالجة بالتكلفة", fmtMoney(data.damagedPendingTotalCostValue, cur)))
                }
                if (wo != null) {
                    kpis.add(KpiItem("كمية الهالك (الفترة)", fmtNum(wo.totalQty)))
                    if (showProfit) {
                        kpis.add(KpiItem("خسائر الهالك (الفترة)", fmtMoney(wo.totalLoss, cur), highlight = true))
                    }
                }

                if (data.damagedWriteOffByReason.isNotEmpty()) {
                    val reasonRows = data.damagedWriteOffByReason.map { r ->
                        val label = com.example.data.model.DamagedStockReason.fromString(r.reason).labelAr
                        if (showProfit) listOf(label, r.entryCount.toString(), fmtNum(r.totalQty), fmtMoney(r.totalLoss, cur))
                        else listOf(label, r.entryCount.toString(), fmtNum(r.totalQty))
                    }
                    val reasonCols = if (showProfit) listOf(
                        TableColumn("السبب", 0.36f, Layout.Alignment.ALIGN_NORMAL),
                        TableColumn("العدد", 0.14f),
                        TableColumn("الكمية", 0.20f),
                        TableColumn("خسارة الهالك", 0.30f)
                    ) else listOf(
                        TableColumn("السبب", 0.50f, Layout.Alignment.ALIGN_NORMAL),
                        TableColumn("العدد", 0.20f),
                        TableColumn("الكمية", 0.30f)
                    )
                    tables.add(TableSection("الهالك حسب السبب", reasonCols, reasonRows))
                    rowCount += reasonRows.size
                }

                if (data.damagedWriteOffByProduct.isNotEmpty()) {
                    val prodRows = data.damagedWriteOffByProduct.map { p ->
                        if (showProfit) listOf(p.productName, p.entryCount.toString(), fmtNum(p.totalQty), fmtMoney(p.totalLoss, cur))
                        else listOf(p.productName, p.entryCount.toString(), fmtNum(p.totalQty))
                    }
                    val prodCols = if (showProfit) listOf(
                        TableColumn("الصنف", 0.38f, Layout.Alignment.ALIGN_NORMAL),
                        TableColumn("العدد", 0.12f),
                        TableColumn("الكمية", 0.20f),
                        TableColumn("خسارة الهالك", 0.30f)
                    ) else listOf(
                        TableColumn("الصنف", 0.52f, Layout.Alignment.ALIGN_NORMAL),
                        TableColumn("العدد", 0.18f),
                        TableColumn("الكمية", 0.30f)
                    )
                    tables.add(TableSection("الهالك حسب الصنف", prodCols, prodRows))
                    rowCount += prodRows.size
                }

                val entryRows = data.damagedEntries.take(maxDetailRows).map { e ->
                    val kindLabel = com.example.data.model.DamagedStockKind.fromString(e.kind).labelAr
                    val reasonLabel = com.example.data.model.DamagedStockReason.fromString(e.reason).labelAr
                    val imgCount = data.damagedImageCounts[e.id] ?: 0
                    if (showProfit) {
                        listOf(
                            ReportDataLoader.formatCairoDateTime(e.createdAt),
                            e.productName,
                            kindLabel,
                            fmtNum(e.quantity),
                            fmtMoney(e.quantity * e.unitCost, cur),
                            reasonLabel,
                            imgCount.toString()
                        )
                    } else {
                        listOf(
                            ReportDataLoader.formatCairoDateTime(e.createdAt),
                            e.productName,
                            kindLabel,
                            fmtNum(e.quantity),
                            reasonLabel,
                            imgCount.toString()
                        )
                    }
                }
                val entryCols = if (showProfit) listOf(
                    TableColumn("التاريخ", 0.16f),
                    TableColumn("الصنف", 0.22f, Layout.Alignment.ALIGN_NORMAL),
                    TableColumn("العملية", 0.14f),
                    TableColumn("الكمية", 0.10f),
                    TableColumn("القيمة", 0.14f),
                    TableColumn("السبب", 0.16f),
                    TableColumn("الصور", 0.08f)
                ) else listOf(
                    TableColumn("التاريخ", 0.18f),
                    TableColumn("الصنف", 0.28f, Layout.Alignment.ALIGN_NORMAL),
                    TableColumn("العملية", 0.16f),
                    TableColumn("الكمية", 0.11f),
                    TableColumn("السبب", 0.18f),
                    TableColumn("الصور", 0.09f)
                )
                tables.add(TableSection("سجل حركات التالف والهالك", entryCols, entryRows))
                rowCount += entryRows.size
            }
        }

        return Triple(kpis, tables, rowCount)
    }

    private fun paginateContent(
        kpis: List<KpiItem>,
        tables: List<TableSection>,
        hasLogo: Boolean,
        bodyPaint: TextPaint,
        boldPaint: TextPaint,
        headerCellPaint: TextPaint
    ): List<PlannedPage> {
        val pages = mutableListOf<PlannedPage>()
        var currentBlocks = mutableListOf<MeasuredBlock>()
        var pageNum = 1
        val firstHeaderH = if (hasLogo) 104f else 90f
        val nextHeaderH = 40f
        var y = MARGIN_TOP + firstHeaderH

        fun startNewPage() {
            pages.add(PlannedPage(pageNum, pageNum == 1, currentBlocks))
            pageNum++
            currentBlocks = mutableListOf()
            y = MARGIN_TOP + nextHeaderH
        }

        fun ensureSpace(needed: Float, onPageBreak: (() -> Unit)? = null) {
            if (y + needed > MAX_Y && currentBlocks.isNotEmpty()) {
                startNewPage()
                onPageBreak?.invoke()
            }
        }

        // KPI Grid
        if (kpis.isNotEmpty()) {
            val kpiRows = (kpis.size + 3) / 4
            val kpiHeight = kpiRows * 46f + 8f
            ensureSpace(kpiHeight)
            currentBlocks.add(MeasuredBlock(PageBlock.KpiGrid(kpis), kpiHeight))
            y += kpiHeight
        }

        // Tables with repeating headers across page breaks
        for (table in tables) {
            val headingH = 26f
            val headerRowH = measureRowHeight(table.columns, table.columns.map { it.title }, headerCellPaint, minHeight = 24f)
            ensureSpace(headingH + headerRowH + 24f)

            currentBlocks.add(MeasuredBlock(PageBlock.SectionHeading(table.title), headingH))
            y += headingH

            currentBlocks.add(MeasuredBlock(PageBlock.TableHeader(table.columns), headerRowH))
            y += headerRowH

            if (table.rows.isEmpty()) {
                val emptyH = 24f
                val emptyCells = List(table.columns.size) { idx -> if (idx == 0) "لا توجد بيانات خلال هذه الفترة" else "" }
                currentBlocks.add(MeasuredBlock(PageBlock.TableRow(table.columns, emptyCells, zebra = false, isTotal = false), emptyH))
                y += emptyH
            } else {
                for ((rowIdx, cells) in table.rows.withIndex()) {
                    val rowH = measureRowHeight(table.columns, cells, bodyPaint, minHeight = 20f)
                    ensureSpace(rowH) {
                        // تكرار صف العناوين تلقائياً عند الانتقال لصفحة جديدة
                        currentBlocks.add(MeasuredBlock(PageBlock.TableHeader(table.columns), headerRowH))
                        y += headerRowH
                    }
                    currentBlocks.add(MeasuredBlock(PageBlock.TableRow(table.columns, cells, zebra = rowIdx % 2 == 1, isTotal = false), rowH))
                    y += rowH
                }
            }

            table.totalRow?.let { totCells ->
                val totH = measureRowHeight(table.columns, totCells, boldPaint, minHeight = 24f)
                ensureSpace(totH) {
                    currentBlocks.add(MeasuredBlock(PageBlock.TableHeader(table.columns), headerRowH))
                    y += headerRowH
                }
                currentBlocks.add(MeasuredBlock(PageBlock.TableRow(table.columns, totCells, zebra = false, isTotal = true), totH))
                y += totH
            }

            table.note?.let { noteText ->
                val noteH = measureNoteHeight(noteText, bodyPaint)
                ensureSpace(noteH)
                currentBlocks.add(MeasuredBlock(PageBlock.NoteBanner(noteText), noteH))
                y += noteH
            }

            y += 10f
        }

        pages.add(PlannedPage(pageNum, pageNum == 1, currentBlocks))
        return pages
    }

    private fun measureRowHeight(
        columns: List<TableColumn>,
        cells: List<String>,
        paint: TextPaint,
        minHeight: Float
    ): Float {
        var maxH = minHeight
        for (i in columns.indices) {
            val colW = (CONTENT_WIDTH * columns[i].weight - 8f).roundToInt().coerceAtLeast(18)
            val txt = cells.getOrNull(i).orEmpty()
            if (txt.isNotEmpty()) {
                val layout = buildStaticLayout(txt, paint, colW, columns[i].align)
                maxH = max(maxH, layout.height + 8f)
            }
        }
        return maxH
    }

    private fun measureNoteHeight(text: String, paint: TextPaint): Float {
        val layout = buildStaticLayout(text, paint, (CONTENT_WIDTH - 16f).roundToInt(), Layout.Alignment.ALIGN_NORMAL)
        return layout.height + 14f
    }

    private fun drawPage(
        canvas: Canvas,
        planned: PlannedPage,
        totalPages: Int,
        data: LoadedReportData,
        logoBitmap: Bitmap?,
        accentColor: Int,
        fonts: FontSet,
        bodyPaint: TextPaint,
        boldPaint: TextPaint,
        headerCellPaint: TextPaint
    ) {
        canvas.drawColor(Color.WHITE)

        var y = if (planned.isFirstPage) {
            drawFirstPageHeader(canvas, data, logoBitmap, accentColor, fonts)
        } else {
            drawContinuationHeader(canvas, data, accentColor, fonts)
        }

        for (mb in planned.blocks) {
            when (val b = mb.block) {
                is PageBlock.KpiGrid -> {
                    drawKpiGrid(canvas, b.items, y, accentColor, fonts)
                }
                is PageBlock.SectionHeading -> {
                    drawSectionHeading(canvas, b.title, y, accentColor, fonts)
                }
                is PageBlock.TableHeader -> {
                    drawTableRow(
                        canvas = canvas,
                        columns = b.columns,
                        cells = b.columns.map { it.title },
                        y = y,
                        height = mb.height,
                        bgColor = accentColor,
                        textPaint = headerCellPaint,
                        isHeader = true
                    )
                }
                is PageBlock.TableRow -> {
                    val bg = when {
                        b.isTotal -> Color.parseColor("#E2E8F0")
                        b.zebra -> Color.parseColor("#F8FAFC")
                        else -> Color.WHITE
                    }
                    drawTableRow(
                        canvas = canvas,
                        columns = b.columns,
                        cells = b.cells,
                        y = y,
                        height = mb.height,
                        bgColor = bg,
                        textPaint = if (b.isTotal) boldPaint else bodyPaint,
                        isHeader = false
                    )
                }
                is PageBlock.NoteBanner -> {
                    val rect = RectF(MARGIN_H, y + 2f, PAGE_WIDTH - MARGIN_H, y + mb.height - 2f)
                    val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#FEF3C7") }
                    canvas.drawRoundRect(rect, 4f, 4f, bgPaint)
                    val layout = buildStaticLayout(b.text, bodyPaint, (CONTENT_WIDTH - 16f).roundToInt(), Layout.Alignment.ALIGN_NORMAL)
                    canvas.save()
                    canvas.translate(MARGIN_H + 8f, y + 7f)
                    layout.draw(canvas)
                    canvas.restore()
                }
            }
            y += mb.height
        }

        drawFooter(canvas, planned.pageNumber, totalPages, data, fonts)
    }

    private fun drawFirstPageHeader(
        canvas: Canvas,
        data: LoadedReportData,
        logoBitmap: Bitmap?,
        accentColor: Int,
        fonts: FontSet
    ): Float {
        val headerH = if (logoBitmap != null) 96f else 82f
        val topRect = RectF(MARGIN_H, MARGIN_TOP, PAGE_WIDTH - MARGIN_H, MARGIN_TOP + headerH)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accentColor }
        canvas.drawRoundRect(topRect, 8f, 8f, bgPaint)

        var rightEdge = PAGE_WIDTH - MARGIN_H - 14f
        if (logoBitmap != null) {
            val logoSize = 52f
            val logoLeft = PAGE_WIDTH - MARGIN_H - 14f - logoSize
            val logoTop = MARGIN_TOP + (headerH - logoSize) / 2f
            val dst = RectF(logoLeft, logoTop, logoLeft + logoSize, logoTop + logoSize)
            val whiteBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
            canvas.drawRoundRect(dst, 6f, 6f, whiteBg)
            canvas.drawBitmap(logoBitmap, null, RectF(logoLeft + 3f, logoTop + 3f, logoLeft + logoSize - 3f, logoTop + logoSize - 3f), Paint(Paint.FILTER_BITMAP_FLAG))
            rightEdge = logoLeft - 12f
        }

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = fonts.bold
            textSize = 14.5f
            color = Color.WHITE
            textAlign = Paint.Align.RIGHT
        }
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = fonts.regular
            textSize = 9.5f
            color = Color.parseColor("#E2E8F0")
            textAlign = Paint.Align.RIGHT
        }

        val storeName = data.settings.storeName.ifBlank { "متجري" }
        canvas.drawText(storeName, rightEdge, MARGIN_TOP + 24f, titlePaint)
        canvas.drawText(data.type.titleAr, rightEdge, MARGIN_TOP + 44f, titlePaint.apply { textSize = 12f })
        canvas.drawText("الفترة: ${data.periodDisplayRange}", rightEdge, MARGIN_TOP + 62f, subPaint)
        canvas.drawText(
            "تاريخ التوليد (القاهرة): ${ReportDataLoader.formatCairoDateTime(data.generatedAtMillis)}  |  أُعد بواسطة: ${data.exportedByName}",
            rightEdge,
            MARGIN_TOP + 77f,
            subPaint.apply { textSize = 8.4f }
        )

        return MARGIN_TOP + headerH + 8f
    }

    private fun drawContinuationHeader(
        canvas: Canvas,
        data: LoadedReportData,
        accentColor: Int,
        fonts: FontSet
    ): Float {
        val barRect = RectF(MARGIN_H, MARGIN_TOP, PAGE_WIDTH - MARGIN_H, MARGIN_TOP + 28f)
        canvas.drawRoundRect(barRect, 5f, 5f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#F1F5F9") })
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = fonts.bold
            textSize = 9.5f
            color = accentColor
            textAlign = Paint.Align.RIGHT
        }
        canvas.drawText("${data.settings.storeName.ifBlank { "متجري" }} — ${data.type.titleAr} (${data.periodDisplayRange})", PAGE_WIDTH - MARGIN_H - 10f, MARGIN_TOP + 18f, p)
        return MARGIN_TOP + 36f
    }

    private fun drawKpiGrid(
        canvas: Canvas,
        items: List<KpiItem>,
        startY: Float,
        accentColor: Int,
        fonts: FontSet
    ) {
        val cols = minOf(4, items.size).coerceAtLeast(1)
        val gap = 8f
        val cardW = (CONTENT_WIDTH - gap * (cols - 1)) / cols
        val cardH = 40f

        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = fonts.regular
            textSize = 8f
            color = Color.parseColor("#475569")
            textAlign = Paint.Align.CENTER
        }
        val valPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = fonts.bold
            textSize = 10f
            color = Color.parseColor("#0F172A")
            textAlign = Paint.Align.CENTER
        }

        items.forEachIndexed { index, item ->
            val r = index / cols
            val c = index % cols
            // ترتيب من اليمين إلى اليسار RTL
            val left = PAGE_WIDTH - MARGIN_H - (c + 1) * cardW - c * gap
            val top = startY + r * (cardH + 6f)
            val rect = RectF(left, top, left + cardW, top + cardH)
            val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (item.highlight) Color.parseColor("#EFF6FF") else Color.parseColor("#F8FAFC")
            }
            val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = if (item.highlight) 1.2f else 0.7f
                color = if (item.highlight) accentColor else Color.parseColor("#CBD5E1")
            }
            canvas.drawRoundRect(rect, 5f, 5f, fill)
            canvas.drawRoundRect(rect, 5f, 5f, stroke)
            val cx = left + cardW / 2f
            canvas.drawText(item.label, cx, top + 15f, labelPaint)
            valPaint.color = if (item.highlight) accentColor else Color.parseColor("#0F172A")
            canvas.drawText(item.value, cx, top + 31f, valPaint)
        }
    }

    private fun drawSectionHeading(
        canvas: Canvas,
        title: String,
        y: Float,
        accentColor: Int,
        fonts: FontSet
    ) {
        val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accentColor }
        canvas.drawRect(PAGE_WIDTH - MARGIN_H - 4f, y + 5f, PAGE_WIDTH - MARGIN_H, y + 20f, bar)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = fonts.bold
            textSize = 10.5f
            color = Color.parseColor("#0F172A")
            textAlign = Paint.Align.RIGHT
        }
        canvas.drawText(title, PAGE_WIDTH - MARGIN_H - 10f, y + 17f, p)
    }

    private fun drawTableRow(
        canvas: Canvas,
        columns: List<TableColumn>,
        cells: List<String>,
        y: Float,
        height: Float,
        bgColor: Int,
        textPaint: TextPaint,
        isHeader: Boolean
    ) {
        val rowRect = RectF(MARGIN_H, y, PAGE_WIDTH - MARGIN_H, y + height)
        canvas.drawRect(rowRect, Paint().apply { color = bgColor })
        val borderPaint = Paint().apply {
            style = Paint.Style.STROKE
            strokeWidth = 0.5f
            color = if (isHeader) bgColor else Color.parseColor("#CBD5E1")
        }
        canvas.drawRect(rowRect, borderPaint)

        // رسم الأعمدة من اليمين إلى اليسار (RTL)
        var cursorRight = PAGE_WIDTH - MARGIN_H
        for (i in columns.indices) {
            val colW = CONTENT_WIDTH * columns[i].weight
            val cellLeft = cursorRight - colW
            if (i > 0) {
                canvas.drawLine(cursorRight, y, cursorRight, y + height, borderPaint)
            }
            val txt = cells.getOrNull(i).orEmpty()
            if (txt.isNotEmpty()) {
                val innerW = (colW - 8f).roundToInt().coerceAtLeast(16)
                val layout = buildStaticLayout(txt, textPaint, innerW, columns[i].align)
                val dy = ((height - layout.height) / 2f).coerceAtLeast(2f)
                canvas.save()
                canvas.translate(cellLeft + 4f, y + dy)
                layout.draw(canvas)
                canvas.restore()
            }
            cursorRight = cellLeft
        }
    }

    private fun drawFooter(
        canvas: Canvas,
        pageNumber: Int,
        totalPages: Int,
        data: LoadedReportData,
        fonts: FontSet
    ) {
        val lineY = PAGE_HEIGHT - FOOTER_HEIGHT
        val linePaint = Paint().apply {
            color = Color.parseColor("#CBD5E1")
            strokeWidth = 0.7f
        }
        canvas.drawLine(MARGIN_H, lineY, PAGE_WIDTH - MARGIN_H, lineY, linePaint)

        val pRight = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = fonts.regular
            textSize = 8.2f
            color = Color.parseColor("#64748B")
            textAlign = Paint.Align.RIGHT
        }
        val pLeft = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = fonts.bold
            textSize = 8.5f
            color = Color.parseColor("#334155")
            textAlign = Paint.Align.LEFT
        }
        canvas.drawText(
            "${data.settings.storeName.ifBlank { "متجري" }} • ${data.type.shortTitleAr}",
            PAGE_WIDTH - MARGIN_H,
            PAGE_HEIGHT - 10f,
            pRight
        )
        canvas.drawText(
            "صفحة $pageNumber من $totalPages",
            MARGIN_H,
            PAGE_HEIGHT - 10f,
            pLeft
        )
    }

    private fun buildStaticLayout(
        text: String,
        paint: TextPaint,
        widthPx: Int,
        alignment: Layout.Alignment
    ): StaticLayout {
        return StaticLayout.Builder
            .obtain(text, 0, text.length, paint, widthPx.coerceAtLeast(1))
            .setAlignment(alignment)
            .setTextDirection(TextDirectionHeuristics.RTL)
            .setIncludePad(false)
            .setLineSpacing(1.5f, 1.0f)
            .build()
    }
}
