package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.*
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.ui.screens.ConflictActionTarget
import com.example.ui.screens.presentSyncConflict
import com.example.util.IntegrityChecker
import com.example.util.SalePaymentLine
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

/**
 * اختبار إلغاء فاتورة بيع وفاتورة شراء على جهازين offline ثم المزامنة بالاتجاهين:
 * - يتحقق من المعرّفات الثابتة لحركات الخزينة والمخزون وقيود العميل/المورد.
 * - يتحقق من انعكاس الخزينة والمخزون والأرصدة مرة واحدة فقط على الجهازين.
 * - يتحقق من رصد البيانات القديمة المكررة وعرضها للمدير في sync_conflicts بدون أي حذف تلقائي.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OfflineVoidDeduplicationAndLegacyAuditTest {

    private lateinit var app: MatgariApp
    private lateinit var transport: InMemoryDriveSyncTransport
    private val openDbs = mutableListOf<AppDatabase>()

    private val storeId = "store_offline_void_dedup"
    private val syncPassword = "Matgari#VoidDedup!2026"
    private val token = "drive_access_token_valid"
    private var nowMs = 1_760_300_000_000L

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
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        transport = InMemoryDriveSyncTransport(nowProvider = { nowMs })
    }

    @After
    fun tearDown() {
        openDbs.forEach { runCatching { it.close() } }
        openDbs.clear()
    }

    private fun createNode(id: String, name: String): DeviceNode {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        openDbs.add(db)
        val ksPrefsName = "ks_void_dedup_${id}_${UUID.randomUUID()}"
        app.getSharedPreferences(ksPrefsName, Context.MODE_PRIVATE).edit().clear().commit()
        val ks = SyncKeyStore(app, ksPrefsName)
        var currentIndex = 0
        var currentRegAt = 0L
        var nodeRef: DeviceNode? = null
        val repo = StoreRepository(db = db, deviceIndexProvider = { currentIndex })
        val engine = SyncEngine(
            db = db,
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
        runBlocking { db.syncDao().setDeviceId(id) }
        return DeviceNode(id, name, currentIndex, currentRegAt, db, repo, ks, engine).also {
            nodeRef = it
        }
    }

    private suspend fun createAdminUser(db: AppDatabase, id: String = "user_admin"): UserEntity {
        val salt = SecurityUtils.generateSalt()
        val hash = SecurityUtils.hashPin("7531", salt)
        val admin = UserEntity(
            id = id,
            username = "owner",
            fullName = "صاحب المتجر",
            role = UserRole.ADMIN.name,
            pinCode = "",
            pinHash = hash,
            pinSalt = salt,
            mustChangePin = false,
            isActive = true,
            permissions = Permissions.getAllPermissions().joinToString(",")
        )
        db.userDao().insertUser(admin)
        return admin
    }

    private suspend fun setupTwoSyncedPeers(): Triple<DeviceNode, DeviceNode, UserEntity> {
        val devA = createNode("dev_void_A", "جهاز A")
        val devB = createNode("dev_void_B", "جهاز B")
        val admin = createAdminUser(devA.db)

        devA.db.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1, storeName = "متجر الاختبار"))
        devA.db.categoryDao().insertCategory(CategoryEntity(id = "cat_1", name = "إكسسوارات"))
        devA.db.accountDao().insertAccount(
            AccountEntity(id = "acc_cash", name = "الخزينة الرئيسية", type = AccountType.CASH_DRAWER.name, balance = 10_000.0, isDefault = true)
        )
        devA.db.accountDao().insertAccount(
            AccountEntity(id = "acc_bank", name = "حساب البنك", type = AccountType.BANK.name, balance = 5_000.0, isDefault = false)
        )
        devA.db.customerDao().insertCustomer(
            CustomerEntity(id = "cust_1", name = "أحمد عميل", phone = "01012345678", balance = 0.0, creditLimit = 5_000.0)
        )
        devA.db.supplierDao().insertSupplier(
            SupplierEntity(id = "supp_1", name = "مورد رئيسي", phone = "01099998888", balance = 0.0)
        )
        devA.db.productDao().insertProduct(
            ProductEntity(
                id = "prod_1",
                name = "سماعة بلوتوث",
                categoryId = "cat_1",
                buyPrice = 100.0,
                sellPrice = 150.0,
                currentStock = 20.0
            )
        )
        devA.db.productDao().insertProduct(
            ProductEntity(
                id = "mat_1",
                name = "ورق تغليف",
                categoryId = "cat_1",
                buyPrice = 10.0,
                sellPrice = 0.0,
                currentStock = 10.0,
                itemType = ItemType.MATERIAL.name
            )
        )

        devA.engine.createNewStore(token, storeId, "متجر الاختبار", syncPassword, admin).getOrThrow()
        nowMs += 1_000L
        val joinOutcome = devB.engine.connectToExistingStore(token, syncPassword).getOrThrow()
        assertTrue(joinOutcome is ConnectToStoreResult.Connected)
        return Triple(devA, devB, admin)
    }

    @Test
    fun voidSale_onTwoOfflineDevices_reversesStockTreasuryAndCustomerBalanceOnce() = runBlocking {
        val (devA, devB, admin) = setupTwoSyncedPeers()

        nowMs += 1_000L
        val prodItemId = "si_prod_1"
        val jobItemId = "si_job_1"
        val sale = devA.repo.createSale(
            sale = SaleEntity(
                id = "sale_void_dup_1",
                customerId = "cust_1",
                customerName = "أحمد عميل",
                totalAmount = 400.0,
                discountAmount = 0.0,
                taxAmount = 0.0,
                finalAmount = 400.0,
                paidAmount = 250.0,
                remainingAmount = 150.0,
                paymentMethod = "مقسم",
                accountId = "acc_cash",
                createdAt = nowMs
            ),
            items = listOf(
                SaleItemEntity(
                    id = prodItemId,
                    saleId = "sale_void_dup_1",
                    productId = "prod_1",
                    productName = "سماعة بلوتوث",
                    itemType = ItemType.PRODUCT.name,
                    unitPrice = 150.0,
                    buyCost = 100.0,
                    quantity = 2.0,
                    subtotal = 300.0
                ),
                SaleItemEntity(
                    id = jobItemId,
                    saleId = "sale_void_dup_1",
                    productId = "",
                    productName = "تغليف خاص",
                    itemType = ItemType.CUSTOM_JOB.name,
                    unitPrice = 100.0,
                    buyCost = 30.0,
                    quantity = 1.0,
                    subtotal = 100.0
                )
            ),
            materialsPerItem = mapOf(
                jobItemId to listOf(
                    CustomJobMaterialInput(
                        materialId = "mat_1",
                        materialName = "ورق تغليف",
                        quantity = 3.0,
                        unitCost = 10.0,
                        unit = "متر"
                    )
                )
            ),
            currentUser = admin,
            paymentLines = listOf(
                SalePaymentLine(method = "نقدي", accountId = "acc_cash", amount = 150.0),
                SalePaymentLine(method = "بنك", accountId = "acc_bank", amount = 100.0)
            )
        )

        val salePaymentTxs = devA.db.accountDao().getTransactionsByReference(TransactionType.SALE_PAYMENT.name, sale.id)
        assertEquals(2, salePaymentTxs.size)
        val consumedMat = devA.db.saleItemMaterialDao().getMaterialsForSale(sale.id).single()

        // Sync completed sale to Device B
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()

        // Confirm pre-void state on Device B
        assertEquals(18.0, devB.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)
        assertEquals(7.0, devB.db.productDao().getProductById("mat_1")!!.currentStock, 0.001)
        assertEquals(10_150.0, devB.db.accountDao().getAccountById("acc_cash")!!.balance, 0.001)
        assertEquals(5_100.0, devB.db.accountDao().getAccountById("acc_bank")!!.balance, 0.001)
        assertEquals(150.0, devB.db.customerDao().getCustomerById("cust_1")!!.balance, 0.001)

        // Both devices void the SAME sale OFFLINE
        nowMs += 1_000L
        devA.repo.voidSale(sale.id, "إلغاء من جهاز A", admin)
        nowMs += 1_000L
        devB.repo.voidSale(sale.id, "إلغاء من جهاز B", admin)

        // Sync both ways (B uploads first -> A syncs -> B syncs -> A syncs)
        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()

        val expectedProdVoidMovId = "sm_void_sale_${sale.id}_$prodItemId"
        val expectedMatVoidMovId = "sm_void_sale_${sale.id}_mat_${consumedMat.id}"
        val expectedVoidTxIds = salePaymentTxs.map { "tx_void_sale_${sale.id}_${it.id}" }.toSet()
        val expectedVoidClId = "cl_void_sale_${sale.id}"

        for (node in listOf(devA, devB)) {
            assertEquals(SaleStatus.VOIDED.name, node.db.saleDao().getSaleById(sale.id)!!.status)

            // Stock restored EXACTLY ONCE with deterministic IDs
            assertEquals(20.0, node.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)
            assertEquals(10.0, node.db.productDao().getProductById("mat_1")!!.currentStock, 0.001)

            val prodVoidMovs = node.db.stockMovementDao().getMovementsForProduct("prod_1").first()
                .filter { it.referenceId == sale.id && it.type == StockMovementType.ADJUSTMENT_INCREASE.name }
            assertEquals(listOf(expectedProdVoidMovId), prodVoidMovs.map { it.id })

            val matVoidMovs = node.db.stockMovementDao().getMovementsForProduct("mat_1").first()
                .filter { it.referenceId == sale.id && it.type == StockMovementType.ADJUSTMENT_INCREASE.name }
            assertEquals(listOf(expectedMatVoidMovId), matVoidMovs.map { it.id })

            // Treasury reversed EXACTLY ONCE for every split payment account
            assertEquals(10_000.0, node.db.accountDao().getAccountById("acc_cash")!!.balance, 0.001)
            assertEquals(5_000.0, node.db.accountDao().getAccountById("acc_bank")!!.balance, 0.001)
            val voidTxs = node.db.accountDao().getTransactionsByReference(TransactionType.ADJUSTMENT.name, sale.id)
                .filter { it.category == "إلغاء مبيعات" }
            assertEquals(expectedVoidTxIds, voidTxs.map { it.id }.toSet())
            assertEquals(2, voidTxs.size)

            // Customer ledger VOID posted EXACTLY ONCE
            assertEquals(0.0, node.db.customerDao().getCustomerById("cust_1")!!.balance, 0.001)
            val voidCl = node.db.customerLedgerDao().getLedgerForCustomerSync("cust_1")
                .filter { it.refId == sale.id && it.type == CustomerLedgerType.VOID.name }
            assertEquals(listOf(expectedVoidClId), voidCl.map { it.id })

            val checker = IntegrityChecker(node.db)
            assertTrue("Expected zero discrepancies on ${node.name}: ${checker.checkAll()}", checker.checkAll().isEmpty())
            assertTrue("Expected zero duplicate void alerts on ${node.name}", checker.detectDuplicateVoidRecords().isEmpty())
        }
    }

    @Test
    fun voidPurchase_onTwoOfflineDevices_reversesStockTreasuryAndSupplierBalanceOnce() = runBlocking {
        val (devA, devB, admin) = setupTwoSyncedPeers()

        nowMs += 1_000L
        val poItemId = "pi_void_1"
        val purchase = devA.repo.createPurchase(
            purchase = PurchaseEntity(
                id = "po_void_dup_1",
                supplierId = "supp_1",
                supplierName = "مورد رئيسي",
                totalAmount = 500.0,
                discountAmount = 0.0,
                taxAmount = 0.0,
                finalAmount = 500.0,
                paidAmount = 300.0,
                remainingAmount = 200.0,
                paymentMethod = "نقدي",
                accountId = "acc_cash",
                createdAt = nowMs
            ),
            items = listOf(
                PurchaseItemEntity(
                    id = poItemId,
                    purchaseId = "po_void_dup_1",
                    productId = "prod_1",
                    productName = "سماعة بلوتوث",
                    unitBuyPrice = 100.0,
                    quantity = 5.0,
                    subtotal = 500.0
                )
            ),
            currentUser = admin
        )

        val poPaymentTx = devA.db.accountDao().getTransactionByReference(TransactionType.PURCHASE_PAYMENT.name, purchase.id)!!

        // Sync completed purchase to Device B
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()

        // Confirm pre-void state on Device B
        assertEquals(25.0, devB.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)
        assertEquals(9_700.0, devB.db.accountDao().getAccountById("acc_cash")!!.balance, 0.001)
        assertEquals(200.0, devB.db.supplierDao().getSupplierById("supp_1")!!.balance, 0.001)

        // Both devices void the SAME purchase OFFLINE
        nowMs += 1_000L
        devA.repo.voidPurchase(purchase.id, "إلغاء شراء من A", admin)
        nowMs += 1_000L
        devB.repo.voidPurchase(purchase.id, "إلغاء شراء من B", admin)

        // Sync both ways (B uploads first -> A syncs -> B syncs -> A syncs)
        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()

        val expectedMovId = "sm_void_po_${purchase.id}_$poItemId"
        val expectedTxId = "tx_void_po_${purchase.id}_${poPaymentTx.id}"
        val expectedSlId = "sl_void_po_${purchase.id}"

        for (node in listOf(devA, devB)) {
            assertEquals("VOIDED", node.db.purchaseDao().getPurchaseById(purchase.id)!!.status)

            // Stock reversed EXACTLY ONCE
            assertEquals(20.0, node.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)
            val poVoidMovs = node.db.stockMovementDao().getMovementsForProduct("prod_1").first()
                .filter { it.referenceId == purchase.id && it.type == StockMovementType.ADJUSTMENT_DECREASE.name }
            assertEquals(listOf(expectedMovId), poVoidMovs.map { it.id })

            // Treasury reversed EXACTLY ONCE
            assertEquals(10_000.0, node.db.accountDao().getAccountById("acc_cash")!!.balance, 0.001)
            val voidTxs = node.db.accountDao().getTransactionsByReference(TransactionType.ADJUSTMENT.name, purchase.id)
                .filter { it.category == "إلغاء مشتريات" }
            assertEquals(listOf(expectedTxId), voidTxs.map { it.id })

            // Supplier ledger VOID posted EXACTLY ONCE
            assertEquals(0.0, node.db.supplierDao().getSupplierById("supp_1")!!.balance, 0.001)
            val voidSl = node.db.supplierLedgerDao().getLedgerForSupplierSync("supp_1")
                .filter { it.refId == purchase.id && it.type == SupplierLedgerType.VOID.name }
            assertEquals(listOf(expectedSlId), voidSl.map { it.id })

            val checker = IntegrityChecker(node.db)
            assertTrue("Expected zero discrepancies on ${node.name}: ${checker.checkAll()}", checker.checkAll().isEmpty())
            assertTrue("Expected zero duplicate void alerts on ${node.name}", checker.detectDuplicateVoidRecords().isEmpty())
        }
    }

    @Test
    fun legacyDuplicateVoidRecords_areSurfacedToAdminWithoutDeletingAnything() = runBlocking {
        val node = createNode("dev_legacy_audit", "جهاز قديم")
        val db = node.db
        val admin = createAdminUser(db)

        db.categoryDao().insertCategory(CategoryEntity(id = "cat_1", name = "عام"))
        db.accountDao().insertAccount(AccountEntity(id = "acc_cash", name = "الخزينة", type = AccountType.CASH_DRAWER.name, balance = 1_000.0, isDefault = true))
        db.customerDao().insertCustomer(CustomerEntity(id = "cust_1", name = "عميل", balance = 0.0))
        db.supplierDao().insertSupplier(SupplierEntity(id = "supp_1", name = "مورد", balance = 0.0))
        db.productDao().insertProduct(ProductEntity(id = "prod_1", name = "صنف", categoryId = "cat_1", buyPrice = 10.0, sellPrice = 20.0, currentStock = 10.0))

        // Legacy voided sale with random-UUID duplicate movements, txs, and customer ledger VOID entries
        val saleId = "sale_legacy_1"
        db.saleDao().insertSale(SaleEntity(id = saleId, invoiceNumber = 101L, customerId = "cust_1", status = SaleStatus.VOIDED.name, finalAmount = 100.0))
        db.saleDao().insertSaleItems(listOf(SaleItemEntity(id = "si_leg_1", saleId = saleId, productId = "prod_1", productName = "صنف", quantity = 2.0, unitPrice = 50.0, buyCost = 10.0, subtotal = 100.0)))
        repeat(2) { idx ->
            db.stockMovementDao().insertMovement(
                StockMovementEntity(
                    id = "legacy_sm_sale_$idx",
                    productId = "prod_1",
                    productName = "صنف",
                    type = StockMovementType.ADJUSTMENT_INCREASE.name,
                    quantityChange = 2.0,
                    remainingStockAfter = 10.0,
                    referenceId = saleId,
                    referenceNumber = "VOID-INV-101"
                )
            )
            db.accountDao().insertTransaction(
                FinancialTransactionEntity(
                    id = "legacy_tx_sale_$idx",
                    accountId = "acc_cash",
                    type = TransactionType.ADJUSTMENT.name,
                    amount = -60.0,
                    referenceId = saleId,
                    referenceNumber = "VOID-INV-101",
                    category = "إلغاء مبيعات"
                )
            )
            db.customerLedgerDao().insertEntry(
                CustomerLedgerEntryEntity(
                    id = "legacy_cl_sale_$idx",
                    customerId = "cust_1",
                    date = nowMs + idx,
                    type = CustomerLedgerType.VOID.name,
                    refId = saleId,
                    refNumber = "VOID-INV-101",
                    credit = 40.0,
                    userId = admin.id
                )
            )
        }

        // Legacy voided purchase with random-UUID duplicate movements, txs, and supplier ledger VOID entries
        val poId = "po_legacy_1"
        db.purchaseDao().insertPurchase(PurchaseEntity(id = poId, invoiceNumber = 202L, supplierId = "supp_1", status = "VOIDED", finalAmount = 100.0))
        db.purchaseDao().insertPurchaseItems(listOf(PurchaseItemEntity(id = "pi_leg_1", purchaseId = poId, productId = "prod_1", productName = "صنف", quantity = 3.0, unitBuyPrice = 10.0, subtotal = 30.0)))
        repeat(2) { idx ->
            db.stockMovementDao().insertMovement(
                StockMovementEntity(
                    id = "legacy_sm_po_$idx",
                    productId = "prod_1",
                    productName = "صنف",
                    type = StockMovementType.ADJUSTMENT_DECREASE.name,
                    quantityChange = -3.0,
                    remainingStockAfter = 10.0,
                    referenceId = poId,
                    referenceNumber = "VOID-PO-202"
                )
            )
            db.accountDao().insertTransaction(
                FinancialTransactionEntity(
                    id = "legacy_tx_po_$idx",
                    accountId = "acc_cash",
                    type = TransactionType.ADJUSTMENT.name,
                    amount = 20.0,
                    referenceId = poId,
                    referenceNumber = "VOID-PO-202",
                    category = "إلغاء مشتريات"
                )
            )
            db.supplierLedgerDao().insertEntry(
                SupplierLedgerEntryEntity(
                    id = "legacy_sl_po_$idx",
                    supplierId = "supp_1",
                    date = nowMs + idx,
                    type = SupplierLedgerType.VOID.name,
                    refId = poId,
                    refNumber = "VOID-PO-202",
                    credit = 10.0,
                    userId = admin.id
                )
            )
        }

        // Legitimate 2-line invoice with the SAME product must NOT be flagged as duplicate
        val validSaleId = "sale_two_lines_ok"
        db.saleDao().insertSale(SaleEntity(id = validSaleId, invoiceNumber = 105L, status = SaleStatus.VOIDED.name, finalAmount = 80.0))
        db.saleDao().insertSaleItems(
            listOf(
                SaleItemEntity(id = "si_ok_1", saleId = validSaleId, productId = "prod_1", productName = "صنف", quantity = 1.0, unitPrice = 40.0, buyCost = 10.0, subtotal = 40.0),
                SaleItemEntity(id = "si_ok_2", saleId = validSaleId, productId = "prod_1", productName = "صنف", quantity = 1.0, unitPrice = 40.0, buyCost = 10.0, subtotal = 40.0)
            )
        )
        repeat(2) { idx ->
            db.stockMovementDao().insertMovement(
                StockMovementEntity(
                    id = "ok_sm_sale_$idx",
                    productId = "prod_1",
                    productName = "صنف",
                    type = StockMovementType.ADJUSTMENT_INCREASE.name,
                    quantityChange = 1.0,
                    remainingStockAfter = 10.0,
                    referenceId = validSaleId,
                    referenceNumber = "VOID-INV-105"
                )
            )
        }

        val checker = IntegrityChecker(db)
        val count = checker.recordDuplicateVoidConflicts(nowMs)
        assertEquals("Expected exactly 6 duplicate void alerts (3 sale + 3 purchase)", 6, count)

        val conflicts = db.syncDao().getUnresolvedConflicts()
        assertEquals(6, conflicts.size)
        assertTrue(conflicts.all { it.type == SyncConflictEntity.TYPE_DUPLICATE_VOID_RECORDS })
        assertTrue(conflicts.none { it.entityId == validSaleId })

        // Verify UI presentation marks them critical with correct navigation target
        val saleConflict = conflicts.first { it.entityId == saleId }
        val salePres = presentSyncConflict(saleConflict)
        assertTrue(salePres.isCritical)
        assertEquals(ConflictActionTarget.SALES, salePres.actionTarget)
        assertTrue(salePres.suggestionAr.contains("لم يتم حذف"))

        val poConflict = conflicts.first { it.entityId == poId }
        val poPres = presentSyncConflict(poConflict)
        assertTrue(poPres.isCritical)
        assertEquals(ConflictActionTarget.PURCHASES, poPres.actionTarget)

        // CRITICAL: Verify ZERO rows were deleted automatically
        assertEquals(2, db.stockMovementDao().getMovementsForProduct("prod_1").first().count { it.referenceId == saleId })
        assertEquals(2, db.stockMovementDao().getMovementsForProduct("prod_1").first().count { it.referenceId == poId })
        assertEquals(2, db.accountDao().getTransactionsByReference(TransactionType.ADJUSTMENT.name, saleId).size)
        assertEquals(2, db.accountDao().getTransactionsByReference(TransactionType.ADJUSTMENT.name, poId).size)
        assertEquals(2, db.customerLedgerDao().getLedgerForCustomerSync("cust_1").count { it.refId == saleId })
        assertEquals(2, db.supplierLedgerDao().getLedgerForSupplierSync("supp_1").count { it.refId == poId })
    }
}
