package com.example

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runComposeUiTest
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.CustomerEntity
import com.example.data.model.ProductEntity
import com.example.data.model.SaleEntity
import com.example.data.model.StoreSettingsEntity
import com.example.data.model.SupplierEntity
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.ui.MainViewModel
import com.example.ui.screens.DashboardScreen
import com.example.util.CustomerReceiptGenerator
import com.example.util.LocalCrashLogger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StartupAndBackupHardeningTest {

    @Test
    fun `initializeCleanDatabase preserves prod_1 sampleDataLoaded and real store data`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<MatgariApp>()
        val db = app.database
        val repo = app.repository

        db.storeSettingsDao().upsertSettings(
            StoreSettingsEntity(
                id = 1,
                storeName = "متجر اختباري",
                sampleDataLoaded = true
            )
        )
        db.productDao().insertProduct(
            ProductEntity(
                id = "prod_1",
                name = "منتج حقيقي محفوظ",
                categoryId = "cat_1",
                buyPrice = 50.0,
                sellPrice = 80.0,
                currentStock = 12.0
            )
        )
        db.customerDao().insertCustomer(
            CustomerEntity(
                id = "cust_1",
                name = "عميل حقيقي",
                phone = "01000000001"
            )
        )
        db.supplierDao().insertSupplier(
            SupplierEntity(
                id = "supp_1",
                name = "مورد حقيقي",
                phone = "01000000002"
            )
        )
        db.saleDao().insertSale(
            SaleEntity(
                id = "sample_sale_1",
                invoiceNumber = 1001L,
                totalAmount = 160.0,
                paidAmount = 160.0,
                remainingAmount = 0.0,
                paymentMethod = "CASH",
                createdAt = System.currentTimeMillis()
            )
        )

        // Simulate app startup
        repo.initializeCleanDatabase(seedLegacyDefaultPin = false)

        val prod = db.productDao().getProductById("prod_1")
        val cust = db.customerDao().getCustomerById("cust_1")
        val supp = db.supplierDao().getSupplierById("supp_1")
        val sale = db.saleDao().getSaleById("sample_sale_1")

        assertNotNull("prod_1 must not be deleted on startup", prod)
        assertEquals("منتج حقيقي محفوظ", prod?.name)
        assertNotNull("cust_1 must not be deleted on startup", cust)
        assertNotNull("supp_1 must not be deleted on startup", supp)
        assertNotNull("sample_sale_1 must not be deleted on startup", sale)
    }

    @Test
    fun `writePdfToFile logs writeTo IOException deletes partial file and returns null`() {
        val app = ApplicationProvider.getApplicationContext<MatgariApp>()
        LocalCrashLogger.clearCrashes(app)

        val outFile = File(app.cacheDir, "failed_receipt_${System.currentTimeMillis()}.pdf")
        val result = CustomerReceiptGenerator.writePdfToFile(
            context = app,
            outFile = outFile,
            isRobo = false,
            pageCount = 1,
            sourceName = "CustomerReceiptGenerator.testWriteFailure"
        ) { fos ->
            fos.write("%PDF-partial".toByteArray(Charsets.UTF_8))
            throw IOException("Disk full simulation")
        }

        assertNull("writePdfToFile must return null when writeTo fails", result)
        assertFalse("Partial failed PDF file must be deleted", outFile.exists())

        val crashes = LocalCrashLogger.getCrashes(app)
        assertTrue("Failure must be logged in LocalCrashLogger", crashes.isNotEmpty())
        assertTrue(
            "Logged crash should reference receipt generator failure",
            crashes.any {
                it.screenName.contains("CustomerReceiptGenerator") ||
                    it.message.contains("Disk full simulation")
            }
        )
    }

    @Test
    fun `writePdfToFile rejects empty file and logs error`() {
        val app = ApplicationProvider.getApplicationContext<MatgariApp>()
        LocalCrashLogger.clearCrashes(app)

        val outFile = File(app.cacheDir, "empty_receipt_${System.currentTimeMillis()}.pdf")
        val result = CustomerReceiptGenerator.writePdfToFile(
            context = app,
            outFile = outFile,
            isRobo = false,
            pageCount = 1,
            sourceName = "CustomerReceiptGenerator.testEmpty"
        ) { _ ->
            // Write nothing
        }

        assertNull("Empty PDF must be rejected", result)
        assertFalse("Empty PDF file must be removed", outFile.exists())
        assertTrue("Empty PDF error must be logged", LocalCrashLogger.getCrashes(app).isNotEmpty())
    }

    @Test
    fun `getAutoBackupDisabledWarningText warns only when auto backup is disabled`() {
        val app = ApplicationProvider.getApplicationContext<MatgariApp>()
        val manager = app.autoBackupManager

        val disabledState = manager.state.value.copy(enabled = false)
        val enabledState = manager.state.value.copy(enabled = true)

        val warningWhenDisabled = manager.getAutoBackupDisabledWarningText(disabledState)
        val warningWhenEnabled = manager.getAutoBackupDisabledWarningText(enabledState)

        assertNotNull("Warning must be returned when auto-backup is disabled", warningWhenDisabled)
        assertTrue(warningWhenDisabled!!.contains("النسخ الاحتياطي التلقائي"))
        assertNull("Warning must be null when auto-backup is enabled", warningWhenEnabled)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `DashboardScreen shows auto backup disabled alert for ADMIN and hides for CASHIER`() = runComposeUiTest {
        val app = ApplicationProvider.getApplicationContext<MatgariApp>()
        runBlocking {
            app.repository.initializeCleanDatabase(seedLegacyDefaultPin = false)
        }
        val vm = MainViewModel(app)
        app.autoBackupManager.setAutoBackupEnabled(false)

        val admin = UserEntity(
            id = "test_admin",
            username = "admin",
            fullName = "مدير",
            role = UserRole.ADMIN.name,
            pinHash = "",
            isActive = true
        )
        val salesUser = UserEntity(
            id = "test_sales",
            username = "sales",
            fullName = "مسؤول مبيعات",
            role = UserRole.SALES.name,
            pinHash = "",
            isActive = true
        )

        vm.authManager.setCurrentUserForTesting(admin)

        setContent {
            com.example.ui.theme.MatgariTheme {
                DashboardScreen(
                    viewModel = vm,
                    onNavigateToPos = {},
                    onNavigateToProducts = {},
                    onNavigateToCustomers = {},
                    onNavigateToExpenses = {},
                    onNavigateToInventory = {},
                    onNavigateToOrders = {},
                    onNavigateToPurchases = {},
                    onNavigateToSuppliers = {},
                    onSelectSale = {},
                    onNavigateToBackup = {},
                    onNavigateToCloudSync = {}
                )
            }
        }

        waitForIdle()
        onNodeWithTag("dashboard_auto_backup_disabled_banner").assertIsDisplayed()

        // Enable auto backup -> banner disappears
        app.autoBackupManager.setAutoBackupEnabled(true)
        waitForIdle()
        assertTrue(
            "Banner should disappear when auto-backup is enabled",
            onAllNodesWithTag("dashboard_auto_backup_disabled_banner").fetchSemanticsNodes().isEmpty()
        )

        // Disable again and switch to non-admin user -> banner stays hidden
        app.autoBackupManager.setAutoBackupEnabled(false)
        vm.authManager.setCurrentUserForTesting(salesUser)
        waitForIdle()
        assertTrue(
            "Banner must stay hidden for non-admin user",
            onAllNodesWithTag("dashboard_auto_backup_disabled_banner").fetchSemanticsNodes().isEmpty()
        )
    }
}
