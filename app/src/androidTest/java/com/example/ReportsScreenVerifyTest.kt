package com.example

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.data.model.Permissions
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented ART verification test for ReportsScreenKt.
 *
 * Unlike Robolectric (JVM bytecode), running on a real Android device or emulator
 * executes ART's DEX verifier and catches java.lang.VerifyError (e.g. register overflow >255)
 * when loading and composing ReportsScreen.
 */
@RunWith(AndroidJUnit4::class)
class ReportsScreenVerifyTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private fun waitForDatabaseReady(app: MatgariApp) {
        val deadline = System.currentTimeMillis() + 15_000L
        while (!app.isDatabaseReady() && System.currentTimeMillis() < deadline) {
            Thread.sleep(50L)
        }
        assertTrue("Database must become ready after MainActivity launch", app.isDatabaseReady())
    }

    @Test
    fun reportsScreen_opensAndExpandsWithoutVerifyError() {
        val app = composeRule.activity.application as MatgariApp
        waitForDatabaseReady(app)
        composeRule.waitForIdle()

        runBlocking(Dispatchers.IO) {
            val users = app.database.userDao().getAllUsers().first()
            val admin = users.firstOrNull { it.role == UserRole.ADMIN.name } ?: UserEntity(
                id = "admin_reports_verify",
                username = "admin_reports_verify",
                fullName = "مدير اختبار التقارير",
                role = UserRole.ADMIN.name,
                permissions = Permissions.getAllPermissions().joinToString(","),
                isActive = true
            ).also {
                app.database.userDao().insertUser(it)
            }
            app.authManager.setCurrentUserForTesting(admin)
        }
        composeRule.waitForIdle()

        // Navigate: More -> Reports
        composeRule.onNodeWithTag("nav_more").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("more_screen").assertExists()

        composeRule.onNodeWithTag("more_card_التقارير والأرباح").performClick()
        composeRule.waitForIdle()

        // Confirm ReportsScreen loaded and composed cleanly under ART
        composeRule.onNodeWithTag("reports_screen").assertExists()
        composeRule.onNodeWithTag("simple_summary_period_chips").assertExists()

        // Switch periods to exercise state holder & section recompositions
        if (composeRule.onAllNodesWithTag("simple_summary_period_chips").fetchSemanticsNodes().isNotEmpty()) {
            composeRule.onNodeWithText("هذا الشهر", substring = false).performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("اليوم", substring = false).performClick()
            composeRule.waitForIdle()
        }

        // Scroll to details toggle and expand detailed sections
        composeRule.onNodeWithTag("reports_screen")
            .performScrollToNode(hasTestTag("simple_summary_details_toggle"))
        composeRule.onNodeWithTag("simple_summary_details_toggle").performClick()
        composeRule.waitForIdle()

        // Collapse again to verify toggle state round-trip
        composeRule.onNodeWithTag("reports_screen")
            .performScrollToNode(hasTestTag("simple_summary_details_toggle"))
        composeRule.onNodeWithTag("simple_summary_details_toggle").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("reports_screen").assertExists()
    }
}
