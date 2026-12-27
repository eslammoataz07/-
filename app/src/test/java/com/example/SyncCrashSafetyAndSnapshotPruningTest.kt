package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.*
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.util.SecurityUtils
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Tests for:
 * - Item 5: Crash-safe pull apply + recompute + appliedSeq advance (atomic per segment & resumable pending recompute).
 * - Item 6: Pruning old Drive snapshots after a new snapshot is committed, keeping the last 2.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SyncCrashSafetyAndSnapshotPruningTest {

    private lateinit var app: MatgariApp
    private val openDbs = mutableListOf<AppDatabase>()

    private val storeId = "store_crash_safe_prune"
    private val syncPassword = "Matgari#CrashSafe!2026"
    private val token = "drive_access_token_valid"
    private var nowMs = 1_762_000_000_000L

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        openDbs.forEach { runCatching { it.close() } }
        openDbs.clear()
    }

    private fun newDb(): AppDatabase =
        Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
            .also { openDbs.add(it) }

    private fun newKeyStore(tag: String): SyncKeyStore {
        val prefsName = "ks_cs_${tag}_${UUID.randomUUID()}"
        app.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().commit()
        return SyncKeyStore(app, prefsName)
    }

    private fun newLogStore(tag: String): SyncLogStore {
        val prefsName = "log_cs_${tag}_${UUID.randomUUID()}"
        app.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().commit()
        return SyncLogStore(app.getSharedPreferences(prefsName, Context.MODE_PRIVATE), clock = { nowMs })
    }

    private fun newEngine(
        db: AppDatabase,
        transport: DriveSyncTransport,
        keyStore: SyncKeyStore,
        logStore: SyncLogStore,
        deviceId: String,
        deviceName: String,
        maxProtocol: Int = CloudStoreMeta.CURRENT_PROTOCOL_VERSION,
        indexRef: IntArray = intArrayOf(0),
        regAtRef: LongArray = longArrayOf(0L)
    ): SyncEngine = SyncEngine(
        db = db,
        transport = transport,
        keyStore = keyStore,
        deviceIdProvider = { deviceId },
        deviceNameProvider = { deviceName },
        maxSupportedProtocolVersion = maxProtocol,
        deviceIndexProvider = { indexRef[0] },
        onDeviceIndexAssigned = { indexRef[0] = it },
        registeredAtProvider = { regAtRef[0] },
        onRegisteredAtAssigned = { regAtRef[0] = it },
        logStore = logStore,
        clock = { nowMs },
        retryBaseDelayMs = 1L
    )

    private suspend fun createAdmin(db: AppDatabase): UserEntity {
        val salt = SecurityUtils.generateSalt()
        val hash = SecurityUtils.hashPin("7531", salt)
        return UserEntity(
            id = "user_admin",
            username = "admin",
            fullName = "المدير",
            role = UserRole.ADMIN.name,
            pinCode = "",
            pinHash = hash,
            pinSalt = salt,
            mustChangePin = false,
            isActive = true,
            permissions = Permissions.getAllPermissions().joinToString(",")
        ).also { db.userDao().insertUser(it) }
    }

    private suspend fun seedBasicStore(db: AppDatabase): Triple<ProductEntity, CustomerEntity, AccountEntity> {
        val acc = AccountEntity(
            id = "acc_cash",
            name = "الخزينة الرئيسية",
            type = AccountType.CASH_DRAWER.name,
            balance = 1000.0,
            isDefault = true
        )
        db.accountDao().insertAccount(acc)
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                id = "tx_open_cash",
                accountId = acc.id,
                type = "OPENING",
                amount = 1000.0,
                notes = "رصيد افتتاحي",
                date = nowMs
            )
        )
        val prod = ProductEntity(
            id = "prod_1",
            name = "منتج اختبار",
            barcode = "111222",
            buyPrice = 50.0,
            sellPrice = 100.0,
            currentStock = 20.0,
            minStock = 2.0,
            unit = "قطعة",
            isActive = true
        )
        db.productDao().insertProduct(prod)
        db.stockMovementDao().insertMovement(
            StockMovementEntity(
                id = "mov_open_prod_1",
                productId = prod.id,
                productName = prod.name,
                type = "INITIAL_STOCK",
                quantityChange = 20.0,
                remainingStockAfter = 20.0,
                notes = "رصيد افتتاحي",
                date = nowMs
            )
        )
        val cust = CustomerEntity(
            id = "cust_1",
            name = "عميل اختبار",
            phone = "01000000001",
            balance = 0.0,
            isActive = true
        )
        db.customerDao().insertCustomer(cust)
        db.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1, storeName = "متجر اختبار"))
        return Triple(prod, cust, acc)
    }

    private suspend fun recordCashSale(
        db: AppDatabase,
        saleId: String,
        invoiceNo: Long,
        prod: ProductEntity,
        cust: CustomerEntity,
        acc: AccountEntity,
        qty: Double,
        total: Double,
        ts: Long
    ) {
        db.saleDao().insertSale(
            SaleEntity(
                id = saleId,
                invoiceNumber = invoiceNo,
                customerId = cust.id,
                customerName = cust.name,
                totalAmount = total,
                finalAmount = total,
                paidAmount = total,
                paidAtSale = total,
                remainingAmount = 0.0,
                paymentMethod = "CASH",
                accountId = acc.id,
                status = "COMPLETED",
                createdAt = ts
            )
        )
        db.saleDao().insertSaleItems(
            listOf(
                SaleItemEntity(
                    id = "item_$saleId",
                    saleId = saleId,
                    productId = prod.id,
                    productName = prod.name,
                    unitPrice = total / qty,
                    buyCost = prod.buyPrice,
                    quantity = qty,
                    subtotal = total
                )
            )
        )
        db.stockMovementDao().insertMovement(
            StockMovementEntity(
                id = "mov_$saleId",
                productId = prod.id,
                productName = prod.name,
                type = "SALE",
                quantityChange = -qty,
                remainingStockAfter = 0.0,
                referenceId = saleId,
                notes = "بيع $saleId",
                date = ts
            )
        )
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                id = "tx_$saleId",
                accountId = acc.id,
                type = "SALE_PAYMENT",
                amount = total,
                referenceId = saleId,
                notes = "تحصيل $saleId",
                date = ts
            )
        )
    }

    private suspend fun listSnapshotFiles(transport: DriveSyncTransport): List<DriveSyncFile> {
        val all = mutableListOf<DriveSyncFile>()
        var pageToken: String? = null
        do {
            val page = transport.listFiles(token, DriveProtocolCodec.SNAPSHOT_PREFIX, pageToken)
            all.addAll(page.files)
            pageToken = page.nextPageToken
        } while (!pageToken.isNullOrBlank())
        return all
    }

    @Test
    fun pullSegment_failureDuringRecompute_rollsBackRowsAndAppliedSeq_thenRetrySucceeds() = runBlocking {
        val transport = InMemoryDriveSyncTransport(nowProvider = { nowMs })
        val dbA = newDb()
        val dbB = newDb()
        val adminA = createAdmin(dbA)
        val (prod, cust, acc) = seedBasicStore(dbA)

        val engA = newEngine(dbA, transport, newKeyStore("A"), newLogStore("A"), "dev_A", "جهاز A")
        val engB = newEngine(dbB, transport, newKeyStore("B"), newLogStore("B"), "dev_B", "جهاز B")

        assertTrue(engA.createNewStore(token, storeId, "متجر", syncPassword, adminA).isSuccess)
        val joinB = engB.connectToExistingStore(token, syncPassword).getOrThrow()
        assertTrue(joinB is ConnectToStoreResult.Connected)

        val seqBefore = dbB.syncDao().getStateLong("${SyncEngine.KEY_APPLIED_SEQ_PREFIX}dev_A", 0L)

        // Device A makes a cash sale of 3 units for 300.0 and pushes segment
        nowMs += 5_000L
        recordCashSale(dbA, "sale_crash_1", 1001L, prod, cust, acc, qty = 3.0, total = 300.0, ts = nowMs)
        assertTrue(engA.syncNow(token).isSuccess)

        // Simulate crash right before recompute while Device B applies Device A's segment
        var crashTriggered = false
        engB.beforeRecomputeInPullHookForTesting = { remoteDev, _ ->
            if (remoteDev == "dev_A") {
                crashTriggered = true
                throw IllegalStateException("SIMULATED_CRASH_BEFORE_RECOMPUTE")
            }
        }
        val failedSync = engB.syncNow(token)
        assertTrue("Expected simulated crash failure", failedSync.isFailure)
        assertTrue("Expected hook to trigger", crashTriggered)

        // Atomic rollback checks: sale not persisted, appliedSeq NOT advanced, stock & cash untouched
        assertNull(dbB.saleDao().getSaleById("sale_crash_1"))
        assertEquals(seqBefore, dbB.syncDao().getStateLong("${SyncEngine.KEY_APPLIED_SEQ_PREFIX}dev_A", 0L))
        assertEquals(20.0, dbB.productDao().getProductById(prod.id)!!.currentStock, 0.001)
        assertEquals(1000.0, dbB.accountDao().getAccountById(acc.id)!!.balance, 0.001)

        // Retry after recovery succeeds cleanly and matches Device A
        engB.beforeRecomputeInPullHookForTesting = null
        val retrySync = engB.syncNow(token)
        assertTrue("Retry sync should succeed: ${retrySync.exceptionOrNull()}", retrySync.isSuccess)
        assertNotNull(dbB.saleDao().getSaleById("sale_crash_1"))
        assertTrue(dbB.syncDao().getStateLong("${SyncEngine.KEY_APPLIED_SEQ_PREFIX}dev_A", 0L) > seqBefore)
        assertEquals(17.0, dbB.productDao().getProductById(prod.id)!!.currentStock, 0.001)
        assertEquals(1300.0, dbB.accountDao().getAccountById(acc.id)!!.balance, 0.001)
    }

    @Test
    fun multiSegmentPull_secondSegmentRecomputeFails_firstRemainsCommitted_secondRollsBack() = runBlocking {
        val transport = InMemoryDriveSyncTransport(nowProvider = { nowMs })
        val dbA = newDb()
        val dbB = newDb()
        val adminA = createAdmin(dbA)
        val (prod, cust, acc) = seedBasicStore(dbA)

        val engA = newEngine(dbA, transport, newKeyStore("A"), newLogStore("A"), "dev_A", "جهاز A")
        val engB = newEngine(dbB, transport, newKeyStore("B"), newLogStore("B"), "dev_B", "جهاز B")

        assertTrue(engA.createNewStore(token, storeId, "متجر", syncPassword, adminA).isSuccess)
        assertTrue(engB.connectToExistingStore(token, syncPassword).isSuccess)

        // Device A pushes segment 1 (sale 1: qty 2, 200.0)
        nowMs += 5_000L
        recordCashSale(dbA, "sale_seg_1", 2001L, prod, cust, acc, qty = 2.0, total = 200.0, ts = nowMs)
        assertTrue(engA.syncNow(token).isSuccess)
        val seqAfterFirst = dbA.syncDao().getStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 0L)

        // Device A pushes segment 2 (sale 2: qty 5, 500.0)
        nowMs += 5_000L
        recordCashSale(dbA, "sale_seg_2", 2002L, prod, cust, acc, qty = 5.0, total = 500.0, ts = nowMs)
        assertTrue(engA.syncNow(token).isSuccess)
        val seqAfterSecond = dbA.syncDao().getStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 0L)
        assertTrue(seqAfterSecond > seqAfterFirst)

        // Fail ONLY on the second segment
        engB.beforeRecomputeInPullHookForTesting = { remoteDev, seq ->
            if (remoteDev == "dev_A" && seq == seqAfterSecond) {
                throw IllegalStateException("SIMULATED_CRASH_ON_SECOND_SEGMENT")
            }
        }
        assertTrue(engB.syncNow(token).isFailure)

        // First segment MUST be committed & recomputed; second MUST be rolled back
        assertNotNull(dbB.saleDao().getSaleById("sale_seg_1"))
        assertNull(dbB.saleDao().getSaleById("sale_seg_2"))
        assertEquals(seqAfterFirst, dbB.syncDao().getStateLong("${SyncEngine.KEY_APPLIED_SEQ_PREFIX}dev_A", 0L))
        assertEquals(18.0, dbB.productDao().getProductById(prod.id)!!.currentStock, 0.001)
        assertEquals(1200.0, dbB.accountDao().getAccountById(acc.id)!!.balance, 0.001)

        // Clear hook and retry -> second segment commits & recomputes cleanly
        engB.beforeRecomputeInPullHookForTesting = null
        assertTrue(engB.syncNow(token).isSuccess)
        assertNotNull(dbB.saleDao().getSaleById("sale_seg_2"))
        assertEquals(seqAfterSecond, dbB.syncDao().getStateLong("${SyncEngine.KEY_APPLIED_SEQ_PREFIX}dev_A", 0L))
        assertEquals(13.0, dbB.productDao().getProductById(prod.id)!!.currentStock, 0.001)
        assertEquals(1700.0, dbB.accountDao().getAccountById(acc.id)!!.balance, 0.001)
    }

    @Test
    fun localChangeDuringRunningSync_isQueuedAndPushedInExactlyOneFollowUpCycle_andStartupCooldownStillApplies() = runBlocking {
        val baseTransport = InMemoryDriveSyncTransport(nowProvider = { nowMs })
        val devIdentityA = DeviceIdentity(app)
        val devIdA = devIdentityA.deviceId
        val devStateFileNameA = DriveProtocolCodec.deviceStateFileName(devIdA)

        val cycleCount = AtomicInteger(0)
        val cycle1InFlight = CompletableDeferred<Unit>()
        val releaseCycle1 = CompletableDeferred<Unit>()
        val cycle2Finished = CompletableDeferred<Unit>()
        val gateArmed = AtomicBoolean(false)

        val gatedTransport = object : DriveSyncTransport by baseTransport {
            override suspend fun uploadFile(
                accessToken: String,
                name: String,
                mimeType: String,
                bytes: ByteArray,
                existingFileId: String?,
                appProperties: Map<String, String>
            ): DriveSyncFile {
                val uploaded = baseTransport.uploadFile(accessToken, name, mimeType, bytes, existingFileId, appProperties)
                if (gateArmed.get() && name == devStateFileNameA) {
                    val c = cycleCount.incrementAndGet()
                    if (c == 1) {
                        // Signal that Cycle 1 has already passed its push phase and is still running
                        cycle1InFlight.complete(Unit)
                        withTimeout(5_000L) { releaseCycle1.await() }
                    } else if (c == 2) {
                        cycle2Finished.complete(Unit)
                    }
                }
                return uploaded
            }
        }

        val dbA = newDb()
        val dbB = newDb()
        val adminA = createAdmin(dbA)
        seedBasicStore(dbA)

        val ksA = newKeyStore("A_resync")
        val logA = newLogStore("A_resync")
        val engA = newEngine(dbA, gatedTransport, ksA, logA, devIdA, "جهاز A")
        val engB = newEngine(dbB, baseTransport, newKeyStore("B_resync"), newLogStore("B_resync"), "dev_B_resync", "جهاز B")

        val fakeIdentity = FakeIdentityProvider(configured = true).apply {
            setIdentityForTest(CloudIdentity(storeId, "owner@store.com"))
        }
        val prefsA = CloudSyncPrefs(app).apply {
            clear()
            autoSyncEnabled = true
        }
        val managerA = CloudSyncManager(
            appContext = app,
            identityProvider = fakeIdentity,
            driveAuthProvider = FakeDriveAuthProvider(),
            deviceIdentity = devIdentityA,
            prefs = prefsA,
            keyStore = ksA,
            syncEngine = engA,
            logStore = logA,
            clock = { nowMs },
            debounceDelayMs = 20L,
            foregroundCooldownMs = 30_000L
        )

        assertTrue(managerA.createStoreWithPassword("متجر", syncPassword, adminA).isSuccess)
        assertTrue(engB.connectToExistingStore(token, syncPassword).isSuccess)

        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            // Arm the gate right before starting Cycle 1
            gateArmed.set(true)
            nowMs += 60_000L
            managerA.startForegroundSync(testScope)
            withTimeout(5_000L) { cycle1InFlight.await() }

            // Make a real local change while Cycle 1 is still running (after its push phase)
            nowMs += 1_000L
            dbA.categoryDao().insertCategory(CategoryEntity(id = "cat_during_sync", name = "مضاف أثناء المزامنة"))
            managerA.onLocalMasterTableChanged(testScope)
            delay(80L) // allow debounce to invoke requestCoalescedAutoSync while Cycle 1 is blocked

            // Fire additional coalesced requests while Cycle 1 is still running — must still run EXACTLY ONE follow-up cycle
            assertTrue(managerA.requestCoalescedAutoSync(testScope, enforceCooldown = false))
            assertTrue(managerA.requestCoalescedAutoSync(testScope, enforceCooldown = false))

            // Let Cycle 1 finish -> Cycle 2 should automatically run and push cat_during_sync
            releaseCycle1.complete(Unit)
            withTimeout(5_000L) { cycle2Finished.await() }
            delay(150L) // ensure no extra 3rd cycle runs

            assertEquals("Expected exactly 2 sync cycles (initial + 1 pendingResync)", 2, cycleCount.get())

            // Device B pulls from Drive and MUST see the category created during Cycle 1
            assertTrue(engB.syncNow(token).isSuccess)
            val syncedCat = dbB.categoryDao().getCategoryById("cat_during_sync")
            assertNotNull("Local change made during running sync must be pushed right after it", syncedCat)
            assertEquals("مضاف أثناء المزامنة", syncedCat?.name)

            // Startup cooldown must still block an immediate redundant trigger once idle
            assertFalse(
                "Startup cooldown should still suppress immediate redundant trigger when idle",
                managerA.requestCoalescedAutoSync(testScope, enforceCooldown = true)
            )
        } finally {
            managerA.stopForegroundSync()
            testScope.cancel()
        }
    }

    @Test
    fun createSnapshotAndSafeGc_afterCommit_deletesOldSnapshotsKeepingLastTwo() = runBlocking {
        val transport = InMemoryDriveSyncTransport(nowProvider = { nowMs })
        val dbA = newDb()
        val adminA = createAdmin(dbA)
        seedBasicStore(dbA)

        val engA = newEngine(dbA, transport, newKeyStore("A"), newLogStore("A"), "dev_A", "جهاز A")
        assertTrue(engA.createNewStore(token, storeId, "متجر", syncPassword, adminA).isSuccess)
        val ts1 = nowMs

        // Commit 3 more snapshots (4 total created)
        nowMs += 60_000L
        val ts2 = nowMs
        assertTrue(engA.syncNow(token, forceSnapshotAndGc = true).isSuccess)

        nowMs += 60_000L
        val ts3 = nowMs
        assertTrue(engA.syncNow(token, forceSnapshotAndGc = true).isSuccess)

        nowMs += 60_000L
        val ts4 = nowMs
        val lastRes = engA.syncNow(token, forceSnapshotAndGc = true).getOrThrow()

        val remaining = listSnapshotFiles(transport)
        assertEquals("Expected exactly 2 snapshots retained, got ${remaining.map { it.name }}", 2, remaining.size)
        val remainingNames = remaining.map { it.name }.toSet()
        assertFalse(remainingNames.contains(DriveProtocolCodec.snapshotFileName(ts1)))
        assertFalse(remainingNames.contains(DriveProtocolCodec.snapshotFileName(ts2)))
        assertTrue(remainingNames.contains(DriveProtocolCodec.snapshotFileName(ts3)))
        assertTrue(remainingNames.contains(DriveProtocolCodec.snapshotFileName(ts4)))
        assertTrue(remaining.any { it.id == lastRes.storeMeta?.latestSnapshotFileId })
    }

    @Test
    fun createSnapshotAndSafeGc_whenStoreMetaUploadFails_doesNotDeleteOldSnapshots() = runBlocking {
        val baseTransport = InMemoryDriveSyncTransport(nowProvider = { nowMs })
        var failMetaUpload = false
        val flakyTransport = object : DriveSyncTransport by baseTransport {
            override suspend fun uploadFile(
                accessToken: String,
                name: String,
                mimeType: String,
                bytes: ByteArray,
                existingFileId: String?,
                appProperties: Map<String, String>
            ): DriveSyncFile {
                if (failMetaUpload && name == DriveProtocolCodec.STORE_META_FILE_NAME) {
                    throw DriveApiException(500, "Simulated meta commit failure", isRetryable = false)
                }
                return baseTransport.uploadFile(accessToken, name, mimeType, bytes, existingFileId, appProperties)
            }
        }

        val dbA = newDb()
        val adminA = createAdmin(dbA)
        seedBasicStore(dbA)

        val engA = newEngine(dbA, flakyTransport, newKeyStore("A"), newLogStore("A"), "dev_A", "جهاز A")
        assertTrue(engA.createNewStore(token, storeId, "متجر", syncPassword, adminA).isSuccess)

        nowMs += 60_000L
        assertTrue(engA.syncNow(token, forceSnapshotAndGc = true).isSuccess)
        assertEquals(2, listSnapshotFiles(baseTransport).size)

        // Fail committing store_meta.json on the 3rd snapshot -> old snapshots must NOT be deleted
        nowMs += 60_000L
        failMetaUpload = true
        assertTrue(engA.syncNow(token, forceSnapshotAndGc = true).isFailure)
        val afterFail = listSnapshotFiles(baseTransport)
        assertEquals("Old snapshots must remain intact if store_meta commit fails", 3, afterFail.size)
    }

    @Test
    fun inPlaceV3ToV4Upgrade_doesNotDeleteExistingSnapshots() = runBlocking {
        val transport = InMemoryDriveSyncTransport(nowProvider = { nowMs })
        val dbA = newDb()
        val adminA = createAdmin(dbA)
        seedBasicStore(dbA)

        val ksA = newKeyStore("A_v3")
        val logA = newLogStore("A_v3")
        val idxA = intArrayOf(0)
        val regA = longArrayOf(0L)

        // Create v3 store with 1 snapshot
        val engV3 = newEngine(dbA, transport, ksA, logA, "dev_A", "جهاز A", maxProtocol = 3, indexRef = idxA, regAtRef = regA)
        assertTrue(engV3.createNewStore(token, storeId, "متجر", syncPassword, adminA).isSuccess)

        // Add 2 extra legacy snapshot files so there are 3 before upgrade
        val key = ksA.loadKey()!!
        val dummyEnc = SyncCrypto.encryptEnvelope(key, ByteArray(0), keyVersion = 1, deviceId = "dev_A", seq = 0L, payloadType = "SNAPSHOT")
        nowMs += 10_000L
        transport.uploadFile(token, DriveProtocolCodec.snapshotFileName(nowMs), DriveProtocolCodec.MIME_MSYNC, dummyEnc)
        nowMs += 10_000L
        transport.uploadFile(token, DriveProtocolCodec.snapshotFileName(nowMs), DriveProtocolCodec.MIME_MSYNC, dummyEnc)
        assertEquals(3, listSnapshotFiles(transport).size)

        // Upgrade in place to v4 (runSafeGc = false) -> NO snapshot may be deleted
        nowMs += 10_000L
        val engV4 = newEngine(dbA, transport, ksA, logA, "dev_A", "جهاز A", maxProtocol = 4, indexRef = idxA, regAtRef = regA)
        val upgradeRes = engV4.syncNow(token, createSafetyBackup = { "dummy_backup.db" }).getOrThrow()
        assertEquals(4, upgradeRes.storeMeta?.protocolVersion)
        assertEquals("In-place protocol upgrade must not delete any existing snapshots", 4, listSnapshotFiles(transport).size)
    }
}
