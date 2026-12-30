package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.*
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.data.repository.StoreRepository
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
class MissingRecordMergeTest {

    private val token = "tok-merge-test"
    private val storeId = "store_merge_test_1"
    private val syncPassword = "MergeTestPassword!2026"

    private lateinit var appContext: Context
    private lateinit var transport: InMemoryDriveSyncTransport
    private val openedDbs = mutableListOf<AppDatabase>()
    private var nowMs = 1_760_500_000_000L

    private class DeviceNode(
        val deviceId: String,
        val deviceName: String,
        val db: AppDatabase,
        val repo: StoreRepository,
        val keyStore: SyncKeyStore,
        val engine: SyncEngine,
        var index: Int = 0,
        var registeredAt: Long = 0L,
        var activeUserId: String? = null
    )

    @Before
    fun setUp() {
        appContext = ApplicationProvider.getApplicationContext()
        transport = InMemoryDriveSyncTransport(nowProvider = { nowMs })
        nowMs = 1_760_500_000_000L
    }

    @After
    fun tearDown() {
        openedDbs.forEach { runCatching { it.close() } }
        openedDbs.clear()
    }

    private fun createNode(deviceId: String, deviceName: String): DeviceNode {
        val db = Room.inMemoryDatabaseBuilder(appContext, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        openedDbs.add(db)
        val ksPrefsName = "ks_merge_${deviceId}_${UUID.randomUUID()}"
        appContext.getSharedPreferences(ksPrefsName, Context.MODE_PRIVATE).edit().clear().commit()
        val keyStore = SyncKeyStore(appContext, ksPrefsName)
        var currentIndex = 0
        var currentRegAt = 0L
        var nodeRef: DeviceNode? = null
        val repo = StoreRepository(db = db, deviceIndexProvider = { currentIndex })
        val engine = SyncEngine(
            db = db,
            transport = transport,
            keyStore = keyStore,
            deviceIdProvider = { deviceId },
            deviceNameProvider = { deviceName },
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
            currentUserIdProvider = { nodeRef?.activeUserId },
            clock = { nowMs }
        )
        val node = DeviceNode(deviceId, deviceName, db, repo, keyStore, engine)
        nodeRef = node
        return node
    }

    private suspend fun seedBaseStore(node: DeviceNode): UserEntity {
        node.db.syncDao().putState(SyncStateEntity(SyncStateEntity.KEY_DEVICE_ID, node.deviceId))
        val salt = SecurityUtils.generateSalt()
        val admin = UserEntity(
            id = "u_admin",
            username = "admin",
            fullName = "المدير",
            role = UserRole.ADMIN.name,
            pinHash = SecurityUtils.hashPin("1234", salt),
            pinSalt = salt,
            isActive = true
        )
        node.db.userDao().insertUser(admin)
        node.db.storeSettingsDao().upsertSettings(StoreSettingsEntity(id = 1, storeName = "متجري"))
        node.db.accountDao().insertAccount(
            AccountEntity(id = "acc_cash", name = "الخزينة", type = "CASH", isDefault = true, balance = 0.0)
        )
        node.db.productDao().insertProduct(
            ProductEntity(id = "p_1", name = "صنف ١", sellPrice = 100.0, buyPrice = 50.0, currentStock = 20.0)
        )
        node.db.stockMovementDao().insertMovement(
            StockMovementEntity(
                id = "sm_open_p1",
                productId = "p_1",
                productName = "صنف ١",
                type = StockMovementType.INITIAL_STOCK.name,
                quantityChange = 20.0,
                remainingStockAfter = 20.0,
                referenceId = "open_p1",
                referenceNumber = "OPEN-1",
                date = nowMs - 10_000L
            )
        )
        node.db.customerDao().insertCustomer(
            CustomerEntity(id = "c_1", name = "عميل مشترك", phone = "01000000001", updatedAt = nowMs - 10_000L)
        )
        node.activeUserId = admin.id
        return admin
    }

    private suspend fun linkPair(): Pair<DeviceNode, DeviceNode> {
        val a = createNode("dev_a", "جهاز A")
        val b = createNode("dev_b", "جهاز B")
        seedBaseStore(a)
        a.engine.createNewStore(
            accessToken = token,
            storeId = storeId,
            storeName = "متجري",
            syncPassword = syncPassword
        ).getOrThrow()
        val connected = b.engine.connectToExistingStore(
            accessToken = token,
            syncPassword = syncPassword,
            initialChoice = InitialSyncChoice.USE_CLOUD,
            createSafetyBackup = { "/tmp/backup_join_b.zip" }
        ).getOrThrow()
        assertTrue("B should connect: $connected", connected is ConnectToStoreResult.Connected)
        b.activeUserId = "u_admin"
        return a to b
    }

    private suspend fun insertLocalOnlyWithoutOutbox(db: AppDatabase, block: suspend () -> Unit) {
        db.syncDao().setApplyingRemote(true)
        try {
            block()
        } finally {
            db.syncDao().setApplyingRemote(false)
        }
    }

    @Test
    fun merge_sendsMissingInvoiceAndOrder_convergesWithNoDuplicates_andRepeatIsNoOp() = runBlocking {
        val (a, b) = linkPair()
        nowMs += 5_000L

        // A creates an online order (with item + shipment + deposit tx) whose outbox upload was lost
        val orderId = "ord_a_missing_on_b"
        val depTxId = "tx_ord_dep_$orderId"
        insertLocalOnlyWithoutOutbox(a.db) {
            a.db.orderDao().insertOrder(
                OrderEntity(
                    id = orderId,
                    orderNumber = 101L,
                    customerId = "c_1",
                    customerName = "عميل مشترك",
                    customerPhone = "01000000001",
                    status = OrderStatus.NEW.name,
                    paymentStatus = "PARTIAL",
                    paymentMethod = "CASH",
                    itemsTotal = 200.0,
                    finalAmount = 200.0,
                    depositAmount = 50.0,
                    depositAccountId = "acc_cash",
                    createdAt = nowMs,
                    updatedAt = nowMs
                )
            )
            a.db.orderDao().insertOrderItems(
                listOf(
                    OrderItemEntity(
                        id = "oi_a_1",
                        orderId = orderId,
                        productId = "p_1",
                        productName = "صنف ١",
                        quantity = 2.0,
                        unitPrice = 100.0,
                        subtotal = 200.0
                    )
                )
            )
            a.db.shipmentDao().insertShipment(
                ShipmentEntity(
                    id = "sh_a_1",
                    orderId = orderId,
                    shippingCompany = "شركة أ",
                    governorate = "القاهرة",
                    createdAt = nowMs,
                    updatedAt = nowMs
                )
            )
            a.db.accountDao().insertTransaction(
                FinancialTransactionEntity(
                    id = depTxId,
                    accountId = "acc_cash",
                    type = TransactionType.INCOME.name,
                    amount = 50.0,
                    referenceId = orderId,
                    referenceNumber = "ORD-101",
                    date = nowMs,
                    notes = "عربون طلب #101"
                )
            )
        }

        // B creates a sale invoice (with item + stock movement + financial tx) whose outbox upload was lost
        val saleId = "sale_b_missing_on_a"
        val saleTxId = "tx_sale_b_1"
        val saleSmId = "sm_sale_b_1"
        insertLocalOnlyWithoutOutbox(b.db) {
            b.db.saleDao().insertSale(
                SaleEntity(
                    id = saleId,
                    invoiceNumber = 501L,
                    customerId = "c_1",
                    customerName = "عميل مشترك",
                    totalAmount = 300.0,
                    finalAmount = 300.0,
                    paidAmount = 300.0,
                    remainingAmount = 0.0,
                    paymentMethod = "CASH",
                    status = SaleStatus.COMPLETED.name,
                    createdAt = nowMs + 1_000L
                )
            )
            b.db.saleDao().insertSaleItems(
                listOf(
                    SaleItemEntity(
                        id = "si_b_1",
                        saleId = saleId,
                        productId = "p_1",
                        productName = "صنف ١",
                        quantity = 3.0,
                        unitPrice = 100.0,
                        buyCost = 50.0,
                        subtotal = 300.0
                    )
                )
            )
            b.db.stockMovementDao().insertMovement(
                StockMovementEntity(
                    id = saleSmId,
                    productId = "p_1",
                    productName = "صنف ١",
                    type = StockMovementType.SALE.name,
                    quantityChange = -3.0,
                    remainingStockAfter = 17.0,
                    referenceId = saleId,
                    referenceNumber = "INV-501",
                    date = nowMs + 1_000L
                )
            )
            b.db.accountDao().insertTransaction(
                FinancialTransactionEntity(
                    id = saleTxId,
                    accountId = "acc_cash",
                    type = TransactionType.SALE_PAYMENT.name,
                    amount = 300.0,
                    referenceId = saleId,
                    referenceNumber = "INV-501",
                    date = nowMs + 1_000L
                )
            )
        }

        // Verify initially A is missing the sale and B is missing the order
        assertNull(a.db.saleDao().getSaleById(saleId))
        assertNull(b.db.orderDao().getOrderById(orderId))

        // Both publish their manifests via preview
        val preA1 = a.engine.previewMissingRecordMerge(token).getOrThrow()
        val preB1 = b.engine.previewMissingRecordMerge(token).getOrThrow()
        val preA2 = a.engine.previewMissingRecordMerge(token).getOrThrow()

        assertTrue("A should detect order missing on B", preA2.missingOnPeersByTable[SyncTableRegistry.TABLE_ORDERS]?.contains(orderId) == true)
        assertTrue("A should detect sale missing on A", preA2.missingOnLocalByTable[SyncTableRegistry.TABLE_SALES]?.contains(saleId) == true)
        assertTrue("B should detect sale missing on A", preB1.missingOnPeersByTable[SyncTableRegistry.TABLE_SALES]?.contains(saleId) == true)
        assertTrue("B should detect order missing on B", preB1.missingOnLocalByTable[SyncTableRegistry.TABLE_ORDERS]?.contains(orderId) == true)
        assertEquals(0, preA1.totalConflicts)

        // Execute merge on A (pushes complete order bundle via sync_outbox with same ID)
        var backupCallsA = 0
        val resA = a.engine.executeMissingRecordMerge(
            accessToken = token,
            createSafetyBackup = {
                backupCallsA++
                "/backups/a_pre_merge.zip"
            }
        ).getOrThrow()
        assertEquals(1, backupCallsA)
        assertTrue("A should enqueue order bundle rows", resA.enqueuedBundleRows >= 4)

        // Execute merge on B (pulls order bundle + pushes complete sale bundle via sync_outbox with same ID)
        var backupCallsB = 0
        val resB = b.engine.executeMissingRecordMerge(
            accessToken = token,
            createSafetyBackup = {
                backupCallsB++
                "/backups/b_pre_merge.zip"
            }
        ).getOrThrow()
        assertEquals(1, backupCallsB)
        assertTrue("B should enqueue sale bundle rows", resB.enqueuedBundleRows >= 3)

        // A pulls B's pushed sale bundle via syncNow (or merge again)
        val syncA = a.engine.syncNow(token).getOrThrow()
        assertTrue("A should pull B's sale bundle", syncA.pulledRecords >= 3)

        // Verify full convergence with EXACT SAME IDs and bundles
        val aOrder = a.db.orderDao().getOrderById(orderId)
        val bOrder = b.db.orderDao().getOrderById(orderId)
        assertNotNull(aOrder)
        assertNotNull(bOrder)
        assertEquals(aOrder!!.id, bOrder!!.id)
        assertEquals(200.0, bOrder.finalAmount, 0.001)
        assertEquals(50.0, bOrder.depositAmount, 0.001)
        assertEquals(1, b.db.orderDao().getItemsForOrderSync(orderId).size)
        assertNotNull(b.db.shipmentDao().getShipmentForOrder(orderId))

        val aSale = a.db.saleDao().getSaleById(saleId)
        val bSale = b.db.saleDao().getSaleById(saleId)
        assertNotNull(aSale)
        assertNotNull(bSale)
        assertEquals(aSale!!.id, bSale!!.id)
        assertEquals(300.0, aSale.finalAmount, 0.001)
        assertEquals(1, a.db.saleDao().getItemsForSaleSync(saleId).size)

        // Verify exact recomputed stock and balances with ZERO duplicate movements
        assertEquals(17.0, a.db.productDao().getProductById("p_1")!!.currentStock, 0.001)
        assertEquals(17.0, b.db.productDao().getProductById("p_1")!!.currentStock, 0.001)
        assertEquals(350.0, a.db.accountDao().getAccountById("acc_cash")!!.balance, 0.001)
        assertEquals(350.0, b.db.accountDao().getAccountById("acc_cash")!!.balance, 0.001)
        assertEquals(
            b.db.stockMovementDao().getMovementsForProduct("p_1").first().size,
            a.db.stockMovementDao().getMovementsForProduct("p_1").first().size
        )
        assertEquals(2, a.db.stockMovementDao().getMovementsForProduct("p_1").first().size)
        assertEquals(2, b.db.stockMovementDao().getMovementsForProduct("p_1").first().size)
        assertEquals(2, a.db.accountDao().getTransactionsForAccount("acc_cash").first().size)
        assertEquals(2, b.db.accountDao().getTransactionsForAccount("acc_cash").first().size)

        // Repeat merge on BOTH A and B -> must change NOTHING!
        val repeatA = a.engine.executeMissingRecordMerge(token, createSafetyBackup = { "/backups/noop_a.zip" }).getOrThrow()
        val repeatB = b.engine.executeMissingRecordMerge(token, createSafetyBackup = { "/backups/noop_b.zip" }).getOrThrow()
        assertEquals(0, repeatA.enqueuedBundleRows)
        assertEquals(0, repeatA.missingRecordsSent)
        assertEquals(0, repeatB.enqueuedBundleRows)
        assertEquals(0, repeatB.missingRecordsSent)
        assertEquals(17.0, a.db.productDao().getProductById("p_1")!!.currentStock, 0.001)
        assertEquals(17.0, b.db.productDao().getProductById("p_1")!!.currentStock, 0.001)
        assertEquals(350.0, a.db.accountDao().getAccountById("acc_cash")!!.balance, 0.001)
        assertEquals(350.0, b.db.accountDao().getAccountById("acc_cash")!!.balance, 0.001)
        assertEquals(2, a.db.accountDao().getTransactionsForAccount("acc_cash").first().size)
        assertEquals(2, b.db.stockMovementDao().getMovementsForProduct("p_1").first().size)
    }

    @Test
    fun tombstonedRecord_isNeverResurrectedByMerge() = runBlocking {
        val (a, b) = linkPair()
        nowMs += 3_000L

        // A still has c_del (unsynced addition), while B intentionally deleted c_del (tombstone present!)
        insertLocalOnlyWithoutOutbox(a.db) {
            a.db.customerDao().insertCustomer(
                CustomerEntity(id = "c_del", name = "عميل محذوف", phone = "01099999999", updatedAt = nowMs)
            )
        }
        b.db.openHelper.writableDatabase.execSQL(
            "INSERT INTO sync_tombstones(entityType, entityId, deletedAt, deviceId) VALUES (?, ?, ?, ?)",
            arrayOf(SyncTableRegistry.TABLE_CUSTOMERS, "c_del", nowMs + 1_000L, b.deviceId)
        )

        a.engine.previewMissingRecordMerge(token).getOrThrow()
        b.engine.previewMissingRecordMerge(token).getOrThrow()
        val preA = a.engine.previewMissingRecordMerge(token).getOrThrow()

        assertTrue("c_del must be skipped as tombstoned", preA.skippedTombstonedKeys.contains("customers:c_del"))
        assertNull("c_del must NOT be queued to send", preA.missingOnPeersByTable[SyncTableRegistry.TABLE_CUSTOMERS])

        val mergeA = a.engine.executeMissingRecordMerge(token, createSafetyBackup = { "/backups/tomb_a.zip" }).getOrThrow()
        assertEquals(0, mergeA.missingRecordsSent)
        assertEquals(1, mergeA.skippedTombstonedCount)

        b.engine.syncNow(token).getOrThrow()
        assertNull("Tombstoned customer must stay deleted on B", b.db.customerDao().getCustomerById("c_del"))
    }

    @Test
    fun conflictingRecord_notAutoModified_andRespectsManagerChoice() = runBlocking {
        val (a, b) = linkPair()
        nowMs += 4_000L

        // A changes c_1 name locally (unsynced)
        insertLocalOnlyWithoutOutbox(a.db) {
            a.db.customerDao().insertCustomer(
                CustomerEntity(id = "c_1", name = "عميل نسخة A", phone = "01000000001", updatedAt = nowMs)
            )
        }
        // B changes c_1 name locally AND pushes it to Drive so Drive has B's segment
        b.db.customerDao().insertCustomer(
            CustomerEntity(id = "c_1", name = "عميل نسخة B", phone = "01000000001", updatedAt = nowMs + 500L)
        )
        b.engine.syncNow(token).getOrThrow()

        // Publish manifests
        a.engine.previewMissingRecordMerge(token).getOrThrow()
        b.engine.previewMissingRecordMerge(token).getOrThrow()
        val preA = a.engine.previewMissingRecordMerge(token).getOrThrow()

        val conflict = preA.conflicts.firstOrNull { it.tableName == SyncTableRegistry.TABLE_CUSTOMERS && it.entityId == "c_1" }
        assertNotNull("Should detect value conflict for customers:c_1", conflict)
        assertTrue(conflict!!.localSummaryAr.contains("عميل نسخة A"))
        assertTrue(conflict.remoteSummaryAr.contains("عميل نسخة B"))

        // 1) Default (SKIP): MUST NOT auto-modify!
        val skippedRes = a.engine.executeMissingRecordMerge(
            accessToken = token,
            conflictChoices = emptyMap(),
            createSafetyBackup = { "/backups/conflict_skip.zip" }
        ).getOrThrow()
        assertEquals(1, skippedRes.conflictsSkipped)
        assertEquals("عميل نسخة A", a.db.customerDao().getCustomerById("c_1")!!.name)

        // 2) Manager explicitly chooses USE_REMOTE -> adopts B's version from Drive
        val adoptRes = a.engine.executeMissingRecordMerge(
            accessToken = token,
            conflictChoices = mapOf(conflict.key to MergeConflictChoice.USE_REMOTE),
            createSafetyBackup = { "/backups/conflict_remote.zip" }
        ).getOrThrow()
        assertEquals(1, adoptRes.conflictsAdoptedRemote)
        assertEquals("عميل نسخة B", a.db.customerDao().getCustomerById("c_1")!!.name)
    }

    @Test
    fun failedSafetyBackup_abortsMergeWithNoChanges() = runBlocking {
        val (a, b) = linkPair()
        nowMs += 2_000L

        insertLocalOnlyWithoutOutbox(a.db) {
            a.db.customerDao().insertCustomer(
                CustomerEntity(id = "c_only_a", name = "عميل A فقط", phone = "01055555555", updatedAt = nowMs)
            )
        }
        a.engine.previewMissingRecordMerge(token).getOrThrow()
        b.engine.previewMissingRecordMerge(token).getOrThrow()

        val res = a.engine.executeMissingRecordMerge(
            accessToken = token,
            createSafetyBackup = { null }
        )
        assertTrue("Merge must abort if safety backup fails", res.isFailure)
        assertEquals(0, a.db.syncDao().countPendingOutbox())
        assertNull(b.db.customerDao().getCustomerById("c_only_a"))
    }
}
