package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.*
import com.example.data.local.AppDatabase
import com.example.data.local.SyncTriggers
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.util.SecurityUtils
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OrdersAndLedgerParityReferenceTest {

    private val token = "tok-parity-ref"
    private val storeId = "store_parity_ref_1"
    private val syncPassword = "ParityRefPassword!2026"

    private lateinit var appContext: Context
    private lateinit var rawTransport: InMemoryDriveSyncTransport
    private lateinit var transport: FaultyDriveTransport
    private val openedDbs = mutableListOf<AppDatabase>()
    private val tempDirs = mutableListOf<File>()
    private var nowMs = 1_760_100_000_000L

    private class FaultyDriveTransport(
        private val delegate: InMemoryDriveSyncTransport
    ) : DriveSyncTransport by delegate {
        val failDownloadFileIds = mutableSetOf<String>()

        override suspend fun downloadFile(accessToken: String, fileId: String): ByteArray {
            if (fileId in failDownloadFileIds) {
                throw DriveApiException(500, "Simulated download error for $fileId", isRetryable = false)
            }
            return delegate.downloadFile(accessToken, fileId)
        }

        suspend fun fileIdFor(accessToken: String, name: String): String? =
            delegate.listFiles(accessToken, name, null).files.firstOrNull { it.name == name }?.id
    }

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
        rawTransport = InMemoryDriveSyncTransport(nowProvider = { nowMs })
        transport = FaultyDriveTransport(rawTransport)
        nowMs = 1_760_100_000_000L
    }

    @After
    fun tearDown() {
        openedDbs.forEach { runCatching { it.close() } }
        openedDbs.clear()
        tempDirs.forEach { runCatching { it.deleteRecursively() } }
        tempDirs.clear()
    }

    private fun createTempDir(): File {
        val dir = File(appContext.cacheDir, "ref_test_${UUID.randomUUID()}")
        dir.mkdirs()
        tempDirs.add(dir)
        return dir
    }

    private fun createNode(deviceId: String, deviceName: String): DeviceNode {
        val db = Room.inMemoryDatabaseBuilder(appContext, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        openedDbs.add(db)
        val ksPrefsName = "ks_ref_${deviceId}_${UUID.randomUUID()}"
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

    private suspend fun seedStore(node: DeviceNode): Pair<UserEntity, UserEntity> {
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
        val cashier = UserEntity(
            id = "u_cashier",
            username = "cashier",
            fullName = "كاشير",
            role = UserRole.SALES.name,
            pinHash = SecurityUtils.hashPin("5678", salt),
            pinSalt = salt,
            isActive = true
        )
        node.db.userDao().insertUser(admin)
        node.db.userDao().insertUser(cashier)
        node.db.storeSettingsDao().upsertSettings(StoreSettingsEntity(id = 1, storeName = "متجري"))
        node.db.accountDao().insertAccount(AccountEntity(id = "acc_cash", name = "الخزينة", type = "CASH", isDefault = true))
        node.db.productDao().insertProduct(
            ProductEntity(id = "p_1", name = "صنف ١", sellPrice = 100.0, buyPrice = 50.0, currentStock = 20.0)
        )
        node.db.customerDao().insertCustomer(CustomerEntity(id = "c_1", name = "عميل قديم", phone = "01000000001"))
        node.db.customerDao().insertCustomer(CustomerEntity(id = "c_2", name = "عميل جديد", phone = "01000000002"))
        node.activeUserId = admin.id
        return admin to cashier
    }

    private suspend fun getLedgerById(db: AppDatabase, id: String): CustomerLedgerEntryEntity? =
        db.customerLedgerDao().getAllEntriesSync().firstOrNull { it.id == id }

    private suspend fun createAndJoinPair(): Pair<DeviceNode, DeviceNode> {
        val devA = createNode("dev_a", "جهاز أ")
        val devB = createNode("dev_b", "جهاز ب")
        seedStore(devA)
        devA.engine.createNewStore(
            accessToken = token,
            storeId = storeId,
            storeName = "متجري",
            syncPassword = syncPassword
        ).getOrThrow()
        devB.engine.connectToExistingStore(
            accessToken = token,
            syncPassword = syncPassword,
            initialChoice = InitialSyncChoice.USE_CLOUD,
            createSafetyBackup = { "/tmp/backup_join_b.zip" }
        ).getOrThrow()
        devB.activeUserId = "u_admin"
        return devA to devB
    }

    @Test
    fun rootCause_relinkOrderAndCustomerLedgerAndOrderStatusCustomerId_syncBetweenTwoDevices() = runBlocking {
        val (devA, devB) = createAndJoinPair()
        assertEquals("11", SyncTriggers.TRIGGERS_VERSION)

        nowMs += 1000L
        val orderId = "ord_relink_1"
        val order = OrderEntity(
            id = orderId,
            orderNumber = 101L,
            customerId = "c_1",
            customerName = "عميل قديم",
            status = OrderStatus.NEW.name,
            itemsTotal = 200.0,
            finalAmount = 200.0,
            paymentStatus = "UNPAID",
            createdAt = nowMs,
            updatedAt = nowMs
        )
        val ledger = CustomerLedgerEntryEntity(
            id = "cl_relink_1",
            customerId = "c_1",
            type = CustomerLedgerType.OPENING.name,
            debit = 150.0,
            credit = 0.0,
            runningBalance = 150.0,
            refNumber = "OPEN-1",
            notes = "رصيد",
            date = nowMs
        )
        devA.db.orderDao().insertOrder(order)
        devA.db.customerLedgerDao().insertEntry(ledger)
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()

        assertEquals("c_1", devB.db.orderDao().getOrderById(orderId)?.customerId)
        assertEquals("c_1", getLedgerById(devB.db, "cl_relink_1")?.customerId)

        // Ensure runningBalance-only updates do NOT enter sync_outbox
        val beforeRunningBalOutbox = devA.db.syncDao().countPendingOutbox()
        devA.db.customerLedgerDao().updateRunningBalance("cl_relink_1", 999.0)
        assertEquals(beforeRunningBalOutbox, devA.db.syncDao().countPendingOutbox())

        // Relink order + ledger from c_1 -> c_2 (same DAOs used by mergeDuplicateCustomers)
        nowMs += 2000L
        devA.db.customerDao().relinkOrdersCustomer("c_1", "c_2")
        devA.db.customerDao().relinkLedgerCustomer("c_1", "c_2")
        assertTrue(devA.db.syncDao().countPendingOutbox() >= 2)

        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()

        assertEquals("c_2", devB.db.orderDao().getOrderById(orderId)?.customerId)
        assertEquals("c_2", getLedgerById(devB.db, "cl_relink_1")?.customerId)

        // Also test ORDER_STATUS event includes customerId and LedgerRecomputer applies it
        nowMs += 2000L
        val deliveredOrder = devA.db.orderDao().getOrderById(orderId)!!.copy(
            customerId = "c_1",
            status = OrderStatus.DELIVERED.name,
            paymentStatus = "PAID",
            saleId = "sale_linked_1",
            deliveredAt = nowMs,
            updatedAt = nowMs
        )
        devA.db.orderDao().updateOrder(deliveredOrder)
        val statusEvents = devA.db.syncDao().getAllEvents().filter { it.eventType == SyncEventEntity.TYPE_ORDER_STATUS }
        assertTrue(statusEvents.any { it.targetId == orderId && it.payloadJson.contains("\"customerId\":\"c_1\"") })

        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()

        val bAfterDeliver = devB.db.orderDao().getOrderById(orderId)!!
        assertEquals(OrderStatus.DELIVERED.name, bAfterDeliver.status)
        assertEquals("c_1", bAfterDeliver.customerId)
        assertEquals("sale_linked_1", bAfterDeliver.saleId)

        // Verify SyncLocalApplier never downgrades a DELIVERED order back to NEW or clears saleId on non-snapshot update
        val staleDowngradePayload = FullSyncCodec.encodeOrder(
            bAfterDeliver.copy(
                status = OrderStatus.NEW.name,
                saleId = null,
                notes = "ملاحظة أحدث",
                updatedAt = nowMs + 5000L
            )
        )
        devB.engine.applier.applyLinesChunked(
            lines = listOf(
                SyncLogLine(
                    table = SyncTableRegistry.TABLE_ORDERS,
                    id = orderId,
                    op = "UPSERT",
                    hlc = "9999999999999:00001:0",
                    deviceId = devA.deviceId,
                    updatedAt = nowMs + 5000L,
                    payload = staleDowngradePayload
                )
            ),
            isSnapshot = false,
            sourceFileName = DriveProtocolCodec.logSegmentFileName(devA.deviceId, 999L),
            deviceIndexByDeviceId = mapOf(devA.deviceId to devA.index)
        )
        val bAfterStale = devB.db.orderDao().getOrderById(orderId)!!
        assertEquals(OrderStatus.DELIVERED.name, bAfterStale.status)
        assertEquals("sale_linked_1", bAfterStale.saleId)
        assertEquals("ملاحظة أحدث", bAfterStale.notes)
    }

    @Test
    fun parityDiagnostics_detectsOrderAndLedgerDiffs_andExportsReport_andLegacyDecodeCompatible() {
        // Backwards compatibility with legacy store_meta.json and parity JSON without new fields
        val legacyMetaJson = """
            {"storeId":"s1","name":"قديم","createdAt":1000,"protocolVersion":4,"schemaVersion":3,"devices":[]}
        """.trimIndent().toByteArray(Charsets.UTF_8)
        val decodedMeta = DriveProtocolCodec.decodeStoreMeta(legacyMetaJson)
        assertEquals(0L, decodedMeta.referenceEpoch)
        assertNull(decodedMeta.referenceSnapshotFileId)
        assertTrue(decodedMeta.referenceSnapshotSeqByDevice.isEmpty())

        val legacyParityJson = """
            {"salesCount":1,"salesTotal":100.0,"returnsCount":0,"returnsTotal":0.0,"collectionsCount":0,"collectionsTotal":0.0,"productStocks":[],"customerBalances":[],"accountBalances":[],"generatedAt":1000}
        """.trimIndent().toByteArray(Charsets.UTF_8)
        val decodedParity = DriveProtocolCodec.decodeParitySummaryBytes(legacyParityJson)
        assertTrue(decodedParity.orders.isEmpty())
        assertTrue(decodedParity.customerLedgerEntries.isEmpty())

        val localState = RemoteDeviceState(
            deviceId = "dev_a",
            deviceName = "جهاز أ",
            lastAppliedSeqByDevice = mapOf("dev_b" to 3L),
            lastUploadedSeq = 4L,
            pendingOutboxCount = 0,
            paritySummary = DeviceParitySummary(
                orders = listOf(
                    OrderParityEntry(
                        id = "ord_1",
                        orderNumber = 10L,
                        customerId = "c_1",
                        customerName = "أحمد",
                        status = "DELIVERED",
                        paymentStatus = "PAID",
                        paymentMethod = "كاش",
                        finalAmount = 500.0,
                        depositAmount = 100.0,
                        items = listOf(OrderItemParityEntry("p_1", 2.0, 250.0, 0.0, 500.0))
                    )
                ),
                customerLedgerEntries = listOf(
                    CustomerLedgerParityEntry("cl_only_a", "c_1", "SALE", "s_1", "INV-1", 500.0, 0.0, 1000L),
                    CustomerLedgerParityEntry("cl_diff", "c_1", "PAYMENT", "tx_1", "PAY-1", 0.0, 200.0, 1000L)
                )
            )
        )
        val remoteState = RemoteDeviceState(
            deviceId = "dev_b",
            deviceName = "جهاز ب",
            lastAppliedSeqByDevice = mapOf("dev_a" to 4L),
            lastUploadedSeq = 3L,
            pendingOutboxCount = 0,
            paritySummary = DeviceParitySummary(
                orders = listOf(
                    OrderParityEntry(
                        id = "ord_1",
                        orderNumber = 10L,
                        customerId = "c_1",
                        customerName = "أحمد",
                        status = "NEW",
                        paymentStatus = "UNPAID",
                        paymentMethod = "عند الاستلام",
                        finalAmount = 450.0,
                        depositAmount = 0.0,
                        items = listOf(OrderItemParityEntry("p_1", 1.0, 450.0, 0.0, 450.0))
                    )
                ),
                customerLedgerEntries = listOf(
                    CustomerLedgerParityEntry("cl_diff", "c_1", "PAYMENT", "tx_1", "PAY-1", 0.0, 150.0, 1000L),
                    CustomerLedgerParityEntry("cl_only_b", "c_1", "ADJUSTMENT", null, "ADJ-1", 50.0, 0.0, 1000L)
                )
            )
        )

        val comp = compareDeviceParity(localState, remoteState)
        assertEquals(ParityStatus.MISMATCH, comp.status)
        assertEquals(1, comp.orderDiffs.size)
        val oDiff = comp.orderDiffs.first()
        assertTrue(oDiff.changedFieldsAr.contains("الحالة"))
        assertTrue(oDiff.changedFieldsAr.contains("الدفع"))
        assertTrue(oDiff.changedFieldsAr.contains("الإجمالي"))
        assertTrue(oDiff.changedFieldsAr.contains("العربون"))
        assertTrue(oDiff.changedFieldsAr.contains("الأصناف"))

        assertEquals(3, comp.ledgerDiffs.size)
        assertTrue(comp.ledgerDiffs.any { it.id == "cl_only_a" && it.missingOnRemote })
        assertTrue(comp.ledgerDiffs.any { it.id == "cl_only_b" && it.missingOnLocal })
        assertTrue(comp.ledgerDiffs.any { it.id == "cl_diff" && it.changedFieldsAr.contains("الدائن") })

        val report = formatParityReportText(listOf(comp), generatedAt = nowMs)
        assertTrue(report.contains("ord_1"))
        assertTrue(report.contains("cl_only_a"))
        assertTrue(report.contains("cl_only_b"))
        assertTrue(report.contains("cl_diff"))
    }

    @Test
    fun referenceSnapshot_publishPreviewFailureGuardsAdoptExportPreservePending_andIgnoreOlderSegments() = runBlocking {
        val (devA, devB) = createAndJoinPair()
        val adminA = devA.db.userDao().getUserById("u_admin")!!
        val cashierA = devA.db.userDao().getUserById("u_cashier")!!

        // Non-manager cannot publish a reference snapshot
        val nonAdminRes = devA.engine.publishReferenceSnapshot(token, cashierA)
        assertTrue(nonAdminRes.isFailure)

        // Create baseline synced data on A (seq 1) and pull on B
        nowMs += 1000L
        devA.db.customerLedgerDao().insertEntry(
            CustomerLedgerEntryEntity(
                id = "cl_shared_1",
                customerId = "c_1",
                type = CustomerLedgerType.OPENING.name,
                debit = 300.0,
                credit = 0.0,
                runningBalance = 300.0,
                refNumber = "OPEN-A",
                date = nowMs
            )
        )
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()
        val seqABeforeRef = devA.db.syncDao().getStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 0L)
        assertTrue(seqABeforeRef > 0L)

        // Simulate an already-uploaded local-only record on B (NOT in A's DB / reference)
        // by inserting with applyingRemote = 1 so it mimics an old uploaded orphan absent from the reference
        nowMs += 1000L
        devB.db.syncDao().putState(SyncStateEntity(SyncStateEntity.KEY_APPLYING_REMOTE, "1"))
        devB.db.customerLedgerDao().insertEntry(
            CustomerLedgerEntryEntity(
                id = "cl_local_only_uploaded",
                customerId = "c_1",
                type = CustomerLedgerType.ADJUSTMENT.name,
                debit = 77.0,
                credit = 0.0,
                runningBalance = 377.0,
                refNumber = "ORPHAN-B",
                date = nowMs
            )
        )
        devB.db.syncDao().putState(SyncStateEntity(SyncStateEntity.KEY_APPLYING_REMOTE, "0"))

        // Also create a genuine un-uploaded local operation on B (uploaded = 0 in sync_outbox)
        nowMs += 1000L
        devB.db.customerLedgerDao().insertEntry(
            CustomerLedgerEntryEntity(
                id = "cl_local_pending",
                customerId = "c_2",
                type = CustomerLedgerType.OPENING.name,
                debit = 45.0,
                credit = 0.0,
                runningBalance = 45.0,
                refNumber = "PEND-B",
                date = nowMs
            )
        )
        assertTrue(devB.db.syncDao().countPendingOutbox() > 0)

        // On A, insert an order that should be in the reference
        nowMs += 1000L
        devA.db.orderDao().insertOrder(
            OrderEntity(
                id = "ord_ref_1",
                orderNumber = 50L,
                customerId = "c_1",
                customerName = "عميل قديم",
                status = OrderStatus.NEW.name,
                finalAmount = 250.0,
                createdAt = nowMs,
                updatedAt = nowMs
            )
        )
        val refMeta = devA.engine.publishReferenceSnapshot(token, adminA).getOrThrow()
        assertEquals(1L, refMeta.referenceEpoch)
        assertNotNull(refMeta.referenceSnapshotFileId)
        assertEquals(devA.deviceId, refMeta.referenceDeviceId)

        // Publisher does NOT prompt itself
        assertNull(devA.engine.checkPendingReferenceSnapshot(token).getOrThrow())

        // Peer B previews diffs & local-only records without modifying local DB
        val preview = devB.engine.checkPendingReferenceSnapshot(token).getOrThrow()
        assertNotNull(preview)
        preview!!
        assertEquals(1L, preview.referenceEpoch)
        assertTrue(preview.orderDiffs.any { it.id == "ord_ref_1" && it.missingOnLocal })
        assertTrue(preview.localOnlyRecords.any { it.id == "cl_local_only_uploaded" && !it.isPendingOutbox })
        assertTrue(preview.localOnlyRecords.any { it.id == "cl_local_pending" && it.isPendingOutbox })
        assertNull(devB.db.orderDao().getOrderById("ord_ref_1"))

        val exportDir = createTempDir()

        // Failure guard 1: download fails -> ZERO local changes
        transport.failDownloadFileIds.add(refMeta.referenceSnapshotFileId!!)
        val failedDl = devB.engine.adoptReferenceSnapshot(
            accessToken = token,
            expectedEpoch = 1L,
            exportDir = exportDir,
            createSafetyBackup = { "/tmp/ok_backup.zip" }
        )
        assertTrue(failedDl.isFailure)
        assertNull(devB.db.orderDao().getOrderById("ord_ref_1"))
        assertNotNull(getLedgerById(devB.db, "cl_local_only_uploaded"))
        transport.failDownloadFileIds.remove(refMeta.referenceSnapshotFileId)

        // Failure guard 2: safety backup fails -> ZERO local changes
        val failedBackup = devB.engine.adoptReferenceSnapshot(
            accessToken = token,
            expectedEpoch = 1L,
            exportDir = exportDir,
            createSafetyBackup = { null }
        )
        assertTrue(failedBackup.isFailure)
        assertNull(devB.db.orderDao().getOrderById("ord_ref_1"))
        assertNotNull(getLedgerById(devB.db, "cl_local_only_uploaded"))

        // Confirmed adoption succeeds: exports local-only records, backs up, applies reference, keeps pending local op
        val adoptRes = devB.engine.adoptReferenceSnapshot(
            accessToken = token,
            expectedEpoch = 1L,
            exportDir = exportDir,
            createSafetyBackup = { "/tmp/verified_ref_backup.zip" }
        ).getOrThrow()

        assertEquals(1L, adoptRes.referenceEpoch)
        assertEquals("/tmp/verified_ref_backup.zip", adoptRes.safetyBackupPath)
        assertNotNull(adoptRes.exportedReportPath)
        val exportedFile = File(adoptRes.exportedReportPath!!)
        assertTrue(exportedFile.exists())
        val exportedText = exportedFile.readText(Charsets.UTF_8)
        assertTrue(exportedText.contains("cl_local_only_uploaded"))
        assertTrue(exportedText.contains("cl_local_pending"))

        // Reference order applied, already-uploaded orphan removed from active DB (saved in export), pending local op preserved!
        assertNotNull(devB.db.orderDao().getOrderById("ord_ref_1"))
        assertNull(getLedgerById(devB.db, "cl_local_only_uploaded"))
        assertNotNull(getLedgerById(devB.db, "cl_local_pending"))
        assertEquals(1L, devB.db.syncDao().getStateLong(SyncEngine.KEY_ADOPTED_REFERENCE_EPOCH, 0L))

        // Older pre-reference segments MUST NOT be re-applied even if applied_seq is cleared
        devB.db.syncDao().deleteStateByPrefix(SyncEngine.KEY_APPLIED_SEQ_PREFIX)
        devB.engine.syncNow(token).getOrThrow()
        // If pre-reference segments were skipped properly, cl_shared_1 remains intact and no duplicate error/reversal occurs
        assertNotNull(getLedgerById(devB.db, "cl_shared_1"))
        assertNotNull(devB.db.orderDao().getOrderById("ord_ref_1"))
    }
}
