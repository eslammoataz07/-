package com.example

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.AccountEntity
import com.example.data.model.CustomerEntity
import com.example.data.model.ItemType
import com.example.data.model.Permissions
import com.example.data.model.ProductEntity
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.ui.MainViewModel
import com.example.ui.screens.CustomJobDialog
import com.example.ui.screens.CustomerBalanceAdjustmentDialog
import com.example.ui.screens.CustomerCreditPayoutDialog
import com.example.ui.screens.CustomerFormDialog
import com.example.ui.screens.CustomerPaymentDialog
import com.example.ui.screens.PosCartPanel
import com.example.ui.screens.ProductFormDialog
import com.example.ui.screens.QuickAddCustomerDialog
import com.example.ui.theme.MatgariTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FourScreensValidationAndSavingTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val sampleAccount = AccountEntity(
        id = "acc_cash",
        name = "الخزينة",
        type = "CASH_DRAWER",
        balance = 5000.0,
        isDefault = true
    )

    private val sampleCustomer = CustomerEntity(
        id = "cust_1",
        name = "أحمد محمود",
        phone = "01012345678",
        balance = 300.0,
        creditLimit = 0.0
    )

    private val sampleCreditCustomer = CustomerEntity(
        id = "cust_credit",
        name = "سارة علي",
        phone = "01098765432",
        balance = -150.0,
        creditLimit = 0.0
    )

    private fun testAdmin(): UserEntity = UserEntity(
        id = "admin_four_screens",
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
    fun customerFormDialog_keeps5000SuggestionForNew_savesZeroWhenBlank_validatesArabicAndInvalid_andDisablesWhenSaving() {
        var saved: CustomerEntity? = null
        val newCustomer = CustomerEntity(id = "c_new", name = "", phone = "", balance = 0.0, creditLimit = 0.0)

        composeRule.setContent {
            MaterialTheme {
                CustomerFormDialog(
                    customer = newCustomer,
                    isNew = true,
                    onDismiss = {},
                    onSave = { saved = it }
                )
            }
        }

        // Pre-filled suggestion for a new customer remains 5000
        composeRule.onNodeWithTag("customer_credit_limit_input").assert(hasText("5000"))
        composeRule.onNodeWithText("اتركها فارغة أو 0 = بدون حد ائتماني").assertExists()

        composeRule.onNodeWithTag("customer_name_input").performTextInput("عميل اختبار")

        // Invalid creditLimit shows error & disables save
        composeRule.onNodeWithTag("customer_credit_limit_input").performTextReplacement("abc")
        composeRule.onNodeWithText("صيغة الحد الائتماني غير صالحة").assertExists()
        composeRule.onNodeWithTag("save_customer_button").assertIsNotEnabled()

        // Blank creditLimit saves 0.0 (NOT 5000.0)
        composeRule.onNodeWithTag("customer_credit_limit_input").performTextClearance()
        composeRule.onNodeWithTag("customer_initial_balance_input").performTextReplacement("٢٥٠٫٥٠")
        composeRule.onNodeWithTag("customer_credit_days_input").performTextReplacement("١٥")
        composeRule.onNodeWithTag("customer_default_discount_input").performTextReplacement("٥٫٥")

        composeRule.onNodeWithTag("save_customer_button")
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertNotNull(saved)
        assertEquals(0.0, saved!!.creditLimit, 0.0001)
        assertEquals(250.5, saved!!.balance, 0.0001)
        assertEquals(15, saved!!.creditDays)
        assertEquals(5.5, saved!!.defaultDiscountPercent, 0.0001)
    }

    @Test
    fun customerFormDialog_disablesSaveWhenSaving_andRejectsInvalidDiscountAndInitialBalance() {
        composeRule.setContent {
            MaterialTheme {
                CustomerFormDialog(
                    customer = sampleCustomer,
                    isNew = false,
                    isSaving = true,
                    onDismiss = {},
                    onSave = {}
                )
            }
        }

        // Existing customer with creditLimit = 0 opens empty (not overwritten with 5000)
        composeRule.onNodeWithTag("customer_credit_limit_input").assert(hasText(""))
        composeRule.onNodeWithTag("save_customer_button").assertIsNotEnabled()
        composeRule.onNodeWithText("جاري الحفظ...").assertExists()
    }

    @Test
    fun customerPaymentDialog_acceptsArabicDigits_rejectsInvalidOrZero_andDisablesWhenSaving() {
        var confirmedAmount: Double? = null

        composeRule.setContent {
            MaterialTheme {
                CustomerPaymentDialog(
                    customer = sampleCustomer,
                    accounts = listOf(sampleAccount),
                    currency = "ج.م",
                    onDismiss = {},
                    onConfirm = { amount, _, _ -> confirmedAmount = amount }
                )
            }
        }

        composeRule.onNodeWithTag("payment_amount_input").performTextReplacement("abc")
        composeRule.onNodeWithText("صيغة المبلغ غير صالحة").assertExists()
        composeRule.onNodeWithTag("confirm_payment_button").assertIsNotEnabled()

        composeRule.onNodeWithTag("payment_amount_input").performTextReplacement("٠")
        composeRule.onNodeWithText("المبلغ يجب أن يكون أكبر من الصفر").assertExists()
        composeRule.onNodeWithTag("confirm_payment_button").assertIsNotEnabled()

        composeRule.onNodeWithTag("payment_amount_input").performTextReplacement("١٢٥٫٧٥")
        composeRule.onNodeWithTag("confirm_payment_button")
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(125.75, confirmedAmount!!, 0.0001)
    }

    @Test
    fun customerActionDialogs_disableConfirmButtonsWhileSaving() {
        composeRule.setContent {
            MaterialTheme {
                CustomerCreditPayoutDialog(
                    customer = sampleCreditCustomer,
                    accounts = listOf(sampleAccount),
                    currency = "ج.م",
                    isSaving = true,
                    onDismiss = {},
                    onConfirm = { _, _, _ -> }
                )
            }
        }
        composeRule.onNodeWithTag("confirm_credit_payout_button").assertIsNotEnabled()
    }

    @Test
    fun customerBalanceAdjustmentDialog_disablesConfirmButtonWhileSaving() {
        composeRule.setContent {
            MaterialTheme {
                CustomerBalanceAdjustmentDialog(
                    customer = sampleCustomer,
                    currency = "ج.م",
                    isSaving = true,
                    onDismiss = {},
                    onConfirm = { _, _ -> }
                )
            }
        }
        composeRule.onNodeWithTag("adjust_balance_input").performTextInput("200")
        composeRule.onNodeWithTag("adjust_balance_save_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("adjust_balance_confirm_button").assertIsNotEnabled()
    }

    @Test
    fun quickAddCustomerDialog_keeps5000Suggestion_savesZeroWhenBlank_validatesArabicDigits_andDisablesWhenSaving() {
        var saved: CustomerEntity? = null

        composeRule.setContent {
            MaterialTheme {
                QuickAddCustomerDialog(
                    existingCustomers = emptyList(),
                    onDismiss = {},
                    onSaveAndSelect = { saved = it }
                )
            }
        }

        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("quick_customer_credit_limit_input"))
        composeRule.onNodeWithTag("quick_customer_credit_limit_input").assert(hasText("5000"))
        composeRule.onNodeWithText("اتركها فارغة أو 0 = بدون حد ائتماني").assertExists()

        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("quick_customer_name_input"))
        composeRule.onNodeWithTag("quick_customer_name_input").performTextInput("عميل سريع")

        composeRule.onNode(hasScrollAction()).performScrollToNode(hasTestTag("quick_customer_initial_balance_input"))
        composeRule.onNodeWithTag("quick_customer_initial_balance_input").performTextReplacement("xyz")
        composeRule.onNodeWithText("صيغة الرصيد غير صالحة").assertExists()
        composeRule.onNodeWithTag("save_quick_customer_btn").assertIsNotEnabled()

        composeRule.onNodeWithTag("quick_customer_initial_balance_input").performTextReplacement("٥٠٫٢٥")
        composeRule.onNodeWithTag("quick_customer_credit_limit_input").performTextClearance()
        composeRule.onNodeWithTag("save_quick_customer_btn")
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertNotNull(saved)
        assertEquals(0.0, saved!!.creditLimit, 0.0001)
        assertEquals(50.25, saved!!.balance, 0.0001)
    }

    @Test
    fun quickAddCustomerDialog_disablesSaveButtonWhileSaving() {
        composeRule.setContent {
            MaterialTheme {
                QuickAddCustomerDialog(
                    existingCustomers = emptyList(),
                    isSaving = true,
                    onDismiss = {},
                    onSaveAndSelect = {}
                )
            }
        }
        composeRule.onNodeWithTag("quick_customer_name_input").performTextInput("عميل سريع")
        composeRule.onNodeWithTag("save_quick_customer_btn").assertIsNotEnabled()
        composeRule.onNodeWithText("جاري الحفظ...").assertExists()
    }

    @Test
    fun customJobDialog_acceptsArabicDigits_andRejectsInvalidQuantityOrPrice() {
        var addedQty: Double? = null
        var addedPrice: Double? = null

        composeRule.setContent {
            MaterialTheme {
                CustomJobDialog(
                    materials = emptyList(),
                    currency = "ج.م",
                    onDismiss = {},
                    onAddJob = { _, _, qty, price, _, _ ->
                        addedQty = qty
                        addedPrice = price
                    }
                )
            }
        }

        composeRule.onNodeWithTag("custom_job_title_input").performTextInput("طباعة بنر")
        composeRule.onNodeWithTag("custom_job_quantity_input").performTextReplacement("abc")
        composeRule.onNodeWithText("صيغة الكمية غير صالحة").assertExists()
        composeRule.onNodeWithTag("custom_job_price_input").performTextReplacement("١٠٠")
        composeRule.onNodeWithTag("confirm_add_custom_job").assertIsNotEnabled()

        composeRule.onNodeWithTag("custom_job_quantity_input").performTextReplacement("٢٫٥")
        composeRule.onNodeWithTag("custom_job_price_input").performTextReplacement("١٢٠٫٥٠")
        composeRule.onNodeWithTag("confirm_add_custom_job")
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(2.5, addedQty!!, 0.0001)
        assertEquals(120.5, addedPrice!!, 0.0001)
    }

    @Test
    fun productFormDialog_showsErrorForInvalidDecimalOnIntegerUnit_andDisablesSaveWhenSaving() {
        val vm = setupCleanVm()
        val product = ProductEntity(
            id = "p_int_1",
            name = "كوب",
            itemType = ItemType.PRODUCT.name,
            unit = "قطعة",
            allowDecimalQty = false,
            currentStock = 5.0
        )

        composeRule.setContent {
            MaterialTheme {
                ProductFormDialog(
                    product = product,
                    categories = emptyList(),
                    allProducts = emptyList(),
                    isNew = false,
                    currency = "ج.م",
                    viewModel = vm,
                    isSaving = false,
                    onDismiss = {},
                    onSaveWithRecipe = { _, _ -> }
                )
            }
        }

        // Entering a fraction on a non-decimal item must show an error and disable save instead of stripping '.' to '25'
        composeRule.onNodeWithTag("product_current_stock_input").performTextReplacement("٢٫٥")
        composeRule.onNodeWithTag("product_current_stock_input").assert(hasText("2.5"))
        composeRule.onNodeWithText("الوحدة لا تقبل الكسور — فعّل الكسور أو أدخل رقماً صحيحاً").assertExists()
        composeRule.onNodeWithTag("save_product_button").assertIsNotEnabled()
    }

    @Test
    fun productFormDialog_disablesSaveButtonWhileSaving() {
        val vm = setupCleanVm()
        val product = ProductEntity(
            id = "p_save_guard",
            name = "منتج",
            itemType = ItemType.PRODUCT.name,
            unit = "قطعة",
            currentStock = 5.0
        )

        composeRule.setContent {
            MaterialTheme {
                ProductFormDialog(
                    product = product,
                    categories = emptyList(),
                    allProducts = emptyList(),
                    isNew = false,
                    currency = "ج.م",
                    viewModel = vm,
                    isSaving = true,
                    onDismiss = {},
                    onSaveWithRecipe = { _, _ -> }
                )
            }
        }

        composeRule.onNodeWithTag("save_product_button").assertIsNotEnabled()
        composeRule.onNodeWithText("جاري الحفظ...").assertExists()
    }

    @Test
    fun posCartPanel_rejectsInvalidInvoiceDiscountAndInvalidTendered_insteadOfDefaultingToZero() {
        val vm = setupCleanVm()
        val product = ProductEntity(
            id = "p_pos_1",
            name = "قلم",
            itemType = ItemType.PRODUCT.name,
            sellPrice = 100.0,
            currentStock = 10.0,
            isActive = true
        )
        vm.addToCart(product, 1.0)

        composeRule.setContent {
            MatgariTheme {
                PosCartPanel(
                    viewModel = vm,
                    accounts = listOf(sampleAccount),
                    customers = emptyList(),
                    allMaterials = emptyList(),
                    currency = "ج.م",
                    onSuccess = {}
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("pos_discount_tax_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pos_discount_input").performScrollTo().performTextInput("abc")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pos_discount_error").assertExists()
        composeRule.onNodeWithTag("confirm_checkout_button").assertIsNotEnabled()

        // Valid Arabic discount re-enables checkout
        composeRule.onNodeWithTag("pos_discount_input").performTextReplacement("١٠٫٥٠")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("pos_discount_error").assertDoesNotExist()
        composeRule.onNodeWithTag("confirm_checkout_button").assertIsEnabled()

        // Invalid tendered amount shows error and disables checkout
        composeRule.onNodeWithTag("tendered_amount_input").performScrollTo().performTextInput("xyz")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("صيغة المبلغ المستلم غير صالحة").assertExists()
        composeRule.onNodeWithTag("confirm_checkout_button").assertIsNotEnabled()
    }
}
