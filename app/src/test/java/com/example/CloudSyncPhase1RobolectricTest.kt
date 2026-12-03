package com.example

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
import com.example.data.model.ProductEntity
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.ui.MainViewModel
import com.example.ui.screens.CloudSyncSettingsPage
import com.example.util.BackupHelper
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
@Config(sdk = [36])
class CloudSyncPhase1RobolectricTest {

    private lateinit var app: MatgariApp

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        app.cloudSyncPrefs.clear()
        app.cloudSyncManager.backend = FirebaseCloudBackend(app, GoogleIdentityProvider(app))
    }

    @After
    fun tearDown() {
        app.cloudSyncPrefs.clear()
        app.cloudSyncManager.backend = FirebaseCloudBackend(app, GoogleIdentityProvider(app))
    }

    @Test
    fun identityProviderIsolation_noStoreDevicesOrUiCodeImportsCredentialsOrGoogleId() {
        val candidates = listOf(
            File("src/main/java"),
            File("app/src/main/java")
        )
        val mainSourceRoot = candidates.firstOrNull { it.exists() && it.isDirectory }
        assertNotNull("يجب العثور على مجلد الكود المصدري app/src/main/java", mainSourceRoot)

        val forbiddenPatterns = listOf(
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
                val importLines = content.lineSequence()
                    .filter { it.trimStart().startsWith("import ") }
                    .toList()
                forbiddenPatterns.forEach { pattern ->
                    if (importLines.any { it.contains(pattern) } || content.contains("import $pattern")) {
                        violations.add("${file.relativeTo(mainSourceRoot)} imports $pattern")
                    }
                    if (content.contains(pattern)) {
                        violations.add("${file.relativeTo(mainSourceRoot)} references $pattern")
                    }
                }
            }

        assertTrue(
            "يجب عزل androidx.credentials و GoogleIdTokenCredential داخل GoogleIdentityProvider.kt فقط. المخالفات: $violations",
            violations.isEmpty()
        )
    }

    @Test
    fun cloudIdentityProvider_fakeSupportsNullEmail_andStoreDevicesDependOnlyOnUid() = runBlocking {
        var now = 1_700_000_000_000L
        val fakeIdentity = FakeIdentityProvider(configured = true)
        fakeIdentity.nextSignInIdentity = CloudIdentity(
            uid = "uid_anon_owner_future",
            email = null
        )
        val fakeBackend = FakeCloudBackend(
            identityProvider = fakeIdentity,
            clock = { now }
        )
        val manager = CloudSyncManager(
            appContext = app,
            backend = fakeBackend,
            deviceIdentity = DeviceIdentity(app),
            prefs = CloudSyncPrefs(app).apply { clear() },
            clock = { now }
        )

        val signInRes = manager.signIn(app)
        assertTrue(signInRes.isSuccess)
        assertEquals("uid_anon_owner_future", signInRes.getOrThrow().uid)
        assertNull(signInRes.getOrThrow().email)
        assertTrue(fakeIdentity.isSignedIn)

        val storeMeta = manager.createStoreAsPrimary("متجر بدون بريد").getOrThrow()
        assertEquals("uid_anon_owner_future", storeMeta.storeId)
        assertEquals("متجر بدون بريد", storeMeta.name)
        assertTrue(manager.state.value.isPrimaryDevice)
        assertEquals(1, manager.state.value.devices.size)

        // انضمام جهاز ثانٍ بدون الحاجة لأي بريد إلكتروني
        val joinRes = fakeBackend.joinStoreAsSecondary(
            storeId = "uid_anon_owner_future",
            deviceId = "dev_sec_anon",
            deviceName = "جهاز موظف",
            appVersion = "1.0"
        )
        assertTrue(joinRes.isSuccess)
        assertEquals(CloudDeviceRole.SECONDARY, joinRes.getOrThrow().role)

        manager.refresh()
        assertEquals(2, manager.state.value.devices.size)
        assertTrue(manager.setDeviceActive("dev_sec_anon", false).isSuccess)
    }

    @Test
    fun createStoreAsPrimary_andJoinAsSecondary_withZeroBusinessData_andOwnerIsolation() = runBlocking {
        var now = 1_700_000_000_000L
        val fakeIdentity = FakeIdentityProvider(configured = true)
        fakeIdentity.nextSignInIdentity = CloudIdentity(
            uid = "uid_owner_1",
            email = "Owner@Gmail.COM"
        )
        val fakeBackend = FakeCloudBackend(
            identityProvider = fakeIdentity,
            clock = { now }
        )
        val manager = CloudSyncManager(
            appContext = app,
            backend = fakeBackend,
            deviceIdentity = DeviceIdentity(app),
            prefs = CloudSyncPrefs(app).apply { clear() },
            clock = { now }
        )

        val signInRes = manager.signIn(app)
        assertTrue(signInRes.isSuccess)
        assertEquals("owner@gmail.com", signInRes.getOrThrow().email)

        val createRes = manager.createStoreAsPrimary("متجر النور")
        assertTrue(createRes.isSuccess)
        val meta = createRes.getOrThrow()
        assertEquals("uid_owner_1", meta.storeId)
        assertEquals("متجر النور", meta.name)
        assertEquals(manager.deviceIdentity.deviceId, meta.primaryDeviceId)
        assertTrue(meta.requiresAppLock)

        val uiState = manager.state.value
        assertTrue(uiState.isLinkedActive)
        assertTrue(uiState.isPrimaryDevice)
        assertFalse(uiState.isSecondaryDevice)
        assertEquals(CloudDeviceRole.PRIMARY, uiState.currentDeviceRole)
        assertEquals(1, uiState.devices.size)

        // محاولة إنشاء متجر ثانٍ لنفس uid يجب أن تفشل بـ STORE_ALREADY_EXISTS
        val duplicateCreate = fakeBackend.createStoreAsPrimary("متجر ثانٍ", "dev2", "جهاز2", "1.0")
        assertTrue(duplicateCreate.isFailure)
        assertTrue(duplicateCreate.exceptionOrNull()?.message?.contains("STORE_ALREADY_EXISTS") == true)

        // التحقق من عزل المالك (storeId != uid => PERMISSION_DENIED)
        fakeIdentity.setIdentityForTest(CloudIdentity(uid = "uid_other_account", email = "other@gmail.com"))
        val otherRead = fakeBackend.getStoreMeta("uid_owner_1")
        assertTrue(otherRead.isFailure)
        assertTrue(otherRead.exceptionOrNull()?.message?.contains("PERMISSION_DENIED") == true)

        // العودة لحساب المالك وانضمام جهاز ثانوي
        fakeIdentity.setIdentityForTest(CloudIdentity(uid = "uid_owner_1", email = "owner@gmail.com"))
        val joined = fakeBackend.joinStoreAsSecondary("uid_owner_1", "dev_secondary_1", "Samsung A54", "1.0").getOrThrow()
        assertEquals(CloudDeviceRole.SECONDARY, joined.role)
        assertTrue(joined.active)

        // التحقق أن جميع العمليات المسجّلة هي عمليات هوية/متجر/أجهزة فقط بلا أي بيانات تجارية
        val allowedOps = setOf(
            "getStoreMeta", "createStoreAsPrimary", "joinStoreAsSecondary",
            "listDevices", "updateDeviceLastSeen", "setDeviceActive", "transferPrimaryRole"
        )
        assertTrue(fakeBackend.recordedOperations.all { it in allowedOps })
    }

    @Test
    fun transferPrimaryRole_emergencyPromote_andSetDeviceActive_enforcedProperly() = runBlocking {
        val fakeIdentity = FakeIdentityProvider(configured = true)
        fakeIdentity.setIdentityForTest(CloudIdentity("uid_owner_2", "owner2@gmail.com"))
        val fakeBackend = FakeCloudBackend(identityProvider = fakeIdentity)
        val prefs = CloudSyncPrefs(app).apply { clear() }
        val manager = CloudSyncManager(app, fakeBackend, DeviceIdentity(app), prefs)

        manager.refresh()
        manager.createStoreAsPrimary("متجر البركة").getOrThrow()

        // تسجيل جهاز ثانوي
        val sec = fakeBackend.joinStoreAsSecondary("uid_owner_2", "dev_sec_2", "Xiaomi Note", "1.0").getOrThrow()
        manager.refresh()
        assertTrue(manager.state.value.isPrimaryDevice)

        // منع تعطيل الجهاز الأساسي لنفسه
        val selfDisable = manager.setDeviceActive(manager.deviceIdentity.deviceId, false)
        assertTrue(selfDisable.isFailure)

        // نقل دور الأساسي إلى الجهاز الثانوي
        val transferRes = manager.transferPrimaryRoleTo(sec)
        assertTrue(transferRes.isSuccess)
        assertTrue(manager.state.value.isSecondaryDevice)
        assertFalse(manager.state.value.isPrimaryDevice)
        assertEquals("dev_sec_2", manager.state.value.storeMeta?.primaryDeviceId)

        // الجهاز الثانوي لا يستطيع تعطيل الأجهزة
        val secDisableRes = manager.setDeviceActive("dev_sec_2", false)
        assertTrue(secDisableRes.isFailure)
        assertEquals(CloudSyncManager.PRIMARY_ONLY_MESSAGE, secDisableRes.exceptionOrNull()?.message)

        // طوارئ من الجهاز الثانوي: ترقية نفسه كأساسي مرة أخرى
        val promoteRes = manager.emergencyPromoteSelfToPrimary()
        assertTrue(promoteRes.isSuccess)
        assertTrue(manager.state.value.isPrimaryDevice)
        assertEquals(manager.deviceIdentity.deviceId, manager.state.value.storeMeta?.primaryDeviceId)

        // الآن يستطيع تعطيل الجهاز الثانوي داخل التطبيق
        val disableRes = manager.setDeviceActive("dev_sec_2", false)
        assertTrue(disableRes.isSuccess)
        val updatedSec = manager.state.value.devices.find { it.deviceId == "dev_sec_2" }
        assertNotNull(updatedSec)
        assertFalse(updatedSec!!.active)
    }

    @Test
    fun lastSeenAt_throttledTo24Hours_andDisabledDeviceHaltsLink() = runBlocking {
        var now = 1_700_000_000_000L
        val fakeIdentity = FakeIdentityProvider(configured = true)
        fakeIdentity.setIdentityForTest(CloudIdentity("uid_owner_3", "owner3@gmail.com"))
        val fakeBackend = FakeCloudBackend(identityProvider = fakeIdentity, clock = { now })
        val prefs = CloudSyncPrefs(app).apply { clear() }
        val manager = CloudSyncManager(app, fakeBackend, DeviceIdentity(app), prefs, clock = { now })

        manager.refresh()
        manager.createStoreAsPrimary("متجر الأمانة").getOrThrow()

        // لم تمر 24 ساعة بعد -> لا يحدّث
        now += 60_000L
        assertFalse(manager.touchDeviceLastSeenIfDue())

        // بعد مرور 24 ساعة + ثانية -> يحدّث
        now += CloudSyncManager.ONE_DAY_MS + 1_000L
        assertTrue(manager.touchDeviceLastSeenIfDue())
        assertEquals(now, prefs.lastSeenUpdatedAt)

        // تعطيل هذا الجهاز من الخادم ثم فحص lastSeenAt بعد 24 ساعة -> يكتشف DEVICE_DISABLED ويوقف الربط
        fakeBackend.setDeviceActive("uid_owner_3", manager.deviceIdentity.deviceId, false).getOrThrow()
        now += CloudSyncManager.ONE_DAY_MS + 1_000L
        assertFalse(manager.touchDeviceLastSeenIfDue())
        assertTrue(manager.state.value.isDeviceDisabled)
        assertTrue(prefs.isDeviceDisabled)
        assertFalse(manager.isCloudLinkActive())
    }

    @Test
    fun canEnableCloudSync_checksAllLocalRequirements() {
        val salt1234 = SecurityUtils.generateSalt()
        val hash1234 = SecurityUtils.hashPin("1234", salt1234)
        val salt5678 = SecurityUtils.generateSalt()
        val hash5678 = SecurityUtils.hashPin("5678", salt5678)

        val adminDefaultPin = UserEntity(
            id = "u1",
            username = "admin",
            fullName = "المدير",
            role = UserRole.ADMIN.name,
            pinHash = hash1234,
            pinSalt = salt1234,
            mustChangePin = false,
            isActive = true
        )
        val adminStrongPin = UserEntity(
            id = "u1",
            username = "admin",
            fullName = "المدير",
            role = UserRole.ADMIN.name,
            pinHash = hash5678,
            pinSalt = salt5678,
            mustChangePin = false,
            isActive = true
        )
        val cashierNoSettings = UserEntity(
            id = "u2",
            username = "cashier",
            fullName = "كاشير",
            role = UserRole.CUSTOM.name,
            pinHash = hash5678,
            pinSalt = salt5678,
            mustChangePin = false,
            isActive = true,
            permissions = Permissions.POS_SELL
        )

        // 1) قفل التطبيق معطّل + PIN افتراضي 1234
        val res1 = canEnableCloudSync(appLockEnabled = false, users = listOf(adminDefaultPin), currentUser = adminDefaultPin)
        assertFalse(res1.isEligible)
        assertEquals(2, res1.missingRequirements.size)

        // 2) قفل التطبيق مفعّل لكن المستخدم لا يملك صلاحية SETTINGS_EDIT
        val res2 = canEnableCloudSync(appLockEnabled = true, users = listOf(adminStrongPin, cashierNoSettings), currentUser = cashierNoSettings)
        assertFalse(res2.isEligible)
        assertEquals(listOf(CloudRequirementType.CAN_EDIT_SETTINGS), res2.missingRequirements.map { it.type })

        // 3) جميع الشروط مستوفاة
        val res3 = canEnableCloudSync(appLockEnabled = true, users = listOf(adminStrongPin, cashierNoSettings), currentUser = adminStrongPin)
        assertTrue(res3.isEligible)
        assertTrue(res3.missingRequirements.isEmpty())
    }

    @Test
    fun deviceId_persistsAcrossBackupRestoreAndStoreWipe_andCloudPrefsClearedOnWipe() = runBlocking {
        val identity = DeviceIdentity(app)
        val originalDeviceId = identity.deviceId
        assertTrue(originalDeviceId.isNotBlank())

        val prefs = CloudSyncPrefs(app).apply {
            linkedStoreId = "uid_owner_wipe"
            linkedStoreName = "متجر المسح"
            deviceRole = CloudDeviceRole.PRIMARY.name
        }
        val fakeIdentity = FakeIdentityProvider(configured = true)
        fakeIdentity.setIdentityForTest(CloudIdentity("uid_owner_wipe", "wipe@gmail.com"))
        val fakeBackend = FakeCloudBackend(identityProvider = fakeIdentity)
        val manager = CloudSyncManager(app, fakeBackend, identity, prefs)

        // تصدير واستعادة نسخة احتياطية على قاعدة بيانات مؤقتة
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            db.productDao().insertProduct(
                ProductEntity(
                    name = "منتج اختبار",
                    barcode = "123456",
                    buyPrice = 10.0,
                    sellPrice = 15.0,
                    currentStock = 5.0
                )
            )
            val json = BackupHelper.createBackupPayload(db)
            assertFalse(json.contains(originalDeviceId))
            assertFalse(json.contains("uid_owner_wipe"))

            assertTrue(BackupHelper.restoreBackupJson(db, json))
            assertEquals(originalDeviceId, DeviceIdentity(app).deviceId)
            assertEquals("uid_owner_wipe", prefs.linkedStoreId)
        } finally {
            db.close()
        }

        // عند «مسح المتجر»: تُمسح إعدادات الربط ويسجّل الخروج، لكن deviceId يبقى ثابتاً
        manager.clearLocalLinkOnStoreWipe()
        assertEquals(originalDeviceId, DeviceIdentity(app).deviceId)
        assertNull(prefs.linkedStoreId)
        assertNull(prefs.deviceRole)
        assertFalse(fakeIdentity.isSignedIn)
    }

    @Test
    fun translateAuthError_mapsAllKnownErrorsToArabic() {
        assertEquals("DEVELOPER_ERROR (10)", translateAuthError("ApiException: 10 DEVELOPER_ERROR").code)
        assertEquals("CANCELLED", translateAuthError("GetCredentialCancellationException").code)
        assertEquals("NETWORK_ERROR", translateAuthError("UnknownHostException: network").code)
        assertEquals("NO_GOOGLE_ACCOUNT", translateAuthError("NoCredentialException").code)
        assertEquals("FIREBASE_NOT_CONFIGURED", translateAuthError("FIREBASE_NOT_CONFIGURED").code)
        assertEquals("PERMISSION_DENIED", translateAuthError("PERMISSION_DENIED").code)
        assertEquals("DEVICE_DISABLED", translateAuthError("DEVICE_DISABLED").code)
        assertEquals("STORE_ALREADY_EXISTS", translateAuthError("STORE_ALREADY_EXISTS").code)
    }

    @Test
    fun firebaseCloudBackend_andGoogleIdentityProvider_whenNotConfigured_safeWithoutCrash() = runBlocking {
        val provider = GoogleIdentityProvider(app)
        val backend = FirebaseCloudBackend(app, provider)

        assertFalse(provider.isConfigured())
        assertFalse(provider.isSignedIn)
        assertNull(provider.currentIdentity)
        assertEquals("(default)", backend.firestoreDatabaseId())

        val signInRes = provider.signIn(app)
        assertTrue(signInRes.isFailure)
        assertEquals("FIREBASE_NOT_CONFIGURED", translateAuthThrowable(signInRes.exceptionOrNull()).code)

        assertTrue(provider.signOut().isSuccess)
        assertTrue(backend.getStoreMeta("any_uid").isFailure)
    }

    @Test
    fun viewModel_blocksDisableAppLockWhenLinked_andBlocksSecondaryDestructiveActions() = runBlocking {
        val vm = MainViewModel(app)
        val fakeIdentity = FakeIdentityProvider(configured = true)
        fakeIdentity.setIdentityForTest(CloudIdentity("uid_vm_test", "vm@gmail.com"))
        val fakeBackend = FakeCloudBackend(identityProvider = fakeIdentity)
        app.cloudSyncManager.backend = fakeBackend
        app.cloudSyncManager.refresh()
        app.cloudSyncManager.createStoreAsPrimary("متجر الاختبار").getOrThrow()

        // منع تعطيل قفل التطبيق أثناء الربط السحابي
        var disableSuccess = true
        var disableError: String? = null
        vm.disableAppLock("5678") { ok, err ->
            disableSuccess = ok
            disableError = err
        }
        assertFalse(disableSuccess)
        assertEquals(CloudSyncManager.CANNOT_DISABLE_LOCK_WHILE_LINKED, disableError)

        // تحويل هذا الجهاز إلى ثانوي والتحقق من قفل العمليات الحساسة
        val sec = fakeBackend.joinStoreAsSecondary("uid_vm_test", "dev_other_primary", "جهاز آخر", "1.0").getOrThrow()
        app.cloudSyncManager.refresh()
        app.cloudSyncManager.transferPrimaryRoleTo(sec).getOrThrow()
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
    fun ui_whenFirebaseNotConfigured_shows2FAStepInSetupAndDiagnostics_andUpdatedAccountWarning() = runComposeUiTest {
        val fakeIdentity = FakeIdentityProvider(configured = false)
        val fakeBackend = FakeCloudBackend(identityProvider = fakeIdentity)
        app.cloudSyncManager.backend = fakeBackend

        val vm = MainViewModel(app)

        setContent {
            CloudSyncSettingsPage(
                viewModel = vm,
                currentStoreName = "متجري",
                onBack = {}
            )
        }
        waitForIdle()

        // بطاقة عدم إعداد Firebase مع خطوة التحقق بخطوتين
        onNodeWithTag("cloud_firebase_not_configured_card").assertIsDisplayed()
        onNodeWithText("فعّل التحقق بخطوتين على حساب Gmail الخاص بالمتجر", substring = true)
            .assertIsDisplayed()

        // التحذير الثابت المحدّث في بطاقة حساب Google
        onNodeWithTag("cloud_sync_settings_page")
            .performScrollToNode(hasTestTag("cloud_account_card"))
        onNodeWithTag("cloud_dedicated_gmail_warning").assertIsDisplayed()
        onNodeWithText(
            "هذا الحساب مشترك بين كل أجهزة المتجر: كل من يعرف كلمة مروره يستطيع الدخول إلى بيانات المتجر من أي جهاز وتجاوز صلاحيات المستخدمين داخل التطبيق. استخدم Gmail مخصصاً للمتجر فقط، وفعّل التحقق بخطوتين ليوافق المالك على كل جهاز جديد، ولا تشاركه إلا مع من تثق فيه.",
            substring = true
        ).assertIsDisplayed()

        // فتح نافذة معلومات الربط والتحقق من ظهور خطوة التحقق بخطوتين
        onNodeWithTag("cloud_sync_settings_page")
            .performScrollToNode(hasTestTag("cloud_diagnostics_button"))
        onNodeWithTag("cloud_diagnostics_button").performClick()
        waitForIdle()

        onNodeWithTag("cloud_diagnostics_dialog").assertIsDisplayed()
        onNodeWithTag("cloud_diagnostics_db_id").performScrollTo().assertIsDisplayed()
        onNodeWithTag("cloud_diagnostics_2fa_step")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("فعّل التحقق بخطوتين على حساب Gmail الخاص بالمتجر", substring = true)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun ui_primaryDevice_showsDisableInAppButton_underButtonNote_andFixedDevicesGuidance() = runComposeUiTest {
        val fakeIdentity = FakeIdentityProvider(configured = true)
        fakeIdentity.setIdentityForTest(CloudIdentity("uid_ui_primary", "shop.cloud@gmail.com"))
        val fakeBackend = FakeCloudBackend(identityProvider = fakeIdentity)
        app.cloudSyncManager.backend = fakeBackend

        runBlocking {
            app.cloudSyncManager.refresh()
            app.cloudSyncManager.createStoreAsPrimary("متجر القمة").getOrThrow()
            fakeBackend.joinStoreAsSecondary("uid_ui_primary", "dev_emp_phone", "هاتف الموظف", "1.0").getOrThrow()
            app.cloudSyncManager.refresh()
        }

        val vm = MainViewModel(app)
        val expectedGuidance =
            "التعطيل يوقف الربط داخل التطبيق فقط ولا يقطع صلاحية الحساب. لإيقاف موظف سابق: غيّر كلمة مرور Gmail وأزل جهازه من 'أجهزتك' في إعدادات حساب جوجل ثم عطّله هنا"

        setContent {
            CloudSyncSettingsPage(
                viewModel = vm,
                currentStoreName = "متجر القمة",
                onBack = {}
            )
        }
        waitForIdle()

        // التمرير إلى بطاقة الأجهزة
        onNodeWithTag("cloud_sync_settings_page")
            .performScrollToNode(hasTestTag("cloud_device_card"))
        onNodeWithTag("cloud_device_card").assertIsDisplayed()
        onNodeWithTag("cloud_devices_list").assertIsDisplayed()

        // السطر الثابت داخل بطاقة الأجهزة
        onNodeWithTag("cloud_devices_disable_guidance")
            .assertIsDisplayed()
            .assertTextContains(expectedGuidance, substring = true)

        // زر "تعطيل داخل التطبيق" والملاحظة تحته مباشرة للجهاز الثانوي
        onNodeWithTag("cloud_toggle_active_dev_emp_phone")
            .assertExists()
            .assertTextContains("تعطيل داخل التطبيق", substring = false)
        onNodeWithTag("cloud_disable_note_dev_emp_phone")
            .assertExists()
            .assertTextContains(expectedGuidance, substring = true)

        // بطاقة حالة المزامنة ما زالت موجودة بنفس testTag
        onNodeWithTag("cloud_sync_settings_page")
            .performScrollToNode(hasTestTag("cloud_status_card"))
        onNodeWithTag("cloud_status_card").assertIsDisplayed()
    }
}
