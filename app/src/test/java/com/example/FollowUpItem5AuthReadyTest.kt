package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.Permissions
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.ui.navigation.AppScreen
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h892dp-mdpi")
class FollowUpItem5AuthReadyTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val admin = UserEntity(
        id = "admin_f5",
        username = "admin",
        fullName = "المدير",
        role = UserRole.ADMIN.name,
        permissions = Permissions.getAllPermissions().joinToString(","),
        isActive = true
    )
    private val restricted = UserEntity(
        id = "rest_f5",
        username = "rest",
        fullName = "مستخدم محدود",
        role = UserRole.CUSTOM.name,
        permissions = Permissions.PRODUCTS_VIEW,
        isActive = true
    )

    @Test
    fun adminLockOff_delayedSessionLoad_neverShowsAccessDeniedScreen() {
        val isAuthReady = MutableStateFlow(false)
        val currentUser = MutableStateFlow<UserEntity?>(null)
        val appLockEnabled = MutableStateFlow(false)
        val sawAccessDenied = mutableListOf<Boolean>()

        composeRule.setContent {
            val ready by isAuthReady.collectAsState()
            val user by currentUser.collectAsState()
            val lock by appLockEnabled.collectAsState()

            if (!ready) {
                AuthStartupLoadingScreen("متجري")
            } else if (lock && user == null) {
                androidx.compose.material3.Text("LOGIN", modifier = androidx.compose.ui.Modifier.then(androidx.compose.ui.Modifier))
            } else if (user != null && !AppScreen.canAccess(user, AppScreen.Dashboard)) {
                sawAccessDenied.add(true)
                AccessDeniedScreen(AppScreen.Dashboard, user, onBackToDashboard = {})
            } else {
                androidx.compose.material3.Surface {
                    androidx.compose.material3.Text("DASHBOARD_OK")
                }
            }
        }

        // Initially loading screen shown, NOT AccessDeniedScreen
        composeRule.onNodeWithTag("auth_loading_screen").assertIsDisplayed()
        assertTrue(sawAccessDenied.isEmpty())

        // Simulate delayed admin load completing
        currentUser.value = admin
        isAuthReady.value = true
        composeRule.waitForIdle()
        assertTrue("Admin must NEVER see AccessDeniedScreen during startup", sawAccessDenied.isEmpty())
    }

    @Test
    fun restrictedUser_seesAccessDeniedOnlyAfterAuthReady_andAuthManagerFlipsFlag() {
        val app = ApplicationProvider.getApplicationContext<MatgariApp>()
        val isAuthReady = MutableStateFlow(false)
        val currentUser = MutableStateFlow<UserEntity?>(null)
        var deniedShown = false

        composeRule.setContent {
            val ready by isAuthReady.collectAsState()
            val user by currentUser.collectAsState()

            if (!ready) {
                AuthStartupLoadingScreen("متجري")
            } else if (user != null && !AppScreen.canAccess(user, AppScreen.Users)) {
                deniedShown = true
                AccessDeniedScreen(AppScreen.Users, user, onBackToDashboard = {})
            }
        }

        composeRule.onNodeWithTag("auth_loading_screen").assertIsDisplayed()
        assertFalse(deniedShown)

        currentUser.value = restricted
        isAuthReady.value = true
        composeRule.waitForIdle()
        assertTrue("Restricted user must see AccessDeniedScreen once loaded", deniedShown)

        // Verify AuthManager helper exists & defaults safely when toggled
        app.authManager.setAuthReadyForTesting(false)
        assertFalse(app.authManager.isAuthReady.value)
        app.authManager.setAuthReadyForTesting(true)
        assertTrue(app.authManager.isAuthReady.value)
    }
}
