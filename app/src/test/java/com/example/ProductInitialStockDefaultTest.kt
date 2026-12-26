package com.example

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.ItemType
import com.example.data.model.ProductEntity
import com.example.ui.MainViewModel
import com.example.ui.screens.ProductFormDialog
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ProductInitialStockDefaultTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun newViewModel(): MainViewModel {
        val app = ApplicationProvider.getApplicationContext<MatgariApp>()
        return MainViewModel(app)
    }

    @Test
    fun newProduct_initialStockFieldIsEmpty_andSavesAsZero() {
        val vm = newViewModel()
        var savedProduct: ProductEntity? = null
        val newProduct = ProductEntity(
            id = "p_new_1",
            name = "",
            itemType = ItemType.PRODUCT.name,
            unit = "قطعة",
            currentStock = 0.0
        )

        composeRule.setContent {
            MaterialTheme {
                ProductFormDialog(
                    product = newProduct,
                    categories = emptyList(),
                    allProducts = emptyList(),
                    isNew = true,
                    currency = "ج.م",
                    viewModel = vm,
                    onDismiss = {},
                    onSaveWithRecipe = { prod, _ -> savedProduct = prod }
                )
            }
        }

        // Initial stock for a new product must be empty (NOT "10")
        composeRule.onNodeWithTag("product_current_stock_input").assert(hasText(""))

        composeRule.onNodeWithTag("product_name_input").performTextInput("منتج جديد")
        composeRule.onNodeWithTag("save_product_button")
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertNotNull(savedProduct)
        assertEquals(0.0, savedProduct!!.currentStock, 0.0001)
    }

    @Test
    fun newMaterial_initialStockFieldIsEmpty_andSavesAsZero() {
        val vm = newViewModel()
        var savedProduct: ProductEntity? = null
        val newMaterial = ProductEntity(
            id = "m_new_1",
            name = "",
            itemType = ItemType.MATERIAL.name,
            unit = "ورقة",
            currentStock = 0.0
        )

        composeRule.setContent {
            MaterialTheme {
                ProductFormDialog(
                    product = newMaterial,
                    categories = emptyList(),
                    allProducts = emptyList(),
                    isNew = true,
                    currency = "ج.م",
                    viewModel = vm,
                    onDismiss = {},
                    onSaveWithRecipe = { prod, _ -> savedProduct = prod }
                )
            }
        }

        val verticalList = hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
        composeRule.onNode(verticalList)
            .performScrollToNode(hasTestTag("product_current_stock_input"))
        composeRule.onNodeWithTag("product_current_stock_input").assert(hasText(""))

        composeRule.onNode(verticalList)
            .performScrollToNode(hasTestTag("product_name_input"))
        composeRule.onNodeWithTag("product_name_input").performTextInput("خامة جديدة")
        composeRule.onNodeWithTag("save_product_button")
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertNotNull(savedProduct)
        assertEquals(0.0, savedProduct!!.currentStock, 0.0001)
    }

    @Test
    fun existingProduct_preservesCurrentStockBehaviorUnchanged() {
        val vm = newViewModel()
        var savedPositive: ProductEntity? = null
        val existingPositive = ProductEntity(
            id = "p_old_1",
            name = "منتج حالي",
            itemType = ItemType.PRODUCT.name,
            unit = "قطعة",
            currentStock = 7.0
        )

        composeRule.setContent {
            MaterialTheme {
                ProductFormDialog(
                    product = existingPositive,
                    categories = emptyList(),
                    allProducts = emptyList(),
                    isNew = false,
                    currency = "ج.م",
                    viewModel = vm,
                    onDismiss = {},
                    onSaveWithRecipe = { prod, _ -> savedPositive = prod }
                )
            }
        }

        composeRule.onNodeWithTag("product_current_stock_input").assert(hasText("7"))
        composeRule.onNodeWithTag("save_product_button")
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertNotNull(savedPositive)
        assertEquals(7.0, savedPositive!!.currentStock, 0.0001)
    }

    @Test
    fun existingProductWithZeroStock_stillShowsZeroUnchanged() {
        val vm = newViewModel()
        val existingZero = ProductEntity(
            id = "p_old_zero",
            name = "منتج صفر",
            itemType = ItemType.PRODUCT.name,
            unit = "قطعة",
            currentStock = 0.0
        )

        composeRule.setContent {
            MaterialTheme {
                ProductFormDialog(
                    product = existingZero,
                    categories = emptyList(),
                    allProducts = emptyList(),
                    isNew = false,
                    currency = "ج.م",
                    viewModel = vm,
                    onDismiss = {},
                    onSaveWithRecipe = { _, _ -> }
                )
            }
        }

        composeRule.onNodeWithTag("product_current_stock_input").assert(hasText("0"))
    }
}
