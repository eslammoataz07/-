package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.core.security.AuthManager
import com.example.core.security.BiometricAuthResult
import com.example.core.security.BiometricCapability
import com.example.core.security.BiometricSettingsManager
import com.example.data.local.AppDatabase
import com.example.data.model.Permissions
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.ui.screens.resolveDefaultLoginUser
import com.example.ui.screens.sortUsersForLogin
import com.example.util.SecurityUtils
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DefaultLoginUserTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var bioSettings: BiometricSettingsManager
    private lateinit var prefsSuffix: String
    private lateinit var auth: AuthManager
    private var nowMs: Long = 1_760_200_000_000L

    private lateinit var adminUser: UserEntity
    private lateinit var ahmedUser: UserEntity
    private lateinit var zaidUser: UserEntity
    private lateinit var inactiveUser: UserEntity

    private fun makeUser(
        id: String,
        username: String,
        fullName: String,
        role: UserRole,
        pin: String,
        isActive: Boolean = true
    ): UserEntity {
        val salt = SecurityUtils.generateSalt()
        return UserEntity(
            id = id,
            username = username,
            fullName = fullName,
            role = role.name,
            permissions = if (role == UserRole.ADMIN) {
                Permissions.getAllPermissions().joinToString(",")
            } else {
                ""
            },
            pinSalt = salt,
            pinHash = SecurityUtils.hashPin(pin, salt),
            isActive = isActive,
            mustChangePin = false
        )
    }

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        bioSettings = BiometricSettingsManager.getInstance(context)
        bioSettings.resetAllBiometrics()
        bioSettings.setGlobalBiometricEnabled(true)

        prefsSuffix = "default_login_${UUID.randomUUID()}"
        auth = AuthManager.createForTesting(context, db, prefsSuffix = prefsSuffix) { nowMs }
        auth.setAppLockEnabled(true)

        adminUser = makeUser("u_admin", "admin", "محمود المدير", UserRole.ADMIN, "9514")
        ahmedUser = makeUser("u_ahmed", "ahmed", "أحمد كاشير", UserRole.SALES, "2468")
        zaidUser = makeUser("u_zaid", "zaid", "زيد مبيعات", UserRole.SALES, "3579")
        inactiveUser = makeUser("u_old", "old", "باسم موقوف", UserRole.SALES, "8642", isActive = false)

        db.userDao().insertUser(adminUser)
        db.userDao().insertUser(ahmedUser)
        db.userDao().insertUser(zaidUser)
        db.userDao().insertUser(inactiveUser)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun pinLoginPersistsLastUserAcrossLogoutAndRestart() = runBlocking {
        val res = auth.login(zaidUser.id, "3579")
        assertTrue(res.isSuccess)
        assertEquals(zaidUser.id, auth.lastLoginUserId.value)
        assertEquals(zaidUser.id, auth.getLastSuccessfulLoginUserId())

        auth.logout()
        assertEquals(zaidUser.id, auth.selectedLoginUserId.value)
        assertEquals(zaidUser.id, auth.lastLoginUserId.value)

        // Simulate app restart with a fresh AuthManager sharing the same prefsSuffix
        val restartedAuth = AuthManager.createForTesting(context, db, prefsSuffix = prefsSuffix) { nowMs }
        assertEquals(zaidUser.id, restartedAuth.lastLoginUserId.value)
        assertEquals(zaidUser.id, restartedAuth.selectedLoginUserId.value)
    }

    @Test
    fun patternLoginUpdatesLastUser() = runBlocking {
        assertTrue(auth.login(zaidUser.id, "3579").isSuccess)
        assertEquals(zaidUser.id, auth.lastLoginUserId.value)

        val pattern = listOf(0, 1, 2, 5, 8)
        bioSettings.savePatternForUser(ahmedUser.id, pattern).getOrThrow()

        auth.logout()
        val res = auth.loginWithPattern(ahmedUser.id, pattern)
        assertTrue(res.isSuccess)
        assertEquals(ahmedUser.id, auth.lastLoginUserId.value)

        val restartedAuth = AuthManager.createForTesting(context, db, prefsSuffix = prefsSuffix) { nowMs }
        assertEquals(ahmedUser.id, restartedAuth.lastLoginUserId.value)
        assertEquals(ahmedUser.id, restartedAuth.selectedLoginUserId.value)
    }

    @Test
    fun biometricLoginUpdatesLastUser() = runBlocking {
        assertTrue(auth.login(adminUser.id, "9514").isSuccess)
        bioSettings.setBiometricEnabledForUser(ahmedUser.id, true)
        auth.logout()

        val res = auth.loginWithBiometric(
            userId = ahmedUser.id,
            authResult = BiometricAuthResult.Success,
            capability = BiometricCapability.STRONG_AVAILABLE
        )
        assertTrue(res.isSuccess)
        assertEquals(ahmedUser.id, auth.lastLoginUserId.value)

        val restartedAuth = AuthManager.createForTesting(context, db, prefsSuffix = prefsSuffix) { nowMs }
        assertEquals(ahmedUser.id, restartedAuth.lastLoginUserId.value)
        assertEquals(ahmedUser.id, restartedAuth.selectedLoginUserId.value)
    }

    @Test
    fun failedLoginsAndManagerApprovalDoNotChangeLastUser() = runBlocking {
        // Initial successful login as Ahmed
        assertTrue(auth.login(ahmedUser.id, "2468").isSuccess)
        assertEquals(ahmedUser.id, auth.lastLoginUserId.value)

        // Manager approval (verifyAdminPin) must NOT overwrite last login user
        val approval = auth.verifyAdminPin("9514", "موافقة اختبار")
        assertTrue(approval.isSuccess)
        assertEquals(ahmedUser.id, auth.lastLoginUserId.value)

        // Failed PIN login for Zaid must NOT change last login user
        auth.logout()
        val badPin = auth.login(zaidUser.id, "0000")
        assertTrue(badPin.isFailure)
        assertEquals(ahmedUser.id, auth.lastLoginUserId.value)
        assertEquals(ahmedUser.id, auth.selectedLoginUserId.value)

        // Failed pattern login for Zaid must NOT change last login user
        bioSettings.savePatternForUser(zaidUser.id, listOf(0, 1, 2, 5, 8)).getOrThrow()
        val badPattern = auth.loginWithPattern(zaidUser.id, listOf(0, 3, 6, 7, 8))
        assertTrue(badPattern.isFailure)
        assertEquals(ahmedUser.id, auth.lastLoginUserId.value)

        // Failed biometric login for Admin must NOT change last login user
        bioSettings.setBiometricEnabledForUser(adminUser.id, true)
        val badBio = auth.loginWithBiometric(
            userId = adminUser.id,
            authResult = BiometricAuthResult.Failed("لم يتم التعرف"),
            capability = BiometricCapability.STRONG_AVAILABLE
        )
        assertTrue(badBio.isFailure)
        assertEquals(ahmedUser.id, auth.lastLoginUserId.value)
    }

    @Test
    fun sortUsersForLoginPlacesLastUserFirstAndRestByNameAndFiltersInactive() {
        val allUsers = listOf(zaidUser, inactiveUser, adminUser, ahmedUser)
        val sorted = sortUsersForLogin(allUsers, zaidUser.id)

        assertEquals(listOf(zaidUser.id, ahmedUser.id, adminUser.id), sorted.map { it.id })
        assertTrue(sorted.none { it.id == inactiveUser.id })

        val defaultSelected = resolveDefaultLoginUser(
            sortedActiveUsers = sorted,
            preferredUserId = zaidUser.id,
            lastLoginUserId = zaidUser.id,
            currentUser = null
        )
        assertEquals(zaidUser.id, defaultSelected?.id)
    }

    @Test
    fun deletedOrDeactivatedLastUserFallsBackToAdminOrFirstActive() {
        // Deactivated last user
        val sortedWithInactive = sortUsersForLogin(
            users = listOf(zaidUser, inactiveUser, adminUser, ahmedUser),
            lastLoginUserId = inactiveUser.id
        )
        assertEquals(listOf(ahmedUser.id, zaidUser.id, adminUser.id), sortedWithInactive.map { it.id })
        val fallbackFromInactive = resolveDefaultLoginUser(
            sortedActiveUsers = sortedWithInactive,
            preferredUserId = inactiveUser.id,
            lastLoginUserId = inactiveUser.id,
            currentUser = null
        )
        assertEquals(adminUser.id, fallbackFromInactive?.id)

        // Deleted last user and no ADMIN left -> falls back to first active sorted by name
        val nonAdminSorted = sortUsersForLogin(
            users = listOf(zaidUser, ahmedUser),
            lastLoginUserId = "deleted_user_id"
        )
        assertEquals(listOf(ahmedUser.id, zaidUser.id), nonAdminSorted.map { it.id })
        val fallbackNoAdmin = resolveDefaultLoginUser(
            sortedActiveUsers = nonAdminSorted,
            preferredUserId = "deleted_user_id",
            lastLoginUserId = "deleted_user_id",
            currentUser = null
        )
        assertNotNull(fallbackNoAdmin)
        assertEquals(ahmedUser.id, fallbackNoAdmin?.id)

        // Empty list returns null
        assertNull(resolveDefaultLoginUser(emptyList(), "x", "x", null))
    }

    @Test
    fun reloadFromPrefsRestoresPersistedLastLoginUserForDeferredStartup() = runBlocking {
        assertTrue(auth.login(zaidUser.id, "3579").isSuccess)
        val deferred = AuthManager.getInstance(context, db, deferInitialPrefsLoad = true)
        // Use a fresh createForTesting instance with the same prefsSuffix to verify reloadFromPrefs
        assertNotNull(deferred)
        val restarted = AuthManager.createForTesting(context, db, prefsSuffix = prefsSuffix) { nowMs }
        restarted.logout()
        restarted.reloadFromPrefs()
        assertEquals(zaidUser.id, restarted.lastLoginUserId.value)
        assertEquals(zaidUser.id, restarted.selectedLoginUserId.value)
    }

    @Test
    fun switchUserWithNullKeepsLastLoginUserSelected() = runBlocking {
        assertTrue(auth.login(ahmedUser.id, "2468").isSuccess)
        auth.switchUser(null)
        assertEquals(ahmedUser.id, auth.selectedLoginUserId.value)
        assertEquals(ahmedUser.id, auth.lastLoginUserId.value)

        auth.switchUser(zaidUser.id)
        assertEquals(zaidUser.id, auth.selectedLoginUserId.value)
        // Temporary selection must NOT overwrite last successful login user
        assertEquals(ahmedUser.id, auth.lastLoginUserId.value)
    }
}
