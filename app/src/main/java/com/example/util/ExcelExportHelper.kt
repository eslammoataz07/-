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
 * Uses [com.example.util.excel.StreamingXlsxWorkbook] for true O(1) memory streaming output
 * while maintaining full compatibility with Microsoft Excel, Google Sheets, WPS Office,
 * Apple Numbers, and LibreOffice.
 */
object ExcelExportHelper {

    /**
     * Streams a multi-sheet .xlsx OpenXML zip file directly to disk using constant memory.
     */
    fun writeMultiSheetXlsx(
        file: File,
        sheets: List<ExcelSheetData>
    ) {
        if (sheets.isEmpty()) return
        val specs = sheets.map { sheet ->
            val textCols = sheet.headers.mapIndexedNotNull { idx, h ->
                val lower = h.lowercase(Locale.ROOT)
                if (lower.contains("باركود") || lower.contains("barcode") || lower.contains("sku") || lower.contains("هاتف") || lower.contains("واتساب")) {
                    idx
                } else null
            }.toSet()
            com.example.util.excel.StreamingSheetSpec(
                name = sheet.name,
                headers = sheet.headers,
                colWidths = sheet.colWidths,
                textColumnIndices = textCols,
                rightToLeft = true,
                freezeHeaderRow = true
            )
        }
        val totalRows = sheets.sumOf { it.rows.size }
        com.example.util.excel.StreamingXlsxWorkbook.open(
            file = file,
            sheetSpecs = specs,
            useSharedStrings = totalRows <= 5_000
        ).use { workbook ->
            for (sheetIdx in sheets.indices) {
                workbook.beginSheet(sheetIdx).use { rowWriter ->
                    for (row in sheets[sheetIdx].rows) {
                        rowWriter.writeRow(row)
                    }
                }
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
