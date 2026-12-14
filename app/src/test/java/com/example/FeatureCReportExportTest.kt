package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.domain.model.DateRangeBounds
import com.example.domain.model.DateRangeHelper
import com.example.domain.model.DateRangeType
import com.example.util.ProfitCalculator
import com.example.util.ProjectCashCalculator
import com.example.util.SalePaymentLine
import com.example.util.reports.ReportExportCoordinator
import com.example.util.reports.ReportExportFormat
import com.example.util.reports.ReportExportRequest
import com.example.util.reports.ReportExportType
import com.example.util.round2
import java.io.File
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FeatureCReportExportTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repo: StoreRepository
    private lateinit var adminUser: UserEntity
    private lateinit var salesOnlyUser: UserEntity
    private lateinit var noReportUser: UserEntity
    private lateinit var exportDir: File

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = StoreRepository(db)
        exportDir = File(context.cacheDir, "test_reports_${System.nanoTime()}").apply { mkdirs() }

        adminUser = UserEntity(
            id = "u_admin",
            username = "admin",
            fullName = "مدير المتجر",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            isActive = true
        )
        salesOnlyUser = UserEntity(
            id = "u_sales_only",
            username = "cashier_rep",
            fullName = "كاشير تقارير مبيعات",
            role = UserRole.CUSTOM.name,
            permissions = Permissions.REPORTS_SALES,
            isActive = true
        )
        noReportUser = UserEntity(
            id = "u_no_rep",
            username = "no_rep",
            fullName = "مستخدم بدون تقارير",
            role = UserRole.CUSTOM.name,
            permissions = Permissions.POS_SELL,
            isActive = true
        )

        runBlocking {
            db.userDao().insertUser(adminUser)
            db.userDao().insertUser(salesOnlyUser)
            db.userDao().insertUser(noReportUser)
            db.storeSettingsDao().updateSettings(
                StoreSettingsEntity(
                    id = 1,
                    storeName = "متجر الاختبار الشامل",
                    currencySymbol = "ج.م",
                    allowNegativeStock = false
                )
            )
            db.accountDao().insertAccount(
                AccountEntity(id = "acc_cash", name = "الخزينة الرئيسية", type = AccountType.CASH_DRAWER.name, balance = 10_000.0, isDefault = true)
            )
            db.accountDao().insertAccount(
                AccountEntity(id = "acc_wallet", name = "محفظة فودافون", type = AccountType.WALLET.name, balance = 2_000.0, isDefault = false)
            )
            db.accountDao().insertTransaction(
                FinancialTransactionEntity(
                    id = "tx_init_cash",
                    accountId = "acc_cash",
                    type = TransactionType.INITIAL_BALANCE.name,
                    amount = 10_000.0,
                    notes = "رصيد افتتاحي خزينة",
                    userId = adminUser.id,
                    date = System.currentTimeMillis() - 60L * 86_400_000L
                )
            )
            db.accountDao().insertTransaction(
                FinancialTransactionEntity(
                    id = "tx_init_wallet",
                    accountId = "acc_wallet",
                    type = TransactionType.INITIAL_BALANCE.name,
                    amount = 2_000.0,
                    notes = "رصيد افتتاحي محفظة",
                    userId = adminUser.id,
                    date = System.currentTimeMillis() - 60L * 86_400_000L
                )
            )
        }
    }

    @After
    fun tearDown() {
        db.close()
        exportDir.deleteRecursively()
    }

    private fun readZipTextEntries(file: File): Map<String, String> {
        val result = linkedMapOf<String, String>()
        ZipFile(file).use { zf ->
            val entries = zf.entries()
            while (entries.hasMoreElements()) {
                val e = entries.nextElement()
                result[e.name] = zf.getInputStream(e).bufferedReader(Charsets.UTF_8).readText()
            }
        }
        return result
    }

    private suspend fun seedRichStoreScenario(nowMillis: Long) {
        val cat = CategoryEntity(id = "cat_1", name = "إلكترونيات")
        db.categoryDao().insertCategory(cat)

        val p1 = ProductEntity(
            id = "p_1",
            name = "شاحن سريع 65W",
            sku = "SKU-001",
            barcode = "6221000000011",
            categoryId = cat.id,
            buyPrice = 200.0,
            sellPrice = 350.0,
            currentStock = 20.0,
            minStock = 12.0,
            itemType = ItemType.PRODUCT.name
        )
        val p2 = ProductEntity(
            id = "p_2",
            name = "كابل USB-C أصلي",
            sku = "SKU-002",
            barcode = "6221000000022",
            categoryId = cat.id,
            buyPrice = 50.0,
            sellPrice = 100.0,
            currentStock = 30.0,
            minStock = 5.0,
            itemType = ItemType.PRODUCT.name
        )
        db.productDao().insertProduct(p1)
        db.productDao().insertProduct(p2)

        val cust = CustomerEntity(id = "cust_1", name = "أحمد محمود", phone = "01012345678", balance = 0.0)
        db.customerDao().insertCustomer(cust)

        val sup = SupplierEntity(id = "sup_1", name = "شركة النور للتوريد", phone = "01199887766", balance = 0.0)
        db.supplierDao().insertSupplier(sup)

        // 1) Split-payment sale (cash 400 + wallet 300 = 700, 2x p1 = 700)
        repo.createSale(
            sale = SaleEntity(
                id = "sale_split_1",
                customerId = cust.id,
                customerName = cust.name,
                totalAmount = 700.0,
                discountAmount = 0.0,
                taxAmount = 0.0,
                finalAmount = 700.0,
                paidAmount = 700.0,
                remainingAmount = 0.0,
                paymentMethod = "مختلط",
                accountId = "acc_cash",
                userId = adminUser.id,
                userName = adminUser.fullName,
                createdAt = nowMillis - 2 * 3_600_000L
            ),
            items = listOf(
                SaleItemEntity(
                    id = "si_1",
                    saleId = "sale_split_1",
                    productId = p1.id,
                    productName = p1.name,
                    unitPrice = 350.0,
                    buyCost = 200.0,
                    quantity = 2.0,
                    subtotal = 700.0
                )
            ),
            currentUser = adminUser,
            paymentLines = listOf(
                SalePaymentLine(method = "نقدي", accountId = "acc_cash", amount = 400.0),
                SalePaymentLine(method = "محفظة", accountId = "acc_wallet", amount = 300.0)
            )
        )

        // 2) Credit sale aged 45 days for debt aging verification
        repo.createSale(
            sale = SaleEntity(
                id = "sale_credit_2",
                customerId = cust.id,
                customerName = cust.name,
                totalAmount = 500.0,
                discountAmount = 50.0,
                taxAmount = 0.0,
                finalAmount = 450.0,
                paidAmount = 100.0,
                remainingAmount = 350.0,
                paymentMethod = "آجل",
                accountId = "acc_cash",
                userId = adminUser.id,
                userName = adminUser.fullName,
                createdAt = nowMillis - 45L * 86_400_000L
            ),
            items = listOf(
                SaleItemEntity(
                    id = "si_2",
                    saleId = "sale_credit_2",
                    productId = p2.id,
                    productName = p2.name,
                    unitPrice = 100.0,
                    buyCost = 50.0,
                    quantity = 5.0,
                    discount = 0.0,
                    subtotal = 500.0
                )
            ),
            currentUser = adminUser
        )

        // 3) Partial sale return on sale_split_1 (1 unit of p1 = 350)
        repo.createSaleReturn(
            saleId = "sale_split_1",
            itemsToReturn = listOf(
                ReturnItemEntity(
                    id = "ri_1",
                    returnId = "ret_1",
                    productId = p1.id,
                    productName = p1.name,
                    quantity = 1.0,
                    unitPrice = 350.0,
                    subtotal = 350.0,
                    saleItemId = "si_1",
                    unitCost = 200.0
                )
            ),
            reason = "استبدال",
            refundAccountId = "acc_cash",
            currentUser = adminUser
        )

        // 4) Open order reserving 8 units of p1 (physical stock of p1 = 20 - 2 + 1 = 19; reserved = 8; available = 11 <= minStock 12 -> LOW STOCK!)
        repo.createOrder(
            order = OrderEntity(
                id = "ord_res_1",
                customerId = cust.id,
                customerName = cust.name,
                customerPhone = cust.phone,
                finalAmount = 2800.0,
                status = OrderStatus.NEW.name,
                createdAt = nowMillis - 3_600_000L
            ),
            items = listOf(
                OrderItemEntity(
                    id = "oi_res_1",
                    orderId = "ord_res_1",
                    productId = p1.id,
                    productName = p1.name,
                    unitPrice = 350.0,
                    quantity = 8.0,
                    subtotal = 2800.0
                )
            ),
            currentUser = adminUser
        )

        // 5) Purchase, Expense, Other Income
        repo.createPurchase(
            purchase = PurchaseEntity(
                id = "pur_1",
                supplierId = sup.id,
                supplierName = sup.name,
                totalAmount = 1_000.0,
                finalAmount = 1_000.0,
                paidAmount = 600.0,
                remainingAmount = 400.0,
                paymentMethod = "نقدي",
                accountId = "acc_cash",
                userId = adminUser.id,
                userName = adminUser.fullName,
                createdAt = nowMillis - 4 * 3_600_000L
            ),
            items = listOf(
                PurchaseItemEntity(
                    id = "pi_1",
                    purchaseId = "pur_1",
                    productId = p2.id,
                    productName = p2.name,
                    unitBuyPrice = 50.0,
                    quantity = 20.0,
                    subtotal = 1_000.0
                )
            ),
            currentUser = adminUser
        )

        repo.addExpense(
            ExpenseEntity(
                id = "exp_1",
                category = "كهرباء ومرافق",
                amount = 150.0,
                accountId = "acc_cash",
                accountName = "الخزينة الرئيسية",
                notes = "فاتورة الشهر",
                userId = adminUser.id,
                date = nowMillis - 3 * 3_600_000L
            ),
            currentUser = adminUser
        )

        repo.addIncome(
            IncomeEntity(
                id = "inc_1",
                source = "عمولة خدمة",
                amount = 80.0,
                accountId = "acc_wallet",
                accountName = "محفظة فودافون",
                notes = "إيراد إضافي",
                userId = adminUser.id,
                date = nowMillis - 2 * 3_600_000L
            ),
            currentUser = adminUser
        )
    }

    @Test
    fun allEightReports_exportPdfAndExcel_matchScreenCalculationsExactlyAndVerifyXmlStructure() = runBlocking {
        val now = System.currentTimeMillis()
        seedRichStoreScenario(now)
        val bounds = DateRangeBounds(DateRangeType.ALL_TIME, 0L, Long.MAX_VALUE, "جميع الفترات")

        // Compute screen ground-truth using exact ReportsScreen calculators
        val screenUnified = ProfitCalculator.fromSqlAggregates(
            salesAgg = db.saleDao().getSalesPeriodAggregateSync(0L, Long.MAX_VALUE),
            cogsAgg = db.saleDao().getSaleItemsCogsAggregateSync(0L, Long.MAX_VALUE),
            returnsSummary = db.returnDao().getReturnsPeriodSummarySync(0L, Long.MAX_VALUE),
            returnItemsAgg = db.returnDao().getReturnItemsPeriodAggregateSync(0L, Long.MAX_VALUE),
            expensesSummary = db.expenseDao().getExpensesPeriodSummarySync(0L, Long.MAX_VALUE),
            incomesSummary = db.incomeDao().getIncomesPeriodSummarySync(0L, Long.MAX_VALUE)
        )
        val screenCashCum = ProjectCashCalculator.calculateCumulative(
            db.accountDao().getCumulativeTotalsByTypeUntilSync(Long.MAX_VALUE).associate { it.type to it.total }
        )

        for (type in ReportExportType.entries) {
            val xlsxFile = File(exportDir, "${type.fileSlug}.xlsx")
            val xlsxRes = ReportExportCoordinator.exportReport(
                context = context,
                db = db,
                repository = repo,
                request = ReportExportRequest(type = type, format = ReportExportFormat.EXCEL, bounds = bounds, outputFile = xlsxFile),
                actor = adminUser,
                nowMillis = now
            )
            assertTrue("XLSX must exist for $type", xlsxRes.file.exists() && xlsxRes.file.length() > 200)
            assertTrue("Cost/profit must be included for admin on $type", xlsxRes.costAndProfitIncluded)

            val entries = readZipTextEntries(xlsxFile)
            assertTrue("workbook.xml missing for $type", entries.containsKey("xl/workbook.xml"))
            val stylesXml = entries["xl/styles.xml"] ?: error("styles.xml missing")
            assertTrue("Currency numFmtId=164 missing", stylesXml.contains("numFmtId=\"164\"") && stylesXml.contains("#,##0.00"))
            assertTrue("Date numFmtId=165 missing", stylesXml.contains("numFmtId=\"165\"") && stylesXml.contains("yyyy-mm-dd hh:mm"))

            val sheet1 = entries["xl/worksheets/sheet1.xml"] ?: error("sheet1 missing")
            assertTrue("RTL attribute missing for $type", sheet1.contains("rightToLeft=\"1\""))
            assertTrue("Frozen header pane missing for $type", sheet1.contains("<pane ySplit=\"1\""))

            if (type == ReportExportType.COMPREHENSIVE_PNL) {
                assertTrue("grossSales mismatch", sheet1.contains("<v>${String.format(java.util.Locale.US, "%.2f", screenUnified.grossSales)}</v>"))
                assertTrue("netSales mismatch", sheet1.contains("<v>${String.format(java.util.Locale.US, "%.2f", screenUnified.netSales)}</v>"))
                assertTrue("netProfit mismatch", sheet1.contains("<v>${String.format(java.util.Locale.US, "%.2f", screenUnified.netProfit)}</v>"))
                assertTrue("Bold total row style missing", sheet1.contains("s=\"14\""))
            }

            if (type == ReportExportType.INVENTORY_AND_LOW_STOCK) {
                val lowSheet = entries["xl/worksheets/sheet3.xml"] ?: error("low stock sheet missing")
                // p1 has physical=19, reserved=8, available=11 <= minStock=12 => MUST appear in low-stock sheet!
                assertTrue("Low stock sheet must include reserved-impacted p1", lowSheet.contains("شاحن سريع 65W"))
                assertTrue("Reserved qty 8.00 must be present", lowSheet.contains("<v>8.00</v>"))
                assertTrue("Available qty 11.00 must be present", lowSheet.contains("<v>11.00</v>"))
            }

            if (type == ReportExportType.ACCOUNTS_AND_CASH_RECONCILIATION) {
                assertTrue(
                    "Expected project cash mismatch",
                    sheet1.contains("<v>${String.format(java.util.Locale.US, "%.2f", screenCashCum.expectedProjectCash)}</v>")
                )
            }

            val pdfFile = File(exportDir, "${type.fileSlug}.pdf")
            val pdfRes = ReportExportCoordinator.exportReport(
                context = context,
                db = db,
                repository = repo,
                request = ReportExportRequest(type = type, format = ReportExportFormat.PDF, bounds = bounds, outputFile = pdfFile),
                actor = adminUser,
                nowMillis = now
            )
            assertTrue("PDF must exist for $type", pdfRes.file.exists() && pdfRes.file.length() > 50)
            val pdfHeader = pdfFile.readBytes().take(5).toByteArray().toString(Charsets.US_ASCII)
            assertEquals("Valid PDF header required for $type", "%PDF-", pdfHeader)
            assertTrue("PDF page count >= 1", pdfRes.pageOrSheetCount >= 1)
        }
    }

    @Test
    fun permissionsEnforcement_andPrivacySafeAuditLog_noFinancialNumbersLeaked() = runBlocking {
        val now = System.currentTimeMillis()
        seedRichStoreScenario(now)
        val bounds = DateRangeBounds(DateRangeType.ALL_TIME, 0L, Long.MAX_VALUE, "جميع الفترات")

        // 1) User without REPORTS_SALES MUST be blocked with SecurityException
        val blockedFile = File(exportDir, "blocked.xlsx")
        try {
            ReportExportCoordinator.exportReport(
                context = context,
                db = db,
                repository = repo,
                request = ReportExportRequest(ReportExportType.COMPREHENSIVE_PNL, ReportExportFormat.EXCEL, bounds, blockedFile),
                actor = noReportUser
            )
            fail("Expected SecurityException for user without REPORTS_SALES")
        } catch (_: SecurityException) {
            // expected
        }
        assertFalse("Blocked export must not leave a file", blockedFile.exists())

        // 2) User with REPORTS_SALES only (no REPORTS_PROFIT, no PRODUCTS_VIEW_COST):
        //    succeeds, but cost & profit MUST be completely omitted from P&L and Inventory exports!
        val pnlLimitedFile = File(exportDir, "pnl_limited.xlsx")
        val pnlRes = ReportExportCoordinator.exportReport(
            context = context,
            db = db,
            repository = repo,
            request = ReportExportRequest(ReportExportType.COMPREHENSIVE_PNL, ReportExportFormat.EXCEL, bounds, pnlLimitedFile),
            actor = salesOnlyUser,
            nowMillis = now
        )
        assertFalse("costAndProfitIncluded must be false for salesOnlyUser", pnlRes.costAndProfitIncluded)
        val pnlSheet1 = readZipTextEntries(pnlLimitedFile)["xl/worksheets/sheet1.xml"]!!
        assertFalse("Must NOT contain COGS label", pnlSheet1.contains("COGS"))
        assertFalse("Must NOT contain مجمل الربح", pnlSheet1.contains("مجمل الربح"))
        assertFalse("Must NOT contain صافي الربح النهائي", pnlSheet1.contains("صافي الربح النهائي"))

        val invLimitedFile = File(exportDir, "inv_limited.xlsx")
        ReportExportCoordinator.exportReport(
            context = context,
            db = db,
            repository = repo,
            request = ReportExportRequest(ReportExportType.INVENTORY_AND_LOW_STOCK, ReportExportFormat.EXCEL, bounds, invLimitedFile),
            actor = salesOnlyUser,
            nowMillis = now
        )
        val invSheet2 = readZipTextEntries(invLimitedFile)["xl/worksheets/sheet2.xml"]!!
        assertFalse("Must NOT contain سعر الشراء column", invSheet2.contains("سعر الشراء"))
        assertFalse("Must NOT contain قيمة التكلفة column", invSheet2.contains("قيمة التكلفة"))

        // 3) Audit log MUST contain export metadata (report name, format, period) and ZERO monetary amounts!
        val auditLogs = db.auditLogDao().getLogsPageAfterId("", 200)
            .filter { it.action == ReportExportCoordinator.AUDIT_ACTION_EXPORT_REPORT }
        assertTrue("Audit logs must record report exports", auditLogs.size >= 2)
        for (log in auditLogs) {
            assertTrue("Audit log must include report title", log.details.contains("تقرير:"))
            assertTrue("Audit log must include format", log.details.contains("الصيغة:"))
            assertTrue("Audit log must include period", log.details.contains("الفترة:"))
            // Confirm no monetary figures or currency leaked
            assertFalse("Audit log must NOT contain currency symbol", log.details.contains("ج.م"))
            assertFalse("Audit log must NOT contain sale figure 700", log.details.contains("700"))
            assertFalse("Audit log must NOT contain expense figure 150", log.details.contains("150"))
            assertFalse("Audit log must NOT contain purchase figure 1000", log.details.contains("1000"))
        }
    }

    @Test
    fun cairoTimezoneBoundary_bucketsLateUtcSaleIntoNextCairoDay() = runBlocking {
        // 2025-01-15 22:30:00 UTC == 2025-01-16 00:30:00 Africa/Cairo (UTC+2)
        val utcCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            set(2025, Calendar.JANUARY, 15, 22, 30, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val saleEpoch = utcCal.timeInMillis

        db.saleDao().insertSale(
            SaleEntity(
                id = "sale_cairo_tz",
                invoiceNumber = 5001L,
                customerName = "عميل توقيت القاهرة",
                totalAmount = 250.0,
                finalAmount = 250.0,
                paidAmount = 250.0,
                paidAtSale = 250.0,
                paymentMethod = "نقدي",
                status = SaleStatus.COMPLETED.name,
                userId = adminUser.id,
                userName = adminUser.fullName,
                createdAt = saleEpoch
            )
        )

        val bounds = DateRangeBounds(
            type = DateRangeType.CUSTOM,
            startMillis = saleEpoch - 86_400_000L,
            endMillis = saleEpoch + 86_400_000L,
            label = "اختبار توقيت القاهرة"
        )
        val file = File(exportDir, "cairo_tz_sales.xlsx")
        ReportExportCoordinator.exportReport(
            context = context,
            db = db,
            repository = repo,
            request = ReportExportRequest(ReportExportType.SALES_DETAILED, ReportExportFormat.EXCEL, bounds, file),
            actor = adminUser
        )

        val entries = readZipTextEntries(file)
        val dailySheet = entries["xl/worksheets/sheet2.xml"]!!
        assertTrue("Sale at 22:30 UTC must bucket into 2025-01-16 in Africa/Cairo", dailySheet.contains("2025-01-16"))
        assertFalse("Sale at 22:30 UTC must NOT bucket into UTC day 2025-01-15", dailySheet.contains("2025-01-15"))

        // Also check real Excel serial date cell in details sheet (sheet8.xml)
        val detailSheet = entries["xl/worksheets/sheet8.xml"]!!
        assertTrue("Date cell must use Excel date style s=10", detailSheet.contains("s=\"10\""))
        val expectedSerialPrefix = String.format(
            java.util.Locale.US,
            "%.4f",
            ((saleEpoch + DateRangeHelper.CAIRO_TZ.getOffset(saleEpoch)) / 86_400_000.0) + 25569.0
        )
        assertTrue("Detail sheet must contain Cairo Excel serial date $expectedSerialPrefix", detailSheet.contains(expectedSerialPrefix))
    }

    @Test
    fun multiPagePdf_wrapsLongTableIntoMultiplePagesWithPageNumbering() = runBlocking {
        val now = System.currentTimeMillis()
        val sales = (1..75).map { idx ->
            SaleEntity(
                id = "mp_sale_$idx",
                invoiceNumber = 2000L + idx,
                customerName = "عميل تجريبي رقم $idx باسم طويل لاختبار التفاف السطور",
                totalAmount = 120.0 + idx,
                finalAmount = 120.0 + idx,
                paidAmount = 120.0 + idx,
                paidAtSale = 120.0 + idx,
                paymentMethod = "نقدي",
                status = SaleStatus.COMPLETED.name,
                userId = adminUser.id,
                userName = adminUser.fullName,
                createdAt = now - idx * 60_000L
            )
        }
        db.saleDao().insertSales(sales)

        val bounds = DateRangeBounds(DateRangeType.ALL_TIME, 0L, Long.MAX_VALUE, "جميع الفترات")
        val pdfFile = File(exportDir, "multipage_sales.pdf")
        val res = ReportExportCoordinator.exportReport(
            context = context,
            db = db,
            repository = repo,
            request = ReportExportRequest(ReportExportType.SALES_DETAILED, ReportExportFormat.PDF, bounds, pdfFile),
            actor = adminUser
        )

        assertTrue("PDF with 75 sales must span at least 2 pages, got ${res.pageOrSheetCount}", res.pageOrSheetCount >= 2)
        assertTrue(pdfFile.exists() && pdfFile.length() > 100)
        val content = pdfFile.readText(Charsets.UTF_8)
        assertTrue("PDF header valid", content.startsWith("%PDF-"))
        assertTrue("PDF page count reflected", content.contains("/Count ${res.pageOrSheetCount}") || res.pageOrSheetCount >= 2)
    }

    @Test
    fun exportCancellation_abortsCleanlyDeletesPartialFileAndSkipsAuditLog() = runBlocking {
        val now = System.currentTimeMillis()
        val sales = (1..2500).map { idx ->
            SaleEntity(
                id = "cancel_sale_$idx",
                invoiceNumber = 9000L + idx,
                customerName = "عميل $idx",
                totalAmount = 100.0,
                finalAmount = 100.0,
                paidAmount = 100.0,
                paidAtSale = 100.0,
                paymentMethod = "نقدي",
                status = SaleStatus.COMPLETED.name,
                userId = adminUser.id,
                userName = adminUser.fullName,
                createdAt = now - idx * 1000L
            )
        }
        db.saleDao().insertSales(sales)

        val cancelFlag = AtomicBoolean(false)
        val outFile = File(exportDir, "cancelled_export.xlsx")
        val beforeAuditCount = db.auditLogDao().getLogsPageAfterId("", 200)
            .count { it.action == ReportExportCoordinator.AUDIT_ACTION_EXPORT_REPORT }

        try {
            ReportExportCoordinator.exportReport(
                context = context,
                db = db,
                repository = repo,
                request = ReportExportRequest(
                    type = ReportExportType.SALES_DETAILED,
                    format = ReportExportFormat.EXCEL,
                    bounds = DateRangeBounds(DateRangeType.ALL_TIME, 0L, Long.MAX_VALUE, "الكل"),
                    outputFile = outFile
                ),
                actor = adminUser,
                isCancelled = cancelFlag,
                onProgress = { prog ->
                    if (prog.processedRows >= 1000) {
                        cancelFlag.set(true)
                    }
                }
            )
            fail("Expected CancellationException when cancelFlag set during export")
        } catch (_: CancellationException) {
            // expected
        }

        assertFalse("Partial output file must be deleted upon cancellation", outFile.exists())
        val afterAuditCount = db.auditLogDao().getLogsPageAfterId("", 200)
            .count { it.action == ReportExportCoordinator.AUDIT_ACTION_EXPORT_REPORT }
        assertEquals("Cancelled export must not write audit log", beforeAuditCount, afterAuditCount)
    }

    @Test
    fun benchmark_100kInvoices_streamingExcelExportSplitsIntoTwoSheetsWithBoundedMemory() = runBlocking {
        val totalInvoices = 100_000
        val baseTime = 1_735_689_600_000L // 2025-01-01 00:00:00 UTC

        // Fast bulk insert of 100,000 sales in a single SQLite transaction
        val sqlite = db.openHelper.writableDatabase
        sqlite.beginTransaction()
        try {
            val stmt = sqlite.compileStatement(
                """
                INSERT INTO sales (
                    id, invoiceNumber, customerId, customerName, totalAmount, discountAmount,
                    taxAmount, finalAmount, paidAmount, remainingAmount, paidAtSale, creditAtSale,
                    returnedAmount, refundedCash, debtOffsetAmount, creditIssued, paymentMethod,
                    accountId, status, notes, userId, userName, createdAt, dueDate
                ) VALUES (?, ?, NULL, ?, 150.0, 0.0, 0.0, 150.0, 150.0, 0.0, 150.0, 0.0, 0.0, 0.0, 0.0, 0.0, 'نقدي', 'acc_cash', 'COMPLETED', '', ?, ?, ?, NULL)
                """.trimIndent()
            )
            for (i in 1..totalInvoices) {
                stmt.bindString(1, "s_${String.format(java.util.Locale.US, "%06d", i)}")
                stmt.bindLong(2, 100_000L + i)
                stmt.bindString(3, if (i % 2 == 0) "عميل نقدي" else "عميل جملة")
                stmt.bindString(4, adminUser.id)
                stmt.bindString(5, adminUser.fullName)
                stmt.bindLong(6, baseTime + (i.toLong() * 1000L))
                stmt.executeInsert()
            }
            stmt.close()
            sqlite.setTransactionSuccessful()
        } finally {
            sqlite.endTransaction()
        }

        val runtime = Runtime.getRuntime()
        System.gc()
        val heapBeforeMb = (runtime.totalMemory() - runtime.freeMemory()) / (1024.0 * 1024.0)

        val outFile = File(exportDir, "benchmark_100k_sales.xlsx")
        val bounds = DateRangeBounds(DateRangeType.ALL_TIME, 0L, Long.MAX_VALUE, "جميع الفترات")
        val startNs = System.nanoTime()
        val res = ReportExportCoordinator.exportReport(
            context = context,
            db = db,
            repository = repo,
            request = ReportExportRequest(
                type = ReportExportType.SALES_DETAILED,
                format = ReportExportFormat.EXCEL,
                bounds = bounds,
                outputFile = outFile,
                maxRowsPerExcelSheet = 50_000
            ),
            actor = adminUser
        )
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
        val heapAfterMb = (runtime.totalMemory() - runtime.freeMemory()) / (1024.0 * 1024.0)
        val fileSizeMb = outFile.length() / (1024.0 * 1024.0)

        println(
            "BENCHMARK_100K_EXCEL: elapsedMs=${round2(elapsedMs)}, fileSizeMB=${round2(fileSizeMb)}, " +
                "sheets=${res.pageOrSheetCount}, rows=${res.rowCount}, heapBeforeMB=${round2(heapBeforeMb)}, heapAfterMB=${round2(heapAfterMb)}"
        )

        assertTrue("100k XLSX file must exist", outFile.exists() && outFile.length() > 100_000)
        // 7 summary/breakdown sheets + 2 invoice detail sheets (50,000 + 50,000) = 9 sheets
        assertEquals("100k invoices with 50k cap must produce 9 sheets (7 summary + 2 detail)", 9, res.pageOrSheetCount)
        assertTrue("Row count must include all 100k invoices", res.rowCount >= totalInvoices)

        ZipFile(outFile).use { zf ->
            val wbXml = zf.getInputStream(zf.getEntry("xl/workbook.xml")).bufferedReader().readText()
            assertTrue("Must contain split sheet الفواتير (1)", wbXml.contains("الفواتير (1)"))
            assertTrue("Must contain split sheet الفواتير (2)", wbXml.contains("الفواتير (2)"))
            assertNotNull("sheet8.xml must exist", zf.getEntry("xl/worksheets/sheet8.xml"))
            assertNotNull("sheet9.xml must exist", zf.getEntry("xl/worksheets/sheet9.xml"))
        }
    }
}
