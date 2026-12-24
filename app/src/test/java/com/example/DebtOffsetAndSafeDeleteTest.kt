package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.ConnectToStoreResult
import com.example.cloud.InMemoryDriveSyncTransport
import com.example.cloud.LedgerRecomputer
import com.example.cloud.SyncEngine
import com.example.cloud.SyncKeyStore
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.util.IntegrityChecker
import com.example.util.SecurityUtils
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
class DebtOffsetAndSafeDeleteTest {

    private lateinit var app: MatgariApp
    private lateinit var db: AppDatabase
    private lateinit var repo: StoreRepository
    private lateinit var admin: UserEntity
    private lateinit var cashAccount: AccountEntity
    private lateinit var otherAccount: AccountEntity
    private lateinit var productA: ProductEntity
    private lateinit var productB: ProductEntity
    private val openDbs = mutableListOf<AppDatabase>()

    private data class DeviceNode(
        val id: String,
        val db: AppDatabase,
        val repo: StoreRepository,
        val engine: SyncEngine,
        var index: Int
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
        val hash = SecurityUtils.hashPin("1234", salt)
        admin = UserEntity(
            id = "user_admin",
            username = "admin",
            fullName = "مدير",
            role = UserRole.ADMIN.name,
            pinHash = hash,
            pinSalt = salt,
            mustChangePin = false,
            isActive = true,
            permissions = Permissions.getAllPermissions().joinToString(",")
        )
        db.userDao().insertUser(admin)
        db.storeSettingsDao().upsertSettings(StoreSettingsEntity(id = 1, storeName = "متجر اختباري", currencySymbol = "ج.م"))

        cashAccount = AccountEntity(
            id = "acc_cash",
            name = "الخزينة الرئيسية",
            type = AccountType.CASH_DRAWER.name,
            balance = 1000.0,
            isDefault = true
        )
        otherAccount = AccountEntity(
            id = "acc_other",
            name = "بنك ثانوي",
            type = AccountType.BANK.name,
            balance = 500.0,
            isDefault = false
        )
        db.accountDao().insertAccount(cashAccount)
        db.accountDao().insertAccount(otherAccount)
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                id = "tx_open_cash",
                accountId = cashAccount.id,
                type = TransactionType.INITIAL_BALANCE.name,
                amount = 1000.0,
                notes = "افتتاحي"
            )
        )
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                id = "tx_open_other",
                accountId = otherAccount.id,
                type = TransactionType.INITIAL_BALANCE.name,
                amount = 500.0,
                notes = "افتتاحي بنك"
            )
        )

        db.categoryDao().insertCategory(CategoryEntity(id = "cat_1", name = "عام"))
        productA = ProductEntity(
            id = "prod_a",
            name = "صنف أ",
            categoryId = "cat_1",
            buyPrice = 200.0,
            sellPrice = 500.0,
            currentStock = 20.0
        )
        productB = ProductEntity(
            id = "prod_b",
            name = "صنف ب",
            categoryId = "cat_1",
            buyPrice = 100.0,
            sellPrice = 300.0,
            currentStock = 20.0
        )
        db.productDao().insertProduct(productA)
        db.productDao().insertProduct(productB)
        db.stockMovementDao().insertMovement(
            StockMovementEntity(
                id = "sm_init_a",
                productId = productA.id,
                productName = productA.name,
                type = StockMovementType.INITIAL_STOCK.name,
                quantityChange = 20.0,
                remainingStockAfter = 20.0,
                date = 1L
            )
        )
        db.stockMovementDao().insertMovement(
            StockMovementEntity(
                id = "sm_init_b",
                productId = productB.id,
                productName = productB.name,
                type = StockMovementType.INITIAL_STOCK.name,
                quantityChange = 20.0,
                remainingStockAfter = 20.0,
                date = 1L
            )
        )
    }

    @After
    fun tearDown() {
        openDbs.forEach { runCatching { it.close() } }
        openDbs.clear()
    }

    private fun createSyncNode(transport: InMemoryDriveSyncTransport, id: String, name: String, initialIndex: Int): DeviceNode {
        val nodeDb = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        openDbs.add(nodeDb)
        val ksPrefsName = "ks_debt_del_${id}_${UUID.randomUUID()}"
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
            onRegisteredAtAssigned = { reg -> currentRegAt = reg },
            retryBaseDelayMs = 1L
        )
        runBlocking { nodeDb.syncDao().setDeviceId(id) }
        return DeviceNode(id, nodeDb, nodeRepo, engine, initialIndex).also { nodeRef = it }
    }

    private suspend fun syncBoth(a: DeviceNode, b: DeviceNode, token: String) {
        a.engine.syncNow(token).getOrThrow()
        b.engine.syncNow(token).getOrThrow()
        a.engine.syncNow(token).getOrThrow()
    }

    private suspend fun seedCommonOnNode(targetDb: AppDatabase, targetRepo: StoreRepository, user: UserEntity): CustomerEntity {
        targetDb.userDao().insertUser(user)
        targetDb.storeSettingsDao().upsertSettings(StoreSettingsEntity(id = 1, storeName = "متجر مزامنة", currencySymbol = "ج.م"))
        targetDb.accountDao().insertAccount(AccountEntity(id = "acc_cash", name = "الخزينة", type = AccountType.CASH_DRAWER.name, balance = 1000.0, isDefault = true))
        targetDb.accountDao().insertTransaction(FinancialTransactionEntity(id = "tx_init_cash", accountId = "acc_cash", type = TransactionType.INITIAL_BALANCE.name, amount = 1000.0, date = 1L))
        targetDb.categoryDao().insertCategory(CategoryEntity(id = "cat_1", name = "عام"))
        targetDb.productDao().insertProduct(productA)
        targetDb.productDao().insertProduct(productB)
        targetDb.stockMovementDao().insertMovement(StockMovementEntity(id = "sm_init_a", productId = "prod_a", productName = "صنف أ", type = StockMovementType.INITIAL_STOCK.name, quantityChange = 20.0, remainingStockAfter = 20.0, date = 1L))
        targetDb.stockMovementDao().insertMovement(StockMovementEntity(id = "sm_init_b", productId = "prod_b", productName = "صنف ب", type = StockMovementType.INITIAL_STOCK.name, quantityChange = 20.0, remainingStockAfter = 20.0, date = 1L))
        val customer = CustomerEntity(id = "cust_1", name = "أحمد", phone = "01012345678", balance = 0.0)
        targetRepo.insertCustomer(customer, user)
        return customer
    }

    @Test
    fun `return cash invoice B with DEBT_OFFSET reduces customer balance to 200 and invoice A remaining to 200`() = runBlocking {
        val customer = CustomerEntity(id = "cust_1", name = "أحمد", phone = "01011112222", balance = 0.0)
        repo.insertCustomer(customer, admin)

        // Invoice (A): Credit 500
        val saleA = repo.createSale(
            sale = SaleEntity(
                id = "sale_a",
                customerId = customer.id,
                customerName = customer.name,
                totalAmount = 500.0,
                finalAmount = 500.0,
                paidAmount = 0.0,
                remainingAmount = 500.0,
                paymentMethod = "آجل",
                createdAt = 1000L
            ),
            items = listOf(
                SaleItemEntity(
                    id = "si_a",
                    saleId = "sale_a",
                    productId = productA.id,
                    productName = productA.name,
                    quantity = 1.0,
                    unitPrice = 500.0,
                    buyCost = 200.0,
                    subtotal = 500.0
                )
            ),
            currentUser = admin
        )

        // Invoice (B): Cash 300
        val saleB = repo.createSale(
            sale = SaleEntity(
                id = "sale_b",
                customerId = customer.id,
                customerName = customer.name,
                totalAmount = 300.0,
                finalAmount = 300.0,
                paidAmount = 300.0,
                remainingAmount = 0.0,
                paymentMethod = "نقدي",
                accountId = cashAccount.id,
                createdAt = 2000L
            ),
            items = listOf(
                SaleItemEntity(
                    id = "si_b",
                    saleId = "sale_b",
                    productId = productB.id,
                    productName = productB.name,
                    quantity = 1.0,
                    unitPrice = 300.0,
                    buyCost = 100.0,
                    subtotal = 300.0
                )
            ),
            currentUser = admin
        )

        // Full return of (B) with DEBT_OFFSET
        repo.createSaleReturn(
            saleId = saleB.id,
            itemsToReturn = listOf(
                ReturnItemEntity(
                    returnId = "",
                    saleItemId = "si_b",
                    productId = productB.id,
                    productName = productB.name,
                    quantity = 1.0,
                    unitPrice = 300.0,
                    unitCost = 100.0,
                    subtotal = 300.0
                )
            ),
            reason = "مرتجع بخصم من المديونية",
            refundAccountId = cashAccount.id,
            currentUser = admin,
            refundMode = "DEBT_OFFSET"
        )

        val custAfter = db.customerDao().getCustomerById(customer.id)!!
        val saleAAfter = db.saleDao().getSaleById(saleA.id)!!
        val saleBAfter = db.saleDao().getSaleById(saleB.id)!!
        val offsetEntries = db.customerLedgerDao().getLedgerForCustomerSync(customer.id)
            .filter { it.type == CustomerLedgerType.RETURN_DEBT_OFFSET.name }

        assertEquals("Customer balance must be 200", 200.0, custAfter.balance, 0.01)
        assertEquals("Invoice A effectiveRemaining must be 200", 200.0, saleAAfter.effectiveRemaining, 0.01)
        assertEquals("Invoice A debtOffsetAmount must be 300", 300.0, saleAAfter.debtOffsetAmount, 0.01)
        assertEquals("Invoice B debtOffsetAmount must stay 0", 0.0, saleBAfter.debtOffsetAmount, 0.01)
        assertEquals("Offset ledger entry must point to invoice A", listOf(saleA.id), offsetEntries.map { it.refId })

        // Verify LedgerRecomputer produces exact same result with no double deduction
        LedgerRecomputer(db).recomputeAll()
        val custRecomp = db.customerDao().getCustomerById(customer.id)!!
        val saleARecomp = db.saleDao().getSaleById(saleA.id)!!
        val saleBRecomp = db.saleDao().getSaleById(saleB.id)!!
        assertEquals("Customer balance after recompute must stay 200", 200.0, custRecomp.balance, 0.01)
        assertEquals("Invoice A effectiveRemaining after recompute must stay 200", 200.0, saleARecomp.effectiveRemaining, 0.01)
        assertEquals("Invoice A debtOffsetAmount after recompute must stay 300", 300.0, saleARecomp.debtOffsetAmount, 0.01)
        assertEquals("Invoice B debtOffsetAmount after recompute must stay 0", 0.0, saleBRecomp.debtOffsetAmount, 0.01)
        assertTrue(IntegrityChecker(db).checkAll().isEmpty())
    }

    @Test
    fun `DEBT_OFFSET distributes excess oldest first across open invoices and remainder becomes customer credit`() = runBlocking {
        val customer = CustomerEntity(id = "cust_multi", name = "سارة", phone = "01022223333", balance = 0.0)
        repo.insertCustomer(customer, admin)

        // Oldest open invoice: 150
        repo.createSale(
            sale = SaleEntity(id = "s_old", customerId = customer.id, customerName = customer.name, totalAmount = 150.0, finalAmount = 150.0, paidAmount = 0.0, remainingAmount = 150.0, paymentMethod = "آجل", createdAt = 1000L),
            items = listOf(SaleItemEntity(id = "si_old", saleId = "s_old", productId = productA.id, productName = productA.name, quantity = 1.0, unitPrice = 150.0, buyCost = 50.0, subtotal = 150.0)),
            currentUser = admin
        )
        // Newer open invoice: 100
        repo.createSale(
            sale = SaleEntity(id = "s_mid", customerId = customer.id, customerName = customer.name, totalAmount = 100.0, finalAmount = 100.0, paidAmount = 0.0, remainingAmount = 100.0, paymentMethod = "آجل", createdAt = 2000L),
            items = listOf(SaleItemEntity(id = "si_mid", saleId = "s_mid", productId = productA.id, productName = productA.name, quantity = 1.0, unitPrice = 100.0, buyCost = 40.0, subtotal = 100.0)),
            currentUser = admin
        )
        // Cash invoice: 400 (returned with DEBT_OFFSET -> 150 to s_old, 100 to s_mid, 150 credit)
        repo.createSale(
            sale = SaleEntity(id = "s_cash", customerId = customer.id, customerName = customer.name, totalAmount = 400.0, finalAmount = 400.0, paidAmount = 400.0, remainingAmount = 0.0, paymentMethod = "نقدي", accountId = cashAccount.id, createdAt = 3000L),
            items = listOf(SaleItemEntity(id = "si_cash", saleId = "s_cash", productId = productB.id, productName = productB.name, quantity = 1.0, unitPrice = 400.0, buyCost = 100.0, subtotal = 400.0)),
            currentUser = admin
        )

        repo.createSaleReturn(
            saleId = "s_cash",
            itemsToReturn = listOf(ReturnItemEntity(returnId = "", saleItemId = "si_cash", productId = productB.id, productName = productB.name, quantity = 1.0, unitPrice = 400.0, unitCost = 100.0, subtotal = 400.0)),
            reason = "مرتجع توزيع متعدد",
            refundAccountId = cashAccount.id,
            currentUser = admin,
            refundMode = "DEBT_OFFSET"
        )

        val sOld = db.saleDao().getSaleById("s_old")!!
        val sMid = db.saleDao().getSaleById("s_mid")!!
        val sCash = db.saleDao().getSaleById("s_cash")!!
        val cust = db.customerDao().getCustomerById(customer.id)!!
        val ledger = db.customerLedgerDao().getLedgerForCustomerSync(customer.id)

        assertEquals(0.0, sOld.effectiveRemaining, 0.01)
        assertEquals(150.0, sOld.debtOffsetAmount, 0.01)
        assertEquals(0.0, sMid.effectiveRemaining, 0.01)
        assertEquals(100.0, sMid.debtOffsetAmount, 0.01)
        assertEquals(0.0, sCash.debtOffsetAmount, 0.01)
        assertEquals(-150.0, cust.balance, 0.01)

        val offsetByRef = ledger.filter { it.type == CustomerLedgerType.RETURN_DEBT_OFFSET.name }.associate { it.refId to it.credit }
        assertEquals(150.0, offsetByRef["s_old"] ?: 0.0, 0.01)
        assertEquals(100.0, offsetByRef["s_mid"] ?: 0.0, 0.01)
        val creditSum = ledger.filter { it.type == CustomerLedgerType.RETURN_CREDIT.name }.sumOf { it.credit }
        assertEquals(150.0, creditSum, 0.01)

        LedgerRecomputer(db).recomputeAll()
        assertEquals(0.0, db.saleDao().getSaleById("s_old")!!.effectiveRemaining, 0.01)
        assertEquals(0.0, db.saleDao().getSaleById("s_mid")!!.effectiveRemaining, 0.01)
        assertEquals(0.0, db.saleDao().getSaleById("s_cash")!!.debtOffsetAmount, 0.01)
        assertEquals(-150.0, db.customerDao().getCustomerById(customer.id)!!.balance, 0.01)
        assertTrue(IntegrityChecker(db).checkAll().isEmpty())
    }

    @Test
    fun `DEBT_OFFSET syncs identically to second device via LedgerRecomputer and preserves legacy return numbers`() = runBlocking {
        val transport = InMemoryDriveSyncTransport()
        val devA = createSyncNode(transport, "dev_a", "جهاز أ", 0)
        val devB = createSyncNode(transport, "dev_b", "جهاز ب", 1)

        val token = "tok_debt_sync"
        val pass = "MatgariTest#2026!"
        val cust = seedCommonOnNode(devA.db, devA.repo, admin)
        devA.engine.createNewStore(token, "store_debt_sync", "متجر مزامنة", pass, admin).getOrThrow()
        val join = devB.engine.connectToExistingStore(token, pass).getOrThrow()
        assertTrue(join is ConnectToStoreResult.Connected)

        // Create Invoice A (credit 500) and Invoice B (cash 300) on Device A
        devA.repo.createSale(
            sale = SaleEntity(id = "sale_a", customerId = cust.id, customerName = cust.name, totalAmount = 500.0, finalAmount = 500.0, paidAmount = 0.0, remainingAmount = 500.0, paymentMethod = "آجل", createdAt = 1000L),
            items = listOf(SaleItemEntity(id = "si_a", saleId = "sale_a", productId = "prod_a", productName = "صنف أ", quantity = 1.0, unitPrice = 500.0, buyCost = 200.0, subtotal = 500.0)),
            currentUser = admin
        )
        devA.repo.createSale(
            sale = SaleEntity(id = "sale_b", customerId = cust.id, customerName = cust.name, totalAmount = 300.0, finalAmount = 300.0, paidAmount = 300.0, remainingAmount = 0.0, paymentMethod = "نقدي", accountId = "acc_cash", createdAt = 2000L),
            items = listOf(SaleItemEntity(id = "si_b", saleId = "sale_b", productId = "prod_b", productName = "صنف ب", quantity = 1.0, unitPrice = 300.0, buyCost = 100.0, subtotal = 300.0)),
            currentUser = admin
        )
        // Return B with DEBT_OFFSET on Device A
        devA.repo.createSaleReturn(
            saleId = "sale_b",
            itemsToReturn = listOf(ReturnItemEntity(returnId = "", saleItemId = "si_b", productId = "prod_b", productName = "صنف ب", quantity = 1.0, unitPrice = 300.0, unitCost = 100.0, subtotal = 300.0)),
            reason = "مرتجع متزامن",
            refundAccountId = "acc_cash",
            currentUser = admin,
            refundMode = "DEBT_OFFSET"
        )

        syncBoth(devA, devB, token)

        // Device B must converge identically to Device A
        assertEquals(200.0, devB.db.customerDao().getCustomerById(cust.id)!!.balance, 0.01)
        assertEquals(300.0, devB.db.saleDao().getSaleById("sale_a")!!.debtOffsetAmount, 0.01)
        assertEquals(200.0, devB.db.saleDao().getSaleById("sale_a")!!.effectiveRemaining, 0.01)
        assertEquals(0.0, devB.db.saleDao().getSaleById("sale_b")!!.debtOffsetAmount, 0.01)
        assertTrue(IntegrityChecker(devB.db).checkAll().isEmpty())

        // Verify legacy orphan ReturnEntity(debtOffset = 40.0) without ledger entry is preserved by LedgerRecomputer
        db.customerDao().insertCustomer(CustomerEntity(id = "cust_legacy", name = "قديم", balance = 60.0))
        db.saleDao().insertSale(SaleEntity(id = "sale_legacy", customerId = "cust_legacy", customerName = "قديم", totalAmount = 100.0, finalAmount = 100.0, paidAmount = 0.0, paidAtSale = 0.0, creditAtSale = 100.0, remainingAmount = 100.0, debtOffsetAmount = 40.0))
        db.returnDao().insertReturnIgnore(ReturnEntity(id = "ret_legacy", returnNumber = 999L, type = ReturnType.SALE_RETURN.name, originalInvoiceId = "sale_legacy", originalInvoiceNumber = 1L, entityId = "cust_legacy", entityName = "قديم", totalAmount = 40.0, debtOffset = 40.0))
        db.customerLedgerDao().insertEntry(CustomerLedgerEntryEntity(id = "l_legacy_sale", customerId = "cust_legacy", type = CustomerLedgerType.SALE.name, refId = "sale_legacy", debit = 100.0, date = 100L))
        db.customerLedgerDao().insertEntry(CustomerLedgerEntryEntity(id = "l_legacy_off_null", customerId = "cust_legacy", type = CustomerLedgerType.RETURN_DEBT_OFFSET.name, refId = null, credit = 40.0, date = 200L))

        LedgerRecomputer(db).recomputeAll()
        assertEquals(40.0, db.saleDao().getSaleById("sale_legacy")!!.debtOffsetAmount, 0.01)
        assertEquals(60.0, db.saleDao().getSaleById("sale_legacy")!!.effectiveRemaining, 0.01)
        assertEquals(60.0, db.customerDao().getCustomerById("cust_legacy")!!.balance, 0.01)
    }

    @Test
    fun `deleteExpenseSafe and deleteIncomeSafe ignore missing records and use stored values instead of UI object`() = runBlocking {
        // 1. Missing expense & income -> zero financial movement
        val ghostExpense = ExpenseEntity(id = "ghost_exp", amount = 500.0, category = "وهمي", accountId = cashAccount.id, accountName = cashAccount.name)
        val ghostIncome = IncomeEntity(id = "ghost_inc", amount = 400.0, source = "وهمي", accountId = cashAccount.id, accountName = cashAccount.name)
        val txCountBefore = db.accountDao().getAllTransactions().first().size
        val auditCountBefore = db.auditLogDao().getAllLogs().first().size

        repo.deleteExpenseSafe(ghostExpense, admin)
        repo.deleteIncomeSafe(ghostIncome, admin)

        assertEquals(1000.0, db.accountDao().getAccountById(cashAccount.id)!!.balance, 0.01)
        assertEquals(txCountBefore, db.accountDao().getAllTransactions().first().size)
        assertEquals(auditCountBefore, db.auditLogDao().getAllLogs().first().size)

        // 2. Real expense (120 from cashAccount) deleted with tampered UI object (9999 from otherAccount)
        val realExp = ExpenseEntity(id = "exp_real", amount = 120.0, category = "كهرباء", accountId = cashAccount.id, accountName = cashAccount.name)
        repo.addExpense(realExp, admin)
        assertEquals(880.0, db.accountDao().getAccountById(cashAccount.id)!!.balance, 0.01)

        val tamperedExp = realExp.copy(amount = 9999.0, accountId = otherAccount.id, accountName = otherAccount.name)
        repo.deleteExpenseSafe(tamperedExp, admin)

        assertEquals(1000.0, db.accountDao().getAccountById(cashAccount.id)!!.balance, 0.01)
        assertEquals(500.0, db.accountDao().getAccountById(otherAccount.id)!!.balance, 0.01)
        assertNotNull(db.accountDao().getAllTransactions().first().find { it.id == "rev_exp_exp_real" })

        // Repeat delete -> no second reversal
        repo.deleteExpenseSafe(realExp, admin)
        assertEquals(1000.0, db.accountDao().getAccountById(cashAccount.id)!!.balance, 0.01)

        // 3. Real income (80 into cashAccount) deleted with tampered UI object (7777 from otherAccount)
        val realInc = IncomeEntity(id = "inc_real", amount = 80.0, source = "عمولة", accountId = cashAccount.id, accountName = cashAccount.name)
        repo.addIncome(realInc, admin)
        assertEquals(1080.0, db.accountDao().getAccountById(cashAccount.id)!!.balance, 0.01)

        val tamperedInc = realInc.copy(amount = 7777.0, accountId = otherAccount.id, accountName = otherAccount.name)
        repo.deleteIncomeSafe(tamperedInc, admin)

        assertEquals(1000.0, db.accountDao().getAccountById(cashAccount.id)!!.balance, 0.01)
        assertEquals(500.0, db.accountDao().getAccountById(otherAccount.id)!!.balance, 0.01)
        assertNotNull(db.accountDao().getAllTransactions().first().find { it.id == "rev_inc_inc_real" })
        assertTrue(IntegrityChecker(db).checkAll().isEmpty())
    }

    @Test
    fun `offline deletion of same expense and income on two devices does not duplicate reversal transaction after sync`() = runBlocking {
        val transport = InMemoryDriveSyncTransport()
        val devA = createSyncNode(transport, "dev_a", "جهاز أ", 0)
        val devB = createSyncNode(transport, "dev_b", "جهاز ب", 1)

        seedCommonOnNode(devA.db, devA.repo, admin)
        val exp = ExpenseEntity(id = "exp_shared", amount = 200.0, category = "إيجار", accountId = "acc_cash", accountName = "الخزينة")
        val inc = IncomeEntity(id = "inc_shared", amount = 150.0, source = "خدمة", accountId = "acc_cash", accountName = "الخزينة")
        devA.repo.addExpense(exp, admin)
        devA.repo.addIncome(inc, admin)
        // Balance = 1000 - 200 + 150 = 950
        assertEquals(950.0, devA.db.accountDao().getAccountById("acc_cash")!!.balance, 0.01)

        val token = "tok_del_sync"
        val pass = "MatgariTest#2026!"
        devA.engine.createNewStore(token, "store_del_sync", "متجر مزامنة", pass, admin).getOrThrow()
        val join = devB.engine.connectToExistingStore(token, pass).getOrThrow()
        assertTrue(join is ConnectToStoreResult.Connected)
        assertEquals(950.0, devB.db.accountDao().getAccountById("acc_cash")!!.balance, 0.01)

        // Go offline: BOTH devices delete the SAME expense and income
        devA.repo.deleteExpenseSafe(exp, admin)
        devA.repo.deleteIncomeSafe(inc, admin)

        devB.repo.deleteExpenseSafe(exp, admin)
        devB.repo.deleteIncomeSafe(inc, admin)

        // Sync both devices
        syncBoth(devA, devB, token)

        for ((label, node) in listOf("A" to devA, "B" to devB)) {
            val txs = node.db.accountDao().getAllTransactions().first()
            assertEquals("Device $label must have exactly 1 expense reversal", 1, txs.count { it.id == "rev_exp_exp_shared" })
            assertEquals("Device $label must have exactly 1 income reversal", 1, txs.count { it.id == "rev_inc_inc_shared" })
            assertEquals("Device $label balance must return to 1000.0 (no double reversal)", 1000.0, node.db.accountDao().getAccountById("acc_cash")!!.balance, 0.01)
            assertTrue("Device $label must have no integrity discrepancies", IntegrityChecker(node.db).checkAll().isEmpty())
        }
    }
}
