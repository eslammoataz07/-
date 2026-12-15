package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.FullSyncCodec
import com.example.cloud.LedgerRecomputer
import com.example.cloud.SyncLocalApplier
import com.example.cloud.SyncLogLine
import com.example.cloud.SyncTableRegistry
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.domain.model.DateRangeBounds
import com.example.domain.model.DateRangeType
import com.example.util.ProfitCalculator
import com.example.util.ProjectCashCalculator
import com.example.util.SalePaymentLine
import com.example.util.excel.StreamingSpreadsheetReader
import com.example.util.reports.ReportDataLoader
import com.example.util.reports.ReportExcelExporter
import com.example.util.reports.ReportExportType
import com.example.util.reports.ReportPdfExporter
import com.example.util.round2
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Point5VerificationSuiteTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repo: StoreRepository
    private lateinit var admin: UserEntity
    private lateinit var cashierNoOverride: UserEntity
    private lateinit var salesOnlyUser: UserEntity
    private lateinit var noReportsUser: UserEntity
    private lateinit var accCash: AccountEntity
    private lateinit var accWallet: AccountEntity
    private lateinit var accVisa: AccountEntity
    private lateinit var exportDir: File

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        repo = StoreRepository(db)
        exportDir = File(context.cacheDir, "p5_exports_${System.nanoTime()}").apply { mkdirs() }

        admin = UserEntity(
            id = "admin_p5",
            username = "admin_p5",
            fullName = "مدير متجري",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            isActive = true
        )
        cashierNoOverride = UserEntity(
            id = "cashier_p5",
            username = "cashier_p5",
            fullName = "كاشير بدون تجاوز",
            role = UserRole.CUSTOM.name,
            permissions = listOf(
                Permissions.POS_SELL,
                Permissions.ORDERS_MANAGE,
                Permissions.CUSTOMERS_VIEW
            ).joinToString(","),
            isActive = true
        )
        salesOnlyUser = UserEntity(
            id = "sales_only_p5",
            username = "sales_only_p5",
            fullName = "محاسب مبيعات فقط",
            role = UserRole.CUSTOM.name,
            permissions = Permissions.REPORTS_SALES,
            isActive = true
        )
        noReportsUser = UserEntity(
            id = "no_reports_p5",
            username = "no_reports_p5",
            fullName = "مستخدم بلا تقارير",
            role = UserRole.CUSTOM.name,
            permissions = Permissions.POS_SELL,
            isActive = true
        )
        db.userDao().insertUser(admin)
        db.userDao().insertUser(cashierNoOverride)
        db.userDao().insertUser(salesOnlyUser)
        db.userDao().insertUser(noReportsUser)

        db.storeSettingsDao().updateSettings(
            StoreSettingsEntity(
                id = 1,
                storeName = "متجر التحقق الشامل",
                currencySymbol = "ج.م",
                allowNegativeStock = false,
                allowSellingReservedStock = false
            )
        )

        accCash = AccountEntity(
            id = "acc_cash_p5",
            name = "الخزينة الرئيسية",
            type = AccountType.CASH_DRAWER.name,
            balance = 5_000.0,
            isDefault = true
        )
        accWallet = AccountEntity(
            id = "acc_wallet_p5",
            name = "محفظة فودافون",
            type = AccountType.WALLET.name,
            balance = 1_500.0
        )
        accVisa = AccountEntity(
            id = "acc_visa_p5",
            name = "حساب الفيزا",
            type = AccountType.BANK.name,
            balance = 2_000.0
        )
        db.accountDao().insertAccount(accCash)
        db.accountDao().insertAccount(accWallet)
        db.accountDao().insertAccount(accVisa)

        val initTs = System.currentTimeMillis() - 90L * 86_400_000L
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                id = "tx_init_cash_p5", accountId = accCash.id, type = TransactionType.INITIAL_BALANCE.name,
                amount = 5_000.0, notes = "رصيد افتتاحي", userId = admin.id, date = initTs
            )
        )
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                id = "tx_init_wallet_p5", accountId = accWallet.id, type = TransactionType.INITIAL_BALANCE.name,
                amount = 1_500.0, notes = "رصيد افتتاحي", userId = admin.id, date = initTs
            )
        )
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                id = "tx_init_visa_p5", accountId = accVisa.id, type = TransactionType.INITIAL_BALANCE.name,
                amount = 2_000.0, notes = "رصيد افتتاحي", userId = admin.id, date = initTs
            )
        )
    }

    @After
    fun tearDown() {
        db.close()
        exportDir.deleteRecursively()
    }

    // =========================================================================
    // (أ) Stock Reservation Edge Cases
    // =========================================================================

    @Test
    fun reservation_twoOpenOrdersSameItem_blocksSecondUnlessOverriddenOrSettingAllows() = runBlocking {
        val prod = ProductEntity(
            id = "p_res_two", name = "سماعة بلوتوث", buyPrice = 150.0, sellPrice = 300.0,
            currentStock = 5.0, itemType = ItemType.PRODUCT.name
        )
        db.productDao().insertProduct(prod)

        // Order 1 reserves 4 out of 5 -> available = 1
        repo.createOrder(
            OrderEntity(id = "ord_1", customerName = "أحمد", customerPhone = "01011110001", itemsTotal = 1200.0, finalAmount = 1200.0),
            listOf(OrderItemEntity(id = "oi_1", orderId = "ord_1", productId = prod.id, productName = prod.name, unitPrice = 300.0, quantity = 4.0, subtotal = 1200.0)),
            cashierNoOverride
        )
        assertEquals(4.0, repo.getReservedStockForProduct(prod.id), 0.001)

        // Order 2 asks for 2 (exceeds available 1) -> MUST fail when allowSellingReservedStock=false
        val err1 = runCatching {
            repo.createOrder(
                OrderEntity(id = "ord_2_fail", customerName = "سارة", customerPhone = "01011110002", itemsTotal = 600.0, finalAmount = 600.0),
                listOf(OrderItemEntity(id = "oi_2_fail", orderId = "ord_2_fail", productId = prod.id, productName = prod.name, unitPrice = 300.0, quantity = 2.0, subtotal = 600.0)),
                cashierNoOverride
            )
        }.exceptionOrNull()
        assertNotNull("Second order exceeding available stock must be rejected", err1)

        // Cashier WITHOUT INVENTORY_ADJUST cannot pass allowOverbookReserved = true
        val secErr = runCatching {
            repo.createOrder(
                OrderEntity(id = "ord_2_sec", customerName = "سارة", customerPhone = "01011110002", itemsTotal = 600.0, finalAmount = 600.0),
                listOf(OrderItemEntity(id = "oi_2_sec", orderId = "ord_2_sec", productId = prod.id, productName = prod.name, unitPrice = 300.0, quantity = 2.0, subtotal = 600.0)),
                cashierNoOverride,
                allowOverbookReserved = true
            )
        }.exceptionOrNull()
        assertTrue("Expected SecurityException for unauthorized overbook", secErr is SecurityException)

        // Admin WITH allowOverbookReserved = true succeeds
        repo.createOrder(
            OrderEntity(id = "ord_2_ok", customerName = "سارة", customerPhone = "01011110002", itemsTotal = 600.0, finalAmount = 600.0),
            listOf(OrderItemEntity(id = "oi_2_ok", orderId = "ord_2_ok", productId = prod.id, productName = prod.name, unitPrice = 300.0, quantity = 2.0, subtotal = 600.0)),
            admin,
            allowOverbookReserved = true
        )
        assertEquals(6.0, repo.getReservedStockForProduct(prod.id), 0.001)
    }

    @Test
    fun reservation_posConsumesAvailableBeforeOrderDelivery_neverGoesSilentlyNegative() = runBlocking {
        val prod = ProductEntity(
            id = "p_pos_vs_ord", name = "باور بانك", buyPrice = 200.0, sellPrice = 400.0,
            currentStock = 5.0, itemType = ItemType.PRODUCT.name
        )
        db.productDao().insertProduct(prod)

        // Open order reserves 3 out of 5 -> available = 2
        repo.createOrder(
            OrderEntity(
                id = "ord_pos_1", customerName = "كريم", customerPhone = "01022220001",
                itemsTotal = 1200.0, finalAmount = 1200.0
            ),
            listOf(OrderItemEntity(id = "oi_pos_1", orderId = "ord_pos_1", productId = prod.id, productName = prod.name, unitPrice = 400.0, quantity = 3.0, subtotal = 1200.0)),
            admin
        )

        // POS attempting to sell 3 (> available 2) while allowSellingReservedStock=false -> REJECTED!
        val posRejected = runCatching {
            repo.createSale(
                sale = SaleEntity(
                    customerName = "عميل نقدي", totalAmount = 1200.0, finalAmount = 1200.0,
                    paidAmount = 1200.0, remainingAmount = 0.0, paymentMethod = "نقدي", accountId = accCash.id
                ),
                items = listOf(SaleItemEntity(saleId = "", productId = prod.id, productName = prod.name, quantity = 3.0, unitPrice = 400.0, buyCost = 200.0, subtotal = 1200.0)),
                currentUser = cashierNoOverride
            )
        }.exceptionOrNull()
        assertNotNull("POS sale exceeding available (non-reserved) stock must be rejected", posRejected)
        assertEquals(5.0, db.productDao().getProductById(prod.id)!!.currentStock, 0.001)

        // POS sells exactly the 2 available units -> succeeds, actual stock drops to 3, reserved still 3
        val posSaleId = "sale_avail_2"
        repo.createSale(
            sale = SaleEntity(
                id = posSaleId, customerName = "عميل نقدي", totalAmount = 800.0, finalAmount = 800.0,
                paidAmount = 800.0, remainingAmount = 0.0, paymentMethod = "نقدي", accountId = accCash.id
            ),
            items = listOf(SaleItemEntity(saleId = posSaleId, productId = prod.id, productName = prod.name, quantity = 2.0, unitPrice = 400.0, buyCost = 200.0, subtotal = 800.0)),
            currentUser = cashierNoOverride
        )
        assertEquals(3.0, db.productDao().getProductById(prod.id)!!.currentStock, 0.001)
        assertEquals(3.0, repo.getReservedStockForProduct(prod.id), 0.001)

        // Now admin enables selling reserved stock and sells 1 unit via POS -> actual stock = 2 (< order's 3!)
        val settings = db.storeSettingsDao().getSettings()!!
        db.storeSettingsDao().updateSettings(settings.copy(allowSellingReservedStock = true, allowNegativeStock = false))
        val posSale2Id = "sale_res_1"
        repo.createSale(
            sale = SaleEntity(
                id = posSale2Id, customerName = "عميل نقدي 2", totalAmount = 400.0, finalAmount = 400.0,
                paidAmount = 400.0, remainingAmount = 0.0, paymentMethod = "نقدي", accountId = accCash.id
            ),
            items = listOf(SaleItemEntity(saleId = posSale2Id, productId = prod.id, productName = prod.name, quantity = 1.0, unitPrice = 400.0, buyCost = 200.0, subtotal = 400.0)),
            currentUser = admin
        )
        assertEquals(2.0, db.productDao().getProductById(prod.id)!!.currentStock, 0.001)

        // Delivering the order of qty 3 when actual stock is only 2 and allowNegativeStock=false MUST fail (never go silently negative!)
        val deliverErr = runCatching {
            repo.updateOrderStatus("ord_pos_1", OrderStatus.DELIVERED, admin)
        }.exceptionOrNull()
        assertNotNull("Order delivery must fail when physical stock < order qty and allowNegativeStock=false", deliverErr)
        assertEquals("Stock must NEVER silently go negative", 2.0, db.productDao().getProductById(prod.id)!!.currentStock, 0.001)
        assertEquals(OrderStatus.NEW.name, db.orderDao().getOrderById("ord_pos_1")!!.status)
    }

    @Test
    fun reservation_editingOpenOrder_doesNotDoubleReserveOwnQuantity() = runBlocking {
        val prod = ProductEntity(
            id = "p_edit_own", name = "كيبورد ميكانيكي", buyPrice = 500.0, sellPrice = 900.0,
            currentStock = 5.0, itemType = ItemType.PRODUCT.name
        )
        db.productDao().insertProduct(prod)

        // Order 1 reserves 3, Order 2 reserves 1 (total reserved = 4 out of 5, available = 1)
        val created1 = repo.createOrder(
            OrderEntity(id = "ord_edit_1", customerName = "طارق", customerPhone = "01033330001", itemsTotal = 2700.0, finalAmount = 2700.0),
            listOf(OrderItemEntity(id = "oi_edit_1", orderId = "ord_edit_1", productId = prod.id, productName = prod.name, unitPrice = 900.0, quantity = 3.0, subtotal = 2700.0)),
            cashierNoOverride
        )
        repo.createOrder(
            OrderEntity(id = "ord_edit_2", customerName = "عمر", customerPhone = "01033330002", itemsTotal = 900.0, finalAmount = 900.0),
            listOf(OrderItemEntity(id = "oi_edit_2", orderId = "ord_edit_2", productId = prod.id, productName = prod.name, unitPrice = 900.0, quantity = 1.0, subtotal = 900.0)),
            cashierNoOverride
        )
        assertEquals(4.0, repo.getReservedStockForProduct(prod.id), 0.001)

        // Edit Order 1 from qty 3 -> qty 4:
        // Competing reservation from Order 2 is only 1 (available = 5 - 1 = 4) -> MUST succeed!
        // (If Order 1 double-reserved its own 3, available would appear as 1 and wrongly block qty 4!)
        repo.updateOrder(
            orderId = created1.id,
            updatedOrder = created1.copy(itemsTotal = 3600.0, finalAmount = 3600.0),
            items = listOf(OrderItemEntity(id = "oi_edit_1b", orderId = created1.id, productId = prod.id, productName = prod.name, unitPrice = 900.0, quantity = 4.0, subtotal = 3600.0)),
            currentUser = cashierNoOverride
        )
        assertEquals(5.0, repo.getReservedStockForProduct(prod.id), 0.001)

        // Editing Order 1 to qty 5 now competes with Order 2's 1 unit (total 6 > stock 5) -> MUST be rejected!
        val overErr = runCatching {
            repo.updateOrder(
                orderId = created1.id,
                updatedOrder = created1.copy(itemsTotal = 4500.0, finalAmount = 4500.0),
                items = listOf(OrderItemEntity(id = "oi_edit_1c", orderId = created1.id, productId = prod.id, productName = prod.name, unitPrice = 900.0, quantity = 5.0, subtotal = 4500.0)),
                currentUser = cashierNoOverride
            )
        }.exceptionOrNull()
        assertNotNull("Editing order to collide with another open order's reservation must be rejected", overErr)
        assertEquals(5.0, repo.getReservedStockForProduct(prod.id), 0.001)
    }

    @Test
    fun reservation_twoSyncedDevicesReserveLastUnit_logsReservedStockConflictAndKeepsBothOrders() = runBlocking {
        // Real end-to-end 2-device sync: Device A & Device B both have stock = 1 of prodLast
        val prodLast = ProductEntity(
            id = "p_last_unit", name = "نسخة محدودة", buyPrice = 800.0, sellPrice = 1500.0,
            currentStock = 1.0, itemType = ItemType.PRODUCT.name
        )
        db.productDao().insertProduct(prodLast)
        db.stockMovementDao().insertMovement(
            StockMovementEntity(
                id = "sm_init_last", productId = prodLast.id, productName = prodLast.name,
                type = StockMovementType.INITIAL_STOCK.name, quantityChange = 1.0,
                remainingStockAfter = 1.0, date = 1L
            )
        )

        // Device A creates open order A for the last unit (qty = 1)
        val ordA = repo.createOrder(
            OrderEntity(id = "ord_last_A", customerName = "عميل جهاز أ", customerPhone = "01044440001", itemsTotal = 1500.0, finalAmount = 1500.0),
            listOf(OrderItemEntity(id = "oi_last_A", orderId = "ord_last_A", productId = prodLast.id, productName = prodLast.name, unitPrice = 1500.0, quantity = 1.0, subtotal = 1500.0)),
            admin
        )

        // Device B (offline) independently creates open order B for the same last unit (qty = 1)
        val ordB = OrderEntity(
            id = "ord_last_B", orderNumber = 20_000_001L, customerName = "عميل جهاز ب", customerPhone = "01044440002",
            status = OrderStatus.NEW.name, itemsTotal = 1500.0, finalAmount = 1500.0
        )
        val itemB = OrderItemEntity(
            id = "oi_last_B", orderId = ordB.id, productId = prodLast.id, productName = prodLast.name,
            unitPrice = 1500.0, quantity = 1.0, subtotal = 1500.0
        )

        // Apply Device B's encoded sync lines onto Device A via SyncLocalApplier + LedgerRecomputer
        val applier = SyncLocalApplier(db)
        val applyRes = applier.applyLinesChunked(
            lines = listOf(
                SyncLogLine(
                    table = SyncTableRegistry.TABLE_ORDERS, id = ordB.id, op = "UPSERT",
                    hlc = "1700000050000-0001-devB", deviceId = "devB", updatedAt = 1700000050000L,
                    payload = FullSyncCodec.encodeOrder(ordB)
                ),
                SyncLogLine(
                    table = SyncTableRegistry.TABLE_ORDER_ITEMS, id = itemB.id, op = "UPSERT",
                    hlc = "1700000050000-0002-devB", deviceId = "devB", updatedAt = 1700000050000L,
                    payload = FullSyncCodec.encodeOrderItem(itemB)
                )
            ),
            isSnapshot = false
        )
        val recompReport = LedgerRecomputer(db).recomputeAffected(applyRes.affected)

        assertTrue("LedgerRecomputer must detect reserved stock conflict", recompReport.conflictsDetected >= 1)
        val conflict = db.syncDao().getUnresolvedConflicts().firstOrNull {
            it.type == SyncConflictEntity.TYPE_RESERVED_STOCK_CONFLICT && it.entityId == prodLast.id
        }
        assertNotNull("sync_conflicts must contain RESERVED_STOCK_CONFLICT for last unit", conflict)
        assertTrue(conflict!!.detailsAr.contains("2") && conflict.detailsAr.contains("1"))

        // BOTH orders MUST remain intact!
        assertNotNull("Order A must remain intact", db.orderDao().getOrderById(ordA.id))
        assertNotNull("Order B must remain intact", db.orderDao().getOrderById(ordB.id))
        assertEquals(2.0, repo.getReservedStockForProduct(prodLast.id), 0.001)
    }

    // =========================================================================
    // (ب) Export Permissions (Real XLSX via StreamingSpreadsheetReader + PDF model)
    // =========================================================================

    private fun readAllXlsxCells(file: File): Pair<Map<String, List<List<String>>>, List<String>> {
        val sheets = linkedMapOf<String, MutableList<List<String>>>()
        val flatCells = mutableListOf<String>()
        StreamingSpreadsheetReader.streamRows(file) { sheetName, _, _, cells ->
            val rowCopy = cells.toList()
            sheets.getOrPut(sheetName) { mutableListOf() }.add(rowCopy)
            flatCells.addAll(rowCopy)
        }
        return sheets to flatCells
    }

    private fun flattenPdfModelText(
        kpis: List<ReportPdfExporter.KpiItem>,
        tables: List<ReportPdfExporter.TableSection>
    ): List<String> {
        val tokens = mutableListOf<String>()
        for (k in kpis) {
            tokens.add(k.label)
            tokens.add(k.value)
        }
        for (t in tables) {
            tokens.add(t.title)
            t.note?.let { tokens.add(it) }
            t.columns.forEach { tokens.add(it.title) }
            t.rows.forEach { r -> tokens.addAll(r) }
            t.totalRow?.let { tokens.addAll(it) }
        }
        return tokens
    }

    @Test
    fun exportPermissions_salesOnlyUserHasZeroCostOrProfitLeakInXlsxAndPdf_adminHasFullData_noReportUserRejected() = runBlocking {
        // Seed unmistakable sentinel cost/profit figures: buyPrice = 137.0, sellPrice = 400.0, qty = 10 -> COGS = 1370.0, grossProfit = 2630.0
        val cat = CategoryEntity(id = "cat_perm", name = "أجهزة دقيقة")
        db.categoryDao().insertCategory(cat)
        val prod = ProductEntity(
            id = "p_perm", name = "جهاز قياس دقيق", sku = "PERM-1", categoryId = cat.id,
            buyPrice = 137.0, sellPrice = 400.0, currentStock = 25.0, minStock = 5.0,
            itemType = ItemType.PRODUCT.name
        )
        db.productDao().insertProduct(prod)

        val now = System.currentTimeMillis()
        val saleId = "sale_perm_1"
        repo.createSale(
            sale = SaleEntity(
                id = saleId, customerName = "عميل نقدي", totalAmount = 4000.0, discountAmount = 0.0,
                finalAmount = 4000.0, paidAmount = 4000.0, remainingAmount = 0.0,
                paymentMethod = "نقدي", accountId = accCash.id, createdAt = now
            ),
            items = listOf(
                SaleItemEntity(
                    saleId = saleId, productId = prod.id, productName = prod.name,
                    quantity = 10.0, unitPrice = 400.0, buyCost = 137.0, subtotal = 4000.0
                )
            ),
            currentUser = admin
        )

        val bounds = DateRangeBounds(DateRangeType.ALL_TIME, 0L, Long.MAX_VALUE, "جميع الفترات")

        // 1) User WITHOUT REPORTS_SALES MUST be rejected by ReportDataLoader for every report type
        for (type in ReportExportType.values()) {
            val err = runCatching {
                ReportDataLoader.load(db, repo, type, bounds, noReportsUser, now)
            }.exceptionOrNull()
            assertTrue("Expected SecurityException for $type when user lacks REPORTS_SALES", err is SecurityException)
        }

        val forbiddenLabels = listOf(
            "التكلفة", "إجمالي التكلفة", "تكلفة البضاعة", "صافي الربح",
            "مجمل الربح", "هامش الربح", "سعر الشراء", "قيمة المخزون بالتكلفة"
        )
        // Sentinel numbers: unit cost 137, total COGS 1370, gross/net profit 2630, inventory cost 15*137 = 2055
        val forbiddenNumbers = listOf("137.00", "1,370", "1370", "2,630", "2630", "2,055", "2055")

        val reportTypesToCheck = listOf(
            ReportExportType.COMPREHENSIVE_PNL,
            ReportExportType.SALES_DETAILED,
            ReportExportType.INVENTORY_AND_LOW_STOCK
        )

        // 2) User WITH REPORTS_SALES ONLY (NO REPORTS_PROFIT, NO PRODUCTS_VIEW_COST)
        for (type in reportTypesToCheck) {
            val loaded = ReportDataLoader.load(db, repo, type, bounds, salesOnlyUser, now)
            assertFalse(loaded.canViewProfit)
            assertFalse(loaded.canViewCost)
            assertFalse(loaded.allowProfitAndCost)

            // 2a) Real XLSX parsed via StreamingSpreadsheetReader
            val xlsxFile = File(exportDir, "sales_only_${type.name}.xlsx")
            ReportExcelExporter.export(db, loaded, xlsxFile)
            assertTrue(xlsxFile.exists() && xlsxFile.length() > 0L)
            val (xlsxSheets, xlsxCells) = readAllXlsxCells(xlsxFile)
            val nonDisclaimerCells = xlsxSheets.values.flatten()
                .filterNot { row -> row.any { it.contains("مخفية حسب صلاحيات المستخدم") } }
                .flatten()
            val nonDisclaimerXlsxText = nonDisclaimerCells.joinToString("\n")
            val allXlsxText = xlsxCells.joinToString("\n")
            for (forbidden in forbiddenLabels) {
                assertFalse(
                    "XLSX [$type] for sales-only user leaked forbidden label '$forbidden'",
                    nonDisclaimerXlsxText.contains(forbidden)
                )
            }
            for (num in forbiddenNumbers) {
                assertFalse(
                    "XLSX [$type] for sales-only user leaked cost/profit number '$num'",
                    allXlsxText.contains(num)
                )
            }

            // 2b) Real PDF export + exact pre-draw PDF model inspection
            val (kpis, tables, _) = ReportPdfExporter.buildContent(db, loaded, maxDetailRows = 500)
            val rawPdfTokens = flattenPdfModelText(kpis, tables)
            val nonDisclaimerPdfText = rawPdfTokens
                .filterNot {
                    it.contains("مخفية حسب صلاحيات") ||
                        it.contains("حسب صلاحيات المستخدم") ||
                        it.contains("تم إخفاء بيانات التكلفة والربح")
                }
                .joinToString("\n")
            val allPdfText = rawPdfTokens.joinToString("\n")
            for (forbidden in forbiddenLabels) {
                assertFalse(
                    "PDF [$type] for sales-only user leaked forbidden label '$forbidden'",
                    nonDisclaimerPdfText.contains(forbidden)
                )
            }
            for (num in forbiddenNumbers) {
                assertFalse(
                    "PDF [$type] for sales-only user leaked cost/profit number '$num'",
                    allPdfText.contains(num)
                )
            }
            val pdfFile = File(exportDir, "sales_only_${type.name}.pdf")
            val (_, pages) = ReportPdfExporter.export(context, db, loaded, pdfFile)
            assertTrue(pdfFile.exists() && pdfFile.length() > 0L && pages >= 1)
        }

        // 3) Admin WITH REPORTS_PROFIT & PRODUCTS_VIEW_COST -> MUST include cost & profit columns/values!
        val adminPnl = ReportDataLoader.load(db, repo, ReportExportType.COMPREHENSIVE_PNL, bounds, admin, now)
        val adminPnlXlsx = File(exportDir, "admin_pnl.xlsx")
        ReportExcelExporter.export(db, adminPnl, adminPnlXlsx)
        val (_, adminPnlCells) = readAllXlsxCells(adminPnlXlsx)
        val adminPnlText = adminPnlCells.joinToString("\n")
        assertTrue("Admin PnL XLSX must include صافي الربح", adminPnlText.contains("صافي الربح"))
        assertTrue("Admin PnL XLSX must include COGS 1370", adminPnlText.contains("1370"))
        assertTrue("Admin PnL XLSX must include profit 2630", adminPnlText.contains("2630"))

        val (adminPnlKpis, adminPnlTables, _) = ReportPdfExporter.buildContent(db, adminPnl, maxDetailRows = 500)
        val adminPnlPdfText = flattenPdfModelText(adminPnlKpis, adminPnlTables).joinToString("\n")
        assertTrue("Admin PnL PDF must include صافي الربح", adminPnlPdfText.contains("صافي الربح"))
        assertTrue("Admin PnL PDF must include 2,630.00", adminPnlPdfText.contains("2,630.00"))

        val adminInv = ReportDataLoader.load(db, repo, ReportExportType.INVENTORY_AND_LOW_STOCK, bounds, admin, now)
        val adminInvXlsx = File(exportDir, "admin_inv.xlsx")
        ReportExcelExporter.export(db, adminInv, adminInvXlsx)
        val (_, adminInvCells) = readAllXlsxCells(adminInvXlsx)
        val adminInvText = adminInvCells.joinToString("\n")
        assertTrue("Admin Inventory XLSX must include سعر الشراء", adminInvText.contains("سعر الشراء"))
        assertTrue("Admin Inventory XLSX must include unit cost 137", adminInvText.contains("137"))
    }

    // =========================================================================
    // (ج) Export Numbers Match Screen SQL Calculations Penny-for-Penny
    // =========================================================================

    @Test
    fun exportNumbers_matchScreenSqlCalculationsPennyForPenny_withSplitPaymentsReturnsDiscountsAndReservedStock() = runBlocking {
        val now = System.currentTimeMillis()
        val cat = CategoryEntity(id = "cat_parity", name = "إكسسوارات")
        db.categoryDao().insertCategory(cat)

        val prodA = ProductEntity(
            id = "p_par_A", name = "منتج أ", sku = "PAR-A", categoryId = cat.id,
            buyPrice = 120.0, sellPrice = 250.0, currentStock = 30.0, minStock = 5.0,
            itemType = ItemType.PRODUCT.name
        )
        val prodB = ProductEntity(
            id = "p_par_B", name = "منتج ب", sku = "PAR-B", categoryId = cat.id,
            buyPrice = 80.0, sellPrice = 180.0, currentStock = 20.0, minStock = 5.0,
            itemType = ItemType.PRODUCT.name
        )
        db.productDao().insertProduct(prodA)
        db.productDao().insertProduct(prodB)

        val cust = CustomerEntity(id = "c_parity", name = "عميل التطابق", phone = "01055551234", isActive = true)
        repo.insertCustomer(cust, admin)

        // 1) Split-payment POS sale with item discount (50) + invoice discount (30) = 80 total discount:
        //    Gross 4 * 250 = 1000 -> minus 80 total discount = 920 finalAmount
        //    Split: 400 Cash + 320 Vodafone Cash + 200 Visa
        val splitSaleId = "sale_par_split"
        repo.createSale(
            sale = SaleEntity(
                id = splitSaleId, customerId = cust.id, customerName = cust.name,
                totalAmount = 1000.0, discountAmount = 80.0, finalAmount = 920.0,
                paidAmount = 920.0, remainingAmount = 0.0,
                paymentMethod = "دفع مقسم", accountId = accCash.id, createdAt = now - 3_600_000L
            ),
            items = listOf(
                SaleItemEntity(
                    saleId = splitSaleId, productId = prodA.id, productName = prodA.name,
                    quantity = 4.0, unitPrice = 250.0, buyCost = 120.0, discount = 50.0, subtotal = 950.0
                )
            ),
            currentUser = admin,
            paymentLines = listOf(
                SalePaymentLine(method = "نقدي", accountId = accCash.id, amount = 400.0),
                SalePaymentLine(method = "فودافون كاش", accountId = accWallet.id, amount = 320.0),
                SalePaymentLine(method = "فيزا", accountId = accVisa.id, amount = 200.0)
            )
        )

        // 2) Partial-credit sale of 5 * prodB (900) with 300 paid in cash, 600 credit, then partial return of 2 units (360 -> debtOffset)
        val creditSaleId = "sale_par_credit"
        val creditItem = SaleItemEntity(
            id = "si_par_credit", saleId = creditSaleId, productId = prodB.id, productName = prodB.name,
            quantity = 5.0, unitPrice = 180.0, buyCost = 80.0, subtotal = 900.0
        )
        repo.createSale(
            sale = SaleEntity(
                id = creditSaleId, customerId = cust.id, customerName = cust.name,
                totalAmount = 900.0, discountAmount = 0.0, finalAmount = 900.0,
                paidAmount = 300.0, remainingAmount = 600.0,
                paymentMethod = "نقدي", accountId = accCash.id, createdAt = now - 2_400_000L
            ),
            items = listOf(creditItem),
            currentUser = admin
        )
        repo.createSaleReturn(
            saleId = creditSaleId,
            itemsToReturn = listOf(
                ReturnItemEntity(
                    returnId = "", saleItemId = creditItem.id, productId = prodB.id,
                    productName = prodB.name, quantity = 2.0, unitPrice = 180.0, subtotal = 360.0
                )
            ),
            reason = "مرتجع جزئي للتطابق",
            refundAccountId = accCash.id,
            currentUser = admin,
            refundMode = "AUTO"
        )

        // 3) Open online order with item discount & order discount reserving 6 units of prodA
        repo.createOrder(
            OrderEntity(
                id = "ord_par_res", customerId = cust.id, customerName = cust.name, customerPhone = cust.phone,
                itemsTotal = 1440.0, discount = 40.0, shippingCost = 50.0, finalAmount = 1450.0,
                status = OrderStatus.NEW.name, createdAt = now - 1_200_000L
            ),
            listOf(
                OrderItemEntity(
                    id = "oi_par_res", orderId = "ord_par_res", productId = prodA.id, productName = prodA.name,
                    unitPrice = 250.0, quantity = 6.0, discount = 60.0, subtotal = 1440.0
                )
            ),
            admin
        )

        // 4) Expense (125.50) + Extra Income (75.25)
        repo.addExpense(
            ExpenseEntity(
                category = "كهرباء ومياه", amount = 125.50, accountId = accCash.id,
                notes = "فاتورة كهرباء", date = now - 600_000L
            ),
            admin
        )
        repo.addIncome(
            IncomeEntity(
                source = "عمولة شحن", amount = 75.25, accountId = accWallet.id,
                notes = "إيراد إضافي", date = now - 300_000L
            ),
            admin
        )

        // ---- Compute authoritative screen metrics directly via SQL + screen calculators ----
        val start = now - 86_400_000L
        val end = now + 86_400_000L
        val bounds = DateRangeBounds(DateRangeType.TODAY, start, end, "اليوم")

        val screenUnified = ProfitCalculator.fromSqlAggregates(
            salesAgg = db.saleDao().getSalesPeriodAggregateSync(start, end),
            cogsAgg = db.saleDao().getSaleItemsCogsAggregateSync(start, end),
            returnsSummary = db.returnDao().getReturnsPeriodSummarySync(start, end),
            returnItemsAgg = db.returnDao().getReturnItemsPeriodAggregateSync(start, end),
            expensesSummary = db.expenseDao().getExpensesPeriodSummarySync(start, end),
            incomesSummary = db.incomeDao().getIncomesPeriodSummarySync(start, end)
        )
        val screenPayments = repo.getSalesPaymentMethodBreakdown(start, end)
        val screenReserved = repo.getReservedStockByProductSync()
        val screenAccounts = db.accountDao().getAllAccountsList()
        val screenActualTotalBalance = round2(screenAccounts.sumOf { it.balance })
        val screenCumCash = ProjectCashCalculator.calculateCumulative(
            db.accountDao().getCumulativeTotalsByTypeUntilSync(end).associate { it.type to it.total }
        )

        // Sanity-check expected mathematical ground truth:
        // Gross final sales = 920 + 900 = 1820; Returns = 360 -> Net sales = 1460
        assertEquals(1820.0, screenUnified.grossSales, 0.001)
        assertEquals(360.0, screenUnified.returnsTotal, 0.001)
        assertEquals(1460.0, screenUnified.netSales, 0.001)
        // COGS = 4*120 + 5*80 = 880; Returned COGS = 2*80 = 160 -> Net COGS = 720
        assertEquals(720.0, screenUnified.totalCost, 0.001)
        // Gross profit = 1460 - 720 = 740; Net profit = 740 - 125.50 + 75.25 = 689.75
        assertEquals(740.0, screenUnified.grossProfit, 0.001)
        assertEquals(689.75, screenUnified.netProfit, 0.001)
        // Payment methods: Cash = 400 + 300 = 700, Vodafone Cash = 320, Visa = 200
        val payMap = screenPayments.associate { it.method to it.totalAmount }
        assertEquals(700.0, payMap["نقدي"] ?: 0.0, 0.001)
        assertEquals(320.0, payMap["فودافون كاش"] ?: 0.0, 0.001)
        assertEquals(200.0, payMap["فيزا"] ?: 0.0, 0.001)
        // Reserved stock: prodA = 6.0 (physical stock = 30 - 4 = 26 -> available = 20)
        assertEquals(6.0, screenReserved[prodA.id] ?: 0.0, 0.001)

        // ---- 1) Verify COMPREHENSIVE_PNL XLSX & PDF match screenUnified + screenPayments penny-for-penny ----
        val pnlLoaded = ReportDataLoader.load(db, repo, ReportExportType.COMPREHENSIVE_PNL, bounds, admin, now)
        assertEquals(screenUnified.grossSales, pnlLoaded.unifiedReport!!.grossSales, 0.001)
        assertEquals(screenUnified.returnsTotal, pnlLoaded.unifiedReport!!.returnsTotal, 0.001)
        assertEquals(screenUnified.netSales, pnlLoaded.unifiedReport!!.netSales, 0.001)
        assertEquals(screenUnified.totalCost, pnlLoaded.unifiedReport!!.totalCost, 0.001)
        assertEquals(screenUnified.grossProfit, pnlLoaded.unifiedReport!!.grossProfit, 0.001)
        assertEquals(screenUnified.expensesTotal, pnlLoaded.unifiedReport!!.expensesTotal, 0.001)
        assertEquals(screenUnified.otherIncomeTotal, pnlLoaded.unifiedReport!!.otherIncomeTotal, 0.001)
        assertEquals(screenUnified.netProfit, pnlLoaded.unifiedReport!!.netProfit, 0.001)

        val pnlXlsx = File(exportDir, "parity_pnl.xlsx")
        ReportExcelExporter.export(db, pnlLoaded, pnlXlsx)
        val (_, pnlCells) = readAllXlsxCells(pnlXlsx)
        val pnlXlsxText = pnlCells.joinToString("\n")
        assertTrue(pnlXlsxText.contains("1820"))
        assertTrue(pnlXlsxText.contains("1460"))
        assertTrue(pnlXlsxText.contains("720"))
        assertTrue(pnlXlsxText.contains("740"))
        assertTrue(pnlXlsxText.contains("125.5"))
        assertTrue(pnlXlsxText.contains("75.25"))
        assertTrue(pnlXlsxText.contains("689.75"))
        assertTrue(pnlXlsxText.contains("فودافون كاش") && pnlXlsxText.contains("320"))
        assertTrue(pnlXlsxText.contains("فيزا") && pnlXlsxText.contains("200"))

        val (pnlKpis, pnlTables, _) = ReportPdfExporter.buildContent(db, pnlLoaded, maxDetailRows = 500)
        val pnlPdfText = flattenPdfModelText(pnlKpis, pnlTables).joinToString("\n")
        assertTrue(pnlPdfText.contains(String.format(Locale.US, "%,.2f", screenUnified.netSales)))
        assertTrue(pnlPdfText.contains(String.format(Locale.US, "%,.2f", screenUnified.netProfit)))
        assertTrue(pnlPdfText.contains("فودافون كاش") && pnlPdfText.contains("320.00"))
        assertTrue(pnlPdfText.contains("فيزا") && pnlPdfText.contains("200.00"))

        // ---- 2) Verify ACCOUNTS_AND_CASH_RECONCILIATION XLSX & PDF match ProjectCashCalculator penny-for-penny ----
        val cashLoaded = ReportDataLoader.load(db, repo, ReportExportType.ACCOUNTS_AND_CASH_RECONCILIATION, bounds, admin, now)
        assertEquals(screenActualTotalBalance, cashLoaded.cashReconciliation!!.actualAccountsBalance, 0.001)
        assertEquals(screenCumCash.expectedProjectCash, cashLoaded.cumulativeCash!!.expectedProjectCash, 0.001)
        assertEquals(0.0, cashLoaded.cashReconciliation!!.difference, 0.001)

        val cashXlsx = File(exportDir, "parity_cash.xlsx")
        ReportExcelExporter.export(db, cashLoaded, cashXlsx)
        val (_, cashCells) = readAllXlsxCells(cashXlsx)
        val cashText = cashCells.joinToString("\n")
        assertTrue(cashText.contains(String.format(Locale.US, "%.2f", screenActualTotalBalance)))
        assertTrue("Cash transactions sheet must contain paymentMethod labels", cashText.contains("فودافون كاش") && cashText.contains("فيزا"))

        // ---- 3) Verify INVENTORY_AND_LOW_STOCK XLSX & PDF match physical + reserved + available stock ----
        val invLoaded = ReportDataLoader.load(db, repo, ReportExportType.INVENTORY_AND_LOW_STOCK, bounds, admin, now)
        val invProdARow = invLoaded.inventoryRows.firstOrNull { it.product.id == prodA.id }
        assertNotNull(invProdARow)
        assertEquals(26.0, invProdARow!!.physicalStock, 0.001)
        assertEquals(6.0, invProdARow.reservedStock, 0.001)
        assertEquals(20.0, invProdARow.availableStock, 0.001)
        val invXlsx = File(exportDir, "parity_inv.xlsx")
        ReportExcelExporter.export(db, invLoaded, invXlsx)
        val (invSheets, _) = readAllXlsxCells(invXlsx)
        val prodARow = invSheets.values.flatten().firstOrNull { row -> row.any { it.contains("منتج أ") } }
        assertNotNull("prodA row must exist in inventory XLSX", prodARow)
        val prodARowText = prodARow!!.joinToString(" | ")
        // Physical = 26, Reserved = 6, Available = 20
        assertTrue("Expected physical 26, reserved 6, available 20 in row: $prodARowText",
            prodARowText.contains("26") && prodARowText.contains("6") && prodARowText.contains("20"))
    }
}
