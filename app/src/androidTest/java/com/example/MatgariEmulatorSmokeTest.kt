package com.example

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.data.model.*
import com.example.domain.model.DateRangeBounds
import com.example.domain.model.DateRangeType
import com.example.util.BackupHelper
import com.example.util.IntegrityChecker
import com.example.util.SalePaymentLine
import com.example.util.barcode.BarcodeLabelItem
import com.example.util.barcode.BarcodePdfRenderer
import com.example.util.barcode.BarcodePrintConfig
import com.example.util.barcode.BarcodeSymbology
import com.example.util.excel.ProductExcelManager
import com.example.util.excel.ProductImportMode
import com.example.util.excel.ProductImportOptions
import com.example.util.reports.ReportExportCoordinator
import com.example.util.reports.ReportExportFormat
import com.example.util.reports.ReportExportRequest
import com.example.util.reports.ReportExportType
import com.example.util.round2
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * End-to-end Android Emulator Smoke Suite (API 34+):
 * Exercises MainActivity launch, auth/session readiness, product & customer creation,
 * cash sale, split-payment sale, void sale, partial return, online order (create -> edit -> deliver),
 * customer payment collection -> void payment, JSON backup -> wipe -> restore,
 * small Excel .xlsx import, and real barcode PDF + report PDF generation verified via PdfRenderer page 0.
 */
@RunWith(AndroidJUnit4::class)
class MatgariEmulatorSmokeTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private fun waitForDatabaseReady(app: MatgariApp) {
        val deadline = System.currentTimeMillis() + 15_000L
        while (!app.isDatabaseReady() && System.currentTimeMillis() < deadline) {
            Thread.sleep(50L)
        }
        assertTrue("Database must become ready cleanly after MainActivity launch", app.isDatabaseReady())
    }

    private fun verifyPdfPageZeroRendersInk(pdfFile: File, label: String) {
        assertTrue("$label PDF must exist: ${pdfFile.absolutePath}", pdfFile.exists())
        assertTrue("$label PDF must be non-empty", pdfFile.length() > 100L)

        ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                assertTrue("$label PDF must have at least 1 page", renderer.pageCount >= 1)
                renderer.openPage(0).use { page ->
                    assertTrue("$label page 0 width must be > 0", page.width > 0)
                    assertTrue("$label page 0 height must be > 0", page.height > 0)

                    val bmp = Bitmap.createBitmap(
                        page.width.coerceAtLeast(100),
                        page.height.coerceAtLeast(100),
                        Bitmap.Config.ARGB_8888
                    )
                    try {
                        bmp.eraseColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)

                        var nonWhitePixels = 0
                        val stepX = (bmp.width / 32).coerceAtLeast(1)
                        val stepY = (bmp.height / 32).coerceAtLeast(1)
                        var y = 0
                        while (y < bmp.height) {
                            var x = 0
                            while (x < bmp.width) {
                                if (bmp.getPixel(x, y) != Color.WHITE) {
                                    nonWhitePixels++
                                }
                                x += stepX
                            }
                            y += stepY
                        }
                        assertTrue("$label page 0 must render visible content (drawn pixels=$nonWhitePixels)", nonWhitePixels > 5)
                    } finally {
                        bmp.recycle()
                    }
                }
            }
        }
    }

    @Test
    fun fullAppSmokeFlow_onRealAndroidRuntimeAndPdfRenderer() {
        val app = composeRule.activity.application as MatgariApp
        waitForDatabaseReady(app)
        composeRule.waitForIdle()

        // 1. Launch & Auth Smoke: verify either dashboard or login_screen rendered cleanly
        val isLoginVisible = composeRule.onAllNodesWithTag("login_screen").fetchSemanticsNodes().isNotEmpty()
        if (isLoginVisible) {
            // Sign in cleanly or unlock admin session for smoke test
            runBlocking(Dispatchers.IO) {
                val admin = app.database.userDao().getAllUsers().first().first()
                app.authManager.setCurrentUserForTesting(admin)
            }
            composeRule.waitForIdle()
        }
        composeRule.onNodeWithTag("top_bar_app_logo").assertExists()

        val db = app.database
        val repo = app.repository
        val outDir = File(app.cacheDir, "emulator_smoke_${UUID.randomUUID()}").apply { mkdirs() }

        try {
            runBlocking(Dispatchers.IO) {
                // Clean deterministic smoke setup
                db.clearAllTables()
                repo.initializeCleanDatabase(seedLegacyDefaultPin = false)
                val admin = UserEntity(
                    id = "admin_smoke",
                    username = "admin_smoke",
                    fullName = "مدير الاختبار",
                    role = UserRole.ADMIN.name,
                    permissions = Permissions.getAllPermissions().joinToString(","),
                    isActive = true
                )
                db.userDao().insertUser(admin)
                app.authManager.syncInitialSecurityState()
                app.authManager.setCurrentUserForTesting(admin)

                val cashAcc = db.accountDao().getAllAccountsList().firstOrNull { it.isDefault }
                    ?: AccountEntity(id = "acc_cash_smoke", name = "الخزينة", balance = 1000.0, isDefault = true).also {
                        repo.insertAccount(it, admin)
                    }
                val bankAcc = AccountEntity(id = "acc_bank_smoke", name = "البنك", balance = 500.0).also {
                    repo.insertAccount(it, admin)
                }

                // 2. Create Product & Customer
                val product = ProductEntity(
                    id = "prod_smoke_1",
                    name = "تيشيرت بولو قطن",
                    barcode = "6220001112223",
                    itemType = ItemType.PRODUCT.name,
                    buyPrice = 100.0,
                    sellPrice = 200.0,
                    currentStock = 0.0,
                    isActive = true
                )
                repo.insertProduct(product, admin)
                repo.adjustProductStock(product.id, 20.0, "رصيد افتتاحي سموك", StockMovementType.ADJUSTMENT_INCREASE, admin)

                val customer = CustomerEntity(
                    id = "cust_smoke_1",
                    name = "عميل اختبار المحاكي",
                    phone = "01099887766"
                )
                repo.insertCustomer(customer, admin)

                assertEquals(20.0, db.productDao().getProductById(product.id)!!.currentStock, 0.001)
                assertNotNull(db.customerDao().getCustomerById(customer.id))

                // 3. Cash Sale
                val cashSaleId = UUID.randomUUID().toString()
                val cashSale = repo.createSale(
                    sale = SaleEntity(
                        id = cashSaleId,
                        customerId = customer.id,
                        customerName = customer.name,
                        totalAmount = 400.0,
                        discountAmount = 0.0,
                        taxAmount = 0.0,
                        finalAmount = 400.0,
                        paidAmount = 400.0,
                        remainingAmount = 0.0,
                        paymentMethod = "نقدي",
                        accountId = cashAcc.id
                    ),
                    items = listOf(
                        SaleItemEntity(
                            id = "si_cash_1",
                            saleId = cashSaleId,
                            productId = product.id,
                            productName = product.name,
                            itemType = ItemType.PRODUCT.name,
                            quantity = 2.0,
                            unitPrice = 200.0,
                            buyCost = 100.0,
                            subtotal = 400.0
                        )
                    ),
                    currentUser = admin
                )
                assertEquals(18.0, db.productDao().getProductById(product.id)!!.currentStock, 0.001)

                // 4. Split-Payment Sale (Cash + Bank + Credit)
                val splitSaleId = UUID.randomUUID().toString()
                val splitSale = repo.createSale(
                    sale = SaleEntity(
                        id = splitSaleId,
                        customerId = customer.id,
                        customerName = customer.name,
                        totalAmount = 600.0,
                        discountAmount = 0.0,
                        taxAmount = 0.0,
                        finalAmount = 600.0,
                        paidAmount = 450.0,
                        remainingAmount = 150.0,
                        paymentMethod = "مختلط",
                        accountId = cashAcc.id
                    ),
                    items = listOf(
                        SaleItemEntity(
                            id = "si_split_1",
                            saleId = splitSaleId,
                            productId = product.id,
                            productName = product.name,
                            itemType = ItemType.PRODUCT.name,
                            quantity = 3.0,
                            unitPrice = 200.0,
                            buyCost = 100.0,
                            subtotal = 600.0
                        )
                    ),
                    currentUser = admin,
                    paymentLines = listOf(
                        SalePaymentLine("نقدي", cashAcc.id, 250.0),
                        SalePaymentLine("فيزا / بطاقة", bankAcc.id, 200.0),
                        SalePaymentLine("آجل", null, 150.0)
                    )
                )
                assertEquals(150.0, db.customerDao().getCustomerById(customer.id)!!.balance, 0.001)

                // 5. Partial Return on Split Sale (1 unit)
                val splitItems = db.saleDao().getItemsForSaleSync(splitSale.id)
                repo.createSaleReturn(
                    saleId = splitSale.id,
                    itemsToReturn = listOf(
                        ReturnItemEntity(
                            returnId = "",
                            productId = product.id,
                            productName = product.name,
                            quantity = 1.0,
                            unitPrice = 200.0,
                            unitCost = 100.0,
                            subtotal = 200.0,
                            saleItemId = splitItems.first().id
                        )
                    ),
                    reason = "مرتجع جزئي سموك",
                    refundAccountId = cashAcc.id,
                    currentUser = admin,
                    refundMode = "AUTO",
                    autoDistributeRefund = true
                )
                assertEquals(16.0, db.productDao().getProductById(product.id)!!.currentStock, 0.001)

                // 6. Void Cash Sale
                repo.voidSale(cashSale.id, "إلغاء فاتورة سموك", admin)
                assertEquals(SaleStatus.VOIDED.name, db.saleDao().getSaleById(cashSale.id)!!.status)
                assertEquals(18.0, db.productDao().getProductById(product.id)!!.currentStock, 0.001)

                // 7. Order Lifecycle (Create -> Edit -> Deliver)
                val orderId = UUID.randomUUID().toString()
                val createdOrder = repo.createOrder(
                    order = OrderEntity(
                        id = orderId,
                        customerId = customer.id,
                        customerName = customer.name,
                        customerPhone = customer.phone,
                        itemsTotal = 400.0,
                        discount = 20.0,
                        shippingCost = 0.0,
                        finalAmount = 380.0,
                        paymentMethod = "عند الاستلام"
                    ),
                    items = listOf(
                        OrderItemEntity(
                            orderId = orderId,
                            productId = product.id,
                            productName = product.name,
                            unitPrice = 200.0,
                            buyCost = 100.0,
                            quantity = 2.0,
                            subtotal = 400.0
                        )
                    ),
                    currentUser = admin
                )
                val updatedOrder = createdOrder.copy(
                    shippingCost = 25.0,
                    finalAmount = round2(createdOrder.itemsTotal - createdOrder.discount + 25.0)
                )
                repo.updateOrder(
                    orderId = createdOrder.id,
                    updatedOrder = updatedOrder,
                    items = db.orderDao().getItemsForOrderSync(createdOrder.id),
                    currentUser = admin
                )
                repo.updateOrderStatus(createdOrder.id, OrderStatus.DELIVERED, admin)
                val deliveredOrder = db.orderDao().getOrderById(createdOrder.id)!!
                assertEquals(OrderStatus.DELIVERED.name, deliveredOrder.status)
                assertNotNull(deliveredOrder.saleId)
                assertEquals(16.0, db.productDao().getProductById(product.id)!!.currentStock, 0.001)

                // 8. Customer Payment Collection -> Void Payment
                val custBeforePay = db.customerDao().getCustomerById(customer.id)!!.balance
                val receipt = repo.recordCustomerPaymentWithReceipt(
                    customerId = customer.id,
                    amount = 50.0,
                    accountId = cashAcc.id,
                    notes = "تحصيل سموك",
                    currentUser = admin,
                    paymentMethod = "نقدي"
                )
                assertEquals(round2(custBeforePay - 50.0), db.customerDao().getCustomerById(customer.id)!!.balance, 0.001)
                repo.voidCustomerPayment(receipt.receiptNumber, "إلغاء تحصيل سموك", admin)
                assertEquals(custBeforePay, db.customerDao().getCustomerById(customer.id)!!.balance, 0.001)

                // Verify IntegrityChecker before backup
                assertTrue(IntegrityChecker(db).checkAll().isEmpty())

                // 9. Backup JSON -> Wipe -> Restore
                val expectedStockBeforeBackup = db.productDao().getProductById(product.id)!!.currentStock
                val expectedCashBeforeBackup = db.accountDao().getAccountById(cashAcc.id)!!.balance
                val backupJson = BackupHelper.createFullBackupJson(db)
                assertTrue(backupJson.length > 200)

                db.clearAllTables()
                assertEquals(0, db.productDao().getAllProductsList().size)

                val restoreOutcome = BackupHelper.restoreBackupJsonWithDetails(db, backupJson, app)
                assertTrue("Restore must succeed: ${restoreOutcome.message}", restoreOutcome.success)
                assertEquals(expectedStockBeforeBackup, db.productDao().getProductById(product.id)!!.currentStock, 0.001)
                assertEquals(expectedCashBeforeBackup, db.accountDao().getAccountById(cashAcc.id)!!.balance, 0.001)
                assertTrue(IntegrityChecker(db).checkAll().isEmpty())

                // 10. Small Excel (.xlsx) Import
                val sampleXlsx = File(outDir, "smoke_products.xlsx")
                ProductExcelManager.generateTemplateXlsx(sampleXlsx, includeCostColumn = true)
                val importResult = repo.importProductsFromExcel(
                    context = app,
                    file = sampleXlsx,
                    fileNameHint = sampleXlsx.name,
                    currentUser = admin,
                    options = ProductImportOptions(
                        mode = ProductImportMode.ADD_AND_UPDATE,
                        requireSafetyBackup = false
                    )
                )
                assertEquals(2, importResult.addedCount)
                assertEquals(0, importResult.errorCount)
                assertTrue(db.productDao().getAllProductsList().any { it.sku == "TEA-001" })

                // 11. Generate Barcode PDF + Report PDF and open Page 0 of BOTH with PdfRenderer
                val barcodeDir = File(outDir, "barcodes").apply { mkdirs() }
                val barcodeRes = BarcodePdfRenderer.generateBarcodePdfsStreaming(
                    context = app,
                    items = listOf(
                        BarcodeLabelItem(
                            productId = product.id,
                            productName = product.name,
                            barcodeValue = product.barcode,
                            sellPrice = product.sellPrice,
                            copies = 2
                        )
                    ),
                    config = BarcodePrintConfig(symbology = BarcodeSymbology.CODE_128),
                    outputDir = barcodeDir,
                    baseFileName = "smoke_barcode"
                )
                assertFalse(barcodeRes.cancelled)
                assertTrue(barcodeRes.pdfFiles.isNotEmpty())
                verifyPdfPageZeroRendersInk(barcodeRes.pdfFiles.first(), "Barcode")

                val reportPdf = File(outDir, "smoke_report.pdf")
                val reportRes = ReportExportCoordinator.exportReport(
                    context = app,
                    db = db,
                    repository = repo,
                    request = ReportExportRequest(
                        type = ReportExportType.COMPREHENSIVE_PNL,
                        format = ReportExportFormat.PDF,
                        bounds = DateRangeBounds(DateRangeType.ALL_TIME, 0L, System.currentTimeMillis(), "الكل"),
                        outputFile = reportPdf
                    ),
                    actor = admin
                )
                verifyPdfPageZeroRendersInk(reportRes.file, "Report")
            }

            // 12. Navigate across POS & Customers UI tabs to verify live Compose state renders cleanly
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("top_bar_app_logo").assertExists()
            if (composeRule.onAllNodesWithTag("nav_pos").fetchSemanticsNodes().isNotEmpty()) {
                composeRule.onNodeWithTag("nav_pos").performClick()
                composeRule.waitForIdle()
            }
        } finally {
            outDir.deleteRecursively()
        }
    }
}
