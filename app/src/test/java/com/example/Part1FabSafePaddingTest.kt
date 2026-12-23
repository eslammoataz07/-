package com.example

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.CustomerEntity
import com.example.data.model.OrderEntity
import com.example.data.model.OrderStatus
import com.example.data.model.ProductEntity
import com.example.ui.MainViewModel
import com.example.ui.components.FabSafeAnimatedVisibility
import com.example.ui.components.fabSafeBottomPadding
import com.example.ui.components.rememberFabVisibility
import com.example.ui.screens.CustomersScreen
import com.example.ui.screens.OrdersScreen
import com.example.ui.screens.ProductsScreen
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h892dp-mdpi")
class Part1FabSafePaddingTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: MatgariApp
    private lateinit var vm: MainViewModel

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            app.database.clearAllTables()
        }
        vm = MainViewModel(app)
    }

    @Test
    fun productsScreen_lastItemClearsFabAndMoreMenuClickable_rtl() {
        val products = (1..25).map { idx ->
            ProductEntity(
                id = "prod_fab_%02d".format(idx),
                name = "صنف اختبار %02d".format(idx),
                sku = "SKU-%02d".format(idx),
                sellPrice = 10.0 * idx,
                buyPrice = 5.0 * idx,
                currentStock = 20.0,
                isActive = true
            )
        }
        runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            products.forEach { app.database.productDao().insertProduct(it) }
        }
        val lastId = products.last().id

        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme {
                    ProductsScreen(viewModel = vm)
                }
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodes(androidx.compose.ui.test.hasTestTag("products_lazy_column"))
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("products_lazy_column").performScrollToIndex(products.lastIndex)
        composeRule.mainClock.advanceTimeBy(600L)
        composeRule.waitForIdle()

        val lastCard = composeRule.onNodeWithTag("product_card_$lastId")
        val fab = composeRule.onNodeWithTag("add_product_fab")
        lastCard.assertIsDisplayed()
        fab.assertIsDisplayed()

        val lastBottom = lastCard.fetchSemanticsNode().boundsInRoot.bottom
        val fabTop = fab.fetchSemanticsNode().boundsInRoot.top
        assertTrue(
            "Products last item bottom ($lastBottom) must be <= FAB top ($fabTop)",
            lastBottom <= fabTop
        )

        composeRule.onNodeWithTag("product_more_menu_$lastId").performClick()
        composeRule.waitForIdle()
    }

    @Test
    fun customersScreen_lastItemClearsFabAndMoreMenuClickable_rtl() {
        val customers = (1..25).map { idx ->
            CustomerEntity(
                id = "cust_fab_%02d".format(idx),
                name = "عميل اختبار %02d".format(idx),
                phone = "0100000%04d".format(idx),
                isActive = true
            )
        }
        runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            customers.forEach { app.database.customerDao().insertCustomer(it) }
        }
        val lastId = customers.last().id

        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme {
                    CustomersScreen(viewModel = vm, onBack = {})
                }
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodes(androidx.compose.ui.test.hasTestTag("customers_lazy_column"))
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("customers_lazy_column").performScrollToIndex(customers.lastIndex)
        composeRule.mainClock.advanceTimeBy(600L)
        composeRule.waitForIdle()

        val lastCard = composeRule.onNodeWithTag("customer_card_$lastId")
        val fab = composeRule.onNodeWithTag("add_customer_fab")
        lastCard.assertIsDisplayed()
        fab.assertIsDisplayed()

        val lastBottom = lastCard.fetchSemanticsNode().boundsInRoot.bottom
        val fabTop = fab.fetchSemanticsNode().boundsInRoot.top
        assertTrue(
            "Customers last item bottom ($lastBottom) must be <= FAB top ($fabTop)",
            lastBottom <= fabTop
        )

        composeRule.onNodeWithTag("customer_more_menu_$lastId").performClick()
        composeRule.waitForIdle()
    }

    @Test
    fun ordersScreen_lastItemClearsFabAndCardClickable_rtl() {
        val now = System.currentTimeMillis()
        val orders = (1..25).map { idx ->
            OrderEntity(
                id = "ord_fab_%02d".format(idx),
                orderNumber = idx.toLong(),
                customerName = "عميل طلب %02d".format(idx),
                customerPhone = "0110000%04d".format(idx),
                itemsTotal = 100.0,
                finalAmount = 100.0,
                status = OrderStatus.NEW.name,
                createdAt = now - idx * 1000L
            )
        }
        runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            orders.forEach { app.database.orderDao().insertOrder(it) }
        }
        val lastId = orders.last().id

        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme {
                    OrdersScreen(viewModel = vm, onBack = {})
                }
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodes(androidx.compose.ui.test.hasTestTag("orders_lazy_column"))
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("orders_lazy_column").performScrollToIndex(orders.lastIndex)
        composeRule.mainClock.advanceTimeBy(600L)
        composeRule.waitForIdle()

        val lastCard = composeRule.onNodeWithTag("order_card_$lastId")
        val fab = composeRule.onNodeWithTag("add_order_fab")
        lastCard.assertIsDisplayed()
        fab.assertIsDisplayed()

        val lastBottom = lastCard.fetchSemanticsNode().boundsInRoot.bottom
        val fabTop = fab.fetchSemanticsNode().boundsInRoot.top
        assertTrue(
            "Orders last item bottom ($lastBottom) must be <= FAB top ($fabTop)",
            lastBottom <= fabTop
        )

        lastCard.performClick()
        composeRule.waitForIdle()
    }

    @Test
    fun fabSafePadding_scalesWithFontScaleAndExtendedFab() {
        var normal = 0.dp
        var extended = 0.dp
        var largeFont = 0.dp

        composeRule.setContent {
            normal = fabSafeBottomPadding(isExtendedFab = false)
            extended = fabSafeBottomPadding(isExtendedFab = true)
            CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 1.5f)) {
                largeFont = fabSafeBottomPadding(isExtendedFab = false)
            }
        }
        composeRule.waitForIdle()

        assertTrue("Extended FAB padding ($extended) > normal ($normal)", extended > normal)
        assertTrue("Large fontScale padding ($largeFont) > normal ($normal)", largeFont > normal)
    }

    @Test
    fun fabVisibility_hidesDuringScrollDownAndReturnsWhenSettled() {
        composeRule.setContent {
            val listState = rememberLazyListState()
            val visible = rememberFabVisibility(listState)
            val scope = rememberCoroutineScope()
            MaterialTheme {
                Scaffold(
                    floatingActionButton = {
                        FabSafeAnimatedVisibility(visible = visible) {
                            FloatingActionButton(
                                onClick = { scope.launch { listState.scrollToItem(0) } },
                                modifier = Modifier.testTag("test_scroll_fab")
                            ) {
                                Text("+")
                            }
                        }
                    }
                ) { padding ->
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(bottom = fabSafeBottomPadding()),
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding)
                            .testTag("test_scroll_list")
                    ) {
                        items(40) { idx ->
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(72.dp)
                            ) {
                                Text("Item $idx")
                            }
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("test_scroll_fab").assertIsDisplayed()

        // Dragging / swiping upward scrolls the list downward
        composeRule.onNodeWithTag("test_scroll_list").performTouchInput {
            down(center)
            moveBy(androidx.compose.ui.geometry.Offset(0f, -400f), delayMillis = 16L)
        }
        composeRule.mainClock.advanceTimeBy(400L)
        assertTrue(
            "FAB should hide while scrolling down",
            composeRule.onAllNodes(androidx.compose.ui.test.hasTestTag("test_scroll_fab"))
                .fetchSemanticsNodes().isEmpty()
        )

        // Lift finger and let settle delay elapse — FAB must return
        composeRule.onNodeWithTag("test_scroll_list").performTouchInput { up() }
        composeRule.mainClock.advanceTimeBy(600L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("test_scroll_fab").assertIsDisplayed()
    }
}
