package com.example

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import org.robolectric.Shadows
import com.example.cloud.ConnectToStoreResult
import com.example.cloud.InMemoryDriveSyncTransport
import com.example.cloud.SyncEngine
import com.example.cloud.SyncKeyStore
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.ui.MainViewModel
import com.example.util.*
import com.example.util.invoice.InvoiceDocument
import com.example.util.invoice.InvoicePaymentLine
import com.example.util.invoice.InvoiceRenderer
import com.example.util.invoice.PaperSpec
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FeatureASplitPaymentTest {

    private lateinit var app: MatgariApp
    private lateinit var db: AppDatabase
    private lateinit var repo: StoreRepository
    private lateinit var admin: UserEntity
    private lateinit var accCash: AccountEntity
    private lateinit var accCard: AccountEntity
    private lateinit var accWallet: AccountEntity
    private lateinit var customer: CustomerEntity
    private lateinit var product: ProductEntity

    private val openDbs = mutableListOf<AppDatabase>()
    private var nowMs = System.currentTimeMillis()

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
        val hash = SecurityUtils.hashPin("7531", salt)
        admin = UserEntity(
            id = "u_admin_a",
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
        db.userDao().insertUser(admin)
        db.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1, storeName = "متجر النور", currencySymbol = "ج.م"))
        db.categoryDao().insertCategory(CategoryEntity(id = "cat_a", name = "عام"))

        accCash = AccountEntity(id = "acc_cash", name = "الخزينة النقدية", type = "CASH", balance = 1000.0, isDefault = true)
        accCard = AccountEntity(id = "acc_card", name = "حساب البنك (فيزا)", type = "BANK", balance = 2000.0, isDefault = false)
        accWallet = AccountEntity(id = "acc_wallet", name = "فودافون كاش", type = "WALLET", balance = 500.0, isDefault = false)
        db.accountDao().insertAccounts(listOf(accCash, accCard, accWallet))
        db.accountDao().insertTransactions(
            listOf(
                FinancialTransactionEntity(id = "init_cash", accountId = accCash.id, type = TransactionType.INITIAL_BALANCE.name, amount = 1000.0, notes = "رصيد افتتاحي"),
                FinancialTransactionEntity(id = "init_card", accountId = accCard.id, type = TransactionType.INITIAL_BALANCE.name, amount = 2000.0, notes = "رصيد افتتاحي"),
                FinancialTransactionEntity(id = "init_wallet", accountId = accWallet.id, type = TransactionType.INITIAL_BALANCE.name, amount = 500.0, notes = "رصيد افتتاحي")
            )
        )

        customer = CustomerEntity(id = "cust_a", name = "أحمد محمود", phone = "01012345678", balance = 0.0, creditLimit = 5000.0)
        db.customerDao().insertCustomer(customer)

        product = ProductEntity(
            id = "prod_a",
            name = "تيشيرت قطن",
            categoryId = "cat_a",
            itemType = ItemType.PRODUCT.name,
            buyPrice = 60.0,
            sellPrice = 100.0,
            currentStock = 50.0,
            minStock = 5.0
        )
        db.productDao().insertProduct(product)
        db.stockMovementDao().insertMovement(
            StockMovementEntity(
                id = "init_stock_a",
                productId = product.id,
                productName = product.name,
                type = StockMovementType.ADJUSTMENT_INCREASE.name,
                quantityChange = 50.0,
                remainingStockAfter = 50.0,
                notes = "رصيد افتتاحي"
            )
        )
    }

    @After
    fun tearDown() {
        openDbs.forEach { runCatching { it.close() } }
        openDbs.clear()
    }

    private suspend fun assertAccountingIntegrity(targetDb: AppDatabase = db) {
        val discrepancies = IntegrityChecker(targetDb).checkAll()
        assertTrue("Expected zero integrity discrepancies, found: $discrepancies", discrepancies.isEmpty())

        val totals = targetDb.accountDao().getCumulativeTotalsByTypeUntilSync(Long.MAX_VALUE)
            .associate { it.type to it.total }
        val cashSummary = ProjectCashCalculator.calculateCumulative(totals)
        val actualAccountsSum = sumMoney(targetDb.accountDao().getAllAccountsList().map { it.balance })
        assertEquals(
            "expectedProjectCash must equal sum of all account balances",
            actualAccountsSum,
            cashSummary.expectedProjectCash,
            0.005
        )
    }

    private fun createSyncNode(
        transport: InMemoryDriveSyncTransport,
        id: String,
        name: String,
        initialIndex: Int
    ): DeviceNode {
        val nodeDb = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        openDbs.add(nodeDb)
        val ksPrefsName = "ks_fa_${id}_${UUID.randomUUID()}"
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

    @Test
    fun splitSale_threeLinesCashCardCredit_updatesAllAccountsLedgerAndReportsAccurately() = runBlocking {
        // Invoice of 500.00: 150 Cash + 200 Card + 150 Credit
        val saleId = "sale_split_3"
        val sale = SaleEntity(
            id = saleId,
            customerId = customer.id,
            customerName = customer.name,
            totalAmount = 500.0,
            discountAmount = 0.0,
            taxAmount = 0.0,
            finalAmount = 500.0,
            paidAmount = 350.0,
            remainingAmount = 150.0,
            paymentMethod = "مختلط",
            accountId = accCard.id
        )
        val item = SaleItemEntity(
            id = "si_split_3",
            saleId = saleId,
            productId = product.id,
            productName = product.name,
            itemType = ItemType.PRODUCT.name,
            quantity = 5.0,
            unitPrice = 100.0,
            buyCost = 60.0,
            subtotal = 500.0
        )
        val lines = listOf(
            SalePaymentLine(method = "نقدي", accountId = accCash.id, amount = 150.0),
            SalePaymentLine(method = "فيزا / بطاقة", accountId = accCard.id, amount = 200.0),
            SalePaymentLine(method = SplitPaymentCalculator.CREDIT_METHOD_LABEL, accountId = null, amount = 150.0)
        )

        val saved = repo.createSale(sale, listOf(item), currentUser = admin, paymentLines = lines)

        assertEquals(SplitPaymentCalculator.MIXED_PAYMENT_LABEL, saved.paymentMethod)
        assertEquals("accountId compatibility field should be largest paid account", accCard.id, saved.accountId)
        assertEquals(350.0, saved.paidAmount, 0.001)
        assertEquals(350.0, saved.paidAtSale, 0.001)
        assertEquals(150.0, saved.remainingAmount, 0.001)
        assertEquals(150.0, saved.creditAtSale, 0.001)
        assertEquals(saved.finalAmount, round2(saved.paidAmount + saved.remainingAmount), 0.001)

        // Check account balances
        assertEquals(1150.0, db.accountDao().getAccountById(accCash.id)!!.balance, 0.001)
        assertEquals(2200.0, db.accountDao().getAccountById(accCard.id)!!.balance, 0.001)
        assertEquals(500.0, db.accountDao().getAccountById(accWallet.id)!!.balance, 0.001)

        // Check exactly 2 SALE_PAYMENT rows (credit line NOT recorded as SALE_PAYMENT)
        val salePaymentTxs = db.accountDao().getTransactionsByReference(TransactionType.SALE_PAYMENT.name, saved.id)
        assertEquals(2, salePaymentTxs.size)
        assertEquals(350.0, sumMoney(salePaymentTxs.map { it.amount }), 0.001)

        // Check customer ledger & balance
        val updatedCust = db.customerDao().getCustomerById(customer.id)!!
        assertEquals(150.0, updatedCust.balance, 0.001)

        // Check breakdown query
        val breakdown = repo.getSalePaymentBreakdown(saved.id)
        assertEquals(2, breakdown.size)
        assertEquals("نقدي", breakdown[0].method)
        assertEquals(150.0, breakdown[0].amount, 0.001)
        assertEquals("فيزا / بطاقة", breakdown[1].method)
        assertEquals(200.0, breakdown[1].amount, 0.001)

        // Check payment method report accurately splits 500 across Cash/Card/Credit
        val reportRows = repo.getSalesPaymentMethodBreakdown(0L, Long.MAX_VALUE)
        val byMethod = reportRows.associateBy { it.method }
        assertEquals(150.0, byMethod["نقدي"]!!.totalAmount, 0.001)
        assertEquals(200.0, byMethod["فيزا / بطاقة"]!!.totalAmount, 0.001)
        assertEquals(150.0, byMethod[SplitPaymentCalculator.CREDIT_METHOD_LABEL]!!.totalAmount, 0.001)
        assertEquals(500.0, sumMoney(reportRows.map { it.totalAmount }), 0.001)

        assertAccountingIntegrity()
    }

    @Test
    fun splitSale_validationRejectsOverpaymentInvalidAccountZeroLineAndCashCustomerCredit() = runBlocking {
        val baseSale = SaleEntity(
            id = "sale_val_1",
            customerId = customer.id,
            customerName = customer.name,
            totalAmount = 200.0,
            finalAmount = 200.0,
            paidAmount = 200.0,
            remainingAmount = 0.0
        )
        val item = SaleItemEntity(
            id = "si_val_1",
            saleId = baseSale.id,
            productId = product.id,
            productName = product.name,
            itemType = ItemType.PRODUCT.name,
            quantity = 2.0,
            unitPrice = 100.0,
            buyCost = 60.0,
            subtotal = 200.0
        )

        // 1. Sum > finalAmount -> rejected
        val exOver = runCatching {
            repo.createSale(
                baseSale.copy(id = "s_over"),
                listOf(item.copy(id = "si_over", saleId = "s_over")),
                currentUser = admin,
                paymentLines = listOf(
                    SalePaymentLine("نقدي", accCash.id, 120.0),
                    SalePaymentLine("فيزا / بطاقة", accCard.id, 100.0)
                )
            )
        }.exceptionOrNull()
        assertTrue(exOver is IllegalArgumentException)

        // 2. Non-existent account -> rejected with zero DB side effects
        val exBadAcc = runCatching {
            repo.createSale(
                baseSale.copy(id = "s_badacc"),
                listOf(item.copy(id = "si_badacc", saleId = "s_badacc")),
                currentUser = admin,
                paymentLines = listOf(
                    SalePaymentLine("نقدي", accCash.id, 100.0),
                    SalePaymentLine("فيزا / بطاقة", "non_existent_account", 100.0)
                )
            )
        }.exceptionOrNull()
        assertTrue(exBadAcc is IllegalArgumentException)
        assertEquals(1000.0, db.accountDao().getAccountById(accCash.id)!!.balance, 0.001)

        // 3. Zero/negative line amount -> rejected
        val exZero = runCatching {
            repo.createSale(
                baseSale.copy(id = "s_zero"),
                listOf(item.copy(id = "si_zero", saleId = "s_zero")),
                currentUser = admin,
                paymentLines = listOf(
                    SalePaymentLine("نقدي", accCash.id, 0.0),
                    SalePaymentLine("فيزا / بطاقة", accCard.id, 200.0)
                )
            )
        }.exceptionOrNull()
        assertTrue(exZero is IllegalArgumentException)

        // 4. Credit remainder on cash customer -> rejected
        val exCashCredit = runCatching {
            repo.createSale(
                baseSale.copy(id = "s_cash_credit", customerId = null, customerName = "عميل نقدي"),
                listOf(item.copy(id = "si_cash_credit", saleId = "s_cash_credit")),
                currentUser = admin,
                paymentLines = listOf(
                    SalePaymentLine("نقدي", accCash.id, 100.0),
                    SalePaymentLine("فيزا / بطاقة", accCard.id, 50.0)
                )
            )
        }.exceptionOrNull()
        assertTrue(exCashCredit is IllegalStateException)

        assertAccountingIntegrity()
    }

    @Test
    fun splitSale_cashTenderedGreaterThanApplied_calculatesChangeAndSavesAppliedOnly() = runBlocking {
        // Invoice 300: 120 Cash (customer tenders 200 -> 80 change due) + 180 Card
        val lines = listOf(
            SalePaymentLine(method = "نقدي", accountId = accCash.id, amount = 120.0, tenderedAmount = 200.0),
            SalePaymentLine(method = "فيزا / بطاقة", accountId = accCard.id, amount = 180.0)
        )
        val normalized = SplitPaymentCalculator.validateAndNormalize(lines, 300.0)
        assertEquals(80.0, normalized.totalCashChangeDue, 0.001)
        assertEquals(300.0, normalized.totalPaid, 0.001)
        assertEquals(0.0, normalized.remainingAmount, 0.001)

        val sale = SaleEntity(
            id = "sale_tender",
            customerId = null,
            customerName = "عميل نقدي",
            totalAmount = 300.0,
            finalAmount = 300.0,
            paidAmount = 300.0,
            remainingAmount = 0.0
        )
        val item = SaleItemEntity(
            id = "si_tender",
            saleId = sale.id,
            productId = product.id,
            productName = product.name,
            itemType = ItemType.PRODUCT.name,
            quantity = 3.0,
            unitPrice = 100.0,
            buyCost = 60.0,
            subtotal = 300.0
        )
        val saved = repo.createSale(sale, listOf(item), currentUser = admin, paymentLines = lines)
        assertEquals(300.0, saved.paidAmount, 0.001)
        // Only 120 saved to cash account (NOT 200!)
        assertEquals(1120.0, db.accountDao().getAccountById(accCash.id)!!.balance, 0.001)
        assertEquals(2180.0, db.accountDao().getAccountById(accCard.id)!!.balance, 0.001)
        assertAccountingIntegrity()
    }

    @Test
    fun voidSale_onSplitPaidSale_reversesEveryPaidAccountAndCustomerDebtToThePenny() = runBlocking {
        val saleId = "sale_void_split"
        val sale = SaleEntity(
            id = saleId,
            customerId = customer.id,
            customerName = customer.name,
            totalAmount = 600.0,
            finalAmount = 600.0,
            paidAmount = 450.0,
            remainingAmount = 150.0
        )
        val item = SaleItemEntity(
            id = "si_void_split",
            saleId = saleId,
            productId = product.id,
            productName = product.name,
            itemType = ItemType.PRODUCT.name,
            quantity = 6.0,
            unitPrice = 100.0,
            buyCost = 60.0,
            subtotal = 600.0
        )
        val lines = listOf(
            SalePaymentLine("نقدي", accCash.id, 100.0),
            SalePaymentLine("فيزا / بطاقة", accCard.id, 200.0),
            SalePaymentLine("محفظة إلكترونية", accWallet.id, 150.0),
            SalePaymentLine(SplitPaymentCalculator.CREDIT_METHOD_LABEL, null, 150.0)
        )
        val saved = repo.createSale(sale, listOf(item), currentUser = admin, paymentLines = lines)

        assertEquals(1100.0, db.accountDao().getAccountById(accCash.id)!!.balance, 0.001)
        assertEquals(2200.0, db.accountDao().getAccountById(accCard.id)!!.balance, 0.001)
        assertEquals(650.0, db.accountDao().getAccountById(accWallet.id)!!.balance, 0.001)
        assertEquals(150.0, db.customerDao().getCustomerById(customer.id)!!.balance, 0.001)
        assertEquals(44.0, db.productDao().getProductById(product.id)!!.currentStock, 0.001)

        repo.voidSale(saved.id, "إلغاء بطلب العميل", admin)

        // Every account returns to exact starting balance
        assertEquals(1000.0, db.accountDao().getAccountById(accCash.id)!!.balance, 0.001)
        assertEquals(2000.0, db.accountDao().getAccountById(accCard.id)!!.balance, 0.001)
        assertEquals(500.0, db.accountDao().getAccountById(accWallet.id)!!.balance, 0.001)
        assertEquals(0.0, db.customerDao().getCustomerById(customer.id)!!.balance, 0.001)
        assertEquals(50.0, db.productDao().getProductById(product.id)!!.currentStock, 0.001)

        // 3 separate negative ADJUSTMENT transactions created
        val adjTxs = db.accountDao().getTransactionsByReference(TransactionType.ADJUSTMENT.name, saved.id)
        assertEquals(3, adjTxs.size)
        assertEquals(-450.0, sumMoney(adjTxs.map { it.amount }), 0.001)

        assertAccountingIntegrity()
    }

    @Test
    fun saleReturn_partialAndFullOnSplitPaidSale_proportionalAutoAndExplicitAccount() = runBlocking {
        // Sale of 3 units @ 100 = 300: 100 Cash + 100 Card + 100 Wallet (1/3 each -> tests penny rounding too!)
        val saleId = "sale_ret_split"
        val sale = SaleEntity(
            id = saleId,
            customerId = null,
            customerName = "عميل نقدي",
            totalAmount = 300.0,
            finalAmount = 300.0,
            paidAmount = 300.0,
            remainingAmount = 0.0
        )
        val item = SaleItemEntity(
            id = "si_ret_split",
            saleId = saleId,
            productId = product.id,
            productName = product.name,
            itemType = ItemType.PRODUCT.name,
            quantity = 3.0,
            unitPrice = 100.0,
            buyCost = 60.0,
            subtotal = 300.0
        )
        val lines = listOf(
            SalePaymentLine("نقدي", accCash.id, 100.0),
            SalePaymentLine("فيزا / بطاقة", accCard.id, 100.0),
            SalePaymentLine("محفظة إلكترونية", accWallet.id, 100.0)
        )
        val saved = repo.createSale(sale, listOf(item), currentUser = admin, paymentLines = lines)

        // 1. Partial return of 1 unit (100.00) with auto-distribute across 3 accounts -> 33.33 + 33.33 + 33.34 = 100.00!
        repo.createSaleReturn(
            saleId = saved.id,
            itemsToReturn = listOf(
                ReturnItemEntity(
                    returnId = "",
                    saleItemId = item.id,
                    productId = product.id,
                    productName = product.name,
                    quantity = 1.0,
                    unitPrice = 100.0,
                    subtotal = 100.0
                )
            ),
            reason = "مرتجع جزئي تلقائي",
            refundAccountId = null,
            currentUser = admin,
            refundMode = "AUTO",
            autoDistributeRefund = true
        )

        val refundTxsAfterPartial = db.accountDao().getTransactionsByReference(TransactionType.SALE_RETURN_REFUND.name, saved.id)
        assertEquals(3, refundTxsAfterPartial.size)
        assertEquals(100.0, sumMoney(refundTxsAfterPartial.map { it.amount }), 0.001)
        assertEquals(1066.67, db.accountDao().getAccountById(accCash.id)!!.balance, 0.005)
        assertEquals(2066.67, db.accountDao().getAccountById(accCard.id)!!.balance, 0.005)
        assertEquals(566.66, db.accountDao().getAccountById(accWallet.id)!!.balance, 0.005)
        assertAccountingIntegrity()

        // 2. Remaining return of 2 units (200.00) to explicit single account (accCash)
        repo.createSaleReturn(
            saleId = saved.id,
            itemsToReturn = listOf(
                ReturnItemEntity(
                    returnId = "",
                    saleItemId = item.id,
                    productId = product.id,
                    productName = product.name,
                    quantity = 2.0,
                    unitPrice = 100.0,
                    subtotal = 200.0
                )
            ),
            reason = "مرتجع باقي الفاتورة من الخزينة",
            refundAccountId = accCash.id,
            currentUser = admin,
            refundMode = "CASH",
            autoDistributeRefund = false
        )

        assertEquals(866.67, db.accountDao().getAccountById(accCash.id)!!.balance, 0.005)
        val finalSale = db.saleDao().getSaleById(saved.id)!!
        assertEquals(SaleStatus.RETURNED.name, finalSale.status)
        assertEquals(300.0, finalSale.returnedAmount, 0.001)
        assertAccountingIntegrity()
    }

    @Test
    fun invoiceRenderingAndWhatsAppMessage_includeSplitPaymentBreakdown() = runBlocking {
        val settings = StoreSettingsEntity(id = 1, storeName = "متجر النور", currencySymbol = "ج.م")
        val sale = SaleEntity(
            id = "sale_doc",
            invoiceNumber = 1055L,
            customerId = customer.id,
            customerName = customer.name,
            totalAmount = 400.0,
            finalAmount = 400.0,
            paidAmount = 300.0,
            remainingAmount = 100.0,
            paymentMethod = SplitPaymentCalculator.MIXED_PAYMENT_LABEL,
            accountId = accCard.id
        )
        val item = SaleItemEntity(
            id = "si_doc",
            saleId = sale.id,
            productId = product.id,
            productName = product.name,
            quantity = 4.0,
            unitPrice = 100.0,
            buyCost = 60.0,
            subtotal = 400.0
        )
        val breakdown = listOf(
            SalePaymentBreakdownItem("نقدي", accCash.id, accCash.name, 100.0),
            SalePaymentBreakdownItem("فيزا / بطاقة", accCard.id, accCard.name, 200.0)
        )

        // WhatsApp message contains all lines + remaining
        val waMessage = ShareHelper.buildInvoiceWhatsAppMessage(sale, listOf(item), settings, breakdown)
        assertTrue(waMessage.contains("تفاصيل الدفع (مختلط)"))
        assertTrue(waMessage.contains("نقدي"))
        assertTrue(waMessage.contains("100.00"))
        assertTrue(waMessage.contains("فيزا / بطاقة"))
        assertTrue(waMessage.contains("200.00"))
        assertTrue(waMessage.contains("آجل (متبقي)"))

        // PDF A4 & Thermal 80mm render cleanly with paymentLines
        val doc = InvoiceDocument.fromSale(
            sale = sale,
            items = listOf(item),
            settings = settings,
            customerPhone = customer.phone,
            paymentLines = breakdown.map { InvoicePaymentLine(it.method, it.accountName, it.amount) }
        )
        assertEquals(2, doc.paymentLines.size)

        val pdfFile = InvoiceRenderer.renderToPdfFile(app, doc, settings.copy(invoicePaperSize = PaperSpec.A4.code))
        assertNotNull("A4 PDF should render cleanly with split payment breakdown", pdfFile)
        assertTrue("PDF should be non-empty", pdfFile!!.length() > 100L)
        val header = pdfFile.readBytes().copyOfRange(0, 5).toString(Charsets.US_ASCII)
        assertEquals("%PDF-", header)

        val thermalBmp = InvoiceRenderer.renderThermalBitmap(app, doc, settings, PaperSpec.THERMAL_80)
        assertNotNull("Thermal 80mm bitmap should render cleanly", thermalBmp)
        assertTrue("Thermal bitmap should have positive height", thermalBmp.height > 200)
        thermalBmp.recycle()
    }

    @Test
    fun twoDeviceSync_splitSaleAndProportionalReturn_convergeIdentically() = runBlocking {
        val transport = InMemoryDriveSyncTransport(nowProvider = { nowMs })
        val devA = createSyncNode(transport, "dev_sp_A", "جهاز A", 0)
        val devB = createSyncNode(transport, "dev_sp_B", "جهاز B", 0)
        val token = "tok_split_sync"
        val pass = "MatgariSplit#2026!"

        devA.db.userDao().insertUser(admin)
        devA.db.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1, storeName = "متجر النور"))
        devA.db.categoryDao().insertCategory(CategoryEntity(id = "cat_s", name = "عام"))
        devA.db.accountDao().insertAccounts(listOf(accCash, accCard))
        devA.db.accountDao().insertTransactions(
            listOf(
                FinancialTransactionEntity(id = "s_init_cash", accountId = accCash.id, type = TransactionType.INITIAL_BALANCE.name, amount = 1000.0, notes = "رأس مال"),
                FinancialTransactionEntity(id = "s_init_card", accountId = accCard.id, type = TransactionType.INITIAL_BALANCE.name, amount = 2000.0, notes = "رأس مال")
            )
        )
        devA.db.customerDao().insertCustomer(customer)
        devA.db.productDao().insertProduct(product)
        devA.db.stockMovementDao().insertMovement(
            StockMovementEntity(
                id = "s_init_stk",
                productId = product.id,
                productName = product.name,
                type = StockMovementType.ADJUSTMENT_INCREASE.name,
                quantityChange = 50.0,
                remainingStockAfter = 50.0,
                notes = "رصيد افتتاحي"
            )
        )

        devA.engine.createNewStore(token, "store_split_sync", "متجر النور", pass, admin).getOrThrow()
        nowMs += 1_000L
        assertTrue(devB.engine.connectToExistingStore(token, pass).getOrThrow() is ConnectToStoreResult.Connected)

        // Device A creates a 3-line split sale (500 = 150 Cash + 250 Card + 100 Credit)
        nowMs += 1_000L
        val saleId = "sale_sync_split_1"
        val saleItem = SaleItemEntity(
            id = "si_sync_split_1",
            saleId = saleId,
            productId = product.id,
            productName = product.name,
            itemType = ItemType.PRODUCT.name,
            quantity = 5.0,
            unitPrice = 100.0,
            buyCost = 60.0,
            subtotal = 500.0
        )
        devA.repo.createSale(
            sale = SaleEntity(
                id = saleId,
                customerId = customer.id,
                customerName = customer.name,
                totalAmount = 500.0,
                finalAmount = 500.0,
                paidAmount = 400.0,
                remainingAmount = 100.0
            ),
            items = listOf(saleItem),
            currentUser = admin,
            paymentLines = listOf(
                SalePaymentLine("نقدي", accCash.id, 150.0),
                SalePaymentLine("فيزا / بطاقة", accCard.id, 250.0),
                SalePaymentLine(SplitPaymentCalculator.CREDIT_METHOD_LABEL, null, 100.0)
            )
        )

        nowMs += 1_000L
        devA.engine.syncNow(token).getOrThrow()
        nowMs += 1_000L
        devB.engine.syncNow(token).getOrThrow()

        // Verify Device B converged to exact same derived balances
        assertEquals(1150.0, devB.db.accountDao().getAccountById(accCash.id)!!.balance, 0.001)
        assertEquals(2250.0, devB.db.accountDao().getAccountById(accCard.id)!!.balance, 0.001)
        assertEquals(100.0, devB.db.customerDao().getCustomerById(customer.id)!!.balance, 0.001)
        assertEquals(45.0, devB.db.productDao().getProductById(product.id)!!.currentStock, 0.001)
        assertAccountingIntegrity(devA.db)
        assertAccountingIntegrity(devB.db)

        // Device B performs a 200.00 partial return (100 offsets credit + 100 proportional cash refund: 37.50 cash + 62.50 card)
        nowMs += 1_000L
        devB.repo.createSaleReturn(
            saleId = saleId,
            itemsToReturn = listOf(
                ReturnItemEntity(
                    returnId = "",
                    saleItemId = saleItem.id,
                    productId = product.id,
                    productName = product.name,
                    quantity = 2.0,
                    unitPrice = 100.0,
                    subtotal = 200.0
                )
            ),
            reason = "مرتجع جزئي من الجهاز B",
            refundAccountId = null,
            currentUser = admin,
            autoDistributeRefund = true
        )

        nowMs += 1_000L
        devB.engine.syncNow(token).getOrThrow()
        nowMs += 1_000L
        devA.engine.syncNow(token).getOrThrow()

        // Both devices converge identically!
        for (node in listOf(devA, devB)) {
            assertEquals(1112.50, node.db.accountDao().getAccountById(accCash.id)!!.balance, 0.005)
            assertEquals(2187.50, node.db.accountDao().getAccountById(accCard.id)!!.balance, 0.005)
            assertEquals(0.0, node.db.customerDao().getCustomerById(customer.id)!!.balance, 0.005)
            assertEquals(47.0, node.db.productDao().getProductById(product.id)!!.currentStock, 0.005)
            assertAccountingIntegrity(node.db)
        }
    }

    @Test
    fun viewModelCheckoutSale_doubleTapWithSplitPayments_createsSingleSaleOnly() = runBlocking {
        // Use the application's real MainViewModel against app database
        val vm = MainViewModel(app)
        val vmDb = app.database
        vmDb.userDao().insertUser(admin)
        vmDb.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1, storeName = "متجر الاختبار"))
        vmDb.accountDao().insertAccounts(listOf(accCash, accCard))
        val prodId = "prod_dt_split_${UUID.randomUUID()}"
        vmDb.productDao().insertProduct(product.copy(id = prodId, currentStock = 20.0))

        vm.authManager.setCurrentUserForTesting(admin)
        val prod = vmDb.productDao().getProductById(prodId)!!
        vm.addToCart(prod)
        vm.addToCart(prod) // 2 * 100 = 200

        val splitLines = listOf(
            SalePaymentLine("نقدي", accCash.id, 80.0),
            SalePaymentLine("فيزا / بطاقة", accCard.id, 120.0)
        )
        val salesBefore = vmDb.saleDao().getAllSales().first().size
        var successCount = 0

        // Fire two simultaneous checkout calls (double tap)
        vm.checkoutSale(200.0, "مختلط", accCard.id, "اختبار نقر مزدوج", splitLines) { successCount++ }
        vm.checkoutSale(200.0, "مختلط", accCard.id, "اختبار نقر مزدوج", splitLines) { successCount++ }

        val deadline = System.currentTimeMillis() + 5000L
        while ((vm.isCheckoutInProgress.value || successCount == 0) && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            delay(20)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val salesAfter = vmDb.saleDao().getAllSales().first().size
        assertEquals("Double tap must create exactly 1 sale", salesBefore + 1, salesAfter)
        assertEquals("onSuccess must fire exactly once", 1, successCount)
        assertEquals(18.0, vmDb.productDao().getProductById(prodId)!!.currentStock, 0.001)
    }
}
