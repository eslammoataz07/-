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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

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

        // Repeat merge in a fresh merge-request round on BOTH A and B -> must change NOTHING!
        a.engine.previewMissingRecordMerge(token, forceNewRequest = true).getOrThrow()
        b.engine.syncNow(token).getOrThrow()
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
            arrayOf<Any>(SyncTableRegistry.TABLE_CUSTOMERS, "c_del", nowMs + 1_000L, b.deviceId)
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

    private class CountingDriveSyncTransport(
        private val delegate: DriveSyncTransport
    ) : DriveSyncTransport by delegate {
        val uploadCounts = ConcurrentHashMap<String, AtomicInteger>()

        fun uploadCountFor(name: String): Int = uploadCounts[name]?.get() ?: 0

        override suspend fun uploadFile(
            accessToken: String,
            name: String,
            mimeType: String,
            bytes: ByteArray,
            existingFileId: String?,
            appProperties: Map<String, String>
        ): DriveSyncFile {
            uploadCounts.computeIfAbsent(name) { AtomicInteger(0) }.incrementAndGet()
            return delegate.uploadFile(accessToken, name, mimeType, bytes, existingFileId, appProperties)
        }
    }

    private suspend fun linkPairWithTransport(customTransport: DriveSyncTransport): Pair<DeviceNode, DeviceNode> {
        fun buildNode(deviceId: String, deviceName: String): DeviceNode {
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
                transport = customTransport,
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
            return DeviceNode(deviceId, deviceName, db, repo, keyStore, engine).also { nodeRef = it }
        }

        val a = buildNode("dev_a", "جهاز A")
        val b = buildNode("dev_b", "جهاز B")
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

    // 1) Normal sync cycle must NOT compute or upload record manifests without an active merge request
    @Test
    fun normalSync_doesNotComputeOrUploadManifestWithoutMergeRequest() = runBlocking {
        val counting = CountingDriveSyncTransport(transport)
        val (a, b) = linkPairWithTransport(counting)
        nowMs += 2_000L

        a.db.customerDao().insertCustomer(
            CustomerEntity(id = "c_norm_a", name = "عميل عادي A", phone = "01111111111", updatedAt = nowMs)
        )
        b.db.customerDao().insertCustomer(
            CustomerEntity(id = "c_norm_b", name = "عميل عادي B", phone = "01222222222", updatedAt = nowMs + 500L)
        )

        a.engine.syncNow(token).getOrThrow()
        b.engine.syncNow(token).getOrThrow()
        a.engine.syncNow(token).getOrThrow()
        b.engine.syncNow(token).getOrThrow()

        val manifestFiles = transport.listFiles(token, DriveProtocolCodec.MANIFEST_FILE_PREFIX).files
        val requestFiles = transport.listFiles(token, DriveProtocolCodec.MERGE_REQUEST_FILE_NAME).files
        assertTrue("No manifest files should exist after normal sync", manifestFiles.isEmpty())
        assertTrue("No merge_request.msync should exist after normal sync", requestFiles.isEmpty())
        assertEquals(0, counting.uploadCountFor(DriveProtocolCodec.manifestFileName("dev_a")))
        assertEquals(0, counting.uploadCountFor(DriveProtocolCodec.manifestFileName("dev_b")))
        assertNull(a.db.syncDao().getStateValue(SyncEngine.KEY_LAST_MANIFEST_HASH))
        assertNull(b.db.syncDao().getStateValue(SyncEngine.KEY_LAST_MANIFEST_HASH))
        assertNull(a.db.syncDao().getStateValue(SyncEngine.KEY_LAST_FULFILLED_MERGE_REQUEST_ID))
        assertNull(b.db.syncDao().getStateValue(SyncEngine.KEY_LAST_FULFILLED_MERGE_REQUEST_ID))
    }

    // 2) Merge request flow: manager publishes request, each peer uploads once per request,
    //    preview shows timestamps, and stale or missing manifests block execution.
    @Test
    fun mergeRequest_peerUploadsOncePerRequest_previewShowsTimestamps_andBlocksStaleOrMissing() = runBlocking {
        val counting = CountingDriveSyncTransport(transport)
        val (a, b) = linkPairWithTransport(counting)
        // Give B a non-manager user to confirm peer fulfillment works for normal syncs too
        val salt = SecurityUtils.generateSalt()
        val staff = UserEntity(
            id = "u_staff",
            username = "staff",
            fullName = "موظف",
            role = UserRole.SALES.name,
            pinHash = SecurityUtils.hashPin("5678", salt),
            pinSalt = salt,
            isActive = true
        )
        insertLocalOnlyWithoutOutbox(b.db) {
            b.db.userDao().insertUser(staff)
        }
        b.activeUserId = staff.id

        nowMs += 3_000L
        val reqStartTime = nowMs

        // Manager A previews -> publishes merge_request.msync; B has NOT uploaded manifest yet
        val preInitial = a.engine.previewMissingRecordMerge(token).getOrThrow()
        assertNotNull("Manager preview must publish merge request", preInitial.activeMergeRequest)
        assertEquals(reqStartTime, preInitial.activeMergeRequest!!.requestedAt)
        assertEquals(1, counting.uploadCountFor(DriveProtocolCodec.MERGE_REQUEST_FILE_NAME))
        assertEquals(1, counting.uploadCountFor(DriveProtocolCodec.manifestFileName("dev_a")))
        assertEquals(0, counting.uploadCountFor(DriveProtocolCodec.manifestFileName("dev_b")))

        val bStatusMissing = preInitial.peerManifestStatuses.firstOrNull { it.deviceId == "dev_b" }
        assertNotNull(bStatusMissing)
        assertFalse(bStatusMissing!!.hasManifest)
        assertFalse(bStatusMissing.isFresh)
        assertNotNull(bStatusMissing.staleReasonAr)
        assertTrue(preInitial.hasStaleOrMissingPeerManifests)
        assertFalse(preInitial.canExecuteMerge)

        // Executing merge while B's manifest is missing must fail BEFORE backup
        var backupCalls = 0
        val blockedMissing = a.engine.executeMissingRecordMerge(
            accessToken = token,
            createSafetyBackup = {
                backupCalls++
                "/backups/should_not_run.zip"
            }
        )
        assertTrue("Merge must be blocked when peer manifest is missing", blockedMissing.isFailure)
        assertTrue(blockedMissing.exceptionOrNull()?.message?.contains("MERGE_MANIFESTS_STALE") == true)
        assertEquals(0, backupCalls)

        // Peer B syncs TWICE -> must upload its manifest EXACTLY ONCE for this request
        nowMs += 10_000L
        val bUploadTime = nowMs
        b.engine.syncNow(token).getOrThrow()
        nowMs += 5_000L
        b.engine.syncNow(token).getOrThrow()
        assertEquals(
            "Peer B must upload manifest exactly once per merge request",
            1,
            counting.uploadCountFor(DriveProtocolCodec.manifestFileName("dev_b"))
        )

        // Manager A refreshes preview (without forcing a new request) -> B is fresh with timestamp
        val preReady = a.engine.previewMissingRecordMerge(token, forceNewRequest = false).getOrThrow()
        assertEquals(preInitial.activeMergeRequest!!.requestId, preReady.activeMergeRequest!!.requestId)
        val bStatusFresh = preReady.peerManifestStatuses.firstOrNull { it.deviceId == "dev_b" }
        assertNotNull(bStatusFresh)
        assertTrue(bStatusFresh!!.hasManifest)
        assertTrue(bStatusFresh.isFresh)
        assertEquals(bUploadTime, bStatusFresh.generatedAt)
        assertNull(bStatusFresh.staleReasonAr)
        assertFalse(preReady.hasStaleOrMissingPeerManifests)
        assertTrue(preReady.canExecuteMerge)

        // Age-based staleness check (same requestId, timestamp older than maxManifestAgeMs)
        val agedStatuses = MissingRecordMergeHelper.evaluatePeerManifestStatuses(
            activePeers = listOf("dev_b" to "جهاز B"),
            peerManifests = listOf(
                RecordManifest(
                    deviceId = "dev_b",
                    deviceName = "جهاز B",
                    generatedAt = bUploadTime,
                    recordsByTable = emptyMap(),
                    tombstones = emptySet(),
                    requestId = preReady.activeMergeRequest!!.requestId
                )
            ),
            activeMergeRequest = preReady.activeMergeRequest,
            nowMs = bUploadTime + MissingRecordMergeHelper.DEFAULT_MAX_MANIFEST_AGE_MS + 1_000L
        )
        assertFalse(agedStatuses.single().isFresh)
        assertNotNull(agedStatuses.single().staleReasonAr)

        // Publishing a new merge request makes B's previous manifest stale (mismatched requestId)
        nowMs += 5_000L
        val preNewReq = a.engine.previewMissingRecordMerge(token, forceNewRequest = true).getOrThrow()
        assertNotEquals(preInitial.activeMergeRequest!!.requestId, preNewReq.activeMergeRequest!!.requestId)
        val bStatusStale = preNewReq.peerManifestStatuses.firstOrNull { it.deviceId == "dev_b" }
        assertNotNull(bStatusStale)
        assertTrue(bStatusStale!!.hasManifest)
        assertFalse(bStatusStale.isFresh)
        assertTrue(bStatusStale.staleReasonAr!!.contains("قديمة"))
        assertFalse(preNewReq.canExecuteMerge)

        val blockedStale = a.engine.executeMissingRecordMerge(
            accessToken = token,
            createSafetyBackup = {
                backupCalls++
                "/backups/should_not_run_stale.zip"
            }
        )
        assertTrue("Merge must be blocked when peer manifest is stale", blockedStale.isFailure)
        assertTrue(blockedStale.exceptionOrNull()?.message?.contains("MERGE_MANIFESTS_STALE") == true)
        assertEquals(0, backupCalls)

        // Peer B syncs twice again -> responds ONCE more to the new request (total uploads == 2)
        b.engine.syncNow(token).getOrThrow()
        b.engine.syncNow(token).getOrThrow()
        assertEquals(2, counting.uploadCountFor(DriveProtocolCodec.manifestFileName("dev_b")))

        val preRefreshed = a.engine.previewMissingRecordMerge(token, forceNewRequest = false).getOrThrow()
        assertTrue(preRefreshed.canExecuteMerge)
    }

    // 3) KEEP_LOCAL must actually apply on peer for supported tables (customers, products, non-downgrading orders)
    //    and must be marked unsupported (hidden in UI & skipped in engine) for append-only / downgrading conflicts.
    @Test
    fun keepLocal_appliesOnPeerForSupportedTables_andIsUnsupportedForAppendOnlyOrDowngrade() = runBlocking {
        val (a, b) = linkPair()
        nowMs += 4_000L

        // Verify pure helper flags for all other append-only operational tables
        val dummyEntry = ManifestRecordEntry(hash = "abc", updatedAt = nowMs, summaryAr = "x")
        val unsupportedTables = listOf(
            SyncTableRegistry.TABLE_SALES,
            SyncTableRegistry.TABLE_RETURNS,
            SyncTableRegistry.TABLE_FINANCIAL_TRANSACTIONS,
            SyncTableRegistry.TABLE_CUSTOMER_LEDGER,
            SyncTableRegistry.TABLE_SUPPLIER_LEDGER,
            SyncTableRegistry.TABLE_STOCK_MOVEMENTS,
            SyncTableRegistry.TABLE_EXPENSES,
            SyncTableRegistry.TABLE_INCOMES
        )
        for (tbl in unsupportedTables) {
            assertFalse(
                "Table $tbl must not advertise KEEP_LOCAL support",
                MissingRecordMergeHelper.supportsKeepLocalForConflict(tbl, dummyEntry, dummyEntry)
            )
        }

        // Seed conflicts directly without outbox so both devices diverge on identical IDs
        insertLocalOnlyWithoutOutbox(a.db) {
            // Supported: customer & product
            a.db.customerDao().insertCustomer(
                CustomerEntity(id = "c_1", name = "عميل محلي A", phone = "01000000001", updatedAt = nowMs)
            )
            a.db.productDao().insertProduct(
                ProductEntity(id = "p_1", name = "صنف ١", sellPrice = 155.0, buyPrice = 50.0, currentStock = 20.0, updatedAt = nowMs)
            )
            // Supported: non-downgrading order (CONFIRMED vs CONFIRMED, notes differ)
            a.db.orderDao().insertOrder(
                OrderEntity(
                    id = "ord_kl_ok",
                    orderNumber = 201L,
                    customerId = "c_1",
                    customerName = "عميل محلي A",
                    customerPhone = "01000000001",
                    status = OrderStatus.PREPARING.name,
                    paymentStatus = "UNPAID",
                    paymentMethod = "CASH",
                    itemsTotal = 100.0,
                    finalAmount = 100.0,
                    notes = "ملاحظة A",
                    createdAt = nowMs,
                    updatedAt = nowMs
                )
            )
            // Unsupported: downgrading order (local NEW vs remote CONFIRMED)
            a.db.orderDao().insertOrder(
                OrderEntity(
                    id = "ord_kl_down",
                    orderNumber = 202L,
                    customerId = "c_1",
                    customerName = "عميل محلي A",
                    customerPhone = "01000000001",
                    status = OrderStatus.NEW.name,
                    paymentStatus = "UNPAID",
                    paymentMethod = "CASH",
                    itemsTotal = 100.0,
                    finalAmount = 100.0,
                    notes = "نسخة NEW",
                    createdAt = nowMs,
                    updatedAt = nowMs
                )
            )
            // Unsupported: order clearing saleId (local saleId=null vs remote saleId="sale_linked_1")
            a.db.orderDao().insertOrder(
                OrderEntity(
                    id = "ord_kl_clearsale",
                    orderNumber = 203L,
                    customerId = "c_1",
                    customerName = "عميل محلي A",
                    customerPhone = "01000000001",
                    status = OrderStatus.DELIVERED.name,
                    paymentStatus = "PAID",
                    paymentMethod = "CASH",
                    itemsTotal = 100.0,
                    finalAmount = 100.0,
                    saleId = null,
                    createdAt = nowMs,
                    updatedAt = nowMs
                )
            )
            // Unsupported: append-only sale
            a.db.saleDao().insertSale(
                SaleEntity(
                    id = "sale_kl_unsup",
                    invoiceNumber = 601L,
                    customerId = "c_1",
                    customerName = "عميل محلي A",
                    totalAmount = 250.0,
                    finalAmount = 250.0,
                    paidAmount = 250.0,
                    remainingAmount = 0.0,
                    paymentMethod = "CASH",
                    status = SaleStatus.COMPLETED.name,
                    createdAt = nowMs
                )
            )
        }

        insertLocalOnlyWithoutOutbox(b.db) {
            b.db.customerDao().insertCustomer(
                CustomerEntity(id = "c_1", name = "عميل B", phone = "01000000001", updatedAt = nowMs + 100L)
            )
            b.db.productDao().insertProduct(
                ProductEntity(id = "p_1", name = "صنف ١", sellPrice = 120.0, buyPrice = 50.0, currentStock = 20.0, updatedAt = nowMs + 100L)
            )
            b.db.orderDao().insertOrder(
                OrderEntity(
                    id = "ord_kl_ok",
                    orderNumber = 201L,
                    customerId = "c_1",
                    customerName = "عميل B",
                    customerPhone = "01000000001",
                    status = OrderStatus.PREPARING.name,
                    paymentStatus = "UNPAID",
                    paymentMethod = "CASH",
                    itemsTotal = 100.0,
                    finalAmount = 100.0,
                    notes = "ملاحظة B",
                    createdAt = nowMs,
                    updatedAt = nowMs + 100L
                )
            )
            b.db.orderDao().insertOrder(
                OrderEntity(
                    id = "ord_kl_down",
                    orderNumber = 202L,
                    customerId = "c_1",
                    customerName = "عميل B",
                    customerPhone = "01000000001",
                    status = OrderStatus.PREPARING.name,
                    paymentStatus = "UNPAID",
                    paymentMethod = "CASH",
                    itemsTotal = 100.0,
                    finalAmount = 100.0,
                    notes = "مؤكد B",
                    createdAt = nowMs,
                    updatedAt = nowMs + 100L
                )
            )
            b.db.orderDao().insertOrder(
                OrderEntity(
                    id = "ord_kl_clearsale",
                    orderNumber = 203L,
                    customerId = "c_1",
                    customerName = "عميل B",
                    customerPhone = "01000000001",
                    status = OrderStatus.DELIVERED.name,
                    paymentStatus = "PAID",
                    paymentMethod = "CASH",
                    itemsTotal = 100.0,
                    finalAmount = 100.0,
                    saleId = "sale_linked_1",
                    createdAt = nowMs,
                    updatedAt = nowMs + 100L
                )
            )
            b.db.saleDao().insertSale(
                SaleEntity(
                    id = "sale_kl_unsup",
                    invoiceNumber = 601L,
                    customerId = "c_1",
                    customerName = "عميل B",
                    totalAmount = 300.0,
                    finalAmount = 300.0,
                    paidAmount = 300.0,
                    remainingAmount = 0.0,
                    paymentMethod = "CASH",
                    status = SaleStatus.COMPLETED.name,
                    createdAt = nowMs
                )
            )
        }

        // Manager A publishes merge request, B fulfills once, A previews
        a.engine.previewMissingRecordMerge(token).getOrThrow()
        b.engine.syncNow(token).getOrThrow()
        val preA = a.engine.previewMissingRecordMerge(token, forceNewRequest = false).getOrThrow()
        assertTrue(preA.canExecuteMerge)

        val byKey = preA.conflicts.associateBy { it.key }
        assertEquals(true, byKey["customers:c_1"]?.supportsKeepLocal)
        assertEquals(true, byKey["products:p_1"]?.supportsKeepLocal)
        assertEquals(true, byKey["orders:ord_kl_ok"]?.supportsKeepLocal)
        assertEquals(false, byKey["orders:ord_kl_down"]?.supportsKeepLocal)
        assertEquals(false, byKey["orders:ord_kl_clearsale"]?.supportsKeepLocal)
        assertEquals(false, byKey["sales:sale_kl_unsup"]?.supportsKeepLocal)

        // Try KEEP_LOCAL on all 6 conflicts -> only the 3 supported ones should apply
        val choices = byKey.keys.associateWith { MergeConflictChoice.KEEP_LOCAL }
        val res = a.engine.executeMissingRecordMerge(
            accessToken = token,
            conflictChoices = choices,
            createSafetyBackup = { "/backups/keep_local_test.zip" }
        ).getOrThrow()
        assertEquals(3, res.conflictsKeptLocal)
        assertEquals(3, res.conflictsSkipped)

        // Peer B pulls A's pushed updates
        b.engine.syncNow(token).getOrThrow()

        // Supported conflicts MUST actually apply on B
        assertEquals("عميل محلي A", b.db.customerDao().getCustomerById("c_1")!!.name)
        assertEquals(155.0, b.db.productDao().getProductById("p_1")!!.sellPrice, 0.001)
        assertEquals("ملاحظة A", b.db.orderDao().getOrderById("ord_kl_ok")!!.notes)

        // Unsupported conflicts MUST NOT overwrite B
        assertEquals(OrderStatus.PREPARING.name, b.db.orderDao().getOrderById("ord_kl_down")!!.status)
        assertEquals("sale_linked_1", b.db.orderDao().getOrderById("ord_kl_clearsale")!!.saleId)
        assertEquals(300.0, b.db.saleDao().getSaleById("sale_kl_unsup")!!.finalAmount, 0.001)
    }
}
