package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.CloudIdentity
import com.example.cloud.CloudSyncManager
import com.example.cloud.CloudSyncPrefs
import com.example.cloud.DeviceIdentity
import com.example.cloud.FakeCloudBackend
import com.example.cloud.FakeIdentityProvider
import com.example.cloud.InMemoryCloudStore
import com.example.cloud.SyncEngine
import com.example.cloud.SyncLogStore
import com.example.cloud.SyncRemoteDoc
import com.example.cloud.SyncTableRegistry
import com.example.data.local.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.AccountType
import com.example.data.model.CategoryEntity
import com.example.data.model.CustomerEntity
import com.example.data.model.NoteEntity
import com.example.data.model.Permissions
import com.example.data.model.ProductEntity
import com.example.data.model.ServiceRecipeItemEntity
import com.example.data.model.StoreSettingsEntity
import com.example.data.model.SupplierEntity
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.util.AutoBackupManager
import com.example.util.BackupHelper
import com.example.util.BackupKeyWrapper
import com.example.util.DriveUploadWorker
import com.example.util.EntityJsonCodec
import com.example.util.FakeDriveTransport
import com.example.util.GoogleDriveManager
import com.example.util.SecurityUtils
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Comprehensive hardening test suite verifying Sections 2, 3, 4, and 5:
 * - Zero-credential user sync payload security audit across all 9 synced tables
 * - Round-trip serialization for all 9 entities
 * - App Lock enforcement on cloud sync
 * - Restore/wipe pause + explicit confirmation gate before resuming auto-sync
 * - Secondary-device t_users write prohibition (both engine & backend rules)
 * - SyncLogStore automatic sensitive-field redaction
 * - Google Drive drive.appdata scope, encrypted-only upload, local-first preservation on failure,
 *   post-upload size + hash verification, 10-backup rotation preserving foreign files, and 401 reauth
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CloudSyncAndDriveHardeningTest {

    private lateinit var app: MatgariApp
    private lateinit var dbA: AppDatabase
    private lateinit var dbB: AppDatabase
    private lateinit var cloudStore: InMemoryCloudStore
    private lateinit var fakeBackend: FakeCloudBackend
    private lateinit var fakeIdentity: FakeIdentityProvider
    private lateinit var logA: SyncLogStore
    private lateinit var logB: SyncLogStore

    private val storeId = "store_hardening_uid"
    private val deviceIdA = "dev_primary_A"
    private val deviceIdB = "dev_secondary_B"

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

        fakeIdentity = FakeIdentityProvider()
        fakeBackend = FakeCloudBackend(identityProvider = fakeIdentity)
        cloudStore = InMemoryCloudStore(fakeBackend = fakeBackend)
        logA = SyncLogStore(prefs = null)
        logB = SyncLogStore(prefs = null)
    }

    @After
    fun tearDown() {
        DriveUploadWorker.autoBackupManagerProviderForTesting = null
        DriveUploadWorker.driveManagerProviderForTesting = null
        dbA.close()
        dbB.close()
    }

    private suspend fun seedAllNineEntities(db: AppDatabase) {
        val salt = SecurityUtils.generateSalt()
        val pinHash = SecurityUtils.hashPin("7391", salt)

        db.categoryDao().insertCategory(CategoryEntity(id = "cat_h1", name = "تصنيف أمان"))
        db.supplierDao().insertSupplier(
            SupplierEntity(id = "sup_h1", name = "مورد الأمان", phone = "010111", balance = 750.0)
        )
        db.productDao().insertProduct(
            ProductEntity(
                id = "prod_raw",
                name = "خامة أمان",
                itemType = "PRODUCT",
                categoryId = "cat_h1",
                supplierId = "sup_h1",
                buyPrice = 20.0,
                sellPrice = 45.0,
                currentStock = 88.0,
                imageUri = "content://local/secret_img.jpg"
            )
        )
        db.productDao().insertProduct(
            ProductEntity(
                id = "prod_svc",
                name = "خدمة أمان",
                itemType = "SERVICE",
                categoryId = "cat_h1",
                buyPrice = 0.0,
                sellPrice = 120.0
            )
        )
        db.serviceRecipeItemDao().upsertRecipeItem(
            ServiceRecipeItemEntity(
                id = "rec_h1",
                serviceId = "prod_svc",
                materialId = "prod_raw",
                quantityPerUnit = 1.5
            )
        )
        db.customerDao().insertCustomer(
            CustomerEntity(id = "cust_h1", name = "عميل الأمان", phone = "012222", balance = 320.0)
        )
        db.accountDao().insertAccount(
            AccountEntity(id = "acc_h1", name = "خزينة الأمان", type = "CASH", balance = 9999.0)
        )
        db.userDao().insertUser(
            UserEntity(
                id = "usr_h1",
                username = "owner_sec",
                fullName = "المالك الأساسي",
                role = UserRole.ADMIN.name,
                pinCode = "7391",
                pinHash = pinHash,
                pinSalt = salt,
                permissions = Permissions.getAllPermissions().joinToString(","),
                isActive = true,
                mustChangePin = false
            )
        )
        db.storeSettingsDao().upsertSettings(
            StoreSettingsEntity(id = 1, storeName = "متجر الأمان", currencySymbol = "ج.م", activeUserId = "usr_h1")
        )
        db.noteDao().insertNote(
            NoteEntity(id = "note_h1", title = "ملاحظة أمان", content = "محتوى ملاحظة تجريبي")
        )
    }

    // -------------------------------------------------------------------------
    // 1. Payload security audit across ALL 9 synced tables (Section 3)
    // -------------------------------------------------------------------------

    @Test
    fun payloadSecurityAudit_allNineTables_containZeroSecurityOrCredentialFields() = runBlocking {
        seedAllNineEntities(dbA)
        val engineA = SyncEngine(
            db = dbA,
            cloudStore = cloudStore,
            deviceIdProvider = { deviceIdA },
            logStore = logA,
            isAppLockEnabledProvider = { true }
        )
        val res = engineA.bootstrapPrimaryStore(storeId)
        assertTrue("Bootstrap must succeed: ${res.exceptionOrNull()?.message}", res.isSuccess)

        val forbiddenKeys = setOf(
            "pinHash", "pinSalt", "pinCode", "mustChangePin",
            "failedAttempts", "lockedUntil", "lastLoginAt",
            "recoveryQuestion", "recoveryAnswer", "biometricEnabled", "patternHash",
            "currentStock", "balance", "imageUri", "activeUserId"
        )

        // Inspect EVERY uploaded document across ALL 9 collections
        assertEquals(9, SyncTableRegistry.TABLES.size)
        for (spec in SyncTableRegistry.TABLES) {
            val docs = cloudStore.getAllDocs(storeId, spec.collectionName)
            assertTrue("Collection ${spec.collectionName} must have uploaded docs", docs.isNotEmpty())
            for (doc in docs) {
                val obj = JSONObject(doc.payload)
                for (forbidden in forbiddenKeys) {
                    assertFalse(
                        "SECURITY VIOLATION: Forbidden key '$forbidden' found in ${spec.collectionName}/${doc.id}: ${doc.payload}",
                        obj.has(forbidden)
                    )
                }
                assertFalse("Raw PIN '7391' must never appear in cloud payload", doc.payload.contains("7391"))
            }
        }
    }

    @Test
    fun tUsersPull_preservesExistingLocalPin_andSetsMustChangePinTrueForNewUsers() = runBlocking {
        seedAllNineEntities(dbA)
        val engineA = SyncEngine(
            db = dbA,
            cloudStore = cloudStore,
            deviceIdProvider = { deviceIdA },
            logStore = logA,
            isAppLockEnabledProvider = { true }
        )
        val engineB = SyncEngine(
            db = dbB,
            cloudStore = cloudStore,
            deviceIdProvider = { deviceIdB },
            logStore = logB,
            isAppLockEnabledProvider = { true }
        )

        engineA.bootstrapPrimaryStore(storeId).getOrThrow()
        engineB.joinSecondaryAndPullAll(storeId, app).getOrThrow()

        // Brand-new user pulled to B has blank PIN and mustChangePin = true
        val newUserOnB = dbB.userDao().getUserById("usr_h1")!!
        assertTrue(newUserOnB.pinHash.isBlank())
        assertTrue(newUserOnB.pinSalt.isBlank())
        assertTrue(newUserOnB.mustChangePin)

        // User sets a local PIN on device B
        val localSaltB = SecurityUtils.generateSalt()
        val localHashB = SecurityUtils.hashPin("4826", localSaltB)
        dbB.syncDao().setApplyingRemote(true)
        try {
            dbB.userDao().updateUser(
                newUserOnB.copy(pinSalt = localSaltB, pinHash = localHashB, mustChangePin = false)
            )
        } finally {
            dbB.syncDao().setApplyingRemote(false)
        }

        // Primary updates fullName of usr_h1 and pushes
        val userA = dbA.userDao().getUserById("usr_h1")!!
        dbA.userDao().updateUser(userA.copy(fullName = "المالك المحدّث"))
        engineA.syncOnce(storeId, isPrimary = true).getOrThrow()

        // Secondary pulls update -> fullName updated, local PIN preserved, mustChangePin stays false
        engineB.syncOnce(storeId, isPrimary = false).getOrThrow()
        val updatedOnB = dbB.userDao().getUserById("usr_h1")!!
        assertEquals("المالك المحدّث", updatedOnB.fullName)
        assertEquals(localHashB, updatedOnB.pinHash)
        assertEquals(localSaltB, updatedOnB.pinSalt)
        assertFalse(updatedOnB.mustChangePin)
    }

    // -------------------------------------------------------------------------
    // 2. Round-trip serialization for ALL 9 entities (Section 2 & 5)
    // -------------------------------------------------------------------------

    @Test
    fun entityJsonCodec_roundTrip_allNineMasterEntities() {
        val cat = CategoryEntity(id = "c1", name = "مشروبات")
        assertEquals(cat.name, EntityJsonCodec.decodeCategory(EntityJsonCodec.encodeCategory(cat)).name)

        val sup = SupplierEntity(id = "s1", name = "مورد 1", phone = "010", email = "s@x.com", address = "القاهرة", balance = 500.0)
        val decSup = EntityJsonCodec.decodeSupplier(EntityJsonCodec.encodeSupplier(sup, excludedFields = setOf("balance")))
        assertEquals(sup.name, decSup.name)
        assertEquals(0.0, decSup.balance, 0.0001)

        val prod = ProductEntity(
            id = "p1", name = "منتج", itemType = "PRODUCT", barcode = "123", sku = "SKU-1",
            buyPrice = 10.0, sellPrice = 25.0, currentStock = 99.0, imageUri = "file:///x.jpg"
        )
        val decProd = EntityJsonCodec.decodeProduct(
            EntityJsonCodec.encodeProduct(prod, excludedFields = setOf("currentStock", "imageUri"))
        )
        assertEquals(prod.name, decProd.name)
        assertEquals(25.0, decProd.sellPrice, 0.0001)
        assertEquals(0.0, decProd.currentStock, 0.0001)
        assertEquals(null, decProd.imageUri)

        val rec = ServiceRecipeItemEntity(id = "r1", serviceId = "p2", materialId = "p1", quantityPerUnit = 3.5)
        val decRec = EntityJsonCodec.decodeServiceRecipeItem(EntityJsonCodec.encodeServiceRecipeItem(rec))
        assertEquals(3.5, decRec.quantityPerUnit, 0.0001)

        val cust = CustomerEntity(id = "cu1", name = "عميل", phone = "011", address = "الجيزة", balance = 200.0)
        val decCust = EntityJsonCodec.decodeCustomer(EntityJsonCodec.encodeCustomer(cust, excludedFields = setOf("balance")))
        assertEquals(cust.name, decCust.name)
        assertEquals(0.0, decCust.balance, 0.0001)

        val acc = AccountEntity(id = "a1", name = "بنك", type = AccountType.BANK.name, balance = 1000.0)
        val decAcc = EntityJsonCodec.decodeAccount(EntityJsonCodec.encodeAccount(acc, excludedFields = setOf("balance")))
        assertEquals(acc.name, decAcc.name)
        assertEquals(0.0, decAcc.balance, 0.0001)

        val usr = UserEntity(id = "u1", username = "sales1", fullName = "مبيعات", role = UserRole.SALES.name, pinHash = "secretHash", pinSalt = "secretSalt")
        val usrJson = EntityJsonCodec.encodeUser(usr, includeCredentials = false)
        assertFalse(usrJson.has("pinHash"))
        assertFalse(usrJson.has("pinSalt"))
        val decUsr = EntityJsonCodec.decodeUserForSync(usrJson, existing = null)
        assertEquals("sales1", decUsr.username)
        assertTrue(decUsr.mustChangePin)

        val st = StoreSettingsEntity(id = 1, storeName = "متجري", currencySymbol = "ج.م", activeUserId = "u1")
        val decSt = EntityJsonCodec.decodeStoreSettings(
            EntityJsonCodec.encodeStoreSettings(st, excludedFields = setOf("activeUserId"))
        )
        assertEquals("متجري", decSt.storeName)
        assertEquals("ج.م", decSt.currencySymbol)
        assertEquals(null, decSt.activeUserId)

        val note = NoteEntity(id = "n1", title = "تذكير", content = "جرد المخزن")
        val decNote = EntityJsonCodec.decodeNote(EntityJsonCodec.encodeNote(note))
        assertEquals("تذكير", decNote.title)
        assertEquals("جرد المخزن", decNote.content)
    }

    // -------------------------------------------------------------------------
    // 3. App Lock enforcement & Restore/Wipe suspension (Section 2)
    // -------------------------------------------------------------------------

    @Test
    fun syncEngine_refusesSyncWhenAppLockDisabled_andPausesDuringRestore() = runBlocking {
        seedAllNineEntities(dbA)
        var appLockOn = false
        val engine = SyncEngine(
            db = dbA,
            cloudStore = cloudStore,
            deviceIdProvider = { deviceIdA },
            logStore = logA,
            isAppLockEnabledProvider = { appLockOn }
        )

        // Blocked while app lock is OFF
        val blockedBootstrap = engine.bootstrapPrimaryStore(storeId)
        assertTrue(blockedBootstrap.isFailure)
        assertTrue(blockedBootstrap.exceptionOrNull()?.message?.contains("APP_LOCK_REQUIRED") == true)

        val blockedSync = engine.syncOnce(storeId, isPrimary = true)
        assertTrue(blockedSync.isFailure)
        assertTrue(blockedSync.exceptionOrNull()?.message?.contains("APP_LOCK_REQUIRED") == true)

        // Enable app lock -> succeeds
        appLockOn = true
        assertTrue(engine.bootstrapPrimaryStore(storeId).isSuccess)

        // Pause during restore -> sync is blocked
        engine.pauseForRestore()
        assertTrue(engine.isPausedForRestore())
        val pausedSync = engine.syncOnce(storeId, isPrimary = true)
        assertTrue(pausedSync.isFailure)
        assertTrue(pausedSync.exceptionOrNull()?.message?.contains("SYNC_PAUSED_FOR_RESTORE") == true)

        // Resume -> sync works again
        engine.resumeAfterRestore()
        assertFalse(engine.isPausedForRestore())
        assertTrue(engine.syncOnce(storeId, isPrimary = true).isSuccess)
    }

    @Test
    fun cloudSyncManager_requiresExplicitConfirmationAfterRestoreOrWipe_andBlocksWithoutAppLock() = runBlocking {
        fakeIdentity.setIdentityForTest(CloudIdentity(uid = storeId, email = "owner@store.com"))
        var appLockOn = true
        val devIdentity = DeviceIdentity(app)
        val engine = SyncEngine(
            db = dbA,
            cloudStore = cloudStore,
            deviceIdProvider = { devIdentity.deviceId },
            logStore = logA,
            isAppLockEnabledProvider = { appLockOn }
        )
        val manager = CloudSyncManager(
            appContext = app,
            backend = fakeBackend,
            deviceIdentity = devIdentity,
            prefs = CloudSyncPrefs(app),
            syncEngine = engine,
            logStore = logA
        )
        manager.isAppLockEnabledProvider = { appLockOn }
        manager.setExperimentalConsentAccepted(true)

        // Create primary store + complete bootstrap
        assertTrue(manager.createStoreAsPrimary("متجر الأمان").isSuccess)
        assertTrue(manager.bootstrapPrimaryStore().isSuccess)

        // Simulate restore -> marks requiresExplicitSyncConfirmation = true
        manager.markRequiresExplicitSyncConfirmation("تمت استعادة نسخة احتياطية")
        assertTrue(manager.state.value.requiresExplicitSyncConfirmation)

        // Sync blocked until user explicitly confirms
        val blockedAfterRestore = manager.syncMasterDataNow()
        assertTrue(blockedAfterRestore.isFailure)
        assertEquals("SYNC_CONFIRMATION_REQUIRED", blockedAfterRestore.exceptionOrNull()?.message)
        assertTrue(manager.state.value.errorMessageAr?.contains("أكّد المتابعة") == true)

        // User explicitly confirms -> flag clears and sync succeeds
        manager.confirmSyncAfterRestoreOrWipe()
        assertFalse(manager.state.value.requiresExplicitSyncConfirmation)
        val afterConfirm = manager.syncMasterDataNow()
        assertTrue("Sync after explicit confirm must succeed: ${afterConfirm.exceptionOrNull()?.message}", afterConfirm.isSuccess)

        // Turning off app lock blocks sync with APP_LOCK_REQUIRED and clear Arabic message
        appLockOn = false
        val appLockBlocked = manager.syncMasterDataNow()
        assertTrue(appLockBlocked.isFailure)
        assertEquals("APP_LOCK_REQUIRED", appLockBlocked.exceptionOrNull()?.message)
        assertTrue(manager.state.value.errorMessageAr?.contains("قفل التطبيق") == true)
    }

    // -------------------------------------------------------------------------
    // 4. Secondary device blocked from writing t_users at backend rules level
    // -------------------------------------------------------------------------

    @Test
    fun inMemoryCloudStore_rejectsSecondaryDeviceWritingToUsersCollection() = runBlocking {
        fakeIdentity.setIdentityForTest(CloudIdentity(uid = storeId, email = "owner@store.com"))
        fakeBackend.createStoreAsPrimary("متجر", deviceIdA, "الأساسي", "1.0").getOrThrow()
        val fakeUserDoc = SyncRemoteDoc(
            id = "usr_injected",
            payload = "{\"id\":\"usr_injected\",\"username\":\"hacker\"}",
            updatedAt = System.currentTimeMillis(),
            deviceId = deviceIdB,
            deleted = false
        )
        val usersCollection = SyncTableRegistry.TABLES.first { it.tableName == SyncTableRegistry.TABLE_USERS }.collectionName
        assertEquals("t_users", usersCollection)
        val res = cloudStore.pushBatch(storeId, usersCollection, listOf(fakeUserDoc))
        assertTrue("Secondary device must be denied writing t_users", res.isFailure)
        assertTrue(res.exceptionOrNull()?.message?.contains("PERMISSION_DENIED") == true)
    }

    // -------------------------------------------------------------------------
    // 5. SyncLogStore sensitive data redaction (Section 2 & 3)
    // -------------------------------------------------------------------------

    @Test
    fun syncLogStore_redactsSensitiveTokensAndCredentialsAutomatically() {
        logA.append(
            table = "t_users",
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
    // 6. Google Drive: drive.appdata, encrypted-only, local-first, size+hash verify,
    //    10-backup rotation preserving foreign files, 401 reauth (Section 4 & 5)
    // -------------------------------------------------------------------------

    @Test
    fun googleDrive_usesAppDataScope_andRejectsPlaintextUpload() = runBlocking {
        assertEquals("https://www.googleapis.com/auth/drive.appdata", GoogleDriveManager.SCOPE_DRIVE_APPDATA)

        val transport = FakeDriveTransport()
        val dm = GoogleDriveManager(app, dbA, transport)
        dm.mockTokenProvider = { "tok_1" }
        dm.setConnectedAccount("owner@gmail.com")

        // Plaintext upload rejected without hitting network
        val plainRes = dm.uploadBackupBytes("{\"plain\":true}".toByteArray(), isEncrypted = false)
        assertTrue(plainRes.isFailure)
        assertTrue(transport.files.isEmpty())

        // Even if isEncrypted=true is spoofed with plaintext bytes, rejected!
        val spoofedRes = dm.uploadBackupBytes("{\"plain\":true}".toByteArray(), isEncrypted = true)
        assertTrue(spoofedRes.isFailure)
        assertTrue(transport.files.isEmpty())

        // Blank or short password rejected on uploadCurrentDatabase
        assertTrue(dm.uploadCurrentDatabase(dbA, null).isFailure)
        assertTrue(dm.uploadCurrentDatabase(dbA, "short").isFailure)
    }

    @Test
    fun googleDrive_writesLocalFirst_andPreservesLocalBackupOnUploadFailure(): Unit = runBlocking {
        seedAllNineEntities(dbA)
        val transport = FakeDriveTransport().apply {
            shouldFailNext = true
            overrideFailureCode = 503
        }
        val localDir = File(app.cacheDir, "test_local_first_${System.currentTimeMillis()}").apply { mkdirs() }
        val dm = GoogleDriveManager(app, dbA, transport)
        dm.mockTokenProvider = { "tok_1" }
        dm.setConnectedAccount("owner@gmail.com")

        val res = dm.uploadCurrentDatabase(dbA, "StrongPass123!", localDirOverride = localDir)
        assertTrue("Upload must fail on 503", res.isFailure)

        // Local encrypted backup MUST exist and remain intact on disk
        val localFiles = localDir.listFiles()?.filter { it.isFile && !it.name.endsWith(".tmp") } ?: emptyList()
        assertEquals("Local backup must be created and preserved after upload failure", 1, localFiles.size)
        val localBytes = localFiles.first().readBytes()
        assertTrue("Local backup must be encrypted", BackupHelper.isBackupPayloadEncrypted(localBytes))
        localDir.deleteRecursively()
        Unit
    }

    @Test
    fun googleDrive_verifiesPostUploadSizeAndHash_andCleansUpCorruptedUpload() = runBlocking {
        val transport = FakeDriveTransport()
        val dm = GoogleDriveManager(app, dbA, transport)
        dm.mockTokenProvider = { "tok_1" }
        dm.setConnectedAccount("owner@gmail.com")

        val encBytes = SecurityUtils.encryptBackupBytes("{\"version\":2}".toByteArray(), "VerifyPass123!")

        // 1. Corrupt returned size -> fails and removes bad remote file
        transport.corruptReturnedSize = true
        val badSizeRes = dm.uploadBackupBytes(encBytes, isEncrypted = true, customFileName = "matgari_backup_badsize.db.crypt")
        assertTrue("Size mismatch must fail verification", badSizeRes.isFailure)
        assertTrue("Corrupted remote file must be cleaned up", transport.files.isEmpty())
        transport.corruptReturnedSize = false

        // 2. Corrupt returned MD5 -> fails and removes bad remote file
        transport.corruptReturnedMd5 = true
        val badMd5Res = dm.uploadBackupBytes(encBytes, isEncrypted = true, customFileName = "matgari_backup_badmd5.db.crypt")
        assertTrue("MD5 mismatch must fail verification", badMd5Res.isFailure)
        assertTrue("Corrupted remote file must be cleaned up", transport.files.isEmpty())
        transport.corruptReturnedMd5 = false

        // 3. Valid upload passes size + MD5 + SHA-256 verification and lands in appDataFolder
        val okRes = dm.uploadBackupBytes(encBytes, isEncrypted = true, customFileName = "matgari_backup_ok.db.crypt")
        assertTrue("Valid upload must pass verification", okRes.isSuccess)
        assertEquals(listOf(GoogleDriveManager.APP_DATA_FOLDER), transport.lastUploadParents)
        assertEquals(GoogleDriveManager.sha256Hex(encBytes), okRes.getOrThrow().sha256)
    }

    @Test
    fun googleDrive_retainsLast10MatgariBackups_andNeverDeletesForeignFiles() = runBlocking {
        val transport = FakeDriveTransport()
        val foreign1 = transport.seedForeignFile(id = "foreign_1", name = "other_settings.json")
        val foreign2 = transport.seedForeignFile(id = "foreign_2", name = "notes_sync.dat")

        val dm = GoogleDriveManager(app, dbA, transport)
        dm.mockTokenProvider = { "tok_1" }
        dm.setConnectedAccount("owner@gmail.com")
        assertEquals(10, dm.getRetentionCount())

        // Upload 12 encrypted Matgari backups
        for (i in 1..12) {
            val enc = SecurityUtils.encryptBackupBytes("{\"seq\":$i}".toByteArray(), "RotatePass123!")
            val name = "matgari_backup_${String.format("%02d", i)}.db.crypt"
            val r = dm.uploadBackupBytes(enc, isEncrypted = true, customFileName = name)
            assertTrue("Upload $i must succeed", r.isSuccess)
        }

        // Only 10 newest Matgari backups remain (03..12)
        val listed = dm.listBackups().getOrThrow()
        assertEquals(10, listed.size)
        val remainingNames = listed.map { it.name }.toSet()
        assertFalse("Oldest backup 01 must be pruned", remainingNames.contains("matgari_backup_01.db.crypt"))
        assertFalse("Second oldest backup 02 must be pruned", remainingNames.contains("matgari_backup_02.db.crypt"))
        assertTrue("Newest backup 12 must be retained", remainingNames.contains("matgari_backup_12.db.crypt"))

        // Foreign files MUST still exist untouched in transport
        assertNotNull("Foreign file 1 must NEVER be deleted", transport.files[foreign1.id])
        assertNotNull("Foreign file 2 must NEVER be deleted", transport.files[foreign2.id])
    }

    @Test
    fun googleDrive_expiredAuth401_setsNeedsReauthWithArabicNotice_andWritesNothing() = runBlocking {
        val transport = FakeDriveTransport().apply {
            failCountRemaining = 2
            overrideFailureCode = 401
        }
        val dm = GoogleDriveManager(app, dbA, transport)
        dm.mockTokenProvider = { "expired_token" }
        dm.setConnectedAccount("owner@gmail.com")

        val enc = SecurityUtils.encryptBackupBytes("{\"v\":1}".toByteArray(), "ReauthPass123!")
        val res = dm.uploadBackupBytes(enc, isEncrypted = true, customFileName = "matgari_backup_reauth.db.crypt")
        assertTrue(res.isFailure)
        assertTrue("needsReauth must be true", dm.state.value.needsReauth)
        assertTrue("Error message must contain أعد الربط", dm.getLastError()?.contains("أعد الربط") == true)
        assertTrue("No file must be written on auth failure", transport.files.isEmpty())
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
        // Encryption is OFF -> creates unencrypted local backup
        assertFalse(testAutoBackup.isEncryptionEnabled())
        assertTrue(testAutoBackup.executeAutoBackupNow().isSuccess)

        val transport = FakeDriveTransport()
        val dm = GoogleDriveManager(app, dbA, transport)
        dm.mockTokenProvider = { "tok_1" }
        dm.setConnectedAccount("owner@gmail.com")
        dm.setAutoUploadEnabled(true)

        DriveUploadWorker.autoBackupManagerProviderForTesting = { testAutoBackup }
        DriveUploadWorker.driveManagerProviderForTesting = { dm }

        val worker = androidx.work.testing.TestListenableWorkerBuilder<DriveUploadWorker>(app).build()
        val result = worker.doWork()

        assertEquals(androidx.work.ListenableWorker.Result.failure(), result)
        assertTrue("Unencrypted backup must NOT be uploaded to Drive", transport.files.isEmpty())
        assertTrue("Error must explain encryption requirement", dm.getLastError()?.contains("غير مشفرة") == true)
        assertTrue("Local backup file must remain intact", localDir.listFiles()?.isNotEmpty() == true)
        localDir.deleteRecursively()
        Unit
    }
}
