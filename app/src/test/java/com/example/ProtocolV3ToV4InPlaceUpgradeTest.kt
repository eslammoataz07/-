package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.*
import com.example.data.local.AppDatabase
import com.example.data.model.CategoryEntity
import com.example.data.model.Permissions
import com.example.data.model.StoreSettingsEntity
import com.example.data.model.SyncStateEntity
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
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

/**
 * اختبارات المهمة 1:
 * ترقية مخزن Google Drive من الإصدار 3 إلى 4 في مكانه دون حذف أي ملف ودون تغيير كلمة المرور أو المفتاح:
 * - الجهاز الأول المحدّث يأخذ نسخة أمان، يسحب كل الملفات المعلقة، يرفع عملياته، ينشئ snapshot، ثم يرفع protocolVersion إلى 4.
 * - الجهاز الثاني المحدّث يكمل بدون إعادة انضمام وبدون فقدان عملياته غير المرفوعة.
 * - الأجهزة الأقدم (v3) تُرفض برسالة «حدّث التطبيق» دون فقدان بياناتها.
 * - شاشة الحذف (LegacyStore) تبقى للإصدارات الأقدم من 3 فقط.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ProtocolV3ToV4InPlaceUpgradeTest {

    private lateinit var app: MatgariApp
    private val openDbs = mutableListOf<AppDatabase>()

    private val storeId = "store_v3_upgrade_v4"
    private val syncPassword = "Matgari#UpgradeV4!2026"
    private val token = "drive_access_token_valid"
    private var nowMs = 1_761_000_000_000L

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
        val prefsName = "ks_p34_${tag}_${UUID.randomUUID()}"
        app.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().commit()
        return SyncKeyStore(app, prefsName)
    }

    private fun newLogStore(tag: String): SyncLogStore {
        val prefsName = "log_p34_${tag}_${UUID.randomUUID()}"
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
        maxProtocol: Int,
        indexRef: IntArray,
        regAtRef: LongArray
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

    @Test
    fun v3Store_withTwoDevicesAndPendingUnsyncedOps_upgradesInPlaceToV4_withoutDeletingFilesOrRejoining() = runBlocking {
        val transport = InMemoryDriveSyncTransport(nowProvider = { nowMs })
        val dbA = newDb()
        val dbB = newDb()
        val ksA = newKeyStore("A")
        val ksB = newKeyStore("B")
        val logA = newLogStore("A")
        val logB = newLogStore("B")
        val idxA = intArrayOf(0)
        val idxB = intArrayOf(0)
        val regA = longArrayOf(0L)
        val regB = longArrayOf(0L)

        // Start both devices on protocol v3
        val engAV3 = newEngine(dbA, transport, ksA, logA, "dev_A", "جهاز A", 3, idxA, regA)
        val engBV3 = newEngine(dbB, transport, ksB, logB, "dev_B", "جهاز B", 3, idxB, regB)

        val admin = createAdmin(dbA)
        dbA.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1, storeName = "متجر الترقية"))
        dbA.categoryDao().insertCategory(CategoryEntity(id = "cat_base", name = "فئة أساسية"))

        val initialV3Meta = engAV3.createNewStore(token, storeId, "متجر الترقية", syncPassword, admin).getOrThrow()
        assertEquals(3, initialV3Meta.protocolVersion)
        nowMs += 1_000L
        assertTrue(engBV3.connectToExistingStore(token, syncPassword).getOrThrow() is ConnectToStoreResult.Connected)

        // Both devices create unsynced operations while on v3:
        // - cat_A_seg1 uploaded by A (not pulled by B yet)
        // - cat_B_seg1 uploaded by B (not pulled by A yet)
        // - cat_A_local pending in A's outbox (not uploaded yet)
        // - cat_B_local pending in B's outbox (not uploaded yet)
        nowMs += 1_000L
        dbA.categoryDao().insertCategory(CategoryEntity(id = "cat_A_seg1", name = "A مرفوع قبل الترقية"))
        engAV3.syncNow(token).getOrThrow()

        nowMs += 1_000L
        dbB.categoryDao().insertCategory(CategoryEntity(id = "cat_B_seg1", name = "B مرفوع قبل الترقية"))
        // Upload B's segment without pulling A's segment by directly calling syncNow would pull A;
        // instead write B's encrypted segment directly to simulate concurrent offline upload before upgrade!
        val keyB = ksB.loadKey()!!
        val hlcB1 = HlcTimestamp(nowMs, 1, "dev_B").encode()
        val segB1Line = SyncLogLine(
            table = SyncTableRegistry.TABLE_CATEGORIES,
            id = "cat_B_seg1",
            op = "UPSERT",
            hlc = hlcB1,
            deviceId = "dev_B",
            updatedAt = nowMs,
            payload = com.example.util.EntityJsonCodec.encodeCategory(
                CategoryEntity(id = "cat_B_seg1", name = "B مرفوع قبل الترقية")
            )
        )
        val segB1Enc = SyncCrypto.encryptEnvelope(
            keyBytes = keyB,
            plaintext = segB1Line.toJsonLine().toByteArray(Charsets.UTF_8),
            keyVersion = initialV3Meta.keyVersion,
            deviceId = "dev_B",
            seq = 1L,
            payloadType = "SEGMENT"
        )
        transport.uploadFile(token, DriveProtocolCodec.logSegmentFileName("dev_B", 1L), DriveProtocolCodec.MIME_MSYNC, segB1Enc)
        dbB.syncDao().putStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 1L)
        dbB.syncDao().deleteAllOutbox()

        nowMs += 1_000L
        dbA.categoryDao().insertCategory(CategoryEntity(id = "cat_A_local", name = "A معلق محليا"))
        nowMs += 1_000L
        dbB.categoryDao().insertCategory(CategoryEntity(id = "cat_B_local", name = "B معلق محليا"))

        val filesBeforeUpgrade = transport.listFiles(token, null, null).files.map { it.name }.toSet()

        // Upgrade Device A to v4 (same DB, same keyStore, same password — NO rejoin!)
        val engAV4 = newEngine(dbA, transport, ksA, logA, "dev_A", "جهاز A", 4, idxA, regA)

        // v3 store must be inspected as ActiveStore (NOT LegacyStore / delete screen!)
        val inspection = engAV4.inspectRemoteStore(token).getOrThrow()
        assertTrue("v3 store must NOT trigger LegacyStore delete screen: $inspection", inspection is RemoteStoreInspection.ActiveStore)

        // Safety backup failure must abort upgrade cleanly without modifying store_meta
        val failedUpgrade = engAV4.syncNow(token, createSafetyBackup = { null })
        assertTrue("Upgrade must abort if safety backup fails", failedUpgrade.isFailure)
        assertTrue(failedUpgrade.exceptionOrNull() is SafetyBackupFailedException)
        assertEquals(3, engAV4.fetchStoreMeta(token).getOrThrow()!!.protocolVersion)

        // Now run upgrade on Device A with verified safety backup
        var backupCalled = false
        nowMs += 1_000L
        val upgradeReport = engAV4.syncNow(
            accessToken = token,
            createSafetyBackup = {
                backupCalled = true
                "/backups/pre_v4_upgrade.zip"
            }
        ).getOrThrow()

        assertTrue("Expected safety backup before in-place upgrade", backupCalled)
        assertEquals("/backups/pre_v4_upgrade.zip", upgradeReport.safetyBackupPath)
        assertTrue("Expected snapshot creation during upgrade", upgradeReport.snapshotCreated)
        assertEquals("No segments may be garbage-collected during upgrade", 0, upgradeReport.segmentsGarbageCollected)

        val upgradedMeta = engAV4.fetchStoreMeta(token).getOrThrow()!!
        assertEquals(4, upgradedMeta.protocolVersion)
        assertEquals(initialV3Meta.storeId, upgradedMeta.storeId)
        assertEquals(initialV3Meta.encryptionSaltB64, upgradedMeta.encryptionSaltB64)
        assertEquals(initialV3Meta.encryptionVerifierB64, upgradedMeta.encryptionVerifierB64)
        assertEquals(initialV3Meta.keyVersion, upgradedMeta.keyVersion)
        assertTrue("Logged protocol_upgrade event", logA.getEntries().any { it.operation == "protocol_upgrade" })

        val filesAfterUpgrade = transport.listFiles(token, null, null).files.map { it.name }.toSet()
        for (oldFile in filesBeforeUpgrade) {
            assertTrue("Pre-upgrade Drive file MUST NOT be deleted: $oldFile", oldFile in filesAfterUpgrade)
        }

        // Device A has its own changes + B's previously uploaded segment
        val catsA1 = dbA.categoryDao().getAllCategories().first().map { it.id }.toSet()
        assertTrue(catsA1.containsAll(setOf("cat_base", "cat_A_seg1", "cat_A_local", "cat_B_seg1")))

        // Now upgrade Device B to v4 (NO rejoin! Same DB, same keyStore, same password!)
        val engBV4 = newEngine(dbB, transport, ksB, logB, "dev_B", "جهاز B", 4, idxB, regB)
        nowMs += 1_000L
        val bSyncRes = engBV4.syncNow(token)
        assertTrue("Upgraded Device B must continue syncing without rejoin: ${bSyncRes.exceptionOrNull()}", bSyncRes.isSuccess)

        // Device A syncs once more to receive B's previously unuploaded local operation
        nowMs += 1_000L
        engAV4.syncNow(token).getOrThrow()

        val expectedAll = setOf("cat_base", "cat_A_seg1", "cat_A_local", "cat_B_seg1", "cat_B_local")
        val finalCatsA = dbA.categoryDao().getAllCategories().first().map { it.id }.toSet()
        val finalCatsB = dbB.categoryDao().getAllCategories().first().map { it.id }.toSet()
        assertTrue("Device A missing operations: ${expectedAll - finalCatsA}", finalCatsA.containsAll(expectedAll))
        assertTrue("Device B missing operations: ${expectedAll - finalCatsB}", finalCatsB.containsAll(expectedAll))

        val filesFinal = transport.listFiles(token, null, null).files.map { it.name }.toSet()
        for (oldFile in filesBeforeUpgrade) {
            assertTrue("Pre-upgrade Drive file MUST still exist after both devices sync: $oldFile", oldFile in filesFinal)
        }
    }

    @Test
    fun oldV3Device_afterV4Upgrade_isRejectedWithUpdateMessage_withoutDataLoss() = runBlocking {
        val transport = InMemoryDriveSyncTransport(nowProvider = { nowMs })
        val dbA = newDb()
        val dbB = newDb()
        val ksA = newKeyStore("rej_A")
        val ksB = newKeyStore("rej_B")
        val logA = newLogStore("rej_A")
        val logB = newLogStore("rej_B")
        val idxA = intArrayOf(0)
        val idxB = intArrayOf(0)
        val regA = longArrayOf(0L)
        val regB = longArrayOf(0L)

        val engAV3 = newEngine(dbA, transport, ksA, logA, "dev_A", "جهاز A", 3, idxA, regA)
        val engBV3 = newEngine(dbB, transport, ksB, logB, "dev_B", "جهاز B قديم", 3, idxB, regB)
        val admin = createAdmin(dbA)
        dbA.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1, storeName = "متجر"))
        engAV3.createNewStore(token, storeId, "متجر", syncPassword, admin).getOrThrow()
        engBV3.connectToExistingStore(token, syncPassword).getOrThrow()

        // Device A upgrades to v4 and migrates store in place
        val engAV4 = newEngine(dbA, transport, ksA, logA, "dev_A", "جهاز A", 4, idxA, regA)
        engAV4.syncNow(token, createSafetyBackup = { "/backups/up.zip" }).getOrThrow()
        assertEquals(4, engAV4.fetchStoreMeta(token).getOrThrow()!!.protocolVersion)

        // Old v3 Device B adds local data and tries to sync -> MUST be rejected with "حدّث التطبيق"
        dbB.categoryDao().insertCategory(CategoryEntity(id = "cat_b_safe", name = "آمنة"))
        val filesBefore = transport.listFiles(token, null, null).files.map { it.name }.toSet()
        val res = engBV3.syncNow(token)
        assertTrue(res.isFailure)
        assertTrue(res.exceptionOrNull() is UnsupportedProtocolVersionException)
        val msg = translateAuthThrowable(res.exceptionOrNull()).messageAr
        assertTrue("Expected 'حدّث التطبيق' in: $msg", msg.contains("حدّث التطبيق"))

        val filesAfter = transport.listFiles(token, null, null).files.map { it.name }.toSet()
        assertEquals("Rejected older device must not upload anything", filesBefore, filesAfter)
        assertNotNull("Rejected older device must keep its local data", dbB.categoryDao().getCategoryById("cat_b_safe"))
    }

    @Test
    fun legacyDeleteScreen_onlyForProtocolOlderThan3() = runBlocking {
        assertTrue(CloudStoreMeta(storeId = "s", name = "v1", createdAt = 1L, protocolVersion = 1).isLegacyProtocol)
        assertTrue(CloudStoreMeta(storeId = "s", name = "v2", createdAt = 1L, protocolVersion = 2).isLegacyProtocol)
        assertFalse(CloudStoreMeta(storeId = "s", name = "v3", createdAt = 1L, protocolVersion = 3).isLegacyProtocol)
        assertFalse(CloudStoreMeta(storeId = "s", name = "v4", createdAt = 1L, protocolVersion = 4).isLegacyProtocol)

        val transport = InMemoryDriveSyncTransport(nowProvider = { nowMs })
        val db = newDb()
        val ks = newKeyStore("leg")
        val log = newLogStore("leg")
        val eng = newEngine(db, transport, ks, log, "dev_1", "جهاز 1", 4, intArrayOf(0), longArrayOf(0L))

        val v2MetaJson = """{"storeId":"s2","name":"قديم","createdAt":10,"protocolVersion":2,"schemaVersion":2,"devices":[]}"""
        val metaFile = transport.uploadFile(token, DriveProtocolCodec.STORE_META_FILE_NAME, DriveProtocolCodec.MIME_JSON, v2MetaJson.toByteArray(Charsets.UTF_8))
        assertTrue(eng.inspectRemoteStore(token).getOrThrow() is RemoteStoreInspection.LegacyStore)

        val v3MetaJson = """{"storeId":"s3","name":"إصدار 3","createdAt":10,"protocolVersion":3,"schemaVersion":3,"devices":[]}"""
        transport.uploadFile(token, DriveProtocolCodec.STORE_META_FILE_NAME, DriveProtocolCodec.MIME_JSON, v3MetaJson.toByteArray(Charsets.UTF_8), existingFileId = metaFile.id)
        assertTrue(eng.inspectRemoteStore(token).getOrThrow() is RemoteStoreInspection.ActiveStore)
    }
}
