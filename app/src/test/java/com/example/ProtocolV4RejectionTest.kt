package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.CloudStoreMeta
import com.example.cloud.DriveProtocolCodec
import com.example.cloud.HybridLogicalClock
import com.example.cloud.InMemoryDriveSyncTransport
import com.example.cloud.RemoteDeviceState
import com.example.cloud.RemoteStoreInspection
import com.example.cloud.SyncCrypto
import com.example.cloud.SyncEngine
import com.example.cloud.SyncKeyStore
import com.example.cloud.SyncLogLine
import com.example.cloud.UnsupportedProtocolVersionException
import com.example.cloud.translateAuthThrowable
import com.example.data.local.AppDatabase
import com.example.data.model.CategoryEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

/**
 * اختبارات رفع CURRENT_PROTOCOL_VERSION إلى 4 وتبادل/فحص الإصدار عبر Google Drive:
 * الجهاز الأقدم يُرفض برسالة «حدّث التطبيق» دون تطبيق أو رفع أي بيانات ودون فقدان بياناته المحلية.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ProtocolV4RejectionTest {

    private lateinit var app: MatgariApp
    private val openDbs = mutableListOf<AppDatabase>()
    private val tempFiles = mutableListOf<File>()
    private var nowMs = 1_766_000_000_000L

    private val driveToken = "proto_v4_test_token"
    private val syncPassword = "Matgari#ProtoV4!2026"

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        openDbs.forEach { runCatching { it.close() } }
        openDbs.clear()
        tempFiles.forEach { runCatching { it.delete() } }
        tempFiles.clear()
    }

    private fun newDb(): AppDatabase {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        openDbs.add(db)
        return db
    }

    private fun newKeyStore(tag: String): SyncKeyStore {
        val name = "ks_p4_${tag}_${UUID.randomUUID()}"
        app.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        return SyncKeyStore(app, name)
    }

    @Test
    fun currentProtocolVersion_isFour() {
        assertEquals(4, CloudStoreMeta.CURRENT_PROTOCOL_VERSION)
    }

    @Test
    fun drive_olderDeviceV3_rejectedOnConnectAndSyncNow_withoutApplyingUploadingOrLosingData() = runBlocking {
        val transport = InMemoryDriveSyncTransport(nowProvider = { nowMs })
        val dbV4 = newDb()
        val dbOldConnect = newDb()
        val dbOldActive = newDb()
        val ksV4 = newKeyStore("v4")
        val ksOldConnect = newKeyStore("old_conn")
        val ksOldActive = newKeyStore("old_active")

        val engineV4 = SyncEngine(
            db = dbV4,
            transport = transport,
            keyStore = ksV4,
            deviceIdProvider = { "dev_drive_v4" },
            deviceNameProvider = { "جهاز أحدث P4" },
            maxSupportedProtocolVersion = CloudStoreMeta.CURRENT_PROTOCOL_VERSION,
            clock = { nowMs }
        )
        dbV4.categoryDao().insertCategory(CategoryEntity(id = "cat_from_v4", name = "تصنيف v4"))
        val meta = engineV4.createNewStore(driveToken, "store_p4_drive", "متجر P4", syncPassword).getOrThrow()
        assertEquals(4, meta.protocolVersion)
        assertEquals(4, meta.devices.first().protocolVersion)

        // 1) Older device (supports up to P3) trying to connect to a P4 store
        dbOldConnect.categoryDao().insertCategory(CategoryEntity(id = "cat_local_safe_conn", name = "بيانات محلية آمنة"))
        val engineOldConnect = SyncEngine(
            db = dbOldConnect,
            transport = transport,
            keyStore = ksOldConnect,
            deviceIdProvider = { "dev_drive_old_conn" },
            deviceNameProvider = { "جهاز أقدم P3" },
            maxSupportedProtocolVersion = 3,
            clock = { nowMs }
        )

        val inspection = engineOldConnect.inspectRemoteStore(driveToken).getOrThrow()
        assertTrue(inspection is RemoteStoreInspection.NewerProtocolStore)
        val newer = inspection as RemoteStoreInspection.NewerProtocolStore
        assertEquals(4, newer.remoteProtocolVersion)
        assertEquals(3, newer.supportedProtocolVersion)

        val filesBeforeConnect = transport.listFiles(driveToken, null, null).files.map { it.name }.toSet()
        val connectRes = engineOldConnect.connectToExistingStore(driveToken, syncPassword)
        assertTrue(connectRes.isFailure)
        assertTrue(connectRes.exceptionOrNull() is UnsupportedProtocolVersionException)
        val connMsg = translateAuthThrowable(connectRes.exceptionOrNull()).messageAr
        assertTrue("Expected 'حدّث التطبيق' in message: $connMsg", connMsg.contains("حدّث التطبيق"))

        val oldCatsAfterConnect = dbOldConnect.categoryDao().getAllCategories().first()
        assertEquals(listOf("cat_local_safe_conn"), oldCatsAfterConnect.map { it.id })
        assertTrue(dbOldConnect.syncDao().getPendingOutboxBatch(50).any { it.entityId == "cat_local_safe_conn" })
        val filesAfterConnect = transport.listFiles(driveToken, null, null).files.map { it.name }.toSet()
        assertEquals("Older device must not upload anything on connect rejection", filesBeforeConnect, filesAfterConnect)

        // 2) Already-connected older P3 device on a P3 store when a P4 peer joins & uploads data
        val transportV3Store = InMemoryDriveSyncTransport(nowProvider = { nowMs })
        val ksPeerV3 = newKeyStore("peer_v3")
        val dbPeerV3 = newDb()
        val enginePeerV3 = SyncEngine(
            db = dbPeerV3,
            transport = transportV3Store,
            keyStore = ksPeerV3,
            deviceIdProvider = { "dev_peer_v3" },
            deviceNameProvider = { "شريك P3" },
            maxSupportedProtocolVersion = 3,
            clock = { nowMs }
        )
        val engineOldActive = SyncEngine(
            db = dbOldActive,
            transport = transportV3Store,
            keyStore = ksOldActive,
            deviceIdProvider = { "dev_old_active" },
            deviceNameProvider = { "جهاز نشط P3" },
            maxSupportedProtocolVersion = 3,
            clock = { nowMs }
        )
        dbPeerV3.categoryDao().insertCategory(CategoryEntity(id = "cat_initial_v3", name = "بداية P3"))
        enginePeerV3.createNewStore(driveToken, "store_p3_then_p4", "متجر ترقية", syncPassword).getOrThrow()
        assertTrue(engineOldActive.connectToExistingStore(driveToken, syncPassword).isSuccess)

        // Simulate a newer P4 device writing its own device_dev_new_p4.json AND a log segment
        val keyBytes = ksPeerV3.loadKey()!!
        val p4State = RemoteDeviceState(
            deviceId = "dev_new_p4",
            deviceName = "جهاز جديد P4",
            deviceIndex = 2,
            appVersion = "2.0.0",
            appVersionCode = 99,
            dbVersion = AppDatabase.CURRENT_DB_VERSION,
            protocolVersion = 4,
            registeredAt = nowMs + 1000L,
            lastSeenAt = nowMs + 1000L,
            keyVersion = 1
        )
        val encP4State = SyncCrypto.encryptEnvelope(
            keyBytes = keyBytes,
            plaintext = DriveProtocolCodec.encodeRemoteDeviceState(p4State),
            keyVersion = 1,
            deviceId = "dev_new_p4",
            seq = 0L,
            payloadType = "DEVICE_STATE"
        )
        transportV3Store.uploadFile(
            accessToken = driveToken,
            name = DriveProtocolCodec.deviceStateFileName("dev_new_p4"),
            mimeType = DriveProtocolCodec.MIME_MSYNC,
            bytes = encP4State
        )
        val hlc = HybridLogicalClock("dev_new_p4").tick().encode()
        val p4LogLine = SyncLogLine(
            table = "categories",
            id = "cat_v4_segment",
            op = "UPSERT",
            hlc = hlc,
            deviceId = "dev_new_p4",
            updatedAt = nowMs + 2000L,
            payload = JSONObject().apply {
                put("id", "cat_v4_segment")
                put("name", "من جهاز P4")
                put("description", "")
                put("iconName", "category")
                put("createdAt", nowMs + 2000L)
                put("updatedAt", nowMs + 2000L)
            }
        )
        val encP4Log = SyncCrypto.encryptEnvelope(
            keyBytes = keyBytes,
            plaintext = p4LogLine.toJsonLine().toByteArray(Charsets.UTF_8),
            keyVersion = 1,
            deviceId = "dev_new_p4",
            seq = 1L,
            payloadType = "LOG"
        )
        transportV3Store.uploadFile(
            accessToken = driveToken,
            name = DriveProtocolCodec.logSegmentFileName("dev_new_p4", 1L),
            mimeType = DriveProtocolCodec.MIME_MSYNC,
            bytes = encP4Log
        )

        // Older device creates local change before syncing
        dbOldActive.categoryDao().insertCategory(CategoryEntity(id = "cat_v3_pending", name = "معلّق محلياً"))
        val oldFilesBeforeSync = transportV3Store.listFiles(driveToken, null, null).files.map { it.name }.toSet()

        val syncRes = engineOldActive.syncNow(driveToken)
        assertTrue(syncRes.isFailure)
        assertTrue(syncRes.exceptionOrNull() is UnsupportedProtocolVersionException)
        val syncMsg = translateAuthThrowable(syncRes.exceptionOrNull()).messageAr
        assertTrue("Expected 'حدّث التطبيق' in message: $syncMsg", syncMsg.contains("حدّث التطبيق"))

        val activeCats = dbOldActive.categoryDao().getAllCategories().first().map { it.id }.toSet()
        assertTrue("Local pending data must remain intact", "cat_v3_pending" in activeCats)
        assertFalse("P4 segment must NOT be applied on older P3 device", "cat_v4_segment" in activeCats)
        assertTrue(
            "Local outbox item must NOT be pruned or lost",
            dbOldActive.syncDao().getPendingOutboxBatch(50).any { it.entityId == "cat_v3_pending" }
        )
        val oldFilesAfterSync = transportV3Store.listFiles(driveToken, null, null).files.map { it.name }.toSet()
        assertEquals(
            "Older device must NOT upload segments or rewrite store_meta.json when P4 peer is detected",
            oldFilesBeforeSync,
            oldFilesAfterSync
        )
    }
}
