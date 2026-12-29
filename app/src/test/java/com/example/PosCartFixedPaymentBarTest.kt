package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.AccountEntity
import com.example.data.model.AccountType
import com.example.data.model.CustomerEntity
import com.example.data.model.ItemType
import com.example.data.model.Permissions
import com.example.data.model.ProductEntity
import com.example.data.model.StoreSettingsEntity
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.ui.MainViewModel
import com.example.ui.screens.PosCartPanel
import com.example.ui.theme.MatgariTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PosCartFixedPaymentBarTest {

    private lateinit var app: MatgariApp

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        runBlocking {
            withContext(Dispatchers.IO) {
                app.database.clearAllTables()
            }
            val admin = UserEntity(
                id = "u_admin_pos_fixed",
                username = "admin",
                fullName = "المدير",
                role = UserRole.ADMIN.name,
                pinCode = "",
                permissions = Permissions.getAllPermissions().joinToString(",")
            )
            app.database.userDao().insertUser(admin)
            app.authManager.setCurrentUserForTesting(admin)
            app.database.storeSettingsDao().upsertSettings(
                StoreSettingsEntity(id = 1, storeName = "متجر الاختبار", currencySymbol = "ج.م")
            )
        }
    }

    @After
    fun tearDown() {
        runBlocking {
            withContext(Dispatchers.IO) {
                app.database.clearAllTables()
            }
        }
    }

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test
    fun paymentMethodsRow_isPinnedAboveCheckoutButton_andUpdatesLabelAndCreditAmount() = runComposeUiTest {
        val acc = AccountEntity(
            id = "acc_cash",
            name = "الخزينة",
            type = AccountType.CASH_DRAWER.name,
            balance = 500.0,
            isDefault = true
        )
        val customer = CustomerEntity(
            id = "c_credit_pos",
            name = "خالد",
            phone = "01022223333",
            balance = 0.0
        )
        val vm = MainViewModel(app)
        repeat(8) { i ->
            vm.addToCart(
                ProductEntity(
                    id = "p_pos_many_$i",
                    name = "منتج رقم $i",
                    itemType = ItemType.PRODUCT.name,
                    sellPrice = 50.0,
                    currentStock = 20.0,
                    isActive = true
                ),
                1.0
            )
        }
        vm.selectCustomer(customer)

        setContent {
            MatgariTheme {
                PosCartPanel(
                    viewModel = vm,
                    accounts = listOf(acc),
                    customers = listOf(customer),
                    allMaterials = emptyList(),
                    currency = "ج.م",
                    onSuccess = {}
                )
            }
        }
        waitForIdle()

        // 1) Payment methods row is immediately visible WITHOUT scrolling the long cart list,
        // and positioned above the checkout button.
        val paymentRowBounds = onNodeWithTag("pos_payment_methods_row")
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot
        val checkoutBtnBounds = onNodeWithTag("confirm_checkout_button")
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot
        assertTrue(
            "Payment methods row should be positioned directly above checkout button",
            paymentRowBounds.bottom <= checkoutBtnBounds.top + 8f
        )

        // 2) Default checkout button shows active payment method: "إتمام البيع - نقدي"
        onNodeWithTag("confirm_checkout_button").assertTextContains("إتمام البيع - نقدي")

        // 3) Switching to deferred ("آجل (مديونية)") updates button label and displays remaining credit amount
        onNodeWithText("آجل (مديونية)").performClick()
        waitForIdle()
        onNodeWithTag("confirm_checkout_button").assertTextContains("إتمام البيع - آجل")
        onNodeWithTag("pos_sticky_remaining_credit_text")
            .assertIsDisplayed()
            .assertTextContains("400.00", substring = true)

        // 4) Switching to split payment updates button label accordingly
        onNodeWithTag("pos_split_payment_toggle").performClick()
        waitForIdle()
        onNodeWithTag("confirm_checkout_button").assertTextContains("إتمام البيع - ${com.example.util.SplitPaymentCalculator.MIXED_PAYMENT_LABEL}")
    }
}
