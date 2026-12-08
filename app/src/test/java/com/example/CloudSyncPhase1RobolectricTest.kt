package com.example

import android.content.Context
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.runComposeUiTest
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.*
import com.example.data.local.AppDatabase
import com.example.data.model.Permissions
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.ui.MainViewModel
import com.example.ui.screens.CloudSyncSettingsPage
import com.example.util.SecurityUtils
import kotlinx.coroutines.runBlocking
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class CloudSyncPhase1RobolectricTest {

    private lateinit var app: MatgariApp
    private lateinit var testDb: AppDatabase

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        app.cloudSyncPrefs.clear()
        app.syncKeyStore.clear()
        testDb = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
    }

    @After
    fun tearDown() {
        app.cloudSyncPrefs.clear()
        app.syncKeyStore.clear()
        app.cloudSyncManager.identityProvider = app.cloudIdentityProvider
        app.cloudSyncManager.driveAuthProvider = app.driveAuthProvider
        app.cloudSyncManager.syncEngine = app.syncEngine
        testDb.close()
    }

    private fun newKeyStore(name: String): SyncKeyStore {
        app.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        return SyncKeyStore(app, name)
    }

    @Test
    fun identityProviderIsolation_noStoreDevicesOrUiCodeImportsCredentialsOrGoogleId_andZeroFirebase() {
        val candidates = listOf(File("src/main/java"), File("app/src/main/java"))
        val mainSourceRoot = candidates.firstOrNull { it.exists() && it.isDirectory }
        assertNotNull("يجب العثور على مجلد الكود المصدري app/src/main/java", mainSourceRoot)

        val forbiddenCredentialPatterns = listOf(
            "androidx.credentials",
            "GoogleIdTokenCredential",
            "GetGoogleIdOption"
        )
        val forbiddenFirebasePatterns = listOf(
            "com.google.firebase",
            "FirebaseAuth",
            "FirebaseFirestore",
            "FirebaseApp"
        )

        val violations = mutableListOf<String>()
        mainSourceRoot!!.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                val content = file.readText()
                forbiddenFirebasePatterns.forEach { fb ->
                    if (content.contains(fb)) {
                        violations.add("${file.relativeTo(mainSourceRoot)} still references $fb")
                    }
                }
                if (file.name == "GoogleIdentityProvider.kt") return@forEach
                forbiddenCredentialPatterns.forEach { pattern ->
                    if (content.contains(pattern)) {
                        violations.add("${file.relativeTo(mainSourceRoot)} references $pattern")
                    }
                }
            }

        assertTrue(
            "مخالفات العزل أو بقايا Firebase: $violations",
            violations.isEmpty()
        )
    }

    @Test
    fun cloudIdentityProvider_fakeSupportsNullEmail_andDriveStoreDependsOnlyOnUid() = runBlocking {
        val transport = InMemoryDriveSyncTransport()
        val fakeIdentity = FakeIdentityProvider(configured = true).apply {
            nextSignInIdentity = CloudIdentity(uid = "uid_anon_owner_future", email = null)
        }
        val fakeDriveAuth = FakeDriveAuthProvider()
        val keyStoreA = newKeyStore("ks_phase1_anon")
        val devIdentity = DeviceIdentity(app)
        val engine = SyncEngine(
            db = testDb,
            transport = transport,
            keyStore = keyStoreA,
            deviceIdProvider = { devIdentity.deviceId },
            deviceNameProvider = { "جهاز الأساسي" },
            isAppLockEnabledProvider = { true }
        )
        val manager = CloudSyncManager(
            appContext = app,
            identityProvider = fakeIdentity,
            driveAuthProvider = fakeDriveAuth,
            deviceIdentity = devIdentity,
            prefs = CloudSyncPrefs(app).apply { clear() },
            keyStore = keyStoreA,
            syncEngine = engine
        )

        val signInRes = manager.signInWithGoogle(app)
        assertTrue(signInRes.isSuccess)
        assertEquals("uid_anon_owner_future", signInRes.getOrThrow().uid)
        assertNull(signInRes.getOrThrow().email)
        assertTrue(fakeIdentity.isSignedIn)

        val meta = manager.createStoreAsPrimary("متجر بدون بريد", "StrongSync#2026").getOrThrow()
        assertEquals("uid_anon_owner_future", meta.storeId)
        assertEquals("متجر بدون بريد", meta.name)
        assertTrue(manager.state.value.isPrimaryDevice)
        assertEquals(1, manager.state.value.devices.size)

        // طلب انضمام جهاز ثانٍ والموافقة عليه ثم تعطيله
        val joinReq = JoinRequestEntry(
            deviceId = "dev_sec_anon",
            deviceName = "جهاز موظف",
            appVersion = "1.0",
            requestedAt = System.currentTimeMillis()
        )
        val approved = manager.approveJoinRequest(joinReq).getOrThrow()
        assertEquals(2, approved.approvedDevices.size)
        assertEquals(1, approved.findDevice("dev_sec_anon")?.deviceIndex)

        assertTrue(manager.setDeviceActive("dev_sec_anon", false).isSuccess)
        assertFalse(manager.state.value.devices.first { it.deviceId == "dev_sec_anon" }.active)
    }

    @Test
    fun canEnableCloudSync_enforcesAppLock_noDefaultPin_andEditSettingsPermission() {
        val salt = SecurityUtils.generateSalt()
        val strongHash = SecurityUtils.hashPin("7391", salt)
        val defaultHash = SecurityUtils.hashPin("1234", salt)

        val goodAdmin = UserEntity(
            id = "u1",
            username = "admin",
            fullName = "المدير",
            role = UserRole.ADMIN.name,
            pinCode = "",
            pinHash = strongHash,
            pinSalt = salt,
            mustChangePin = false,
            isActive = true,
            permissions = Permissions.getAllPermissions().joinToString(",")
        )
        val defaultPinUser = goodAdmin.copy(id = "u2", username = "cashier", pinHash = defaultHash, mustChangePin = true)
        val limitedCashier = goodAdmin.copy(id = "u3", role = UserRole.CUSTOM.name, permissions = Permissions.POS_SELL)

        // 1. بدون قفل التطبيق -> مرفوض
        val res1 = canEnableCloudSync(appLockEnabled = false, users = listOf(goodAdmin), currentUser = goodAdmin)
        assertFalse(res1.isEligible)
        assertTrue(res1.missingRequirements.any { it.type == CloudRequirementType.APP_LOCK_ENABLED })

        // 2. مستخدم برمز 1234 -> مرفوض
        val res2 = canEnableCloudSync(appLockEnabled = true, users = listOf(goodAdmin, defaultPinUser), currentUser = goodAdmin)
        assertFalse(res2.isEligible)
        assertTrue(res2.missingRequirements.any { it.type == CloudRequirementType.NO_DEFAULT_OR_PENDING_PIN })

        // 3. مستخدم بلا صلاحية تعديل الإعدادات -> مرفوض
        val res3 = canEnableCloudSync(appLockEnabled = true, users = listOf(goodAdmin, limitedCashier), currentUser = limitedCashier)
        assertFalse(res3.isEligible)
        assertTrue(res3.missingRequirements.any { it.type == CloudRequirementType.CAN_EDIT_SETTINGS })

        // 4. كل الشروط مستوفاة -> مقبول
        val res4 = canEnableCloudSync(appLockEnabled = true, users = listOf(goodAdmin), currentUser = goodAdmin)
        assertTrue(res4.isEligible)
    }

    @Test
    fun clearLocalLinkOnStoreWipe_preservesDeviceId_andResetsPrefsAndKeyStore() = runBlocking {
        val transport = InMemoryDriveSyncTransport()
        val fakeIdentity = FakeIdentityProvider(configured = true).apply {
            setIdentityForTest(CloudIdentity("uid_wipe", "wipe@gmail.com"))
        }
        val fakeDriveAuth = FakeDriveAuthProvider()
        val ks = newKeyStore("ks_phase1_wipe")
        val devIdentity = DeviceIdentity(app)
        val originalDeviceId = devIdentity.deviceId
        val prefs = CloudSyncPrefs(app).apply { clear() }
        val engine = SyncEngine(testDb, transport, ks, { devIdentity.deviceId })
        val manager = CloudSyncManager(app, fakeIdentity, fakeDriveAuth, devIdentity, prefs, ks, engine)

        manager.createStoreAsPrimary("متجر المسح", "WipePass#2026").getOrThrow()
        assertNotNull(prefs.linkedStoreId)
        assertTrue(ks.hasStoredKey())

        manager.clearLocalLinkOnStoreWipe()
        assertEquals(originalDeviceId, DeviceIdentity(app).deviceId)
        assertNull(prefs.linkedStoreId)
        assertNull(prefs.deviceRole)
        assertFalse(ks.hasStoredKey())
    }

    @Test
    fun translateAuthError_mapsAllDriveAndSyncErrorsToArabic() {
        assertEquals("DEVELOPER_ERROR (10)", translateAuthError("ApiException: 10 DEVELOPER_ERROR").code)
        assertEquals("CANCELLED", translateAuthError("GetCredentialCancellationException").code)
        assertEquals("NETWORK_ERROR", translateAuthError("UnknownHostException: network").code)
        assertEquals("NO_GOOGLE_ACCOUNT", translateAuthError("NoCredentialException").code)
        assertEquals("GOOGLE_SIGNIN_NOT_CONFIGURED", translateAuthError("GOOGLE_SIGNIN_NOT_CONFIGURED").code)
        assertEquals("REAUTH_REQUIRED", translateAuthError("REAUTH_REQUIRED").code)
        assertEquals("SYNC_PASSWORD_INVALID", translateAuthError("SYNC_PASSWORD_INVALID").code)
        assertEquals("SYNC_KEY_ROTATED", translateAuthError("SYNC_KEY_ROTATED").code)
        assertEquals("DEVICE_NOT_APPROVED", translateAuthError("DEVICE_NOT_APPROVED").code)
        assertEquals("DEVICE_DISABLED", translateAuthError("DEVICE_DISABLED").code)
        assertEquals("DRIVE_RATE_LIMIT", translateAuthError("HTTP 429 RATE_LIMIT").code)
        assertEquals("STORE_ALREADY_EXISTS", translateAuthError("STORE_ALREADY_EXISTS").code)
    }

    @Test
    fun googleIdentityProvider_whenNotConfigured_safeWithoutCrash() = runBlocking {
        val provider = GoogleIdentityProvider(app)
        assertFalse(provider.isConfigured())
        assertFalse(provider.isSignedIn)
        assertNull(provider.currentIdentity)

        val signInRes = provider.signIn(app)
        assertTrue(signInRes.isFailure)
        assertEquals("GOOGLE_SIGNIN_NOT_CONFIGURED", translateAuthThrowable(signInRes.exceptionOrNull()).code)
        assertTrue(provider.signOut().isSuccess)
    }

    @Test
    fun viewModel_blocksDisableAppLockWhenLinked_andBlocksSecondaryDestructiveActions() = runBlocking {
        val transport = InMemoryDriveSyncTransport()
        val fakeIdentity = FakeIdentityProvider(configured = true).apply {
            setIdentityForTest(CloudIdentity("uid_vm_test", "vm@gmail.com"))
        }
        val fakeDriveAuth = FakeDriveAuthProvider()
        val ks = newKeyStore("ks_vm_test")
        val engine = SyncEngine(testDb, transport, ks, { app.deviceIdentity.deviceId })
        app.cloudSyncManager.identityProvider = fakeIdentity
        app.cloudSyncManager.driveAuthProvider = fakeDriveAuth
        app.cloudSyncManager.syncEngine = engine

        val vm = MainViewModel(app)
        app.cloudSyncManager.createStoreAsPrimary("متجر الاختبار", "VmPass#2026").getOrThrow()

        var disableSuccess = true
        var disableError: String? = null
        vm.disableAppLock("5678") { ok, err ->
            disableSuccess = ok
            disableError = err
        }
        assertFalse(disableSuccess)
        assertEquals(CloudSyncManager.CANNOT_DISABLE_LOCK_WHILE_LINKED, disableError)

        // إضافة جهاز ثانٍ ثم نقل الدور الأساسي إليه
        app.cloudSyncManager.approveJoinRequest(
            JoinRequestEntry("dev_other_primary", "جهاز آخر", "1.0", System.currentTimeMillis())
        ).getOrThrow()
        app.cloudSyncManager.transferPrimaryRole("dev_other_primary").getOrThrow()
        assertTrue(app.cloudSyncManager.isSecondaryDeviceRestricted())

        val resetRes = vm.executeResetOperationalData("5678")
        assertTrue(resetRes.isFailure)
        assertEquals(CloudSyncManager.PRIMARY_ONLY_MESSAGE, resetRes.exceptionOrNull()?.message)

        val clearRes = vm.executeClearAllStoreData("5678")
        assertTrue(clearRes.isFailure)
        assertEquals(CloudSyncManager.PRIMARY_ONLY_MESSAGE, clearRes.exceptionOrNull()?.message)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun ui_whenNotLinked_showsSingleOneTapGmailButton_andCollapsibleDiagnostics() = runComposeUiTest {
        val fakeIdentity = FakeIdentityProvider(configured = false)
        app.cloudSyncManager.identityProvider = fakeIdentity
        app.cloudSyncManager.driveAuthProvider = FakeDriveAuthProvider()
        runBlocking { app.cloudSyncManager.refreshCloudStatus() }

        val vm = MainViewModel(app)

        setContent {
            CloudSyncSettingsPage(
                viewModel = vm,
                currentStoreName = "متجري",
                onBack = {}
            )
        }
        waitForIdle()

        onNodeWithTag("cloud_periodic_sync_notice").assertIsDisplayed()
        onNodeWithTag("cloud_account_card").assertIsDisplayed()
        onNodeWithTag("cloud_sign_in_button")
            .assertIsDisplayed()
            .assertTextContains("ربط بحساب Gmail", substring = true)

        onNodeWithTag("cloud_sync_settings_page")
            .performScrollToNode(hasTestTag("cloud_advanced_toggle"))
        onNodeWithTag("cloud_advanced_toggle").performClick()
        waitForIdle()

        onNodeWithTag("cloud_diagnostics_button").performClick()
        waitForIdle()
        onNodeWithTag("cloud_diagnostics_dialog").assertIsDisplayed()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun ui_whenLinkedWithGmail_showsStatusCard_syncNowButton_andLinkedDevices() = runComposeUiTest {
        val transport = InMemoryDriveSyncTransport()
        val fakeIdentity = FakeIdentityProvider(configured = true).apply {
            setIdentityForTest(CloudIdentity("uid_ui_primary", "shop.cloud@gmail.com"))
        }
        val ks = newKeyStore("ks_ui_primary")
        val engine = SyncEngine(testDb, transport, ks, { app.deviceIdentity.deviceId })
        app.cloudSyncManager.identityProvider = fakeIdentity
        app.cloudSyncManager.driveAuthProvider = FakeDriveAuthProvider()
        app.cloudSyncManager.syncEngine = engine

        runBlocking {
            app.cloudSyncManager.finishGmailAutoLink(
                identity = CloudIdentity("uid_ui_primary", "shop.cloud@gmail.com"),
                storeName = "متجر القمة"
            ).getOrThrow()
            app.cloudSyncManager.approveJoinRequest(
                JoinRequestEntry("dev_emp_phone", "هاتف الموظف", "1.0", System.currentTimeMillis())
            ).getOrThrow()
        }

        val vm = MainViewModel(app)
        setContent {
            CloudSyncSettingsPage(
                viewModel = vm,
                currentStoreName = "متجر القمة",
                onBack = {}
            )
        }
        waitForIdle()

        onNodeWithTag("cloud_status_card").assertIsDisplayed()
        onNodeWithTag("cloud_sync_now_button").assertIsDisplayed()

        onNodeWithTag("cloud_sync_settings_page")
            .performScrollToNode(hasTestTag("cloud_device_card"))
        onNodeWithTag("cloud_device_card").assertIsDisplayed()
        onNodeWithTag("cloud_devices_list").assertIsDisplayed()
        onNodeWithTag("cloud_toggle_active_dev_emp_phone")
            .assertExists()
            .assertTextContains("إيقاف", substring = false)
    }
}
