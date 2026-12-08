package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.*
import com.example.core.security.AuthManager
import com.example.data.local.AppDatabase
import com.example.data.local.SyncTriggers
import com.example.data.model.*
import com.example.util.AutoBackupManager
import com.example.util.BackupHelper
import com.example.util.BackupKeyWrapper
import com.example.util.DriveUploadWorker
import com.example.util.EntityJsonCodec
import com.example.util.FakeDriveTransport
import com.example.util.GoogleDriveManager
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

/**
 * اختبارات التقوية والأمان (Hardening):
 * - تدفق تعيين PIN محلي لأول مرة على الجهاز الثانوي (AuthManager.setupFirstTimeLocalPin)
 * - منع حلقة التغذية الراجعة (isApplyingRemote) + SyncTriggers v2
 * - تدقيق عدم تسرب الحقول الحساسة من SyncLogStore و EntityJsonCodec و FullSyncCodec
 * - إلزام قفل التطبيق (APP_LOCK_REQUIRED) وتعليق المزامنة بعد الاستعادة
 * - اختبارات GoogleDriveManager للنسخ الاحتياطي المشفّر (drive.appdata، local-first، MD5/SHA-256، تدوير 10 نسخ، 401 reauth)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CloudSyncAndDriveHardeningTest {

    private lateinit var app: MatgariApp
    private lateinit var dbA: AppDatabase
    private lateinit var dbB: AppDatabase
    private lateinit var transport: InMemoryDriveSyncTransport
    private lateinit var ksA: SyncKeyStore
    private lateinit var ksB: SyncKeyStore
    private lateinit var logA: SyncLogStore

    private val storeId = "store_hardening_drive"
    private val syncPassword = "HardeningSyncPass#2026"
    private val token = "fake_token"

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        app.getSharedPreferences(CloudSyncPrefs.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences(GoogleDriveManager.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences(AutoBackupManager.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()

        dbA = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        dbB = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()

        transport = InMemoryDriveSyncTransport()
        app.getSharedPreferences("ks_hard_a", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("ks_hard_b", Context.MODE_PRIVATE).edit().clear().commit()
        ksA = SyncKeyStore(app, "ks_hard_a")
        ksB = SyncKeyStore(app, "ks_hard_b")
        logA = SyncLogStore(prefs = null)
    }

    @After
    fun tearDown() {
        DriveUploadWorker.autoBackupManagerProviderForTesting = null
        DriveUploadWorker.driveManagerProviderForTesting = null
        dbA.close()
        dbB.close()
    }

    // -------------------------------------------------------------------------
    // 1. Secondary first-time local PIN setup (critical fix)
    // -------------------------------------------------------------------------

    @Test
    fun secondaryDevice_syncedUserWithBlankPin_canSetFirstTimeLocalPin_rejects1234_andDoesNotDirtyOutbox() = runBlocking {
        val salt = SecurityUtils.generateSalt()
        val adminHash = SecurityUtils.hashPin("9512", salt)
        dbA.userDao().insertUser(
            UserEntity(
                id = "usr_owner",
                username = "owner",
                fullName = "المالك",
                role = UserRole.ADMIN.name,
                pinCode = "",
                pinHash = adminHash,
                pinSalt = salt,
                mustChangePin = false,
                isActive = true,
                permissions = Permissions.getAllPermissions().joinToString(",")
            )
        )

        val engineA = SyncEngine(dbA, transport, ksA, { "dev_A" }, { "الأساسي" })
        val engineB = SyncEngine(dbB, transport, ksB, { "dev_B" }, { "الثانوي" })

        engineA.createStoreAsPrimary(token, storeId, "متجر الأمان", syncPassword).getOrThrow()
        engineB.requestJoinAsSecondary(token, syncPassword).getOrThrow()
        val req = engineA.listPendingJoinRequests(token).getOrThrow().first()
        engineA.approveJoinRequest(token, req).getOrThrow()
        engineB.completeJoinIfApproved(token).getOrThrow()

        // التحقق أن المستخدم على الجهاز الثانوي وصل بدون pinHash و pinSalt وبحالة mustChangePin = true
        val syncedUser = dbB.userDao().getUserById("usr_owner")!!
        assertEquals("", syncedUser.pinHash)
        assertEquals("", syncedUser.pinSalt)
        assertTrue(syncedUser.mustChangePin)

        val authB = AuthManager.createForTesting(app, dbB)
        assertTrue(authB.requiresFirstTimeLocalPinSetup(syncedUser))

        // رمز 1234 الافتراضي مرفوض
        val weakRes = authB.setupFirstTimeLocalPin("usr_owner", "1234", "1234")
        assertTrue("يجب رفض الرمز الافتراضي 1234", weakRes.isFailure)

        // عدم تطابق التأكيد مرفوض
        val mismatchRes = authB.setupFirstTimeLocalPin("usr_owner", "7418", "7419")
        assertTrue("يجب رفض عدم تطابق التأكيد", mismatchRes.isFailure)

        val outboxCountBeforePin = dbB.syncDao().countPendingOutboxForTable("users")

        // تعيين رمز PIN محلي قوي ينجح ويسجّل الدخول تلقائياً ولا يُضيف users إلى sync_outbox
        val okRes = authB.setupFirstTimeLocalPin("usr_owner", "7418", "7418")
        assertTrue("يجب نجاح تعيين رمز PIN لأول مرة: ${okRes.exceptionOrNull()}", okRes.isSuccess)

        val updatedUser = dbB.userDao().getUserById("usr_owner")!!
        assertFalse(updatedUser.mustChangePin)
        assertTrue(updatedUser.pinHash.isNotBlank())
        assertTrue(updatedUser.pinSalt.isNotBlank())
        assertTrue(SecurityUtils.verifyPin("7418", updatedUser.pinSalt, updatedUser.pinHash))
        assertEquals("usr_owner", authB.currentUser.value?.id)

        val outboxCountAfterPin = dbB.syncDao().countPendingOutboxForTable("users")
        assertEquals(
            "تغيير pinHash/pinSalt/mustChangePin محلياً يجب ألا يُولّد رفعاً لجدول users في sync_outbox",
            outboxCountBeforePin,
            outboxCountAfterPin
        )
    }

    // -------------------------------------------------------------------------
    // 2. SyncTriggers v2 & App Lock / Post-Restore Guards
    // -------------------------------------------------------------------------

    @Test
    fun syncTriggers_setsVersion2_andIgnoresLocalOnlyColumnUpdates() = runBlocking {
        assertEquals(SyncTriggers.TRIGGERS_VERSION, dbA.syncDao().getStateValue(SyncStateEntity.KEY_TRIGGERS_VERSION))

        dbA.productDao().insertProduct(ProductEntity(id = "p_img", name = "صنف", sellPrice = 10.0, currentStock = 5.0))
        dbA.syncDao().deleteAllOutbox()

        // تحديث imageUri أو currentStock فقط لا يُضيف شيئاً إلى sync_outbox
        dbA.openHelper.writableDatabase.execSQL("UPDATE products SET imageUri = 'content://local/a.jpg', currentStock = 99.0 WHERE id = 'p_img'")
        assertEquals(0, dbA.syncDao().countPendingOutboxForTable("products"))
    }

    @Test
    fun syncManager_blocksWhenAppLockDisabled_orRequiresExplicitConfirmationAfterRestore() = runBlocking {
        val fakeIdentity = FakeIdentityProvider(configured = true).apply {
            setIdentityForTest(CloudIdentity(storeId, "owner@store.com"))
        }
        val fakeDriveAuth = FakeDriveAuthProvider()
        var appLockOn = true
        val engine = SyncEngine(
            db = dbA,
            transport = transport,
            keyStore = ksA,
            deviceIdProvider = { "dev_A" },
            isAppLockEnabledProvider = { appLockOn }
        )
        val manager = CloudSyncManager(
            appContext = app,
            identityProvider = fakeIdentity,
            driveAuthProvider = fakeDriveAuth,
            deviceIdentity = DeviceIdentity(app),
            prefs = CloudSyncPrefs(app).apply { clear() },
            keyStore = ksA,
            syncEngine = engine
        ).apply {
            isAppLockEnabledProvider = { appLockOn }
        }

        manager.createStoreAsPrimary("متجر", syncPassword).getOrThrow()

        // تعليق المزامنة بعد الاستعادة
        manager.markRequiresExplicitSyncConfirmation("تمت استعادة نسخة احتياطية")
        val pausedRes = manager.syncNow(manual = true)
        assertTrue(pausedRes.isFailure)
        assertEquals("SYNC_CONFIRMATION_REQUIRED", pausedRes.exceptionOrNull()?.message)

        manager.confirmSyncAfterRestoreOrWipe()

        // تعطيل قفل التطبيق يمنع المزامنة
        appLockOn = false
        val lockBlocked = manager.syncNow(manual = true)
        assertTrue(lockBlocked.isFailure)
        assertEquals("APP_LOCK_REQUIRED", lockBlocked.exceptionOrNull()?.message)
        assertTrue(manager.state.value.errorMessageAr?.contains("قفل التطبيق") == true)
    }

    // -------------------------------------------------------------------------
    // 3. SyncLogStore sensitive data redaction
    // -------------------------------------------------------------------------

    @Test
    fun syncLogStore_redactsSensitiveTokensAndCredentialsAutomatically() {
        logA.append(
            table = "users",
            operation = "push",
            result = "Failed with pinHash=abc123def token: eyJhbGciOi Bearer secret_jwt_token_xyz password=MyPass123!"
        )
        val stored = logA.getEntries().first().result
        assertFalse("pinHash value must be redacted", stored.contains("abc123def"))
        assertFalse("Bearer token must be redacted", stored.contains("secret_jwt_token_xyz"))
        assertFalse("Password must be redacted", stored.contains("MyPass123!"))
        assertTrue("Redaction marker must appear", stored.contains("[REDACTED]"))
    }

    // -------------------------------------------------------------------------
    // 4. Google Drive Backup Manager (drive.appdata, encrypted-only, local-first,
    //    size+hash verify, 10-backup rotation preserving foreign files, 401 reauth)
    // -------------------------------------------------------------------------

    @Test
    fun googleDrive_usesAppDataScope_andRejectsPlaintextUpload() = runBlocking {
        assertEquals("https://www.googleapis.com/auth/drive.appdata", GoogleDriveManager.SCOPE_DRIVE_APPDATA)

        val backupTransport = FakeDriveTransport()
        val dm = GoogleDriveManager(app, dbA, backupTransport)
        dm.mockTokenProvider = { "tok_1" }
        dm.setConnectedAccount("owner@gmail.com")

        val plainRes = dm.uploadBackupBytes("{\"plain\":true}".toByteArray(), isEncrypted = false)
        assertTrue(plainRes.isFailure)
        assertTrue(backupTransport.files.isEmpty())

        val spoofedRes = dm.uploadBackupBytes("{\"plain\":true}".toByteArray(), isEncrypted = true)
        assertTrue(spoofedRes.isFailure)
        assertTrue(backupTransport.files.isEmpty())

        assertTrue(dm.uploadCurrentDatabase(dbA, null).isFailure)
        assertTrue(dm.uploadCurrentDatabase(dbA, "short").isFailure)
    }

    @Test
    fun googleDrive_writesLocalFirst_andPreservesLocalBackupOnUploadFailure(): Unit = runBlocking {
        dbA.categoryDao().insertCategory(CategoryEntity(id = "c1", name = "تصنيف"))
        val backupTransport = FakeDriveTransport().apply {
            shouldFailNext = true
            overrideFailureCode = 503
        }
        val localDir = File(app.cacheDir, "test_local_first_${System.currentTimeMillis()}").apply { mkdirs() }
        val dm = GoogleDriveManager(app, dbA, backupTransport)
        dm.mockTokenProvider = { "tok_1" }
        dm.setConnectedAccount("owner@gmail.com")

        val res = dm.uploadCurrentDatabase(dbA, "StrongPass123!", localDirOverride = localDir)
        assertTrue("Upload must fail on 503", res.isFailure)

        val localFiles = localDir.listFiles()?.filter { it.isFile && !it.name.endsWith(".tmp") } ?: emptyList()
        assertEquals(1, localFiles.size)
        assertTrue(BackupHelper.isBackupPayloadEncrypted(localFiles.first().readBytes()))
        localDir.deleteRecursively()
        Unit
    }

    @Test
    fun googleDrive_verifiesPostUploadSizeAndHash_andCleansUpCorruptedUpload() = runBlocking {
        val backupTransport = FakeDriveTransport()
        val dm = GoogleDriveManager(app, dbA, backupTransport)
        dm.mockTokenProvider = { "tok_1" }
        dm.setConnectedAccount("owner@gmail.com")

        val encBytes = SecurityUtils.encryptBackupBytes("{\"version\":2}".toByteArray(), "VerifyPass123!")

        backupTransport.corruptReturnedSize = true
        assertTrue(dm.uploadBackupBytes(encBytes, isEncrypted = true, customFileName = "matgari_backup_badsize.db.crypt").isFailure)
        assertTrue(backupTransport.files.isEmpty())
        backupTransport.corruptReturnedSize = false

        backupTransport.corruptReturnedMd5 = true
        assertTrue(dm.uploadBackupBytes(encBytes, isEncrypted = true, customFileName = "matgari_backup_badmd5.db.crypt").isFailure)
        assertTrue(backupTransport.files.isEmpty())
        backupTransport.corruptReturnedMd5 = false

        val okRes = dm.uploadBackupBytes(encBytes, isEncrypted = true, customFileName = "matgari_backup_ok.db.crypt")
        assertTrue(okRes.isSuccess)
        assertEquals(listOf(GoogleDriveManager.APP_DATA_FOLDER), backupTransport.lastUploadParents)
        assertEquals(GoogleDriveManager.sha256Hex(encBytes), okRes.getOrThrow().sha256)
    }

    @Test
    fun googleDrive_retainsLast10MatgariBackups_andNeverDeletesForeignFiles() = runBlocking {
        val backupTransport = FakeDriveTransport()
        val foreign1 = backupTransport.seedForeignFile(id = "foreign_1", name = "other_settings.json")
        val foreign2 = backupTransport.seedForeignFile(id = "foreign_2", name = "notes_sync.dat")

        val dm = GoogleDriveManager(app, dbA, backupTransport)
        dm.mockTokenProvider = { "tok_1" }
        dm.setConnectedAccount("owner@gmail.com")
        assertEquals(10, dm.getRetentionCount())

        for (i in 1..12) {
            val enc = SecurityUtils.encryptBackupBytes("{\"seq\":$i}".toByteArray(), "RotatePass123!")
            val name = "matgari_backup_${String.format("%02d", i)}.db.crypt"
            assertTrue(dm.uploadBackupBytes(enc, isEncrypted = true, customFileName = name).isSuccess)
        }

        val listed = dm.listBackups().getOrThrow()
        assertEquals(10, listed.size)
        val remainingNames = listed.map { it.name }.toSet()
        assertFalse(remainingNames.contains("matgari_backup_01.db.crypt"))
        assertFalse(remainingNames.contains("matgari_backup_02.db.crypt"))
        assertTrue(remainingNames.contains("matgari_backup_12.db.crypt"))
        assertNotNull(backupTransport.files[foreign1.id])
        assertNotNull(backupTransport.files[foreign2.id])
    }

    @Test
    fun googleDrive_expiredAuth401_setsNeedsReauthWithArabicNotice_andWritesNothing() = runBlocking {
        val backupTransport = FakeDriveTransport().apply {
            failCountRemaining = 2
            overrideFailureCode = 401
        }
        val dm = GoogleDriveManager(app, dbA, backupTransport)
        dm.mockTokenProvider = { "expired_token" }
        dm.setConnectedAccount("owner@gmail.com")

        val enc = SecurityUtils.encryptBackupBytes("{\"v\":1}".toByteArray(), "ReauthPass123!")
        val res = dm.uploadBackupBytes(enc, isEncrypted = true, customFileName = "matgari_backup_reauth.db.crypt")
        assertTrue(res.isFailure)
        assertTrue(dm.state.value.needsReauth)
        assertTrue(dm.getLastError()?.contains("أعد الربط") == true)
        assertTrue(backupTransport.files.isEmpty())
    }

    @Test
    fun driveUploadWorker_rejectsUnencryptedLocalBackup_andPreservesLocalFile(): Unit = runBlocking {
        val localDir = File(app.cacheDir, "worker_unenc_test_${System.currentTimeMillis()}").apply { mkdirs() }
        val testAutoBackup = AutoBackupManager(
            context = app,
            db = dbA,
            keyWrapper = object : BackupKeyWrapper {
                override fun wrapKey(rawKey: ByteArray): Pair<ByteArray, ByteArray> = rawKey.copyOf() to ByteArray(12)
                override fun unwrapKey(wrappedKey: ByteArray, iv: ByteArray): ByteArray = wrappedKey.copyOf()
                override fun clearKey() {}
            },
            customDestinationProvider = { com.example.util.LocalDirDestination(localDir) }
        )
        assertFalse(testAutoBackup.isEncryptionEnabled())
        assertTrue(testAutoBackup.executeAutoBackupNow().isSuccess)

        val backupTransport = FakeDriveTransport()
        val dm = GoogleDriveManager(app, dbA, backupTransport)
        dm.mockTokenProvider = { "tok_1" }
        dm.setConnectedAccount("owner@gmail.com")
        dm.setAutoUploadEnabled(true)

        DriveUploadWorker.autoBackupManagerProviderForTesting = { testAutoBackup }
        DriveUploadWorker.driveManagerProviderForTesting = { dm }

        val worker = androidx.work.testing.TestListenableWorkerBuilder<DriveUploadWorker>(app).build()
        val result = worker.doWork()

        assertEquals(androidx.work.ListenableWorker.Result.failure(), result)
        assertTrue(backupTransport.files.isEmpty())
        assertTrue(dm.getLastError()?.contains("غير مشفرة") == true)
        assertTrue(localDir.listFiles()?.isNotEmpty() == true)
        localDir.deleteRecursively()
        Unit
    }
}
