package com.example

import android.content.Context
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.ConnectToStoreResult
import com.example.cloud.InMemoryDriveSyncTransport
import com.example.cloud.LedgerRecomputer
import com.example.cloud.SyncEngine
import com.example.cloud.SyncKeyStore
import com.example.data.local.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.AccountType
import com.example.data.model.FinancialTransactionEntity
import com.example.data.model.Permissions
import com.example.data.model.ProductEntity
import com.example.data.model.PurchaseEntity
import com.example.data.model.PurchaseItemEntity
import com.example.data.model.StockMovementEntity
import com.example.data.model.StockMovementType
import com.example.data.model.StoreSettingsEntity
import com.example.data.model.SupplierEntity
import com.example.data.model.SupplierLedgerType
import com.example.data.model.TransactionType
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.data.repository.StoreRepository
import com.example.ui.screens.SupplierPaymentDialog
import com.example.ui.screens.TransferMoneyDialog
import com.example.ui.theme.MatgariTheme
import com.example.util.IntegrityChecker
import com.example.util.SecurityUtils
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SupplierAdvanceCreditAndNegativeBalanceTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repo: StoreRepository
    private lateinit var admin: UserEntity
    private lateinit var accCash: AccountEntity
    private lateinit var accBank: AccountEntity
    private lateinit var prod: ProductEntity
    private val extraDbs = mutableListOf<AppDatabase>()

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        repo = StoreRepository(db)

        admin = UserEntity(
            id = "admin_adv_test",
            username = "admin_adv",
            fullName = "مدير الاختبار",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            isActive = true
        )
        db.userDao().insertUser(admin)
        db.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1, defaultCountryCode = "+20"))

        accCash = AccountEntity(
            id = "acc_cash_adv",
            name = "الخزينة الرئيسية",
            type = AccountType.CASH_DRAWER.name,
            balance = 5000.0,
            isDefault = true
        )
        accBank = AccountEntity(
            id = "acc_bank_adv",
            name = "البنك",
            type = AccountType.BANK.name,
            balance = 250.0
        )
        db.accountDao().insertAccount(accCash)
        db.accountDao().insertAccount(accBank)
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                id = "ft_init_cash_adv",
                accountId = accCash.id,
                type = TransactionType.INITIAL_BALANCE.name,
                amount = 5000.0,
                category = "رصيد افتتاحي",
                userId = admin.id,
                date = 1L
            )
        )
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                id = "ft_init_bank_adv",
                accountId = accBank.id,
                type = TransactionType.INITIAL_BALANCE.name,
                amount = 250.0,
                category = "رصيد افتتاحي",
                userId = admin.id,
                date = 1L
            )
        )

        prod = ProductEntity(
            id = "prod_adv_1",
            name = "صنف اختبار",
            sku = "ADV-001",
            buyPrice = 100.0,
            sellPrice = 150.0,
            currentStock = 10.0
        )
        db.productDao().insertProduct(prod)
        db.stockMovementDao().insertMovement(
            StockMovementEntity(
                id = "sm_init_adv",
                productId = prod.id,
                productName = prod.name,
                type = StockMovementType.INITIAL_STOCK.name,
                quantityChange = 10.0,
                remainingStockAfter = 10.0,
                userId = admin.id,
                date = 1L
            )
        )
    }

    @After
    fun tearDown() {
        extraDbs.forEach { it.close() }
        db.close()
    }

    private suspend fun createSupplier(id: String, name: String): SupplierEntity {
        val sup = SupplierEntity(id = id, name = name, phone = "01012345678")
        repo.insertSupplier(sup, admin)
        return sup
    }

    private suspend fun createCreditPurchase(
        targetRepo: StoreRepository = repo,
        supplier: SupplierEntity,
        id: String,
        total: Double,
        paidCash: Double,
        createdAt: Long,
        product: ProductEntity = prod,
        accountId: String? = accCash.id,
        user: UserEntity = admin
    ): PurchaseEntity {
        val remaining = total - paidCash
        return targetRepo.createPurchase(
            purchase = PurchaseEntity(
                id = id,
                supplierId = supplier.id,
                supplierName = supplier.name,
                totalAmount = total,
                finalAmount = total,
                paidAmount = paidCash,
                remainingAmount = remaining,
                paidAtPurchase = paidCash,
                creditAtPurchase = remaining,
                paymentMethod = "نقدي",
                accountId = if (paidCash > 0.0) accountId else null,
                createdAt = createdAt
            ),
            items = listOf(
                PurchaseItemEntity(
                    id = "${id}_item_1",
                    purchaseId = id,
                    productId = product.id,
                    productName = product.name,
                    unitBuyPrice = 100.0,
                    quantity = total / 100.0,
                    subtotal = total
                )
            ),
            currentUser = user
        )
    }

    @Test
    fun creditPurchase_withAdvanceCredit_distributesFullPartialAndCombinedWithoutExtraTreasuryOrLedgerEntry() = runBlocking {
        val sup = createSupplier("sup_adv_1", "مورد المقدم")
        val now = System.currentTimeMillis() - 10_000L

        // Record advance payment of 600 -> supplier balance = -600, cash = 4400
        repo.recordSupplierPaymentWithReceipt(
            supplierId = sup.id,
            amount = 600.0,
            accountId = accCash.id,
            notes = "دفعة مقدمة",
            currentUser = admin,
            paymentDate = now
        )
        assertEquals(-600.0, db.supplierDao().getSupplierById(sup.id)!!.balance, 0.001)
        assertEquals(4400.0, db.accountDao().getAccountById(accCash.id)!!.balance, 0.001)
        val txCountBeforePo1 = db.accountDao().getAllTransactions().first().size

        // 1) Full cover: PO-1 total 400, paid cash 0 -> advance covers all 400
        val po1 = createCreditPurchase(supplier = sup, id = "po_adv_1", total = 400.0, paidCash = 0.0, createdAt = now + 1000L)
        assertEquals(0.0, po1.paidAtPurchase, 0.001)
        assertEquals(400.0, po1.creditAtPurchase, 0.001)
        assertEquals(400.0, po1.paidAmount, 0.001)
        assertEquals(0.0, po1.remainingAmount, 0.001)
        assertEquals(-200.0, db.supplierDao().getSupplierById(sup.id)!!.balance, 0.001)
        assertEquals(4400.0, db.accountDao().getAccountById(accCash.id)!!.balance, 0.001)
        assertEquals(
            "No new treasury transaction must be created for advance allocation",
            txCountBeforePo1,
            db.accountDao().getAllTransactions().first().size
        )
        val po1LedgerEntries = db.supplierLedgerDao().getLedgerForSupplierSync(sup.id).filter { it.refId == po1.id }
        assertEquals(1, po1LedgerEntries.size)
        assertEquals(SupplierLedgerType.PURCHASE.name, po1LedgerEntries.first().type)
        assertEquals(400.0, po1LedgerEntries.first().debit, 0.001)

        // 2) Partial cover: PO-2 total 500, paid cash 0 -> remaining advance 200 applied, 300 still owed
        val po2 = createCreditPurchase(supplier = sup, id = "po_adv_2", total = 500.0, paidCash = 0.0, createdAt = now + 2000L)
        assertEquals(0.0, po2.paidAtPurchase, 0.001)
        assertEquals(500.0, po2.creditAtPurchase, 0.001)
        assertEquals(200.0, po2.paidAmount, 0.001)
        assertEquals(300.0, po2.remainingAmount, 0.001)
        assertEquals(300.0, db.supplierDao().getSupplierById(sup.id)!!.balance, 0.001)
        assertEquals(4400.0, db.accountDao().getAccountById(accCash.id)!!.balance, 0.001)
        assertEquals(txCountBeforePo1, db.accountDao().getAllTransactions().first().size)

        // 3) Combined cash + advance + credit: clear PO-2 (300) + add 200 new advance (= 500 payment)
        repo.recordSupplierPaymentWithReceipt(
            supplierId = sup.id,
            amount = 500.0,
            accountId = accCash.id,
            notes = "سداد وتجديد مقدم",
            currentUser = admin,
            paymentDate = now + 3000L
        )
        assertEquals(-200.0, db.supplierDao().getSupplierById(sup.id)!!.balance, 0.001)
        assertEquals(3900.0, db.accountDao().getAccountById(accCash.id)!!.balance, 0.001)
        val txCountBeforePo3 = db.accountDao().getAllTransactions().first().size

        // PO-3: total 700, paid cash 150, credit 550 -> 200 advance applies on top of 150 cash => paid=350, remaining=350
        val po3 = createCreditPurchase(supplier = sup, id = "po_adv_3", total = 700.0, paidCash = 150.0, createdAt = now + 4000L)
        assertEquals(150.0, po3.paidAtPurchase, 0.001)
        assertEquals(550.0, po3.creditAtPurchase, 0.001)
        assertEquals(350.0, po3.paidAmount, 0.001)
        assertEquals(350.0, po3.remainingAmount, 0.001)
        assertEquals(350.0, db.supplierDao().getSupplierById(sup.id)!!.balance, 0.001)
        assertEquals(3750.0, db.accountDao().getAccountById(accCash.id)!!.balance, 0.001)
        assertEquals(txCountBeforePo3 + 1, db.accountDao().getAllTransactions().first().size)
        val po3LedgerEntries = db.supplierLedgerDao().getLedgerForSupplierSync(sup.id).filter { it.refId == po3.id }
        assertEquals(1, po3LedgerEntries.size)
        assertEquals(550.0, po3LedgerEntries.first().debit, 0.001)

        assertTrue(IntegrityChecker(db).checkAll().isEmpty())

        // Recomputer must match local state identically
        LedgerRecomputer(db).recomputeAll()
        assertEquals(350.0, db.supplierDao().getSupplierById(sup.id)!!.balance, 0.001)
        assertEquals(400.0, db.purchaseDao().getPurchaseById(po1.id)!!.paidAmount, 0.001)
        assertEquals(0.0, db.purchaseDao().getPurchaseById(po1.id)!!.remainingAmount, 0.001)
        assertEquals(500.0, db.purchaseDao().getPurchaseById(po2.id)!!.paidAmount, 0.001)
        assertEquals(0.0, db.purchaseDao().getPurchaseById(po2.id)!!.remainingAmount, 0.001)
        assertEquals(350.0, db.purchaseDao().getPurchaseById(po3.id)!!.paidAmount, 0.001)
        assertEquals(350.0, db.purchaseDao().getPurchaseById(po3.id)!!.remainingAmount, 0.001)
        assertTrue(IntegrityChecker(db).checkAll().isEmpty())
    }

    @Test
    fun voidPurchase_freesAdvanceCreditToNextOpenPurchase_withoutPhantomCashRefund() = runBlocking {
        val sup = createSupplier("sup_adv_void_po", "مورد إلغاء الفاتورة")
        val now = System.currentTimeMillis() - 10_000L

        // Advance credit 500 -> cash 4500, balance -500
        repo.recordSupplierPaymentWithReceipt(sup.id, 500.0, accCash.id, "مقدم", admin, paymentDate = now)

        // PO-1: total 600, paidCash 100, credit 500 -> advance covers 500 => paidAmount=600, remainingAmount=0
        val po1 = createCreditPurchase(supplier = sup, id = "po_void_adv_1", total = 600.0, paidCash = 100.0, createdAt = now + 1000L)
        assertEquals(600.0, po1.paidAmount, 0.001)
        assertEquals(0.0, po1.remainingAmount, 0.001)
        assertEquals(4400.0, db.accountDao().getAccountById(accCash.id)!!.balance, 0.001)

        // PO-2: total 400, paidCash 0, credit 400 -> pool exhausted => paidAmount=0, remainingAmount=400
        val po2 = createCreditPurchase(supplier = sup, id = "po_void_adv_2", total = 400.0, paidCash = 0.0, createdAt = now + 2000L)
        assertEquals(0.0, po2.paidAmount, 0.001)
        assertEquals(400.0, po2.remainingAmount, 0.001)
        assertEquals(400.0, db.supplierDao().getSupplierById(sup.id)!!.balance, 0.001)

        // Void PO-1 -> ONLY 100 cash refunded (NOT 600!), freed 500 flows to PO-2 (covers 400, leaving -100 credit)
        repo.voidPurchase(po1.id, "خطأ في التوريد", admin)

        assertEquals(4500.0, db.accountDao().getAccountById(accCash.id)!!.balance, 0.001)
        assertEquals(-100.0, db.supplierDao().getSupplierById(sup.id)!!.balance, 0.001)
        val po1After = db.purchaseDao().getPurchaseById(po1.id)!!
        assertEquals("VOIDED", po1After.status)
        assertEquals(100.0, po1After.paidAmount, 0.001)
        assertEquals(500.0, po1After.remainingAmount, 0.001)
        val po2After = db.purchaseDao().getPurchaseById(po2.id)!!
        assertEquals(400.0, po2After.paidAmount, 0.001)
        assertEquals(0.0, po2After.remainingAmount, 0.001)
        assertTrue(IntegrityChecker(db).checkAll().isEmpty())

        // LedgerRecomputer must produce identical state
        LedgerRecomputer(db).recomputeAll()
        assertEquals(-100.0, db.supplierDao().getSupplierById(sup.id)!!.balance, 0.001)
        assertEquals(4500.0, db.accountDao().getAccountById(accCash.id)!!.balance, 0.001)
        assertEquals(100.0, db.purchaseDao().getPurchaseById(po1.id)!!.paidAmount, 0.001)
        assertEquals(500.0, db.purchaseDao().getPurchaseById(po1.id)!!.remainingAmount, 0.001)
        assertEquals(400.0, db.purchaseDao().getPurchaseById(po2.id)!!.paidAmount, 0.001)
        assertEquals(0.0, db.purchaseDao().getPurchaseById(po2.id)!!.remainingAmount, 0.001)
        assertTrue(IntegrityChecker(db).checkAll().isEmpty())
    }

    @Test
    fun voidSupplierPayment_afterAdvanceAllocatedToPurchases_reopensPurchasesAndRestoresBalanceAndCash() = runBlocking {
        val sup = createSupplier("sup_adv_void_pay", "مورد إلغاء السند")
        val now = System.currentTimeMillis() - 10_000L

        val receipt = repo.recordSupplierPaymentWithReceipt(sup.id, 500.0, accCash.id, "دفعة مقدمة", admin, paymentDate = now)
        val po1 = createCreditPurchase(supplier = sup, id = "po_vp_1", total = 300.0, paidCash = 0.0, createdAt = now + 1000L)
        val po2 = createCreditPurchase(supplier = sup, id = "po_vp_2", total = 400.0, paidCash = 0.0, createdAt = now + 2000L)
        assertEquals(300.0, po1.paidAmount, 0.001)
        assertEquals(0.0, po1.remainingAmount, 0.001)
        assertEquals(200.0, po2.paidAmount, 0.001)
        assertEquals(200.0, po2.remainingAmount, 0.001)

        // Void advance payment voucher
        repo.voidSupplierPayment(receipt.voucherNumber, "إلغاء الدفعة المقدمة", admin)

        assertEquals(5000.0, db.accountDao().getAccountById(accCash.id)!!.balance, 0.001)
        assertEquals(700.0, db.supplierDao().getSupplierById(sup.id)!!.balance, 0.001)
        assertEquals(0.0, db.purchaseDao().getPurchaseById(po1.id)!!.paidAmount, 0.001)
        assertEquals(300.0, db.purchaseDao().getPurchaseById(po1.id)!!.remainingAmount, 0.001)
        assertEquals(0.0, db.purchaseDao().getPurchaseById(po2.id)!!.paidAmount, 0.001)
        assertEquals(400.0, db.purchaseDao().getPurchaseById(po2.id)!!.remainingAmount, 0.001)
        assertTrue(IntegrityChecker(db).checkAll().isEmpty())

        LedgerRecomputer(db).recomputeAll()
        assertEquals(700.0, db.supplierDao().getSupplierById(sup.id)!!.balance, 0.001)
        assertEquals(0.0, db.purchaseDao().getPurchaseById(po1.id)!!.paidAmount, 0.001)
        assertEquals(300.0, db.purchaseDao().getPurchaseById(po1.id)!!.remainingAmount, 0.001)
        assertEquals(0.0, db.purchaseDao().getPurchaseById(po2.id)!!.paidAmount, 0.001)
        assertEquals(400.0, db.purchaseDao().getPurchaseById(po2.id)!!.remainingAmount, 0.001)
        assertTrue(IntegrityChecker(db).checkAll().isEmpty())
    }

    @Test
    fun twoOfflineDevices_advancePaymentAndCreditPurchase_voidPurchaseAndVoidPayment_convergeIdentically() = runBlocking {
        val transport = InMemoryDriveSyncTransport()
        val token = "tok_adv_sync"
        val storeId = "store_adv_sync"
        val pwd = "SyncPassword#2026"
        var nowMs = 1_760_000_000_000L

        fun makeDb(): AppDatabase {
            val d = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
                .allowMainThreadQueries()
                .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
                .build()
            extraDbs += d
            return d
        }

        val dbA = makeDb()
        val dbB = makeDb()
        val repoA = StoreRepository(dbA, deviceIndexProvider = { 0 })
        val repoB = StoreRepository(dbB, deviceIndexProvider = { 1 })

        val salt = SecurityUtils.generateSalt()
        val hash = SecurityUtils.hashPin("7418", salt)
        val syncAdmin = admin.copy(id = "u_adv_sync_admin", pinCode = "", pinHash = hash, pinSalt = salt, createdAt = nowMs, updatedAt = nowMs)
        dbA.userDao().insertUser(syncAdmin)

        val ksA = SyncKeyStore(context, "ks_adv_a_${System.nanoTime()}")
        val ksB = SyncKeyStore(context, "ks_adv_b_${System.nanoTime()}")
        var devBIndex = 1

        val engineA = SyncEngine(
            db = dbA,
            transport = transport,
            keyStore = ksA,
            deviceIdProvider = { "dev_adv_A" },
            deviceNameProvider = { "جهاز A" },
            deviceIndexProvider = { 0 },
            currentUserIdProvider = { syncAdmin.id },
            clock = { nowMs },
            retryBaseDelayMs = 1L
        )
        val engineB = SyncEngine(
            db = dbB,
            transport = transport,
            keyStore = ksB,
            deviceIdProvider = { "dev_adv_B" },
            deviceNameProvider = { "جهاز B" },
            deviceIndexProvider = { devBIndex },
            onDeviceIndexAssigned = { devBIndex = it },
            currentUserIdProvider = { syncAdmin.id },
            clock = { nowMs },
            retryBaseDelayMs = 1L
        )

        dbA.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1))
        dbA.accountDao().insertAccount(accCash.copy(id = "acc_adv_sync_cash", balance = 5000.0))
        dbA.accountDao().insertTransaction(
            FinancialTransactionEntity(
                id = "ft_adv_sync_init",
                accountId = "acc_adv_sync_cash",
                type = TransactionType.INITIAL_BALANCE.name,
                amount = 5000.0,
                userId = syncAdmin.id,
                date = nowMs
            )
        )
        val syncProd = prod.copy(id = "p_adv_sync_1", currentStock = 20.0)
        dbA.productDao().insertProduct(syncProd)
        dbA.stockMovementDao().insertMovement(
            StockMovementEntity(
                id = "sm_adv_sync_init",
                productId = syncProd.id,
                productName = syncProd.name,
                type = StockMovementType.INITIAL_STOCK.name,
                quantityChange = 20.0,
                remainingStockAfter = 20.0,
                userId = syncAdmin.id,
                date = nowMs
            )
        )
        val syncSup = SupplierEntity(id = "sup_adv_sync", name = "مورد المزامنة المقدم", phone = "01077776666")
        repoA.insertSupplier(syncSup, syncAdmin)

        engineA.createNewStore(token, storeId, "متجر المقدم", pwd, syncAdmin).getOrThrow()
        assertTrue(engineB.connectToExistingStore(token, pwd).getOrThrow() is ConnectToStoreResult.Connected)

        // Step 1: A records 500 advance payment offline; B creates 600 credit PO-1 offline
        nowMs += 5_000L
        val advVoucher = repoA.recordSupplierPaymentWithReceipt(
            supplierId = syncSup.id,
            amount = 500.0,
            accountId = "acc_adv_sync_cash",
            notes = "مقدم A",
            currentUser = syncAdmin,
            paymentDate = nowMs
        )
        nowMs += 2_000L
        val po1 = createCreditPurchase(
            targetRepo = repoB,
            supplier = syncSup,
            id = "po_adv_sync_1",
            total = 600.0,
            paidCash = 0.0,
            createdAt = nowMs,
            product = syncProd,
            accountId = null,
            user = syncAdmin
        )

        suspend fun syncAll() {
            nowMs += 5_000L
            engineA.syncNow(token).getOrThrow()
            engineB.syncNow(token).getOrThrow()
            engineA.syncNow(token).getOrThrow()
        }

        syncAll()
        assertEquals(100.0, dbA.supplierDao().getSupplierById(syncSup.id)!!.balance, 0.001)
        assertEquals(100.0, dbB.supplierDao().getSupplierById(syncSup.id)!!.balance, 0.001)
        assertEquals(500.0, dbA.purchaseDao().getPurchaseById(po1.id)!!.paidAmount, 0.001)
        assertEquals(100.0, dbA.purchaseDao().getPurchaseById(po1.id)!!.remainingAmount, 0.001)
        assertEquals(500.0, dbB.purchaseDao().getPurchaseById(po1.id)!!.paidAmount, 0.001)
        assertEquals(100.0, dbB.purchaseDao().getPurchaseById(po1.id)!!.remainingAmount, 0.001)
        assertEquals(4500.0, dbA.accountDao().getAccountById("acc_adv_sync_cash")!!.balance, 0.001)
        assertEquals(4500.0, dbB.accountDao().getAccountById("acc_adv_sync_cash")!!.balance, 0.001)
        assertTrue(IntegrityChecker(dbA).checkAll().isEmpty())
        assertTrue(IntegrityChecker(dbB).checkAll().isEmpty())

        // Step 2: A creates PO-2 (300 credit) offline; B voids PO-1 offline -> freed 500 covers PO-2 completely
        nowMs += 2_000L
        val po2 = createCreditPurchase(
            targetRepo = repoA,
            supplier = syncSup,
            id = "po_adv_sync_2",
            total = 300.0,
            paidCash = 0.0,
            createdAt = nowMs,
            product = syncProd,
            accountId = null,
            user = syncAdmin
        )
        repoB.voidPurchase(po1.id, "إلغاء من B", syncAdmin)

        syncAll()
        assertEquals(-200.0, dbA.supplierDao().getSupplierById(syncSup.id)!!.balance, 0.001)
        assertEquals(-200.0, dbB.supplierDao().getSupplierById(syncSup.id)!!.balance, 0.001)
        assertEquals(300.0, dbA.purchaseDao().getPurchaseById(po2.id)!!.paidAmount, 0.001)
        assertEquals(0.0, dbA.purchaseDao().getPurchaseById(po2.id)!!.remainingAmount, 0.001)
        assertEquals(300.0, dbB.purchaseDao().getPurchaseById(po2.id)!!.paidAmount, 0.001)
        assertEquals(0.0, dbB.purchaseDao().getPurchaseById(po2.id)!!.remainingAmount, 0.001)
        assertEquals(4500.0, dbA.accountDao().getAccountById("acc_adv_sync_cash")!!.balance, 0.001)
        assertEquals(4500.0, dbB.accountDao().getAccountById("acc_adv_sync_cash")!!.balance, 0.001)
        assertTrue(IntegrityChecker(dbA).checkAll().isEmpty())
        assertTrue(IntegrityChecker(dbB).checkAll().isEmpty())

        // Step 3: B voids the advance payment voucher -> PO-2 reopens to 300 remaining, cash restored to 5000
        repoB.voidSupplierPayment(advVoucher.voucherNumber, "إلغاء المقدم من B", syncAdmin)
        syncAll()
        assertEquals(300.0, dbA.supplierDao().getSupplierById(syncSup.id)!!.balance, 0.001)
        assertEquals(300.0, dbB.supplierDao().getSupplierById(syncSup.id)!!.balance, 0.001)
        assertEquals(0.0, dbA.purchaseDao().getPurchaseById(po2.id)!!.paidAmount, 0.001)
        assertEquals(300.0, dbA.purchaseDao().getPurchaseById(po2.id)!!.remainingAmount, 0.001)
        assertEquals(0.0, dbB.purchaseDao().getPurchaseById(po2.id)!!.paidAmount, 0.001)
        assertEquals(300.0, dbB.purchaseDao().getPurchaseById(po2.id)!!.remainingAmount, 0.001)
        assertEquals(5000.0, dbA.accountDao().getAccountById("acc_adv_sync_cash")!!.balance, 0.001)
        assertEquals(5000.0, dbB.accountDao().getAccountById("acc_adv_sync_cash")!!.balance, 0.001)
        assertTrue(IntegrityChecker(dbA).checkAll().isEmpty())
        assertTrue(IntegrityChecker(dbB).checkAll().isEmpty())
    }

    @Test
    fun transferBetweenAccounts_turningBalanceNegative_logsAuditWarning() = runBlocking {
        repo.transferBetweenAccounts(
            fromAccountId = accBank.id,
            toAccountId = accCash.id,
            amount = 400.0,
            notes = "تحويل يتجاوز الرصيد",
            currentUser = admin
        )
        assertEquals(-150.0, db.accountDao().getAccountById(accBank.id)!!.balance, 0.001)
        assertEquals(5400.0, db.accountDao().getAccountById(accCash.id)!!.balance, 0.001)
        val logs = db.auditLogDao().getAllLogs().first()
        assertTrue(logs.any { it.action == "تحذير: سحب مالي برصيد سالب" && it.details.contains("-150.0") })
        assertTrue(IntegrityChecker(db).checkAll().isEmpty())
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun transferMoneyDialog_negativeBalance_showsWarningAndRequiresExplicitConfirmation() = runComposeUiTest {
        val accounts = listOf(
            AccountEntity(id = "a1", name = "الخزينة الرئيسية", balance = 200.0, isDefault = true),
            AccountEntity(id = "a2", name = "البنك الأهلي", balance = 500.0)
        )
        var confirmCalls = 0
        var confirmedAmount = 0.0

        setContent {
            MatgariTheme {
                TransferMoneyDialog(
                    accounts = accounts,
                    currency = "ج.م",
                    onDismiss = {},
                    onConfirm = { _, _, amt, _ ->
                        confirmCalls++
                        confirmedAmount = amt
                    }
                )
            }
        }

        // Amount within balance -> no warning banner
        onNodeWithTag("transfer_amount_input").performTextInput("150")
        waitForIdle()
        onNodeWithTag("transfer_negative_balance_warning").assertDoesNotExist()

        // Amount exceeds balance -> warning banner appears & requires explicit confirmation dialog
        onNodeWithTag("transfer_amount_input").performTextClearance()
        onNodeWithTag("transfer_amount_input").performTextInput("350")
        waitForIdle()
        onNodeWithTag("transfer_negative_balance_warning").performScrollTo().assertIsDisplayed()

        onNodeWithTag("confirm_transfer_button").performScrollTo().assertIsEnabled().performClick()
        waitForIdle()
        assertEquals("Must not execute before explicit confirmation", 0, confirmCalls)
        onNodeWithTag("confirm_transfer_override_button").assertIsDisplayed()

        // Dismiss cancels without executing
        onNodeWithTag("cancel_transfer_override_button").performClick()
        waitForIdle()
        assertEquals(0, confirmCalls)
        onNodeWithTag("confirm_transfer_override_button").assertDoesNotExist()

        // Re-open and explicitly confirm
        onNodeWithTag("confirm_transfer_button").performScrollTo().performClick()
        waitForIdle()
        onNodeWithTag("confirm_transfer_override_button").performClick()
        waitForIdle()
        assertEquals(1, confirmCalls)
        assertEquals(350.0, confirmedAmount, 0.001)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun supplierPaymentDialog_negativeBalance_showsWarningAndRequiresExplicitConfirmation() = runComposeUiTest {
        val supplier = SupplierEntity(id = "s_ui_neg", name = "مورد الاختبار", balance = 500.0)
        val accounts = listOf(
            AccountEntity(id = "a1", name = "الخزينة الرئيسية", balance = 200.0, isDefault = true)
        )
        var confirmCalls = 0
        var confirmedAmount = 0.0

        setContent {
            MatgariTheme {
                SupplierPaymentDialog(
                    supplier = supplier,
                    accounts = accounts,
                    currency = "ج.م",
                    onDismiss = {},
                    onConfirm = { amt, _, _ ->
                        confirmCalls++
                        confirmedAmount = amt
                    }
                )
            }
        }

        // Amount within treasury balance -> no negative warning
        onNodeWithTag("supplier_payment_amount_input").performTextClearance()
        onNodeWithTag("supplier_payment_amount_input").performTextInput("150")
        waitForIdle()
        onNodeWithTag("supplier_payment_negative_balance_warning").assertDoesNotExist()

        // Amount <= supplier due (500) so NOT overpayment, but > treasury balance (200)
        onNodeWithTag("supplier_payment_amount_input").performTextClearance()
        onNodeWithTag("supplier_payment_amount_input").performTextInput("350")
        waitForIdle()
        onNodeWithTag("supplier_payment_negative_balance_warning")
            .performScrollTo()
            .assertIsDisplayed()

        onNodeWithTag("confirm_supplier_payment_button")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        waitForIdle()
        assertEquals("Must not execute before explicit confirmation", 0, confirmCalls)
        onNodeWithTag("confirm_supplier_payment_override_button").assertIsDisplayed()

        // Dismiss cancels without executing
        onNodeWithTag("cancel_supplier_payment_override_button").performClick()
        waitForIdle()
        assertEquals(0, confirmCalls)
        onNodeWithTag("confirm_supplier_payment_override_button").assertDoesNotExist()

        // Re-open and explicitly confirm
        onNodeWithTag("confirm_supplier_payment_button").performScrollTo().performClick()
        waitForIdle()
        onNodeWithTag("confirm_supplier_payment_override_button").performClick()
        waitForIdle()
        assertEquals(1, confirmCalls)
        assertEquals(350.0, confirmedAmount, 0.001)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun transferMoneyDialog_exactZeroBalance_executesWithoutConfirmationDialog() = runComposeUiTest {
        val accounts = listOf(
            AccountEntity(id = "a1", name = "الخزينة", balance = 500.0, isDefault = true),
            AccountEntity(id = "a2", name = "البنك", balance = 100.0)
        )
        var confirmCalls = 0
        var confirmedAmount = 0.0

        setContent {
            MatgariTheme {
                TransferMoneyDialog(
                    accounts = accounts,
                    currency = "ج.م",
                    onDismiss = {},
                    onConfirm = { _, _, amt, _ ->
                        confirmCalls++
                        confirmedAmount = amt
                    }
                )
            }
        }

        onNodeWithTag("transfer_amount_input").performTextInput("500")
        waitForIdle()
        onNodeWithTag("transfer_negative_balance_warning").assertDoesNotExist()
        onNodeWithTag("confirm_transfer_button").assertIsEnabled().performClick()
        waitForIdle()
        onNodeWithTag("transfer_negative_balance_dialog").assertDoesNotExist()
        assertEquals(1, confirmCalls)
        assertEquals(500.0, confirmedAmount, 0.001)
    }
}
