package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.*
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.ui.screens.presentSyncConflict
import com.example.util.EntityJsonCodec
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

/**
 * اختبارات:
 * 1) فشل قراءة سطر داخل ملف مزامنة (segment أو snapshot): يُسجّل في SyncLogStore، يعرض تنبيهاً، ولا يعتبر الملف مستلماً بالكامل.
 * 2) إزالة جهاز من قِبل المدير: يُخرجه من شرط التنظيف (GC)، يمنع عودته الصامتة، ويلزمه الانضمام من جديد مع الحفاظ على بياناته المحلية.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SyncLineFailureAndDeviceRemovalTest {

    private lateinit var app: MatgariApp
    private lateinit var transport: InMemoryDriveSyncTransport
    private val openDbs = mutableListOf<AppDatabase>()

    private val storeId = "store_line_fail_and_removal"
    private val syncPassword = "Matgari#SyncSafety!2026"
    private val token = "drive_access_token_valid"
    private var nowMs = 1_760_700_000_000L

    private data class DeviceNode(
        val id: String,
        val name: String,
        var index: Int,
        var registeredAt: Long,
        val db: AppDatabase,
        val keyStore: SyncKeyStore,
        val logStore: SyncLogStore,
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
        val ksPrefsName = "ks_slfr_${id}_${UUID.randomUUID()}"
        val logPrefsName = "log_slfr_${id}_${UUID.randomUUID()}"
        app.getSharedPreferences(ksPrefsName, Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences(logPrefsName, Context.MODE_PRIVATE).edit().clear().commit()
        val ks = SyncKeyStore(app, ksPrefsName)
        val logStore = SyncLogStore(
            prefs = app.getSharedPreferences(logPrefsName, Context.MODE_PRIVATE),
            clock = { nowMs }
        )
        var currentIndex = 0
        var currentRegAt = 0L
        var nodeRef: DeviceNode? = null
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
            logStore = logStore,
            clock = { nowMs },
            retryBaseDelayMs = 1L
        )
        runBlocking { db.syncDao().setDeviceId(id) }
        return DeviceNode(id, name, currentIndex, currentRegAt, db, ks, logStore, engine).also {
            nodeRef = it
        }
    }

    private suspend fun createUser(db: AppDatabase, id: String, role: UserRole): UserEntity {
        val salt = SecurityUtils.generateSalt()
        val hash = SecurityUtils.hashPin("7531", salt)
        val user = UserEntity(
            id = id,
            username = id,
            fullName = if (role == UserRole.ADMIN) "المدير" else "موظف",
            role = role.name,
            pinCode = "",
            pinHash = hash,
            pinSalt = salt,
            mustChangePin = false,
            isActive = true,
            permissions = Permissions.getAllPermissions().joinToString(",")
        )
        db.userDao().insertUser(user)
        return user
    }

    private suspend fun setupTwoSyncedPeers(): Triple<DeviceNode, DeviceNode, UserEntity> {
        val devA = createNode("dev_A", "جهاز المدير")
        val devB = createNode("dev_B", "جهاز الكاشير")
        val admin = createUser(devA.db, "user_admin", UserRole.ADMIN)
        devA.db.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1, storeName = "متجر الاختبار"))
        devA.db.categoryDao().insertCategory(CategoryEntity(id = "cat_1", name = "عام"))
        devA.db.productDao().insertProduct(
            ProductEntity(id = "prod_1", name = "منتج أساسي", categoryId = "cat_1", buyPrice = 10.0, sellPrice = 20.0, currentStock = 5.0)
        )

        devA.engine.createNewStore(token, storeId, "متجر الاختبار", syncPassword, admin).getOrThrow()
        nowMs += 1_000L
        assertTrue(devB.engine.connectToExistingStore(token, syncPassword).getOrThrow() is ConnectToStoreResult.Connected)
        return Triple(devA, devB, admin)
    }

    @Test
    fun corruptLineInSegment_logsToSyncLogStore_raisesAlert_andDoesNotMarkFileReceived() = runBlocking {
        val (devA, devB, _) = setupTwoSyncedPeers()
        val keyBytes = devB.keyStore.loadKey()!!
        val meta = devA.engine.fetchStoreMeta(token).getOrThrow()!!
        val hlc1 = HlcTimestamp(nowMs + 100, 1, devB.id).encode()
        val hlc2 = HlcTimestamp(nowMs + 200, 1, devB.id).encode()

        val validLine1 = SyncLogLine(
            table = SyncTableRegistry.TABLE_CATEGORIES,
            id = "cat_good_1",
            op = "UPSERT",
            hlc = hlc1,
            deviceId = devB.id,
            updatedAt = nowMs + 100,
            payload = EntityJsonCodec.encodeCategory(CategoryEntity(id = "cat_good_1", name = "فئة سليمة 1"))
        ).toJsonLine()
        val corruptLine = "{not_valid_json_missing_fields"
        val validLine2 = SyncLogLine(
            table = SyncTableRegistry.TABLE_CATEGORIES,
            id = "cat_good_2",
            op = "UPSERT",
            hlc = hlc2,
            deviceId = devB.id,
            updatedAt = nowMs + 200,
            payload = EntityJsonCodec.encodeCategory(CategoryEntity(id = "cat_good_2", name = "فئة سليمة 2"))
        ).toJsonLine()

        val seg1Name = DriveProtocolCodec.logSegmentFileName(devB.id, 1L)
        val seg1Plain = listOf(validLine1, corruptLine, validLine2).joinToString("\n").toByteArray(Charsets.UTF_8)
        val seg1Enc = SyncCrypto.encryptEnvelope(keyBytes, seg1Plain, meta.keyVersion, devB.id, 1L, "SEGMENT")
        val seg1File = transport.uploadFile(token, seg1Name, DriveProtocolCodec.MIME_MSYNC, seg1Enc)

        // Upload a valid segment 2 behind segment 1 to ensure devB is blocked and seq 2 isn't applied out of order
        val seg2Name = DriveProtocolCodec.logSegmentFileName(devB.id, 2L)
        val seg2Line = SyncLogLine(
            table = SyncTableRegistry.TABLE_CATEGORIES,
            id = "cat_later_seg2",
            op = "UPSERT",
            hlc = HlcTimestamp(nowMs + 300, 1, devB.id).encode(),
            deviceId = devB.id,
            updatedAt = nowMs + 300,
            payload = EntityJsonCodec.encodeCategory(CategoryEntity(id = "cat_later_seg2", name = "فئة لاحقة"))
        ).toJsonLine()
        val seg2Enc = SyncCrypto.encryptEnvelope(keyBytes, seg2Line.toByteArray(Charsets.UTF_8), meta.keyVersion, devB.id, 2L, "SEGMENT")
        transport.uploadFile(token, seg2Name, DriveProtocolCodec.MIME_MSYNC, seg2Enc)

        val report = devA.engine.syncNow(token).getOrThrow()

        assertEquals(1, report.corruptFilesSkipped)
        assertEquals(1, report.failedLinesCount)
        assertNotNull(report.corruptSegmentWarningAr)
        assertTrue(report.corruptSegmentWarningAr!!.contains(seg1Name))

        // Logged in SyncLogStore with line number & filename
        val logEntries = devA.logStore.getEntries()
        val lineErrLog = logEntries.firstOrNull { it.operation == "line_parse_failed" }
        assertNotNull("Expected line_parse_failed entry in SyncLogStore", lineErrLog)
        assertTrue(lineErrLog!!.result.contains(seg1Name))
        assertTrue(lineErrLog.result.contains("السطر 2"))

        // Visible critical alert created in sync_conflicts
        val conflictId = "${SyncConflictEntity.TYPE_CORRUPT_SYNC_SEGMENT}:$seg1Name"
        val conflict = devA.db.syncDao().getConflictById(conflictId)
        assertNotNull("Expected CORRUPT_SYNC_SEGMENT alert", conflict)
        assertFalse(conflict!!.resolved)
        assertTrue(presentSyncConflict(conflict).isCritical)

        // File NOT considered received: applied_seq_dev_B stays 0, neither seg1 nor seg2 applied
        assertEquals(0L, devA.db.syncDao().getStateLong("${SyncEngine.KEY_APPLIED_SEQ_PREFIX}${devB.id}", 0L))
        assertNull(devA.db.categoryDao().getCategoryById("cat_good_1"))
        assertNull(devA.db.categoryDao().getCategoryById("cat_later_seg2"))

        // Once seg1 is repaired, syncing applies seg1 & seg2 and resolves the alert
        val repairedPlain = listOf(validLine1, validLine2).joinToString("\n").toByteArray(Charsets.UTF_8)
        val repairedEnc = SyncCrypto.encryptEnvelope(keyBytes, repairedPlain, meta.keyVersion, devB.id, 1L, "SEGMENT")
        transport.uploadFile(token, seg1Name, DriveProtocolCodec.MIME_MSYNC, repairedEnc, existingFileId = seg1File.id)

        val retryReport = devA.engine.syncNow(token).getOrThrow()
        assertEquals(0, retryReport.corruptFilesSkipped)
        assertEquals(0, retryReport.failedLinesCount)
        assertEquals(2L, devA.db.syncDao().getStateLong("${SyncEngine.KEY_APPLIED_SEQ_PREFIX}${devB.id}", 0L))
        assertNotNull(devA.db.categoryDao().getCategoryById("cat_good_1"))
        assertNotNull(devA.db.categoryDao().getCategoryById("cat_later_seg2"))
        assertTrue(devA.db.syncDao().getConflictById(conflictId)!!.resolved)
    }

    @Test
    fun corruptLineInSnapshot_onJoin_logsToSyncLogStore_raisesAlert_andFailsJoin() = runBlocking {
        val devA = createNode("dev_snap_A", "جهاز A")
        val devB = createNode("dev_snap_B", "جهاز B")
        val admin = createUser(devA.db, "user_admin", UserRole.ADMIN)
        devA.db.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1, storeName = "متجر الاختبار"))
        devA.db.categoryDao().insertCategory(CategoryEntity(id = "cat_1", name = "عام"))
        val meta = devA.engine.createNewStore(token, storeId, "متجر الاختبار", syncPassword, admin).getOrThrow()

        // Corrupt a line inside the snapshot on Drive
        val snapId = meta.latestSnapshotFileId!!
        val keyBytes = devA.keyStore.loadKey()!!
        val snapDec = SyncCrypto.decryptEnvelope(keyBytes, transport.downloadFile(token, snapId), meta.keyVersion)
        val tamperedPlain = (String(snapDec.plaintext, Charsets.UTF_8) + "\n{broken_snapshot_line").toByteArray(Charsets.UTF_8)
        val tamperedEnc = SyncCrypto.encryptEnvelope(keyBytes, tamperedPlain, meta.keyVersion, devA.id, 0L, "SNAPSHOT")
        transport.uploadFile(
            token,
            DriveProtocolCodec.snapshotFileName(meta.latestSnapshotTime),
            DriveProtocolCodec.MIME_MSYNC,
            tamperedEnc,
            existingFileId = snapId
        )

        val joinRes = devB.engine.connectToExistingStore(token, syncPassword)
        assertTrue("Join must fail when snapshot contains a corrupt line", joinRes.isFailure)
        assertTrue(joinRes.exceptionOrNull()?.message.orEmpty().contains("CORRUPT_SEGMENT"))

        val logErr = devB.logStore.getEntries().firstOrNull { it.operation == "line_parse_failed" }
        assertNotNull("Expected line_parse_failed in joining device SyncLogStore", logErr)

        val conflicts = devB.db.syncDao().getUnresolvedConflicts()
        assertTrue(conflicts.any { it.type == SyncConflictEntity.TYPE_CORRUPT_SYNC_SEGMENT })
        assertNull("Local DB must remain clean after rejected corrupt snapshot", devB.db.categoryDao().getCategoryById("cat_1"))
    }

    @Test
    fun adminRemoveDevice_excludesFromGc_blocksSync_andRequiresRejoin() = runBlocking {
        val (devA, devB, admin) = setupTwoSyncedPeers()
        val staff = createUser(devA.db, "user_staff", UserRole.SALES)

        // Device A uploads a change (log_dev_A_00000001.msync) that Device B has NOT pulled yet
        nowMs += 1_000L
        devA.db.categoryDao().insertCategory(CategoryEntity(id = "cat_gc_test", name = "فئة اختبار التنظيف"))
        val preRemoveReport = devA.engine.syncNow(token, forceSnapshotAndGc = true).getOrThrow()
        assertEquals(
            "Segment must NOT be GC'd while active peer devB hasn't confirmed it",
            0,
            preRemoveReport.segmentsGarbageCollected
        )
        val logFilesBefore = transport.listFiles(token, DriveProtocolCodec.LOG_SEGMENT_PREFIX).files
        assertTrue("Expected at least 1 log segment from devA before removal", logFilesBefore.isNotEmpty())

        // Non-admin cannot remove device
        val nonAdminRes = devA.engine.removeDevice(token, devB.id, staff)
        assertTrue(nonAdminRes.isFailure)
        assertTrue(nonAdminRes.exceptionOrNull() is SecurityException)

        // Admin cannot remove self via removeDevice
        val selfRes = devA.engine.removeDevice(token, devA.id, admin)
        assertTrue(selfRes.isFailure)

        // Admin removes devB
        val removeRes = devA.engine.removeDevice(token, devB.id, admin).getOrThrow()
        assertFalse(removeRes.devices.any { it.deviceId == devB.id })
        assertTrue(devB.id in removeRes.removedDevices)
        assertNull(
            "device_dev_B.json should be deleted from Drive",
            transport.listFiles(token, DriveProtocolCodec.deviceStateFileName(devB.id)).files.firstOrNull()
        )
        assertTrue(devA.logStore.getEntries().any { it.operation == "remove_device" })

        // Simulate stale device_dev_B.json reappearing — devA must NOT re-add devB!
        val devBKey = devB.keyStore.loadKey()!!
        val staleStateBytes = SyncCrypto.encryptEnvelope(
            keyBytes = devBKey,
            plaintext = DriveProtocolCodec.encodeRemoteDeviceState(
                RemoteDeviceState(deviceId = devB.id, deviceName = devB.name, deviceIndex = devB.index, lastSeenAt = nowMs)
            ),
            keyVersion = removeRes.keyVersion,
            deviceId = devB.id,
            seq = 0L,
            payloadType = "DEVICE_STATE"
        )
        transport.uploadFile(token, DriveProtocolCodec.deviceStateFileName(devB.id), DriveProtocolCodec.MIME_MSYNC, staleStateBytes)

        // Now GC succeeds without waiting for removed devB!
        nowMs += 1_000L
        val postRemoveReport = devA.engine.syncNow(token, forceSnapshotAndGc = true).getOrThrow()
        assertTrue("Expected old segments to be GC'd after devB removal", postRemoveReport.segmentsGarbageCollected >= 1)
        assertFalse(
            "Removed devB must NOT be silently re-added from stale state file",
            postRemoveReport.storeMeta!!.devices.any { it.deviceId == devB.id }
        )

        // Device B makes an offline local change and tries to syncNow — must be rejected without losing local data!
        nowMs += 1_000L
        devB.db.categoryDao().insertCategory(CategoryEntity(id = "cat_devB_local", name = "بيانات محلية على B"))
        val blockedSync = devB.engine.syncNow(token)
        assertTrue("Removed device must be blocked from syncNow", blockedSync.isFailure)
        assertTrue(
            blockedSync.exceptionOrNull()?.message.orEmpty().contains("DEVICE_REMOVED_REJOIN_REQUIRED")
        )
        assertNotNull("Local data on removed device must remain intact", devB.db.categoryDao().getCategoryById("cat_devB_local"))
        assertNull("Removed device must NOT push its local change to A", devA.db.categoryDao().getCategoryById("cat_devB_local"))

        // Explicit rejoin via connectToExistingStore succeeds and clears removedDevices entry
        nowMs += 1_000L
        val rejoinRes = devB.engine.connectToExistingStore(
            accessToken = token,
            syncPassword = syncPassword,
            initialChoice = InitialSyncChoice.USE_CLOUD
        ).getOrThrow()
        assertTrue(rejoinRes is ConnectToStoreResult.Connected)
        val afterRejoinMeta = (rejoinRes as ConnectToStoreResult.Connected).report.storeMeta!!
        assertTrue(afterRejoinMeta.devices.any { it.deviceId == devB.id })
        assertFalse(devB.id in afterRejoinMeta.removedDevices)

        // After rejoining, normal sync works again
        assertTrue(devB.engine.syncNow(token).isSuccess)
        assertNotNull(devB.db.categoryDao().getCategoryById("cat_gc_test"))
    }

    @Test
    fun storeMetaCodec_roundTripsRemovedDevices_andDefaultsEmptyForLegacyJson() {
        val meta = CloudStoreMeta(
            storeId = "s1",
            name = "متجر",
            createdAt = 100L,
            devices = listOf(CloudDevice(deviceId = "d1", name = "جهاز 1", lastSeenAt = 200L)),
            removedDevices = mapOf("d2" to 300L, "d3" to 400L)
        )
        val decoded = DriveProtocolCodec.decodeStoreMeta(DriveProtocolCodec.encodeStoreMeta(meta))
        assertEquals(mapOf("d2" to 300L, "d3" to 400L), decoded.removedDevices)

        val legacyJson = """{"storeId":"s1","name":"قديم","createdAt":10,"protocolVersion":4,"schemaVersion":3,"devices":[]}"""
        val decodedLegacy = DriveProtocolCodec.decodeStoreMeta(legacyJson.toByteArray(Charsets.UTF_8))
        assertTrue(decodedLegacy.removedDevices.isEmpty())
    }
}
