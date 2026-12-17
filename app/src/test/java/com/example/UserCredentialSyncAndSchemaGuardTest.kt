package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.*
import com.example.core.security.AuthManager
import com.example.core.security.BiometricSettingsManager
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.util.BackupHelper
import com.example.util.EntityJsonCodec
import com.example.util.SecurityUtils
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class UserCredentialSyncAndSchemaGuardTest {

    private lateinit var app: MatgariApp
    private lateinit var transport: InMemoryDriveSyncTransport
    private val openDbs = mutableListOf<AppDatabase>()
    private var nowMs = 1_750_000_000_000L

    private val token = "fake_drive_access_token"
    private val storeId = "store_cred_sync_test"
    private val syncPassword = "StrongStoreSync#2026"

    private data class DeviceHarness(
        val id: String,
        val db: AppDatabase,
        val repo: StoreRepository,
        val keyStore: SyncKeyStore,
        val auth: AuthManager,
        val bio: BiometricSettingsManager,
        var engine: SyncEngine
    )

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        transport = InMemoryDriveSyncTransport()
    }

    @After
    fun tearDown() {
        openDbs.forEach { runCatching { it.close() } }
        openDbs.clear()
    }

    private fun createDevice(
        id: String,
        name: String,
        customTransport: DriveSyncTransport = transport,
        onInvalidated: (suspend () -> Unit)? = null
    ): DeviceHarness {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        openDbs.add(db)
        val ksPrefs = "ks_cred_$id"
        app.getSharedPreferences(ksPrefs, Context.MODE_PRIVATE).edit().clear().commit()
        val keyStore = SyncKeyStore(app, ksPrefs)
        app.getSharedPreferences("matgari_auth_lockout_cred_$id", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("${AuthManager.SECURITY_PREFS_NAME}_cred_$id", Context.MODE_PRIVATE).edit().clear().commit()
        val auth = AuthManager.createForTesting(app, db, prefsSuffix = "cred_$id") { nowMs }
        val bio = auth.biometricSettings
        val repo = StoreRepository(db)

        val defaultInvalidated: suspend () -> Unit = {
            auth.onCurrentUserRemovedFromSync()
        }

        val engine = SyncEngine(
            db = db,
            transport = customTransport,
            keyStore = keyStore,
            deviceIdProvider = { id },
            deviceNameProvider = { name },
            currentUserIdProvider = { auth.currentUser.value?.id ?: auth.pendingPinChangeUser.value?.id },
            onCurrentUserInvalidated = onInvalidated ?: defaultInvalidated,
            clock = { nowMs },
            retryBaseDelayMs = 1L
        )
        return DeviceHarness(id, db, repo, keyStore, auth, bio, engine)
    }

    private suspend fun insertHashedUser(
        db: AppDatabase,
        id: String,
        username: String,
        fullName: String,
        role: UserRole,
        pin: String,
        permissions: String = if (role == UserRole.ADMIN) Permissions.getAllPermissions().joinToString(",") else Permissions.POS_SELL,
        mustChangePin: Boolean = false
    ): UserEntity {
        val salt = SecurityUtils.generateSalt()
        val hash = SecurityUtils.hashPin(pin, salt)
        val user = UserEntity(
            id = id,
            username = username,
            pinCode = "",
            pinHash = hash,
            pinSalt = salt,
            mustChangePin = mustChangePin,
            fullName = fullName,
            role = role.name,
            permissions = permissions,
            isActive = true,
            createdAt = nowMs,
            updatedAt = nowMs
        )
        db.userDao().insertUser(user)
        return user
    }

    private suspend fun connectPeer(peer: DeviceHarness, initialChoice: InitialSyncChoice? = null): ConnectToStoreResult {
        return peer.engine.connectToExistingStore(
            accessToken = token,
            syncPassword = syncPassword,
            initialChoice = initialChoice
        ).getOrThrow()
    }

    // =========================================================================
    // 1. Schema Completeness Guard Test (over compiled AppDatabase schema)
    // =========================================================================

    @Test
    fun schemaCompletenessGuard_everyAppDatabaseEntityIsEitherSyncedOrDocumentedLocalOnly() {
        val inspectDb = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        openDbs += inspectDb

        val sqlite = inspectDb.openHelper.writableDatabase
        val discoveredTables = mutableSetOf<String>()
        sqlite.query(
            "SELECT name FROM sqlite_master WHERE type = 'table' " +
                "AND name NOT LIKE 'sqlite_%' " +
                "AND name NOT LIKE 'android_%' " +
                "AND name != 'room_master_table'"
        ).use { cursor ->
            while (cursor.moveToNext()) {
                discoveredTables += cursor.getString(0)
            }
        }
        assertTrue("يجب اكتشاف جداول AppDatabase من مخطط SQLite", discoveredTables.size >= 30)

        val localOnly = SyncTableRegistry.DOCUMENTED_LOCAL_ONLY_TABLES
        val synced = SyncTableRegistry.ALL_TABLE_NAMES

        val overlap = synced.intersect(localOnly)
        assertTrue("تداخل غير مسموح بين الجداول المزامنة والمحلية: $overlap", overlap.isEmpty())

        val unregistered = discoveredTables - synced - localOnly
        val staleRegistry = (synced + localOnly) - discoveredTables
        assertTrue("جداول جديدة في AppDatabase غير مسجّلة في SyncTableRegistry: $unregistered", unregistered.isEmpty())
        assertTrue("جداول مسجّلة في SyncTableRegistry لم تعد موجودة في AppDatabase: $staleRegistry", staleRegistry.isEmpty())
        assertEquals(discoveredTables - localOnly, synced.toSet())

        val usersSpec = SyncTableRegistry.BY_TABLE_NAME[SyncTableRegistry.TABLE_USERS]!!
        assertEquals(EntityJsonCodec.USER_SYNC_EXCLUDED_FIELDS, usersSpec.excludedColumns)
        assertTrue("pinCode" in usersSpec.excludedColumns)
        assertTrue("failedAttempts" in usersSpec.excludedColumns)
        assertTrue("lockedUntil" in usersSpec.excludedColumns)
        assertTrue("biometricEnabled" in usersSpec.excludedColumns)
        assertTrue("patternHash" in usersSpec.excludedColumns)
        assertFalse("pinHash" in usersSpec.excludedColumns)
        assertFalse("pinSalt" in usersSpec.excludedColumns)
        assertFalse("mustChangePin" in usersSpec.excludedColumns)

        val customersSpec = SyncTableRegistry.BY_TABLE_NAME[SyncTableRegistry.TABLE_CUSTOMERS]!!
        assertTrue("balance" in customersSpec.excludedColumns)
        assertTrue("phoneNormalized" in customersSpec.excludedColumns)

        val productsSpec = SyncTableRegistry.BY_TABLE_NAME[SyncTableRegistry.TABLE_PRODUCTS]!!
        assertTrue("currentStock" in productsSpec.excludedColumns)
        assertTrue("imageUri" in productsSpec.excludedColumns)

        val salesSpec = SyncTableRegistry.BY_TABLE_NAME[SyncTableRegistry.TABLE_SALES]!!
        assertTrue(salesSpec.excludedColumns.containsAll(SyncTableRegistry.SALE_EXCLUDED_MUTABLE_COLUMNS))

        val purchasesSpec = SyncTableRegistry.BY_TABLE_NAME[SyncTableRegistry.TABLE_PURCHASES]!!
        assertTrue(purchasesSpec.excludedColumns.containsAll(SyncTableRegistry.PURCHASE_EXCLUDED_MUTABLE_COLUMNS))
    }

    // =========================================================================
    // 2. Equal-Peer Users Sync -> Same PINs Work + Lockout Is Per-Device
    // =========================================================================

    @Test
    fun scenario1_equalPeerUsersSync_samePinsWork_wrongPinFails_andLockoutIsPerDevice() = runBlocking {
        val devA = createDevice("dev_A1", "جهاز A")
        val devB = createDevice("dev_B1", "جهاز B")

        val admin = insertHashedUser(devA.db, "u_admin", "owner", "مدير المتجر", UserRole.ADMIN, "7418")
        val cashier = insertHashedUser(devA.db, "u_cashier", "cashier1", "كاشير الصباح", UserRole.SALES, "8529")

        devA.engine.createNewStore(token, storeId, "متجر الأمل", syncPassword, admin).getOrThrow()
        assertTrue(connectPeer(devB) is ConnectToStoreResult.Connected)

        val usersB = devB.db.userDao().getAllUsersList().associateBy { it.id }
        assertEquals(setOf("u_admin", "u_cashier"), usersB.keys)
        assertEquals(admin.pinHash, usersB["u_admin"]!!.pinHash)
        assertEquals(cashier.pinHash, usersB["u_cashier"]!!.pinHash)

        assertTrue(devB.auth.login("u_admin", "7418").isSuccess)
        devB.auth.logout()
        assertTrue(devB.auth.login("u_cashier", "8529").isSuccess)
        devB.auth.logout()

        // 5 محاولات خاطئة تقفل B فقط ولا تؤثر على A أبداً
        repeat(5) {
            assertTrue(devB.auth.login("u_cashier", "9999").isFailure)
        }
        assertTrue("يجب قفل الجهاز B بعد 5 محاولات خاطئة", devB.auth.isLockedOut())
        assertTrue(devB.auth.login("u_cashier", "8529").isFailure)

        assertFalse("يجب ألا يتأثر الجهاز A بمحاولات B", devA.auth.isLockedOut())
        assertTrue(devA.auth.login("u_cashier", "8529").isSuccess)
    }

    // =========================================================================
    // 3. Post-Link Does NOT Force Logout, Enable App Lock, or Wipe Biometrics/Patterns
    // =========================================================================

    @Test
    fun scenario2_equalPeerJoin_doesNotForceLogoutOrEnableAppLockOrWipeBiometrics() = runBlocking {
        val devA = createDevice("dev_A2", "جهاز A")
        val devB = createDevice("dev_B2", "جهاز B")

        val ownerOnA = insertHashedUser(devA.db, "u_owner", "owner", "المالك", UserRole.ADMIN, "6194")
        devA.engine.createNewStore(token, storeId, "متجر النخبة", syncPassword, ownerOnA).getOrThrow()

        // الجهاز B يعمل بدون قفل تطبيق ومع بصمة ونقش مفعّلين لمستخدم محلي
        devB.auth.setAppLockEnabled(false)
        devB.bio.setBiometricEnabledForUser("u_owner", true)
        assertTrue(devB.bio.savePatternForUser("u_owner", listOf(0, 1, 2, 5, 8)).isSuccess)

        // الانضمام يتم بصمت وبلا أي إجبار على تفعيل القفل أو مسح البصمة
        val outcome = connectPeer(devB)
        assertTrue(outcome is ConnectToStoreResult.Connected)

        assertFalse("الربط لا يُجبر تفعيل قفل التطبيق", devB.auth.appLockEnabled.value)
        assertTrue("الربط لا يمسح إعدادات البصمة المحلية", devB.bio.isBiometricEnabledForUser("u_owner"))
        assertTrue("الربط لا يمسح النقش المحلي", devB.bio.hasPatternForUser("u_owner"))
        assertEquals(1, devB.db.userDao().getAllUsersList().size)
        assertTrue(devB.auth.login("u_owner", "6194").isSuccess)
    }

    // =========================================================================
    // 4. Any Equal Peer Can Change PIN, Add/Edit/Deactivate Users -> Syncs Everywhere
    // =========================================================================

    @Test
    fun scenario3_anyEqualPeerCanChangePinAndManageUsers_syncsToAllPeers_andDeactivationInvalidatesSession() = runBlocking {
        var peerAInvalidatedCount = 0
        val devA = createDevice("dev_A3", "جهاز A", onInvalidated = { peerAInvalidatedCount++ })
        val devB = createDevice("dev_B3", "جهاز B")
        val devC = createDevice("dev_C3", "جهاز C")

        val admin = insertHashedUser(devA.db, "u_admin", "owner", "المدير", UserRole.ADMIN, "7418")
        insertHashedUser(devA.db, "u_cashier", "cash1", "كاشير 1", UserRole.SALES, "8529")

        devA.engine.createNewStore(token, storeId, "متجر الفروع", syncPassword, admin).getOrThrow()
        assertTrue(connectPeer(devB) is ConnectToStoreResult.Connected)
        assertTrue(connectPeer(devC) is ConnectToStoreResult.Connected)

        assertTrue(devA.auth.login("u_cashier", "8529").isSuccess)
        assertTrue(devB.auth.login("u_cashier", "8529").isSuccess)

        // 1) تغيير رمز PIN من الجهاز B ينتشر إلى A و C دون قطع الجلسة المفتوحة
        nowMs += 5_000L
        assertTrue(devB.auth.changePin("u_cashier", "6391").isSuccess)
        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()
        devC.engine.syncNow(token).getOrThrow()

        assertEquals("تغيير PIN عن بُعد لا يقطع الجلسة المفتوحة", 0, peerAInvalidatedCount)
        assertEquals("u_cashier", devA.auth.currentUser.value?.id)

        devA.auth.logout()
        assertTrue(devA.auth.login("u_cashier", "8529").isFailure)
        assertTrue(devA.auth.login("u_cashier", "6391").isSuccess)
        assertTrue(devC.auth.login("u_cashier", "6391").isSuccess)

        // 2) إضافة مستخدم جديد من الجهاز B (كجهاز متساوٍ تماماً) ينتشر إلى A و C
        nowMs += 5_000L
        val adminOnB = devB.db.userDao().getUserById("u_admin")!!
        val newStaff = UserEntity(
            id = "u_staff_from_b",
            username = "staff_b",
            fullName = "موظف جديد من B",
            role = UserRole.SALES.name,
            permissions = Permissions.POS_SELL,
            isActive = true
        )
        devB.repo.saveUser(newStaff, newPin = "5193", isNew = true, currentUser = adminOnB)
        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()
        devC.engine.syncNow(token).getOrThrow()

        assertNotNull("المستخدم المضاف من B يصل إلى A", devA.db.userDao().getUserById("u_staff_from_b"))
        assertNotNull("المستخدم المضاف من B يصل إلى C", devC.db.userDao().getUserById("u_staff_from_b"))

        // 3) إعادة تعيين رقم الكاشير من B (mustChangePin = true) تجبره على تغيير الرقم عند الدخول على A
        nowMs += 5_000L
        val cashierOnB = devB.db.userDao().getUserById("u_cashier")!!
        devB.repo.saveUser(cashierOnB, newPin = "3692", isNew = false, currentUser = adminOnB)
        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()

        devA.auth.logout()
        val tempLogin = devA.auth.login("u_cashier", "3692")
        assertTrue(tempLogin.isFailure)
        assertEquals("u_cashier", devA.auth.pendingPinChangeUser.value?.id)

        // 4) تعطيل المستخدم من B يبطل جلسته المفتوحة على C عند المزامنة
        nowMs += 5_000L
        val cashierLatestB = devB.db.userDao().getUserById("u_cashier")!!
        devB.repo.saveUser(cashierLatestB.copy(isActive = false), newPin = null, isNew = false, currentUser = adminOnB)
        devB.engine.syncNow(token).getOrThrow()
        val pullReportC = devC.engine.syncNow(token).getOrThrow()

        assertTrue("تعطيل المستخدم يجب أن يبطل جلسته النشطة على C", pullReportC.currentUserInvalidated)
        assertNull(devC.auth.currentUser.value)
        assertTrue(devC.auth.login("u_cashier", "3692").isFailure)
    }

    // =========================================================================
    // 5. Payload, Drive Ciphertext & Log Security Audit
    // =========================================================================

    @Test
    fun scenario4_securityAudit_neverExposesPlaintextPinOrCredentialsOnDriveOrLogs() = runBlocking {
        val devA = createDevice("dev_A5", "جهاز A")
        val devB = createDevice("dev_B5", "جهاز B")

        val admin = insertHashedUser(devA.db, "u_admin", "owner", "المدير", UserRole.ADMIN, "7418")
        devA.engine.createNewStore(token, storeId, "متجر التشفير", syncPassword, admin).getOrThrow()
        assertTrue(connectPeer(devB) is ConnectToStoreResult.Connected)

        nowMs += 5_000L
        devB.auth.changePin("u_admin", "9513").getOrThrow()
        devB.engine.syncNow(token).getOrThrow()

        val updatedAdmin = devB.db.userDao().getUserById("u_admin")!!

        val allFiles = transport.listFiles(token).files
        assertTrue(allFiles.isNotEmpty())
        for (file in allFiles) {
            val rawText = String(transport.downloadFile(token, file.id), Charsets.ISO_8859_1)
            assertFalse("الرقم السري 7418 لا يجوز ظهوره في ${file.name}", rawText.contains("7418"))
            assertFalse("الرقم السري 9513 لا يجوز ظهوره في ${file.name}", rawText.contains("9513"))
            assertFalse("pinHash النصي لا يجوز ظهوره خارج التشفير في ${file.name}", rawText.contains(admin.pinHash))
            assertFalse("pinHash المحدّث لا يجوز ظهوره خارج التشفير في ${file.name}", rawText.contains(updatedAdmin.pinHash))
            assertFalse("pinSalt لا يجوز ظهوره خارج التشفير في ${file.name}", rawText.contains(admin.pinSalt))
            assertFalse("syncPassword لا يجوز ظهوره في ${file.name}", rawText.contains(syncPassword))
        }

        val logStore = SyncLogStore(prefs = null)
        logStore.append("users", "sync", "pinHash=aaa111 pinSalt=bbb222 recoveryHash=ccc333 biometricKey=ddd444 Bearer secret_tok")
        val entry = logStore.getEntries().first().result
        assertFalse(entry.contains("aaa111"))
        assertFalse(entry.contains("bbb222"))
        assertFalse(entry.contains("ccc333"))
        assertFalse(entry.contains("ddd444"))
        assertFalse(entry.contains("secret_tok"))
    }

    // =========================================================================
    // 6. Failed Pull During Peer Join Keeps Local DB Intact & Retry Succeeds
    // =========================================================================

    @Test
    fun scenario5_failedPullDuringPeerJoin_keepsLocalDbIntact_andRetrySucceeds() = runBlocking {
        var failSnapshotDownload = false
        val flakyTransport = object : DriveSyncTransport by transport {
            override suspend fun downloadFile(accessToken: String, fileId: String): ByteArray {
                if (failSnapshotDownload) {
                    throw IOException("NETWORK_TIMEOUT_SIMULATED")
                }
                return transport.downloadFile(accessToken, fileId)
            }
        }

        val devA = createDevice("dev_A6", "جهاز A")
        val devB = createDevice("dev_B6", "جهاز B", customTransport = flakyTransport)

        val ownerA = insertHashedUser(devA.db, "u_real_owner", "owner", "المالك", UserRole.ADMIN, "7418")
        devA.db.productDao().insertProduct(ProductEntity(id = "cloud_p1", name = "منتج السحابة", sellPrice = 80.0))
        devA.engine.createNewStore(token, storeId, "متجر الموثوقية", syncPassword, ownerA).getOrThrow()

        // الجهاز B لديه مستخدم محلي ومنتج محلي قبل محاولة الربط
        insertHashedUser(devB.db, "local_temp_admin", "local", "مستخدم محلي", UserRole.ADMIN, "2580")
        devB.db.productDao().insertProduct(ProductEntity(id = "local_p1", name = "منتج محلي قبل الربط", sellPrice = 50.0))

        // حقن فشل أثناء تحميل اللقطة عند اختيار USE_CLOUD
        failSnapshotDownload = true
        val failedJoin = devB.engine.connectToExistingStore(
            accessToken = token,
            syncPassword = syncPassword,
            initialChoice = InitialSyncChoice.USE_CLOUD
        )
        assertTrue("يجب أن يفشل الربط عند انقطاع تحميل اللقطة", failedJoin.isFailure)

        // قاعدة البيانات المحلية لم تُمسح وتبقى سليمة تماماً
        assertNotNull(devB.db.userDao().getUserById("local_temp_admin"))
        assertNotNull(devB.db.productDao().getProductById("local_p1"))

        // إعادة المحاولة بعد عودة الاتصال -> تنجح وتستبدل ذرياً
        failSnapshotDownload = false
        val retryJoin = devB.engine.connectToExistingStore(
            accessToken = token,
            syncPassword = syncPassword,
            initialChoice = InitialSyncChoice.USE_CLOUD
        )
        assertTrue("يجب نجاح إعادة المحاولة: ${retryJoin.exceptionOrNull()}", retryJoin.isSuccess)
        assertNull(devB.db.userDao().getUserById("local_temp_admin"))
        assertNotNull(devB.db.userDao().getUserById("u_real_owner"))
        assertNotNull(devB.db.productDao().getProductById("cloud_p1"))
        assertTrue(devB.auth.login("u_real_owner", "7418").isSuccess)
    }

    // =========================================================================
    // 7. BackupHelper Stays Credential-Free & Restore Preserves Local Login Credentials
    // =========================================================================

    @Test
    fun scenario6_backupHelper_neverExportsCredentials_andRestorePreservesLocalLoginCredentials() = runBlocking {
        val devA = createDevice("dev_A7", "جهاز A")
        val admin = insertHashedUser(devA.db, "u_admin", "owner", "المدير", UserRole.ADMIN, "7418")

        val backupJson = BackupHelper.createFullBackupJson(devA.db)
        assertFalse("النسخة الاحتياطية لا يجوز أن تحتوي pinHash", backupJson.contains("pinHash"))
        assertFalse("النسخة الاحتياطية لا يجوز أن تحتوي pinSalt", backupJson.contains("pinSalt"))
        assertFalse("النسخة الاحتياطية لا يجوز أن تحتوي pinCode", backupJson.contains("pinCode"))
        assertFalse("النسخة الاحتياطية لا يجوز أن تحتوي قيمة الهاش", backupJson.contains(admin.pinHash))

        val outcome = BackupHelper.restoreBackupJsonWithDetails(devA.db, backupJson)
        assertTrue("يجب نجاح استعادة النسخة الاحتياطية: ${outcome.message}", outcome.success)

        val restoredUser = devA.db.userDao().getUserById("u_admin")!!
        assertEquals("يجب الحفاظ على pinHash المحلي عند الاستعادة", admin.pinHash, restoredUser.pinHash)
        assertEquals("يجب الحفاظ على pinSalt المحلي عند الاستعادة", admin.pinSalt, restoredUser.pinSalt)
        assertTrue(devA.auth.login("u_admin", "7418").isSuccess)
    }

    // =========================================================================
    // 8. Segment Filename vs Line deviceId Integrity Check
    // =========================================================================

    @Test
    fun scenario7_mismatchedSegmentDeviceId_rejectedByApplier() = runBlocking {
        val devA = createDevice("dev_A8", "جهاز A")
        nowMs += 5_000L

        val mismatchedLine = SyncLogLine(
            table = SyncTableRegistry.TABLE_CATEGORIES,
            id = "cat_mismatched",
            op = "UPSERT",
            hlc = String.format("%013d-0001-dev_A8", nowMs),
            deviceId = "dev_A8",
            updatedAt = nowMs,
            payload = JSONObject().apply {
                put("id", "cat_mismatched")
                put("name", "قسم مرفوض")
                put("updatedAt", nowMs)
            }
        )
        val matchingLine = SyncLogLine(
            table = SyncTableRegistry.TABLE_CATEGORIES,
            id = "cat_matching",
            op = "UPSERT",
            hlc = String.format("%013d-0002-dev_B8", nowMs),
            deviceId = "dev_B8",
            updatedAt = nowMs,
            payload = JSONObject().apply {
                put("id", "cat_matching")
                put("name", "قسم مطابق")
                put("updatedAt", nowMs)
            }
        )

        val res = devA.engine.applier.applyLinesChunked(
            lines = listOf(mismatchedLine, matchingLine),
            isSnapshot = false,
            sourceFileName = DriveProtocolCodec.logSegmentFileName("dev_B8", 1L)
        )
        assertEquals(1, res.appliedCount)
        assertEquals(1, res.skippedCount)
        assertNull(devA.db.categoryDao().getCategoryById("cat_mismatched"))
        assertNotNull(devA.db.categoryDao().getCategoryById("cat_matching"))
    }
}
