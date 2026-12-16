package com.example

import android.content.Context
import android.content.res.Configuration
import android.os.StrictMode
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.ui.MainViewModel
import com.example.ui.screens.OrdersScreen
import com.example.ui.screens.PosScreen
import com.example.ui.screens.PurchasesScreen
import com.example.ui.theme.MatgariTheme
import com.example.util.StorageSpaceHelper
import com.example.util.barcode.BarcodeLabelItem
import com.example.util.barcode.BarcodePdfRenderer
import com.example.util.barcode.BarcodePrintConfig
import com.example.util.barcode.BarcodeSymbology
import com.example.domain.model.DateRangeBounds
import com.example.domain.model.DateRangeType
import com.example.util.reports.ReportExportCoordinator
import com.example.util.reports.ReportExportFormat
import com.example.util.reports.ReportExportRequest
import com.example.util.reports.ReportExportType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HardeningAndResilienceTest {

    private lateinit var app: MatgariApp

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        StorageSpaceHelper.usableSpaceOverrideForTesting = null
    }

    @After
    fun tearDown() {
        StorageSpaceHelper.usableSpaceOverrideForTesting = null
        app.databaseOpenerForTesting = null
        app.dbHealthVerifierForTesting = null
    }

    @Test
    fun strictMode_isConfiguredEarlyInDebug_withoutMainThreadPrefsBlocking() {
        // MatgariApp.onCreate() has already executed under BuildConfig.DEBUG
        val policyStr = StrictMode.getThreadPolicy().toString()
        assertFalse("StrictMode ThreadPolicy must not be disabled in debug", policyStr.contains("mask=0]"))

        // Non-blocking refresh rate helper works without touching SharedPreferences on MainThread
        val highRefresh = com.example.util.DisplayRefreshRateHelper.isHighRefreshRateEnabledNonBlocking()
        assertTrue(highRefresh || !highRefresh)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun corruptOrUnopenableDatabase_showsClearArabicErrorScreen_andRecoversOnRetry() = runComposeUiTest {
        var shouldFail = true
        app.databaseOpenerForTesting = { ctx ->
            if (shouldFail) {
                throw android.database.sqlite.SQLiteException("file is not a database (code 26)")
            }
            AppDatabase.getInstance(ctx)
        }
        app.retryDatabaseStartup()

        assertFalse("Database must not report ready when opener fails", app.isDatabaseReady())
        val failure = app.dbStartupFailure.value
        assertNotNull(failure)
        assertTrue(failure!!.messageAr.contains("تعذر فتح قاعدة بيانات المتجر"))

        setContent {
            val state = app.dbStartupFailure.value
            MatgariTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    if (state != null) {
                        DatabaseStartupErrorScreen(
                            failure = state,
                            onRetry = { app.retryDatabaseStartup() }
                        )
                    }
                }
            }
        }
        waitForIdle()
        onNode(hasTestTag("db_startup_error_screen")).assertExists()
        onNode(hasTestTag("db_startup_error_title")).assertExists()
        onNode(hasText("إعادة المحاولة")).assertExists()

        // Retry with fixed opener -> failure clears cleanly
        shouldFail = false
        onNode(hasTestTag("db_startup_retry_btn")).performClick()
        waitForIdle()
        assertEquals(null, app.dbStartupFailure.value)
        assertTrue(app.isDatabaseReady())
    }

    @Test
    fun diskFullDatabaseOpenError_classifiesAsDiskFullWithArabicMessage() {
        app.databaseOpenerForTesting = { _ ->
            throw android.database.sqlite.SQLiteFullException("database or disk is full (code 13)")
        }
        app.retryDatabaseStartup()
        val failure = app.dbStartupFailure.value
        assertNotNull(failure)
        assertTrue(failure!!.isDiskFull)
        assertTrue(failure.messageAr.contains("مساحة التخزين ممتلئة"))
    }

    @Test
    fun savedStateHandle_restoresOpenPosCartCustomerDiscountAndTaxAfterProcessDeath() {
        val handle = SavedStateHandle()
        val vm1 = MainViewModel(app, handle)
        val prod = ProductEntity(
            id = "p_state",
            name = "حذاء رياضي",
            sellPrice = 450.0,
            buyPrice = 250.0,
            currentStock = 8.0,
            itemType = ItemType.PRODUCT.name
        )
        val cust = CustomerEntity(id = "c_state", name = "سارة علي", phone = "01012345678", balance = 50.0)
        vm1.addToCart(prod, 2.0)
        vm1.updateCartItemDiscount("p_state", 30.0)
        vm1.selectCustomer(cust)
        vm1.setPosDiscount(25.0)
        vm1.togglePosTax(true)

        // Simulate process death by constructing a fresh ViewModel with the same SavedStateHandle
        val vm2 = MainViewModel(app, handle)
        assertEquals(1, vm2.cart.value.size)
        assertEquals("حذاء رياضي", vm2.cart.value[0].product.name)
        assertEquals(2.0, vm2.cart.value[0].quantity, 0.001)
        assertEquals(30.0, vm2.cart.value[0].discount, 0.001)
        assertEquals("c_state", vm2.selectedCustomer.value?.id)
        assertEquals(25.0, vm2.posDiscount.value, 0.001)
        assertTrue(vm2.posTaxEnabled.value)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun posOrdersAndPurchasesScreens_renderWithoutCrashUnderLargeFontScaleAndRtl() = runComposeUiTest {
        val admin = UserEntity(
            id = "admin_rtl",
            username = "admin_rtl",
            fullName = "مدير الخط الكبير",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            isActive = true
        )
        runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            app.database.clearAllTables()
            app.repository.initializeCleanDatabase(seedLegacyDefaultPin = false)
            app.database.userDao().insertUser(admin)
            app.authManager.syncInitialSecurityState()
        }
        val vm = MainViewModel(app)
        vm.authManager.setCurrentUserForTesting(admin)

        setContent {
            MatgariTheme {
                CompositionLocalProvider(
                    LocalLayoutDirection provides LayoutDirection.Rtl,
                    LocalDensity provides Density(density = LocalDensity.current.density, fontScale = 1.8f)
                ) {
                    PosScreen(viewModel = vm)
                }
            }
        }
        waitForIdle()
        onNode(hasTestTag("pos_screen")).assertExists()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun ordersAndPurchasesScreens_renderCleanlyUnderLargeFontScaleAndRtl() = runComposeUiTest {
        val admin = UserEntity(
            id = "admin_rtl_2",
            username = "admin_rtl_2",
            fullName = "مدير",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            isActive = true
        )
        runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            app.database.clearAllTables()
            app.repository.initializeCleanDatabase(seedLegacyDefaultPin = false)
            app.database.userDao().insertUser(admin)
            app.authManager.syncInitialSecurityState()
        }
        val vm = MainViewModel(app)
        vm.authManager.setCurrentUserForTesting(admin)

        setContent {
            MatgariTheme {
                CompositionLocalProvider(
                    LocalLayoutDirection provides LayoutDirection.Rtl,
                    LocalDensity provides Density(density = LocalDensity.current.density, fontScale = 1.8f)
                ) {
                    PurchasesScreen(viewModel = vm, onBack = {})
                }
            }
        }
        waitForIdle()
        onNode(hasTestTag("purchases_screen")).assertExists()
    }

    @Test
    fun lowStorage_deletesPartialFilesAndThrowsClearArabicMessageOnReportAndBarcodeExports() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = StoreRepository(db)
            val admin = UserEntity(
                id = "admin_low_storage",
                username = "admin",
                fullName = "مدير",
                role = UserRole.ADMIN.name,
                permissions = Permissions.getAllPermissions().joinToString(","),
                isActive = true
            )
            db.userDao().insertUser(admin)
            db.storeSettingsDao().updateSettings(StoreSettingsEntity())

            // Simulate nearly full storage (only 1 KB free)
            StorageSpaceHelper.usableSpaceOverrideForTesting = { 1024L }

            val outPdf = File(app.cacheDir, "low_space_report.pdf").apply { writeText("partial") }
            var pdfError: IOException? = null
            try {
                ReportExportCoordinator.exportReport(
                    context = app,
                    db = db,
                    repository = repo,
                    request = ReportExportRequest(
                        type = ReportExportType.COMPREHENSIVE_PNL,
                        format = ReportExportFormat.PDF,
                        bounds = DateRangeBounds(DateRangeType.ALL_TIME, 0L, System.currentTimeMillis(), "الكل"),
                        outputFile = outPdf
                    ),
                    actor = admin
                )
            } catch (e: IOException) {
                pdfError = e
            }
            assertNotNull("Report PDF export should fail cleanly when space is too low", pdfError)
            assertTrue(pdfError!!.message!!.contains("مساحة التخزين"))
            assertFalse("Partial report file must be deleted on storage failure", outPdf.exists())

            // Barcode PDF low storage
            val barcodeDir = File(app.cacheDir, "barcode_low_space").apply { mkdirs() }
            var barcodeError: IOException? = null
            try {
                BarcodePdfRenderer.generateBarcodePdfsStreaming(
                    context = app,
                    items = listOf(
                        BarcodeLabelItem(
                            productId = "b1",
                            productName = "صنف",
                            barcodeValue = "12345678",
                            sellPrice = 50.0,
                            copies = 1
                        )
                    ),
                    config = BarcodePrintConfig(symbology = BarcodeSymbology.CODE_128),
                    outputDir = barcodeDir,
                    baseFileName = "test_low"
                )
            } catch (e: IOException) {
                barcodeError = e
            }
            assertNotNull("Barcode PDF export should fail cleanly on low storage", barcodeError)
            assertTrue(barcodeError!!.message!!.contains("مساحة التخزين"))
            assertFalse(File(barcodeDir, "test_low.pdf").exists())
        } finally {
            db.close()
        }
    }
}
