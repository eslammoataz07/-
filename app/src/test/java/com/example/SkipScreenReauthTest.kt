package com.example

import android.content.Context
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.CloudSyncUiState
import com.example.core.security.AuthManager
import com.example.core.security.BiometricAuthResult
import com.example.core.security.BiometricCapability
import com.example.core.security.BiometricSettingsManager
import com.example.data.local.AppDatabase
import com.example.data.model.Permissions
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.ui.MainViewModel
import com.example.ui.screens.SecurityAppLockCard
import com.example.ui.screens.SettingsDialogState
import com.example.ui.screens.SettingsPermissions
import com.example.ui.screens.SettingsSecurityState
import com.example.ui.screens.StoreCrashLogCard
import com.example.ui.theme.MatgariTheme
import com.example.util.BackupHelper
import com.example.util.SecurityUtils
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SkipScreenReauthTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var bioSettings: BiometricSettingsManager
    private lateinit var auth: AuthManager
    private var nowMs: Long = 1_700_000_000_000L

    private lateinit var adminUser: UserEntity
    private lateinit var staffWithSettingsUser: UserEntity

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        nowMs = 1_700_000_000_000L
        bioSettings = BiometricSettingsManager.getInstance(context)
        bioSettings.resetAllBiometrics()

        val suffix = "skip_reauth_${UUID.randomUUID()}"
        auth = AuthManager.createForTesting(context, db, prefsSuffix = suffix) { nowMs }
        auth.setAppLockEnabled(true)

        val adminSalt = SecurityUtils.generateSalt()
        val adminHash = SecurityUtils.hashPin("9514", adminSalt)
        adminUser = UserEntity(
            id = "u_admin_skip",
            username = "admin",
            fullName = "مدير المتجر",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            pinSalt = adminSalt,
            pinHash = adminHash,
            isActive = true,
            mustChangePin = false
        )

        val staffSalt = SecurityUtils.generateSalt()
        val staffHash = SecurityUtils.hashPin("2468", staffSalt)
        staffWithSettingsUser = UserEntity(
            id = "u_staff_skip",
            username = "staff",
            fullName = "موظف بإعدادات",
            role = UserRole.CUSTOM.name,
            permissions = listOf(Permissions.SETTINGS_EDIT, Permissions.BACKUP_RESTORE).joinToString(","),
            pinSalt = staffSalt,
            pinHash = staffHash,
            isActive = true,
            mustChangePin = false
        )

        runBlocking {
            db.userDao().insertUser(adminUser)
            db.userDao().insertUser(staffWithSettingsUser)
        }
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `default is disabled and requires normal screen reauth within window`() = runBlocking {
        assertFalse(auth.skipScreenReauthAfterUnlock.value)
        assertTrue(auth.login(adminUser.id, "9514").isSuccess)

        // Default off: screen reauth is required right after login
        assertFalse(auth.isScreenReauthenticated(nowMs))

        // After reauth, valid within window, expires after window
        assertTrue(auth.reauthenticateWithPin("9514", "الإعدادات").isSuccess)
        assertTrue(auth.isScreenReauthenticated(nowMs))
        val afterWindow = nowMs + (AuthManager.REAUTH_WINDOW_MINUTES + 1L) * 60_000L
        assertFalse(auth.isScreenReauthenticated(afterWindow))
    }

    @Test
    fun `admin enables with PIN persists locally and skips screen reauth even after window`() = runBlocking {
        assertTrue(auth.login(adminUser.id, "9514").isSuccess)

        // Wrong PIN rejected
        assertTrue(auth.enableSkipScreenReauthWithPin("1111").isFailure)
        assertFalse(auth.skipScreenReauthAfterUnlock.value)

        // Correct admin PIN enables toggle and logs audit entry
        val enableRes = auth.enableSkipScreenReauthWithPin("9514")
        assertTrue("Expected success: ${enableRes.exceptionOrNull()}", enableRes.isSuccess)
        assertTrue(auth.skipScreenReauthAfterUnlock.value)

        // Even after invalidating session reauth & advancing far past window, remains true while unlocked
        auth.invalidateScreenReauth()
        val farFuture = nowMs + 120L * 60_000L
        assertTrue(auth.isScreenReauthenticated(farFuture))

        // Persists across reloadFromPrefs
        auth.reloadFromPrefs()
        assertTrue(auth.skipScreenReauthAfterUnlock.value)

        val logs = db.auditLogDao().getAllLogs().first()
        assertTrue(logs.any { it.action == "تفعيل الدخول المباشر للشاشات الحساسة" })
    }

    @Test
    fun `admin enables with biometric and rejects failed biometric`() = runBlocking {
        assertTrue(auth.login(adminUser.id, "9514").isSuccess)
        bioSettings.setGlobalBiometricEnabled(true)
        bioSettings.setBiometricEnabledForUser(adminUser.id, true)

        val failRes = auth.enableSkipScreenReauthWithBiometric(
            authResult = BiometricAuthResult.Failed("لم يتم التعرف"),
            capability = BiometricCapability.STRONG_AVAILABLE
        )
        assertTrue(failRes.isFailure)
        assertFalse(auth.skipScreenReauthAfterUnlock.value)

        val okRes = auth.enableSkipScreenReauthWithBiometric(
            authResult = BiometricAuthResult.Success,
            capability = BiometricCapability.STRONG_AVAILABLE
        )
        assertTrue("Expected biometric enable success: ${okRes.exceptionOrNull()}", okRes.isSuccess)
        assertTrue(auth.skipScreenReauthAfterUnlock.value)
        assertTrue(auth.isScreenReauthenticated(nowMs))
    }

    @Test
    fun `non admin with SETTINGS_EDIT cannot enable or disable skip screen reauth`() = runBlocking {
        assertTrue(auth.login(staffWithSettingsUser.id, "2468").isSuccess)

        val enableRes = auth.enableSkipScreenReauthWithPin("2468")
        assertTrue(enableRes.isFailure)
        assertFalse(auth.skipScreenReauthAfterUnlock.value)

        val bioRes = auth.enableSkipScreenReauthWithBiometric(
            authResult = BiometricAuthResult.Success,
            capability = BiometricCapability.STRONG_AVAILABLE
        )
        assertTrue(bioRes.isFailure)
        assertFalse(auth.skipScreenReauthAfterUnlock.value)

        // Even if already enabled by admin, non-admin cannot disable it
        auth.logout()
        assertTrue(auth.login(adminUser.id, "9514").isSuccess)
        assertTrue(auth.enableSkipScreenReauthWithPin("9514").isSuccess)
        auth.logout()

        assertTrue(auth.login(staffWithSettingsUser.id, "2468").isSuccess)
        val disableRes = auth.disableSkipScreenReauth()
        assertTrue(disableRes.isFailure)
        assertTrue(auth.skipScreenReauthAfterUnlock.value)
    }

    @Test
    fun `locking switching user or logging out requires login again even when toggle is enabled`() = runBlocking {
        assertTrue(auth.login(adminUser.id, "9514").isSuccess)
        assertTrue(auth.enableSkipScreenReauthWithPin("9514").isSuccess)
        assertTrue(auth.isScreenReauthenticated(nowMs))

        // Lock app -> immediately false
        auth.lock()
        assertTrue(auth.isLocked.value)
        assertFalse(auth.isScreenReauthenticated(nowMs))
        assertTrue(auth.skipScreenReauthAfterUnlock.value) // preference stays saved locally

        // Unlock again -> true again without needing separate screen reauth
        assertTrue(auth.login(adminUser.id, "9514").isSuccess)
        assertFalse(auth.isLocked.value)
        assertTrue(auth.isScreenReauthenticated(nowMs))

        // Switch user -> immediately false
        auth.switchUser(staffWithSettingsUser.id)
        assertTrue(auth.isLocked.value)
        assertFalse(auth.isScreenReauthenticated(nowMs))

        // Login as staff -> true while unlocked, permissions unchanged
        assertTrue(auth.login(staffWithSettingsUser.id, "2468").isSuccess)
        assertTrue(auth.isScreenReauthenticated(nowMs))
        assertEquals(UserRole.CUSTOM.name, auth.currentUser.value?.role)
        assertFalse(auth.currentUser.value?.hasPermission(Permissions.DATA_WIPE) == true)

        // Logout -> immediately false
        auth.logout()
        assertFalse(auth.isScreenReauthenticated(nowMs))
    }

    @Test
    fun `mustChangePin or inactive user returns false even when toggle is enabled`() = runBlocking {
        assertTrue(auth.login(adminUser.id, "9514").isSuccess)
        assertTrue(auth.enableSkipScreenReauthWithPin("9514").isSuccess)
        assertTrue(auth.isScreenReauthenticated(nowMs))

        auth.setCurrentUserForTesting(adminUser.copy(mustChangePin = true))
        assertFalse(auth.isScreenReauthenticated(nowMs))

        auth.setCurrentUserForTesting(adminUser.copy(isActive = false, mustChangePin = false))
        assertFalse(auth.isScreenReauthenticated(nowMs))
    }

    @Test
    fun `disableAppLock resets skipScreenReauthAfterUnlock to false`() = runBlocking {
        assertTrue(auth.login(adminUser.id, "9514").isSuccess)
        assertTrue(auth.enableSkipScreenReauthWithPin("9514").isSuccess)
        assertTrue(auth.skipScreenReauthAfterUnlock.value)

        // Wrong PIN rejected
        assertTrue(auth.disableAppLock("1111").isFailure)
        assertTrue(auth.appLockEnabled.value)
        assertTrue(auth.skipScreenReauthAfterUnlock.value)

        // Correct PIN disables app lock and resets toggle
        assertTrue(auth.disableAppLock("9514").isSuccess)
        assertFalse(auth.appLockEnabled.value)
        assertFalse(auth.skipScreenReauthAfterUnlock.value)
    }

    @Test
    fun `sensitive exceptions still require PIN verification and preference is excluded from backup`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<MatgariApp>()
        val vm = MainViewModel(app)
        val vmAdminSalt = SecurityUtils.generateSalt()
        val vmAdminHash = SecurityUtils.hashPin("9514", vmAdminSalt)
        val vmAdmin = adminUser.copy(id = "admin_user", pinSalt = vmAdminSalt, pinHash = vmAdminHash)
        app.database.userDao().insertUser(vmAdmin)
        val appAuth = app.authManager
        appAuth.setAppLockEnabled(true)
        assertTrue(appAuth.login(vmAdmin.id, "9514").isSuccess)
        assertTrue(appAuth.enableSkipScreenReauthWithPin("9514").isSuccess)
        assertTrue(appAuth.isScreenReauthenticated())

        // 1) Operational wipe rejects wrong/blank PIN
        assertTrue(vm.executeResetOperationalData("").isFailure)
        assertTrue(vm.executeResetOperationalData("1111").isFailure)

        // 2) Full clear rejects wrong/blank PIN
        assertTrue(vm.executeClearAllStoreData("").isFailure)
        assertTrue(vm.executeClearAllStoreData("1111").isFailure)

        // 3) Backup restore rejects wrong/blank PIN
        assertTrue(vm.executeRestoreBackup("{}", "").isFailure)
        assertTrue(vm.executeRestoreBackup("{}", "1111").isFailure)

        // 4) Disable app lock rejects wrong/blank PIN
        assertTrue(appAuth.disableAppLock("").isFailure)
        assertTrue(appAuth.disableAppLock("1111").isFailure)

        // 5) Change own PIN rejects wrong old PIN (verify via authManager.reauthenticateWithPin path used by changeOwnPinWithOldPin)
        assertTrue(appAuth.reauthenticateWithPin("1111", "تغيير كلمة المرور").isFailure)

        // 6) Backup JSON does NOT include KEY_SKIP_SCREEN_REAUTH
        val exportedJson = BackupHelper.createFullBackupJson(app.database)
        assertFalse(
            "Local skip-screen-reauth preference must never appear in backups",
            exportedJson.contains(AuthManager.KEY_SKIP_SCREEN_REAUTH)
        )
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `SecurityAppLockCard hides toggle when lock off and enforces admin only when lock on`() = runComposeUiTest {
        val app = ApplicationProvider.getApplicationContext<MatgariApp>()
        val vm = MainViewModel(app)
        val dialogs = SettingsDialogState()

        val baseSecurity = SettingsSecurityState(
            allUsers = listOf(adminUser, staffWithSettingsUser),
            appLockEnabled = false,
            cloudSyncState = CloudSyncUiState(),
            globalBiometricEnabled = false,
            autoPromptBiometric = false,
            allowWeakForPrivileged = false,
            enabledBiometricUserIds = emptySet(),
            patternEnabledUserIds = emptySet(),
            showPatternPath = true,
            biometricCapability = BiometricCapability.STRONG_AVAILABLE,
            hasRecoveryQuestions = true,
            skipScreenReauthAfterUnlock = false
        )

        // Case 1: appLockEnabled = false -> toggle hidden
        setContent {
            MatgariTheme {
                SecurityAppLockCard(
                    viewModel = vm,
                    permissions = SettingsPermissions(
                        currentUser = adminUser,
                        canEditSettings = true,
                        canManageUsers = true,
                        canBackup = true,
                        canWipe = true
                    ),
                    security = baseSecurity.copy(appLockEnabled = false),
                    dialogs = dialogs
                )
            }
        }
        waitForIdle()
        onNodeWithTag("settings_skip_screen_reauth_switch").assertDoesNotExist()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `SecurityAppLockCard shows exact text and enables switch for admin only`() = runComposeUiTest {
        val app = ApplicationProvider.getApplicationContext<MatgariApp>()
        val vm = MainViewModel(app)
        val dialogs = SettingsDialogState()

        val lockedSecurity = SettingsSecurityState(
            allUsers = listOf(adminUser, staffWithSettingsUser),
            appLockEnabled = true,
            cloudSyncState = CloudSyncUiState(),
            globalBiometricEnabled = false,
            autoPromptBiometric = false,
            allowWeakForPrivileged = false,
            enabledBiometricUserIds = emptySet(),
            patternEnabledUserIds = emptySet(),
            showPatternPath = true,
            biometricCapability = BiometricCapability.STRONG_AVAILABLE,
            hasRecoveryQuestions = true,
            skipScreenReauthAfterUnlock = false
        )

        setContent {
            MatgariTheme {
                SecurityAppLockCard(
                    viewModel = vm,
                    permissions = SettingsPermissions(
                        currentUser = adminUser,
                        canEditSettings = true,
                        canManageUsers = true,
                        canBackup = true,
                        canWipe = true
                    ),
                    security = lockedSecurity,
                    dialogs = dialogs
                )
            }
        }
        waitForIdle()
        onNodeWithText("عدم طلب كلمة المرور أو البصمة مرة أخرى بعد فتح التطبيق").assertIsDisplayed()
        onNodeWithText("يكفي التحقق عند فتح التطبيق، ثم تدخل الشاشات الحساسة مباشرة").assertIsDisplayed()
        onNodeWithTag("settings_skip_screen_reauth_switch")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertIsOff()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `SecurityAppLockCard disables switch for non admin user`() = runComposeUiTest {
        val app = ApplicationProvider.getApplicationContext<MatgariApp>()
        val vm = MainViewModel(app)
        val dialogs = SettingsDialogState()

        val lockedSecurity = SettingsSecurityState(
            allUsers = listOf(adminUser, staffWithSettingsUser),
            appLockEnabled = true,
            cloudSyncState = CloudSyncUiState(),
            globalBiometricEnabled = false,
            autoPromptBiometric = false,
            allowWeakForPrivileged = false,
            enabledBiometricUserIds = emptySet(),
            patternEnabledUserIds = emptySet(),
            showPatternPath = true,
            biometricCapability = BiometricCapability.STRONG_AVAILABLE,
            hasRecoveryQuestions = true,
            skipScreenReauthAfterUnlock = true
        )

        setContent {
            MatgariTheme {
                SecurityAppLockCard(
                    viewModel = vm,
                    permissions = SettingsPermissions(
                        currentUser = staffWithSettingsUser,
                        canEditSettings = true,
                        canManageUsers = false,
                        canBackup = true,
                        canWipe = false
                    ),
                    security = lockedSecurity,
                    dialogs = dialogs
                )
            }
        }
        waitForIdle()
        onNodeWithTag("settings_skip_screen_reauth_switch")
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .assertIsOn()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `StoreCrashLogCard asks for PIN when toggle off and opens directly when toggle on and unlocked`() = runComposeUiTest {
        val app = ApplicationProvider.getApplicationContext<MatgariApp>()
        val vm = MainViewModel(app)
        val salt = SecurityUtils.generateSalt()
        val hash = SecurityUtils.hashPin("9514", salt)
        val appAdmin = adminUser.copy(id = "admin_user", pinSalt = salt, pinHash = hash)
        runBlocking { app.database.userDao().insertUser(appAdmin) }
        app.authManager.setAppLockEnabled(true)
        runBlocking {
            assertTrue(app.authManager.login(appAdmin.id, "9514").isSuccess)
            app.authManager.disableSkipScreenReauth()
        }

        // Toggle OFF -> clicking view crash log shows PIN dialog
        setContent {
            MatgariTheme {
                StoreCrashLogCard(
                    viewModel = vm,
                    context = app,
                    currentUser = appAdmin,
                    allUsers = listOf(appAdmin),
                    appLockEnabled = true,
                    skipScreenReauthAfterUnlock = false
                )
            }
        }
        waitForIdle()
        onNodeWithTag("view_crash_log_button").performClick()
        waitForIdle()
        onNodeWithTag("crash_log_pin_reverify_dialog").assertIsDisplayed()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `StoreCrashLogCard opens directly when toggle on and unlocked`() = runComposeUiTest {
        val app = ApplicationProvider.getApplicationContext<MatgariApp>()
        val vm = MainViewModel(app)
        val salt = SecurityUtils.generateSalt()
        val hash = SecurityUtils.hashPin("9514", salt)
        val appAdmin = adminUser.copy(id = "admin_user", pinSalt = salt, pinHash = hash)
        runBlocking { app.database.userDao().insertUser(appAdmin) }
        app.authManager.setAppLockEnabled(true)
        runBlocking {
            assertTrue(app.authManager.login(appAdmin.id, "9514").isSuccess)
            assertTrue(app.authManager.enableSkipScreenReauthWithPin("9514").isSuccess)
        }

        // Toggle ON & unlocked -> clicking view crash log opens log dialog directly
        setContent {
            MatgariTheme {
                StoreCrashLogCard(
                    viewModel = vm,
                    context = app,
                    currentUser = appAdmin,
                    allUsers = listOf(appAdmin),
                    appLockEnabled = true,
                    skipScreenReauthAfterUnlock = true
                )
            }
        }
        waitForIdle()
        onNodeWithTag("view_crash_log_button").performClick()
        waitForIdle()
        onNodeWithTag("crash_log_pin_reverify_dialog").assertDoesNotExist()
        onNodeWithTag("local_crash_log_dialog").assertIsDisplayed()
    }
}
