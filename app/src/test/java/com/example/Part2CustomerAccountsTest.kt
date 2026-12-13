package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.*
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.util.CustomerAccountUtils
import com.example.util.CustomerReceiptGenerator
import com.example.util.ProjectCashCalculator
import com.example.util.SecurityUtils
import com.example.util.round2
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID
import kotlin.system.measureTimeMillis

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Part2CustomerAccountsTest {

    private lateinit var app: MatgariApp
    private lateinit var db: AppDatabase
    private lateinit var repo: StoreRepository
    private lateinit var admin: UserEntity
    private lateinit var salesUser: UserEntity
    private lateinit var cashAccount: AccountEntity
    private lateinit var product: ProductEntity

    private val openDbs = mutableListOf<AppDatabase>()
    private val adminPin = "7531"
    private var nowMs = 1_765_000_000_000L

    private data class DeviceNode(
        val id: String,
        val name: String,
        var index: Int,
        var registeredAt: Long,
        val db: AppDatabase,
        val repo: StoreRepository,
        val keyStore: SyncKeyStore,
        val engine: SyncEngine
    )

    @Before
    fun setUp() = runBlocking {
        app = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        openDbs.add(db)
        repo = StoreRepository(db = db, deviceIndexProvider = { 0 })

        val salt = SecurityUtils.generateSalt()
        val hash = SecurityUtils.hashPin(adminPin, salt)
        admin = UserEntity(
            id = "user_admin",
            username = "admin",
            fullName = "المدير العام",
            role = UserRole.ADMIN.name,
            pinCode = "",
            pinHash = hash,
            pinSalt = salt,
            mustChangePin = false,
            isActive = true,
            permissions = Permissions.getAllPermissions().joinToString(",")
        )
        salesUser = UserEntity(
            id = "user_sales",
            username = "sales1",
            fullName = "كاشير مبيعات",
            role = UserRole.SALES.name,
            pinCode = "1234",
            isActive = true,
            permissions = listOf(
                Permissions.POS_SELL,
                Permissions.ORDERS_MANAGE,
                Permissions.CUSTOMERS_VIEW,
                Permissions.CUSTOMERS_COLLECT
            ).joinToString(",")
        )
        db.userDao().insertUser(admin)
        db.userDao().insertUser(salesUser)
        db.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1, storeName = "متجر النور", currencySymbol = "ج.م"))

        cashAccount = AccountEntity(
            id = "acc_cash",
            name = "الخزينة الرئيسية",
            type = AccountType.CASH_DRAWER.name,
            balance = 5000.0,
            isDefault = true
        )
        db.accountDao().insertAccount(cashAccount)
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                id = "tx_open_cash",
                accountId = cashAccount.id,
                type = TransactionType.INITIAL_BALANCE.name,
                amount = 5000.0,
                notes = "رصيد بداية المشروع"
            )
        )

        db.categoryDao().insertCategory(CategoryEntity(id = "cat_1", name = "إلكترونيات"))
        product = ProductEntity(
            id = "prod_1",
            name = "سماعة بلوتوث",
            categoryId = "cat_1",
            buyPrice = 100.0,
            sellPrice = 200.0,
            currentStock = 100.0
        )
        db.productDao().insertProduct(product)
    }

    @After
    fun tearDown() {
        openDbs.forEach { runCatching { it.close() } }
        openDbs.clear()
    }

    private fun createSyncNode(transport: InMemoryDriveSyncTransport, id: String, name: String, initialIndex: Int = 0): DeviceNode {
        val nodeDb = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        openDbs.add(nodeDb)
        val ksPrefsName = "ks_p2_${id}_${UUID.randomUUID()}"
        app.getSharedPreferences(ksPrefsName, Context.MODE_PRIVATE).edit().clear().commit()
        val ks = SyncKeyStore(app, ksPrefsName)
        var currentIndex = initialIndex
        var currentRegAt = 0L
        var nodeRef: DeviceNode? = null
        val nodeRepo = StoreRepository(db = nodeDb, deviceIndexProvider = { currentIndex })
        val engine = SyncEngine(
            db = nodeDb,
            transport = transport,
            keyStore = ks,
            deviceIdProvider = { id },
            deviceNameProvider = { name },
            deviceIndexProvider = { currentIndex },
            onDeviceIndexAssigned = { assigned ->
                currentIndex = assigned
                nodeRef?.index = assigned
            },
            registeredAtProvider = { currentRegAt },
            onRegisteredAtAssigned = { reg ->
                currentRegAt = reg
                nodeRef?.registeredAt = reg
            },
            clock = { nowMs },
            retryBaseDelayMs = 1L
        )
        runBlocking { nodeDb.syncDao().setDeviceId(id) }
        return DeviceNode(id, name, currentIndex, currentRegAt, nodeDb, nodeRepo, ks, engine).also {
            nodeRef = it
        }
    }

    private var nextTestInvoiceNumber = 1001L

    private suspend fun createCreditSale(
        customer: CustomerEntity,
        amount: Double,
        saleId: String = UUID.randomUUID().toString(),
        dateMillis: Long = System.currentTimeMillis()
    ): SaleEntity {
        val invNum = nextTestInvoiceNumber++
        val sale = SaleEntity(
            id = saleId,
            invoiceNumber = invNum,
            customerId = customer.id,
            customerName = customer.name,
            totalAmount = amount,
            discountAmount = 0.0,
            taxAmount = 0.0,
            finalAmount = amount,
            paidAmount = 0.0,
            remainingAmount = amount,
            paymentMethod = "آجل",
            accountId = cashAccount.id,
            createdAt = dateMillis
        )
        val item = SaleItemEntity(
            id = UUID.randomUUID().toString(),
            saleId = saleId,
            productId = product.id,
            itemType = ItemType.PRODUCT.name,
            productName = product.name,
            quantity = 1.0,
            unitPrice = amount,
            buyCost = 100.0,
            subtotal = amount
        )
        repo.createSale(sale, listOf(item), currentUser = admin)
        return db.saleDao().getSaleById(saleId)!!
    }

    private suspend fun expectedProjectCashFromDb(database: AppDatabase = db): Double {
        val txs = database.accountDao().getAllTransactions().first()
        val totalsByType = txs.groupBy { it.type }.mapValues { (_, list) -> list.sumOf { it.amount } }
        return ProjectCashCalculator.calculateCumulative(totalsByType).expectedProjectCash
    }

    // -------------------------------------------------------------------------
    // (أ) Safe Customer Deletion
    // -------------------------------------------------------------------------

    @Test
    fun deleteCustomer_blocksBalanceAndLinks_andAllowsCleanCustomerWithAuditLog() = runBlocking {
        // 1. Clean customer without permission -> blocked
        val clean = CustomerEntity(id = "c_clean", name = "عميل جديد", phone = "01011112222", balance = 0.0)
        db.customerDao().insertCustomer(clean)
        try {
            repo.deleteCustomer(clean, salesUser)
            fail("يجب رفض حذف العميل بدون صلاحية CUSTOMERS_MANAGE")
        } catch (e: SecurityException) {
            assertTrue(e.message.orEmpty().contains("صلاحية"))
        }

        // 2. Customer with non-zero balance -> blocked with تعطيل العميل guidance
        val debtor = CustomerEntity(id = "c_debt", name = "عميل مديون", phone = "01022223333", balance = 150.0)
        db.customerDao().insertCustomer(debtor)
        try {
            repo.deleteCustomer(debtor, admin)
            fail("يجب منع حذف عميل له رصيد")
        } catch (e: IllegalStateException) {
            assertTrue(e.message.orEmpty().contains("تعطيل العميل"))
        }

        // 3. Customer with zero balance but linked sale -> blocked
        val withSale = CustomerEntity(id = "c_sale", name = "عميل بفاتورة", phone = "01033334444", balance = 0.0)
        db.customerDao().insertCustomer(withSale)
        val sale = createCreditSale(withSale, 200.0)
        // Pay off so balance == 0, still has sale + ledger
        repo.recordCustomerPaymentWithReceipt(withSale.id, 200.0, cashAccount.id, "سداد", admin)
        val reloaded = db.customerDao().getCustomerById(withSale.id)!!
        assertEquals(0.0, reloaded.balance, 0.001)
        try {
            repo.deleteCustomer(reloaded, admin)
            fail("يجب منع حذف عميل له فواتير")
        } catch (e: IllegalStateException) {
            assertTrue(e.message.orEmpty().contains("تعطيل العميل"))
        }

        // 4. Customer with zero balance and linked order only -> blocked
        val withOrder = CustomerEntity(id = "c_order", name = "عميل بطلب", phone = "01044445555", balance = 0.0)
        db.customerDao().insertCustomer(withOrder)
        db.orderDao().insertOrder(OrderEntity(id = "ord_1", orderNumber = 1, customerId = withOrder.id, customerName = withOrder.name, finalAmount = 100.0))
        try {
            repo.deleteCustomer(withOrder, admin)
            fail("يجب منع حذف عميل له طلبات")
        } catch (e: IllegalStateException) {
            assertTrue(e.message.orEmpty().contains("تعطيل العميل"))
        }

        // 5. Clean customer deleted by admin -> succeeds + audit log written
        repo.deleteCustomer(clean, admin)
        assertNull(db.customerDao().getCustomerById(clean.id))
        val audits = db.auditLogDao().getLogsPaged(20).first()
        assertTrue(audits.any { it.action.contains("حذف عميل") && it.details.contains(clean.name) })
        assertNotNull(sale.id)
    }

    // -------------------------------------------------------------------------
    // (ب) Customer Payment Collection, FIFO & Target Invoice, Cross-Device Receipt
    // -------------------------------------------------------------------------

    @Test
    fun recordCustomerPaymentWithReceipt_fifoAndTargetInvoice_andCrossDeviceUniqueReceipts() = runBlocking {
        val cust = CustomerEntity(id = "c_pay", name = "أحمد محمود", phone = "01055556666", balance = 0.0, creditDays = 15)
        db.customerDao().insertCustomer(cust)

        val t0 = System.currentTimeMillis() - 10 * 86_400_000L
        val sale1 = createCreditSale(cust, 300.0, saleId = "sale_1", dateMillis = t0)
        val sale2 = createCreditSale(cust, 400.0, saleId = "sale_2", dateMillis = t0 + 86_400_000L)

        // Reject future date, non-positive amount, and invalid account
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                repo.recordCustomerPaymentWithReceipt(cust.id, 100.0, cashAccount.id, "", admin, paymentDate = System.currentTimeMillis() + 3_600_000L)
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                repo.recordCustomerPaymentWithReceipt(cust.id, 0.0, cashAccount.id, "", admin)
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                repo.recordCustomerPaymentWithReceipt(cust.id, 100.0, "nonexistent_acc", "", admin)
            }
        }

        // Pay 350 targeting sale2 first -> pays 350 of sale2 (remaining 50), sale1 untouched (remaining 300)
        val rcp1 = repo.recordCustomerPaymentWithReceipt(
            customerId = cust.id,
            amount = 350.0,
            accountId = cashAccount.id,
            notes = "دفعة أولى",
            currentUser = admin,
            paymentMethod = "إنستاباي",
            targetSaleId = sale2.id
        )
        assertEquals(1, rcp1.allocations.size)
        assertEquals(sale2.id, rcp1.allocations[0].saleId)
        assertEquals(350.0, rcp1.allocations[0].amountApplied, 0.001)
        assertEquals(50.0, db.saleDao().getSaleById(sale2.id)!!.remainingAmount, 0.001)
        assertEquals(300.0, db.saleDao().getSaleById(sale1.id)!!.remainingAmount, 0.001)
        assertEquals(350.0, db.customerDao().getCustomerById(cust.id)!!.balance, 0.001)

        // Pay 450 FIFO -> clears sale1 (300), clears sale2 (50), leaves 100 excess credit (balance = -100)
        val rcp2 = repo.recordCustomerPaymentWithReceipt(
            customerId = cust.id,
            amount = 450.0,
            accountId = cashAccount.id,
            notes = "تصفية وزيادة",
            currentUser = admin
        )
        assertEquals(2, rcp2.allocations.size)
        assertEquals(sale1.id, rcp2.allocations[0].saleId)
        assertEquals(300.0, rcp2.allocations[0].amountApplied, 0.001)
        assertEquals(sale2.id, rcp2.allocations[1].saleId)
        assertEquals(50.0, rcp2.allocations[1].amountApplied, 0.001)
        assertEquals(100.0, rcp2.excessCreditAmount, 0.001)
        assertEquals(-100.0, db.customerDao().getCustomerById(cust.id)!!.balance, 0.001)

        // Verify per-invoice PAYMENT rows + excess credit row in customer_ledger
        val rcp2Rows = db.customerLedgerDao().getEntriesByRefNumber(rcp2.receiptNumber)
        assertEquals(3, rcp2Rows.size)
        assertEquals(300.0, rcp2Rows.single { it.refId == sale1.id }.credit, 0.001)
        assertEquals(50.0, rcp2Rows.single { it.refId == sale2.id }.credit, 0.001)
        assertEquals(100.0, rcp2Rows.single { it.refId == null }.credit, 0.001)

        // Single account transaction for rcp2
        val tx2 = db.accountDao().getTransactionByTypeAndRef(TransactionType.CUSTOMER_PAYMENT.name, rcp2.receiptNumber)
        assertNotNull(tx2)
        assertEquals(450.0, tx2!!.amount, 0.001)

        // Cross-device unique receipt numbers (deviceIndex 0 vs deviceIndex 1)
        val repoDev1 = StoreRepository(db = db, deviceIndexProvider = { 1 })
        val cust2 = CustomerEntity(id = "c_dev1", name = "عميل جهاز 2", phone = "01077778888", balance = 500.0)
        db.customerDao().insertCustomer(cust2)
        val rcpDev1 = repoDev1.recordCustomerPaymentWithReceipt(cust2.id, 100.0, cashAccount.id, "دفعة", admin)
        assertNotEquals(rcp1.receiptNumber, rcpDev1.receiptNumber)
        assertTrue(rcpDev1.receiptNumber.startsWith("RCP-"))
    }

    // -------------------------------------------------------------------------
    // (ج) Void Customer Payment + Negative Treasury Guard + Cash Reconciliation
    // -------------------------------------------------------------------------

    @Test
    fun voidCustomerPayment_reversesEverythingToThePenny_andEnforcesGuards() = runBlocking {
        val cust = CustomerEntity(id = "c_void", name = "كريم طارق", phone = "01066667777", balance = 0.0)
        db.customerDao().insertCustomer(cust)
        val sale = createCreditSale(cust, 500.0, saleId = "sale_void_1")

        val receipt = repo.recordCustomerPaymentWithReceipt(cust.id, 300.0, cashAccount.id, "دفعة", admin)
        assertEquals(200.0, db.saleDao().getSaleById(sale.id)!!.remainingAmount, 0.001)
        assertEquals(5300.0, db.accountDao().getAccountById(cashAccount.id)!!.balance, 0.001)

        // Unauthorized user cannot void
        assertThrows(SecurityException::class.java) {
            runBlocking { repo.voidCustomerPayment(receipt.receiptNumber, "خطأ إدخال", salesUser) }
        }
        // Blank reason rejected
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { repo.voidCustomerPayment(receipt.receiptNumber, "   ", admin) }
        }

        // Test non-admin with CUSTOMERS_ADJUST_BALANCE blocked when treasury would go negative
        val supervisor = salesUser.copy(
            id = "user_sup",
            username = "sup1",
            role = UserRole.SALES.name,
            permissions = listOf(Permissions.CUSTOMERS_ADJUST_BALANCE, Permissions.CUSTOMERS_COLLECT).joinToString(",")
        )
        db.userDao().insertUser(supervisor)
        // Drain account balance to 100 so voiding 300 would make it -200
        db.accountDao().updateAccount(db.accountDao().getAccountById(cashAccount.id)!!.copy(balance = 100.0))
        assertThrows(IllegalStateException::class.java) {
            runBlocking { repo.voidCustomerPayment(receipt.receiptNumber, "تصحيح", supervisor) }
        }
        // Restore account balance to 5300 and void via admin
        db.accountDao().updateAccount(db.accountDao().getAccountById(cashAccount.id)!!.copy(balance = 5300.0))
        repo.voidCustomerPayment(receipt.receiptNumber, "المبلغ لم يُستلم فعلياً", admin)

        // Double void rejected
        assertThrows(IllegalStateException::class.java) {
            runBlocking { repo.voidCustomerPayment(receipt.receiptNumber, "مرة ثانية", admin) }
        }

        // Invoice, customer balance, and account balance fully restored
        val restoredSale = db.saleDao().getSaleById(sale.id)!!
        assertEquals(0.0, restoredSale.paidAmount, 0.001)
        assertEquals(500.0, restoredSale.remainingAmount, 0.001)
        assertEquals(500.0, db.customerDao().getCustomerById(cust.id)!!.balance, 0.001)
        assertEquals(5000.0, db.accountDao().getAccountById(cashAccount.id)!!.balance, 0.001)

        // Receipt lookup shows voided = true
        val fetchedReceipt = repo.getReceiptByNumber(receipt.receiptNumber)
        assertNotNull(fetchedReceipt)
        assertTrue(fetchedReceipt!!.isVoided)

        // Expected project cash matches actual account balance to the penny
        assertEquals(5000.0, expectedProjectCashFromDb(), 0.001)
    }

    // -------------------------------------------------------------------------
    // (د) Payment Receipt PDF (A4 & 80mm), WhatsApp Text, Statement PDF & Excel
    // -------------------------------------------------------------------------

    @Test
    fun receiptAndStatementGenerators_produceValidFilesAndText() = runBlocking {
        val settings = db.storeSettingsDao().getSettings()!!
        val cust = CustomerEntity(id = "c_doc", name = "سارة خالد", phone = "01099990000", balance = 0.0)
        db.customerDao().insertCustomer(cust)
        createCreditSale(cust, 400.0, saleId = "sale_doc_1")
        val receipt = repo.recordCustomerPaymentWithReceipt(cust.id, 250.0, cashAccount.id, "دفعة نقدية", admin)

        val waText = CustomerReceiptGenerator.formatWhatsAppReceiptText(receipt, settings)
        assertTrue(waText.contains(receipt.receiptNumber))
        assertTrue(waText.contains("سارة خالد"))
        assertTrue(waText.contains("250.00"))

        val pdfA4 = CustomerReceiptGenerator.generatePaymentReceiptPdf(app, receipt, settings, thermal80mm = false)
        assertNotNull(pdfA4)
        assertTrue(pdfA4!!.exists() && pdfA4.length() > 100)

        val pdfThermal = CustomerReceiptGenerator.generatePaymentReceiptPdf(app, receipt, settings, thermal80mm = true)
        assertNotNull(pdfThermal)
        assertTrue(pdfThermal!!.exists() && pdfThermal.length() > 100)

        val latestCust = db.customerDao().getCustomerById(cust.id)!!
        val stmtPdf = CustomerReceiptGenerator.generateCustomerStatementPdf(
            context = app,
            customer = latestCust,
            settings = settings,
            pageFetcher = { limit, offset -> repo.getCustomerLedgerAscPaged(cust.id, limit, offset) }
        )
        assertNotNull(stmtPdf)
        assertTrue(stmtPdf!!.exists() && stmtPdf.length() > 100)

        val stmtXlsx = CustomerReceiptGenerator.exportCustomerStatementExcel(
            context = app,
            customer = latestCust,
            settings = settings,
            pageFetcher = { limit, offset -> repo.getCustomerLedgerAscPaged(cust.id, limit, offset) }
        )
        assertTrue(stmtXlsx.exists() && stmtXlsx.length() > 100)
    }

    // -------------------------------------------------------------------------
    // (هـ + ز) Migration 19 -> 20, Credit Terms, Due Date, Aging & Reminder Template
    // -------------------------------------------------------------------------

    @Test
    fun migration19To20_addsNewColumnsIndicesAndBackfillsOrdersUpdatedAt_withoutDataLoss() {
        val dbFile = File(app.cacheDir, "mig_19_20_${UUID.randomUUID()}.db")
        val sqlDb = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        // Create v19 tables (subset matching 19.json exact columns before v20)
        sqlDb.execSQL(
            """
            CREATE TABLE customers (
                id TEXT NOT NULL PRIMARY KEY,
                name TEXT NOT NULL,
                phone TEXT NOT NULL,
                address TEXT NOT NULL,
                balance REAL NOT NULL,
                creditLimit REAL NOT NULL,
                notes TEXT NOT NULL,
                isActive INTEGER NOT NULL,
                isUnreliable INTEGER NOT NULL DEFAULT 0,
                unreliableReason TEXT NOT NULL DEFAULT '',
                createdAt INTEGER NOT NULL
            )
            """.trimIndent()
        )
        sqlDb.execSQL(
            """
            CREATE TABLE sales (
                id TEXT NOT NULL PRIMARY KEY,
                invoiceNumber INTEGER NOT NULL,
                customerId TEXT,
                customerName TEXT NOT NULL,
                customerPhone TEXT NOT NULL,
                totalAmount REAL NOT NULL,
                discount REAL NOT NULL,
                taxAmount REAL NOT NULL,
                finalAmount REAL NOT NULL,
                paidAmount REAL NOT NULL,
                remainingAmount REAL NOT NULL,
                returnedAmount REAL NOT NULL,
                paymentMethod TEXT NOT NULL,
                accountId TEXT,
                userId TEXT,
                userName TEXT NOT NULL,
                notes TEXT NOT NULL,
                status TEXT NOT NULL,
                date INTEGER NOT NULL
            )
            """.trimIndent()
        )
        sqlDb.execSQL(
            """
            CREATE TABLE store_settings (
                id INTEGER NOT NULL PRIMARY KEY,
                storeName TEXT NOT NULL,
                phone TEXT NOT NULL,
                whatsapp TEXT NOT NULL,
                defaultCountryCode TEXT NOT NULL DEFAULT '+20',
                address TEXT NOT NULL,
                taxNumber TEXT NOT NULL,
                currencySymbol TEXT NOT NULL,
                showTax INTEGER NOT NULL,
                defaultTaxPercent REAL NOT NULL,
                receiptHeader TEXT NOT NULL,
                receiptFooter TEXT NOT NULL,
                printerPaperWidth TEXT NOT NULL,
                logoPath TEXT NOT NULL,
                showLogoOnInvoice INTEGER NOT NULL,
                showCustomerInfoOnInvoice INTEGER NOT NULL,
                showItemDiscountOnInvoice INTEGER NOT NULL,
                showPaymentDetailsOnInvoice INTEGER NOT NULL,
                showTaxNumberOnInvoice INTEGER NOT NULL,
                invoiceAccentColorHex TEXT NOT NULL,
                invoiceStyle TEXT NOT NULL,
                showCashierNameOnInvoice INTEGER NOT NULL,
                showInvoiceQrCode INTEGER NOT NULL
            )
            """.trimIndent()
        )
        sqlDb.execSQL(
            """
            CREATE TABLE orders (
                id TEXT NOT NULL PRIMARY KEY,
                orderNumber INTEGER NOT NULL,
                customerId TEXT,
                customerName TEXT NOT NULL,
                customerPhone TEXT NOT NULL,
                customerAddress TEXT NOT NULL,
                status TEXT NOT NULL,
                totalAmount REAL NOT NULL,
                discount REAL NOT NULL,
                shippingCost REAL NOT NULL,
                finalAmount REAL NOT NULL,
                paidAmount REAL NOT NULL,
                paymentMethod TEXT NOT NULL,
                notes TEXT NOT NULL,
                deliveryNotes TEXT NOT NULL,
                saleId TEXT,
                createdAt INTEGER NOT NULL,
                deliveredAt INTEGER
            )
            """.trimIndent()
        )
        sqlDb.execSQL(
            """
            CREATE TABLE customer_ledger (
                id TEXT NOT NULL PRIMARY KEY,
                customerId TEXT NOT NULL,
                type TEXT NOT NULL,
                refId TEXT,
                refNumber TEXT NOT NULL,
                debit REAL NOT NULL,
                credit REAL NOT NULL,
                runningBalance REAL NOT NULL,
                notes TEXT NOT NULL,
                date INTEGER NOT NULL
            )
            """.trimIndent()
        )

        // Seed v19 data
        sqlDb.execSQL("INSERT INTO customers VALUES ('c1','عميل قديم','01012345678','',250.0,5000.0,'',1,0,'',1700000000000)")
        sqlDb.execSQL("INSERT INTO sales VALUES ('s1',101,'c1','عميل قديم','01012345678',250.0,0,0,250.0,0,250.0,0,'CREDIT','acc','u1','Admin','','COMPLETED',1700000000000)")
        sqlDb.execSQL("INSERT INTO store_settings (id,storeName,phone,whatsapp,defaultCountryCode,address,taxNumber,currencySymbol,showTax,defaultTaxPercent,receiptHeader,receiptFooter,printerPaperWidth,logoPath,showLogoOnInvoice,showCustomerInfoOnInvoice,showItemDiscountOnInvoice,showPaymentDetailsOnInvoice,showTaxNumberOnInvoice,invoiceAccentColorHex,invoiceStyle,showCashierNameOnInvoice,showInvoiceQrCode) VALUES (1,'متجر','010','010','+20','','','ج.م',0,14.0,'','','80mm','',0,1,1,1,0,'#1E3A5F','MODERN',1,0)")
        sqlDb.execSQL("INSERT INTO orders VALUES ('o1',1,'c1','عميل قديم','01012345678','','NEW',200.0,0,0,200.0,0,'COD','','',NULL,1700000123456,NULL)")
        sqlDb.execSQL("PRAGMA user_version = 19")
        sqlDb.close()

        // Run real MIGRATION_19_20 via SupportSQLiteOpenHelper
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(app)
                .name(dbFile.absolutePath)
                .callback(object : SupportSQLiteOpenHelper.Callback(20) {
                    override fun onCreate(db: SupportSQLiteDatabase) {}
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                        assertEquals(19, oldVersion)
                        assertEquals(20, newVersion)
                        AppDatabase.MIGRATION_19_20.migrate(db)
                    }
                })
                .build()
        )
        val migrated = helper.writableDatabase

        // Verify customers.creditDays default == 0 and data preserved
        migrated.query("SELECT name, balance, creditDays FROM customers WHERE id = 'c1'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("عميل قديم", c.getString(0))
            assertEquals(250.0, c.getDouble(1), 0.001)
            assertEquals(0, c.getInt(2))
        }
        // Verify sales.dueDate is NULL for legacy sales
        migrated.query("SELECT dueDate FROM sales WHERE id = 's1'").use { c ->
            assertTrue(c.moveToFirst())
            assertTrue(c.isNull(0))
        }
        // Verify store_settings.whatsappPaymentReminderTemplate defaulted properly
        migrated.query("SELECT whatsappPaymentReminderTemplate FROM store_settings WHERE id = 1").use { c ->
            assertTrue(c.moveToFirst())
            assertTrue(c.getString(0).contains("{الاسم}"))
        }
        // Verify orders.updatedAt backfilled to createdAt
        migrated.query("SELECT createdAt, updatedAt FROM orders WHERE id = 'o1'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(1700000123456L, c.getLong(0))
            assertEquals(1700000123456L, c.getLong(1))
        }
        // Verify all 3 new indices exist
        val indices = mutableSetOf<String>()
        migrated.query("SELECT name FROM sqlite_master WHERE type = 'index'").use { c ->
            while (c.moveToNext()) indices.add(c.getString(0))
        }
        assertTrue(indices.contains("index_sales_customerId_status_remainingAmount"))
        assertTrue(indices.contains("index_orders_customerId"))
        assertTrue(indices.contains("index_customer_ledger_customerId_refNumber"))

        helper.close()
        dbFile.delete()
    }

    @Test
    fun creditDays_dueDate_debtAgingBuckets_andPaymentReminderTemplate() = runBlocking {
        val cust = CustomerEntity(id = "c_terms", name = "عمر حسن", phone = "01012312312", balance = 0.0, creditDays = 30)
        db.customerDao().insertCustomer(cust)
        val now = System.currentTimeMillis()
        val sale = createCreditSale(cust, 500.0, saleId = "s_due", dateMillis = now)
        assertNotNull(sale.dueDate)
        assertEquals(now + 30L * 86_400_000L, sale.dueDate)

        // Aging buckets across 0-30, 31-60, 61-90, +90 (including legacy dueDate == null)
        val s10 = SaleEntity(id = "a1", invoiceNumber = 1, customerId = "c1", customerName = "أ", finalAmount = 100.0, remainingAmount = 100.0, createdAt = now - 10L * 86_400_000L, dueDate = null)
        val s45 = SaleEntity(id = "a2", invoiceNumber = 2, customerId = "c1", customerName = "أ", finalAmount = 200.0, remainingAmount = 200.0, createdAt = now - 45L * 86_400_000L, dueDate = now - 35L * 86_400_000L)
        val s75 = SaleEntity(id = "a3", invoiceNumber = 3, customerId = "c1", customerName = "أ", finalAmount = 300.0, remainingAmount = 300.0, createdAt = now - 75L * 86_400_000L, dueDate = now - 70L * 86_400_000L)
        val s120 = SaleEntity(id = "a4", invoiceNumber = 4, customerId = "c1", customerName = "أ", finalAmount = 400.0, remainingAmount = 400.0, createdAt = now - 120L * 86_400_000L, dueDate = now - 100L * 86_400_000L)

        val report = CustomerAccountUtils.computeDebtAging(listOf(s10, s45, s75, s120), nowMs = now)
        assertEquals(100.0, report.bucket0To30, 0.001)
        assertEquals(200.0, report.bucket31To60, 0.001)
        assertEquals(300.0, report.bucket61To90, 0.001)
        assertEquals(400.0, report.bucketOver90, 0.001)
        assertEquals(1000.0, report.total, 0.001)

        // Reminder template substitution (default & custom)
        val defaultMsg = CustomerAccountUtils.formatPaymentReminderMessage(
            template = null,
            customerName = "عمر حسن",
            dueAmount = 500.0,
            currency = "ج.م",
            storeName = "متجر النور",
            oldestOverdueInvoiceNumber = 101L,
            oldestOverdueDays = 5
        )
        assertTrue(defaultMsg.contains("عمر حسن"))
        assertTrue(defaultMsg.contains("500.00"))
        assertTrue(defaultMsg.contains("متجر النور"))

        val customMsg = CustomerAccountUtils.formatPaymentReminderMessage(
            template = "مرحباً {الاسم}، المتبقي {المبلغ} {العملة} لدى {المتجر}",
            customerName = "عمر حسن",
            dueAmount = 500.0,
            currency = "ج.م",
            storeName = "متجر النور"
        )
        assertEquals("مرحباً عمر حسن، المتبقي 500.00 ج.م لدى متجر النور", customMsg)
    }

    // -------------------------------------------------------------------------
    // (ح) Merge Duplicate Customers
    // -------------------------------------------------------------------------

    @Test
    fun mergeDuplicateCustomers_requiresAdminPin_relinksAllTablesAndComputesExactBalance() = runBlocking {
        val custA = CustomerEntity(id = "c_A", name = "محمد علي", phone = "01012345678", notes = "عميل VIP", balance = 0.0)
        val custB = CustomerEntity(id = "c_B", name = "محمد علي (مكرر)", phone = "+20 101-234-5678", notes = "فرع ثانٍ", balance = 0.0)
        db.customerDao().insertCustomer(custA)
        db.customerDao().insertCustomer(custB)

        val groups = CustomerAccountUtils.findDuplicateCustomerGroups(listOf(custA, custB))
        assertEquals(1, groups.size)
        assertEquals(2, groups[0].customers.size)

        val saleA = createCreditSale(custA, 300.0, saleId = "sale_mA")
        val saleB = createCreditSale(custB, 200.0, saleId = "sale_mB")
        db.orderDao().insertOrder(OrderEntity(id = "ord_mB", orderNumber = 5, customerId = custB.id, customerName = custB.name, finalAmount = 150.0))

        // Unauthorized rejected
        assertThrows(SecurityException::class.java) {
            runBlocking { repo.mergeDuplicateCustomers(custB.id, custA.id, adminPin, salesUser) }
        }
        // Wrong PIN rejected
        assertThrows(SecurityException::class.java) {
            runBlocking { repo.mergeDuplicateCustomers(custB.id, custA.id, "0000", admin) }
        }

        // Valid merge B -> A
        repo.mergeDuplicateCustomers(custB.id, custA.id, adminPin, admin)

        val mergedA = db.customerDao().getCustomerById(custA.id)!!
        val deactivatedB = db.customerDao().getCustomerById(custB.id)!!
        assertEquals(500.0, mergedA.balance, 0.001)
        assertTrue(mergedA.notes.contains("عميل VIP") && mergedA.notes.contains("فرع ثانٍ"))
        assertFalse(deactivatedB.isActive)
        assertEquals(0.0, deactivatedB.balance, 0.001)

        // All linked rows point to A
        assertEquals(custA.id, db.saleDao().getSaleById(saleB.id)!!.customerId)
        assertEquals(custA.id, db.orderDao().getOrderById("ord_mB")!!.customerId)
        val ledgerA = db.customerLedgerDao().getLedgerForCustomerAscPaged(custA.id, 50, 0)
        assertEquals(2, ledgerA.size)
        assertEquals(500.0, ledgerA.last().runningBalance, 0.001)

        // SyncEvent emitted for merge
        val events = db.syncDao().getAllEvents()
        assertTrue(events.any { it.eventType == SyncEventEntity.TYPE_CUSTOMER_MERGE })
        assertNotNull(saleA.id)
    }

    // -------------------------------------------------------------------------
    // (ط) Credit Limit Check on Deferred Online Order Delivery
    // -------------------------------------------------------------------------

    @Test
    fun orderDelivery_enforcesCreditLimitForNonAdmin_andLogsAdminOverride() = runBlocking {
        val cust = CustomerEntity(id = "c_lim", name = "خالد سعيد", phone = "01088889999", balance = 400.0, creditLimit = 500.0, creditDays = 10)
        db.customerDao().insertCustomer(cust)

        val orderOutcome = repo.createOrder(
            order = OrderEntity(
                id = "ord_lim",
                orderNumber = 1,
                customerId = cust.id,
                customerName = cust.name,
                customerPhone = cust.phone,
                itemsTotal = 200.0,
                finalAmount = 200.0,
                paymentMethod = "آجل",
                paymentStatus = "UNPAID"
            ),
            items = listOf(
                OrderItemEntity(
                    id = "oi_lim",
                    orderId = "ord_lim",
                    productId = product.id,
                    itemType = ItemType.PRODUCT.name,
                    productName = product.name,
                    quantity = 1.0,
                    unitPrice = 200.0,
                    buyCost = 100.0,
                    subtotal = 200.0
                )
            ),
            currentUser = admin
        )

        // Non-admin blocked: 400 + 200 = 600 > 500
        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                repo.updateOrderStatus(orderOutcome.id, OrderStatus.DELIVERED, currentUser = salesUser)
            }
        }

        // Admin allowed with audit log + dueDate set from customer.creditDays
        repo.updateOrderStatus(orderOutcome.id, OrderStatus.DELIVERED, currentUser = admin)
        val delivered = db.orderDao().getOrderById(orderOutcome.id)!!
        assertEquals(OrderStatus.DELIVERED.name, delivered.status)
        assertNotNull(delivered.saleId)
        val generatedSale = db.saleDao().getSaleById(delivered.saleId!!)!!
        assertNotNull(generatedSale.dueDate)

        val audits = db.auditLogDao().getLogsPaged(20).first()
        assertTrue(audits.any { it.action.contains("تجاوز الحد الائتماني") })
    }

    // -------------------------------------------------------------------------
    // Full Penny-to-Penny Financial Reconciliation
    // -------------------------------------------------------------------------

    @Test
    fun fullLifecycle_reconcilesCustomerBalanceLedgerAndTreasuryToThePenny() = runBlocking {
        val cust = CustomerEntity(id = "c_rec", name = "يوسف علي", phone = "01020203030", balance = 0.0)
        db.customerDao().insertCustomer(cust)

        // 1. Credit sale 600.50
        val sale1 = createCreditSale(cust, 600.50, saleId = "s_rec1")
        // 2. Partial payment 200.25
        val rcp1 = repo.recordCustomerPaymentWithReceipt(cust.id, 200.25, cashAccount.id, "جزئي", admin)
        // 3. Void that payment -> back to 600.50
        repo.voidCustomerPayment(rcp1.receiptNumber, "تصحيح", admin)
        // 4. Full payment + excess credit: 700.75 (clears 600.50 + 100.25 excess credit -> balance = -100.25)
        repo.recordCustomerPaymentWithReceipt(cust.id, 700.75, cashAccount.id, "تصفية", admin)
        // 5. Credit sale 250.00 -> balance = 149.75
        createCreditSale(cust, 250.00, saleId = "s_rec2")
        // 6. Manual adjustment to 100.00 (-49.75)
        repo.adjustCustomerBalance(cust.id, 100.00, "خصم تسوية", admin)

        val finalCust = db.customerDao().getCustomerById(cust.id)!!
        val ledger = db.customerLedgerDao().getLedgerForCustomerAscPaged(cust.id, 100, 0)
        val ledgerSum = round2(ledger.sumOf { it.debit - it.credit })
        assertEquals(100.00, finalCust.balance, 0.001)
        assertEquals(finalCust.balance, ledgerSum, 0.001)
        assertEquals(finalCust.balance, ledger.last().runningBalance, 0.001)

        // Treasury matches ProjectCashCalculator
        val actualCash = db.accountDao().getAccountById(cashAccount.id)!!.balance
        assertEquals(actualCash, expectedProjectCashFromDb(), 0.001)
        assertNotNull(sale1.id)
    }

    // -------------------------------------------------------------------------
    // 2-Device P2P Sync: Void Payment + Offline Merge Conflict Convergence
    // -------------------------------------------------------------------------

    @Test
    fun twoDeviceSync_voidPaymentAndOfflineMerge_convergeIdentically() = runBlocking {
        val transport = InMemoryDriveSyncTransport(nowProvider = { nowMs })
        val devA = createSyncNode(transport, "dev_p2_A", "جهاز A", 0)
        val devB = createSyncNode(transport, "dev_p2_B", "جهاز B", 0)
        val token = "tok_p2"
        val pass = "MatgariP2#2026!"

        devA.db.userDao().insertUser(admin)
        devA.db.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1, storeName = "متجر النور"))
        devA.db.categoryDao().insertCategory(CategoryEntity(id = "cat_1", name = "عام"))
        devA.db.accountDao().insertAccount(AccountEntity(id = "acc_cash", name = "الخزينة", type = "CASH", balance = 5000.0, isDefault = true))
        devA.db.accountDao().insertTransaction(FinancialTransactionEntity(id = "tx_cap", accountId = "acc_cash", type = TransactionType.INITIAL_BALANCE.name, amount = 5000.0, notes = "رأس مال"))
        devA.db.productDao().insertProduct(ProductEntity(id = "prod_1", name = "صنف 1", categoryId = "cat_1", buyPrice = 100.0, sellPrice = 200.0, currentStock = 50.0))

        val cMain = CustomerEntity(id = "cust_main", name = "طارق علي", phone = "01090001111", balance = 0.0)
        val cDup = CustomerEntity(id = "cust_dup", name = "طارق علي مكرر", phone = "+201090001111", balance = 0.0)
        devA.db.customerDao().insertCustomer(cMain)
        devA.db.customerDao().insertCustomer(cDup)

        devA.engine.createNewStore(token, "store_p2_sync", "متجر النور", pass, admin).getOrThrow()
        nowMs += 1_000L
        val join = devB.engine.connectToExistingStore(token, pass).getOrThrow()
        assertTrue(join is ConnectToStoreResult.Connected)

        // Scenario 1: Device A creates credit sale (300), collects 200, then voids payment -> sync to B
        nowMs += 1_000L
        val saleA = SaleEntity(
            id = "sale_sync_1",
            invoiceNumber = 1001L,
            customerId = cMain.id,
            customerName = cMain.name,
            totalAmount = 300.0,
            finalAmount = 300.0,
            paidAmount = 0.0,
            remainingAmount = 300.0,
            paymentMethod = "آجل",
            accountId = "acc_cash"
        )
        devA.repo.createSale(
            saleA,
            listOf(SaleItemEntity(id = "si_sync_1", saleId = saleA.id, productId = "prod_1", itemType = ItemType.PRODUCT.name, productName = "صنف 1", quantity = 1.0, unitPrice = 300.0, buyCost = 100.0, subtotal = 300.0)),
            currentUser = admin
        )
        val rcpA = devA.repo.recordCustomerPaymentWithReceipt(cMain.id, 200.0, "acc_cash", "دفعة", admin)
        devA.repo.voidCustomerPayment(rcpA.receiptNumber, "خطأ", admin)

        nowMs += 1_000L
        devA.engine.syncNow(token).getOrThrow()
        nowMs += 1_000L
        devB.engine.syncNow(token).getOrThrow()

        assertEquals(300.0, devB.db.saleDao().getSaleById(saleA.id)!!.remainingAmount, 0.001)
        assertEquals(300.0, devB.db.customerDao().getCustomerById(cMain.id)!!.balance, 0.001)
        assertEquals(5000.0, devB.db.accountDao().getAccountById("acc_cash")!!.balance, 0.001)

        // Scenario 2: Offline — A merges cust_dup into cust_main while B creates a 150 credit sale on cust_dup
        nowMs += 1_000L
        devA.repo.mergeDuplicateCustomers(cDup.id, cMain.id, adminPin, admin)

        nowMs += 1_000L
        val saleOnDupB = SaleEntity(
            id = "sale_dup_B",
            invoiceNumber = 2001L,
            customerId = cDup.id,
            customerName = cDup.name,
            totalAmount = 150.0,
            finalAmount = 150.0,
            paidAmount = 0.0,
            remainingAmount = 150.0,
            paymentMethod = "آجل",
            accountId = "acc_cash"
        )
        devB.repo.createSale(
            saleOnDupB,
            listOf(SaleItemEntity(id = "si_dup_B", saleId = saleOnDupB.id, productId = "prod_1", itemType = ItemType.PRODUCT.name, productName = "صنف 1", quantity = 1.0, unitPrice = 150.0, buyCost = 100.0, subtotal = 150.0)),
            currentUser = admin
        )

        // Sync both ways (A -> B -> A -> B) to full convergence
        nowMs += 1_000L
        devA.engine.syncNow(token).getOrThrow()
        nowMs += 1_000L
        devB.engine.syncNow(token).getOrThrow()
        nowMs += 1_000L
        devA.engine.syncNow(token).getOrThrow()
        nowMs += 1_000L
        devB.engine.syncNow(token).getOrThrow()

        // Both devices remapped sale_dup_B to cust_main and have exact combined balance = 450.0
        assertEquals(cMain.id, devA.db.saleDao().getSaleById(saleOnDupB.id)!!.customerId)
        assertEquals(cMain.id, devB.db.saleDao().getSaleById(saleOnDupB.id)!!.customerId)
        assertEquals(450.0, devA.db.customerDao().getCustomerById(cMain.id)!!.balance, 0.001)
        assertEquals(450.0, devB.db.customerDao().getCustomerById(cMain.id)!!.balance, 0.001)
        assertFalse(devA.db.customerDao().getCustomerById(cDup.id)!!.isActive)
        assertFalse(devB.db.customerDao().getCustomerById(cDup.id)!!.isActive)
    }

    // -------------------------------------------------------------------------
    // Performance Benchmark: 10,000+ Customer Ledger Rows
    // -------------------------------------------------------------------------

    @Test
    fun performanceBenchmark_10kLedgerRows_profileAggregateAndPagedQueryStayFast() = runBlocking {
        val cust = CustomerEntity(id = "c_perf", name = "عميل ضخم", phone = "01000009999", balance = 5000.0)
        db.customerDao().insertCustomer(cust)

        val baseTime = 1_700_000_000_000L
        val batch = ArrayList<CustomerLedgerEntryEntity>(10_000)
        var running = 0.0
        for (i in 1..10_000) {
            val isDebit = (i % 2 == 1)
            val debit = if (isDebit) 10.0 else 0.0
            val credit = if (!isDebit) 9.0 else 0.0
            running = round2(running + debit - credit)
            batch.add(
                CustomerLedgerEntryEntity(
                    id = "perf_led_$i",
                    customerId = cust.id,
                    type = if (isDebit) CustomerLedgerType.SALE.name else CustomerLedgerType.PAYMENT.name,
                    refNumber = if (isDebit) "INV-$i" else "RCP-$i",
                    debit = debit,
                    credit = credit,
                    runningBalance = running,
                    notes = "سطر اختبار $i",
                    date = baseTime + i * 1000L
                )
            )
        }
        // Insert in chunks to simulate a large production ledger
        batch.chunked(500).forEach { chunk ->
            db.runInTransaction {
                runBlocking {
                    chunk.forEach { db.customerLedgerDao().insertEntry(it) }
                }
            }
        }

        // Warm-up + measured SQL aggregate & paginated query
        val aggregateMs = measureTimeMillis {
            val agg = repo.getCustomerProfileAggregate(cust.id)
            assertEquals(10_000, agg.ledgerCount)
        }
        val pagedMs = measureTimeMillis {
            val page = repo.getCustomerLedgerPaged(cust.id, limit = 50, offset = 0)
            assertEquals(50, page.size)
            assertEquals("perf_led_10000", page.first().id)
        }
        println("BENCHMARK_10K_LEDGER: aggregateMs=${aggregateMs}ms, paged50Ms=${pagedMs}ms")
        assertTrue("getCustomerProfileAggregate too slow: ${aggregateMs}ms", aggregateMs < 1500L)
        assertTrue("getCustomerLedgerPaged(50) too slow: ${pagedMs}ms", pagedMs < 1500L)
    }
}
