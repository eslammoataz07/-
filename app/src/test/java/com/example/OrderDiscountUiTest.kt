package com.example

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.data.model.OrderEntity
import com.example.data.model.OrderItemEntity
import com.example.data.model.ProductEntity
import com.example.ui.screens.AddCustomJobDialog
import com.example.ui.screens.CreateOrderDialog
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OrderDiscountUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val sampleProduct = ProductEntity(
        id = "p_ui_1",
        name = "تيشيرت قطن",
        sellPrice = 99.99,
        buyPrice = 50.0,
        currentStock = 20.0,
        isActive = true
    )

    private fun scrollCreateOrderTo(tag: String) {
        composeRule.onNodeWithTag("create_order_form_list")
            .performScrollToNode(hasTestTag(tag))
    }

    private fun scrollCustomJobTo(tag: String) {
        composeRule.onNodeWithTag("custom_job_form_list")
            .performScrollToNode(hasTestTag(tag))
    }

    @Test
    fun createOrderDialog_percentOrderDiscountWithArabicDigits_excludesShippingAndSavesExactOrder() {
        var savedOrder: OrderEntity? = null
        var savedItems: List<OrderItemEntity>? = null

        composeRule.setContent {
            MaterialTheme {
                CreateOrderDialog(
                    products = listOf(sampleProduct),
                    customers = emptyList(),
                    currency = "ج.م",
                    canApplyDiscount = true,
                    onDismiss = {},
                    onAddNewCustomer = {},
                    onConfirm = { ord, items ->
                        savedOrder = ord
                        savedItems = items
                    }
                )
            }
        }

        // Fill customer name
        scrollCreateOrderTo("order_customer_name")
        composeRule.onNodeWithTag("order_customer_name").performTextInput("محمد علي")

        // Add product via picker
        scrollCreateOrderTo("add_product_to_order_btn")
        composeRule.onNodeWithTag("add_product_to_order_btn").performClick()
        composeRule.onNodeWithText("تيشيرت قطن").performClick()

        // Switch order discount to % mode and enter Arabic digits "١٥" (15% of 99.99 = 15.00)
        scrollCreateOrderTo("order_discount_input")
        composeRule.onNodeWithTag("order_discount_mode_percent").performClick()
        composeRule.onNodeWithTag("order_discount_input").performTextReplacement("١٥")

        // Enter shipping cost "50" (must NOT be discounted)
        scrollCreateOrderTo("order_shipping_cost")
        composeRule.onNodeWithTag("order_shipping_cost").performTextReplacement("50")

        // Verify summary displays order discount and exact final total (99.99 - 15.00 + 50.00 = 134.99)
        composeRule.onNodeWithTag("order_summary_order_discount").assertExists()
        composeRule.onNodeWithTag("order_grand_total_text").assertTextContains("134.99", substring = true)

        // Save button enabled and passes exact values
        composeRule.onNodeWithTag("save_order_button").assertIsEnabled().performClick()
        composeRule.waitForIdle()

        assertNotNull("Order should be saved", savedOrder)
        assertEquals(99.99, savedOrder!!.itemsTotal, 0.0001)
        assertEquals(15.00, savedOrder!!.discount, 0.0001)
        assertEquals(50.00, savedOrder!!.shippingCost, 0.0001)
        assertEquals(134.99, savedOrder!!.finalAmount, 0.0001)
        assertEquals(1, savedItems!!.size)
    }

    @Test
    fun createOrderDialog_itemDiscountDialog_appliesPercentDiscountToProductLine() {
        var savedOrder: OrderEntity? = null
        var savedItems: List<OrderItemEntity>? = null

        composeRule.setContent {
            MaterialTheme {
                CreateOrderDialog(
                    products = listOf(sampleProduct.copy(sellPrice = 200.0)),
                    customers = emptyList(),
                    currency = "ج.م",
                    canApplyDiscount = true,
                    onDismiss = {},
                    onAddNewCustomer = {},
                    onConfirm = { ord, items ->
                        savedOrder = ord
                        savedItems = items
                    }
                )
            }
        }

        scrollCreateOrderTo("order_customer_name")
        composeRule.onNodeWithTag("order_customer_name").performTextInput("أحمد")

        scrollCreateOrderTo("add_product_to_order_btn")
        composeRule.onNodeWithTag("add_product_to_order_btn").performClick()
        composeRule.onNodeWithText("تيشيرت قطن").performClick()

        // Scroll to the item discount button and open OrderItemDiscountDialog
        composeRule.onNodeWithTag("create_order_form_list")
            .performScrollToNode(hasText("خصم البند"))
        composeRule.onNodeWithText("خصم البند").performClick()

        // Apply 10% item discount (20.0 off 200.0 -> subtotal 180.0)
        composeRule.onNodeWithTag("order_item_discount_mode_percent").performClick()
        composeRule.onNodeWithTag("order_item_discount_input").performTextReplacement("١٠")
        composeRule.onNodeWithTag("order_item_discount_apply_btn").assertIsEnabled().performClick()

        // Summary must reflect item discount (-20) and grand total 180.00
        composeRule.onNodeWithTag("order_summary_items_discount").assertExists()
        composeRule.onNodeWithTag("order_grand_total_text").assertTextContains("180.00", substring = true)

        composeRule.onNodeWithTag("save_order_button").assertIsEnabled().performClick()
        composeRule.waitForIdle()

        assertNotNull(savedOrder)
        assertEquals(180.0, savedOrder!!.itemsTotal, 0.0001)
        assertEquals(0.0, savedOrder!!.discount, 0.0001)
        assertEquals(180.0, savedOrder!!.finalAmount, 0.0001)
        assertEquals(20.0, savedItems!!.first().discount, 0.0001)
        assertEquals(180.0, savedItems!!.first().subtotal, 0.0001)
    }

    @Test
    fun createOrderDialog_invalidDiscountOrNegativeShipping_disablesSaveButtonAndShowsError() {
        composeRule.setContent {
            MaterialTheme {
                CreateOrderDialog(
                    products = listOf(sampleProduct),
                    customers = emptyList(),
                    currency = "ج.م",
                    canApplyDiscount = true,
                    onDismiss = {},
                    onAddNewCustomer = {},
                    onConfirm = { _, _ -> }
                )
            }
        }

        scrollCreateOrderTo("order_customer_name")
        composeRule.onNodeWithTag("order_customer_name").performTextInput("عميل اختبار")

        scrollCreateOrderTo("add_product_to_order_btn")
        composeRule.onNodeWithTag("add_product_to_order_btn").performClick()
        composeRule.onNodeWithText("تيشيرت قطن").performClick()

        // Over-limit fixed amount discount (150 > 99.99)
        scrollCreateOrderTo("order_discount_input")
        composeRule.onNodeWithTag("order_discount_input").performTextReplacement("150")
        composeRule.onNodeWithTag("order_validation_error").assertExists()
        composeRule.onNodeWithTag("save_order_button").assertIsNotEnabled()

        // Over-limit percentage (120%)
        composeRule.onNodeWithTag("order_discount_mode_percent").performClick()
        composeRule.onNodeWithTag("order_discount_input").performTextReplacement("120")
        composeRule.onNodeWithTag("order_validation_error").assertExists()
        composeRule.onNodeWithTag("save_order_button").assertIsNotEnabled()

        // Fix discount to valid 10%, then enter negative shipping (-5)
        composeRule.onNodeWithTag("order_discount_input").performTextReplacement("10")
        composeRule.onNodeWithTag("save_order_button").assertIsEnabled()

        scrollCreateOrderTo("order_shipping_cost")
        composeRule.onNodeWithTag("order_shipping_cost").performTextReplacement("-5")
        composeRule.onNodeWithTag("order_validation_error").assertExists()
        composeRule.onNodeWithTag("save_order_button").assertIsNotEnabled()
    }

    @Test
    fun createOrderDialog_hidesDiscountControls_whenUserLacksPosDiscountPermission() {
        var savedOrder: OrderEntity? = null

        composeRule.setContent {
            MaterialTheme {
                CreateOrderDialog(
                    products = listOf(sampleProduct),
                    customers = emptyList(),
                    currency = "ج.م",
                    canApplyDiscount = false,
                    onDismiss = {},
                    onAddNewCustomer = {},
                    onConfirm = { ord, _ -> savedOrder = ord }
                )
            }
        }

        scrollCreateOrderTo("order_customer_name")
        composeRule.onNodeWithTag("order_customer_name").performTextInput("عميل عادي")

        scrollCreateOrderTo("add_product_to_order_btn")
        composeRule.onNodeWithTag("add_product_to_order_btn").performClick()
        composeRule.onNodeWithText("تيشيرت قطن").performClick()

        // Scroll to shipping cost to ensure entire list traversed; discount controls must NOT exist
        scrollCreateOrderTo("order_shipping_cost")
        composeRule.onNodeWithTag("order_discount_input").assertDoesNotExist()
        composeRule.onNodeWithText("خصم البند").assertDoesNotExist()

        // Save still works with 0 discount
        composeRule.onNodeWithTag("save_order_button").assertIsEnabled().performClick()
        composeRule.waitForIdle()

        assertNotNull(savedOrder)
        assertEquals(0.0, savedOrder!!.discount, 0.0001)
        assertEquals(99.99, savedOrder!!.finalAmount, 0.0001)
    }

    @Test
    fun addCustomJobDialog_supportsPercentDiscountWithArabicDigits_andValidatesBounds() {
        var addedItem: OrderItemEntity? = null

        composeRule.setContent {
            MaterialTheme {
                AddCustomJobDialog(
                    currency = "ج.م",
                    canApplyDiscount = true,
                    onDismiss = {},
                    onConfirm = { addedItem = it }
                )
            }
        }

        scrollCustomJobTo("custom_job_name_input")
        composeRule.onNodeWithTag("custom_job_name_input").performTextInput("طباعة تيشيرت")
        scrollCustomJobTo("custom_job_qty_input")
        composeRule.onNodeWithTag("custom_job_qty_input").performTextReplacement("2")
        composeRule.onNodeWithTag("custom_job_price_input").performTextReplacement("100")

        // Switch to % mode and enter invalid 150% -> disabled
        scrollCustomJobTo("custom_job_discount_input")
        composeRule.onNodeWithTag("custom_job_discount_mode_percent").performClick()
        composeRule.onNodeWithTag("custom_job_discount_input").performTextReplacement("150")
        composeRule.onNodeWithTag("custom_job_discount_error").assertExists()
        composeRule.onNodeWithTag("confirm_custom_job_btn").assertIsNotEnabled()

        // Valid Arabic digits "١٠" (10% of 200 = 20, subtotal = 180)
        composeRule.onNodeWithTag("custom_job_discount_input").performTextReplacement("١٠")
        composeRule.onNodeWithTag("confirm_custom_job_btn").assertIsEnabled().performClick()
        composeRule.waitForIdle()

        assertNotNull(addedItem)
        assertEquals(20.0, addedItem!!.discount, 0.0001)
        assertEquals(180.0, addedItem!!.subtotal, 0.0001)
    }
}
