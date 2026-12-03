package com.example.util

import android.content.Context
import com.example.data.model.CategoryEntity
import com.example.data.model.CustomerEntity
import com.example.data.model.ProductEntity
import com.example.data.model.SaleEntity
import com.example.data.model.SaleItemEntity
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Data structure representing a single worksheet in an Excel workbook.
 */
data class ExcelSheetData(
    val name: String,
    val headers: List<String>,
    val rows: List<List<Any?>>,
    val colWidths: List<Double>
)

/**
 * Generates standard Microsoft Excel (.xlsx) workbooks conforming to the OpenXML standard.
 * Uses the universal OpenXML shared strings table (xl/sharedStrings.xml) which guarantees
 * 100% full compatibility across all mobile viewers (WPS Office, MS Excel Mobile, Google Sheets)
 * as well as desktop Microsoft Excel, Apple Numbers, and LibreOffice.
 */
object ExcelExportHelper {

    private fun escapeXml(text: String): String {
        return text
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")
    }

    private fun getColumnLetter(colIndex: Int): String {
        var c = colIndex
        val sb = StringBuilder()
        while (c >= 0) {
            sb.insert(0, ('A'.code + (c % 26)).toChar())
            c = (c / 26) - 1
        }
        return sb.toString()
    }

    /**
     * Builds and writes a full multi-sheet .xlsx OpenXML zip file with a global Shared String Table.
     */
    fun writeMultiSheetXlsx(
        file: File,
        sheets: List<ExcelSheetData>
    ) {
        // Collect all unique strings across all sheets for the sharedStrings.xml table
        val stringIndexMap = LinkedHashMap<String, Int>()
        var stringCounter = 0

        fun registerString(str: String): Int {
            return stringIndexMap.getOrPut(str) {
                stringCounter++
            }
        }

        // Register headers and cell strings
        for (sheet in sheets) {
            for (h in sheet.headers) {
                registerString(h)
            }
            for (row in sheet.rows) {
                for (cell in row) {
                    if (cell != null && cell !is Number) {
                        registerString(cell.toString())
                    }
                }
            }
        }

        // 1. [Content_Types].xml
        val contentTypesBuilder = StringBuilder()
        contentTypesBuilder.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n")
        contentTypesBuilder.append("<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">\n")
        contentTypesBuilder.append("  <Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>\n")
        contentTypesBuilder.append("  <Default Extension=\"xml\" ContentType=\"application/xml\"/>\n")
        contentTypesBuilder.append("  <Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>\n")
        contentTypesBuilder.append("  <Override PartName=\"/xl/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml\"/>\n")
        contentTypesBuilder.append("  <Override PartName=\"/xl/sharedStrings.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sharedStringTable+xml\"/>\n")
        for (i in sheets.indices) {
            val sheetNum = i + 1
            contentTypesBuilder.append("  <Override PartName=\"/xl/worksheets/sheet$sheetNum.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>\n")
        }
        contentTypesBuilder.append("</Types>")

        // 2. _rels/.rels
        val rootRelsXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
            </Relationships>
        """.trimIndent()

        // 3. xl/_rels/workbook.xml.rels
        val wbRelsBuilder = StringBuilder()
        wbRelsBuilder.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n")
        wbRelsBuilder.append("<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">\n")
        var relId = 1
        for (i in sheets.indices) {
            val sheetNum = i + 1
            wbRelsBuilder.append("  <Relationship Id=\"rId$relId\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet$sheetNum.xml\"/>\n")
            relId++
        }
        val stylesRelId = "rId$relId"
        wbRelsBuilder.append("  <Relationship Id=\"$stylesRelId\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/>\n")
        relId++
        val sharedStringsRelId = "rId$relId"
        wbRelsBuilder.append("  <Relationship Id=\"$sharedStringsRelId\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/sharedStrings\" Target=\"sharedStrings.xml\"/>\n")
        wbRelsBuilder.append("</Relationships>")

        // 4. xl/workbook.xml
        val wbBuilder = StringBuilder()
        wbBuilder.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n")
        wbBuilder.append("<workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\">\n")
        wbBuilder.append("  <sheets>\n")
        for (i in sheets.indices) {
            val sheetNum = i + 1
            val safeName = escapeXml(sheets[i].name.ifBlank { "ورقة $sheetNum" })
            wbBuilder.append("    <sheet name=\"$safeName\" sheetId=\"$sheetNum\" r:id=\"rId$sheetNum\"/>\n")
        }
        wbBuilder.append("  </sheets>\n")
        wbBuilder.append("</workbook>")

        // 5. xl/styles.xml
        val stylesXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
              <fonts count="2">
                <font>
                  <sz val="11"/>
                  <color theme="1"/>
                  <name val="Calibri"/>
                  <family val="2"/>
                </font>
                <font>
                  <b/>
                  <sz val="11"/>
                  <color rgb="FFFFFFFF"/>
                  <name val="Calibri"/>
                  <family val="2"/>
                </font>
              </fonts>
              <fills count="4">
                <fill><patternFill patternType="none"/></fill>
                <fill><patternFill patternType="gray125"/></fill>
                <fill><patternFill patternType="solid"><fgColor rgb="FF1E3A8A"/></patternFill></fill>
                <fill><patternFill patternType="solid"><fgColor rgb="FFF1F5F9"/></patternFill></fill>
              </fills>
              <borders count="2">
                <border><left/><right/><top/><bottom/><diagonal/></border>
                <border>
                  <left style="thin"><color rgb="FFCBD5E1"/></left>
                  <right style="thin"><color rgb="FFCBD5E1"/></right>
                  <top style="thin"><color rgb="FFCBD5E1"/></top>
                  <bottom style="thin"><color rgb="FFCBD5E1"/></bottom>
                  <diagonal/>
                </border>
              </borders>
              <cellStyleXfs count="1">
                <xf numFmtId="0" fontId="0" fillId="0" borderId="0"/>
              </cellStyleXfs>
              <cellXfs count="5">
                <!-- 0: Standard Text (White bg, border, centered) -->
                <xf numFmtId="0" fontId="0" fillId="0" borderId="1" xfId="0" applyFont="1" applyBorder="1" applyAlignment="1">
                  <alignment horizontal="center" vertical="center"/>
                </xf>
                <!-- 1: Header (Navy bg, bold white, border, centered, wrap) -->
                <xf numFmtId="0" fontId="1" fillId="2" borderId="1" xfId="0" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1">
                  <alignment horizontal="center" vertical="center" wrapText="1"/>
                </xf>
                <!-- 2: Zebra Text (Soft blue-gray bg, border, centered) -->
                <xf numFmtId="0" fontId="0" fillId="3" borderId="1" xfId="0" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1">
                  <alignment horizontal="center" vertical="center"/>
                </xf>
                <!-- 3: Number 0.00 (White bg, border, right-aligned) -->
                <xf numFmtId="2" fontId="0" fillId="0" borderId="1" xfId="0" applyFont="1" applyNumberFormat="1" applyBorder="1" applyAlignment="1">
                  <alignment horizontal="right" vertical="center"/>
                </xf>
                <!-- 4: Zebra Number 0.00 (Soft bg, border, right-aligned) -->
                <xf numFmtId="2" fontId="0" fillId="3" borderId="1" xfId="0" applyFont="1" applyNumberFormat="1" applyFill="1" applyBorder="1" applyAlignment="1">
                  <alignment horizontal="right" vertical="center"/>
                </xf>
              </cellXfs>
            </styleSheet>
        """.trimIndent()

        // 6. xl/sharedStrings.xml
        val sharedStringsBuilder = StringBuilder()
        sharedStringsBuilder.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n")
        sharedStringsBuilder.append("<sst xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" count=\"${stringIndexMap.size}\" uniqueCount=\"${stringIndexMap.size}\">\n")
        for ((str, _) in stringIndexMap) {
            val escaped = escapeXml(str)
            sharedStringsBuilder.append("  <si><t xml:space=\"preserve\">$escaped</t></si>\n")
        }
        sharedStringsBuilder.append("</sst>")

        // 7. Worksheets xml
        val worksheetXmls = sheets.map { sheet ->
            val sheetXmlBuilder = StringBuilder()
            sheetXmlBuilder.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n")
            sheetXmlBuilder.append("<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\">\n")

            // Right-to-Left and Frozen Header
            sheetXmlBuilder.append("  <sheetViews>\n")
            sheetXmlBuilder.append("    <sheetView tabSelected=\"1\" workbookViewId=\"0\" rightToLeft=\"1\">\n")
            sheetXmlBuilder.append("      <pane ySplit=\"1\" topLeftCell=\"A2\" activePane=\"bottomLeft\" state=\"frozen\"/>\n")
            sheetXmlBuilder.append("    </sheetView>\n")
            sheetXmlBuilder.append("  </sheetViews>\n")
            sheetXmlBuilder.append("  <sheetFormatPr defaultRowHeight=\"22\" baseColWidth=\"15\"/>\n")

            // Columns definition with custom widths
            if (sheet.colWidths.isNotEmpty()) {
                sheetXmlBuilder.append("  <cols>\n")
                for (i in sheet.colWidths.indices) {
                    val colIndex1 = i + 1
                    val w = sheet.colWidths[i]
                    sheetXmlBuilder.append("    <col min=\"$colIndex1\" max=\"$colIndex1\" width=\"$w\" customWidth=\"1\"/>\n")
                }
                sheetXmlBuilder.append("  </cols>\n")
            }

            // Sheet Data
            sheetXmlBuilder.append("  <sheetData>\n")

            // Row 1: Headers
            sheetXmlBuilder.append("    <row r=\"1\" ht=\"28\" customHeight=\"1\">\n")
            for (i in sheet.headers.indices) {
                val cellRef = "${getColumnLetter(i)}1"
                val strIdx = stringIndexMap[sheet.headers[i]] ?: 0
                sheetXmlBuilder.append("      <c r=\"$cellRef\" s=\"1\" t=\"s\"><v>$strIdx</v></c>\n")
            }
            sheetXmlBuilder.append("    </row>\n")

            // Rows 2..N: Data
            for (rowIndex in sheet.rows.indices) {
                val rNumber = rowIndex + 2
                val isZebra = rowIndex % 2 == 1
                val rowData = sheet.rows[rowIndex]

                sheetXmlBuilder.append("    <row r=\"$rNumber\" ht=\"22\" customHeight=\"1\">\n")
                for (colIndex in rowData.indices) {
                    val cellRef = "${getColumnLetter(colIndex)}$rNumber"
                    val cellVal = rowData[colIndex]

                    if (cellVal is Number) {
                        val styleIdx = if (isZebra) 4 else 3
                        val formattedVal = String.format(Locale.US, "%.2f", cellVal.toDouble())
                        sheetXmlBuilder.append("      <c r=\"$cellRef\" s=\"$styleIdx\"><v>$formattedVal</v></c>\n")
                    } else {
                        val styleIdx = if (isZebra) 2 else 0
                        val textVal = cellVal?.toString() ?: ""
                        val strIdx = stringIndexMap[textVal] ?: 0
                        sheetXmlBuilder.append("      <c r=\"$cellRef\" s=\"$styleIdx\" t=\"s\"><v>$strIdx</v></c>\n")
                    }
                }
                sheetXmlBuilder.append("    </row>\n")
            }

            sheetXmlBuilder.append("  </sheetData>\n")
            sheetXmlBuilder.append("</worksheet>")
            sheetXmlBuilder.toString()
        }

        // Write all files into the ZIP archive
        ZipOutputStream(FileOutputStream(file)).use { zos ->
            fun putXmlEntry(path: String, content: String) {
                val entry = ZipEntry(path)
                zos.putNextEntry(entry)
                val bytes = content.toByteArray(Charsets.UTF_8)
                zos.write(bytes)
                zos.closeEntry()
            }

            putXmlEntry("[Content_Types].xml", contentTypesBuilder.toString())
            putXmlEntry("_rels/.rels", rootRelsXml)
            putXmlEntry("xl/_rels/workbook.xml.rels", wbRelsBuilder.toString())
            putXmlEntry("xl/workbook.xml", wbBuilder.toString())
            putXmlEntry("xl/styles.xml", stylesXml)
            putXmlEntry("xl/sharedStrings.xml", sharedStringsBuilder.toString())
            for (i in worksheetXmls.indices) {
                val sheetNum = i + 1
                putXmlEntry("xl/worksheets/sheet$sheetNum.xml", worksheetXmls[i])
            }
        }
    }

    /**
     * Single sheet helper that writes to file.
     */
    private fun writeXlsx(
        file: File,
        sheetName: String,
        headers: List<String>,
        rows: List<List<Any?>>,
        colWidths: List<Double>
    ) {
        val sheet = ExcelSheetData(
            name = sheetName,
            headers = headers,
            rows = rows,
            colWidths = colWidths
        )
        writeMultiSheetXlsx(file, listOf(sheet))
    }

    /**
     * Export Inventory Stock Valuation & Count to XLSX with structured table.
     * Guaranteed to include product names, categories, codes, barcodes, stocks, buy/sell prices, valuations.
     */
    fun exportInventoryToExcel(
        context: Context,
        products: List<ProductEntity>,
        categories: List<CategoryEntity>,
        currency: String
    ): File {
        val categoryMap = categories.associate { it.id to it.name }
        val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val file = File(context.cacheDir, "جرد_المخزون_$timeStamp.xlsx")

        val headers = listOf(
            "م",
            "اسم الصنف / المنتج",
            "نوع الصنف",
            "التصنيف",
            "كود الصنف (SKU)",
            "الباركود",
            "الوحدة",
            "الرصيد الحالي",
            "حد الطلب",
            "سعر الشراء ($currency)",
            "سعر البيع ($currency)",
            "إجمالي تكلفة المخزون ($currency)",
            "إجمالي القيمة البيعية ($currency)",
            "هامش الربح للوحدة ($currency)",
            "الحالة"
        )

        val colWidths = listOf(
            8.0,  // م
            28.0, // اسم الصنف
            15.0, // نوع الصنف
            18.0, // التصنيف
            16.0, // SKU
            18.0, // الباركود
            12.0, // الوحدة
            14.0, // الرصيد الحالي
            12.0, // حد الطلب
            16.0, // سعر الشراء
            16.0, // سعر البيع
            20.0, // إجمالي قيمة المخزون
            20.0, // إجمالي القيمة البيعية
            16.0, // هامش الربح للوحدة
            12.0  // الحالة
        )

        val rows = products.mapIndexed { index, p ->
            val catName = categoryMap[p.categoryId] ?: "بدون تصنيف"
            val typeArabic = when (p.itemType) {
                "PRODUCT" -> "منتج مخزني"
                "SERVICE" -> "خدمة"
                "MATERIAL" -> "خامة تصنيع"
                else -> p.itemType
            }
            val stockCost = p.currentStock * p.buyPrice
            val stockRetail = p.currentStock * p.sellPrice
            val unitProfit = p.sellPrice - p.buyPrice
            val statusArabic = if (p.isActive) "نشط" else "غير نشط"

            listOf(
                index + 1,
                p.name.ifBlank { "صنف غير مسمى" },
                typeArabic,
                catName,
                p.sku.ifBlank { "-" },
                p.barcode.ifBlank { "-" },
                p.unit.ifBlank { "قطعة" },
                p.currentStock,
                p.minStock,
                p.buyPrice,
                p.sellPrice,
                stockCost,
                stockRetail,
                unitProfit,
                statusArabic
            )
        }

        writeXlsx(file, "جرد المخزون", headers, rows, colWidths)
        return file
    }

    /**
     * Export Customers Data and Debts to XLSX with structured table
     */
    fun exportCustomersToExcel(
        context: Context,
        customers: List<CustomerEntity>,
        currency: String
    ): File {
        val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val file = File(context.cacheDir, "بيانات_العملاء_$timeStamp.xlsx")

        val headers = listOf(
            "م",
            "اسم العميل",
            "رقم الهاتف",
            "رقم الواتساب",
            "البريد الإلكتروني",
            "العنوان",
            "الرصيد / المديونية ($currency)",
            "حد الائتمان ($currency)",
            "حالة المديونية",
            "الحالة",
            "ملاحظات"
        )

        val colWidths = listOf(
            8.0,  // م
            24.0, // اسم العميل
            16.0, // رقم الهاتف
            16.0, // رقم الواتساب
            22.0, // البريد الإلكتروني
            24.0, // العنوان
            20.0, // الرصيد
            16.0, // حد الائتمان
            16.0, // حالة المديونية
            12.0, // الحالة
            26.0  // ملاحظات
        )

        val rows = customers.mapIndexed { index, c ->
            val debtStatus = when {
                c.balance > 0.001 -> "عليه مديونية"
                c.balance < -0.001 -> "له رصيد دائن"
                else -> "حساب خالص (صفر)"
            }
            val statusArabic = if (c.isActive) "نشط" else "غير نشط"

            listOf(
                index + 1,
                c.name.ifBlank { "عميل غير مسمى" },
                c.phone.ifBlank { "-" },
                c.whatsapp.ifBlank { "-" },
                c.email.ifBlank { "-" },
                c.address.ifBlank { "-" },
                c.balance,
                c.creditLimit,
                debtStatus,
                statusArabic,
                c.notes.ifBlank { "-" }
            )
        }

        writeXlsx(file, "بيانات العملاء", headers, rows, colWidths)
        return file
    }

    /**
     * Export Sales Invoices to XLSX with complete line items and customer details.
     * Contains 2 synchronized sheets:
     * 1. "فواتير المبيعات": Summarized invoices with customers, item summary, totals, costs, profits.
     * 2. "تفاصيل بنود الفواتير": Every sold item with its quantity, price, cost, and profit.
     */
    fun exportSalesInvoicesToExcel(
        context: Context,
        sales: List<SaleEntity>,
        saleItems: List<SaleItemEntity>,
        customers: List<CustomerEntity>,
        currency: String
    ): File {
        val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val df = SimpleDateFormat("yyyy/MM/dd hh:mm a", Locale.getDefault())
        val file = File(context.cacheDir, "فواتير_المبيعات_$timeStamp.xlsx")

        val customerMap = customers.associate { it.id to it.name }
        val itemsBySaleId = saleItems.groupBy { it.saleId }

        // Sheet 1: Invoices Summary
        val headersSheet1 = listOf(
            "رقم الفاتورة",
            "التاريخ والوقت",
            "اسم العميل",
            "الأصناف المبيعة (الكميات والأسعار)",
            "إجمالي القطع",
            "إجمالي الفاتورة ($currency)",
            "الخصم ($currency)",
            "الصافي النهائي ($currency)",
            "المدفوع ($currency)",
            "المتبقي الآجل ($currency)",
            "تكلفة البضاعة المباعة ($currency)",
            "مجمل ربح الفاتورة ($currency)",
            "طريقة الدفع",
            "حالة الفاتورة",
            "الكاشير / البائع",
            "ملاحظات"
        )

        val colWidthsSheet1 = listOf(
            15.0, // رقم الفاتورة
            22.0, // التاريخ والوقت
            24.0, // اسم العميل
            40.0, // الأصناف المبيعة
            14.0, // إجمالي القطع
            18.0, // إجمالي الفاتورة
            14.0, // الخصم
            18.0, // الصافي النهائي
            16.0, // المدفوع
            16.0, // المتبقي
            20.0, // تكلفة البضاعة
            18.0, // مجمل الربح
            16.0, // طريقة الدفع
            16.0, // حالة الفاتورة
            18.0, // الكاشير
            24.0  // ملاحظات
        )

        val rowsSheet1 = sales.map { s ->
            val invoiceItems = itemsBySaleId[s.id] ?: emptyList()
            val itemsSummary = if (invoiceItems.isNotEmpty()) {
                invoiceItems.joinToString(" | ") { item ->
                    "${item.productName} × ${item.quantity.toInt()} (${item.subtotal} $currency)"
                }
            } else {
                "لا توجد أصناف مسجلة"
            }
            val totalUnits = invoiceItems.sumOf { it.quantity }
            val invoiceCost = invoiceItems.sumOf { it.buyCost * it.quantity }
            val invoiceProfit = s.finalAmount - invoiceCost

            // Resolve customer name properly
            val resolvedCustomerName = when {
                !s.customerId.isNullOrBlank() && customerMap.containsKey(s.customerId) -> customerMap[s.customerId] ?: s.customerName
                s.customerName.isNotBlank() && s.customerName != "عميل نقدي" -> s.customerName
                else -> "عميل نقدي (عام)"
            }

            val statusArabic = when (s.status) {
                "COMPLETED" -> if (s.remainingAmount <= 0.001) "مكتملة (مدفوعة)" else "مكتملة (آجل)"
                "RETURNED" -> "مرتجع كلي"
                "PARTIALLY_RETURNED" -> "مرتجع جزئي"
                "VOIDED" -> "ملغاة"
                else -> s.status
            }

            listOf(
                InvoiceNumbering.format(s.invoiceNumber),
                df.format(Date(s.createdAt)),
                resolvedCustomerName,
                itemsSummary,
                totalUnits,
                s.totalAmount,
                s.discountAmount,
                s.finalAmount,
                s.paidAmount,
                s.remainingAmount,
                invoiceCost,
                invoiceProfit,
                s.paymentMethod,
                statusArabic,
                s.userName.ifBlank { "مسؤول المبيعات" },
                s.notes.ifBlank { "-" }
            )
        }

        // Sheet 2: Itemized Line Items
        val headersSheet2 = listOf(
            "رقم الفاتورة",
            "تاريخ الفاتورة",
            "اسم العميل",
            "اسم الصنف / المنتج",
            "كود SKU",
            "نوع البند",
            "الكمية المباعة",
            "سعر بيع الوحدة ($currency)",
            "الخصم ($currency)",
            "إجمالي البيع ($currency)",
            "سعر شراء التكلفة ($currency)",
            "إجمالي التكلفة ($currency)",
            "مجمل ربح البند ($currency)",
            "طريقة الدفع",
            "الكاشير"
        )

        val colWidthsSheet2 = listOf(
            15.0, // رقم الفاتورة
            22.0, // تاريخ الفاتورة
            24.0, // اسم العميل
            28.0, // اسم الصنف
            16.0, // كود SKU
            14.0, // نوع البند
            14.0, // الكمية
            16.0, // سعر البيع
            12.0, // الخصم
            18.0, // الإجمالي
            16.0, // سعر التكلفة
            18.0, // إجمالي التكلفة
            16.0, // ربح البند
            16.0, // طريقة الدفع
            18.0  // الكاشير
        )

        val saleMap = sales.associateBy { it.id }
        val rowsSheet2 = mutableListOf<List<Any?>>()

        for (item in saleItems) {
            val sale = saleMap[item.saleId] ?: continue
            val resolvedCustomerName = when {
                !sale.customerId.isNullOrBlank() && customerMap.containsKey(sale.customerId) -> customerMap[sale.customerId] ?: sale.customerName
                sale.customerName.isNotBlank() && sale.customerName != "عميل نقدي" -> sale.customerName
                else -> "عميل نقدي (عام)"
            }
            val totalItemCost = item.buyCost * item.quantity
            val itemProfit = item.subtotal - totalItemCost
            val typeArabic = when (item.itemType) {
                "PRODUCT" -> "منتج مخزني"
                "SERVICE" -> "خدمة"
                "CUSTOM_JOB" -> "طلب تفصيل"
                else -> item.itemType
            }

            rowsSheet2.add(
                listOf(
                    InvoiceNumbering.format(sale.invoiceNumber),
                    df.format(Date(sale.createdAt)),
                    resolvedCustomerName,
                    item.productName,
                    item.sku.ifBlank { "-" },
                    typeArabic,
                    item.quantity,
                    item.unitPrice,
                    item.discount,
                    item.subtotal,
                    item.buyCost,
                    totalItemCost,
                    itemProfit,
                    sale.paymentMethod,
                    sale.userName.ifBlank { "مسؤول المبيعات" }
                )
            )
        }

        val sheet1 = ExcelSheetData("فواتير المبيعات", headersSheet1, rowsSheet1, colWidthsSheet1)
        val sheet2 = ExcelSheetData("تفاصيل بنود الفواتير", headersSheet2, rowsSheet2, colWidthsSheet2)

        writeMultiSheetXlsx(file, listOf(sheet1, sheet2))
        return file
    }
}
