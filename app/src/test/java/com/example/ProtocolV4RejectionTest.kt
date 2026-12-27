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
import com.example.cloud.lan.LanClientTransport
import com.example.cloud.lan.LanCommand
import com.example.cloud.lan.LanPairingManager
import com.example.cloud.lan.LanRequest
import com.example.cloud.lan.LanResponse
import com.example.cloud.lan.LanSyncCoordinator
import com.example.cloud.lan.LanSyncPrefs
import com.example.cloud.translateAuthThrowable
import com.example.data.local.AppDatabase
import com.example.data.model.CategoryEntity
import com.example.data.model.LanDeviceRole
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

/**
 * اختبارات رفع CURRENT_PROTOCOL_VERSION إلى 4 وتبادل/فحص الإصدار في كلٍّ من
 * Google Drive والمزامنة المحلية (LAN):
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

    private fun newLanPrefs(tag: String): LanSyncPrefs {
        val name = "lan_p4_${tag}_${UUID.randomUUID()}"
        app.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        return LanSyncPrefs(app, name)
    }

    private fun wireRoundTripTransport(hub: LanSyncCoordinator): LanClientTransport =
        object : LanClientTransport {
            override suspend fun send(request: LanRequest): LanResponse {
                val rawReq = request.toJson()
                val parsedReq = LanRequest.fromJson(rawReq)
                    ?: error("Failed to parse LanRequest JSON: $rawReq")
                val rawResp = hub.handleHubRequest(parsedReq).toJson()
                return LanResponse.fromJson(rawResp)
                    ?: error("Failed to parse LanResponse JSON: $rawResp")
            }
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

    @Test
    fun lan_protocolJson_roundTripsProtoVer_andMissingDefaultsToZero() {
        val req = LanRequest(command = LanCommand.STATUS, deviceId = "d1", protocolVersion = 4)
        val parsedReq = LanRequest.fromJson(req.toJson())!!
        assertEquals(4, parsedReq.protocolVersion)

        val legacyReq = LanRequest.fromJson("""{"cmd":"STATUS","devId":"d_legacy"}""")!!
        assertEquals(0, legacyReq.protocolVersion)

        val resp = LanResponse(ok = true, hubDeviceId = "hub1", protocolVersion = 4)
        val parsedResp = LanResponse.fromJson(resp.toJson())!!
        assertEquals(4, parsedResp.protocolVersion)

        val legacyResp = LanResponse.fromJson("""{"ok":true,"hubId":"hub_legacy"}""")!!
        assertEquals(0, legacyResp.protocolVersion)
    }

    @Test
    fun lan_olderPeerV3_rejectedOnPairByHubV4_withoutConsumingTokenOrRegistering() = runBlocking {
        val hubDb = newDb()
        val oldPeerDb = newDb()
        val newPeerDb = newDb()
        val hubPrefs = newLanPrefs("hub_pair")
        val oldPeerPrefs = newLanPrefs("old_pair")
        val newPeerPrefs = newLanPrefs("new_pair")
        val pairingMgr = LanPairingManager(clock = { nowMs })

        val hub = LanSyncCoordinator(
            db = hubDb,
            prefs = hubPrefs,
            deviceIdProvider = { "hub_v4" },
            deviceNameProvider = { "رئيسي P4" },
            deviceIndexProvider = { 0 },
            onDeviceIndexAssigned = {},
            pairingManager = pairingMgr,
            clock = { nowMs },
            protocolVersion = 4
        )
        val oldPeer = LanSyncCoordinator(
            db = oldPeerDb,
            prefs = oldPeerPrefs,
            deviceIdProvider = { "peer_v3" },
            deviceNameProvider = { "فرعي P3" },
            deviceIndexProvider = { 0 },
            onDeviceIndexAssigned = {},
            clock = { nowMs },
            protocolVersion = 3
        )
        val newPeer = LanSyncCoordinator(
            db = newPeerDb,
            prefs = newPeerPrefs,
            deviceIdProvider = { "peer_v4" },
            deviceNameProvider = { "فرعي P4" },
            deviceIndexProvider = { 0 },
            onDeviceIndexAssigned = {},
            clock = { nowMs },
            protocolVersion = 4
        )

        oldPeerDb.categoryDao().insertCategory(CategoryEntity(id = "cat_old_peer_keep", name = "محتفظ به"))
        val session = pairingMgr.createSession(
            hubDeviceId = "hub_v4",
            hubDeviceName = "رئيسي P4",
            host = "192.168.1.10",
            port = 8443,
            certFingerprintSha256 = "ab".repeat(32),
            storeId = "st_lan_p4",
            targetDeviceRole = LanDeviceRole.ADMIN
        )

        val transport = wireRoundTripTransport(hub)
        val oldPairRes = oldPeer.pairWithHub(session, transport)
        assertFalse(oldPairRes.ok)
        assertEquals(LanResponse.ERR_UNSUPPORTED_PROTOCOL_VERSION, oldPairRes.errorCode)
        assertTrue("Expected 'حدّث التطبيق' in: ${oldPairRes.messageAr}", oldPairRes.messageAr.contains("حدّث التطبيق"))
        assertFalse(oldPeerPrefs.isPairedToHub)
        assertEquals(listOf("cat_old_peer_keep"), oldPeerDb.categoryDao().getAllCategories().first().map { it.id })
        assertTrue("Hub must NOT register rejected older peer", hub.getPeers().isEmpty())

        // The pairing token must NOT have been consumed — a compatible P4 peer can still pair!
        val newPairRes = newPeer.pairWithHub(session, transport)
        assertTrue("Token should still be valid for P4 peer: ${newPairRes.messageAr}", newPairRes.ok)
        assertEquals(1, hub.getPeers().size)
        assertEquals("peer_v4", hub.getPeers().first().deviceId)
    }

    @Test
    fun lan_olderPeerV3_rejectedOnSyncAndSnapshotByHubV4_withoutApplyingUploadingOrLosingData() = runBlocking {
        val hubDb = newDb()
        val peerDb = newDb()
        val hubPrefs = newLanPrefs("hub_sync")
        val peerPrefs = newLanPrefs("peer_sync")
        val pairingMgr = LanPairingManager(clock = { nowMs })

        // First pair while both are on v4 (simulating an existing paired peer before Hub upgraded)
        val hubV4 = LanSyncCoordinator(
            db = hubDb,
            prefs = hubPrefs,
            deviceIdProvider = { "hub_v4" },
            deviceNameProvider = { "رئيسي P4" },
            deviceIndexProvider = { 0 },
            onDeviceIndexAssigned = {},
            pairingManager = pairingMgr,
            clock = { nowMs },
            protocolVersion = 4
        )
        val peerInitiallyV4 = LanSyncCoordinator(
            db = peerDb,
            prefs = peerPrefs,
            deviceIdProvider = { "peer_upgraded_later" },
            deviceNameProvider = { "فرعي" },
            deviceIndexProvider = { 0 },
            onDeviceIndexAssigned = {},
            clock = { nowMs },
            protocolVersion = 4
        )
        val transport = wireRoundTripTransport(hubV4)
        val session = pairingMgr.createSession(
            hubDeviceId = "hub_v4",
            hubDeviceName = "رئيسي P4",
            host = "192.168.1.10",
            port = 8443,
            certFingerprintSha256 = "cd".repeat(32),
            storeId = "st_lan_sync_p4",
            targetDeviceRole = LanDeviceRole.ADMIN
        )
        assertTrue(peerInitiallyV4.pairWithHub(session, transport).ok)
        peerPrefs.needsInitialSnapshot = false

        // Now Hub has v4 data, and peer is simulated as older v3 app with local pending data
        hubDb.categoryDao().insertCategory(CategoryEntity(id = "cat_hub_v4", name = "بيانات رئيسي P4"))
        peerDb.categoryDao().insertCategory(CategoryEntity(id = "cat_peer_v3_local", name = "بيانات فرعي P3"))
        val safetyBackup = File.createTempFile("lan_p4_backup_", ".json").also {
            it.writeText("{}")
            tempFiles.add(it)
        }
        val peerOldV3 = LanSyncCoordinator(
            db = peerDb,
            prefs = peerPrefs,
            deviceIdProvider = { "peer_upgraded_later" },
            deviceNameProvider = { "فرعي" },
            deviceIndexProvider = { 1 },
            onDeviceIndexAssigned = {},
            safetyBackupCreator = { Result.success(safetyBackup) },
            clock = { nowMs },
            protocolVersion = 3
        )

        // 1) Sync (PUSH/PULL) rejected
        val syncRes = peerOldV3.syncWithHub(transport)
        assertFalse(syncRes.ok)
        assertEquals(LanResponse.ERR_UNSUPPORTED_PROTOCOL_VERSION, syncRes.errorCode)
        assertTrue("Expected 'حدّث التطبيق' in: ${syncRes.messageAr}", syncRes.messageAr.contains("حدّث التطبيق"))
        assertEquals(0L, peerPrefs.lastLocalPeerUploadedSeq)
        assertEquals(0L, peerPrefs.lastLocalHubAckedSeq)
        assertTrue(hubDb.categoryDao().getAllCategories().first().none { it.id == "cat_peer_v3_local" })
        assertTrue(peerDb.categoryDao().getAllCategories().first().none { it.id == "cat_hub_v4" })
        assertTrue(peerDb.categoryDao().getAllCategories().first().any { it.id == "cat_peer_v3_local" })
        assertTrue("Peer local lan_sync_log must keep pending row", peerOldV3.countLocalPendingPush() >= 1)

        // 2) Snapshot rejected too (even with overwrite confirmation)
        val snapRes = peerOldV3.pullAndApplyInitialSnapshot(transport, userConfirmedOverwrite = true)
        assertFalse(snapRes.ok)
        assertEquals(LanResponse.ERR_UNSUPPORTED_PROTOCOL_VERSION, snapRes.errorCode)
        assertTrue("Expected 'حدّث التطبيق' in: ${snapRes.messageAr}", snapRes.messageAr.contains("حدّث التطبيق"))
        assertTrue(peerDb.categoryDao().getAllCategories().first().any { it.id == "cat_peer_v3_local" })
        assertTrue(peerDb.categoryDao().getAllCategories().first().none { it.id == "cat_hub_v4" })

        // 3) Legacy raw JSON request with NO protoVer field (decoded as 0) is rejected by Hub v4
        val legacyReq = LanRequest.fromJson("""{"cmd":"PULL","devId":"peer_upgraded_later","auth":"${peerPrefs.pairedPeerToken}"}""")!!
        val legacyResp = hubV4.handleHubRequest(legacyReq)
        assertFalse(legacyResp.ok)
        assertEquals(LanResponse.ERR_UNSUPPORTED_PROTOCOL_VERSION, legacyResp.errorCode)
        assertEquals(4, legacyResp.protocolVersion)
        assertTrue(legacyResp.errorMessageAr.orEmpty().contains("حدّث التطبيق"))
    }

    @Test
    fun lan_peerV4_alsoRejectsOlderOrUnversionedHubResponse_withoutApplyingData() = runBlocking {
        val peerDb = newDb()
        val peerPrefs = newLanPrefs("peer_v4_vs_old_hub")
        peerPrefs.savePairing(
            hubId = "hub_old",
            hubName = "رئيسي قديم",
            host = "192.168.1.20",
            port = 8443,
            fingerprintSha256 = "ef".repeat(32),
            peerToken = "tok_123",
            storeId = "st_1"
        )
        peerPrefs.needsInitialSnapshot = false
        peerDb.categoryDao().insertCategory(CategoryEntity(id = "cat_peer_v4_keep", name = "باقية"))

        val peerV4 = LanSyncCoordinator(
            db = peerDb,
            prefs = peerPrefs,
            deviceIdProvider = { "peer_v4" },
            deviceNameProvider = { "فرعي P4" },
            deviceIndexProvider = { 1 },
            onDeviceIndexAssigned = {},
            clock = { nowMs },
            protocolVersion = 4
        )

        val unversionedHubTransport = object : LanClientTransport {
            override suspend fun send(request: LanRequest): LanResponse {
                // Simulate an older Hub that forgets to check protoVer and omits protoVer from its JSON reply
                return LanResponse.fromJson("""{"ok":true,"hubId":"hub_old","recvSeq":999,"hubMax":50,"items":[]}""")!!
            }
        }

        val syncRes = peerV4.syncWithHub(unversionedHubTransport)
        assertFalse(syncRes.ok)
        assertEquals(LanResponse.ERR_UNSUPPORTED_PROTOCOL_VERSION, syncRes.errorCode)
        assertTrue("Expected 'حدّث التطبيق' in: ${syncRes.messageAr}", syncRes.messageAr.contains("حدّث التطبيق"))
        assertEquals("Cursor must NOT advance on protocol mismatch", 0L, peerPrefs.lastLocalPeerUploadedSeq)
        assertEquals(0L, peerPrefs.lastLocalHubAckedSeq)
        assertTrue(peerDb.categoryDao().getAllCategories().first().any { it.id == "cat_peer_v4_keep" })
        assertNotNull(peerPrefs.lastErrorAr)
        assertNull(peerPrefs.lastSyncAtMs.takeIf { it > 0L })
    }
}
