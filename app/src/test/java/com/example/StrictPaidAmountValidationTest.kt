package com.example

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.AccountEntity
import com.example.data.model.CustomerEntity
import com.example.data.model.ItemType
import com.example.data.model.Permissions
import com.example.data.model.ProductEntity
import com.example.data.model.SupplierEntity
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.ui.MainViewModel
import com.example.ui.PurchaseCartItem
import com.example.ui.screens.NewPurchaseForm
import com.example.ui.screens.PosCartPanel
import com.example.ui.theme.MatgariTheme
import com.example.util.UnitPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StrictPaidAmountValidationTest {

    private fun testAdmin(): UserEntity = UserEntity(
        id = "admin_strict_pay",
        username = "admin",
        fullName = "مدير الاختبار",
        role = UserRole.ADMIN.name,
        permissions = Permissions.getAllPermissions().joinToString(","),
        isActive = true
    )

    private fun setupCleanVm(): MainViewModel {
        val app = ApplicationProvider.getApplicationContext<MatgariApp>()
        val admin = testAdmin()
        runBlocking(Dispatchers.IO) {
            app.database.clearAllTables()
            app.repository.initializeCleanDatabase(seedLegacyDefaultPin = false)
            app.database.userDao().insertUser(admin)
            app.authManager.syncInitialSecurityState()
        }
        return MainViewModel(app).also {
            it.authManager.setCurrentUserForTesting(admin)
        }
    }

    @Test
    fun parseStrictPaymentAmountOrNull_acceptsArabicAndUnambiguous_rejectsBlankAndAmbiguousThousands() {
        assertEquals(125.5, UnitPolicy.parseStrictPaymentAmountOrNull("١٢٥٫٥٠")!!, 0.0001)
        assertEquals(750.25, UnitPolicy.parseStrictPaymentAmountOrNull(" ۷۵۰،٢٥ ")!!, 0.0001)
        assertEquals(12.5, UnitPolicy.parseStrictPaymentAmountOrNull("12,5")!!, 0.0001)
        assertEquals(1000.0, UnitPolicy.parseStrictPaymentAmountOrNull("1000")!!, 0.0001)
        assertEquals(1000.0, UnitPolicy.parseStrictPaymentAmountOrNull("١٠٠٠")!!, 0.0001)
        assertEquals(0.0, UnitPolicy.parseStrictPaymentAmountOrNull("٠")!!, 0.0001)
        assertEquals(0.5, UnitPolicy.parseStrictPaymentAmountOrNull(".٥")!!, 0.0001)

        listOf(
            "",
            "   ",
            "1,000",
            "١,٠٠٠",
            "١،٠٠٠",
            "١٬٠٠٠",
            "12,345",
            "1,000,000",
            "1,250.50",
            "1.250,50",
            "1 000",
            "12..5",
            "-5",
            "abc",
            "NaN",
            "Infinity"
        ).forEach { bad ->
            assertNull("Expected null for '$bad'", UnitPolicy.parseStrictPaymentAmountOrNull(bad))
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun posCartPanel_rejectsBlankAndAmbiguousPaid_acceptsArabicDigits_andFullPayButtonWorks() = runComposeUiTest {
        val vm = setupCleanVm()
        val prod = ProductEntity(
            id = "p_pos_pay",
            name = "عطر فاخر",
            itemType = ItemType.PRODUCT.name,
            buyPrice = 800.0,
            sellPrice = 1200.0,
            currentStock = 5.0,
            isActive = true
        )
        val acc = AccountEntity(id = "acc_cash", name = "الخزينة", balance = 5000.0, isDefault = true)
        val cust = CustomerEntity(id = "cust_1", name = "عميل مسجل", balance = 0.0)
        vm.addToCart(prod, 1.0)
        vm.selectCustomer(cust)

        setContent {
            MatgariTheme {
                PosCartPanel(
                    viewModel = vm,
                    accounts = listOf(acc),
                    customers = listOf(cust),
                    allMaterials = emptyList(),
                    currency = "ج.م",
                    onSuccess = {}
                )
            }
        }
        waitForIdle()

        val verticalScroll = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
        onNode(verticalScroll).performScrollToNode(hasTestTag("paid_amount_input"))
        waitForIdle()

        // Default equals grand total (1200.00) and checkout is enabled
        val initialNode = onNode(hasTestTag("paid_amount_input")).fetchSemanticsNode()
        assertEquals("1200.00", initialNode.config[SemanticsProperties.EditableText].text)
        onNode(hasTestTag("confirm_checkout_button")).assertIsEnabled()

        // Blank paid amount -> error shown, checkout disabled (does NOT assume full total or zero)
        onNode(hasTestTag("paid_amount_input")).performTextClearance()
        waitForIdle()
        onNode(hasTestTag("pos_paid_amount_error")).assertExists()
        onNode(hasText("يرجى إدخال المبلغ المدفوع")).assertExists()
        onNode(hasTestTag("confirm_checkout_button")).assertIsNotEnabled()

        // Ambiguous format "1,000" -> rejected, checkout disabled (NOT parsed as 1.0)
        onNode(hasTestTag("paid_amount_input")).performTextInput("1,000")
        waitForIdle()
        onNode(hasTestTag("pos_paid_amount_error")).assertExists()
        onNode(hasText("صيغة المبلغ المدفوع غير صالحة (بدون فواصل آلاف مثل 1,000)")).assertExists()
        onNode(hasTestTag("confirm_checkout_button")).assertIsNotEnabled()

        // Arabic digits accepted -> checkout enabled
        onNode(hasTestTag("paid_amount_input")).performTextClearance()
        onNode(hasTestTag("paid_amount_input")).performTextInput("١٢٠٠")
        waitForIdle()
        assertTrue(onAllNodes(hasTestTag("pos_paid_amount_error")).fetchSemanticsNodes().isEmpty())
        onNode(hasTestTag("confirm_checkout_button")).assertIsEnabled()

        // Ambiguous again, then click Full Pay button -> restores 1200.00 and re-enables checkout
        onNode(hasTestTag("paid_amount_input")).performTextClearance()
        onNode(hasTestTag("paid_amount_input")).performTextInput("١٬٢٠٠")
        waitForIdle()
        onNode(hasTestTag("confirm_checkout_button")).assertIsNotEnabled()

        onNode(verticalScroll).performScrollToNode(hasTestTag("pos_full_pay_button"))
        onNode(hasTestTag("pos_full_pay_button")).performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        val restoredText = onNode(hasTestTag("paid_amount_input"))
            .fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        assertEquals("1200.00", restoredText)
        assertTrue(onAllNodes(hasTestTag("pos_paid_amount_error")).fetchSemanticsNodes().isEmpty())
        onNode(hasTestTag("confirm_checkout_button")).assertIsEnabled()
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun purchasesForm_rejectsBlankAndAmbiguousPaid_acceptsArabicDigits_andFullPayButtonWorks() = runComposeUiTest {
        val vm = setupCleanVm()
        val prod = ProductEntity(
            id = "p_pur_pay",
            name = "سماعة بلوتوث",
            itemType = ItemType.PRODUCT.name,
            buyPrice = 600.0,
            sellPrice = 900.0,
            currentStock = 2.0,
            isActive = true
        )
        val supp = SupplierEntity(id = "sup_pay", name = "مورد الصوتيات")
        val acc = AccountEntity(id = "acc_cash", name = "الخزينة", balance = 5000.0, isDefault = true)

        setContent {
            MatgariTheme {
                NewPurchaseForm(
                    viewModel = vm,
                    products = listOf(prod),
                    suppliers = listOf(supp),
                    accounts = listOf(acc),
                    purchaseCart = listOf(PurchaseCartItem(prod, quantity = 2.0, unitBuyPrice = 600.0)),
                    selectedSupplier = supp,
                    currency = "ج.م",
                    onOpenProductPicker = {},
                    onOpenSupplierPicker = {},
                    onOpenBarcodeScanner = {},
                    onSuccess = {}
                )
            }
        }
        waitForIdle()

        // Default equals subtotal (1200.00) and confirm button is enabled
        val initialText = onNode(hasTestTag("purchase_paid_amount_input"))
            .fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        assertEquals("1200.00", initialText)
        onNode(hasTestTag("confirm_purchase_button")).assertIsEnabled()

        // Blank -> disabled with error (must NOT assume 0.0)
        onNode(hasTestTag("purchase_paid_amount_input")).performTextClearance()
        waitForIdle()
        onNode(hasTestTag("purchase_validation_error")).assertExists()
        onNode(hasText("يرجى إدخال المبلغ المدفوع")).assertExists()
        onNode(hasTestTag("confirm_purchase_button")).assertIsNotEnabled()

        // Ambiguous "1,000" -> disabled with error (NOT parsed as 1.0)
        onNode(hasTestTag("purchase_paid_amount_input")).performTextInput("1,000")
        waitForIdle()
        onNode(hasTestTag("purchase_validation_error")).assertExists()
        onNode(hasText("صيغة المبلغ المدفوع غير صالحة (بدون فواصل آلاف مثل 1,000)")).assertExists()
        onNode(hasTestTag("confirm_purchase_button")).assertIsNotEnabled()

        // Arabic digits "١٠٠٠٫٥٠" -> accepted, remaining 199.50, enabled
        onNode(hasTestTag("purchase_paid_amount_input")).performTextClearance()
        onNode(hasTestTag("purchase_paid_amount_input")).performTextInput("١٠٠٠٫٥٠")
        waitForIdle()
        assertTrue(onAllNodes(hasTestTag("purchase_validation_error")).fetchSemanticsNodes().isEmpty())
        onNode(hasText("199.50")).assertExists()
        onNode(hasTestTag("confirm_purchase_button")).assertIsEnabled()

        // Full Pay button -> restores exact subtotal 1200.00
        onNode(hasTestTag("purchase_paid_amount_input")).performTextClearance()
        onNode(hasTestTag("purchase_paid_amount_input")).performTextInput("١،٢٠٠")
        waitForIdle()
        onNode(hasTestTag("confirm_purchase_button")).assertIsNotEnabled()

        onNode(hasTestTag("purchase_full_pay_button")).performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        val restoredText = onNode(hasTestTag("purchase_paid_amount_input"))
            .fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        assertEquals("1200.00", restoredText)
        assertTrue(onAllNodes(hasTestTag("purchase_validation_error")).fetchSemanticsNodes().isEmpty())
        onNode(hasTestTag("confirm_purchase_button")).assertIsEnabled()
    }
}
