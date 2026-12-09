package com.example

import android.content.Context
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.runComposeUiTest
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.*
import com.example.data.local.AppDatabase
import com.example.ui.MainViewModel
import com.example.ui.screens.CloudSyncSettingsPage
import com.example.ui.screens.SHOW_EXPERIMENTAL_SYNC_BANNER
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
    fun identityProviderIsolation_noStoreDevicesOrUiCodeImportsCredentialsOrGoogleId() {
        val candidates = listOf(File("src/main/java"), File("app/src/main/java"))
        val mainSourceRoot = candidates.firstOrNull { it.exists() && it.isDirectory }
        assertNotNull("يجب العثور على مجلد الكود المصدري app/src/main/java", mainSourceRoot)

        val forbiddenCredentialPatterns = listOf(
            "androidx.credentials",
            "GoogleIdTokenCredential",
            "GetGoogleIdOption"
        )

        val violations = mutableListOf<String>()
        mainSourceRoot!!.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                if (file.name == "GoogleIdentityProvider.kt") return@forEach
                val content = file.readText()
                forbiddenCredentialPatterns.forEach { pattern ->
                    if (content.contains(pattern)) {
                        violations.add("${file.relativeTo(mainSourceRoot)} references $pattern")
                    }
                }
            }

        assertTrue(
            "مخالفات عزل طبقة الهوية: $violations",
            violations.isEmpty()
        )
    }

    @Test
    fun cloudIdentityProvider_fakeSupportsNullEmail_andEqualPeerCreateAndJoinWorkWithoutApproval() = runBlocking {
        val transport = InMemoryDriveSyncTransport()
        val fakeIdentity = FakeIdentityProvider(configured = true).apply {
            nextSignInIdentity = CloudIdentity(uid = "uid_anon_owner_future", email = null)
        }
        val fakeDriveAuth = FakeDriveAuthProvider()
        val keyStoreA = newKeyStore("ks_phase1_anon_a")
        val devIdentityA = DeviceIdentity(app)
        val engineA = SyncEngine(
            db = testDb,
            transport = transport,
            keyStore = keyStoreA,
            deviceIdProvider = { devIdentityA.deviceId },
            deviceNameProvider = { "جهاز المالك 1" }
        )
        val manager = CloudSyncManager(
            appContext = app,
            identityProvider = fakeIdentity,
            driveAuthProvider = fakeDriveAuth,
            deviceIdentity = devIdentityA,
            prefs = CloudSyncPrefs(app).apply { clear() },
            keyStore = keyStoreA,
            syncEngine = engineA
        )

        val signInRes = manager.signInWithGoogle(app)
        assertTrue(signInRes.isSuccess)
        assertEquals("uid_anon_owner_future", signInRes.getOrThrow().uid)
        assertNull(signInRes.getOrThrow().email)
        assertTrue(fakeIdentity.isSignedIn)

        val meta = manager.createStoreWithPassword("متجر بدون بريد", "StrongSync#2026").getOrThrow()
        assertEquals("uid_anon_owner_future", meta.storeId)
        assertEquals("متجر بدون بريد", meta.name)
        assertEquals(CloudStoreMeta.CURRENT_PROTOCOL_VERSION, meta.protocolVersion)
        assertTrue(manager.state.value.isLinkedActive)
        assertEquals(1, manager.state.value.devices.size)

        // جهاز ثانٍ متساوٍ ينضم مباشرة بكلمة مرور المزامنة دون أي موافقة
        val dbB = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        try {
            val keyStoreB = newKeyStore("ks_phase1_anon_b")
            val engineB = SyncEngine(
                db = dbB,
                transport = transport,
                keyStore = keyStoreB,
                deviceIdProvider = { "dev_peer_b" },
                deviceNameProvider = { "جهاز المالك 2" }
            )
            val outcome = engineB.connectToExistingStore("tok", "StrongSync#2026").getOrThrow()
            assertTrue(outcome is ConnectToStoreResult.Connected)
            val connected = outcome as ConnectToStoreResult.Connected
            assertEquals(1, connected.report.deviceIndexAssigned)
            assertEquals(2, connected.report.storeMeta?.devices?.size)
        } finally {
            dbB.close()
        }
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

        manager.createStoreWithPassword("متجر المسح", "WipePass#2026").getOrThrow()
        assertNotNull(prefs.linkedStoreId)
        assertTrue(ks.hasStoredKey())

        manager.clearLocalLinkOnStoreWipe()
        assertEquals(originalDeviceId, DeviceIdentity(app).deviceId)
        assertNull(prefs.linkedStoreId)
        assertFalse(prefs.cloudDataDeletedOnDrive)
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
        assertEquals("CLOUD_DATA_DELETED", translateAuthError("CLOUD_DATA_DELETED").code)
        assertEquals("LEGACY_PROTOCOL_STORE", translateAuthError("LEGACY_PROTOCOL_STORE").code)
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
    fun viewModel_doesNotBlockDisableAppLockOrDestructiveActionsOnLinkedPeer() = runBlocking {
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
        app.cloudSyncManager.createStoreWithPassword("متجر الاختبار", "VmPass#2026").getOrThrow()
        assertTrue(app.cloudSyncManager.isCloudLinkActive())

        // لا يوجد أي حظر لإيقاف القفل أثناء الربط السحابي (خطأ الفشل الوحيد إن وُجد هو رمز PIN غير صحيح)
        var disableError: String? = null
        vm.disableAppLock("5678") { _, err ->
            disableError = err
        }
        assertTrue(
            "يجب ألا يُرفض إيقاف القفل بسبب الربط السحابي: $disableError",
            disableError == null || !disableError!!.contains("المزامنة")
        )
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun ui_whenNotLinked_showsPeriodicNotice_securityNotice_andGmailSignInButtonOnly() = runComposeUiTest {
        assertFalse(SHOW_EXPERIMENTAL_SYNC_BANNER)
        val fakeIdentity = FakeIdentityProvider(configured = false)
        app.cloudSyncManager.identityProvider = fakeIdentity
        app.cloudSyncManager.driveAuthProvider = FakeDriveAuthProvider()
        runBlocking { app.cloudSyncManager.unlinkThisDevice() }

        val vm = MainViewModel(app)

        setContent {
            CloudSyncSettingsPage(
                viewModel = vm,
                currentStoreName = "متجري",
                onBack = {}
            )
        }
        waitForIdle()

        onNodeWithTag("cloud_periodic_notice").assertIsDisplayed()
        onNodeWithTag("cloud_sign_in_btn")
            .assertIsDisplayed()
            .assertTextContains("تسجيل الدخول بحساب Gmail", substring = true)

        onNodeWithTag("cloud_sync_page")
            .performScrollToNode(hasTestTag("cloud_security_notice"))
        onNodeWithTag("cloud_security_notice").assertIsDisplayed()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun ui_whenLinkedWithGmail_showsStatusCard_syncNow_toggles_recompute_andDeleteDialog() = runComposeUiTest {
        val transport = InMemoryDriveSyncTransport()
        val fakeIdentity = FakeIdentityProvider(configured = true).apply {
            setIdentityForTest(CloudIdentity("uid_ui_peer", "shop.cloud@gmail.com"))
        }
        app.syncKeyStore.clear()
        val engine = SyncEngine(testDb, transport, app.syncKeyStore, { app.deviceIdentity.deviceId })
        app.cloudSyncManager.identityProvider = fakeIdentity
        app.cloudSyncManager.driveAuthProvider = FakeDriveAuthProvider()
        app.cloudSyncManager.syncEngine = engine

        runBlocking {
            app.cloudSyncManager.createStoreWithPassword(
                storeName = "متجر القمة",
                syncPassword = "UiSyncPass#2026"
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

        onNodeWithTag("cloud_linked_status_card").assertIsDisplayed()
        onNodeWithTag("cloud_sync_now_btn").assertIsDisplayed()

        onNodeWithTag("cloud_sync_page")
            .performScrollToNode(hasTestTag("cloud_recompute_btn"))
        onNodeWithTag("cloud_auto_sync_switch").assertIsDisplayed()
        onNodeWithTag("cloud_wifi_only_switch").assertIsDisplayed()
        onNodeWithTag("cloud_recompute_btn").assertIsDisplayed()

        onNodeWithTag("cloud_sync_page")
            .performScrollToNode(hasTestTag("cloud_delete_drive_data_btn"))
        onNodeWithTag("cloud_unlink_btn").assertIsDisplayed()
        onNodeWithTag("cloud_delete_drive_data_btn").performClick()
        waitForIdle()

        onNodeWithTag("cloud_delete_confirm_input").assertIsDisplayed()
        onNodeWithTag("cloud_delete_confirm_btn").assertIsDisplayed()
    }
}
