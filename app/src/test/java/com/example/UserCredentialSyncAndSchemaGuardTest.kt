package com.example

import android.content.Context
import androidx.room.Database
import androidx.room.Entity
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
        onInvalidated: (suspend () -> Unit)? = null,
        onJoinReset: (suspend () -> Unit)? = null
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

        val defaultJoinReset: suspend () -> Unit = {
            auth.setAppLockEnabled(true)
            bio.resetAllBiometrics()
            bio.clearAllPatterns()
            auth.clearAllLockouts()
            auth.logout()
        }
        val defaultInvalidated: suspend () -> Unit = {
            bio.resetAllBiometrics()
            bio.clearAllPatterns()
            auth.logout()
        }

        val engine = SyncEngine(
            db = db,
            transport = customTransport,
            keyStore = keyStore,
            deviceIdProvider = { id },
            deviceNameProvider = { name },
            currentUserIdProvider = { auth.currentUser.value?.id },
            onCurrentUserInvalidated = onInvalidated ?: defaultInvalidated,
            onJoinCompletedPostReset = onJoinReset ?: defaultJoinReset,
            isAppLockEnabledProvider = { auth.appLockEnabled.value },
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

    private suspend fun joinSecondary(primary: DeviceHarness, secondary: DeviceHarness) {
        secondary.auth.setAppLockEnabled(true)
        secondary.engine.requestJoinAsSecondary(token, syncPassword).getOrThrow()
        val req = primary.engine.listPendingJoinRequests(token).getOrThrow()
            .first { it.deviceId == secondary.id }
        primary.engine.approveJoinRequest(token, req).getOrThrow()
        secondary.engine.completeJoinIfApproved(token).getOrThrow()
    }

    // =========================================================================
    // Section 5: Schema Completeness Guard Test (over compiled AppDatabase schema)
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

        // 1) لا تداخل بين الجداول المزامنة والجداول المحلية الموثّقة
        val overlap = synced.intersect(localOnly)
        assertTrue("تداخل غير مسموح بين الجداول المزامنة والمحلية: $overlap", overlap.isEmpty())

        // 2) كل جدول في AppDatabase يساوي بالضبط synced ∪ localOnly
        val unregistered = discoveredTables - synced - localOnly
        val staleRegistry = (synced + localOnly) - discoveredTables
        assertTrue("جداول جديدة في AppDatabase غير مسجّلة في SyncTableRegistry: $unregistered", unregistered.isEmpty())
        assertTrue("جداول مسجّلة في SyncTableRegistry لم تعد موجودة في AppDatabase: $staleRegistry", staleRegistry.isEmpty())
        assertEquals(discoveredTables - localOnly, synced.toSet())

        // 3) التحقق من الأعمدة المستبعدة الموثّقة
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

        val productsSpec = SyncTableRegistry.BY_TABLE_NAME[SyncTableRegistry.TABLE_PRODUCTS]!!
        assertTrue("currentStock" in productsSpec.excludedColumns)
        assertTrue("imageUri" in productsSpec.excludedColumns)

        val salesSpec = SyncTableRegistry.BY_TABLE_NAME[SyncTableRegistry.TABLE_SALES]!!
        assertTrue(salesSpec.excludedColumns.containsAll(SyncTableRegistry.SALE_EXCLUDED_MUTABLE_COLUMNS))
    }

    // =========================================================================
    // Section 6.1: Primary Admin + Cashier -> Secondary Join -> Same PINs + Independent Lockout
    // =========================================================================

    @Test
    fun scenario1_primaryUsersSyncToSecondary_samePinsWork_wrongPinFails_andLockoutIsPerDevice() = runBlocking {
        val devA = createDevice("dev_A1", "الأساسي")
        val devB = createDevice("dev_B1", "الثانوي")

        devA.auth.setAppLockEnabled(true)
        val admin = insertHashedUser(devA.db, "u_admin", "owner", "مدير المتجر", UserRole.ADMIN, "7418")
        val cashier = insertHashedUser(devA.db, "u_cashier", "cashier1", "كاشير الصباح", UserRole.SALES, "8529")

        devA.engine.createStoreAsPrimary(token, storeId, "متجر الأمل", syncPassword, admin).getOrThrow()
        joinSecondary(devA, devB)

        // نفس المستخدمين موجودون على الثانوي
        val usersB = devB.db.userDao().getAllUsersList().associateBy { it.id }
        assertEquals(setOf("u_admin", "u_cashier"), usersB.keys)
        assertEquals(admin.pinHash, usersB["u_admin"]!!.pinHash)
        assertEquals(cashier.pinHash, usersB["u_cashier"]!!.pinHash)

        // دخول ناجح بنفس الأرقام السرية على الثانوي
        assertTrue(devB.auth.login("u_admin", "7418").isSuccess)
        devB.auth.logout()
        assertTrue(devB.auth.login("u_cashier", "8529").isSuccess)
        devB.auth.logout()

        // 5 محاولات خاطئة تقفل الثانوي فقط ولا تؤثر على الأساسي أبداً
        repeat(5) {
            assertTrue(devB.auth.login("u_cashier", "9999").isFailure)
        }
        assertTrue("يجب قفل الجهاز الثانوي بعد 5 محاولات خاطئة", devB.auth.isLockedOut())
        assertTrue("المحاولة السادسة بالرقم الصحيح على الثانوي تفشل أثناء القفل", devB.auth.login("u_cashier", "8529").isFailure)

        // الجهاز الأساسي غير مقفل تماماً ويدخل مباشرة
        assertFalse("يجب ألا يتأثر قفل الجهاز الأساسي بمحاولات الثانوي", devA.auth.isLockedOut())
        assertTrue(devA.auth.login("u_cashier", "8529").isSuccess)
    }

    // =========================================================================
    // Section 6.2: Secondary Local Default Admin Wiped, AppLock=true, Bio/Pattern/Lockouts Reset, Restart Safe
    // =========================================================================

    @Test
    fun scenario2_secondaryJoin_wipesLocalDefaultAdmin_resetsSecurityState_andRestartNeverReseedsAdmin() = runBlocking {
        val devA = createDevice("dev_A2", "الأساسي")
        val devB = createDevice("dev_B2", "الثانوي")

        devA.auth.setAppLockEnabled(true)
        val primaryAdmin = insertHashedUser(devA.db, "u_primary_boss", "boss", "المالك الحقيقي", UserRole.ADMIN, "6194")
        devA.engine.createStoreAsPrimary(token, storeId, "متجر النخبة", syncPassword, primaryAdmin).getOrThrow()

        // الجهاز الثانوي قبل الانضمام: عليه مدير افتراضي محلي + جلسة مفتوحة + بصمة + نقش + محاولات فاشلة
        devB.repo.initializeCleanDatabase(seedLegacyDefaultPin = false)
        assertNotNull(devB.db.userDao().getUserById("admin_user"))
        devB.auth.setAppLockEnabled(false)
        devB.bio.setBiometricEnabledForUser("admin_user", true)
        devB.bio.savePatternForUser("admin_user", listOf(0, 1, 2, 5))
        devB.auth.loginLockout.recordFailedAttempt()
        devB.auth.loginLockout.recordFailedAttempt()
        assertEquals(2, devB.auth.loginLockout.getFailedAttempts())

        // الانضمام (تم تفعيل القفل للتحقق ثم الانضمام الذري)
        joinSecondary(devA, devB)

        // التحقق من مسح المدير الافتراضي المحلي وعدم وجود تكرار
        assertNull("يجب حذف admin_user المحلي تماماً", devB.db.userDao().getUserById("admin_user"))
        val usersAfterJoin = devB.db.userDao().getAllUsersList()
        assertEquals(1, usersAfterJoin.size)
        assertEquals("u_primary_boss", usersAfterJoin.first().id)

        // التحقق من حالة الأمان بعد الانضمام
        assertTrue("appLockEnabled يجب أن يكون true", devB.auth.appLockEnabled.value)
        assertNull("يجب إنهاء الجلسة بعد الانضمام", devB.auth.currentUser.value)
        assertTrue("يجب قفل الشاشة بعد الانضمام", devB.auth.isLocked.value)
        assertFalse("يجب إيقاف البصمة بعد الانضمام", devB.bio.isBiometricEnabledForUser("admin_user"))
        assertFalse("يجب مسح النقش بعد الانضمام", devB.bio.hasPatternForUser("admin_user"))
        assertEquals("يجب تصفير عدّادات القفل المؤقت", 0, devB.auth.loginLockout.getFailedAttempts())

        // محاكاة إعادة تشغيل التطبيق على الجهاز الثانوي المرتبط: لا يُنشئ admin_user ولا يغيّر حالة القفل
        devB.repo.initializeCleanDatabase(skipDefaultAdminSeed = true)
        devB.auth.syncInitialSecurityState()

        assertNull("إعادة التشغيل يجب ألا تُعيد إنشاء admin_user", devB.db.userDao().getUserById("admin_user"))
        assertEquals(1, devB.db.userDao().getAllUsersList().size)
        assertTrue(devB.auth.appLockEnabled.value)
        assertTrue(devB.auth.isLocked.value)
        assertNull(devB.auth.currentUser.value)
        assertTrue(devB.auth.login("u_primary_boss", "6194").isSuccess)
    }

    // =========================================================================
    // Section 6.3: Secondary PIN Change Syncs to Primary & 3rd Device + No Active Session Kill + Primary Reset mustChangePin
    // =========================================================================

    @Test
    fun scenario3_secondaryPinChangeSyncsToAllDevices_preservesActiveSession_andPrimaryResetForcesChange() = runBlocking {
        var primaryInvalidatedCount = 0
        val devA = createDevice("dev_A3", "الأساسي", onInvalidated = { primaryInvalidatedCount++ })
        val devB = createDevice("dev_B3", "الثانوي B")
        val devC = createDevice("dev_C3", "الثانوي C")

        devA.auth.setAppLockEnabled(true)
        val admin = insertHashedUser(devA.db, "u_admin", "owner", "المدير", UserRole.ADMIN, "7418")
        insertHashedUser(devA.db, "u_cashier", "cash1", "كاشير 1", UserRole.SALES, "8529")

        devA.engine.createStoreAsPrimary(token, storeId, "متجر الفروع", syncPassword, admin).getOrThrow()
        joinSecondary(devA, devB)
        joinSecondary(devA, devC)

        // الكاشير مسجّل دخول على الأساسي A وعلى الثانوي B
        assertTrue(devA.auth.login("u_cashier", "8529").isSuccess)
        assertTrue(devB.auth.login("u_cashier", "8529").isSuccess)

        // الكاشير يغيّر رقمه السري على الثانوي B -> 6391
        nowMs += 5_000L
        assertTrue(devB.auth.changePin("u_cashier", "6391").isSuccess)

        // مزامنة B -> A -> C
        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()
        devC.engine.syncNow(token).getOrThrow()

        // الجلسة المفتوحة على الأساسي لم تُقطع بتغيير الرقم عن بُعد
        assertEquals("تغيير PIN عن بُعد لا يقطع الجلسة المفتوحة", 0, primaryInvalidatedCount)
        assertEquals("u_cashier", devA.auth.currentUser.value?.id)

        // عند تسجيل الخروج والدخول مجدداً على A و C: الرقم القديم يفشل والرقم الجديد 6391 ينجح
        devA.auth.logout()
        assertTrue(devA.auth.login("u_cashier", "8529").isFailure)
        assertTrue(devA.auth.login("u_cashier", "6391").isSuccess)
        assertTrue(devC.auth.login("u_cashier", "8529").isFailure)
        assertTrue(devC.auth.login("u_cashier", "6391").isSuccess)

        // المدير على الأساسي يعيد تعيين رقم الكاشير (mustChangePin = true) برقم مؤقت 3692
        nowMs += 5_000L
        val cashierOnA = devA.db.userDao().getUserById("u_cashier")!!
        val adminOnA = devA.db.userDao().getUserById("u_admin")!!
        devA.repo.saveUser(cashierOnA, newPin = "3692", isNew = false, currentUser = adminOnA)

        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()

        // الكاشير يسجّل خروج على B ويدخل بالرقم المؤقت 3692 -> يُجبر على تغيير الرقم
        devB.auth.logout()
        val tempLogin = devB.auth.login("u_cashier", "3692")
        assertTrue(tempLogin.isFailure)
        assertEquals("u_cashier", devB.auth.pendingPinChangeUser.value?.id)
        assertTrue(devB.auth.pendingPinChangeUser.value?.mustChangePin == true)

        // الكاشير يختار رقماً جديداً 4927 -> يُفتح ويُزامن للأساسي
        nowMs += 5_000L
        assertTrue(devB.auth.changePin("u_cashier", "4927").isSuccess)
        assertEquals("u_cashier", devB.auth.currentUser.value?.id)

        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()

        devA.auth.logout()
        assertTrue(devA.auth.login("u_cashier", "4927").isSuccess)
    }

    // =========================================================================
    // Section 6.4: Primary Deactivation Kills Secondary Session + Secondary Blocked from User CRUD/Role/Perms
    // =========================================================================

    @Test
    fun scenario4_primaryDeactivationKillsSecondarySession_andSecondaryBlockedFromUserCrudOrEscalation() = runBlocking {
        val devA = createDevice("dev_A4", "الأساسي")
        val devB = createDevice("dev_B4", "الثانوي")
        devB.repo.isSecondaryDeviceRestrictedProvider = { true }

        devA.auth.setAppLockEnabled(true)
        val admin = insertHashedUser(devA.db, "u_admin", "owner", "المدير", UserRole.ADMIN, "7418")
        val cashier = insertHashedUser(devA.db, "u_cashier", "cash1", "كاشير 1", UserRole.SALES, "8529")

        devA.engine.createStoreAsPrimary(token, storeId, "متجر الصلاحيات", syncPassword, admin).getOrThrow()
        joinSecondary(devA, devB)

        // 1) حظر إدارة المستخدمين على مستوى StoreRepository للجهاز الثانوي
        val adminOnB = devB.db.userDao().getUserById("u_admin")!!
        val cashierOnB = devB.db.userDao().getUserById("u_cashier")!!

        val saveBlocked = runCatching {
            devB.repo.saveUser(
                cashierOnB.copy(role = UserRole.ADMIN.name),
                newPin = null,
                isNew = false,
                currentUser = adminOnB
            )
        }
        assertTrue("الثانوي ممنوع من تعديل الدور أو الصلاحيات", saveBlocked.isFailure)
        assertTrue(saveBlocked.exceptionOrNull() is SecurityException)

        val deleteBlocked = runCatching {
            devB.repo.deleteOrDeactivateUser(cashierOnB, currentUser = adminOnB)
        }
        assertTrue("الثانوي ممنوع من حذف أو تعطيل مستخدم", deleteBlocked.isFailure)
        assertTrue(deleteBlocked.exceptionOrNull() is SecurityException)

        // 2) حتى لو تم حقن سطور مزامنة مزوّرة من الجهاز الثانوي:
        //    - إنشاء مستخدم جديد مرفوض
        //    - حذف مستخدم مرفوض
        //    - ترقية دور أو صلاحيات أو تغيير isActive على مستخدم قائم مرفوضة (تُقبل فقط pinHash/pinSalt)
        nowMs += 5_000L
        val forgedNewUserLine = SyncLogLine(
            table = SyncTableRegistry.TABLE_USERS,
            id = "u_hacker",
            op = "UPSERT",
            hlc = String.format("%013d-0001-dev_B4", nowMs),
            deviceId = "dev_B4",
            updatedAt = nowMs,
            payload = JSONObject().apply {
                put("id", "u_hacker")
                put("username", "hacker")
                put("fullName", "مستخدم غير مصرح")
                put("role", UserRole.ADMIN.name)
                put("permissions", Permissions.getAllPermissions().joinToString(","))
                put("isActive", true)
                put("pinHash", "somehash")
                put("pinSalt", "somesalt")
                put("mustChangePin", false)
                put("updatedAt", nowMs)
            }
        )
        val forgedDeleteLine = SyncLogLine(
            table = SyncTableRegistry.TABLE_USERS,
            id = "u_admin",
            op = "DELETE",
            hlc = String.format("%013d-0002-dev_B4", nowMs),
            deviceId = "dev_B4",
            updatedAt = nowMs,
            payload = null
        )
        val forgedEscalateLine = SyncLogLine(
            table = SyncTableRegistry.TABLE_USERS,
            id = "u_cashier",
            op = "UPSERT",
            hlc = String.format("%013d-0003-dev_B4", nowMs),
            deviceId = "dev_B4",
            updatedAt = nowMs,
            payload = JSONObject().apply {
                put("id", "u_cashier")
                put("role", UserRole.ADMIN.name)
                put("permissions", Permissions.getAllPermissions().joinToString(","))
                put("fullName", "تم التلاعب")
                put("isActive", false)
                put("pinHash", cashier.pinHash)
                put("pinSalt", cashier.pinSalt)
                put("mustChangePin", false)
                put("updatedAt", nowMs)
            }
        )
        devA.engine.applier.applyLinesChunked(
            lines = listOf(forgedNewUserLine, forgedDeleteLine, forgedEscalateLine),
            primaryDeviceId = "dev_A4",
            isSnapshot = false,
            sourceFileName = DriveProtocolCodec.logSegmentFileName("dev_B4", 1L)
        )
        assertNull("لا يجوز للثانوي إنشاء مستخدم جديد عبر المزامنة", devA.db.userDao().getUserById("u_hacker"))
        assertNotNull("لا يجوز للثانوي حذف مستخدم عبر المزامنة", devA.db.userDao().getUserById("u_admin"))
        val cashierStillSafe = devA.db.userDao().getUserById("u_cashier")!!
        assertEquals(UserRole.SALES.name, cashierStillSafe.role)
        assertEquals("كاشير 1", cashierStillSafe.fullName)
        assertTrue(cashierStillSafe.isActive)

        // 3) الكاشير مسجّل دخول على الثانوي -> الأساسي يعطّل الكاشير -> عند السحب تنتهي جلسته فوراً
        assertTrue(devB.auth.login("u_cashier", "8529").isSuccess)
        assertEquals("u_cashier", devB.auth.currentUser.value?.id)

        nowMs += 5_000L
        devA.repo.saveUser(cashierStillSafe.copy(isActive = false), newPin = null, isNew = false, currentUser = admin)
        devA.engine.syncNow(token).getOrThrow()
        val pullReport = devB.engine.syncNow(token).getOrThrow()

        assertTrue("تعطيل المستخدم من الأساسي يجب أن يبطل جلسته فوراً على الثانوي", pullReport.currentUserInvalidated)
        assertNull("يجب تسجيل خروج الكاشير المعطّل فوراً على الثانوي", devB.auth.currentUser.value)
        assertTrue(devB.auth.isLocked.value)
        assertTrue("لا يستطيع الكاشير المعطّل الدخول مجدداً", devB.auth.login("u_cashier", "8529").isFailure)
    }

    // =========================================================================
    // Section 6.5: Payload, Drive Ciphertext & Log Security Audit
    // =========================================================================

    @Test
    fun scenario5_securityAudit_neverExposesPlaintextPinOrCredentialsOnDriveOrLogs() = runBlocking {
        val devA = createDevice("dev_A5", "الأساسي")
        val devB = createDevice("dev_B5", "الثانوي")

        devA.auth.setAppLockEnabled(true)
        val admin = insertHashedUser(devA.db, "u_admin", "owner", "المدير", UserRole.ADMIN, "7418")
        devA.engine.createStoreAsPrimary(token, storeId, "متجر التشفير", syncPassword, admin).getOrThrow()
        joinSecondary(devA, devB)

        // تغيير PIN على الثانوي ورفعه
        nowMs += 5_000L
        devB.auth.changePin("u_admin", "9513").getOrThrow()
        devB.engine.syncNow(token).getOrThrow()

        val updatedAdmin = devB.db.userDao().getUserById("u_admin")!!

        // فحص كل الملفات المخزنة على Drive: لا نص واضح لـ PIN ولا لـ pinHash/pinSalt ولا لأي بيانات حساسة!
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

        // فحص تنقيح السجلات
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
    // Section 6.6: Failed Pull During Secondary Join Keeps Local DB Intact & Retry Succeeds
    // =========================================================================

    @Test
    fun scenario6_failedPullDuringSecondaryJoin_keepsLocalDbIntact_andRetrySucceeds() = runBlocking {
        var failSnapshotDownload = false
        val flakyTransport = object : DriveSyncTransport by transport {
            override suspend fun downloadFile(accessToken: String, fileId: String): ByteArray {
                if (failSnapshotDownload) {
                    throw IOException("NETWORK_TIMEOUT_SIMULATED")
                }
                return transport.downloadFile(accessToken, fileId)
            }
        }

        val devA = createDevice("dev_A6", "الأساسي")
        val devB = createDevice("dev_B6", "الثانوي", customTransport = flakyTransport)

        devA.auth.setAppLockEnabled(true)
        val primaryAdmin = insertHashedUser(devA.db, "u_real_owner", "owner", "المالك", UserRole.ADMIN, "7418")
        devA.engine.createStoreAsPrimary(token, storeId, "متجر الموثوقية", syncPassword, primaryAdmin).getOrThrow()

        // الجهاز الثانوي عليه مستخدم محلي ومنتج محلي قبل محاولة الانضمام
        devB.auth.setAppLockEnabled(true)
        insertHashedUser(devB.db, "local_temp_admin", "local", "مستخدم محلي", UserRole.ADMIN, "2580")
        devB.db.productDao().insertProduct(ProductEntity(id = "local_p1", name = "منتج محلي قبل الانضمام", sellPrice = 50.0))

        // طلب الانضمام وموافقة الأساسي
        devB.engine.requestJoinAsSecondary(token, syncPassword).getOrThrow()
        val req = devA.engine.listPendingJoinRequests(token).getOrThrow().first()
        devA.engine.approveJoinRequest(token, req).getOrThrow()

        // حقن فشل أثناء تحميل اللقطة
        failSnapshotDownload = true
        val failedJoin = devB.engine.completeJoinIfApproved(token)
        assertTrue("يجب أن يفشل الانضمام عند فشل تحميل اللقطة", failedJoin.isFailure)

        // التحقق أن قاعدة بيانات الثانوي لم تُمسح ولم تُترك بصفر مستخدمين!
        assertNotNull("يجب بقاء المستخدم المحلي سليماً عند فشل السحب", devB.db.userDao().getUserById("local_temp_admin"))
        assertNotNull("يجب بقاء البيانات المحلية سليمة عند فشل السحب", devB.db.productDao().getProductById("local_p1"))
        assertEquals(1, devB.db.userDao().getAllUsersList().size)

        // إعادة المحاولة بعد عودة الاتصال -> تنجح بالكامل وتستبدل البيانات ذرياً
        failSnapshotDownload = false
        val retryJoin = devB.engine.completeJoinIfApproved(token)
        assertTrue("يجب نجاح إعادة المحاولة: ${retryJoin.exceptionOrNull()}", retryJoin.isSuccess)
        assertNull(devB.db.userDao().getUserById("local_temp_admin"))
        assertNotNull(devB.db.userDao().getUserById("u_real_owner"))
        assertTrue(devB.auth.login("u_real_owner", "7418").isSuccess)
    }

    // =========================================================================
    // Section 6.7: BackupHelper Stays Credential-Free & Restore Preserves Local Login Credentials
    // =========================================================================

    @Test
    fun scenario7_backupHelper_neverExportsCredentials_andRestorePreservesLocalLoginCredentials() = runBlocking {
        val devA = createDevice("dev_A7", "الأساسي")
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
    // Section 6.8: Anti-Spoofing Attack Test — Secondary Forging Primary deviceId in Segment
    // =========================================================================

    @Test
    fun scenario8_secondarySpoofingPrimaryDeviceIdInSegment_rejectedOnAllDevices() = runBlocking {
        val devA = createDevice("dev_A8", "الأساسي")
        val devB = createDevice("dev_B8", "ثانوي مخترَق")
        val devC = createDevice("dev_C8", "ثانوي سليم")
        val devD = createDevice("dev_D8", "ثانوي ينضم لاحقاً")

        devA.auth.setAppLockEnabled(true)
        val admin = insertHashedUser(devA.db, "u_admin", "owner", "المدير", UserRole.ADMIN, "7418")
        val cashier = insertHashedUser(devA.db, "u_cashier", "cashier1", "كاشير 1", UserRole.SALES, "8529")
        devA.engine.createStoreAsPrimary(token, storeId, "متجر مكافحة التزوير", syncPassword, admin).getOrThrow()

        // انضمام devB و devC قبل الهجوم
        joinSecondary(devA, devB)
        joinSecondary(devA, devC)

        // 1) تحقق مباشر على SyncLocalApplier:
        //    - سطر يدّعي deviceId = dev_A8 داخل ملف log_dev_B8_00000001.msync يجب رفضه فوراً (حتى لإنشاء أدمن أو تغيير دور أو حتى جدول عادي)
        //    - استدعاء applyLinesChunked بدون sourceFileName صالح على مقطع غير لقطة يجب رفضه بالكامل (fail-closed)
        nowMs += 5_000L
        val spoofedCreateAdmin = SyncLogLine(
            table = SyncTableRegistry.TABLE_USERS,
            id = "u_spoofed_admin",
            op = "UPSERT",
            hlc = String.format("%013d-0001-dev_A8", nowMs),
            deviceId = "dev_A8", // تزوير معرّف الجهاز الأساسي داخل السطر!
            updatedAt = nowMs,
            payload = JSONObject().apply {
                put("id", "u_spoofed_admin")
                put("username", "evil_admin")
                put("fullName", "أدمن مزوّر")
                put("role", UserRole.ADMIN.name)
                put("permissions", Permissions.getAllPermissions().joinToString(","))
                put("isActive", true)
                put("pinHash", admin.pinHash)
                put("pinSalt", admin.pinSalt)
                put("mustChangePin", false)
                put("updatedAt", nowMs)
            }
        )
        val spoofedEscalateCashier = SyncLogLine(
            table = SyncTableRegistry.TABLE_USERS,
            id = "u_cashier",
            op = "UPSERT",
            hlc = String.format("%013d-0002-dev_A8", nowMs),
            deviceId = "dev_A8", // تزوير معرّف الجهاز الأساسي لترقية الدور!
            updatedAt = nowMs,
            payload = JSONObject().apply {
                put("id", "u_cashier")
                put("username", cashier.username)
                put("fullName", "كاشير مترقي بالتزوير")
                put("role", UserRole.ADMIN.name)
                put("permissions", Permissions.getAllPermissions().joinToString(","))
                put("isActive", true)
                put("pinHash", cashier.pinHash)
                put("pinSalt", cashier.pinSalt)
                put("mustChangePin", false)
                put("updatedAt", nowMs)
            }
        )
        val spoofedDeleteAdmin = SyncLogLine(
            table = SyncTableRegistry.TABLE_USERS,
            id = "u_admin",
            op = "DELETE",
            hlc = String.format("%013d-0003-dev_A8", nowMs),
            deviceId = "dev_A8",
            updatedAt = nowMs,
            payload = null
        )
        val spoofedCategory = SyncLogLine(
            table = SyncTableRegistry.TABLE_CATEGORIES,
            id = "cat_spoofed",
            op = "UPSERT",
            hlc = String.format("%013d-0004-dev_A8", nowMs),
            deviceId = "dev_A8", // حتى جدول مسموح للثانوي يجب رفضه عند اختلاف deviceId السطر عن اسم الملف!
            updatedAt = nowMs,
            payload = JSONObject().apply {
                put("id", "cat_spoofed")
                put("name", "قسم مزوّر")
                put("updatedAt", nowMs)
            }
        )
        val spoofedLines = listOf(spoofedCreateAdmin, spoofedEscalateCashier, spoofedDeleteAdmin, spoofedCategory)

        val missingFileRes = devA.engine.applier.applyLinesChunked(
            lines = spoofedLines,
            primaryDeviceId = "dev_A8",
            isSnapshot = false,
            sourceFileName = null
        )
        assertEquals("يجب رفض كل السطور عند غياب اسم ملف المقطع", 0, missingFileRes.appliedCount)
        assertEquals(spoofedLines.size, missingFileRes.skippedCount)

        val directRes = devA.engine.applier.applyLinesChunked(
            lines = spoofedLines,
            primaryDeviceId = "dev_A8",
            isSnapshot = false,
            sourceFileName = DriveProtocolCodec.logSegmentFileName("dev_B8", 1L)
        )
        assertEquals("يجب رفض كل السطور التي يختلف deviceId بداخلها عن اسم ملف المقطع", 0, directRes.appliedCount)
        assertEquals(spoofedLines.size, directRes.skippedCount)
        assertNull(devA.db.userDao().getUserById("u_spoofed_admin"))
        assertEquals(UserRole.SALES.name, devA.db.userDao().getUserById("u_cashier")!!.role)
        assertNotNull(devA.db.userDao().getUserById("u_admin"))
        assertNull(devA.db.categoryDao().getCategoryById("cat_spoofed"))

        // 2) هجوم حقيقي كامل عبر Google Drive:
        //    الثانوي المخترق devB يرفع ملف log_dev_B8_00000001.msync مشفّراً بمفتاح المتجر الحقيقي
        //    يحتوي السطور المزوّرة بـ deviceId = dev_A8 + سطراً شرعياً واحداً بـ deviceId = dev_B8
        val honestCategoryLine = SyncLogLine(
            table = SyncTableRegistry.TABLE_CATEGORIES,
            id = "cat_honest_from_b",
            op = "UPSERT",
            hlc = String.format("%013d-0005-dev_B8", nowMs),
            deviceId = "dev_B8",
            updatedAt = nowMs,
            payload = JSONObject().apply {
                put("id", "cat_honest_from_b")
                put("name", "قسم شرعي من الثانوي")
                put("updatedAt", nowMs)
            }
        )
        val devBKey = devB.keyStore.loadKey()!!
        val segment1Plain = (spoofedLines + honestCategoryLine)
            .joinToString("\n") { it.toJsonLine() }
            .toByteArray(Charsets.UTF_8)
        val segment1Enc = SyncCrypto.encryptEnvelope(
            keyBytes = devBKey,
            plaintext = segment1Plain,
            keyVersion = 1,
            deviceId = "dev_B8",
            seq = 1L,
            payloadType = "SEGMENT"
        )
        transport.uploadFile(
            accessToken = token,
            name = DriveProtocolCodec.logSegmentFileName("dev_B8", 1L),
            mimeType = DriveProtocolCodec.MIME_MSYNC,
            bytes = segment1Enc
        )

        // وأيضاً محاولة ثانية يزوّر فيها devB حتى ترويسة الغلاف المشفّر (header.deviceId = dev_A8) داخل log_dev_B8_00000002.msync
        val segment2Enc = SyncCrypto.encryptEnvelope(
            keyBytes = devBKey,
            plaintext = spoofedCreateAdmin.toJsonLine().toByteArray(Charsets.UTF_8),
            keyVersion = 1,
            deviceId = "dev_A8",
            seq = 2L,
            payloadType = "SEGMENT"
        )
        transport.uploadFile(
            accessToken = token,
            name = DriveProtocolCodec.logSegmentFileName("dev_B8", 2L),
            mimeType = DriveProtocolCodec.MIME_MSYNC,
            bytes = segment2Enc
        )

        // 3) التحقق من رفض التزوير على الجهاز الأساسي (devA)
        devA.engine.syncNow(token).getOrThrow()
        assertNull("يجب رفض إنشاء أدمن مزوّر على الأساسي", devA.db.userDao().getUserById("u_spoofed_admin"))
        val cashierOnA = devA.db.userDao().getUserById("u_cashier")!!
        assertEquals("يجب بقاء دور الكاشير دون تصعيد على الأساسي", UserRole.SALES.name, cashierOnA.role)
        assertEquals("كاشير 1", cashierOnA.fullName)
        assertNotNull("يجب عدم حذف المدير الأساسي", devA.db.userDao().getUserById("u_admin"))
        assertNull("يجب رفض السطر المزوّر حتى على جدول categories", devA.db.categoryDao().getCategoryById("cat_spoofed"))
        assertNotNull("السطر الشرعي المطابق لاسم الملف يستمر بالعمل طبيعياً", devA.db.categoryDao().getCategoryById("cat_honest_from_b"))

        // 4) التحقق من رفض التزوير على جهاز ثانوي سليم قائم (devC)
        devC.engine.syncNow(token).getOrThrow()
        assertNull("يجب رفض إنشاء أدمن مزوّر على الثانوي القائم", devC.db.userDao().getUserById("u_spoofed_admin"))
        val cashierOnC = devC.db.userDao().getUserById("u_cashier")!!
        assertEquals("يجب بقاء دور الكاشير دون تصعيد على الثانوي القائم", UserRole.SALES.name, cashierOnC.role)
        assertEquals("كاشير 1", cashierOnC.fullName)
        assertNotNull(devC.db.userDao().getUserById("u_admin"))
        assertNull(devC.db.categoryDao().getCategoryById("cat_spoofed"))
        assertNotNull(devC.db.categoryDao().getCategoryById("cat_honest_from_b"))

        // 5) التحقق من رفض التزوير حتى على جهاز ثانوي جديد ينضم بعد رفع المقاطع المزوّرة (devD via replaceAllDataAtomicallyForJoin)
        joinSecondary(devA, devD)
        assertNull("يجب رفض إنشاء أدمن مزوّر أثناء الانضمام الأولي للثانوي الجديد", devD.db.userDao().getUserById("u_spoofed_admin"))
        val cashierOnD = devD.db.userDao().getUserById("u_cashier")!!
        assertEquals("يجب بقاء دور الكاشير دون تصعيد على الثانوي الجديد", UserRole.SALES.name, cashierOnD.role)
        assertEquals("كاشير 1", cashierOnD.fullName)
        assertNotNull(devD.db.userDao().getUserById("u_admin"))
        assertNull(devD.db.categoryDao().getCategoryById("cat_spoofed"))
        assertNotNull(devD.db.categoryDao().getCategoryById("cat_honest_from_b"))
    }
}
