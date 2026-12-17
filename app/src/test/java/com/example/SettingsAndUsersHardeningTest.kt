package com.example

import android.content.Context
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runComposeUiTest
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.FullSyncCodec
import com.example.cloud.SyncLocalApplier
import com.example.cloud.SyncLogLine
import com.example.cloud.SyncLogStore
import com.example.cloud.SyncTableRegistry
import com.example.core.security.AuthManager
import com.example.data.local.AppDatabase
import com.example.data.model.Permissions
import com.example.data.model.StoreSettingsEntity
import com.example.data.model.SyncConflictEntity
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.data.repository.StoreRepository
import com.example.ui.MainViewModel
import com.example.ui.screens.SettingsPage
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.UserFormDialog
import com.example.ui.screens.UsersScreen
import com.example.ui.theme.MatgariTheme
import com.example.util.BackupHelper
import com.example.util.EntityJsonCodec
import com.example.util.SecurityUtils
import com.example.util.StoreSettingsValidator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SettingsAndUsersHardeningTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repo: StoreRepository
    private lateinit var admin: UserEntity

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = StoreRepository(db)
        repo.initializeCleanDatabase(seedLegacyDefaultPin = true)
        admin = db.userDao().getUserById("admin_user")!!
    }

    @After
    fun tearDown() {
        db.close()
    }

    // -------------------------------------------------------------------------
    // 1. Settings Validation (Unit + Repository + Compose UI)
    // -------------------------------------------------------------------------

    @Test
    fun validator_normalizesArabicDigitsAndSeparators_and_rejectsInvalidFields() {
        val arabicDecimal = StoreSettingsValidator.validateTaxPercentInput("١٥٫٥")
        assertTrue(arabicDecimal.isValid)
        assertEquals(15.5, arabicDecimal.value!!, 0.0001)

        val commaDecimal = StoreSettingsValidator.validateTaxPercentInput("14,25")
        assertTrue(commaDecimal.isValid)
        assertEquals(14.25, commaDecimal.value!!, 0.0001)

        val persianZero = StoreSettingsValidator.validateTaxPercentInput("۰")
        assertTrue(persianZero.isValid)
        assertEquals(0.0, persianZero.value!!, 0.0001)

        val hundred = StoreSettingsValidator.validateTaxPercentInput("١٠٠")
        assertTrue(hundred.isValid)
        assertEquals(100.0, hundred.value!!, 0.0001)

        // Rejected tax inputs (no silent 14.0 fallback!)
        listOf("", "   ", "abc", "١٤٪", "-0.5", "100.01", "NaN", "Infinity").forEach { bad ->
            val res = StoreSettingsValidator.validateTaxPercentInput(bad)
            assertFalse("Input '$bad' must be rejected", res.isValid)
            assertNotNull(res.errorMessage)
        }

        // Invoice prefix validation
        assertTrue(StoreSettingsValidator.validateInvoicePrefix("INV-").isValid)
        assertTrue(StoreSettingsValidator.validateInvoicePrefix("").isValid)
        assertEquals("INV26", StoreSettingsValidator.validateInvoicePrefix("INV٢٦").value)
        assertFalse(StoreSettingsValidator.validateInvoicePrefix("INV 1").isValid)
        assertFalse(StoreSettingsValidator.validateInvoicePrefix("INV*").isValid)
        assertFalse(StoreSettingsValidator.validateInvoicePrefix("ABCDEFGHIJKLM").isValid)

        // Inactivity lock minutes
        assertTrue(StoreSettingsValidator.validateInactivityLockMinutes(0).isValid)
        assertTrue(StoreSettingsValidator.validateInactivityLockMinutes(60).isValid)
        assertFalse(StoreSettingsValidator.validateInactivityLockMinutes(-1).isValid)
        assertFalse(StoreSettingsValidator.validateInactivityLockMinutes(61).isValid)

        // Font scale / Country code / Store name / Currency / Accent color
        assertFalse(StoreSettingsValidator.validateFontScale("HUGE").isValid)
        assertFalse(StoreSettingsValidator.validateCountryCode("invalid").isValid)
        assertTrue(StoreSettingsValidator.validateCountryCode("+20").isValid)
        assertFalse(StoreSettingsValidator.validateStoreName("   ").isValid)
        assertFalse(StoreSettingsValidator.validateCurrencySymbol(" ").isValid)
        assertFalse(StoreSettingsValidator.validateAccentColor("red").isValid)
        assertTrue(StoreSettingsValidator.validateAccentColor("#0b2a5b").isValid)
    }

    @Test
    fun repository_updateSettings_rejectsOutOfRangeValues_withoutMutatingDb() = runBlocking {
        val before = db.storeSettingsDao().getSettings()!!
        val badValues = listOf(
            before.copy(defaultTaxPercent = -1.0),
            before.copy(defaultTaxPercent = 105.0),
            before.copy(defaultTaxPercent = Double.NaN),
            before.copy(invoicePrefix = "BAD*PREFIX"),
            before.copy(inactivityLockMinutes = 90),
            before.copy(printFontScale = "EXTRA"),
            before.copy(defaultCountryCode = "xx"),
            before.copy(storeName = "   "),
            before.copy(currencySymbol = "")
        )

        for (invalid in badValues) {
            var threw = false
            try {
                repo.updateSettings(invalid, currentUser = admin)
            } catch (_: IllegalArgumentException) {
                threw = true
            }
            assertTrue("Expected IllegalArgumentException for invalid settings $invalid", threw)
        }

        val after = db.storeSettingsDao().getSettings()!!
        assertEquals(before.defaultTaxPercent, after.defaultTaxPercent, 0.0001)
        assertEquals(before.storeName, after.storeName)
        assertEquals(before.inactivityLockMinutes, after.inactivityLockMinutes)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun settingsScreen_rejectsInvalidTax_disablesSave_noSilentFallback14_and_acceptsArabicDigits() = runComposeUiTest {
        val app = ApplicationProvider.getApplicationContext<MatgariApp>()
        runBlocking(Dispatchers.IO) {
            app.database.clearAllTables()
            app.repository.initializeCleanDatabase(seedLegacyDefaultPin = false)
            app.database.userDao().insertUser(admin)
            app.database.storeSettingsDao().updateSettings(
                StoreSettingsEntity(
                    id = 1,
                    storeName = "متجر الاختبار",
                    currencySymbol = "ج.م",
                    defaultTaxPercent = 10.0,
                    showTax = true
                )
            )
            app.authManager.syncInitialSecurityState()
        }
        val vm = MainViewModel(app)
        vm.authManager.setCurrentUserForTesting(admin)

        setContent {
            MatgariTheme {
                SettingsScreen(
                    viewModel = vm,
                    onBack = {},
                    initialPage = SettingsPage.STORE
                )
            }
        }
        waitForIdle()

        // Enter invalid text in tax field -> save disabled + inline error shown, NO silent 14.0 saved
        onNode(hasTestTag("settings_screen")).performScrollToNode(hasTestTag("tax_percent_input"))
        onNode(hasTestTag("tax_percent_input")).performTextReplacement("غير صالح")
        waitForIdle()

        onNode(hasTestTag("tax_percent_error"), useUnmergedTree = true).assertIsDisplayed()
        onNode(hasTestTag("save_settings_button")).assertIsNotEnabled()

        // Enter Arabic digits + Arabic decimal separator "١٥٫٥" -> valid, save enabled, persists 15.5
        onNode(hasTestTag("tax_percent_input")).performTextReplacement("١٥٫٥")
        waitForIdle()

        onNode(hasTestTag("tax_percent_error"), useUnmergedTree = true).assertDoesNotExist()
        onNode(hasTestTag("save_settings_button")).assertIsEnabled().performClick()
        waitUntil(timeoutMillis = 5_000L) {
            val saved = runBlocking(Dispatchers.IO) { app.database.storeSettingsDao().getSettings() }
            saved != null && kotlin.math.abs(saved.defaultTaxPercent - 15.5) < 0.0001
        }
        val saved = runBlocking(Dispatchers.IO) { app.database.storeSettingsDao().getSettings()!! }
        assertEquals(15.5, saved.defaultTaxPercent, 0.0001)
    }

    // -------------------------------------------------------------------------
    // 2. Restore & Sync Clamping Without Rejection
    // -------------------------------------------------------------------------

    @Test
    fun backupRestore_and_sync_clampInvalidSettingsSafely_withLogsAndWarnings() = runBlocking {
        // Backup restore with extreme out-of-range settings
        val backupJson = BackupHelper.createFullBackupJson(db)
        val root = JSONObject(backupJson)
        val badSettingsObj = root.getJSONObject("store_settings").apply {
            put("storeName", "   ")
            put("currencySymbol", "")
            put("defaultTaxPercent", 250.0)
            put("inactivityLockMinutes", 999)
            put("printFontScale", "GIGANTIC")
            put("defaultCountryCode", "invalid_cc")
            put("invoicePrefix", "INV* WITH SPACE AND VERY LONG")
            put("invoiceAccentColor", "not-hex")
        }
        root.put("store_settings", badSettingsObj)

        val restoreOutcome = BackupHelper.restoreBackupJsonWithDetails(db, root.toString())
        assertTrue("Restore must never fail on out-of-range settings", restoreOutcome.success)
        assertTrue("Restore outcome should record sanitization warning", restoreOutcome.warnings.isNotEmpty())

        val restored = db.storeSettingsDao().getSettings()!!
        assertEquals("متجري", restored.storeName)
        assertEquals("ج.م", restored.currencySymbol)
        assertEquals(100.0, restored.defaultTaxPercent, 0.0001)
        assertEquals(StoreSettingsValidator.MAX_INACTIVITY_LOCK_MINUTES, restored.inactivityLockMinutes)
        assertEquals("MEDIUM", restored.printFontScale)
        assertEquals("+20", restored.defaultCountryCode)
        assertEquals("#0B2A5B", restored.invoiceAccentColor)

        // Sync with negative tax & bad settings clamps cleanly and records entry in SyncLogStore
        val syncLogs = SyncLogStore()
        val applier = SyncLocalApplier(db = db, syncLogStore = syncLogs)
        val spec = SyncTableRegistry.BY_TABLE_NAME[SyncTableRegistry.TABLE_STORE_SETTINGS]!!
        val incomingSettings = restored.copy(
            defaultTaxPercent = -20.0,
            inactivityLockMinutes = -5,
            fontSizeScale = "UNKNOWN",
            updatedAt = restored.updatedAt + 5_000L
        )
        val payload = EntityJsonCodec.encodeStoreSettings(incomingSettings, spec.excludedColumns)
        val line = SyncLogLine(
            op = "UPSERT",
            table = SyncTableRegistry.TABLE_STORE_SETTINGS,
            id = "1",
            hlc = "0000000000001:0000:dev_remote",
            updatedAt = incomingSettings.updatedAt,
            deviceId = "dev_remote",
            payload = payload
        )

        val applyResult = applier.applyLinesChunked(listOf(line), isSnapshot = false)
        assertEquals(1, applyResult.appliedCount)
        val afterSync = db.storeSettingsDao().getSettings()!!
        assertEquals(0.0, afterSync.defaultTaxPercent, 0.0001)
        assertEquals(0, afterSync.inactivityLockMinutes)
        assertEquals("MEDIUM", afterSync.fontSizeScale)
        assertTrue(syncLogs.getEntries().any { it.operation == "SANITIZE_SETTINGS" })
    }

    // -------------------------------------------------------------------------
    // 3. Stale Snapshot Field-Level Merge, Concurrent Alert, No-Op & Audit Logs
    // -------------------------------------------------------------------------

    @Test
    fun repository_updateSettings_fieldLevelMerge_noOpSkip_and_sensitiveAuditLog() = runBlocking {
        val baseline = db.storeSettingsDao().getSettings()!!

        // 1. No-op save writes nothing & creates 0 audit logs
        val logsBefore = db.auditLogDao().getAllLogs().first().size
        var noOpCalled = false
        repo.updateSettings(
            settings = baseline.copy(),
            currentUser = admin,
            baseline = baseline,
            onNoOp = { noOpCalled = true }
        )
        assertTrue(noOpCalled)
        assertEquals(logsBefore, db.auditLogDao().getAllLogs().first().size)

        // 2. Concurrent DB modification (e.g. from sync or security tab) happens while user holds old baseline
        val concurrentInDb = baseline.copy(
            allowNegativeStock = true,
            inactivityLockMinutes = 15,
            updatedAt = baseline.updatedAt + 10_000L
        )
        db.storeSettingsDao().updateSettings(concurrentInDb)

        // User edits ONLY storeName and defaultTaxPercent relative to old baseline
        val userEdited = baseline.copy(
            storeName = "متجر النجاح",
            defaultTaxPercent = 15.0,
            showTax = true,
            allowSellingReservedStock = true,
            invoicePrefix = "S26-",
            defaultCountryCode = "+966"
        )
        var concurrentAlertFields: List<String> = emptyList()
        repo.updateSettings(
            settings = userEdited,
            currentUser = admin,
            baseline = baseline,
            onRemoteConcurrentChanges = { concurrentAlertFields = it }
        )

        val mergedDb = db.storeSettingsDao().getSettings()!!
        // Concurrent changes preserved!
        assertTrue("Concurrent allowNegativeStock must not be overwritten", mergedDb.allowNegativeStock)
        assertEquals("Concurrent inactivityLockMinutes must not be overwritten", 15, mergedDb.inactivityLockMinutes)
        // User edits applied!
        assertEquals("متجر النجاح", mergedDb.storeName)
        assertEquals(15.0, mergedDb.defaultTaxPercent, 0.0001)
        assertTrue(mergedDb.allowSellingReservedStock)
        assertEquals("S26-", mergedDb.invoicePrefix)
        assertEquals("+966", mergedDb.defaultCountryCode)

        // User alerted about concurrent fields
        assertTrue(concurrentAlertFields.isNotEmpty())
        assertTrue(concurrentAlertFields.any { it.contains("المخزون السالب") || it.contains("الخمول") })

        // Sensitive fields audit log contains old & new values
        val auditLogs = db.auditLogDao().getAllLogs().first()
        val settingsAudit = auditLogs.firstOrNull { it.action == "تعديل إعدادات المتجر" }
        assertNotNull(settingsAudit)
        assertTrue(settingsAudit!!.details.contains("نسبة الضريبة %"))
        assertTrue(settingsAudit.details.contains("[14.0] -> [15.0]"))
        assertTrue(settingsAudit.details.contains("بادئة الفواتير"))
        assertTrue(settingsAudit.details.contains("[S26-]"))
        assertTrue(settingsAudit.details.contains("[+20] -> [+966]"))
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun settingsScreen_preservesDraftWhenRemoteChangesArrive_and_showsConcurrentBanner() = runComposeUiTest {
        val app = ApplicationProvider.getApplicationContext<MatgariApp>()
        runBlocking(Dispatchers.IO) {
            app.database.clearAllTables()
            app.repository.initializeCleanDatabase(seedLegacyDefaultPin = false)
            app.database.userDao().insertUser(admin)
            app.database.storeSettingsDao().updateSettings(
                StoreSettingsEntity(id = 1, storeName = "المتجر الأصلي", currencySymbol = "ج.م", defaultTaxPercent = 14.0)
            )
            app.authManager.syncInitialSecurityState()
        }
        val vm = MainViewModel(app)
        vm.authManager.setCurrentUserForTesting(admin)

        setContent {
            MatgariTheme {
                SettingsScreen(
                    viewModel = vm,
                    onBack = {},
                    initialPage = SettingsPage.STORE
                )
            }
        }
        waitForIdle()

        // User begins editing storeName
        onNode(hasTestTag("store_name_input")).performTextReplacement("اسم لم يُحفظ بعد")
        waitForIdle()

        // Remote update changes currencySymbol & allowNegativeStock while user is editing
        runBlocking(Dispatchers.IO) {
            val latest = app.database.storeSettingsDao().getSettings()!!
            app.database.storeSettingsDao().updateSettings(
                latest.copy(
                    currencySymbol = "ر.س",
                    allowNegativeStock = true,
                    updatedAt = latest.updatedAt + 5_000L
                )
            )
        }
        waitUntil(timeoutMillis = 5_000L) {
            onAllNodes(hasTestTag("concurrent_settings_changed_banner")).fetchSemanticsNodes().isNotEmpty()
        }

        // User's unsaved edit is preserved AND concurrent alert banner appears
        onNode(hasTestTag("concurrent_settings_changed_banner")).assertIsDisplayed()
        onNode(hasTestTag("store_name_input") and hasText("اسم لم يُحفظ بعد")).assertExists()
    }

    // -------------------------------------------------------------------------
    // 4. PIN Strength Policy + Mandatory mustChangePin = true
    // -------------------------------------------------------------------------

    @Test
    fun pinPolicy_rejectsWeakPins_onCreateAndReset_and_forcesMustChangePin() = runBlocking {
        val weakPins = listOf("", "0000", "1111", "1234", "١٢٣٤", "4321", "123456", "9999", "12a4")
        for ((idx, weak) in weakPins.withIndex()) {
            var rejectedOnCreate = false
            try {
                repo.saveUser(
                    UserEntity(
                        id = "u_weak_$idx",
                        username = "weakuser$idx",
                        fullName = "مستخدم ضعيف",
                        role = UserRole.SALES.name,
                        permissions = Permissions.POS_SELL
                    ),
                    newPin = weak,
                    isNew = true,
                    currentUser = admin
                )
            } catch (_: IllegalArgumentException) {
                rejectedOnCreate = true
            }
            assertTrue("Weak PIN '$weak' must be rejected on user create", rejectedOnCreate)
            assertNull(db.userDao().getUserById("u_weak_$idx"))
        }

        // Valid strong PIN succeeds AND forces mustChangePin = true
        val staff = UserEntity(
            id = "u_staff_1",
            username = "StaffUser",
            fullName = "موظف مبيعات",
            role = UserRole.SALES.name,
            permissions = Permissions.POS_SELL,
            mustChangePin = false
        )
        repo.saveUser(staff, newPin = "2581", isNew = true, currentUser = admin)
        val created = db.userDao().getUserById("u_staff_1")!!
        assertTrue("Admin-created user PIN must enforce mustChangePin = true", created.mustChangePin)
        assertEquals("staffuser", created.username)

        // Login with temporary PIN triggers mandatory PIN change gate (keeps locked + sets pendingPinChangeUser)
        val auth = AuthManager.createForTesting(context, db, prefsSuffix = "pin_policy_test")
        auth.setAppLockEnabled(true)
        val firstLogin = auth.login(created.id, "2581")
        assertTrue(firstLogin.isFailure)
        assertEquals(created.id, auth.pendingPinChangeUser.value?.id)
        assertNull(auth.currentUser.value)

        // User completes mandatory change to strong PIN -> mustChangePin becomes false
        val changeRes = auth.changePin(created.id, "4826")
        assertTrue(changeRes.isSuccess)
        assertFalse(db.userDao().getUserById(created.id)!!.mustChangePin)

        // Weak PIN on admin reset is rejected
        var rejectedOnReset = false
        try {
            repo.saveUser(db.userDao().getUserById(created.id)!!, newPin = "1234", isNew = false, currentUser = admin)
        } catch (_: IllegalArgumentException) {
            rejectedOnReset = true
        }
        assertTrue(rejectedOnReset)
        assertFalse(db.userDao().getUserById(created.id)!!.mustChangePin)

        // Strong PIN reset succeeds AND sets mustChangePin = true again
        repo.saveUser(db.userDao().getUserById(created.id)!!, newPin = "7395", isNew = false, currentUser = admin)
        val afterReset = db.userDao().getUserById(created.id)!!
        assertTrue("Admin PIN reset must enforce mustChangePin = true", afterReset.mustChangePin)
        assertTrue(SecurityUtils.verifyPin("7395", afterReset.pinSalt, afterReset.pinHash))
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun resetPinDialog_inUsersScreen_blocksWeakAndArabicWeakPins_allowsStrongPin() = runComposeUiTest {
        val app = ApplicationProvider.getApplicationContext<MatgariApp>()
        lateinit var cashier: UserEntity
        runBlocking(Dispatchers.IO) {
            app.database.clearAllTables()
            app.repository.initializeCleanDatabase(seedLegacyDefaultPin = false)
            app.database.userDao().insertUser(admin)
            val salt = SecurityUtils.generateSalt()
            cashier = UserEntity(
                id = "u_cashier_ui",
                username = "cashierui",
                fullName = "كاشير واجهة",
                role = UserRole.SALES.name,
                permissions = Permissions.POS_SELL,
                pinSalt = salt,
                pinHash = SecurityUtils.hashPin("2468", salt),
                mustChangePin = false,
                isActive = true
            )
            app.database.userDao().insertUser(cashier)
            app.authManager.syncInitialSecurityState()
        }
        val vm = MainViewModel(app)
        vm.authManager.setCurrentUserForTesting(admin)

        setContent {
            MatgariTheme {
                UsersScreen(viewModel = vm, onBack = {})
            }
        }
        waitForIdle()

        onNode(hasTestTag("reset_pin_btn_cashierui")).performClick()
        waitForIdle()
        onNode(hasTestTag("reset_pin_dialog")).assertIsDisplayed()
        onNode(hasTestTag("reset_pin_confirm_btn")).assertIsNotEnabled()

        // Try Arabic weak PIN "١٢٣٤" -> rejected, confirm disabled, error shown
        onNode(hasTestTag("reset_pin_input")).performTextInput("١٢٣٤")
        waitForIdle()
        onNode(hasTestTag("reset_pin_error"), useUnmergedTree = true).assertIsDisplayed()
        onNode(hasTestTag("reset_pin_confirm_btn")).assertIsNotEnabled()

        // Enter strong PIN "7395" -> confirm enabled & saves with mustChangePin = true
        onNode(hasTestTag("reset_pin_input")).performTextReplacement("7395")
        waitForIdle()
        onNode(hasTestTag("reset_pin_confirm_btn")).assertIsEnabled().performClick()
        waitUntil(timeoutMillis = 5_000L) {
            onAllNodes(hasTestTag("reset_pin_dialog")).fetchSemanticsNodes().isEmpty()
        }

        onNode(hasTestTag("reset_pin_dialog")).assertDoesNotExist()
        val updated = runBlocking(Dispatchers.IO) { app.database.userDao().getUserById("u_cashier_ui")!! }
        assertTrue(updated.mustChangePin)
        assertTrue(SecurityUtils.verifyPin("7395", updated.pinSalt, updated.pinHash))
    }

    // -------------------------------------------------------------------------
    // 5. Username Uniqueness Across Active & Inactive Users
    // -------------------------------------------------------------------------

    @Test
    fun repository_rejectsDuplicateNormalizedUsername_includingInactiveAndCaseSpaces() = runBlocking {
        repo.saveUser(
            UserEntity(
                id = "u_ahmed",
                username = "AhmedAli",
                fullName = "أحمد علي",
                role = UserRole.SALES.name,
                permissions = Permissions.POS_SELL,
                isActive = false // Even inactive user reserves the username!
            ),
            newPin = "2581",
            isNew = true,
            currentUser = admin
        )

        var duplicateThrew = false
        try {
            repo.saveUser(
                UserEntity(
                    id = "u_ahmed_2",
                    username = " ahmed ali ",
                    fullName = "أحمد آخر",
                    role = UserRole.SALES.name,
                    permissions = Permissions.POS_SELL
                ),
                newPin = "3692",
                isNew = true,
                currentUser = admin
            )
        } catch (_: IllegalArgumentException) {
            duplicateThrew = true
        }
        assertTrue("Duplicate username (case + whitespace + inactive) must be rejected", duplicateThrew)
        assertNull(db.userDao().getUserById("u_ahmed_2"))
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun userFormDialog_showsDuplicateUsernameError_and_disablesSave() = runComposeUiTest {
        val existingUsers = listOf(
            admin,
            UserEntity(id = "u_sara", username = "sara", fullName = "سارة", isActive = false)
        )
        val draftUser = UserEntity(
            id = "u_new",
            username = "",
            fullName = "سارة الجديدة",
            role = UserRole.SALES.name,
            permissions = Permissions.POS_SELL
        )

        setContent {
            MatgariTheme {
                UserFormDialog(
                    user = draftUser,
                    isNew = true,
                    viewModel = null,
                    actorUser = admin,
                    existingUsers = existingUsers,
                    onDismiss = {},
                    onSave = { _, _ -> }
                )
            }
        }
        waitForIdle()

        onNode(hasTestTag("user_form_scroll_list")).performScrollToNode(hasTestTag("user_username_input"))
        onNode(hasTestTag("user_username_input")).performTextInput(" SARA ")
        waitForIdle()

        onNode(hasTestTag("user_username_error"), useUnmergedTree = true).assertIsDisplayed()

        onNode(hasTestTag("user_form_scroll_list")).performScrollToNode(hasTestTag("user_pin_input"))
        onNode(hasTestTag("user_pin_input")).performTextInput("2581")
        waitForIdle()

        onNode(hasTestTag("save_user_btn")).assertIsNotEnabled()
    }

    // -------------------------------------------------------------------------
    // 6. Sync: Duplicate Username Collision & Last Active Admin Protection
    // -------------------------------------------------------------------------

    @Test
    fun sync_duplicateUsernameBetweenDifferentIds_preservesBothAndRecordsConflict() = runBlocking {
        // Older local user created at t=1000 on dev_local with username "cashier"
        val olderLocal = UserEntity(
            id = "u_local_older",
            username = "cashier",
            fullName = "كاشير أقدم",
            role = UserRole.SALES.name,
            permissions = Permissions.POS_SELL,
            updatedAt = 1000L,
            deviceId = "dev_local",
            isActive = true
        )
        db.userDao().insertUser(olderLocal)

        // Newer remote user created offline on dev_remote at t=2000 with same normalized username " CASHIER "
        val newerRemote = UserEntity(
            id = "u_remote_newer",
            username = " CASHIER ",
            fullName = "كاشير أحدث",
            role = UserRole.SALES.name,
            permissions = Permissions.POS_SELL,
            updatedAt = 2000L,
            deviceId = "dev_remote",
            isActive = true
        )
        val applier = SyncLocalApplier(db = db)
        val line = SyncLogLine(
            op = "UPSERT",
            table = SyncTableRegistry.TABLE_USERS,
            id = newerRemote.id,
            hlc = "0000000002000:0001:dev_remote",
            updatedAt = newerRemote.updatedAt,
            deviceId = "dev_remote",
            payload = FullSyncCodec.encodeUserForSync(newerRemote)
        )
        applier.applyLinesChunked(listOf(line), isSnapshot = false)

        val localAfter = db.userDao().getUserById("u_local_older")
        val remoteAfter = db.userDao().getUserById("u_remote_newer")
        assertNotNull(localAfter)
        assertNotNull(remoteAfter)
        assertEquals("cashier", localAfter!!.username)
        assertEquals("cashier_2", remoteAfter!!.username)

        val conflicts = db.syncDao().getAllConflicts()
        assertTrue(conflicts.any { it.type == SyncConflictEntity.TYPE_DUPLICATE_USERNAME_CONFLICT && it.entityId == "u_remote_newer" })
    }

    @Test
    fun sync_lastActiveAdminProtection_blocksRemoteDemotionDeactivationAndDeletion() = runBlocking {
        val applier = SyncLocalApplier(db = db)

        // 1. Remote demotion of sole active admin -> blocked, stays ADMIN + active, conflict recorded
        val demotedAdmin = admin.copy(
            role = UserRole.SALES.name,
            permissions = Permissions.POS_SELL,
            updatedAt = admin.updatedAt + 5_000L,
            deviceId = "dev_other"
        )
        applier.applyLinesChunked(
            listOf(
                SyncLogLine(
                    op = "UPSERT",
                    table = SyncTableRegistry.TABLE_USERS,
                    id = admin.id,
                    hlc = "0000000005000:0001:dev_other",
                    updatedAt = demotedAdmin.updatedAt,
                    deviceId = "dev_other",
                    payload = FullSyncCodec.encodeUserForSync(demotedAdmin)
                )
            ),
            isSnapshot = false
        )
        var currentAdmin = db.userDao().getUserById(admin.id)!!
        assertEquals(UserRole.ADMIN.name, currentAdmin.role)
        assertTrue(currentAdmin.isActive)

        // 2. Remote deactivation of sole active admin -> blocked
        val deactivatedAdmin = currentAdmin.copy(
            isActive = false,
            updatedAt = currentAdmin.updatedAt + 5_000L,
            deviceId = "dev_other"
        )
        applier.applyLinesChunked(
            listOf(
                SyncLogLine(
                    op = "UPSERT",
                    table = SyncTableRegistry.TABLE_USERS,
                    id = admin.id,
                    hlc = "0000000010000:0001:dev_other",
                    updatedAt = deactivatedAdmin.updatedAt,
                    deviceId = "dev_other",
                    payload = FullSyncCodec.encodeUserForSync(deactivatedAdmin)
                )
            ),
            isSnapshot = false
        )
        currentAdmin = db.userDao().getUserById(admin.id)!!
        assertEquals(UserRole.ADMIN.name, currentAdmin.role)
        assertTrue(currentAdmin.isActive)

        // 3. Remote DELETE of sole active admin -> blocked & no tombstone created
        applier.applyLinesChunked(
            listOf(
                SyncLogLine(
                    op = "DELETE",
                    table = SyncTableRegistry.TABLE_USERS,
                    id = admin.id,
                    hlc = "0000000020000:0001:dev_other",
                    updatedAt = currentAdmin.updatedAt + 10_000L,
                    deviceId = "dev_other",
                    payload = null
                )
            ),
            isSnapshot = false
        )
        val afterDeleteAttempt = db.userDao().getUserById(admin.id)
        assertNotNull("Sole active admin must never be deleted via sync", afterDeleteAttempt)
        assertEquals(UserRole.ADMIN.name, afterDeleteAttempt!!.role)
        assertTrue(afterDeleteAttempt.isActive)
        assertNull(db.syncDao().getTombstone(SyncTableRegistry.TABLE_USERS, admin.id))

        val conflicts = db.syncDao().getAllConflicts()
        assertTrue(conflicts.any { it.type == SyncConflictEntity.TYPE_LAST_ADMIN_PROTECTION_CONFLICT && it.entityId == admin.id })
    }

    // -------------------------------------------------------------------------
    // 7. Unified User Mutation Paths & Transaction Atomic Escalation Audit
    // -------------------------------------------------------------------------

    @Suppress("DEPRECATION")
    @Test
    fun legacyUserMethods_enforceAllGuards_and_escalationRejectionPersistsAuditOutsideRollback() = runBlocking {
        // Legacy insertUser enforces strong PIN & requires actor
        var legacyWeakRejected = false
        try {
            repo.insertUser(
                UserEntity(
                    id = "u_leg_weak",
                    username = "legweak",
                    fullName = "مستخدم قديم",
                    role = UserRole.SALES.name,
                    pinCode = "1234"
                ),
                currentUser = admin
            )
        } catch (_: IllegalArgumentException) {
            legacyWeakRejected = true
        }
        assertTrue(legacyWeakRejected)
        assertNull(db.userDao().getUserById("u_leg_weak"))

        // Legacy insertUser with strong PIN succeeds cleanly
        val subMgr = UserEntity(
            id = "u_sub_mgr",
            username = "submgr",
            fullName = "مشرف",
            role = UserRole.CUSTOM.name,
            permissions = "${Permissions.USERS_MANAGE},${Permissions.POS_SELL}",
            pinCode = "2581"
        )
        repo.insertUser(subMgr, currentUser = admin)
        val loadedMgr = db.userDao().getUserById("u_sub_mgr")!!
        assertTrue(loadedMgr.mustChangePin)

        // Legacy updateUser enforces privilege escalation check AND persists audit log despite tx rollback
        var updateEscalationRejected = false
        try {
            repo.updateUser(
                loadedMgr.copy(role = UserRole.ADMIN.name, permissions = Permissions.getAllPermissions().joinToString(",")),
                currentUser = loadedMgr
            )
        } catch (_: SecurityException) {
            updateEscalationRejected = true
        }
        assertTrue(updateEscalationRejected)
        assertEquals(UserRole.CUSTOM.name, db.userDao().getUserById("u_sub_mgr")!!.role)

        val logs = db.auditLogDao().getAllLogs().first()
        assertTrue(
            "Privilege escalation rejection audit log must survive rolled-back transaction",
            logs.any { it.action == "محاولة رفع صلاحيات مرفوضة" && it.userId == "u_sub_mgr" }
        )

        // Legacy deleteUser prevents deleting the last active admin
        var lastAdminDeleteRejected = false
        try {
            repo.deleteUser(admin, currentUser = admin)
        } catch (_: IllegalStateException) {
            lastAdminDeleteRejected = true
        }
        assertTrue(lastAdminDeleteRejected)
        assertNotNull(db.userDao().getUserById(admin.id))
    }
}
