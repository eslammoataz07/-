package com.example.util.reports

import com.example.data.local.AppDatabase
import com.example.data.model.AccountType
import com.example.data.model.ItemType
import com.example.data.model.ReturnType
import com.example.data.model.SaleStatus
import com.example.data.model.TransactionType
import com.example.domain.model.DateRangeHelper
import com.example.util.InvoiceNumbering
import com.example.util.excel.ExcelDateValue
import com.example.util.excel.StreamingSheetSpec
import com.example.util.excel.StreamingXlsxWorkbook
import com.example.util.round2
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/**
 * مُصدّر تقارير Excel (.xlsx) متدفق بذاكرة ثابتة O(1):
 * - يكتب ورقة «الملخص» مع بيانات المتجر والفترة والمؤشرات الرئيسية، ثم أوراق التفصيل/التوزيع.
 * - يدعم تقسيم الجداول الضخمة تلقائياً إلى عدة أوراق (`maxRowsPerExcelSheet` افتراضياً 50,000 صف)
 *   مع قراءة keyset متدفقة من SQLite (1000 صف لكل دفعة) لتصدير 100,000+ فاتورة دون OOM.
 * - أرقام وعملات حقيقية (`#,##0.00`) وتواريخ Excel حقيقية بتوقيت القاهرة (`Africa/Cairo`)،
 *   واتجاه عربي RTL وتثبيت صف العناوين وصفوف إجماليات بارزة.
 */
object ReportExcelExporter {

    private fun checkCancelled(isCancelled: AtomicBoolean?) {
        if (isCancelled?.get() == true) {
            throw CancellationException("تم إلغاء التصدير بواسطة المستخدم")
        }
    }

    suspend fun export(
        db: AppDatabase,
        data: LoadedReportData,
        outputFile: File,
        maxRowsPerSheet: Int = ReportExportRequest.DEFAULT_MAX_ROWS_PER_EXCEL_SHEET,
        isCancelled: AtomicBoolean? = null,
        onProgress: ((ReportExportProgress) -> Unit)? = null
    ): Pair<Int, Int> {
        com.example.util.StorageSpaceHelper.ensureSufficientStorage(
            targetPath = outputFile,
            actionLabelAr = "تصدير التقرير Excel"
        )
        val safeMaxPerSheet = maxRowsPerSheet.coerceAtLeast(100)
        return try {
            when (data.type) {
                ReportExportType.COMPREHENSIVE_PNL -> exportComprehensivePnl(data, outputFile, isCancelled, onProgress)
                ReportExportType.SALES_DETAILED -> exportSalesDetailed(db, data, outputFile, safeMaxPerSheet, isCancelled, onProgress)
                ReportExportType.PURCHASES -> exportPurchases(data, outputFile, isCancelled, onProgress)
                ReportExportType.EXPENSES_AND_INCOMES -> exportExpensesAndIncomes(data, outputFile, isCancelled, onProgress)
                ReportExportType.RETURNS -> exportReturns(data, outputFile, isCancelled, onProgress)
                ReportExportType.INVENTORY_AND_LOW_STOCK -> exportInventory(data, outputFile, isCancelled, onProgress)
                ReportExportType.PARTIES_BALANCES_AND_AGING -> exportPartiesAndAging(data, outputFile, isCancelled, onProgress)
                ReportExportType.ACCOUNTS_AND_CASH_RECONCILIATION -> exportAccountsAndCash(data, outputFile, isCancelled, onProgress)
                ReportExportType.DAMAGED_AND_WRITEOFF -> exportDamagedAndWriteOff(data, outputFile, isCancelled, onProgress)
            }
        } catch (ce: CancellationException) {
            runCatching { if (outputFile.exists()) outputFile.delete() }
            throw ce
        } catch (t: Throwable) {
            runCatching { if (outputFile.exists()) outputFile.delete() }
            throw com.example.util.StorageSpaceHelper.toStorageIOException(t, "تعذر إنشاء ملف التقرير Excel")
        }
    }

    private fun writeMetadataRows(
        sheet: StreamingXlsxWorkbook.SheetRowWriter,
        data: LoadedReportData
    ) {
        sheet.writeSectionRow("بيانات التقرير", 3)
        sheet.writeRow(listOf("اسم المتجر", data.settings.storeName.ifBlank { "متجري" }, ""), useZebra = false)
        sheet.writeRow(listOf("عنوان التقرير", data.type.titleAr, ""), useZebra = false)
        sheet.writeRow(listOf("الفترة", data.periodDisplayRange, ""), useZebra = false)
        sheet.writeRow(listOf("تاريخ التوليد (القاهرة)", ExcelDateValue(data.generatedAtMillis, DateRangeHelper.CAIRO_TZ), ""), useZebra = false)
        sheet.writeRow(listOf("أُعد بواسطة", data.exportedByName, ""), useZebra = false)
        sheet.writeRow(listOf("العملة", data.currency, ""), useZebra = false)
    }

    // 1. تقرير الأرباح والخسائر والملخص الشامل
    private suspend fun exportComprehensivePnl(
        data: LoadedReportData,
        outputFile: File,
        isCancelled: AtomicBoolean?,
        onProgress: ((ReportExportProgress) -> Unit)?
    ): Pair<Int, Int> {
        val report = data.unifiedReport!!
        val showProfit = data.allowProfitAndCost
        val specs = listOf(
            StreamingSheetSpec(
                name = "الملخص والأرباح",
                headers = listOf("البند", "القيمة", "ملاحظات"),
                colWidths = listOf(34.0, 22.0, 32.0),
                currencyColumnIndices = setOf(1)
            ),
            StreamingSheetSpec(
                name = "طرق الدفع",
                headers = listOf("طريقة الدفع", "عدد الفواتير", "إجمالي المبلغ (${data.currency})"),
                colWidths = listOf(26.0, 16.0, 22.0),
                currencyColumnIndices = setOf(2)
            ),
            StreamingSheetSpec(
                name = "المصروفات حسب البند",
                headers = listOf("بند المصروف", "الإجمالي (${data.currency})"),
                colWidths = listOf(30.0, 22.0),
                currencyColumnIndices = setOf(1)
            )
        )
        var totalRows = 0
        StreamingXlsxWorkbook.open(outputFile, specs, useSharedStrings = false).use { wb ->
            checkCancelled(isCancelled)
            coroutineContext.ensureActive()
            onProgress?.invoke(ReportExportProgress(35, "جاري كتابة ورقة الملخص المالي..."))

            wb.beginSheet(0).use { s ->
                writeMetadataRows(s, data)
                s.writeSectionRow("ملخص الإيرادات والمبيعات", 3)
                s.writeRow(listOf("عدد الفواتير النشطة", report.invoiceCount, "فواتير غير ملغاة"))
                s.writeRow(listOf("إجمالي المبيعات (قبل الضريبة)", report.grossSales, data.currency))
                s.writeRow(listOf("عدد المرتجعات", report.returnCount, "مرتجعات الفترة"))
                s.writeRow(listOf("صافي المرتجعات (قبل الضريبة)", report.returnsTotal, data.currency))
                s.writeRow(listOf("صافي الإيرادات التجارية", report.netSales, data.currency))
                s.writeRow(listOf("صافي التزام الضريبة", report.taxCollected, data.currency))
                s.writeRow(listOf("تحصيل مبيعات نقدي/فوري", report.cashSales, data.currency))
                s.writeRow(listOf("مبيعات آجلة (ذمم)", report.creditSales, data.currency))

                s.writeSectionRow("التشغيل والنتائج", 3)
                s.writeRow(listOf("المصروفات التشغيلية", report.expensesTotal, data.currency))
                s.writeRow(listOf("الإيرادات الأخرى", report.otherIncomeTotal, data.currency))

                if (showProfit) {
                    s.writeRow(listOf("صافي تكلفة البضاعة المباعة (COGS)", report.totalCost, data.currency))
                    s.writeRow(listOf("مجمل الربح", report.grossProfit, data.currency))
                    if (report.damagedWriteOffLoss > 0.0) {
                        s.writeRow(listOf("خسائر الهالك (بدون أثر نقدي)", report.damagedWriteOffLoss, data.currency))
                    }
                    val marginPct = if (report.netSales > 0.001) round2((report.netProfit / report.netSales) * 100.0) else 0.0
                    s.writeRow(listOf("هامش صافي الربح (%)", marginPct, "%"))
                    s.writeTotalRow(listOf("صافي الربح النهائي", report.netProfit, data.currency))
                } else {
                    s.writeRow(listOf("تنبيه الصلاحية", "أرقام التكلفة والربح مخفية حسب صلاحيات المستخدم", ""))
                }
                totalRows += s.rowsWritten()
            }

            checkCancelled(isCancelled)
            onProgress?.invoke(ReportExportProgress(70, "جاري كتابة توزيع طرق الدفع والمصروفات..."))

            wb.beginSheet(1).use { s ->
                var sumAmt = 0.0
                var sumCnt = 0
                for (row in data.paymentMethodBreakdown) {
                    s.writeRow(listOf(row.method, row.count, round2(row.totalAmount)))
                    sumAmt += row.totalAmount
                    sumCnt += row.count
                }
                s.writeTotalRow(listOf("الإجمالي", sumCnt, round2(sumAmt)))
                totalRows += s.rowsWritten()
            }

            wb.beginSheet(2).use { s ->
                var sumExp = 0.0
                for (row in data.expensesByCategory) {
                    s.writeRow(listOf(row.category, round2(row.total)))
                    sumExp += row.total
                }
                s.writeTotalRow(listOf("إجمالي المصروفات", round2(sumExp)))
                totalRows += s.rowsWritten()
            }
        }
        onProgress?.invoke(ReportExportProgress(100, "اكتمل إنشاء ملف Excel", totalRows, totalRows))
        return totalRows to specs.size
    }

    // 2. تقرير المبيعات المفصّل (مع Keyset Streaming وتقسيم أوراق عند 50,000 صف)
    private suspend fun exportSalesDetailed(
        db: AppDatabase,
        data: LoadedReportData,
        outputFile: File,
        maxRowsPerSheet: Int,
        isCancelled: AtomicBoolean?,
        onProgress: ((ReportExportProgress) -> Unit)?
    ): Pair<Int, Int> {
        val report = data.unifiedReport!!
        val showProfit = data.allowProfitAndCost
        val detailSheetCount = maxOf(1, (data.activeSalesCount + maxRowsPerSheet - 1) / maxRowsPerSheet)

        val productHeaders = if (showProfit) {
            listOf("الصنف", "النوع", "الكمية", "عدد الفواتير", "الإيراد (${data.currency})", "التكلفة (${data.currency})", "الربح (${data.currency})")
        } else {
            listOf("الصنف", "النوع", "الكمية", "عدد الفواتير", "الإيراد (${data.currency})")
        }
        val productWidths = if (showProfit) listOf(28.0, 14.0, 14.0, 14.0, 18.0, 18.0, 18.0) else listOf(28.0, 14.0, 14.0, 14.0, 18.0)
        val productCurrencyCols = if (showProfit) setOf(4, 5, 6) else setOf(4)

        val categoryHeaders = if (showProfit) {
            listOf("التصنيف", "الكمية", "الإيراد (${data.currency})", "التكلفة (${data.currency})", "الربح (${data.currency})")
        } else {
            listOf("التصنيف", "الكمية", "الإيراد (${data.currency})")
        }
        val categoryWidths = if (showProfit) listOf(26.0, 14.0, 18.0, 18.0, 18.0) else listOf(26.0, 14.0, 18.0)
        val categoryCurrencyCols = if (showProfit) setOf(2, 3, 4) else setOf(2)

        val specs = mutableListOf(
            StreamingSheetSpec(
                name = "الملخص",
                headers = listOf("البند", "القيمة", "ملاحظات"),
                colWidths = listOf(34.0, 22.0, 30.0),
                currencyColumnIndices = setOf(1)
            ),
            StreamingSheetSpec(
                name = "المبيعات اليومية",
                headers = listOf("التاريخ (القاهرة)", "عدد الفواتير", "المبيعات قبل الضريبة (${data.currency})", "إجمالي المبيعات (${data.currency})"),
                colWidths = listOf(20.0, 16.0, 24.0, 22.0),
                currencyColumnIndices = setOf(2, 3)
            ),
            StreamingSheetSpec(
                name = "حسب طريقة الدفع",
                headers = listOf("طريقة الدفع", "عدد الفواتير", "الإجمالي (${data.currency})"),
                colWidths = listOf(24.0, 16.0, 20.0),
                currencyColumnIndices = setOf(2)
            ),
            StreamingSheetSpec(
                name = "حسب الصنف",
                headers = productHeaders,
                colWidths = productWidths,
                currencyColumnIndices = productCurrencyCols
            ),
            StreamingSheetSpec(
                name = "حسب التصنيف",
                headers = categoryHeaders,
                colWidths = categoryWidths,
                currencyColumnIndices = categoryCurrencyCols
            ),
            StreamingSheetSpec(
                name = "حسب العميل",
                headers = listOf("العميل", "عدد الفواتير", "الإجمالي (${data.currency})", "المدفوع (${data.currency})", "المتبقي (${data.currency})", "الخصم (${data.currency})"),
                colWidths = listOf(26.0, 14.0, 18.0, 18.0, 18.0, 16.0),
                currencyColumnIndices = setOf(2, 3, 4, 5)
            ),
            StreamingSheetSpec(
                name = "حسب الكاشير",
                headers = listOf("الكاشير", "عدد الفواتير", "الإجمالي (${data.currency})", "المدفوع (${data.currency})", "المتبقي (${data.currency})", "الخصم (${data.currency})"),
                colWidths = listOf(24.0, 14.0, 18.0, 18.0, 18.0, 16.0),
                currencyColumnIndices = setOf(2, 3, 4, 5)
            )
        )

        val invoiceHeaders = listOf(
            "رقم الفاتورة",
            "التاريخ (القاهرة)",
            "العميل",
            "الكاشير",
            "طريقة الدفع",
            "الحالة",
            "المجموع الفرعي",
            "الخصم",
            "الضريبة",
            "الصافي (${data.currency})",
            "المدفوع",
            "المتبقي",
            "المرتجع"
        )
        val invoiceWidths = listOf(16.0, 20.0, 22.0, 18.0, 18.0, 14.0, 16.0, 14.0, 14.0, 18.0, 16.0, 16.0, 16.0)
        val invoiceCurrencyCols = setOf(6, 7, 8, 9, 10, 11, 12)
        val detailStartIndex = specs.size
        for (part in 0 until detailSheetCount) {
            val name = if (detailSheetCount == 1) "تفاصيل الفواتير" else "الفواتير (${part + 1})"
            specs.add(
                StreamingSheetSpec(
                    name = name,
                    headers = invoiceHeaders,
                    colWidths = invoiceWidths,
                    textColumnIndices = setOf(0),
                    currencyColumnIndices = invoiceCurrencyCols,
                    dateColumnIndices = setOf(1)
                )
            )
        }

        var totalRows = 0
        StreamingXlsxWorkbook.open(outputFile, specs, useSharedStrings = false).use { wb ->
            checkCancelled(isCancelled)
            onProgress?.invoke(ReportExportProgress(15, "جاري كتابة الملخص والتوزيعات..."))

            // Sheet 0: Summary
            wb.beginSheet(0).use { s ->
                writeMetadataRows(s, data)
                s.writeSectionRow("مؤشرات المبيعات", 3)
                s.writeRow(listOf("عدد الفواتير النشطة", report.invoiceCount, ""))
                s.writeRow(listOf("إجمالي المبيعات قبل الضريبة", report.grossSales, data.currency))
                s.writeRow(listOf("صافي المرتجعات", report.returnsTotal, data.currency))
                s.writeRow(listOf("صافي الإيرادات", report.netSales, data.currency))
                s.writeRow(listOf("الضريبة المحصلة (صافي)", report.taxCollected, data.currency))
                s.writeRow(listOf("التحصيل الفوري/النقدي", report.cashSales, data.currency))
                s.writeRow(listOf("المبيعات الآجلة", report.creditSales, data.currency))
                if (showProfit) {
                    s.writeRow(listOf("صافي تكلفة المبيعات (COGS)", report.totalCost, data.currency))
                    s.writeTotalRow(listOf("مجمل الربح", report.grossProfit, data.currency))
                }
                totalRows += s.rowsWritten()
            }

            // Sheet 1: Daily Sales
            wb.beginSheet(1).use { s ->
                var cnt = 0
                var gross = 0.0
                var fin = 0.0
                for (r in data.dailySales) {
                    s.writeRow(listOf(r.dateLabel, r.invoiceCount, r.grossSales, r.finalSales))
                    cnt += r.invoiceCount
                    gross += r.grossSales
                    fin += r.finalSales
                }
                s.writeTotalRow(listOf("الإجمالي", cnt, round2(gross), round2(fin)))
                totalRows += s.rowsWritten()
            }

            // Sheet 2: Payment Methods
            wb.beginSheet(2).use { s ->
                var cnt = 0
                var tot = 0.0
                for (r in data.paymentMethodBreakdown) {
                    s.writeRow(listOf(r.method, r.count, round2(r.totalAmount)))
                    cnt += r.count
                    tot += r.totalAmount
                }
                s.writeTotalRow(listOf("الإجمالي", cnt, round2(tot)))
                totalRows += s.rowsWritten()
            }

            // Sheet 3: Products
            wb.beginSheet(3).use { s ->
                var qtySum = 0.0
                var revSum = 0.0
                var costSum = 0.0
                for (r in data.productSales) {
                    val typeLabel = ItemType.fromString(r.itemType).getArabicName()
                    val rev = round2(r.totalRevenue)
                    val cost = round2(r.totalCost)
                    val prof = round2(rev - cost)
                    if (showProfit) {
                        s.writeRow(listOf(r.productName, typeLabel, round2(r.quantity), r.salesCount, rev, cost, prof))
                    } else {
                        s.writeRow(listOf(r.productName, typeLabel, round2(r.quantity), r.salesCount, rev))
                    }
                    qtySum += r.quantity
                    revSum += rev
                    costSum += cost
                }
                if (showProfit) {
                    s.writeTotalRow(listOf("الإجمالي", "", round2(qtySum), "", round2(revSum), round2(costSum), round2(revSum - costSum)))
                } else {
                    s.writeTotalRow(listOf("الإجمالي", "", round2(qtySum), "", round2(revSum)))
                }
                totalRows += s.rowsWritten()
            }

            // Sheet 4: Categories
            wb.beginSheet(4).use { s ->
                var qtySum = 0.0
                var revSum = 0.0
                var costSum = 0.0
                for (r in data.categorySales) {
                    val rev = round2(r.totalRevenue)
                    val cost = round2(r.totalCost)
                    if (showProfit) {
                        s.writeRow(listOf(r.categoryName, round2(r.totalQuantity), rev, cost, round2(rev - cost)))
                    } else {
                        s.writeRow(listOf(r.categoryName, round2(r.totalQuantity), rev))
                    }
                    qtySum += r.totalQuantity
                    revSum += rev
                    costSum += cost
                }
                if (showProfit) {
                    s.writeTotalRow(listOf("الإجمالي", round2(qtySum), round2(revSum), round2(costSum), round2(revSum - costSum)))
                } else {
                    s.writeTotalRow(listOf("الإجمالي", round2(qtySum), round2(revSum)))
                }
                totalRows += s.rowsWritten()
            }

            // Sheet 5: Customers
            wb.beginSheet(5).use { s ->
                writeGroupSummarySheet(s, data.customerSales)
                totalRows += s.rowsWritten()
            }

            // Sheet 6: Cashiers
            wb.beginSheet(6).use { s ->
                writeGroupSummarySheet(s, data.cashierSales)
                totalRows += s.rowsWritten()
            }

            // Sheets 7..N: Keyset-Streamed Invoices (constant O(1) RAM!)
            var lastCreatedAt = Long.MIN_VALUE
            var lastId = ""
            var exportedInvoices = 0
            var currentSheetOffset = 0
            var rowsInCurrentSheet = 0
            var activeSheet: StreamingXlsxWorkbook.SheetRowWriter? = wb.beginSheet(detailStartIndex)

            var sheetSubtotal = 0.0
            var sheetDiscount = 0.0
            var sheetTax = 0.0
            var sheetFinal = 0.0
            var sheetPaid = 0.0
            var sheetRem = 0.0
            var sheetRet = 0.0

            fun finishCurrentInvoiceSheet() {
                activeSheet?.let { s ->
                    s.writeTotalRow(
                        listOf(
                            "إجمالي الورقة",
                            "",
                            "$rowsInCurrentSheet فاتورة",
                            "",
                            "",
                            "",
                            round2(sheetSubtotal),
                            round2(sheetDiscount),
                            round2(sheetTax),
                            round2(sheetFinal),
                            round2(sheetPaid),
                            round2(sheetRem),
                            round2(sheetRet)
                        )
                    )
                    totalRows += s.rowsWritten()
                    s.close()
                }
                activeSheet = null
                rowsInCurrentSheet = 0
                sheetSubtotal = 0.0
                sheetDiscount = 0.0
                sheetTax = 0.0
                sheetFinal = 0.0
                sheetPaid = 0.0
                sheetRem = 0.0
                sheetRet = 0.0
            }

            try {
                while (true) {
                    checkCancelled(isCancelled)
                    coroutineContext.ensureActive()
                    val page = db.saleDao().getActiveSalesBetweenKeysetPage(
                        startTime = data.bounds.startMillis,
                        endTime = data.bounds.endMillis,
                        lastCreatedAt = lastCreatedAt,
                        lastId = lastId,
                        limit = ReportDataLoader.DB_KEYSET_PAGE_SIZE
                    )
                    if (page.isEmpty()) break

                    for (sale in page) {
                        if (rowsInCurrentSheet >= maxRowsPerSheet) {
                            finishCurrentInvoiceSheet()
                            currentSheetOffset++
                            if (detailStartIndex + currentSheetOffset >= specs.size) break
                            activeSheet = wb.beginSheet(detailStartIndex + currentSheetOffset)
                        }
                        activeSheet?.writeRow(
                            listOf(
                                InvoiceNumbering.format(sale.invoiceNumber),
                                ExcelDateValue(sale.createdAt, DateRangeHelper.CAIRO_TZ),
                                sale.customerName,
                                sale.userName,
                                sale.paymentMethod,
                                statusLabelAr(sale.status),
                                round2(sale.totalAmount),
                                round2(sale.discountAmount),
                                round2(sale.taxAmount),
                                round2(sale.finalAmount),
                                round2(sale.paidAmount),
                                round2(sale.remainingAmount),
                                round2(sale.returnedAmount)
                            )
                        )
                        rowsInCurrentSheet++
                        exportedInvoices++
                        sheetSubtotal += sale.totalAmount
                        sheetDiscount += sale.discountAmount
                        sheetTax += sale.taxAmount
                        sheetFinal += sale.finalAmount
                        sheetPaid += sale.paidAmount
                        sheetRem += sale.remainingAmount
                        sheetRet += sale.returnedAmount
                    }

                    val last = page.last()
                    lastCreatedAt = last.createdAt
                    lastId = last.id

                    val pct = if (data.activeSalesCount > 0) {
                        (25 + (exportedInvoices.toDouble() / data.activeSalesCount * 72.0)).toInt().coerceIn(25, 98)
                    } else 95
                    onProgress?.invoke(
                        ReportExportProgress(
                            percent = pct,
                            message = "جاري تصدير الفواتير ($exportedInvoices / ${data.activeSalesCount})...",
                            processedRows = exportedInvoices,
                            totalRows = data.activeSalesCount
                        )
                    )
                    if (page.size < ReportDataLoader.DB_KEYSET_PAGE_SIZE) break
                }
                finishCurrentInvoiceSheet()
                // إذا كانت هناك أوراق محجوزة إضافية فارغة أكتبها بشكل سليم
                while (detailStartIndex + currentSheetOffset + 1 < specs.size) {
                    currentSheetOffset++
                    wb.beginSheet(detailStartIndex + currentSheetOffset).use { s ->
                        totalRows += s.rowsWritten()
                    }
                }
            } finally {
                activeSheet?.close()
            }
        }
        onProgress?.invoke(ReportExportProgress(100, "اكتمل تصدير تقرير المبيعات", totalRows, totalRows))
        return totalRows to specs.size
    }

    private fun writeGroupSummarySheet(
        s: StreamingXlsxWorkbook.SheetRowWriter,
        rows: List<com.example.data.local.dao.SalesGroupSummaryRow>
    ) {
        var cnt = 0
        var tot = 0.0
        var paid = 0.0
        var rem = 0.0
        var disc = 0.0
        for (r in rows) {
            s.writeRow(listOf(r.groupName, r.invoiceCount, round2(r.totalAmount), round2(r.paidAmount), round2(r.remainingAmount), round2(r.discountAmount)))
            cnt += r.invoiceCount
            tot += r.totalAmount
            paid += r.paidAmount
            rem += r.remainingAmount
            disc += r.discountAmount
        }
        s.writeTotalRow(listOf("الإجمالي", cnt, round2(tot), round2(paid), round2(rem), round2(disc)))
    }

    // 3. تقرير المشتريات
    private suspend fun exportPurchases(
        data: LoadedReportData,
        outputFile: File,
        isCancelled: AtomicBoolean?,
        onProgress: ((ReportExportProgress) -> Unit)?
    ): Pair<Int, Int> {
        val activePurchases = data.purchases.filter { it.status != "VOIDED" }
        val specs = listOf(
            StreamingSheetSpec(
                name = "الملخص",
                headers = listOf("البند", "القيمة", "ملاحظات"),
                colWidths = listOf(32.0, 22.0, 28.0),
                currencyColumnIndices = setOf(1)
            ),
            StreamingSheetSpec(
                name = "تفاصيل المشتريات",
                headers = listOf("رقم الفاتورة", "التاريخ (القاهرة)", "المورد", "طريقة الدفع", "الحالة", "الفرعي", "الخصم", "الضريبة", "الشحن", "الإجمالي (${data.currency})", "المدفوع", "المتبقي"),
                colWidths = listOf(16.0, 20.0, 22.0, 16.0, 14.0, 16.0, 14.0, 14.0, 14.0, 18.0, 16.0, 16.0),
                textColumnIndices = setOf(0),
                currencyColumnIndices = setOf(5, 6, 7, 8, 9, 10, 11),
                dateColumnIndices = setOf(1)
            )
        )
        var totalRows = 0
        StreamingXlsxWorkbook.open(outputFile, specs, useSharedStrings = false).use { wb ->
            checkCancelled(isCancelled)
            coroutineContext.ensureActive()
            onProgress?.invoke(ReportExportProgress(40, "جاري كتابة تقرير المشتريات..."))

            val sumFinal = round2(activePurchases.sumOf { it.finalAmount })
            val sumPaid = round2(activePurchases.sumOf { it.paidAmount })
            val sumRem = round2(activePurchases.sumOf { it.remainingAmount })

            wb.beginSheet(0).use { s ->
                writeMetadataRows(s, data)
                s.writeSectionRow("ملخص المشتريات", 3)
                s.writeRow(listOf("عدد فواتير المشتريات", activePurchases.size, ""))
                s.writeRow(listOf("إجمالي المشتريات", sumFinal, data.currency))
                s.writeRow(listOf("إجمالي المدفوع للموردين", sumPaid, data.currency))
                s.writeTotalRow(listOf("إجمالي المتبقي للموردين", sumRem, data.currency))
                totalRows += s.rowsWritten()
            }

            wb.beginSheet(1).use { s ->
                var sSub = 0.0; var sDisc = 0.0; var sTax = 0.0; var sShip = 0.0
                var sFin = 0.0; var sPaid = 0.0; var sRem = 0.0
                for (p in activePurchases) {
                    checkCancelled(isCancelled)
                    s.writeRow(
                        listOf(
                            InvoiceNumbering.format(p.invoiceNumber),
                            ExcelDateValue(p.createdAt, DateRangeHelper.CAIRO_TZ),
                            p.supplierName,
                            p.paymentMethod,
                            if (p.status == "VOIDED") "ملغاة" else "مكتملة",
                            round2(p.totalAmount),
                            round2(p.discountAmount),
                            round2(p.taxAmount),
                            round2(p.shippingCost),
                            round2(p.finalAmount),
                            round2(p.paidAmount),
                            round2(p.remainingAmount)
                        )
                    )
                    sSub += p.totalAmount; sDisc += p.discountAmount; sTax += p.taxAmount; sShip += p.shippingCost
                    sFin += p.finalAmount; sPaid += p.paidAmount; sRem += p.remainingAmount
                }
                s.writeTotalRow(
                    listOf("الإجمالي", "", "${activePurchases.size} فاتورة", "", "", round2(sSub), round2(sDisc), round2(sTax), round2(sShip), round2(sFin), round2(sPaid), round2(sRem))
                )
                totalRows += s.rowsWritten()
            }
        }
        onProgress?.invoke(ReportExportProgress(100, "اكتمل تصدير المشتريات", totalRows, totalRows))
        return totalRows to specs.size
    }

    // 4. تقرير المصروفات والإيرادات الأخرى
    private suspend fun exportExpensesAndIncomes(
        data: LoadedReportData,
        outputFile: File,
        isCancelled: AtomicBoolean?,
        onProgress: ((ReportExportProgress) -> Unit)?
    ): Pair<Int, Int> {
        val specs = listOf(
            StreamingSheetSpec(
                name = "الملخص",
                headers = listOf("البند", "القيمة", "ملاحظات"),
                colWidths = listOf(32.0, 22.0, 28.0),
                currencyColumnIndices = setOf(1)
            ),
            StreamingSheetSpec(
                name = "المصروفات حسب البند",
                headers = listOf("البند", "الإجمالي (${data.currency})"),
                colWidths = listOf(30.0, 22.0),
                currencyColumnIndices = setOf(1)
            ),
            StreamingSheetSpec(
                name = "تفاصيل المصروفات",
                headers = listOf("التاريخ (القاهرة)", "البند", "المبلغ (${data.currency})", "الحساب", "ملاحظات"),
                colWidths = listOf(20.0, 22.0, 18.0, 20.0, 32.0),
                currencyColumnIndices = setOf(2),
                dateColumnIndices = setOf(0)
            ),
            StreamingSheetSpec(
                name = "تفاصيل الإيرادات الأخرى",
                headers = listOf("التاريخ (القاهرة)", "المصدر", "المبلغ (${data.currency})", "الحساب", "ملاحظات"),
                colWidths = listOf(20.0, 22.0, 18.0, 20.0, 32.0),
                currencyColumnIndices = setOf(2),
                dateColumnIndices = setOf(0)
            )
        )
        var totalRows = 0
        StreamingXlsxWorkbook.open(outputFile, specs, useSharedStrings = false).use { wb ->
            checkCancelled(isCancelled)
            val totalExp = round2(data.expenses.sumOf { it.amount })
            val totalInc = round2(data.incomes.sumOf { it.amount })

            wb.beginSheet(0).use { s ->
                writeMetadataRows(s, data)
                s.writeSectionRow("ملخص المصروفات والإيرادات", 3)
                s.writeRow(listOf("عدد المصروفات", data.expenses.size, ""))
                s.writeRow(listOf("إجمالي المصروفات", totalExp, data.currency))
                s.writeRow(listOf("عدد الإيرادات الأخرى", data.incomes.size, ""))
                s.writeRow(listOf("إجمالي الإيرادات الأخرى", totalInc, data.currency))
                s.writeTotalRow(listOf("الصافي (الإيرادات − المصروفات)", round2(totalInc - totalExp), data.currency))
                totalRows += s.rowsWritten()
            }

            wb.beginSheet(1).use { s ->
                for (c in data.expensesByCategory) {
                    s.writeRow(listOf(c.category, round2(c.total)))
                }
                s.writeTotalRow(listOf("إجمالي المصروفات", totalExp))
                totalRows += s.rowsWritten()
            }

            wb.beginSheet(2).use { s ->
                for (e in data.expenses) {
                    checkCancelled(isCancelled)
                    s.writeRow(listOf(ExcelDateValue(e.date, DateRangeHelper.CAIRO_TZ), e.category.ifBlank { "مصروفات عامة" }, round2(e.amount), e.accountName, e.notes))
                }
                s.writeTotalRow(listOf("الإجمالي", "${data.expenses.size} مصروف", totalExp, "", ""))
                totalRows += s.rowsWritten()
            }

            wb.beginSheet(3).use { s ->
                for (i in data.incomes) {
                    checkCancelled(isCancelled)
                    s.writeRow(listOf(ExcelDateValue(i.date, DateRangeHelper.CAIRO_TZ), i.source, round2(i.amount), i.accountName, i.notes))
                }
                s.writeTotalRow(listOf("الإجمالي", "${data.incomes.size} إيراد", totalInc, "", ""))
                totalRows += s.rowsWritten()
            }
        }
        onProgress?.invoke(ReportExportProgress(100, "اكتمل تصدير المصروفات والإيرادات", totalRows, totalRows))
        return totalRows to specs.size
    }

    // 5. تقرير المرتجعات
    private suspend fun exportReturns(
        data: LoadedReportData,
        outputFile: File,
        isCancelled: AtomicBoolean?,
        onProgress: ((ReportExportProgress) -> Unit)?
    ): Pair<Int, Int> {
        val specs = listOf(
            StreamingSheetSpec(
                name = "الملخص",
                headers = listOf("البند", "القيمة", "ملاحظات"),
                colWidths = listOf(32.0, 22.0, 28.0),
                currencyColumnIndices = setOf(1)
            ),
            StreamingSheetSpec(
                name = "تفاصيل المرتجعات",
                headers = listOf("رقم المرتجع", "التاريخ (القاهرة)", "النوع", "رقم الفاتورة الأصلية", "الطرف", "الإجمالي (${data.currency})", "رد نقدي", "خصم دين", "رصيد دائن", "طريقة الرد", "السبب", "المستخدم"),
                colWidths = listOf(16.0, 20.0, 16.0, 18.0, 22.0, 16.0, 14.0, 14.0, 14.0, 16.0, 26.0, 18.0),
                textColumnIndices = setOf(0, 3),
                currencyColumnIndices = setOf(5, 6, 7, 8),
                dateColumnIndices = setOf(1)
            )
        )
        var totalRows = 0
        StreamingXlsxWorkbook.open(outputFile, specs, useSharedStrings = false).use { wb ->
            checkCancelled(isCancelled)
            val saleReturns = data.returns.filter { it.type == ReturnType.SALE_RETURN.name }
            val purchaseReturns = data.returns.filter { it.type == ReturnType.PURCHASE_RETURN.name }

            wb.beginSheet(0).use { s ->
                writeMetadataRows(s, data)
                s.writeSectionRow("ملخص المرتجعات", 3)
                s.writeRow(listOf("عدد مرتجعات المبيعات", saleReturns.size, ""))
                s.writeRow(listOf("إجمالي مرتجعات المبيعات", round2(saleReturns.sumOf { it.totalAmount }), data.currency))
                s.writeRow(listOf("عدد مرتجعات المشتريات", purchaseReturns.size, ""))
                s.writeRow(listOf("إجمالي مرتجعات المشتريات", round2(purchaseReturns.sumOf { it.totalAmount }), data.currency))
                s.writeTotalRow(listOf("إجمالي كل المرتجعات", round2(data.returns.sumOf { it.totalAmount }), data.currency))
                totalRows += s.rowsWritten()
            }

            wb.beginSheet(1).use { s ->
                var sTot = 0.0; var sCash = 0.0; var sDebt = 0.0; var sCred = 0.0
                for (r in data.returns) {
                    checkCancelled(isCancelled)
                    val typeAr = if (r.type == ReturnType.SALE_RETURN.name) "مرتجع مبيعات" else "مرتجع مشتريات"
                    s.writeRow(
                        listOf(
                            InvoiceNumbering.format(r.returnNumber),
                            ExcelDateValue(r.createdAt, DateRangeHelper.CAIRO_TZ),
                            typeAr,
                            InvoiceNumbering.format(r.originalInvoiceNumber),
                            r.entityName,
                            round2(r.totalAmount),
                            round2(r.cashRefunded),
                            round2(r.debtOffset),
                            round2(r.creditIssued),
                            r.refundMethod,
                            r.reason,
                            r.userName
                        )
                    )
                    sTot += r.totalAmount; sCash += r.cashRefunded; sDebt += r.debtOffset; sCred += r.creditIssued
                }
                s.writeTotalRow(listOf("الإجمالي", "", "${data.returns.size} مرتجع", "", "", round2(sTot), round2(sCash), round2(sDebt), round2(sCred), "", "", ""))
                totalRows += s.rowsWritten()
            }
        }
        onProgress?.invoke(ReportExportProgress(100, "اكتمل تصدير المرتجعات", totalRows, totalRows))
        return totalRows to specs.size
    }

    // 6. تقرير المخزون ونواقص المخزون (مع الفعلي / المحجوز / المتاح)
    private suspend fun exportInventory(
        data: LoadedReportData,
        outputFile: File,
        isCancelled: AtomicBoolean?,
        onProgress: ((ReportExportProgress) -> Unit)?
    ): Pair<Int, Int> {
        val showCost = data.allowProfitAndCost
        val headers = if (showCost) {
            listOf("الصنف", "SKU", "الباركود", "التصنيف", "النوع", "الرصيد الفعلي", "المحجوز للأوردرات", "المتاح للبيع", "الحد الأدنى", "سعر الشراء", "سعر البيع", "قيمة التكلفة", "قيمة البيع")
        } else {
            listOf("الصنف", "SKU", "الباركود", "التصنيف", "النوع", "الرصيد الفعلي", "المحجوز للأوردرات", "المتاح للبيع", "الحد الأدنى", "سعر البيع", "قيمة البيع")
        }
        val widths = if (showCost) {
            listOf(28.0, 14.0, 18.0, 18.0, 12.0, 14.0, 16.0, 14.0, 12.0, 14.0, 14.0, 18.0, 18.0)
        } else {
            listOf(28.0, 14.0, 18.0, 18.0, 12.0, 14.0, 16.0, 14.0, 12.0, 14.0, 18.0)
        }
        val currencyCols = if (showCost) setOf(9, 10, 11, 12) else setOf(9, 10)

        val specs = listOf(
            StreamingSheetSpec(
                name = "الملخص",
                headers = listOf("البند", "القيمة", "ملاحظات"),
                colWidths = listOf(34.0, 22.0, 30.0),
                currencyColumnIndices = setOf(1)
            ),
            StreamingSheetSpec(
                name = "جرد المخزون",
                headers = headers,
                colWidths = widths,
                textColumnIndices = setOf(1, 2),
                currencyColumnIndices = currencyCols
            ),
            StreamingSheetSpec(
                name = "نواقص المخزون",
                headers = headers,
                colWidths = widths,
                textColumnIndices = setOf(1, 2),
                currencyColumnIndices = currencyCols
            )
        )
        var totalRows = 0
        StreamingXlsxWorkbook.open(outputFile, specs, useSharedStrings = false).use { wb ->
            checkCancelled(isCancelled)
            val totalPhysical = round2(data.inventoryRows.sumOf { maxOf(0.0, it.physicalStock) })
            val totalReserved = round2(data.inventoryRows.sumOf { it.reservedStock })
            val totalAvailable = round2(data.inventoryRows.sumOf { it.availableStock })
            val totalRetail = round2(data.inventoryRows.sumOf { it.retailValue })
            val totalCost = if (showCost) round2(data.inventoryRows.sumOf { it.costValue ?: 0.0 }) else null

            wb.beginSheet(0).use { s ->
                writeMetadataRows(s, data)
                s.writeSectionRow("ملخص المخزون", 3)
                s.writeRow(listOf("إجمالي الأصناف المخزنية النشطة", data.inventoryRows.size, ""))
                s.writeRow(listOf("عدد أصناف النواقص (المتاح <= الحد الأدنى)", data.lowStockRows.size, ""))
                s.writeRow(listOf("إجمالي الرصيد الفعلي (وحدات)", totalPhysical, ""))
                s.writeRow(listOf("إجمالي المحجوز للأوردرات المفتوحة", totalReserved, ""))
                s.writeRow(listOf("إجمالي المتاح للبيع", totalAvailable, ""))
                if (showCost && totalCost != null) {
                    s.writeRow(listOf("إجمالي قيمة المخزون بالتكلفة", totalCost, data.currency))
                }
                s.writeTotalRow(listOf("إجمالي قيمة المخزون بسعر البيع", totalRetail, data.currency))
                totalRows += s.rowsWritten()
            }

            fun writeInventoryRows(sheet: StreamingXlsxWorkbook.SheetRowWriter, list: List<InventoryReportRow>) {
                var sumPhys = 0.0; var sumRes = 0.0; var sumAvail = 0.0
                var sumCost = 0.0; var sumRetail = 0.0
                for (row in list) {
                    checkCancelled(isCancelled)
                    val p = row.product
                    val typeLabel = ItemType.fromString(p.itemType).getArabicName()
                    if (showCost) {
                        sheet.writeRow(
                            listOf(
                                p.name, p.sku, p.barcode, row.categoryName, typeLabel,
                                row.physicalStock, row.reservedStock, row.availableStock, round2(p.minStock),
                                round2(p.buyPrice), round2(p.sellPrice), row.costValue ?: 0.0, row.retailValue
                            )
                        )
                        sumCost += row.costValue ?: 0.0
                    } else {
                        sheet.writeRow(
                            listOf(
                                p.name, p.sku, p.barcode, row.categoryName, typeLabel,
                                row.physicalStock, row.reservedStock, row.availableStock, round2(p.minStock),
                                round2(p.sellPrice), row.retailValue
                            )
                        )
                    }
                    sumPhys += row.physicalStock
                    sumRes += row.reservedStock
                    sumAvail += row.availableStock
                    sumRetail += row.retailValue
                }
                if (showCost) {
                    sheet.writeTotalRow(
                        listOf("الإجمالي", "", "", "", "${list.size} صنف", round2(sumPhys), round2(sumRes), round2(sumAvail), "", "", "", round2(sumCost), round2(sumRetail))
                    )
                } else {
                    sheet.writeTotalRow(
                        listOf("الإجمالي", "", "", "", "${list.size} صنف", round2(sumPhys), round2(sumRes), round2(sumAvail), "", "", round2(sumRetail))
                    )
                }
            }

            wb.beginSheet(1).use { s ->
                writeInventoryRows(s, data.inventoryRows)
                totalRows += s.rowsWritten()
            }
            wb.beginSheet(2).use { s ->
                writeInventoryRows(s, data.lowStockRows)
                totalRows += s.rowsWritten()
            }
        }
        onProgress?.invoke(ReportExportProgress(100, "اكتمل تصدير تقرير المخزون", totalRows, totalRows))
        return totalRows to specs.size
    }

    // 7. تقرير أرصدة العملاء والموردين وأعمار الديون
    private suspend fun exportPartiesAndAging(
        data: LoadedReportData,
        outputFile: File,
        isCancelled: AtomicBoolean?,
        onProgress: ((ReportExportProgress) -> Unit)?
    ): Pair<Int, Int> {
        val specs = listOf(
            StreamingSheetSpec(
                name = "الملخص",
                headers = listOf("البند", "القيمة", "ملاحظات"),
                colWidths = listOf(34.0, 22.0, 28.0),
                currencyColumnIndices = setOf(1)
            ),
            StreamingSheetSpec(
                name = "أعمار ديون العملاء",
                headers = listOf("العميل", "الهاتف", "الرصيد الحالي (${data.currency})", "0 - 30 يوم", "31 - 60 يوم", "61 - 90 يوم", "+90 يوم", "فواتير مفتوحة"),
                colWidths = listOf(26.0, 18.0, 18.0, 16.0, 16.0, 16.0, 16.0, 14.0),
                textColumnIndices = setOf(1),
                currencyColumnIndices = setOf(2, 3, 4, 5, 6)
            ),
            StreamingSheetSpec(
                name = "أرصدة العملاء",
                headers = listOf("العميل", "الهاتف", "الرصيد (${data.currency})", "حد الائتمان", "الحالة"),
                colWidths = listOf(26.0, 18.0, 18.0, 16.0, 16.0),
                textColumnIndices = setOf(1),
                currencyColumnIndices = setOf(2, 3)
            ),
            StreamingSheetSpec(
                name = "أرصدة الموردين",
                headers = listOf("المورد", "الهاتف", "المستحق له (${data.currency})", "ملاحظات"),
                colWidths = listOf(26.0, 18.0, 20.0, 28.0),
                textColumnIndices = setOf(1),
                currencyColumnIndices = setOf(2)
            )
        )
        var totalRows = 0
        StreamingXlsxWorkbook.open(outputFile, specs, useSharedStrings = false).use { wb ->
            checkCancelled(isCancelled)
            val totalCustDebt = round2(data.customers.filter { it.balance > 0 }.sumOf { it.balance })
            val totalCustCredit = round2(data.customers.filter { it.balance < 0 }.sumOf { -it.balance })
            val totalSuppDebt = round2(data.suppliers.filter { it.balance > 0 }.sumOf { it.balance })

            wb.beginSheet(0).use { s ->
                writeMetadataRows(s, data)
                s.writeSectionRow("ملخص الذمم والأرصدة", 3)
                s.writeRow(listOf("إجمالي عدد العملاء", data.customers.size, ""))
                s.writeRow(listOf("إجمالي مستحقاتنا عند العملاء (ديون)", totalCustDebt, data.currency))
                s.writeRow(listOf("إجمالي أرصدة دائنة للعملاء (مقدمات)", totalCustCredit, data.currency))
                s.writeRow(listOf("إجمالي عدد الموردين", data.suppliers.size, ""))
                s.writeTotalRow(listOf("إجمالي مستحقات الموردين علينا", totalSuppDebt, data.currency))
                totalRows += s.rowsWritten()
            }

            wb.beginSheet(1).use { s ->
                var sBal = 0.0; var b0 = 0.0; var b31 = 0.0; var b61 = 0.0; var b90 = 0.0; var cnt = 0
                for (r in data.customerAgingRows) {
                    s.writeRow(listOf(r.customerName, r.phone, r.currentBalance, r.bucket0To30, r.bucket31To60, r.bucket61To90, r.bucketOver90, r.openInvoicesCount))
                    sBal += r.currentBalance; b0 += r.bucket0To30; b31 += r.bucket31To60; b61 += r.bucket61To90; b90 += r.bucketOver90; cnt += r.openInvoicesCount
                }
                s.writeTotalRow(listOf("الإجمالي", "", round2(sBal), round2(b0), round2(b31), round2(b61), round2(b90), cnt))
                totalRows += s.rowsWritten()
            }

            wb.beginSheet(2).use { s ->
                var sumBal = 0.0
                for (c in data.customers.sortedByDescending { it.balance }) {
                    val status = when {
                        c.balance > 0.005 -> "عليه دين"
                        c.balance < -0.005 -> "له رصيد"
                        else -> "متوازن"
                    }
                    s.writeRow(listOf(c.name, c.phone, round2(c.balance), round2(c.creditLimit), status))
                    sumBal += c.balance
                }
                s.writeTotalRow(listOf("الصافي", "${data.customers.size} عميل", round2(sumBal), "", ""))
                totalRows += s.rowsWritten()
            }

            wb.beginSheet(3).use { s ->
                var sumBal = 0.0
                for (sup in data.suppliers.sortedByDescending { it.balance }) {
                    s.writeRow(listOf(sup.name, sup.phone, round2(sup.balance), sup.notes))
                    sumBal += sup.balance
                }
                s.writeTotalRow(listOf("الإجمالي", "${data.suppliers.size} مورد", round2(sumBal), ""))
                totalRows += s.rowsWritten()
            }
        }
        onProgress?.invoke(ReportExportProgress(100, "اكتمل تصدير العملاء والموردين", totalRows, totalRows))
        return totalRows to specs.size
    }

    // 8. تقرير حركة الخزائن ومطابقة النقدية
    private suspend fun exportAccountsAndCash(
        data: LoadedReportData,
        outputFile: File,
        isCancelled: AtomicBoolean?,
        onProgress: ((ReportExportProgress) -> Unit)?
    ): Pair<Int, Int> {
        val cum = data.cumulativeCash!!
        val period = data.periodCash!!
        val recon = data.cashReconciliation!!

        val specs = listOf(
            StreamingSheetSpec(
                name = "الملخص والمطابقة",
                headers = listOf("البند", "القيمة", "ملاحظات"),
                colWidths = listOf(36.0, 22.0, 32.0),
                currencyColumnIndices = setOf(1)
            ),
            StreamingSheetSpec(
                name = "أرصدة الخزائن والحسابات",
                headers = listOf("الحساب", "النوع", "رقم الحساب", "الرصيد الحالي (${data.currency})", "ملاحظات"),
                colWidths = listOf(26.0, 16.0, 20.0, 20.0, 28.0),
                textColumnIndices = setOf(2),
                currencyColumnIndices = setOf(3)
            ),
            StreamingSheetSpec(
                name = "حركات الفترة",
                headers = listOf("التاريخ (القاهرة)", "الحساب", "نوع الحركة", "طريقة الدفع", "المبلغ (${data.currency})", "المرجع", "التصنيف", "ملاحظات"),
                colWidths = listOf(20.0, 22.0, 22.0, 18.0, 18.0, 16.0, 18.0, 32.0),
                textColumnIndices = setOf(5),
                currencyColumnIndices = setOf(4),
                dateColumnIndices = setOf(0)
            )
        )
        var totalRows = 0
        StreamingXlsxWorkbook.open(outputFile, specs, useSharedStrings = false).use { wb ->
            checkCancelled(isCancelled)
            wb.beginSheet(0).use { s ->
                writeMetadataRows(s, data)
                s.writeSectionRow("مطابقة النقدية المتوقعة والفعلية", 3)
                s.writeRow(listOf("إجمالي الأرصدة الفعلية بالخزائن", recon.actualAccountsBalance, data.currency))
                s.writeRow(listOf("النقدية المتوقعة حتى نهاية الفترة", recon.periodExpectedCash, data.currency))
                s.writeRow(listOf("النقدية المتوقعة التراكمية (الكل)", recon.allTimeExpectedCash, data.currency))
                s.writeRow(listOf("الفرق (الفعلي − المتوقع للفترة)", recon.difference, if (recon.isMatched) "متطابق" else "يوجد فرق"))
                s.writeRow(listOf("الفرق التراكمي الكلي", recon.allTimeDifference, data.currency))

                s.writeSectionRow("التدفقات النقدية خلال الفترة", 3)
                s.writeRow(listOf("إجمالي الداخل خلال الفترة", period.moneyIn, data.currency))
                s.writeRow(listOf("إجمالي الخارج خلال الفترة", period.moneyOut, data.currency))
                s.writeRow(listOf("إيداعات شخصية", period.personalDeposits, data.currency))
                s.writeRow(listOf("سحوبات شخصية", period.personalWithdrawals, data.currency))
                s.writeTotalRow(listOf("صافي التدفق النقدي للفترة", period.netCashFlow, data.currency))

                s.writeSectionRow("تفصيل التراكمي حتى نهاية الفترة", 3)
                s.writeRow(listOf("رصيد بداية المشروع", cum.initialBalance, data.currency))
                s.writeRow(listOf("متحصلات المبيعات", cum.salesCash, data.currency))
                s.writeRow(listOf("تحصيل عملاء", cum.customerCollections, data.currency))
                s.writeRow(listOf("إيرادات أخرى", cum.otherIncomes, data.currency))
                s.writeRow(listOf("مدفوعات المشتريات", cum.purchasesCash, data.currency))
                s.writeRow(listOf("مصروفات", cum.expensesCash, data.currency))
                s.writeRow(listOf("مدفوعات موردين", cum.supplierPayments, data.currency))
                s.writeRow(listOf("رد نقدي لمرتجعات المبيعات", cum.saleRefunds, data.currency))
                s.writeRow(listOf("تسويات وتعديلات", cum.adjustments, data.currency))
                totalRows += s.rowsWritten()
            }

            wb.beginSheet(1).use { s ->
                var sumBal = 0.0
                for (a in data.accounts) {
                    s.writeRow(listOf(a.name, accountTypeLabelAr(a.type), a.accountNumber, round2(a.balance), a.notes))
                    sumBal += a.balance
                }
                s.writeTotalRow(listOf("إجمالي الأرصدة", "${data.accounts.size} حساب", "", round2(sumBal), ""))
                totalRows += s.rowsWritten()
            }

            wb.beginSheet(2).use { s ->
                var sumAmt = 0.0
                for (tx in data.transactions) {
                    checkCancelled(isCancelled)
                    val accName = data.accountNameMap[tx.accountId] ?: tx.accountId
                    val txMethod = tx.paymentMethod.ifBlank {
                        com.example.util.SplitPaymentCalculator.extractExplicitMethodFromNote(tx.notes)
                    }
                    s.writeRow(
                        listOf(
                            ExcelDateValue(tx.date, DateRangeHelper.CAIRO_TZ),
                            accName,
                            transactionTypeLabelAr(tx.type),
                            txMethod,
                            round2(tx.amount),
                            tx.referenceNumber,
                            tx.category,
                            tx.notes
                        )
                    )
                    sumAmt += tx.amount
                }
                s.writeTotalRow(listOf("الإجمالي", "${data.transactions.size} حركة", "", "", round2(sumAmt), "", "", ""))
                totalRows += s.rowsWritten()
            }
        }
        onProgress?.invoke(ReportExportProgress(100, "اكتمل تصدير حركة الخزائن", totalRows, totalRows))
        return totalRows to specs.size
    }

    internal fun statusLabelAr(status: String): String = when (status) {
        SaleStatus.COMPLETED.name -> "مكتملة"
        SaleStatus.PARTIALLY_RETURNED.name -> "مرتجع جزئي"
        SaleStatus.RETURNED.name -> "مرتجع كلي"
        SaleStatus.VOIDED.name -> "ملغاة"
        else -> status
    }

    internal fun accountTypeLabelAr(type: String): String = when (type) {
        AccountType.CASH_DRAWER.name -> "خزينة نقدية"
        AccountType.BANK.name -> "حساب بنكي"
        AccountType.WALLET.name -> "محفظة إلكترونية"
        AccountType.SHIPPING_COMPANY.name -> "مع شركة الشحن"
        else -> "أخرى"
    }

    internal fun transactionTypeLabelAr(type: String): String = when (type) {
        TransactionType.INITIAL_BALANCE.name -> "رصيد افتتاحي"
        TransactionType.SALE_PAYMENT.name -> "تحصيل مبيعات"
        TransactionType.PURCHASE_PAYMENT.name -> "دفع مشتريات"
        TransactionType.CUSTOMER_PAYMENT.name -> "تحصيل من عميل"
        TransactionType.SUPPLIER_PAYMENT.name -> "دفعة لمورد"
        TransactionType.EXPENSE.name -> "مصروف"
        TransactionType.INCOME.name -> "إيراد آخر"
        TransactionType.SALE_RETURN_REFUND.name -> "رد نقدي لمرتجع"
        TransactionType.PURCHASE_RETURN_COLLECT.name -> "تحصيل مرتجع مشتريات"
        TransactionType.TRANSFER_IN.name -> "تحويل وارد"
        TransactionType.TRANSFER_OUT.name -> "تحويل صادر"
        TransactionType.ADJUSTMENT.name -> "تسوية رصيد"
        TransactionType.PERSONAL_WITHDRAWAL.name -> "سحب شخصي"
        TransactionType.PERSONAL_DEPOSIT.name -> "إيداع شخصي"
        TransactionType.CUSTOMER_CREDIT_PAYOUT.name -> "صرف رصيد عميل"
        else -> type
    }

    private suspend fun exportDamagedAndWriteOff(
        data: LoadedReportData,
        outputFile: File,
        isCancelled: AtomicBoolean?,
        onProgress: ((ReportExportProgress) -> Unit)?
    ): Pair<Int, Int> {
        val showProfit = data.allowProfitAndCost
        val entryHeaders = if (showProfit) {
            listOf("التاريخ (القاهرة)", "الصنف", "العملية", "الكمية", "تكلفة الوحدة", "القيمة (${data.currency})", "السبب", "عدد الصور", "ملاحظات")
        } else {
            listOf("التاريخ (القاهرة)", "الصنف", "العملية", "الكمية", "السبب", "عدد الصور", "ملاحظات")
        }
        val entryWidths = if (showProfit) {
            listOf(22.0, 26.0, 16.0, 14.0, 16.0, 18.0, 18.0, 12.0, 28.0)
        } else {
            listOf(22.0, 26.0, 16.0, 14.0, 18.0, 12.0, 28.0)
        }
        val specs = listOf(
            StreamingSheetSpec(
                name = "ملخص التالف والهالك",
                headers = listOf("البند", "القيمة", "ملاحظات"),
                colWidths = listOf(34.0, 22.0, 28.0)
            ),
            StreamingSheetSpec(
                name = "سجل التالف",
                headers = entryHeaders,
                colWidths = entryWidths,
                currencyColumnIndices = if (showProfit) setOf(4, 5) else emptySet()
            )
        )
        var totalRows = 0
        StreamingXlsxWorkbook.open(outputFile, specs, useSharedStrings = false).use { wb ->
            checkCancelled(isCancelled)
            coroutineContext.ensureActive()
            onProgress?.invoke(ReportExportProgress(35, "جاري كتابة تقرير التالف والهالك..."))

            wb.beginSheet(0).use { s ->
                writeMetadataRows(s, data)
                s.writeSectionRow("المؤشرات الرئيسية", 3)
                s.writeRow(listOf("تالف قيد المعالجة (كمية)", data.damagedPendingTotalQty, "وحدة"))
                if (showProfit && data.damagedPendingTotalCostValue != null) {
                    s.writeRow(listOf("تالف قيد المعالجة بالتكلفة", data.damagedPendingTotalCostValue, data.currency))
                }
                val wo = data.damagedWriteOffSummary
                if (wo != null) {
                    s.writeRow(listOf("كمية الهالك خلال الفترة", wo.totalQty, "وحدة"))
                    s.writeRow(listOf("عدد عمليات الإعدام", wo.entryCount, "عملية"))
                    if (showProfit) {
                        s.writeTotalRow(listOf("خسائر الهالك (بدون أثر نقدي)", wo.totalLoss, data.currency))
                    }
                }
                if (data.damagedWriteOffByReason.isNotEmpty()) {
                    s.writeSectionRow("الهالك حسب السبب", 3)
                    data.damagedWriteOffByReason.forEach { r ->
                        val label = com.example.data.model.DamagedStockReason.fromString(r.reason).labelAr
                        val detail = "${r.entryCount} حركة • ${com.example.util.UnitPolicy.formatQty(r.totalQty)} وحدة"
                        s.writeRow(
                            if (showProfit) listOf(label, round2(r.totalLoss), detail)
                            else listOf(label, r.totalQty, "${r.entryCount} حركة")
                        )
                    }
                }
                if (data.damagedWriteOffByProduct.isNotEmpty()) {
                    s.writeSectionRow("أعلى الأصناف هالكاً", 3)
                    data.damagedWriteOffByProduct.forEach { p ->
                        val detail = "${p.entryCount} حركة • ${com.example.util.UnitPolicy.formatQty(p.totalQty)} وحدة"
                        s.writeRow(
                            if (showProfit) listOf(p.productName.ifBlank { p.productId }, round2(p.totalLoss), detail)
                            else listOf(p.productName.ifBlank { p.productId }, p.totalQty, "${p.entryCount} حركة")
                        )
                    }
                }
                totalRows += s.rowsWritten()
            }

            wb.beginSheet(1).use { s ->
                data.damagedEntries.forEach { e ->
                    checkCancelled(isCancelled)
                    val kindLabel = com.example.data.model.DamagedStockKind.fromString(e.kind).labelAr
                    val reasonLabel = com.example.data.model.DamagedStockReason.fromString(e.reason).labelAr
                    val imgCount = data.damagedImageCounts[e.id] ?: 0
                    s.writeRow(
                        if (showProfit) listOf(
                            ReportDataLoader.formatCairoDateTime(e.createdAt),
                            e.productName, kindLabel, e.quantity, e.unitCost, round2(e.quantity * e.unitCost), reasonLabel, imgCount, e.notes
                        ) else listOf(
                            ReportDataLoader.formatCairoDateTime(e.createdAt),
                            e.productName, kindLabel, e.quantity, reasonLabel, imgCount, e.notes
                        )
                    )
                }
                totalRows += s.rowsWritten()
            }
        }
        onProgress?.invoke(ReportExportProgress(100, "اكتمل تصدير تقرير التالف والهالك", totalRows, totalRows))
        return totalRows to specs.size
    }
}
