package com.example

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.ConnectToStoreResult
import com.example.cloud.FullSyncCodec
import com.example.cloud.InMemoryDriveSyncTransport
import com.example.cloud.LedgerRecomputer
import com.example.cloud.SyncEngine
import com.example.cloud.SyncKeyStore
import com.example.core.security.AuthManager
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.ui.MainViewModel
import com.example.util.BackupHelper
import com.example.util.DuplicateEntityException
import com.example.util.IntegrityChecker
import com.example.util.SupplierReceiptGenerator
import com.example.util.calcLineGross
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PurchasesAndSuppliersHardeningTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repo: StoreRepository
    private lateinit var admin: UserEntity
    private lateinit var noSupplierPermUser: UserEntity
    private lateinit var accCash: AccountEntity
    private lateinit var accBank: AccountEntity
    private lateinit var prod1: ProductEntity
    private lateinit var prod2: ProductEntity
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
            id = "admin_ps_test",
            username = "admin_ps",
            fullName = "مدير المشتريات",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            isActive = true
        )
        noSupplierPermUser = UserEntity(
            id = "sales_only_ps_test",
            username = "sales_ps",
            fullName = "بائع بدون صلاحية موردين",
            role = UserRole.SALES.name,
            permissions = Permissions.POS_SELL,
            isActive = true
        )
        db.userDao().insertUser(admin)
        db.userDao().insertUser(noSupplierPermUser)
        db.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1, defaultCountryCode = "+20"))

        accCash = AccountEntity(
            id = "acc_cash_ps",
            name = "الخزينة الرئيسية",
            type = AccountType.CASH_DRAWER.name,
            balance = 5000.0,
            isDefault = true
        )
        accBank = AccountEntity(
            id = "acc_bank_ps",
            name = "حساب البنك",
            type = AccountType.BANK.name,
            balance = 1000.0
        )
        db.accountDao().insertAccount(accCash)
        db.accountDao().insertAccount(accBank)
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                id = "ft_init_cash_ps",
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
                id = "ft_init_bank_ps",
                accountId = accBank.id,
                type = TransactionType.INITIAL_BALANCE.name,
                amount = 1000.0,
                category = "رصيد افتتاحي",
                userId = admin.id,
                date = 1L
            )
        )

        prod1 = ProductEntity(
            id = "prod_ps_1",
            name = "صنف شراء 1",
            buyPrice = 50.0,
            sellPrice = 80.0,
            currentStock = 10.0,
            itemType = ItemType.PRODUCT.name,
            isActive = true
        )
        prod2 = ProductEntity(
            id = "prod_ps_2",
            name = "صنف شراء 2",
            buyPrice = 100.0,
            sellPrice = 150.0,
            currentStock = 5.0,
            itemType = ItemType.PRODUCT.name,
            isActive = true
        )
        db.productDao().insertProduct(prod1)
        db.productDao().insertProduct(prod2)
        db.stockMovementDao().insertMovement(
            StockMovementEntity(
                id = "sm_init_1",
                productId = prod1.id,
                productName = prod1.name,
                type = StockMovementType.INITIAL_STOCK.name,
                quantityChange = 10.0,
                remainingStockAfter = 10.0,
                userId = admin.id,
                date = 1L
            )
        )
        db.stockMovementDao().insertMovement(
            StockMovementEntity(
                id = "sm_init_2",
                productId = prod2.id,
                productName = prod2.name,
                type = StockMovementType.INITIAL_STOCK.name,
                quantityChange = 5.0,
                remainingStockAfter = 5.0,
                userId = admin.id,
                date = 1L
            )
        )
    }

    @After
    fun tearDown() {
        db.close()
        extraDbs.forEach { runCatching { it.close() } }
        extraDbs.clear()
    }

    private suspend fun createSupplier(id: String, name: String = "مورد $id", phone: String = ""): SupplierEntity {
        val s = SupplierEntity(id = id, name = name, phone = phone, isActive = true)
        repo.insertSupplier(s, admin)
        return db.supplierDao().getSupplierById(id)!!
    }

    private suspend fun createCreditPurchase(
        supplier: SupplierEntity,
        id: String,
        qty: Double,
        unitPrice: Double,
        paid: Double,
        createdAt: Long
    ): PurchaseEntity {
        val total = calcLineGross(unitPrice, qty)
        val rem = com.example.util.round2(total - paid)
        return repo.createPurchase(
            purchase = PurchaseEntity(
                id = id,
                supplierId = supplier.id,
                supplierName = supplier.name,
                totalAmount = total,
                finalAmount = total,
                paidAmount = paid,
                remainingAmount = rem,
                paymentMethod = if (paid > 0.0) "نقدي" else "آجل",
                accountId = if (paid > 0.0) accCash.id else null,
                createdAt = createdAt
            ),
            items = listOf(
                PurchaseItemEntity(
                    id = "pi_$id",
                    purchaseId = id,
                    productId = prod1.id,
                    productName = prod1.name,
                    unitBuyPrice = unitPrice,
                    quantity = qty,
                    subtotal = total
                )
            ),
            currentUser = admin
        )
    }

    // =========================================================================
    // 1. Migration 22 -> 23 Upgrade + Indices + Backfill
    // =========================================================================

    @Test
    fun migration22To23_backfillsPaidAtAndCreditAtPurchase_andCreatesIndices() = runBlocking {
        val dbName = "test_ps_mig22_23_${System.nanoTime()}.db"
        val dbFile: File = context.getDatabasePath(dbName)
        if (dbFile.exists()) dbFile.delete()

        val initDb = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()
        initDb.openHelper.writableDatabase.use { sq ->
            sq.execSQL(
                "INSERT INTO suppliers (id, name, phone, whatsapp, email, address, notes, balance, isActive, createdAt, updatedAt, deviceId) " +
                    "VALUES ('sup_m23', 'مورد ترقية', '01000000099', '', '', '', '', 700.0, 1, 1000, 1000, NULL)"
            )
            sq.execSQL(
                "INSERT INTO accounts (id, name, type, balance, accountNumber, notes, isDefault, createdAt, updatedAt, deviceId) " +
                    "VALUES ('acc_m23', 'خزينة 23', 'CASH_DRAWER', 2000.0, '', '', 1, 1000, 1000, NULL)"
            )
            // Legacy partially paid purchase where remainingAmount became 200 after a 500 payment, original credit was 700, original paid was 300
            sq.execSQL(
                "INSERT INTO purchases (id, invoiceNumber, supplierId, supplierName, totalAmount, discountAmount, taxAmount, shippingCost, finalAmount, paidAmount, remainingAmount, paidAtPurchase, creditAtPurchase, paymentMethod, accountId, status, notes, userId, userName, createdAt) " +
                    "VALUES ('po_m23_1', 5001, 'sup_m23', 'مورد ترقية', 1000.0, 0.0, 0.0, 0.0, 1000.0, 800.0, 200.0, 0.0, 0.0, 'نقدي', 'acc_m23', 'COMPLETED', '', 'u1', 'admin', 2000)"
            )
            sq.execSQL(
                "INSERT INTO supplier_ledger (id, supplierId, date, type, refId, refNumber, debit, credit, runningBalance, userId, notes) " +
                    "VALUES ('sl_m23_1', 'sup_m23', 2000, 'PURCHASE', 'po_m23_1', 'PO-5001', 700.0, 0.0, 700.0, 'u1', 'آجل أصلي')"
            )
            sq.execSQL(
                "INSERT INTO financial_transactions (id, accountId, targetAccountId, type, amount, referenceId, referenceNumber, category, paymentMethod, notes, userId, date) " +
                    "VALUES ('ft_m23_1', 'acc_m23', NULL, 'PURCHASE_PAYMENT', 300.0, 'po_m23_1', 'PO-5001', 'مشتريات', 'نقدي', '', 'u1', 2000)"
            )
            // Legacy purchase without ledger/tx entries -> falls back to remainingAmount / (finalAmount - remainingAmount)
            sq.execSQL(
                "INSERT INTO purchases (id, invoiceNumber, supplierId, supplierName, totalAmount, discountAmount, taxAmount, shippingCost, finalAmount, paidAmount, remainingAmount, paidAtPurchase, creditAtPurchase, paymentMethod, accountId, status, notes, userId, userName, createdAt) " +
                    "VALUES ('po_m23_2', 5002, 'sup_m23', 'مورد ترقية', 400.0, 0.0, 0.0, 0.0, 400.0, 150.0, 250.0, 0.0, 0.0, 'نقدي', 'acc_m23', 'COMPLETED', '', 'u1', 'admin', 3000)"
            )

            // Downgrade schema cleanly to exact v22 state
            sq.execSQL("DROP INDEX IF EXISTS `index_purchases_supplierId_status_remainingAmount`")
            sq.execSQL("DROP INDEX IF EXISTS `index_supplier_ledger_refNumber`")
            sq.execSQL("ALTER TABLE `purchases` DROP COLUMN `paidAtPurchase`")
            sq.execSQL("ALTER TABLE `purchases` DROP COLUMN `creditAtPurchase`")
            sq.execSQL("DROP TABLE IF EXISTS `inventory_count_draft_items`")
            sq.execSQL("DROP TABLE IF EXISTS `inventory_count_drafts`")
            sq.execSQL("ALTER TABLE `products` DROP COLUMN `allowDecimalQty`")
            sq.execSQL("DROP TABLE IF EXISTS `damaged_stock_entries`")
            sq.execSQL("ALTER TABLE `customers` DROP COLUMN `customerType`")
            sq.execSQL("ALTER TABLE `customers` DROP COLUMN `defaultPriceTier`")
            sq.execSQL("ALTER TABLE `customers` DROP COLUMN `defaultDiscountPercent`")
            sq.execSQL("ALTER TABLE `sale_items` DROP COLUMN `priceTier`")
            sq.execSQL("ALTER TABLE `order_items` DROP COLUMN `priceTier`")
            sq.execSQL("DROP TABLE IF EXISTS `media_local_state`")
            sq.execSQL("DROP TABLE IF EXISTS `media_assets`")
            sq.execSQL("ALTER TABLE `store_settings` DROP COLUMN `mediaEnabled`")
            sq.execSQL("DROP TABLE IF EXISTS `lan_rejected_operations`")
            sq.execSQL("DROP TABLE IF EXISTS `lan_peers`")
            sq.execSQL("DROP TABLE IF EXISTS `lan_sync_log`")
            sq.execSQL("ALTER TABLE `sync_outbox` DROP COLUMN `actorUserId`")
            sq.execSQL("ALTER TABLE `orders` DROP COLUMN `depositAmount`")
            sq.execSQL("ALTER TABLE `orders` DROP COLUMN `depositAccountId`")
            sq.execSQL("ALTER TABLE `orders` DROP COLUMN `depositTxId`")
            sq.execSQL("ALTER TABLE `orders` DROP COLUMN `depositResolution`")
            sq.execSQL("ALTER TABLE `orders` DROP COLUMN `actualShippingCost`")
            sq.execSQL("ALTER TABLE `orders` DROP COLUMN `shippingExpenseId`")
            sq.execSQL("ALTER TABLE `orders` DROP COLUMN `deliveryAccountId`")
            sq.execSQL("DROP INDEX IF EXISTS `index_expenses_orderId`")
            sq.execSQL("ALTER TABLE `expenses` DROP COLUMN `orderId`")
            sq.execSQL("PRAGMA user_version = 22")
        }
        initDb.close()

        val upgradedDb = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(*AppDatabase.ALL_MIGRATIONS)
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .allowMainThreadQueries()
            .build()
        try {
            val po1 = upgradedDb.purchaseDao().getPurchaseById("po_m23_1")!!
            assertEquals("paidAtPurchase must backfill from PURCHASE_PAYMENT tx", 300.0, po1.paidAtPurchase, 0.001)
            assertEquals("creditAtPurchase must backfill from supplier_ledger PURCHASE debit", 700.0, po1.creditAtPurchase, 0.001)

            val po2 = upgradedDb.purchaseDao().getPurchaseById("po_m23_2")!!
            assertEquals(150.0, po2.paidAtPurchase, 0.001)
            assertEquals(250.0, po2.creditAtPurchase, 0.001)

            val poIndices = mutableSetOf<String>()
            upgradedDb.openHelper.readableDatabase.query("PRAGMA index_list('purchases')").use { c ->
                while (c.moveToNext()) poIndices.add(c.getString(1))
            }
            assertTrue("index_purchases_supplierId_status_remainingAmount must exist", "index_purchases_supplierId_status_remainingAmount" in poIndices)

            val slIndices = mutableSetOf<String>()
            upgradedDb.openHelper.readableDatabase.query("PRAGMA index_list('supplier_ledger')").use { c ->
                while (c.moveToNext()) slIndices.add(c.getString(1))
            }
            assertTrue("index_supplier_ledger_refNumber must exist", "index_supplier_ledger_refNumber" in slIndices)
        } finally {
            upgradedDb.close()
            dbFile.delete()
        }
    }

    // =========================================================================
    // 2. Concurrent Purchase Checkout & Idempotent Purchase ID Retry Guard
    // =========================================================================

    @Test
    fun checkoutPurchase_concurrentCalls_andDuplicateRetryId_createSinglePurchase() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<MatgariApp>()
        val appDb = app.database
        val appRepo = app.repository
        appDb.userDao().insertUser(admin)
        appDb.accountDao().insertAccount(accCash.copy(id = "acc_vm_po", balance = 5000.0))
        appDb.productDao().insertProduct(prod1.copy(id = "prod_vm_po", currentStock = 10.0, buyPrice = 50.0))

        val vm = MainViewModel(app)
        vm.authManager.setCurrentUserForTesting(admin)

        val prodForCart = appDb.productDao().getProductById("prod_vm_po")!!
        vm.addToPurchaseCart(prodForCart)
        vm.updatePurchaseCartItem(prodForCart.id, qty = 4.0, buyPrice = 50.0) // subtotal 200.0

        val beforeCount = appDb.purchaseDao().getPurchasesBetweenSync(0L, Long.MAX_VALUE).size
        val stockBefore = appDb.productDao().getProductById("prod_vm_po")!!.currentStock
        val cashBefore = appDb.accountDao().getAccountById("acc_vm_po")!!.balance

        var successCount = 0
        vm.checkoutPurchase(200.0, "نقدي", "acc_vm_po", "شراء متزامن 1") { successCount++ }
        assertTrue("isPurchaseCheckoutInProgress must be true immediately", vm.isPurchaseCheckoutInProgress.value)
        vm.checkoutPurchase(200.0, "نقدي", "acc_vm_po", "شراء متزامن 2") { successCount++ }

        val deadline = System.currentTimeMillis() + 5000L
        while ((vm.isPurchaseCheckoutInProgress.value || successCount == 0) && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            delay(20)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertFalse(vm.isPurchaseCheckoutInProgress.value)
        assertEquals("Only one concurrent checkoutPurchase call must succeed", 1, successCount)
        assertEquals(beforeCount + 1, appDb.purchaseDao().getPurchasesBetweenSync(0L, Long.MAX_VALUE).size)
        assertEquals(stockBefore + 4.0, appDb.productDao().getProductById("prod_vm_po")!!.currentStock, 0.001)
        assertEquals(cashBefore - 200.0, appDb.accountDao().getAccountById("acc_vm_po")!!.balance, 0.001)

        // Direct repository idempotent retry with identical purchaseId throws and mutates nothing
        val fixedId = "po_idemp_${UUID.randomUUID()}"
        val poEntity = PurchaseEntity(
            id = fixedId,
            totalAmount = 100.0,
            finalAmount = 100.0,
            paidAmount = 100.0,
            remainingAmount = 0.0,
            paymentMethod = "نقدي",
            accountId = accCash.id
        )
        val poItems = listOf(
            PurchaseItemEntity(
                purchaseId = fixedId,
                productId = prod1.id,
                productName = prod1.name,
                unitBuyPrice = 50.0,
                quantity = 2.0,
                subtotal = 100.0
            )
        )
        val firstSaved = repo.createPurchase(poEntity, poItems, admin)
        val dupErr = runCatching { repo.createPurchase(poEntity, poItems, admin) }.exceptionOrNull()
        assertTrue(dupErr is IllegalStateException)
        assertTrue(dupErr!!.message!!.contains("تم حفظ هذه الفاتورة مسبقاً"))
        assertNotNull(db.purchaseDao().getPurchaseById(firstSaved.id))
    }

    // =========================================================================
    // 3. Supplier Payment Concurrency, Validation & Dedicated PaymentMethod Column
    // =========================================================================

    @Test
    fun recordSupplierPayment_concurrency_validation_andPaymentMethodColumn() = runBlocking {
        val sup = createSupplier("sup_val", "مورد التحقق")
        createCreditPurchase(sup, "po_val_1", qty = 10.0, unitPrice = 100.0, paid = 0.0, createdAt = 1000L)

        // Repository validations
        assertTrue(
            runCatching { repo.recordSupplierPaymentWithReceipt(sup.id, 0.0, accCash.id, "", admin) }
                .exceptionOrNull() is IllegalArgumentException
        )
        val missingSupErr = runCatching {
            repo.recordSupplierPaymentWithReceipt("nonexistent_sup", 100.0, accCash.id, "", admin)
        }.exceptionOrNull()
        assertTrue(missingSupErr is IllegalArgumentException)
        assertTrue(missingSupErr!!.message!!.contains("غير موجود"))

        assertTrue(
            runCatching { repo.recordSupplierPaymentWithReceipt(sup.id, 100.0, "nonexistent_acc", "", admin) }
                .exceptionOrNull() is IllegalArgumentException
        )
        assertTrue(
            runCatching {
                repo.recordSupplierPaymentWithReceipt(
                    supplierId = sup.id,
                    amount = 100.0,
                    accountId = accCash.id,
                    notes = "",
                    currentUser = admin,
                    paymentDate = System.currentTimeMillis() + 600_000L
                )
            }.exceptionOrNull() is IllegalArgumentException
        )

        // Stores actual paymentMethod ("فودافون كاش"), NOT account name ("الخزينة الرئيسية")
        val receipt = repo.recordSupplierPaymentWithReceipt(
            supplierId = sup.id,
            amount = 250.0,
            accountId = accCash.id,
            notes = "سداد محفظة",
            currentUser = admin,
            paymentMethod = "فودافون كاش"
        )
        assertTrue(receipt.voucherNumber.startsWith("PAY-SUPP-"))
        val tx = db.accountDao().getTransactionByTypeAndRef(TransactionType.SUPPLIER_PAYMENT.name, receipt.voucherNumber)!!
        assertEquals("فودافون كاش", tx.paymentMethod)
        assertNotEquals(accCash.name, tx.paymentMethod)

        // Concurrency guard on MainViewModel.recordSupplierPayment
        val app = ApplicationProvider.getApplicationContext<MatgariApp>()
        val vmSup = SupplierEntity(id = "sup_vm_conc", name = "مورد تزامن", isActive = true)
        app.repository.insertSupplier(vmSup, admin)
        app.database.accountDao().insertAccount(accCash.copy(id = "acc_vm_pay", balance = 3000.0))
        val vm = MainViewModel(app)
        vm.authManager.setCurrentUserForTesting(admin)

        var receiptsReceived = 0
        vm.recordSupplierPayment("sup_vm_conc", 200.0, "acc_vm_pay", "دفعة 1") { receiptsReceived++ }
        assertTrue("isSupplierPaymentInProgress must be true immediately", vm.isSupplierPaymentInProgress.value)
        vm.recordSupplierPayment("sup_vm_conc", 200.0, "acc_vm_pay", "دفعة 2") { receiptsReceived++ }

        val deadline = System.currentTimeMillis() + 5000L
        while ((vm.isSupplierPaymentInProgress.value || receiptsReceived == 0) && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            delay(20)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertFalse(vm.isSupplierPaymentInProgress.value)
        assertEquals(1, receiptsReceived)
        val vmLedger = app.database.supplierLedgerDao().getLedgerForSupplierSync("sup_vm_conc")
        assertEquals(1, vmLedger.count { it.type == SupplierLedgerType.PAYMENT.name })
    }

    // =========================================================================
    // 4. FIFO + Target Purchase Allocation, Excess Credit, Receipt Lookup & Void
    // =========================================================================

    @Test
    fun supplierPayment_targetAndFifoAllocation_excessCredit_andVoidReversal() = runBlocking {
        val sup = createSupplier("sup_fifo", "مورد التوزيع", "01055556666")
        val po1 = createCreditPurchase(sup, "po_fifo_1", qty = 4.0, unitPrice = 100.0, paid = 0.0, createdAt = 1000L) // 400
        val po2 = createCreditPurchase(sup, "po_fifo_2", qty = 6.0, unitPrice = 100.0, paid = 0.0, createdAt = 2000L) // 600
        assertEquals(1000.0, db.supplierDao().getSupplierById(sup.id)!!.balance, 0.001)

        // 1) Pay 500 targeting po2 specifically
        val v1 = repo.recordSupplierPaymentWithReceipt(
            supplierId = sup.id,
            amount = 500.0,
            accountId = accBank.id,
            notes = "تحويل لفاتورة 2",
            currentUser = admin,
            paymentDate = 3000L,
            paymentMethod = "تحويل بنكي",
            targetPurchaseId = po2.id
        )
        assertEquals(1, v1.allocations.size)
        assertEquals(po2.id, v1.allocations.first().purchaseId)
        assertEquals(500.0, v1.allocations.first().amountApplied, 0.001)
        assertEquals(100.0, v1.allocations.first().purchaseRemainingAfter, 0.001)
        assertEquals(0.0, v1.excessCreditAmount, 0.001)
        assertEquals(1000.0, v1.balanceBefore, 0.001)
        assertEquals(500.0, v1.balanceAfter, 0.001)

        val fetchedV1 = repo.getSupplierPaymentByNumber(v1.voucherNumber)!!
        assertEquals(v1.voucherNumber, fetchedV1.voucherNumber)
        assertEquals("تحويل بنكي", fetchedV1.paymentMethod)
        assertEquals(500.0, fetchedV1.totalAmount, 0.001)
        assertEquals(1, fetchedV1.allocations.size)

        // 2) Pay 800 via FIFO (po1 needs 400, po2 needs 100, excess 300 becomes advance credit)
        val v2 = repo.recordSupplierPaymentWithReceipt(
            supplierId = sup.id,
            amount = 800.0,
            accountId = accCash.id,
            notes = "دفعة شاملة + مقدم",
            currentUser = admin,
            paymentDate = 4000L,
            paymentMethod = "نقدي"
        )
        assertEquals(2, v2.allocations.size)
        assertEquals(po1.id, v2.allocations[0].purchaseId)
        assertEquals(400.0, v2.allocations[0].amountApplied, 0.001)
        assertEquals(po2.id, v2.allocations[1].purchaseId)
        assertEquals(100.0, v2.allocations[1].amountApplied, 0.001)
        assertEquals(300.0, v2.excessCreditAmount, 0.001)
        assertEquals(-300.0, db.supplierDao().getSupplierById(sup.id)!!.balance, 0.001)
        assertEquals(0.0, db.purchaseDao().getPurchaseById(po1.id)!!.remainingAmount, 0.001)
        assertEquals(0.0, db.purchaseDao().getPurchaseById(po2.id)!!.remainingAmount, 0.001)

        // Permission & reason checks on voidSupplierPayment
        assertTrue(
            runCatching { repo.voidSupplierPayment(v2.voucherNumber, "سبب", noSupplierPermUser) }
                .exceptionOrNull() is SecurityException
        )
        assertTrue(
            runCatching { repo.voidSupplierPayment(v2.voucherNumber, "   ", admin) }
                .exceptionOrNull() is IllegalArgumentException
        )

        // 3) Void v2 (800) -> restores po1 remaining 400, po2 remaining 100, supplier balance 500, cash +800
        val cashBeforeVoid = db.accountDao().getAccountById(accCash.id)!!.balance
        repo.voidSupplierPayment(v2.voucherNumber, "خطأ في المبلغ", admin)

        assertEquals(400.0, db.purchaseDao().getPurchaseById(po1.id)!!.remainingAmount, 0.001)
        assertEquals(100.0, db.purchaseDao().getPurchaseById(po2.id)!!.remainingAmount, 0.001)
        assertEquals(500.0, db.supplierDao().getSupplierById(sup.id)!!.balance, 0.001)
        assertEquals(cashBeforeVoid + 800.0, db.accountDao().getAccountById(accCash.id)!!.balance, 0.001)
        assertTrue(repo.getSupplierPaymentByNumber(v2.voucherNumber)!!.isVoided)

        // Double void rejected
        val doubleVoidErr = runCatching { repo.voidSupplierPayment(v2.voucherNumber, "مرة ثانية", admin) }.exceptionOrNull()
        assertTrue(doubleVoidErr is IllegalStateException)

        assertTrue("IntegrityChecker must report 0 discrepancies", IntegrityChecker(db).checkAll().isEmpty())
    }

    // =========================================================================
    // 5. Void Purchase After Payment & Accounting Invariants
    // =========================================================================

    @Test
    fun voidPurchase_afterPartialPayment_preservesLedgerAndTreasuryInvariants() = runBlocking {
        val sup = createSupplier("sup_inv", "مورد الثوابت")
        // Partial purchase: total 600, paid 200, credit 400
        val po1 = createCreditPurchase(sup, "po_inv_1", qty = 6.0, unitPrice = 100.0, paid = 200.0, createdAt = 1000L)
        // Pay 150 towards po1 -> po1 remaining becomes 250, supplier balance becomes 250
        repo.recordSupplierPaymentWithReceipt(sup.id, 150.0, accCash.id, "سداد جزئي", admin, paymentDate = 2000L)

        // Void po1 -> cash +200 (PO payment reversal), supplier ledger credit 400 (remaining debt from payment 150 stays as credit -150!)
        repo.voidPurchase(po1.id, "توريد مرفوض", admin)

        assertEquals("VOIDED", db.purchaseDao().getPurchaseById(po1.id)!!.status)
        assertEquals(-150.0, db.supplierDao().getSupplierById(sup.id)!!.balance, 0.001)
        assertTrue("IntegrityChecker must be clean after voidPurchase", IntegrityChecker(db).checkAll().isEmpty())

        LedgerRecomputer(db).recomputeAll()
        assertEquals(-150.0, db.supplierDao().getSupplierById(sup.id)!!.balance, 0.001)
        assertTrue("IntegrityChecker must stay clean after LedgerRecomputer", IntegrityChecker(db).checkAll().isEmpty())
    }

    // =========================================================================
    // 6. Two-Device Offline Sync Convergence & Legacy Codec Compatibility
    // =========================================================================

    @Test
    fun twoOfflineDevices_supplierPaymentsAndPurchase_convergeWithoutVoucherCollision() = runBlocking {
        val transport = InMemoryDriveSyncTransport()
        val token = "tok_ps_sync"
        val storeId = "store_ps_sync"
        val pwd = "SyncPassword#2026"
        var nowMs = 1_760_000_000_000L

        fun makeDb(name: String): AppDatabase {
            val d = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
                .allowMainThreadQueries()
                .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
                .build()
            extraDbs += d
            return d
        }

        val dbA = makeDb("A")
        val dbB = makeDb("B")
        val repoA = StoreRepository(dbA, deviceIndexProvider = { 0 })
        val repoB = StoreRepository(dbB, deviceIndexProvider = { 1 })

        val salt = com.example.util.SecurityUtils.generateSalt()
        val hash = com.example.util.SecurityUtils.hashPin("7418", salt)
        val syncAdmin = admin.copy(id = "u_sync_admin", pinCode = "", pinHash = hash, pinSalt = salt, createdAt = nowMs, updatedAt = nowMs)
        dbA.userDao().insertUser(syncAdmin)

        val ksA = SyncKeyStore(context, "ks_ps_a_${System.nanoTime()}")
        val ksB = SyncKeyStore(context, "ks_ps_b_${System.nanoTime()}")
        var devBIndex = 1

        val engineA = SyncEngine(
            db = dbA,
            transport = transport,
            keyStore = ksA,
            deviceIdProvider = { "dev_ps_A" },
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
            deviceIdProvider = { "dev_ps_B" },
            deviceNameProvider = { "جهاز B" },
            deviceIndexProvider = { devBIndex },
            onDeviceIndexAssigned = { devBIndex = it },
            currentUserIdProvider = { syncAdmin.id },
            clock = { nowMs },
            retryBaseDelayMs = 1L
        )

        dbA.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1))
        dbA.accountDao().insertAccount(accCash.copy(id = "acc_sync_cash", balance = 5000.0))
        dbA.accountDao().insertTransaction(
            FinancialTransactionEntity(id = "ft_sync_init", accountId = "acc_sync_cash", type = TransactionType.INITIAL_BALANCE.name, amount = 5000.0, userId = syncAdmin.id, date = nowMs)
        )
        dbA.productDao().insertProduct(prod1.copy(id = "p_sync_1", currentStock = 20.0))
        dbA.stockMovementDao().insertMovement(
            StockMovementEntity(id = "sm_sync_init", productId = "p_sync_1", productName = prod1.name, type = StockMovementType.INITIAL_STOCK.name, quantityChange = 20.0, remainingStockAfter = 20.0, userId = syncAdmin.id, date = nowMs)
        )
        val supSync = SupplierEntity(id = "sup_sync_1", name = "مورد المزامنة", phone = "01088889999")
        repoA.insertSupplier(supSync, syncAdmin)

        // Purchase of 1000 (200 paid, 800 credit) on A before connecting B
        repoA.createPurchase(
            purchase = PurchaseEntity(
                id = "po_sync_1",
                supplierId = supSync.id,
                supplierName = supSync.name,
                totalAmount = 1000.0,
                finalAmount = 1000.0,
                paidAmount = 200.0,
                remainingAmount = 800.0,
                paymentMethod = "نقدي",
                accountId = "acc_sync_cash",
                createdAt = nowMs
            ),
            items = listOf(
                PurchaseItemEntity(id = "pi_sync_1", purchaseId = "po_sync_1", productId = "p_sync_1", productName = prod1.name, unitBuyPrice = 50.0, quantity = 20.0, subtotal = 1000.0)
            ),
            currentUser = syncAdmin
        )

        engineA.createNewStore(token, storeId, "متجر الموردين", pwd, syncAdmin).getOrThrow()
        assertTrue(engineB.connectToExistingStore(token, pwd).getOrThrow() is ConnectToStoreResult.Connected)

        // Now BOTH devices go offline and pay the SAME supplier simultaneously!
        nowMs += 5_000L
        val rA = repoA.recordSupplierPaymentWithReceipt(supSync.id, 300.0, "acc_sync_cash", "سداد A", syncAdmin, paymentDate = nowMs, paymentMethod = "نقدي")
        nowMs += 2_000L
        val rB = repoB.recordSupplierPaymentWithReceipt(supSync.id, 250.0, "acc_sync_cash", "سداد B", syncAdmin, paymentDate = nowMs, paymentMethod = "فيزا")

        assertNotEquals("Offline voucher numbers must not collide", rA.voucherNumber, rB.voucherNumber)

        // Sync bidirectionally (A pushes -> B pulls & pushes -> A pulls)
        nowMs += 5_000L
        engineA.syncNow(token).getOrThrow()
        engineB.syncNow(token).getOrThrow()
        engineA.syncNow(token).getOrThrow()

        // Verify both devices converge identically!
        val supA = dbA.supplierDao().getSupplierById(supSync.id)!!
        val supB = dbB.supplierDao().getSupplierById(supSync.id)!!
        assertEquals(250.0, supA.balance, 0.001)
        assertEquals(supA.balance, supB.balance, 0.001)

        val cashA = dbA.accountDao().getAccountById("acc_sync_cash")!!.balance
        val cashB = dbB.accountDao().getAccountById("acc_sync_cash")!!.balance
        assertEquals(4250.0, cashA, 0.001) // 5000 - 200 (PO) - 300 (A) - 250 (B)
        assertEquals(cashA, cashB, 0.001)

        val poA = dbA.purchaseDao().getPurchaseById("po_sync_1")!!
        val poB = dbB.purchaseDao().getPurchaseById("po_sync_1")!!
        assertEquals(750.0, poA.paidAmount, 0.001) // 200 + 300 + 250
        assertEquals(250.0, poA.remainingAmount, 0.001)
        assertEquals(poA.paidAmount, poB.paidAmount, 0.001)
        assertEquals(poA.remainingAmount, poB.remainingAmount, 0.001)

        assertTrue(IntegrityChecker(dbA).checkAll().isEmpty())
        assertTrue(IntegrityChecker(dbB).checkAll().isEmpty())

        // Legacy Purchase JSON compatibility (without paidAtPurchase / creditAtPurchase keys)
        val legacyJson = JSONObject().apply {
            put("id", "po_legacy_codec")
            put("invoiceNumber", 5099L)
            put("totalAmount", 500.0)
            put("finalAmount", 500.0)
            put("paidAmount", 120.0)
            put("remainingAmount", 380.0)
        }
        val decodedLegacy = FullSyncCodec.decodePurchase(legacyJson)
        assertEquals(120.0, decodedLegacy.paidAtPurchase, 0.001)
        assertEquals(380.0, decodedLegacy.creditAtPurchase, 0.001)
    }

    // =========================================================================
    // 7. Safe Supplier Deletion Guards
    // =========================================================================

    @Test
    fun deleteSupplier_rejectsBalanceOrAnyHistory_andLogsCleanDelete() = runBlocking {
        // 1) Non-zero balance rejected
        val supBal = createSupplier("sup_del_bal", "مورد برصيد")
        db.supplierDao().updateSupplier(supBal.copy(balance = 100.0))
        val errBal = runCatching { repo.deleteSupplier(supBal, admin) }.exceptionOrNull()
        assertTrue(errBal is IllegalStateException)
        assertTrue(errBal!!.message!!.contains("تعطيل المورد"))

        // 2) Linked financial transaction only (even if balance = 0) rejected
        val supTx = createSupplier("sup_del_tx", "مورد بحركة خزينة")
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(id = "ft_del_sup", accountId = accCash.id, type = TransactionType.SUPPLIER_PAYMENT.name, amount = 50.0, referenceId = supTx.id)
        )
        assertTrue(runCatching { repo.deleteSupplier(supTx, admin) }.exceptionOrNull() is IllegalStateException)

        // 3) Purchase return (returns row) rejected
        val supRet = createSupplier("sup_del_ret", "مورد بمرتجع")
        db.returnDao().insertReturn(
            ReturnEntity(id = "ret_del_sup", type = ReturnType.PURCHASE_RETURN.name, entityId = supRet.id, entityName = supRet.name, totalAmount = 50.0)
        )
        assertTrue(runCatching { repo.deleteSupplier(supRet, admin) }.exceptionOrNull() is IllegalStateException)

        // 4) Clean supplier succeeds and logs audit
        val supClean = createSupplier("sup_del_clean", "مورد نظيف")
        repo.deleteSupplier(supClean, admin)
        assertNull(db.supplierDao().getSupplierById(supClean.id))
        val logs = db.auditLogDao().getAllLogs().first()
        assertTrue(logs.any { it.action == "حذف مورد" && it.details.contains("مورد نظيف") })
    }

    // =========================================================================
    // 8. createPurchase Validation & Negative Treasury Audit Warning
    // =========================================================================

    @Test
    fun createPurchase_strictValidation_andNegativeTreasuryAuditWarning() = runBlocking {
        // Empty items rejected
        assertTrue(
            runCatching { repo.createPurchase(PurchaseEntity(finalAmount = 0.0), emptyList(), admin) }
                .exceptionOrNull() is IllegalArgumentException
        )

        // Missing product rejected
        assertTrue(
            runCatching {
                repo.createPurchase(
                    PurchaseEntity(totalAmount = 50.0, finalAmount = 50.0, paidAmount = 50.0, accountId = accCash.id),
                    listOf(PurchaseItemEntity(purchaseId = "x", productId = "missing_id", productName = "مفقود", unitBuyPrice = 50.0, quantity = 1.0, subtotal = 50.0)),
                    admin
                )
            }.exceptionOrNull() is IllegalArgumentException
        )

        // Inactive & SERVICE products rejected
        val inactiveProd = ProductEntity(id = "p_inactive", name = "معطل", itemType = ItemType.PRODUCT.name, isActive = false, buyPrice = 10.0)
        val serviceProd = ProductEntity(id = "p_service", name = "خدمة", itemType = ItemType.SERVICE.name, isActive = true, buyPrice = 10.0)
        db.productDao().insertProduct(inactiveProd)
        db.productDao().insertProduct(serviceProd)

        assertTrue(
            runCatching {
                repo.createPurchase(
                    PurchaseEntity(totalAmount = 10.0, finalAmount = 10.0, paidAmount = 10.0, accountId = accCash.id),
                    listOf(PurchaseItemEntity(purchaseId = "x1", productId = inactiveProd.id, productName = inactiveProd.name, unitBuyPrice = 10.0, quantity = 1.0, subtotal = 10.0)),
                    admin
                )
            }.exceptionOrNull() is IllegalArgumentException
        )
        assertTrue(
            runCatching {
                repo.createPurchase(
                    PurchaseEntity(totalAmount = 10.0, finalAmount = 10.0, paidAmount = 10.0, accountId = accCash.id),
                    listOf(PurchaseItemEntity(purchaseId = "x2", productId = serviceProd.id, productName = serviceProd.name, unitBuyPrice = 10.0, quantity = 1.0, subtotal = 10.0)),
                    admin
                )
            }.exceptionOrNull() is IllegalArgumentException
        )

        // Line subtotal mismatch rejected
        assertTrue(
            runCatching {
                repo.createPurchase(
                    PurchaseEntity(totalAmount = 999.0, finalAmount = 999.0, paidAmount = 999.0, accountId = accCash.id),
                    listOf(PurchaseItemEntity(purchaseId = "x3", productId = prod1.id, productName = prod1.name, unitBuyPrice = 50.0, quantity = 2.0, subtotal = 999.0)),
                    admin
                )
            }.exceptionOrNull() is IllegalArgumentException
        )

        // Treasury negative balance warning logged in audit_logs for BOTH createPurchase and supplier payment
        val lowAcc = AccountEntity(id = "acc_low_ps", name = "خزينة صغيرة", type = AccountType.CASH_DRAWER.name, balance = 100.0)
        db.accountDao().insertAccount(lowAcc)
        repo.createPurchase(
            purchase = PurchaseEntity(id = "po_neg_warn", totalAmount = 300.0, finalAmount = 300.0, paidAmount = 300.0, remainingAmount = 0.0, accountId = lowAcc.id, paymentMethod = "نقدي"),
            items = listOf(PurchaseItemEntity(purchaseId = "po_neg_warn", productId = prod1.id, productName = prod1.name, unitBuyPrice = 100.0, quantity = 3.0, subtotal = 300.0)),
            currentUser = admin
        )
        val supWarn = createSupplier("sup_neg_warn", "مورد تحذير")
        repo.recordSupplierPaymentWithReceipt(supWarn.id, 150.0, lowAcc.id, "سداد سالب", admin)

        val warnLogs = db.auditLogDao().getAllLogs().first().filter { it.action == "تحذير: سحب مالي برصيد سالب" }
        assertEquals(2, warnLogs.size)
        assertTrue(warnLogs.any { it.details.contains("فاتورة شراء") })
        assertTrue(warnLogs.any { it.details.contains("سند سداد مورد") })
    }

    // =========================================================================
    // 9. Duplicate Supplier Phone Guard
    // =========================================================================

    @Test
    fun supplierPhoneUniqueness_rejectsNormalizedDuplicates_andAllowsDeactivation() = runBlocking {
        val original = createSupplier("sup_dup_1", "مورد أصلي", phone = "01012345678")

        listOf("+20 101 234 5678", "٠١٠١٢٣٤٥٦٧٨", "00201012345678").forEach { dupPhone ->
            val err = runCatching {
                repo.insertSupplier(
                    SupplierEntity(id = "sup_dup_${dupPhone.hashCode()}", name = "مورد مكرر", phone = dupPhone),
                    admin
                )
            }.exceptionOrNull()
            assertTrue("Phone $dupPhone must be rejected as duplicate", err is DuplicateEntityException)
        }

        // Deactivation is never blocked
        repo.updateSupplier(original.copy(isActive = false), admin)
        assertFalse(db.supplierDao().getSupplierById(original.id)!!.isActive)
    }

    // =========================================================================
    // 10. Supplier Receipt Generator (WhatsApp & PDF A4 / Thermal)
    // =========================================================================

    @Test
    fun supplierReceiptGenerator_formatsWhatsApp_andGeneratesA4AndThermalPdf() = runBlocking {
        val sup = createSupplier("sup_rcp_gen", "مورد السند", "01077778888")
        createCreditPurchase(sup, "po_rcp_gen", qty = 3.0, unitPrice = 100.0, paid = 0.0, createdAt = 1000L)
        val receipt = repo.recordSupplierPaymentWithReceipt(sup.id, 350.0, accCash.id, "دفعة اختبارية", admin, paymentMethod = "نقدي")
        val settings = db.storeSettingsDao().getSettings()!!

        val waText = SupplierReceiptGenerator.formatWhatsAppVoucherText(receipt, settings)
        assertTrue(waText.contains(receipt.voucherNumber))
        assertTrue(waText.contains("مورد السند"))
        assertTrue(waText.contains("350.00"))
        assertTrue(waText.contains("50.00"))

        val a4Pdf = SupplierReceiptGenerator.generatePaymentVoucherPdf(context, receipt, settings, thermal80mm = false)
        assertNotNull(a4Pdf)
        assertTrue(a4Pdf!!.exists() && a4Pdf.length() > 0L)

        val thermalPdf = SupplierReceiptGenerator.generatePaymentVoucherPdf(context, receipt, settings, thermal80mm = true)
        assertNotNull(thermalPdf)
        assertTrue(thermalPdf!!.exists() && thermalPdf.length() > 0L)
    }
}
