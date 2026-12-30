package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.*
import com.example.data.local.AppDatabase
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
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DriveSyncReliabilityAndParityTest {

    private lateinit var app: MatgariApp
    private lateinit var rawTransport: InMemoryDriveSyncTransport
    private lateinit var transport: FaultInjectingDriveTransport
    private val openDbs = mutableListOf<AppDatabase>()

    private val storeId = "store_reliability_test"
    private val syncPassword = "Matgari#E2EE!2026Strong"
    private val token = "drive_access_token_valid"
    private var nowMs = 1_760_000_000_000L

    private class FaultInjectingDriveTransport(
        private val delegate: InMemoryDriveSyncTransport
    ) : DriveSyncTransport by delegate {
        @Volatile
        var loseResponseOnceForFileName: String? = null
        @Volatile
        var failBeforeUploadOnceForFileName: String? = null
        val hiddenFileNames = mutableSetOf<String>()
        val extraDuplicateFiles = CopyOnWriteArrayList<Pair<DriveSyncFile, ByteArray>>()
        val uploadAttempts = CopyOnWriteArrayList<Pair<String, ByteArray>>()

        override suspend fun listFiles(
            accessToken: String,
            namePrefix: String?,
            pageToken: String?
        ): DriveSyncFileListPage {
            val base = delegate.listFiles(accessToken, namePrefix, pageToken)
            val filtered = base.files.filterNot { it.name in hiddenFileNames }.toMutableList()
            for ((dupMeta, _) in extraDuplicateFiles) {
                if (dupMeta.name !in hiddenFileNames &&
                    (namePrefix.isNullOrBlank() || dupMeta.name.startsWith(namePrefix))
                ) {
                    filtered.add(dupMeta)
                }
            }
            return DriveSyncFileListPage(
                files = filtered.sortedBy { it.name },
                nextPageToken = base.nextPageToken
            )
        }

        override suspend fun downloadFile(accessToken: String, fileId: String): ByteArray {
            extraDuplicateFiles.firstOrNull { it.first.id == fileId }?.let { return it.second }
            return delegate.downloadFile(accessToken, fileId)
        }

        override suspend fun uploadFile(
            accessToken: String,
            name: String,
            mimeType: String,
            bytes: ByteArray,
            existingFileId: String?,
            appProperties: Map<String, String>
        ): DriveSyncFile {
            uploadAttempts.add(name to bytes.copyOf())
            if (failBeforeUploadOnceForFileName == name) {
                failBeforeUploadOnceForFileName = null
                throw DriveApiException(503, "Simulated failure BEFORE reaching Drive")
            }
            val stored = delegate.uploadFile(accessToken, name, mimeType, bytes, existingFileId, appProperties)
            if (loseResponseOnceForFileName == name) {
                loseResponseOnceForFileName = null
                throw DriveApiException(503, "Simulated LOST RESPONSE after Drive stored $name")
            }
            return stored
        }

        fun rawBytesFor(name: String): ByteArray? = delegate.inspectAllRawFiles()[name]
        fun duplicateFileOnDrive(name: String, copyId: String) {
            val bytes = delegate.inspectAllRawFiles()[name] ?: error("File $name not found on Drive")
            val meta = DriveSyncFile(id = copyId, name = name, size = bytes.size.toLong(), modifiedTime = System.currentTimeMillis())
            extraDuplicateFiles.add(meta to bytes.copyOf())
        }
        fun allFileNames(): Set<String> = delegate.getFileNames()
    }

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
        rawTransport = InMemoryDriveSyncTransport(nowProvider = { nowMs })
        transport = FaultInjectingDriveTransport(rawTransport)
    }

    @After
    fun tearDown() {
        openDbs.forEach { runCatching { it.close() } }
        openDbs.clear()
    }

    private fun createNode(
        id: String,
        name: String,
        initialIndex: Int = 0,
        snapshotIntervalSegments: Int = 200
    ): DeviceNode {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        openDbs.add(db)
        val ksPrefsName = "ks_rel_${id}_${UUID.randomUUID()}"
        app.getSharedPreferences(ksPrefsName, Context.MODE_PRIVATE).edit().clear().commit()
        val ks = SyncKeyStore(app, ksPrefsName)
        var currentIndex = initialIndex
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
            retryBaseDelayMs = 1L,
            snapshotIntervalSegments = snapshotIntervalSegments
        )
        runBlocking { db.syncDao().setDeviceId(id) }
        return DeviceNode(id, name, currentIndex, currentRegAt, db, repo, ks, engine).also {
            nodeRef = it
        }
    }

    private suspend fun seedStore(db: AppDatabase): UserEntity {
        val salt = SecurityUtils.generateSalt()
        val hash = SecurityUtils.hashPin("7531", salt)
        val admin = UserEntity(
            id = "user_admin_rel",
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
        db.accountDao().insertAccount(
            AccountEntity(
                id = "acc_cash",
                name = "الخزينة",
                type = AccountType.CASH_DRAWER.name,
                balance = 5000.0,
                isDefault = true
            )
        )
        db.storeSettingsDao().upsertSettings(
            StoreSettingsEntity(id = 1, storeName = "متجر الاختبار", currencySymbol = "ج.م")
        )
        db.productDao().insertProduct(
            ProductEntity(
                id = "p_rice",
                name = "أرز",
                unit = "كجم",
                buyPrice = 20.0,
                sellPrice = 50.0,
                currentStock = 100.0
            )
        )
        db.customerDao().insertCustomer(
            CustomerEntity(
                id = "c_ali",
                name = "علي",
                phone = "01000000001",
                balance = 0.0
            )
        )
        return admin
    }

    private suspend fun makeCashSale(node: DeviceNode, admin: UserEntity, saleId: String, invoiceNo: Long, qty: Double) {
        nowMs += 1_000L
        val total = qty * 50.0
        node.repo.createSale(
            sale = SaleEntity(
                id = saleId,
                invoiceNumber = invoiceNo,
                customerName = "عميل نقدي",
                totalAmount = total,
                finalAmount = total,
                paidAmount = total,
                paidAtSale = total,
                remainingAmount = 0.0,
                accountId = "acc_cash",
                paymentMethod = "نقدي",
                userId = admin.id,
                createdAt = nowMs
            ),
            items = listOf(
                SaleItemEntity(
                    id = "si_$saleId",
                    saleId = saleId,
                    productId = "p_rice",
                    productName = "أرز",
                    quantity = qty,
                    unitPrice = 50.0,
                    buyCost = 20.0,
                    subtotal = total
                )
            ),
            currentUser = admin
        )
    }

    @Test
    fun item1_lostResponseAfterUpload_neverReusesSeqWithDifferentContent() = runBlocking {
        val devA = createNode("dev_A", "جهاز A")
        val admin = seedStore(devA.db)
        devA.engine.createNewStore(token, storeId, "متجر الاختبار", syncPassword, actor = admin).getOrThrow()

        // Sale 1 created locally
        makeCashSale(devA, admin, "sale_1", 1001L, qty = 1.0)

        // Simulate upload response being LOST (file 1 stored on Drive, call throws 503)
        // AND retry also hits fail-before-upload so first syncNow fails leaving local seq unsure.
        val seg1Name = DriveProtocolCodec.logSegmentFileName("dev_A", 1L)
        transport.loseResponseOnceForFileName = seg1Name
        // Force immediate non-retryable abort after server saved seg 1
        val failingOnceTransport = object : DriveSyncTransport by transport {
            var thrown = false
            override suspend fun uploadFile(
                accessToken: String,
                name: String,
                mimeType: String,
                bytes: ByteArray,
                existingFileId: String?,
                appProperties: Map<String, String>
            ): DriveSyncFile {
                if (name == seg1Name && !thrown) {
                    thrown = true
                    rawTransport.uploadFile(accessToken, name, mimeType, bytes, existingFileId, appProperties)
                    throw DriveApiException(400, "Simulated hard crash / dropped connection after Drive write")
                }
                return transport.uploadFile(accessToken, name, mimeType, bytes, existingFileId, appProperties)
            }
        }
        val crashingEngine = SyncEngine(
            db = devA.db,
            transport = failingOnceTransport,
            keyStore = devA.keyStore,
            deviceIdProvider = { "dev_A" },
            deviceNameProvider = { "جهاز A" },
            deviceIndexProvider = { devA.index },
            onDeviceIndexAssigned = { devA.index = it },
            registeredAtProvider = { devA.registeredAt },
            onRegisteredAtAssigned = { devA.registeredAt = it },
            clock = { nowMs },
            retryBaseDelayMs = 1L,
            snapshotIntervalSegments = 200
        )

        val failRes = crashingEngine.syncNow(token)
        assertTrue("First sync must fail due to simulated lost response", failRes.isFailure)

        // Verify segment 1 was already written on Drive
        val seg1BytesBefore = transport.rawBytesFor(seg1Name)
        assertNotNull("Drive must have received seg 1 before response was lost", seg1BytesBefore)
        val key = devA.keyStore.loadKey()!!
        val dec1Before = SyncCrypto.decryptEnvelope(key, seg1BytesBefore!!, expectedKeyVersion = 1)
        val sha1Before = SyncCrypto.sha256Hex(dec1Before.plaintext)

        // Before retry, user makes Sale 2 locally!
        makeCashSale(devA, admin, "sale_2", 1002L, qty = 2.0)

        // Now retry sync with normal transport
        devA.engine.syncNow(token).getOrThrow()

        // Segment 1 on Drive MUST keep the EXACT original content (sale_1 only, NOT overwritten with sale_2!)
        val seg1BytesAfter = transport.rawBytesFor(seg1Name)!!
        val dec1After = SyncCrypto.decryptEnvelope(key, seg1BytesAfter, expectedKeyVersion = 1)
        val sha1After = SyncCrypto.sha256Hex(dec1After.plaintext)
        assertEquals("Segment 1 content MUST NEVER change after reservation/lost response", sha1Before, sha1After)

        // Sale 2 MUST be uploaded in segment 2!
        val seg2Name = DriveProtocolCodec.logSegmentFileName("dev_A", 2L)
        assertNotNull("Sale 2 MUST be uploaded in segment 2 (not merged into reserved segment 1)", transport.rawBytesFor(seg2Name))
        val dec2 = SyncCrypto.decryptEnvelope(key, transport.rawBytesFor(seg2Name)!!, expectedKeyVersion = 1)
        assertTrue("Segment 2 must contain sale_2", String(dec2.plaintext).contains("sale_2"))
    }

    @Test
    fun item2_missingSegment_blocksSubsequentSegmentAndHoldsAppliedSeq() = runBlocking {
        val devA = createNode("dev_A", "جهاز A")
        val devB = createNode("dev_B", "جهاز B")
        val admin = seedStore(devA.db)
        devA.engine.createNewStore(token, storeId, "متجر الاختبار", syncPassword, actor = admin).getOrThrow()
        devB.engine.connectToExistingStore(token, syncPassword, InitialSyncChoice.USE_CLOUD).getOrThrow()

        // A uploads segment 1 (sale_1) and segment 2 (sale_2)
        makeCashSale(devA, admin, "sale_1", 1001L, qty = 1.0)
        devA.engine.syncNow(token).getOrThrow()
        makeCashSale(devA, admin, "sale_2", 1002L, qty = 2.0)
        devA.engine.syncNow(token).getOrThrow()

        val seg1Name = DriveProtocolCodec.logSegmentFileName("dev_A", 1L)
        // Hide segment 1 temporarily so B sees ONLY segment 2 (missing gap!)
        transport.hiddenFileNames.add(seg1Name)

        devB.engine.syncNow(token).getOrThrow()

        // MUST NOT apply segment 2 and MUST NOT advance appliedSeq[dev_A] past 0!
        assertNull("sale_2 MUST NOT be applied while segment 1 is missing", devB.db.saleDao().getSaleById("sale_2"))
        val appliedSeqA = devB.db.syncDao().getStateLong("${SyncEngine.KEY_APPLIED_SEQ_PREFIX}dev_A", 0L)
        assertEquals("appliedSeq for dev_A MUST stay at 0 while segment 1 is missing", 0L, appliedSeqA)

        // When segment 1 arrives later, BOTH sale_1 and sale_2 apply cleanly!
        transport.hiddenFileNames.remove(seg1Name)
        devB.engine.syncNow(token).getOrThrow()
        assertNotNull(devB.db.saleDao().getSaleById("sale_1"))
        assertNotNull(devB.db.saleDao().getSaleById("sale_2"))
        assertEquals(2L, devB.db.syncDao().getStateLong("${SyncEngine.KEY_APPLIED_SEQ_PREFIX}dev_A", 0L))
    }

    @Test
    fun item1_duplicateSegmentFileOnDrive_isNotAppliedOrCountedTwice() = runBlocking {
        val devA = createNode("dev_A", "جهاز A")
        val devB = createNode("dev_B", "جهاز B")
        val admin = seedStore(devA.db)
        devA.engine.createNewStore(token, storeId, "متجر الاختبار", syncPassword, actor = admin).getOrThrow()
        devB.engine.connectToExistingStore(token, syncPassword, InitialSyncChoice.USE_CLOUD).getOrThrow()

        makeCashSale(devA, admin, "sale_dup", 1001L, qty = 2.0)
        devA.engine.syncNow(token).getOrThrow()

        val seg1Name = DriveProtocolCodec.logSegmentFileName("dev_A", 1L)
        transport.duplicateFileOnDrive(seg1Name, "dup_copy_id_1")
        transport.duplicateFileOnDrive(seg1Name, "dup_copy_id_2")

        val report = devB.engine.syncNow(token).getOrThrow()
        assertEquals("Duplicate segment files must be deduplicated into 1 download", 1, report.segmentsDownloaded)
        assertEquals(98.0, devB.db.productDao().getProductById("p_rice")!!.currentStock, 0.001)
        assertEquals(5100.0, devB.db.accountDao().getAccountById("acc_cash")!!.balance, 0.01)
    }

    @Test
    fun item2_legacySegmentWithoutPreviousSeq_remainsBackwardsCompatible() = runBlocking {
        val devA = createNode("dev_A", "جهاز A")
        val devB = createNode("dev_B", "جهاز B")
        val admin = seedStore(devA.db)
        devA.engine.createNewStore(token, storeId, "متجر الاختبار", syncPassword, actor = admin).getOrThrow()
        devB.engine.connectToExistingStore(token, syncPassword, InitialSyncChoice.USE_CLOUD).getOrThrow()

        // Upload a legacy segment (previousSeq = null, seq = 5 — jumping over 1..4)
        val key = devA.keyStore.loadKey()!!
        val legacyLine = SyncLogLine(
            table = SyncTableRegistry.TABLE_CUSTOMERS,
            id = "c_legacy",
            op = "UPSERT",
            hlc = HybridLogicalClock("dev_A", { nowMs }).tick().encode(),
            deviceId = "dev_A",
            updatedAt = nowMs,
            payload = org.json.JSONObject().apply {
                put("id", "c_legacy")
                put("name", "عميل قديم")
                put("phone", "01099999999")
                put("balance", 0.0)
                put("updatedAt", nowMs)
                put("deviceId", "dev_A")
            }
        )
        val legacyEnc = SyncCrypto.encryptEnvelope(
            keyBytes = key,
            plaintext = legacyLine.toJsonLine().toByteArray(Charsets.UTF_8),
            keyVersion = 1,
            deviceId = "dev_A",
            seq = 5L,
            payloadType = "SEGMENT",
            previousSeq = null
        )
        val decLegacy = SyncCrypto.decryptEnvelope(key, legacyEnc, expectedKeyVersion = 1)
        assertNull("Legacy envelope must decode with null previousSeq", decLegacy.header.previousSeq)
        rawTransport.uploadFile(
            accessToken = token,
            name = DriveProtocolCodec.logSegmentFileName("dev_A", 5L),
            mimeType = DriveProtocolCodec.MIME_MSYNC,
            bytes = legacyEnc
        )

        val report = devB.engine.syncNow(token).getOrThrow()
        assertNull("Legacy segment must NOT trigger missing-segment warning", report.missingSegmentWarningAr)
        assertNotNull(devB.db.customerDao().getCustomerById("c_legacy"))
        assertEquals(5L, devB.db.syncDao().getStateLong("${SyncEngine.KEY_APPLIED_SEQ_PREFIX}dev_A", 0L))
    }

    @Test
    fun item2_persistentGap_resyncsFromSnapshotAfterSafetyBackup_preservingLocalOutbox() = runBlocking {
        val devA = createNode("dev_A", "جهاز A")
        val devB = createNode("dev_B", "جهاز B")
        val devC = createNode("dev_C", "جهاز C")
        val admin = seedStore(devA.db)
        devA.engine.createNewStore(token, storeId, "متجر الاختبار", syncPassword, actor = admin).getOrThrow()
        devB.engine.connectToExistingStore(token, syncPassword, InitialSyncChoice.USE_CLOUD).getOrThrow()
        devC.engine.connectToExistingStore(token, syncPassword, InitialSyncChoice.USE_CLOUD).getOrThrow()

        // A uploads seg 1, seg 2; C pulls both and creates a snapshot covering dev_A -> 2
        makeCashSale(devA, admin, "sale_a_1", 1001L, qty = 1.0)
        devA.engine.syncNow(token).getOrThrow()
        makeCashSale(devA, admin, "sale_a_2", 1002L, qty = 1.0)
        devA.engine.syncNow(token).getOrThrow()
        devC.engine.syncNow(token).getOrThrow()
        devC.engine.syncNow(token, forceSnapshotAndGc = true).getOrThrow()

        // A uploads seg 3
        makeCashSale(devA, admin, "sale_a_3", 1003L, qty = 1.0)
        devA.engine.syncNow(token).getOrThrow()

        // Hide seg 1 so B experiences a persistent missing segment before snapshot coverage (2)
        val seg1Name = DriveProtocolCodec.logSegmentFileName("dev_A", 1L)
        transport.hiddenFileNames.add(seg1Name)

        // B creates an un-uploaded local sale while offline
        makeCashSale(devB, admin, "sale_b_local", 2001L, qty = 3.0)
        assertTrue(devB.db.syncDao().countPendingOutbox() > 0)

        var safetyBackupCount = 0
        val bEngineWithThreshold = SyncEngine(
            db = devB.db,
            transport = transport,
            keyStore = devB.keyStore,
            deviceIdProvider = { "dev_B" },
            deviceNameProvider = { "جهاز B" },
            deviceIndexProvider = { devB.index },
            onDeviceIndexAssigned = { devB.index = it },
            registeredAtProvider = { devB.registeredAt },
            onRegisteredAtAssigned = { devB.registeredAt = it },
            clock = { nowMs },
            retryBaseDelayMs = 1L,
            snapshotIntervalSegments = 200,
            gapRetryThreshold = 2
        )

        // Attempt 1: blocks and warns, does NOT resync yet
        val r1 = bEngineWithThreshold.syncNow(
            accessToken = token,
            createSafetyBackup = {
                safetyBackupCount++
                "/backups/safety_$safetyBackupCount.json"
            }
        ).getOrThrow()
        assertNotNull(r1.missingSegmentWarningAr)
        assertEquals(0, safetyBackupCount)
        assertNull(devB.db.saleDao().getSaleById("sale_a_3"))

        // Create a brand-new UN-UPLOADED local sale right before Attempt 2 triggers snapshot resync!
        makeCashSale(devB, admin, "sale_b_unuploaded", 2002L, qty = 2.0)
        assertTrue(devB.db.syncDao().countPendingOutbox() > 0)

        // Attempt 2: reaches threshold, takes safety backup, resyncs from snapshot covering dev_A -> 2,
        // applies post-snapshot seg 3, preserves BOTH sale_b_local (uploaded) AND sale_b_unuploaded (pending outbox)!
        val r2 = bEngineWithThreshold.syncNow(
            accessToken = token,
            createSafetyBackup = {
                safetyBackupCount++
                "/backups/safety_$safetyBackupCount.json"
            }
        ).getOrThrow()
        assertEquals("Safety backup MUST run before snapshot resync", 1, safetyBackupCount)
        assertNotNull(r2.missingSegmentWarningAr)
        assertNotNull("sale_a_1 from snapshot must exist on B", devB.db.saleDao().getSaleById("sale_a_1"))
        assertNotNull("sale_a_2 from snapshot must exist on B", devB.db.saleDao().getSaleById("sale_a_2"))
        assertNotNull("sale_a_3 post-snapshot delta must exist on B", devB.db.saleDao().getSaleById("sale_a_3"))
        assertNotNull("Uploaded local sale_b_local MUST be preserved", devB.db.saleDao().getSaleById("sale_b_local"))
        assertNotNull("Un-uploaded local sale_b_unuploaded MUST be preserved", devB.db.saleDao().getSaleById("sale_b_unuploaded"))

        // Alert must remain unresolved so the user clearly sees what happened
        val alerts = devB.db.syncDao().getUnresolvedConflicts()
            .filter { it.type == SyncConflictEntity.TYPE_MISSING_SYNC_SEGMENT }
        assertTrue("Expected unresolved MISSING_SYNC_SEGMENT alert after snapshot resync", alerts.isNotEmpty())

        // Verify A receives BOTH of B's preserved local sales!
        devA.engine.syncNow(token).getOrThrow()
        assertNotNull("sale_b_local must be visible on A", devA.db.saleDao().getSaleById("sale_b_local"))
        assertNotNull("sale_b_unuploaded must have been pushed by B after resync", devA.db.saleDao().getSaleById("sale_b_unuploaded"))
    }

    @Test
    fun item2_intentionalGapAfterReconnect_isNotTreatedAsError() = runBlocking {
        val devA = createNode("dev_A", "جهاز A")
        val devB = createNode("dev_B", "جهاز B")
        val admin = seedStore(devA.db)
        devA.engine.createNewStore(token, storeId, "متجر الاختبار", syncPassword, actor = admin).getOrThrow()
        devB.engine.connectToExistingStore(token, syncPassword, InitialSyncChoice.USE_CLOUD).getOrThrow()

        // A uploads seg 1, B receives seg 1
        makeCashSale(devA, admin, "sale_a_1", 1001L, qty = 1.0)
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()
        assertEquals(1L, devB.db.syncDao().getStateLong("${SyncEngine.KEY_APPLIED_SEQ_PREFIX}dev_A", 0L))

        // Simulate A having reconnected at seq=5 (e.g. from higher peer state) where 2..5 do not exist
        val key = devA.keyStore.loadKey()!!
        val existingMeta = devA.engine.fetchStoreMeta(token).getOrThrow()!!
        val fakeBState = RemoteDeviceState(
            deviceId = "dev_C_ghost",
            deviceName = "Ghost",
            deviceIndex = 5,
            lastAppliedSeqByDevice = mapOf("dev_A" to 5L),
            lastUploadedSeq = 0L,
            lastSeenAt = nowMs,
            keyVersion = existingMeta.keyVersion
        )
        rawTransport.uploadFile(
            accessToken = token,
            name = DriveProtocolCodec.deviceStateFileName("dev_C_ghost"),
            mimeType = DriveProtocolCodec.MIME_MSYNC,
            bytes = SyncCrypto.encryptEnvelope(
                keyBytes = key,
                plaintext = DriveProtocolCodec.encodeRemoteDeviceState(fakeBState),
                keyVersion = existingMeta.keyVersion,
                deviceId = "dev_C_ghost",
                seq = 0L,
                payloadType = "DEVICE_STATE"
            )
        )

        // A resets local counter & reconnects -> jumps to resumeSegmentSeq=5 and publishes reconnectBaseSeq=5
        devA.db.syncDao().putStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 0L)
        devA.keyStore.clear()
        devA.engine.connectToExistingStore(
            accessToken = token,
            syncPassword = syncPassword,
            initialChoice = InitialSyncChoice.USE_CLOUD,
            createSafetyBackup = { "/backups/reconn.json" },
            actor = admin
        ).getOrThrow()

        // A creates sale_after_reconn -> uploaded as seq 6 with prevSeq = 5
        makeCashSale(devA, admin, "sale_after_reconn", 1002L, qty = 1.0)
        devA.engine.syncNow(token).getOrThrow()

        val seg6Bytes = transport.rawBytesFor(DriveProtocolCodec.logSegmentFileName("dev_A", 6L))!!
        val dec6 = SyncCrypto.decryptEnvelope(key, seg6Bytes, expectedKeyVersion = 1)
        assertEquals(5L, dec6.header.previousSeq)

        // B syncs: MUST NOT treat intentional reconnect gap (2..5) as an error!
        val reportB = devB.engine.syncNow(token).getOrThrow()
        assertNull("Intentional reconnect gap must NOT emit missing-segment error", reportB.missingSegmentWarningAr)
        assertNotNull("sale_after_reconn must apply cleanly on B", devB.db.saleDao().getSaleById("sale_after_reconn"))
        assertTrue(
            devB.db.syncDao().getUnresolvedConflicts().none { it.type == SyncConflictEntity.TYPE_MISSING_SYNC_SEGMENT }
        )
    }

    @Test
    fun item3_deviceParityComparator_gatesOnSyncStatus_reportsDetailedDiffsWithoutAutoFix() = runBlocking {
        val devA = createNode("dev_A", "جهاز A")
        val devB = createNode("dev_B", "جهاز B")
        val admin = seedStore(devA.db)
        devA.engine.createNewStore(token, storeId, "متجر الاختبار", syncPassword, actor = admin).getOrThrow()
        devB.engine.connectToExistingStore(token, syncPassword, InitialSyncChoice.USE_CLOUD).getOrThrow()

        // A makes a credit sale, return, and customer collection
        makeCashSale(devA, admin, "sale_cash", 1001L, qty = 2.0) // 100
        nowMs += 1_000L
        devA.repo.createSale(
            sale = SaleEntity(
                id = "sale_credit",
                invoiceNumber = 1002L,
                customerId = "c_ali",
                customerName = "علي",
                totalAmount = 200.0,
                finalAmount = 200.0,
                paidAmount = 0.0,
                paidAtSale = 0.0,
                remainingAmount = 200.0,
                accountId = null,
                paymentMethod = "آجل",
                userId = admin.id,
                createdAt = nowMs
            ),
            items = listOf(
                SaleItemEntity(
                    id = "si_credit",
                    saleId = "sale_credit",
                    productId = "p_rice",
                    productName = "أرز",
                    quantity = 4.0,
                    unitPrice = 50.0,
                    buyCost = 20.0,
                    subtotal = 200.0
                )
            ),
            currentUser = admin
        )
        nowMs += 1_000L
        devA.repo.createSaleReturn(
            saleId = "sale_cash",
            itemsToReturn = listOf(
                ReturnItemEntity(
                    id = "ri_1",
                    returnId = "ret_1",
                    productId = "p_rice",
                    productName = "أرز",
                    quantity = 1.0,
                    unitPrice = 50.0,
                    subtotal = 50.0
                )
            ),
            reason = "عميل غيّر رأيه",
            refundAccountId = "acc_cash",
            currentUser = admin
        )
        nowMs += 1_000L
        devA.repo.recordCustomerPaymentWithReceipt(
            customerId = "c_ali",
            amount = 75.0,
            accountId = "acc_cash",
            notes = "دفعة",
            currentUser = admin,
            paymentDate = nowMs
        )

        // Before A pushes, comparison MUST be SYNCING ("لسه بيتزامن")
        val syncingComps = devA.engine.fetchDeviceParityComparisons(token).getOrThrow()
        assertEquals(1, syncingComps.size)
        assertEquals(ParityStatus.SYNCING, syncingComps[0].status)
        assertEquals("لسه بيتزامن", syncingComps[0].statusLabelAr)

        // A pushes, B pulls & publishes its own state -> both caught up
        devA.engine.syncNow(token).getOrThrow()
        // Before B pulls, still SYNCING
        val stillSyncing = devB.engine.fetchDeviceParityComparisons(token).getOrThrow()
        assertEquals(ParityStatus.SYNCING, stillSyncing[0].status)

        devB.engine.syncNow(token).getOrThrow()
        // Now BOTH have exchanged all files and have 0 pending outbox -> MATCHED!
        val matchedB = devB.engine.fetchDeviceParityComparisons(token).getOrThrow()
        assertEquals(ParityStatus.MATCHED, matchedB[0].status)
        assertEquals("متطابق", matchedB[0].statusLabelAr)
        val sumA = devA.engine.computeLocalParitySummary()
        assertEquals(2, sumA.salesCount)
        assertEquals(300.0, sumA.salesTotal, 0.01)
        assertEquals(1, sumA.returnsCount)
        assertEquals(50.0, sumA.returnsTotal, 0.01)
        assertEquals(1, sumA.collectionsCount)
        assertEquals(75.0, sumA.collectionsTotal, 0.01)

        // Introduce a silent local corruption on B (no outbox entry) and verify MISMATCH with NO auto-fix
        devB.db.syncDao().setApplyingRemote(true)
        try {
            devB.db.openHelper.writableDatabase.execSQL("UPDATE products SET currentStock = 777.0 WHERE id = 'p_rice'")
            devB.db.openHelper.writableDatabase.execSQL("UPDATE customers SET balance = 999.0 WHERE id = 'c_ali'")
        } finally {
            devB.db.syncDao().setApplyingRemote(false)
        }
        val mismatchB = devB.engine.fetchDeviceParityComparisons(token).getOrThrow()
        assertEquals(ParityStatus.MISMATCH, mismatchB[0].status)
        assertEquals(1, mismatchB[0].productDiffs.size)
        assertEquals(1, mismatchB[0].customerDiffs.size)
        // Must NOT auto-correct!
        assertEquals(777.0, devB.db.productDao().getProductById("p_rice")!!.currentStock, 0.001)
        assertEquals(999.0, devB.db.customerDao().getCustomerById("c_ali")!!.balance, 0.01)
    }

    @Test
    fun item4_threeDeviceSimulation_offlineLostResponseDelayedAndDuplicate_allSummariesMatch() = runBlocking {
        val devA = createNode("dev_A", "جهاز A")
        val devB = createNode("dev_B", "جهاز B")
        val devC = createNode("dev_C", "جهاز C")
        val admin = seedStore(devA.db)

        devA.engine.createNewStore(token, storeId, "متجر الاختبار", syncPassword, actor = admin).getOrThrow()
        devB.engine.connectToExistingStore(token, syncPassword, InitialSyncChoice.USE_CLOUD).getOrThrow()
        devC.engine.connectToExistingStore(token, syncPassword, InitialSyncChoice.USE_CLOUD).getOrThrow()

        // Step 1: Offline edits on all 3 devices
        makeCashSale(devA, admin, "sim_a1", 1001L, qty = 2.0)
        makeCashSale(devB, admin, "sim_b1", 2001L, qty = 3.0)
        makeCashSale(devC, admin, "sim_c1", 3001L, qty = 1.0)

        // Step 2: Cut connection / lost response during A's upload of segment 1
        val segA1 = DriveProtocolCodec.logSegmentFileName("dev_A", 1L)
        val lostOnceTransport = object : DriveSyncTransport by transport {
            var crashed = false
            override suspend fun uploadFile(
                accessToken: String,
                name: String,
                mimeType: String,
                bytes: ByteArray,
                existingFileId: String?,
                appProperties: Map<String, String>
            ): DriveSyncFile {
                if (name == segA1 && !crashed) {
                    crashed = true
                    rawTransport.uploadFile(accessToken, name, mimeType, bytes, existingFileId, appProperties)
                    throw DriveApiException(400, "Simulated lost response on segA1")
                }
                return transport.uploadFile(accessToken, name, mimeType, bytes, existingFileId, appProperties)
            }
        }
        val crashingA = SyncEngine(
            db = devA.db,
            transport = lostOnceTransport,
            keyStore = devA.keyStore,
            deviceIdProvider = { "dev_A" },
            deviceNameProvider = { "جهاز A" },
            deviceIndexProvider = { devA.index },
            onDeviceIndexAssigned = { devA.index = it },
            registeredAtProvider = { devA.registeredAt },
            onRegisteredAtAssigned = { devA.registeredAt = it },
            clock = { nowMs },
            retryBaseDelayMs = 1L,
            snapshotIntervalSegments = 200
        )
        assertTrue(crashingA.syncNow(token).isFailure)

        // A adds another offline sale AFTER the lost response, then syncs normally
        makeCashSale(devA, admin, "sim_a2", 1002L, qty = 4.0)
        devA.engine.syncNow(token).getOrThrow()

        // Step 3: Duplicate segA1 on Drive AND delay segA1 so B sees segA2 out-of-order first
        transport.duplicateFileOnDrive(segA1, "sim_dup_a1")
        transport.hiddenFileNames.add(segA1)

        // B syncs while segA1 is delayed -> B pushes sim_b1, holds A's seq at 0
        val bDelayedReport = devB.engine.syncNow(token).getOrThrow()
        assertNotNull(bDelayedReport.missingSegmentWarningAr)
        assertNull(devB.db.saleDao().getSaleById("sim_a2"))

        // C pushes sim_c1 while segA1 is delayed
        devC.engine.syncNow(token).getOrThrow()

        // Step 4: Delayed segA1 finally becomes visible; converge all 3 devices (2 rounds)
        transport.hiddenFileNames.remove(segA1)
        repeat(2) {
            devA.engine.syncNow(token).getOrThrow()
            devB.engine.syncNow(token).getOrThrow()
            devC.engine.syncNow(token).getOrThrow()
        }

        // Assert ALL 3 summaries match identically!
        val sumA = devA.engine.computeLocalParitySummary()
        val sumB = devB.engine.computeLocalParitySummary()
        val sumC = devC.engine.computeLocalParitySummary()

        assertEquals(4, sumA.salesCount)
        assertEquals(500.0, sumA.salesTotal, 0.01) // (2+3+1+4)*50 = 500
        assertEquals(sumA.copy(generatedAt = 0L), sumB.copy(generatedAt = 0L))
        assertEquals(sumA.copy(generatedAt = 0L), sumC.copy(generatedAt = 0L))

        val compA = devA.engine.fetchDeviceParityComparisons(token).getOrThrow()
        assertEquals(2, compA.size)
        assertTrue("All peers compared from A must be MATCHED: $compA", compA.all { it.status == ParityStatus.MATCHED })
    }
}
