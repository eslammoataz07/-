package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.*
import com.example.data.local.AppDatabase
import com.example.data.model.CategoryEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Properties

/**
 * اختبارات البند (أ) / البند 6: الإصدارات وتوافق الأجهزة في بروتوكول المزامنة.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class VersionAndProtocolCompatibilityTest {

    private lateinit var app: MatgariApp
    private lateinit var dbOlder: AppDatabase
    private lateinit var dbNewer: AppDatabase
    private lateinit var transport: InMemoryDriveSyncTransport
    private lateinit var ksOlder: SyncKeyStore
    private lateinit var ksNewer: SyncKeyStore

    private val token = "fake_ver_token"
    private val syncPassword = "VersionCompat#2026"

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        app.getSharedPreferences(CloudSyncPrefs.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("ks_ver_old", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("ks_ver_new", Context.MODE_PRIVATE).edit().clear().commit()

        dbOlder = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        dbNewer = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()

        transport = InMemoryDriveSyncTransport()
        ksOlder = SyncKeyStore(app, "ks_ver_old")
        ksNewer = SyncKeyStore(app, "ks_ver_new")
    }

    @After
    fun tearDown() {
        dbOlder.close()
        dbNewer.close()
    }

    @Test
    fun versionCodeAndName_comeFromSingleSourceGradleProperties() {
        val propsFile = listOf(File("gradle.properties"), File("../gradle.properties")).firstOrNull { it.exists() }
        assertNotNull("gradle.properties must exist", propsFile)
        val props = Properties().apply { propsFile!!.inputStream().use { load(it) } }
        val expectedCode = props.getProperty("MATGARI_VERSION_CODE")?.trim()?.toInt()
        val expectedName = props.getProperty("MATGARI_VERSION_NAME")?.trim()

        assertNotNull("MATGARI_VERSION_CODE must be defined in gradle.properties", expectedCode)
        assertNotNull("MATGARI_VERSION_NAME must be defined in gradle.properties", expectedName)
        assertEquals(expectedCode!!, BuildConfig.VERSION_CODE)
        assertEquals(expectedName!!, BuildConfig.VERSION_NAME)
        assertTrue("versionCode should be >= 2 (not hardcoded 1)", BuildConfig.VERSION_CODE >= 2)
    }

    @Test
    fun driveProtocolCodec_encodesAndDecodesDeviceVersions_andRemainsBackwardCompatibleWithLegacyJson() {
        // 1. Round-trip with new fields
        val dev = CloudDevice(
            deviceId = "dev_1",
            name = "هاتف",
            deviceIndex = 0,
            appVersion = "1.1.0",
            appVersionCode = 2,
            dbVersion = AppDatabase.CURRENT_DB_VERSION,
            protocolVersion = CloudStoreMeta.CURRENT_PROTOCOL_VERSION,
            registeredAt = 1000L,
            lastSeenAt = 2000L
        )
        val meta = CloudStoreMeta(
            storeId = "st_1",
            name = "متجر",
            createdAt = 1000L,
            devices = listOf(dev)
        )
        val decodedMeta = DriveProtocolCodec.decodeStoreMeta(DriveProtocolCodec.encodeStoreMeta(meta))
        assertEquals(1, decodedMeta.devices.size)
        assertEquals("1.1.0", decodedMeta.devices.first().appVersion)
        assertEquals(2, decodedMeta.devices.first().appVersionCode)
        assertEquals(AppDatabase.CURRENT_DB_VERSION, decodedMeta.devices.first().dbVersion)
        assertEquals(CloudStoreMeta.CURRENT_PROTOCOL_VERSION, decodedMeta.devices.first().protocolVersion)

        val state = RemoteDeviceState(
            deviceId = "dev_1",
            deviceName = "هاتف",
            deviceIndex = 0,
            appVersion = "1.1.0",
            appVersionCode = 2,
            dbVersion = 19,
            protocolVersion = 3,
            registeredAt = 1000L,
            lastSeenAt = 2000L
        )
        val decodedState = DriveProtocolCodec.decodeRemoteDeviceState(DriveProtocolCodec.encodeRemoteDeviceState(state))
        assertEquals("1.1.0", decodedState.appVersion)
        assertEquals(2, decodedState.appVersionCode)
        assertEquals(19, decodedState.dbVersion)
        assertEquals(3, decodedState.protocolVersion)

        // 2. Legacy v3 JSON missing appVersionCode / dbVersion / protocolVersion on device must still decode cleanly
        val legacyMetaJson = """
            {
              "storeId": "st_legacy_fields",
              "name": "متجر قديم",
              "createdAt": 1000,
              "protocolVersion": 3,
              "schemaVersion": 3,
              "devices": [
                {"deviceId": "dev_old", "name": "قديم", "deviceIndex": 0, "appVersion": "1.0", "registeredAt": 1000, "lastSeenAt": 1500}
              ]
            }
        """.trimIndent().toByteArray(Charsets.UTF_8)
        val legacyDecoded = DriveProtocolCodec.decodeStoreMeta(legacyMetaJson)
        assertEquals(3, legacyDecoded.protocolVersion)
        assertEquals("1.0", legacyDecoded.devices.first().appVersion)
        assertEquals(0, legacyDecoded.devices.first().appVersionCode)
        assertEquals(0, legacyDecoded.devices.first().dbVersion)
        assertEquals(3, legacyDecoded.devices.first().protocolVersion)
    }

    @Test
    fun olderDevice_stopsSafelyWithUpdateRequired_whenStoreOrPeerUsesNewerProtocolVersion() = runBlocking {
        // Seed local category on older device so we can prove ZERO local data loss/corruption
        dbOlder.categoryDao().insertCategory(CategoryEntity(id = "cat_local_safe", name = "بيانات محلية آمنة"))

        // Newer device creates store on protocol v4
        val newerEngine = SyncEngine(
            db = dbNewer,
            transport = transport,
            keyStore = ksNewer,
            deviceIdProvider = { "dev_newer_p4" },
            deviceNameProvider = { "جهاز أحدث" },
            appVersionProvider = { "2.0.0" },
            appVersionCodeProvider = { 10 },
            dbVersionProvider = { 21 },
            maxSupportedProtocolVersion = 4
        )
        dbNewer.categoryDao().insertCategory(CategoryEntity(id = "cat_from_p4", name = "من بروتوكول 4"))
        val createdMeta = newerEngine.createNewStore(token, "store_p4", "متجر أحدث", syncPassword).getOrThrow()
        assertEquals(4, createdMeta.protocolVersion)
        assertEquals(10, createdMeta.devices.first().appVersionCode)
        assertEquals(21, createdMeta.devices.first().dbVersion)

        // Older device (supports up to protocol v3) inspects & attempts to connect
        val olderEngine = SyncEngine(
            db = dbOlder,
            transport = transport,
            keyStore = ksOlder,
            deviceIdProvider = { "dev_older_p3" },
            deviceNameProvider = { "جهاز أقدم" },
            appVersionProvider = { "1.1.0" },
            appVersionCodeProvider = { 2 },
            dbVersionProvider = { 19 },
            maxSupportedProtocolVersion = 3
        )

        val inspection = olderEngine.inspectRemoteStore(token).getOrThrow()
        assertTrue("Older device must classify v4 store as NewerProtocolStore", inspection is RemoteStoreInspection.NewerProtocolStore)
        val newerInsp = inspection as RemoteStoreInspection.NewerProtocolStore
        assertEquals(4, newerInsp.remoteProtocolVersion)
        assertEquals(3, newerInsp.supportedProtocolVersion)

        // Connecting MUST fail with UnsupportedProtocolVersionException
        val connectRes = olderEngine.connectToExistingStore(token, syncPassword)
        assertTrue(connectRes.isFailure)
        assertTrue(connectRes.exceptionOrNull() is UnsupportedProtocolVersionException)

        // Error translation must instruct user to update the app
        val translated = translateAuthThrowable(connectRes.exceptionOrNull())
        assertEquals("UNSUPPORTED_PROTOCOL_VERSION", translated.code)
        assertTrue("Arabic message must instruct user to update app", translated.messageAr.contains("حدّث التطبيق"))

        // Verify local DB was NOT modified or corrupted and protocol v4 data was NOT applied
        val localCats = dbOlder.categoryDao().getAllCategories().first()
        assertEquals(1, localCats.size)
        assertEquals("cat_local_safe", localCats.first().id)

        // Verify CloudSyncManager surfaces isUpdateRequiredForSync = true and disables canSyncNow
        val fakeIdentity = FakeIdentityProvider().apply {
            setIdentityForTest(CloudIdentity(uid = "uid_ver", email = "owner@test.com", googleSub = "sub_ver"))
        }
        val manager = CloudSyncManager(
            appContext = app,
            identityProvider = fakeIdentity,
            driveAuthProvider = FakeDriveAuthProvider(token),
            deviceIdentity = DeviceIdentity(app),
            prefs = CloudSyncPrefs(app),
            keyStore = ksOlder,
            syncEngine = olderEngine,
            logStore = SyncLogStore(prefs = null)
        )
        manager.refreshCloudStatus()
        assertTrue(manager.state.value.isUpdateRequiredForSync)
        assertFalse(manager.state.value.canSyncNow)
        assertTrue(manager.state.value.errorMessageAr.orEmpty().contains("حدّث التطبيق"))
    }

    @Test
    fun olderDevice_handlesNewerDbSchemaPayloadSafely_ignoringUnknownColumnsAndUnknownTables() = runBlocking {
        // Two devices on compatible protocol v3, where peer has newer DB schema (v20) sending extra column + new table
        val engineA = SyncEngine(
            db = dbNewer,
            transport = transport,
            keyStore = ksNewer,
            deviceIdProvider = { "dev_newer_db" },
            deviceNameProvider = { "جهاز مخطط أحدث" },
            appVersionProvider = { "1.2.0" },
            appVersionCodeProvider = { 3 },
            dbVersionProvider = { 20 },
            maxSupportedProtocolVersion = 3
        )
        val engineB = SyncEngine(
            db = dbOlder,
            transport = transport,
            keyStore = ksOlder,
            deviceIdProvider = { "dev_older_db" },
            deviceNameProvider = { "جهاز مخطط أقدم" },
            appVersionProvider = { "1.1.0" },
            appVersionCodeProvider = { 2 },
            dbVersionProvider = { 19 },
            maxSupportedProtocolVersion = 3
        )

        dbNewer.categoryDao().insertCategory(CategoryEntity(id = "cat_base", name = "تصنيف أساسي"))
        engineA.createNewStore(token, "store_db_compat", "متجر التوافق", syncPassword).getOrThrow()
        assertTrue(engineB.connectToExistingStore(token, syncPassword).isSuccess)

        // Newer device uploads an encrypted log segment containing:
        // (1) a known table row ("categories") WITH an extra future column "loyaltyTier"
        // (2) a completely unknown future table ("loyalty_wallets")
        val keyBytes = ksNewer.loadKey()!!
        val hlc = HybridLogicalClock("dev_newer_db").tick().encode()
        val lineKnownWithExtraCol = SyncLogLine(
            table = "categories",
            id = "cat_future_col",
            op = "UPSERT",
            hlc = hlc,
            deviceId = "dev_newer_db",
            updatedAt = System.currentTimeMillis(),
            payload = JSONObject().apply {
                put("id", "cat_future_col")
                put("name", "تصنيف بعمود مستقبلي")
                put("description", "وصف")
                put("iconName", "category")
                put("createdAt", 1000L)
                put("updatedAt", 2000L)
                put("loyaltyTier", "GOLD_FUTURE_COLUMN")
                put("extraNestedObject", JSONObject().put("future", true))
            }
        )
        val lineUnknownTable = SyncLogLine(
            table = "loyalty_wallets_v20",
            id = "lw_1",
            op = "UPSERT",
            hlc = hlc,
            deviceId = "dev_newer_db",
            updatedAt = System.currentTimeMillis(),
            payload = JSONObject().put("id", "lw_1").put("points", 500)
        )
        val plain = listOf(lineKnownWithExtraCol, lineUnknownTable)
            .joinToString("\n") { it.toJsonLine() }
            .toByteArray(Charsets.UTF_8)
        val enc = SyncCrypto.encryptEnvelope(
            keyBytes = keyBytes,
            plaintext = plain,
            keyVersion = 1,
            deviceId = "dev_newer_db",
            seq = 1L,
            payloadType = "LOG"
        )
        transport.uploadFile(
            accessToken = token,
            name = DriveProtocolCodec.logSegmentFileName("dev_newer_db", 1L),
            mimeType = DriveProtocolCodec.MIME_MSYNC,
            bytes = enc
        )

        // Older device (DB v19) syncs: must succeed, apply the known category safely, and skip unknown table without corruption
        val syncRes = engineB.syncNow(token)
        assertTrue("Older DB must sync safely when encountering unknown columns/tables: ${syncRes.exceptionOrNull()}", syncRes.isSuccess)
        val catsOnOlder = dbOlder.categoryDao().getAllCategories().first()
        assertTrue(catsOnOlder.any { it.id == "cat_base" })
        assertEquals("تصنيف بعمود مستقبلي", catsOnOlder.firstOrNull { it.id == "cat_future_col" }?.name)
    }

    @Test
    fun olderDevice_ignoresMediaBlobsAndMediaAssetsWithoutErrorOrDeletion() = runBlocking {
        // Verify protocol codec treats media_* and thumb_* separately from log_/snapshot_
        val fakeHash = "a".repeat(64)
        val mediaName = DriveProtocolCodec.mediaFileName(fakeHash)
        val thumbName = DriveProtocolCodec.thumbFileName(fakeHash)
        assertTrue(DriveProtocolCodec.isMediaBlobFile(mediaName))
        assertTrue(DriveProtocolCodec.isMediaBlobFile(thumbName))
        assertEquals(fakeHash, DriveProtocolCodec.parseMediaHash(mediaName))
        assertEquals(fakeHash, DriveProtocolCodec.parseThumbHash(thumbName))
        assertNull(DriveProtocolCodec.parseLogSegmentName(mediaName))
        assertNull(DriveProtocolCodec.parseLogSegmentName(thumbName))
        assertNull(DriveProtocolCodec.parseSnapshotTimestamp(mediaName))
        assertNull(DriveProtocolCodec.parseSnapshotTimestamp(thumbName))

        val engineNew = SyncEngine(
            db = dbNewer,
            transport = transport,
            keyStore = ksNewer,
            deviceIdProvider = { "dev_media_new" },
            deviceNameProvider = { "جهاز أحدث مع وسائط" },
            appVersionProvider = { "1.5.0" },
            appVersionCodeProvider = { 5 },
            dbVersionProvider = { AppDatabase.CURRENT_DB_VERSION },
            maxSupportedProtocolVersion = CloudStoreMeta.CURRENT_PROTOCOL_VERSION
        )
        engineNew.createNewStore(token, "st_media_compat", "متجر توافق الوسائط", syncPassword).getOrThrow()

        // Upload opaque encrypted media_* and thumb_* blobs to Drive
        val mediaFile = transport.uploadFile(
            accessToken = token,
            name = mediaName,
            mimeType = DriveProtocolCodec.MIME_MSYNC,
            bytes = byteArrayOf(1, 2, 3, 4, 5)
        )
        val thumbFile = transport.uploadFile(
            accessToken = token,
            name = thumbName,
            mimeType = DriveProtocolCodec.MIME_MSYNC,
            bytes = byteArrayOf(9, 8, 7)
        )

        // Older device joins and syncs repeatedly: must succeed and leave media_* and thumb_* untouched
        val engineOld = SyncEngine(
            db = dbOlder,
            transport = transport,
            keyStore = ksOlder,
            deviceIdProvider = { "dev_media_old" },
            deviceNameProvider = { "جهاز أقدم" },
            appVersionProvider = { "1.0.0" },
            appVersionCodeProvider = { 1 },
            dbVersionProvider = { 24 },
            maxSupportedProtocolVersion = CloudStoreMeta.CURRENT_PROTOCOL_VERSION
        )
        assertTrue(engineOld.connectToExistingStore(token, syncPassword).isSuccess)
        assertTrue(engineOld.syncNow(token).isSuccess)

        val remainingFiles = transport.listFiles(token, null, null).files.associateBy { it.id }
        assertTrue("media_* file must NOT be deleted by sync", remainingFiles.containsKey(mediaFile.id))
        assertTrue("thumb_* file must NOT be deleted by sync", remainingFiles.containsKey(thumbFile.id))
    }
}
