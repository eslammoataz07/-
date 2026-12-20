package com.example

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.ConnectToStoreResult
import com.example.cloud.InMemoryDriveSyncTransport
import com.example.cloud.SyncEngine
import com.example.cloud.SyncKeyStore
import com.example.cloud.SyncTableRegistry
import com.example.data.local.AppDatabase
import com.example.data.local.SyncTriggers
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.ui.CartItem
import com.example.ui.MainViewModel
import com.example.ui.PosSavedStateCodec
import com.example.util.BackupHelper
import com.example.util.EntityJsonCodec
import com.example.util.IntegrityChecker
import com.example.util.IntegrityEntityType
import com.example.util.UnitPolicy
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
@Config(sdk = [34])
class InventoryCountAndUnitPolicyTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repo: StoreRepository
    private lateinit var admin: UserEntity
    private lateinit var cashierNoInventoryPerm: UserEntity
    private lateinit var accCash: AccountEntity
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
            id = "admin_inv_test",
            username = "admin_inv",
            fullName = "مدير المخزون",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            isActive = true
        )
        cashierNoInventoryPerm = UserEntity(
            id = "cashier_inv_test",
            username = "cashier_inv",
            fullName = "كاشير بدون صلاحية جرد",
            role = UserRole.SALES.name,
            permissions = Permissions.POS_SELL,
            isActive = true
        )
        db.userDao().insertUser(admin)
        db.userDao().insertUser(cashierNoInventoryPerm)
        db.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1, allowNegativeStock = false))

        accCash = AccountEntity(
            id = "acc_cash_inv",
            name = "الخزينة الرئيسية",
            type = AccountType.CASH_DRAWER.name,
            balance = 10_000.0,
            isDefault = true
        )
        db.accountDao().insertAccount(accCash)
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                id = "ft_init_inv",
                accountId = accCash.id,
                type = TransactionType.INITIAL_BALANCE.name,
                amount = 10_000.0,
                category = "رصيد افتتاحي",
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

    private suspend fun seedProduct(
        id: String,
        name: String,
        unit: String = "قطعة",
        allowDecimalQty: Boolean = UnitPolicy.allowsDecimal(unit),
        initialStock: Double = 10.0,
        buyPrice: Double = 20.0,
        sellPrice: Double = 35.0,
        itemType: String = ItemType.PRODUCT.name,
        categoryId: String? = null
    ): ProductEntity {
        val product = ProductEntity(
            id = id,
            name = name,
            sku = "SKU-$id",
            unit = unit,
            allowDecimalQty = allowDecimalQty,
            currentStock = initialStock,
            buyPrice = buyPrice,
            sellPrice = sellPrice,
            itemType = itemType,
            categoryId = categoryId,
            isActive = true
        )
        db.productDao().insertProduct(product)
        if (itemType != ItemType.SERVICE.name && initialStock != 0.0) {
            db.stockMovementDao().insertMovement(
                StockMovementEntity(
                    id = "sm_init_$id",
                    productId = id,
                    productName = name,
                    type = StockMovementType.INITIAL_STOCK.name,
                    quantityChange = UnitPolicy.roundQty(initialStock),
                    remainingStockAfter = UnitPolicy.roundQty(initialStock),
                    notes = "رصيد افتتاحي للاختبار",
                    userId = admin.id,
                    date = 10L
                )
            )
        }
        return db.productDao().getProductById(id)!!
    }

    // 1. Relative delta preserves sales & purchases made between counting and approval
    @Test
    fun approveInventoryCount_preservesPostCountSalesAndPurchases_viaRelativeDelta() = runBlocking {
        val p1 = seedProduct("p_rel_1", "بن برازيلي", unit = "كجم", allowDecimalQty = true, initialStock = 10.0, buyPrice = 100.0)
        val countedAt = 1_000L

        // Concurrent/subsequent sale (-2.0) and purchase (+5.0) after item was counted
        repo.createSale(
            sale = SaleEntity(
                id = "sale_rel_1",
                totalAmount = 70.0,
                finalAmount = 70.0,
                paidAmount = 70.0,
                remainingAmount = 0.0,
                paymentMethod = "نقدي",
                accountId = accCash.id,
                createdAt = 2_000L
            ),
            items = listOf(
                SaleItemEntity(
                    id = "si_rel_1",
                    saleId = "sale_rel_1",
                    productId = p1.id,
                    productName = p1.name,
                    unitPrice = 35.0,
                    buyCost = 100.0,
                    quantity = 2.0,
                    subtotal = 70.0
                )
            ),
            currentUser = admin
        )
        repo.createPurchase(
            purchase = PurchaseEntity(
                id = "po_rel_1",
                totalAmount = 500.0,
                finalAmount = 500.0,
                paidAmount = 500.0,
                remainingAmount = 0.0,
                paymentMethod = "نقدي",
                accountId = accCash.id,
                createdAt = 3_000L
            ),
            items = listOf(
                PurchaseItemEntity(
                    id = "pi_rel_1",
                    purchaseId = "po_rel_1",
                    productId = p1.id,
                    productName = p1.name,
                    unitBuyPrice = 100.0,
                    quantity = 5.0,
                    subtotal = 500.0
                )
            ),
            currentUser = admin
        )

        assertEquals(13.0, db.productDao().getProductById(p1.id)!!.currentStock, 0.0001)

        // Counter observed 9.0 vs systemQtyAtCount=10.0 -> relative delta = -1.0
        val lines = listOf(
            InventoryCountLineInput(
                productId = p1.id,
                actualQty = 9.0,
                systemQtyAtCount = 10.0,
                countedAt = countedAt
            )
        )
        val changes = repo.getPostCountStockChanges(lines)
        assertTrue(changes.containsKey(p1.id))
        assertEquals(3.0, changes[p1.id]!!.netChangeAfterCount, 0.0001)
        assertEquals(13.0, changes[p1.id]!!.currentSystemStock, 0.0001)

        val count = repo.approveInventoryCount(lines = lines, currentUser = admin)

        // 13.0 + (-1.0) = 12.0 (the -2 sale and +5 purchase were NOT overwritten!)
        assertEquals(12.0, db.productDao().getProductById(p1.id)!!.currentStock, 0.0001)
        assertEquals(-1.0, count.totalVarianceQty, 0.0001)
        assertTrue(IntegrityChecker(db).checkAll().none { it.type == IntegrityEntityType.PRODUCT })
    }

    // 2. Uncounted products are NOT touched or recorded with 0 variance
    @Test
    fun approveInventoryCount_leavesUncountedProductsUntouched_andOnlyRecordsCountedItems() = runBlocking {
        val pA = seedProduct("p_a", "صنف أ", initialStock = 10.0)
        val pB = seedProduct("p_b", "صنف ب", initialStock = 20.0)
        val pC = seedProduct("p_c", "صنف ج", initialStock = 15.0)
        val now = System.currentTimeMillis()

        val count = repo.approveInventoryCount(
            lines = listOf(
                InventoryCountLineInput(pA.id, actualQty = 12.0, systemQtyAtCount = 10.0, countedAt = now),
                InventoryCountLineInput(pC.id, actualQty = 15.0, systemQtyAtCount = 15.0, countedAt = now)
            ),
            currentUser = admin
        )

        assertEquals(12.0, db.productDao().getProductById(pA.id)!!.currentStock, 0.0001)
        assertEquals(20.0, db.productDao().getProductById(pB.id)!!.currentStock, 0.0001)
        assertEquals(15.0, db.productDao().getProductById(pC.id)!!.currentStock, 0.0001)

        val recordedItems = db.inventoryCountDao().getItemsForCount(count.id).first()
        assertEquals(2, recordedItems.size)
        assertFalse(recordedItems.any { it.productId == pB.id })
        assertEquals(2.0, count.totalVarianceQty, 0.0001)
    }

    // 3. Local inventory count draft: save, resume, cleanup on approve, excluded from sync/backup, cleared on reset
    @Test
    fun inventoryDraft_saveResumeCleanup_andExcludedFromSyncBackupAndClear() = runBlocking {
        val p1 = seedProduct("p_d1", "سكر", unit = "كجم", initialStock = 50.0)
        val p2 = seedProduct("p_d2", "شاي", unit = "عبوة", initialStock = 30.0)

        val draftId = "draft_inv_1"
        val draft = InventoryCountDraftEntity(
            id = draftId,
            title = "جرد مسائي",
            notes = "رف رقم 2",
            createdAt = 500L,
            updatedAt = 600L
        )
        val draftItems = listOf(
            InventoryCountDraftItemEntity(
                draftId = draftId,
                productId = p1.id,
                actualQty = 48.25,
                systemQtyAtCount = 50.0,
                countedAt = 550L
            )
        )
        repo.saveInventoryCountDraft(draft, draftItems)

        val loadedDraft = repo.getActiveInventoryDraftSync()
        assertNotNull(loadedDraft)
        assertEquals("جرد مسائي", loadedDraft!!.title)
        val loadedItems = repo.getInventoryDraftItemsSync(draftId)
        assertEquals(1, loadedItems.size)
        assertEquals(48.25, loadedItems[0].actualQty, 0.0001)
        assertFalse(loadedItems.any { it.productId == p2.id })

        // Draft tables must NOT enter sync outbox or BackupHelper JSON
        val draftsTable = "inventory_count_drafts"
        val draftItemsTable = "inventory_count_draft_items"
        assertTrue(draftsTable in SyncTableRegistry.DOCUMENTED_LOCAL_ONLY_TABLES)
        assertTrue(draftItemsTable in SyncTableRegistry.DOCUMENTED_LOCAL_ONLY_TABLES)
        assertEquals(0, db.syncDao().countPendingOutboxForTable(draftsTable))
        assertEquals(0, db.syncDao().countPendingOutboxForTable(draftItemsTable))
        val backupJson = JSONObject(BackupHelper.createFullBackupJson(db))
        assertFalse(backupJson.has(draftsTable))
        assertFalse(backupJson.has(draftItemsTable))

        // Approving deletes the draft atomically
        repo.approveInventoryCount(
            lines = loadedItems.map {
                InventoryCountLineInput(it.productId, it.actualQty, it.systemQtyAtCount, it.countedAt)
            },
            title = loadedDraft.title,
            notes = loadedDraft.notes,
            currentUser = admin,
            draftIdToDelete = draftId
        )
        assertNull(repo.getActiveInventoryDraftSync())
        assertTrue(repo.getInventoryDraftItemsSync(draftId).isEmpty())

        // clearOperationalData must also purge any remaining drafts
        repo.saveInventoryCountDraft(draft.copy(id = "draft_inv_2"), draftItems.map { it.copy(draftId = "draft_inv_2") })
        assertNotNull(repo.getActiveInventoryDraftSync())
        repo.clearOperationalData(admin)
        assertNull(repo.getActiveInventoryDraftSync())
        assertTrue(repo.getInventoryDraftItemsSync("draft_inv_2").isEmpty())
    }

    // 4. Idempotent countId and ViewModel Mutex against concurrent double-tap
    @Test
    fun approveInventoryCount_isIdempotent_andViewModelMutexPreventsConcurrentApproval() = runBlocking {
        val p1 = seedProduct("p_idemp", "زيت", unit = "لتر", initialStock = 10.0)
        val countId = "count_fixed_${UUID.randomUUID()}"
        val lines = listOf(InventoryCountLineInput(p1.id, actualQty = 13.0, systemQtyAtCount = 10.0, countedAt = 1_000L))

        val first = repo.approveInventoryCount(lines = lines, currentUser = admin, countId = countId)
        val second = repo.approveInventoryCount(lines = lines, currentUser = admin, countId = countId)
        assertEquals(first.id, second.id)
        assertEquals(13.0, db.productDao().getProductById(p1.id)!!.currentStock, 0.0001)
        assertEquals(1, db.stockMovementDao().getMovementsForProduct(p1.id).first().count { it.type == StockMovementType.INVENTORY_SURPLUS.name })

        // Test MainViewModel Mutex concurrency protection
        val app = ApplicationProvider.getApplicationContext<MatgariApp>()
        app.database.userDao().insertUser(admin)
        val vmProdId = "p_vm_mutex_${UUID.randomUUID()}"
        val vmProd = ProductEntity(
            id = vmProdId,
            name = "مكرونة",
            sku = "SKU-VM-$vmProdId",
            unit = "كجم",
            allowDecimalQty = true,
            currentStock = 20.0,
            buyPrice = 15.0,
            sellPrice = 25.0,
            isActive = true
        )
        app.database.productDao().insertProduct(vmProd)
        app.database.stockMovementDao().insertMovement(
            StockMovementEntity(
                id = "sm_vm_$vmProdId",
                productId = vmProdId,
                productName = vmProd.name,
                type = StockMovementType.INITIAL_STOCK.name,
                quantityChange = 20.0,
                remainingStockAfter = 20.0,
                userId = admin.id,
                date = 10L
            )
        )

        val vm = MainViewModel(app)
        vm.authManager.setCurrentUserForTesting(admin)

        var successCount = 0
        val vmLines = listOf(InventoryCountLineInput(vmProdId, actualQty = 24.5, systemQtyAtCount = 20.0, countedAt = System.currentTimeMillis()))
        vm.approveInventoryCountLines(lines = vmLines, countId = "vm_c1_${UUID.randomUUID()}") { successCount++ }
        assertTrue("isApprovingInventoryCount must immediately lock", vm.isApprovingInventoryCount.value)
        vm.approveInventoryCountLines(lines = vmLines, countId = "vm_c2_${UUID.randomUUID()}") { successCount++ }

        val deadline = System.currentTimeMillis() + 5000L
        while ((vm.isApprovingInventoryCount.value || successCount == 0) && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            delay(20)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertFalse(vm.isApprovingInventoryCount.value)
        assertEquals(1, successCount)
        assertEquals(24.5, app.database.productDao().getProductById(vmProdId)!!.currentStock, 0.0001)
    }

    // 5. UnitPolicy: decimal units, Arabic numerals, manual override on integer unit
    @Test
    fun unitPolicy_recognizesUnitsArabicNumeralsAndManualOverride() {
        val expectedDecimal = listOf("كجم", "كيلو", "كيلوجرام", "kg", "جم", "جرام", "g", "لتر", "مل", "ml", "متر", "سم", "رول", "طن")
        expectedDecimal.forEach { u ->
            assertTrue("Unit '$u' must allow decimals", UnitPolicy.allowsDecimal(u))
        }
        listOf("قطعة", "ورقة", "عبوة").forEach { u ->
            assertFalse("Unit '$u' must default to integer", UnitPolicy.allowsDecimal(u))
        }

        // Arabic digits and separators
        assertEquals(2.5, UnitPolicy.parseQtyOrNull("٢٫٥", allowDecimals = true)!!, 0.0001)
        assertEquals(1.25, UnitPolicy.parseQtyOrNull("١،٢٥", allowDecimals = true)!!, 0.0001)
        assertEquals(0.125, UnitPolicy.parseQtyOrNull("٠.١٢٥", allowDecimals = true)!!, 0.0001)
        assertEquals(3.0, UnitPolicy.parseQtyOrNull("٣", allowDecimals = false)!!, 0.0001)
        assertNull("Decimal input on integer unit must be rejected", UnitPolicy.parseQtyOrNull("2.5", allowDecimals = false))

        // Manual override on "قطعة" survives JSON backup codec and POS saved-state codec
        val manualPiece = ProductEntity(
            id = "p_manual_dec",
            name = "طقم قابل للتجزئة",
            unit = "قطعة",
            allowDecimalQty = true
        )
        val decoded = EntityJsonCodec.decodeProduct(EntityJsonCodec.encodeProduct(manualPiece))
        assertTrue(decoded.allowDecimalQty)

        val cartJson = PosSavedStateCodec.encodeCart(listOf(CartItem(product = manualPiece, quantity = 1.5, unitPrice = 100.0)))
        val decodedCart = PosSavedStateCodec.decodeCart(cartJson)
        assertEquals(1, decodedCart.size)
        assertTrue(decodedCart[0].product.allowDecimalQty)
        assertEquals(1.5, decodedCart[0].quantity, 0.0001)
    }

    // 6. !allowNegativeStock atomic rejection before any DB mutation
    @Test
    fun approveInventoryCount_rejectsAtomicallyWhenNegativeStockDisabled() = runBlocking {
        db.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1, allowNegativeStock = false))
        val pSafe = seedProduct("p_neg_safe", "أرز", unit = "كجم", initialStock = 10.0)
        val pShort = seedProduct("p_neg_short", "دقيق", unit = "كجم", initialStock = 4.0)

        // Post-count sale takes 2.0 -> currentStock = 2.0
        repo.createSale(
            sale = SaleEntity(
                id = "sale_neg_1",
                totalAmount = 70.0,
                finalAmount = 70.0,
                paidAmount = 70.0,
                paymentMethod = "نقدي",
                accountId = accCash.id,
                createdAt = 5_000L
            ),
            items = listOf(
                SaleItemEntity(
                    id = "si_neg_1",
                    saleId = "sale_neg_1",
                    productId = pShort.id,
                    productName = pShort.name,
                    unitPrice = 35.0,
                    buyCost = 20.0,
                    quantity = 2.0,
                    subtotal = 70.0
                )
            ),
            currentUser = admin
        )
        assertEquals(2.0, db.productDao().getProductById(pShort.id)!!.currentStock, 0.0001)

        // Lines include safe surplus (+3 on pSafe) AND deficit (-3 on pShort -> 2 - 3 = -1 < 0)
        val lines = listOf(
            InventoryCountLineInput(pSafe.id, actualQty = 13.0, systemQtyAtCount = 10.0, countedAt = 1_000L),
            InventoryCountLineInput(pShort.id, actualQty = 1.0, systemQtyAtCount = 4.0, countedAt = 1_000L)
        )

        val err = try {
            repo.approveInventoryCount(lines = lines, currentUser = admin)
            null
        } catch (e: IllegalStateException) {
            e
        }
        assertNotNull("Expected IllegalStateException when resulting stock becomes negative", err)
        assertTrue(err!!.message!!.contains(pShort.name))

        // Atomicity: NEITHER product changed and no count was inserted!
        assertEquals(10.0, db.productDao().getProductById(pSafe.id)!!.currentStock, 0.0001)
        assertEquals(2.0, db.productDao().getProductById(pShort.id)!!.currentStock, 0.0001)
        assertTrue(db.inventoryCountDao().getAllCounts().first().isEmpty())

        // Enabling allowNegativeStock allows the adjustment through cleanly
        db.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1, allowNegativeStock = true))
        repo.approveInventoryCount(lines = lines, currentUser = admin)
        assertEquals(13.0, db.productDao().getProductById(pSafe.id)!!.currentStock, 0.0001)
        assertEquals(-1.0, db.productDao().getProductById(pShort.id)!!.currentStock, 0.0001)
    }

    // 7. QTY_SCALE = 3 precision across sales, returns, orders, and inventory count + IntegrityChecker 0 discrepancies
    @Test
    fun fractionalPrecisionThreeDecimals_acrossSalesReturnsOrdersAndCounts() = runBlocking {
        val coffee = seedProduct("p_frac_3", "حبوب قهوة", unit = "كجم", allowDecimalQty = true, initialStock = 2.5, buyPrice = 200.0, sellPrice = 320.0)

        // Sale: -1.125 -> 1.375
        repo.createSale(
            sale = SaleEntity(
                id = "sale_frac_1",
                totalAmount = 360.0,
                finalAmount = 360.0,
                paidAmount = 360.0,
                paymentMethod = "نقدي",
                accountId = accCash.id,
                createdAt = 1_000L
            ),
            items = listOf(
                SaleItemEntity(
                    id = "si_frac_1",
                    saleId = "sale_frac_1",
                    productId = coffee.id,
                    productName = coffee.name,
                    unitPrice = 320.0,
                    buyCost = 200.0,
                    quantity = 1.125,
                    subtotal = 360.0
                )
            ),
            currentUser = admin
        )
        assertEquals(1.375, db.productDao().getProductById(coffee.id)!!.currentStock, 0.00001)

        // Return: +0.375 -> 1.750
        repo.createSaleReturn(
            saleId = "sale_frac_1",
            itemsToReturn = listOf(
                ReturnItemEntity(
                    saleItemId = "si_frac_1",
                    returnId = "ret_frac_1",
                    productId = coffee.id,
                    productName = coffee.name,
                    quantity = 0.375,
                    unitPrice = 320.0,
                    subtotal = 120.0
                )
            ),
            reason = "اختبار ثلاث علامات عشرية",
            refundAccountId = accCash.id,
            currentUser = admin
        )
        assertEquals(1.75, db.productDao().getProductById(coffee.id)!!.currentStock, 0.00001)

        // Order creation & delivery: -0.25 -> 1.500
        val order = OrderEntity(
            id = "ord_frac_1",
            customerName = "عميل قهوة",
            itemsTotal = 80.0,
            finalAmount = 80.0,
            paymentMethod = "عند الاستلام",
            paymentStatus = "PAID",
            createdAt = 2_000L
        )
        repo.createOrder(
            order = order,
            items = listOf(
                OrderItemEntity(
                    id = "oi_frac_1",
                    orderId = order.id,
                    productId = coffee.id,
                    productName = coffee.name,
                    unitPrice = 320.0,
                    buyCost = 200.0,
                    quantity = 0.25,
                    subtotal = 80.0
                )
            ),
            currentUser = admin
        )
        repo.updateOrderStatus(order.id, OrderStatus.DELIVERED, admin)
        assertEquals(1.5, db.productDao().getProductById(coffee.id)!!.currentStock, 0.00001)

        // Inventory count: 1.500 -> 1.625 (+0.125)
        repo.approveInventoryCount(
            lines = listOf(InventoryCountLineInput(coffee.id, actualQty = 1.625, systemQtyAtCount = 1.5, countedAt = 3_000L)),
            currentUser = admin
        )
        assertEquals(1.625, db.productDao().getProductById(coffee.id)!!.currentStock, 0.00001)
        assertTrue(IntegrityChecker(db).checkAll().isEmpty())
    }

    // 8. Multi-device sync converges inventory count delta + concurrent sale cleanly
    @Test
    fun multiDeviceSync_inventoryCountDeltaAndConcurrentSale_convergeCleanly() = runBlocking {
        var nowMs = 1_760_000_000_000L
        val transport = InMemoryDriveSyncTransport(nowProvider = { nowMs })
        val app = ApplicationProvider.getApplicationContext<MatgariApp>()

        fun makeNode(id: String, name: String): Pair<AppDatabase, Pair<StoreRepository, SyncEngine>> {
            val ndb = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
                .allowMainThreadQueries()
                .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
                .build()
            extraDbs.add(ndb)
            val ks = SyncKeyStore(app, "ks_inv_${id}_${UUID.randomUUID()}")
            var idx = 0
            var reg = 0L
            val nrepo = StoreRepository(ndb, deviceIndexProvider = { idx })
            val eng = SyncEngine(
                db = ndb,
                transport = transport,
                keyStore = ks,
                deviceIdProvider = { id },
                deviceNameProvider = { name },
                deviceIndexProvider = { idx },
                onDeviceIndexAssigned = { idx = it },
                registeredAtProvider = { reg },
                onRegisteredAtAssigned = { reg = it },
                clock = { nowMs },
                retryBaseDelayMs = 1L
            )
            runBlocking { ndb.syncDao().setDeviceId(id) }
            return ndb to (nrepo to eng)
        }

        val (dbA, pairA) = makeNode("devA_inv", "جهاز A")
        val (repoA, engA) = pairA
        val (dbB, pairB) = makeNode("devB_inv", "جهاز B")
        val (repoB, engB) = pairB

        dbA.userDao().insertUser(admin)
        dbA.accountDao().insertAccount(accCash)
        dbA.accountDao().insertTransaction(
            FinancialTransactionEntity(id = "ft_sync_0", accountId = accCash.id, type = TransactionType.INITIAL_BALANCE.name, amount = 10_000.0, userId = admin.id, date = 1L)
        )
        val prod = ProductEntity(id = "p_sync_inv", name = "قماش", unit = "متر", allowDecimalQty = true, currentStock = 10.0, buyPrice = 40.0, sellPrice = 70.0, isActive = true)
        dbA.productDao().insertProduct(prod)
        dbA.stockMovementDao().insertMovement(
            StockMovementEntity(id = "sm_sync_0", productId = prod.id, productName = prod.name, type = StockMovementType.INITIAL_STOCK.name, quantityChange = 10.0, remainingStockAfter = 10.0, userId = admin.id, date = 10L)
        )

        val tok = "tok_inv"
        val pass = "Pass#InvSync2026"
        val storeId = "store_inv_sync"
        engA.createNewStore(tok, storeId, "متجر الجرد", pass, admin).getOrThrow()
        nowMs += 100
        val joinRes = engB.connectToExistingStore(tok, pass).getOrThrow()
        assertTrue(joinRes is ConnectToStoreResult.Connected)
        assertEquals(10.0, dbB.productDao().getProductById(prod.id)!!.currentStock, 0.0001)
        assertTrue(dbB.productDao().getProductById(prod.id)!!.allowDecimalQty)

        // Device A sells 2.0 offline; Device B counts 10.0 -> 9.0 (delta = -1.0)
        nowMs += 100
        repoA.createSale(
            sale = SaleEntity(id = "sale_sync_a", totalAmount = 140.0, finalAmount = 140.0, paidAmount = 140.0, paymentMethod = "نقدي", accountId = accCash.id, createdAt = nowMs),
            items = listOf(SaleItemEntity(id = "si_sync_a", saleId = "sale_sync_a", productId = prod.id, productName = prod.name, unitPrice = 70.0, buyCost = 40.0, quantity = 2.0, subtotal = 140.0)),
            currentUser = admin
        )

        nowMs += 100
        repoB.approveInventoryCount(
            lines = listOf(InventoryCountLineInput(prod.id, actualQty = 9.0, systemQtyAtCount = 10.0, countedAt = nowMs - 50)),
            currentUser = admin
        )

        nowMs += 100
        engA.syncNow(tok)
        engB.syncNow(tok)
        engA.syncNow(tok)

        // Base 10.0 - Sale 2.0 - CountDeficit 1.0 = 7.0 on BOTH devices!
        assertEquals(7.0, dbA.productDao().getProductById(prod.id)!!.currentStock, 0.0001)
        assertEquals(7.0, dbB.productDao().getProductById(prod.id)!!.currentStock, 0.0001)
        assertTrue(IntegrityChecker(dbA).checkAll().isEmpty())
        assertTrue(IntegrityChecker(dbB).checkAll().isEmpty())
    }

    // 9. Permission enforcement + audit log variance details
    @Test
    fun approveInventoryCount_enforcesPermission_andLogsAuditVarianceSummary() = runBlocking {
        val p1 = seedProduct("p_perm_1", "صنف رقابي", initialStock = 10.0, buyPrice = 50.0)
        val lines = listOf(InventoryCountLineInput(p1.id, actualQty = 12.0, systemQtyAtCount = 10.0, countedAt = 1_000L))

        val denied = try {
            repo.approveInventoryCount(lines = lines, currentUser = cashierNoInventoryPerm)
            false
        } catch (_: SecurityException) {
            true
        }
        assertTrue("Expected SecurityException when user lacks INVENTORY_ADJUST", denied)
        assertEquals(10.0, db.productDao().getProductById(p1.id)!!.currentStock, 0.0001)

        repo.approveInventoryCount(lines = lines, title = "جرد شهري", currentUser = admin)
        val logs = db.auditLogDao().getAllAuditLogsList().first()
        val approveLog = logs.firstOrNull { it.action == "اعتماد جرد مخزون" }
        assertNotNull(approveLog)
        assertTrue(approveLog!!.details.contains("جرد شهري"))
        assertTrue(approveLog.details.contains("+2"))
        assertTrue(approveLog.details.contains("100"))
    }

    // 10. Migration 23 -> 24 backfills allowDecimalQty, leaves currentStock untouched, creates draft tables & v7 triggers
    @Test
    fun migration23To24_backfillsAllowDecimalQty_preservesStock_andCreatesDraftTables() = runBlocking {
        val dbName = "test_mig23_24_${System.nanoTime()}.db"
        val dbFile: File = context.getDatabasePath(dbName)
        if (dbFile.exists()) dbFile.delete()

        val initDb = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()
        initDb.productDao().insertProduct(ProductEntity(id = "p_kg", name = "بن", sku = "S1", unit = "كجم", allowDecimalQty = false, currentStock = 5.25))
        initDb.productDao().insertProduct(ProductEntity(id = "p_kilo", name = "سكر", sku = "S2", unit = "كيلو", allowDecimalQty = false, currentStock = 10.0))
        initDb.productDao().insertProduct(ProductEntity(id = "p_gm", name = "زعفران", sku = "S3", unit = "جم", allowDecimalQty = false, currentStock = 50.5, itemType = ItemType.MATERIAL.name))
        initDb.productDao().insertProduct(ProductEntity(id = "p_kg_en", name = "Tea", sku = "S4", unit = "kg", allowDecimalQty = false, currentStock = 2.0))
        initDb.productDao().insertProduct(ProductEntity(id = "p_piece", name = "كوب", sku = "S5", unit = "قطعة", allowDecimalQty = false, currentStock = 12.345))
        initDb.openHelper.writableDatabase.use { sq ->
            // Downgrade cleanly to v23 schema (compatible with SQLite < 3.35 on API 34)
            sq.execSQL("DROP TABLE IF EXISTS `inventory_count_draft_items`")
            sq.execSQL("DROP TABLE IF EXISTS `inventory_count_drafts`")
            sq.execSQL(
                """
                CREATE TABLE `products_v23` (
                    `id` TEXT NOT NULL, `name` TEXT NOT NULL, `sku` TEXT NOT NULL, `barcode` TEXT NOT NULL,
                    `description` TEXT NOT NULL, `categoryId` TEXT, `brand` TEXT NOT NULL,
                    `buyPrice` REAL NOT NULL, `sellPrice` REAL NOT NULL, `wholesalePrice` REAL NOT NULL,
                    `specialPrice` REAL NOT NULL, `minAllowedPrice` REAL NOT NULL, `minStock` REAL NOT NULL,
                    `maxStock` REAL NOT NULL, `currentStock` REAL NOT NULL, `unit` TEXT NOT NULL,
                    `supplierId` TEXT, `isActive` INTEGER NOT NULL, `hasExpiry` INTEGER NOT NULL,
                    `expiryDate` INTEGER, `batchNumber` TEXT NOT NULL, `imageUri` TEXT,
                    `itemType` TEXT NOT NULL, `recipeNotes` TEXT NOT NULL,
                    `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `deviceId` TEXT,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent()
            )
            sq.execSQL(
                "INSERT INTO `products_v23` SELECT id, name, sku, barcode, description, categoryId, brand, buyPrice, sellPrice, wholesalePrice, specialPrice, minAllowedPrice, minStock, maxStock, currentStock, unit, supplierId, isActive, hasExpiry, expiryDate, batchNumber, imageUri, itemType, recipeNotes, createdAt, updatedAt, deviceId FROM `products`"
            )
            sq.execSQL("DROP TABLE `products`")
            sq.execSQL("ALTER TABLE `products_v23` RENAME TO `products`")
            sq.execSQL("CREATE INDEX IF NOT EXISTS `index_products_barcode` ON `products` (`barcode`)")
            sq.execSQL("CREATE INDEX IF NOT EXISTS `index_products_categoryId` ON `products` (`categoryId`)")
            sq.execSQL("CREATE INDEX IF NOT EXISTS `index_products_sku` ON `products` (`sku`)")
            sq.execSQL("CREATE INDEX IF NOT EXISTS `index_products_itemType_isActive` ON `products` (`itemType`, `isActive`)")
            sq.execSQL("DROP TABLE IF EXISTS `media_local_state`")
            sq.execSQL("DROP TABLE IF EXISTS `media_assets`")
            sq.execSQL("CREATE TABLE IF NOT EXISTS `store_settings_v23` (`id` INTEGER NOT NULL, `storeName` TEXT NOT NULL, `phone` TEXT NOT NULL, `whatsapp` TEXT NOT NULL, `email` TEXT NOT NULL, `address` TEXT NOT NULL, `taxNumber` TEXT NOT NULL, `commercialRegistration` TEXT NOT NULL, `currencySymbol` TEXT NOT NULL, `currencyCode` TEXT NOT NULL, `invoicePrefix` TEXT NOT NULL, `invoiceFooterNotes` TEXT NOT NULL, `showLogo` INTEGER NOT NULL, `showTax` INTEGER NOT NULL, `defaultTaxPercent` REAL NOT NULL, `allowNegativeStock` INTEGER NOT NULL, `allowSellingReservedStock` INTEGER NOT NULL, `requirePinOnLaunch` INTEGER NOT NULL, `defaultCountryCode` TEXT NOT NULL, `activeUserId` TEXT, `sampleDataLoaded` INTEGER NOT NULL, `inactivityLockMinutes` INTEGER NOT NULL, `fontSizeScale` TEXT NOT NULL, `appThemeMode` TEXT NOT NULL, `invoicePaperSize` TEXT NOT NULL, `invoiceTitle` TEXT NOT NULL, `invoiceHeaderNotes` TEXT NOT NULL, `invoiceTerms` TEXT NOT NULL, `showInvoiceTerms` INTEGER NOT NULL, `invoiceLogoBase64` TEXT NOT NULL, `logoThreshold` INTEGER NOT NULL, `invoiceQrMode` TEXT NOT NULL, `invoiceQrValue` TEXT NOT NULL, `invoiceQrCaption` TEXT NOT NULL, `invoiceAccentColor` TEXT NOT NULL, `showCashierName` INTEGER NOT NULL, `showPartyDetails` INTEGER NOT NULL, `showItemCodes` INTEGER NOT NULL, `showInvoiceBarcode` INTEGER NOT NULL, `showReprintLabel` INTEGER NOT NULL, `printFontScale` TEXT NOT NULL, `showStoreAddress` INTEGER NOT NULL, `showStorePhone` INTEGER NOT NULL, `showTaxNumber` INTEGER NOT NULL, `showCommercialReg` INTEGER NOT NULL, `shippingCompaniesJson` TEXT NOT NULL, `waybillPaperSize` TEXT NOT NULL, `waybillShowLogo` INTEGER NOT NULL, `waybillFooterNote` TEXT NOT NULL, `whatsappShippingTemplate` TEXT NOT NULL, `whatsappPaymentReminderTemplate` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, `deviceId` TEXT, PRIMARY KEY(`id`))")
            sq.execSQL("INSERT INTO `store_settings_v23` SELECT `id`, `storeName`, `phone`, `whatsapp`, `email`, `address`, `taxNumber`, `commercialRegistration`, `currencySymbol`, `currencyCode`, `invoicePrefix`, `invoiceFooterNotes`, `showLogo`, `showTax`, `defaultTaxPercent`, `allowNegativeStock`, `allowSellingReservedStock`, `requirePinOnLaunch`, `defaultCountryCode`, `activeUserId`, `sampleDataLoaded`, `inactivityLockMinutes`, `fontSizeScale`, `appThemeMode`, `invoicePaperSize`, `invoiceTitle`, `invoiceHeaderNotes`, `invoiceTerms`, `showInvoiceTerms`, `invoiceLogoBase64`, `logoThreshold`, `invoiceQrMode`, `invoiceQrValue`, `invoiceQrCaption`, `invoiceAccentColor`, `showCashierName`, `showPartyDetails`, `showItemCodes`, `showInvoiceBarcode`, `showReprintLabel`, `printFontScale`, `showStoreAddress`, `showStorePhone`, `showTaxNumber`, `showCommercialReg`, `shippingCompaniesJson`, `waybillPaperSize`, `waybillShowLogo`, `waybillFooterNote`, `whatsappShippingTemplate`, `whatsappPaymentReminderTemplate`, `updatedAt`, `deviceId` FROM `store_settings`")
            sq.execSQL("DROP TABLE `store_settings`")
            sq.execSQL("ALTER TABLE `store_settings_v23` RENAME TO `store_settings`")
            sq.execSQL("PRAGMA user_version = 23")
        }
        initDb.close()

        val upgradedDb = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(AppDatabase.MIGRATION_23_24, AppDatabase.MIGRATION_24_25)
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .allowMainThreadQueries()
            .build()
        try {
            assertTrue(upgradedDb.productDao().getProductById("p_kg")!!.allowDecimalQty)
            assertTrue(upgradedDb.productDao().getProductById("p_kilo")!!.allowDecimalQty)
            assertTrue(upgradedDb.productDao().getProductById("p_gm")!!.allowDecimalQty)
            assertTrue(upgradedDb.productDao().getProductById("p_kg_en")!!.allowDecimalQty)
            val piece = upgradedDb.productDao().getProductById("p_piece")!!
            assertFalse(piece.allowDecimalQty)
            assertEquals("Existing currentStock must never be altered by migration", 12.345, piece.currentStock, 0.00001)
            assertEquals(SyncTriggers.TRIGGERS_VERSION, upgradedDb.syncDao().getStateValue(SyncStateEntity.KEY_TRIGGERS_VERSION))

            // Verify newly created draft tables work cleanly
            val d = InventoryCountDraftEntity(id = "d_mig", title = "مسودة ترقية")
            upgradedDb.inventoryCountDao().upsertDraft(d)
            upgradedDb.inventoryCountDao().upsertDraftItems(
                listOf(InventoryCountDraftItemEntity(draftId = d.id, productId = "p_kg", actualQty = 5.5, systemQtyAtCount = 5.25, countedAt = 100L))
            )
            assertEquals("مسودة ترقية", upgradedDb.inventoryCountDao().getActiveDraftSync()!!.title)
            assertEquals(1, upgradedDb.inventoryCountDao().getDraftItemsSync(d.id).size)
        } finally {
            upgradedDb.close()
            dbFile.delete()
        }
    }
}
