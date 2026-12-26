package com.example

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.ProductEntity
import com.example.data.model.PurchaseEntity
import com.example.data.model.PurchaseItemEntity
import com.example.data.model.UserEntity
import com.example.data.repository.StoreRepository
import com.example.ui.PurchaseCartItem
import com.example.ui.screens.EditPurchaseItemPriceDialog
import com.example.util.PurchaseReturnCalculator
import com.example.util.calcLineGross
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PurchasePriceEditTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var db: AppDatabase
    private lateinit var repo: StoreRepository
    private lateinit var admin: UserEntity

    @Before
    fun setUp() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = StoreRepository(db)
        admin = UserEntity(
            id = "admin_1",
            fullName = "المدير",
            username = "admin",
            pinHash = "hash",
            role = "ADMIN",
            isActive = true,
            permissions = com.example.data.model.Permissions.getAllPermissions().joinToString(",")
        )
        db.userDao().insertUser(admin)
        db.accountDao().insertAccount(
            AccountEntity(id = "acc_cash", name = "الخزينة", type = "CASH_DRAWER", balance = 10000.0, isDefault = true)
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun deriveUnitBuyPriceFromTotal_matchesCreatePurchaseWithZeroPiastreDrift() {
        val cases = listOf(
            100.00 to 4.0,
            100.00 to 3.0,
            100.00 to 7.0,
            100.00 to 12.0,
            100.01 to 10000.0,
            10.00 to 3.333,
            0.00 to 5.0,
            250.75 to 6.0
        )
        for ((targetTotal, qty) in cases) {
            val unit = PurchaseCartItem.deriveUnitBuyPriceFromTotal(targetTotal, qty)
            assertNotNull("Expected unit price for total=$targetTotal qty=$qty", unit)
            val recomputed = calcLineGross(unit!!, qty)
            assertEquals("Zero drift required for total=$targetTotal qty=$qty (unit=$unit)", targetTotal, recomputed, 0.0)
        }
        assertEquals("25.00", PurchaseCartItem.formatUnitPrice(25.0))
        assertEquals("33.3333", PurchaseCartItem.formatUnitPrice(33.3333))
        assertNull(PurchaseCartItem.deriveUnitBuyPriceFromTotal(-10.0, 2.0))
        assertNull(PurchaseCartItem.deriveUnitBuyPriceFromTotal(10.0, 0.0))
        assertNull(PurchaseCartItem.deriveUnitBuyPriceFromTotal(Double.NaN, 2.0))
    }

    @Test
    fun editPurchaseItemPriceDialog_supportsArabicDigits_totalMode_andWarnsAboveSellPrice() {
        val prod = ProductEntity(
            id = "p_edit_1",
            name = "سكر أبيض",
            buyPrice = 20.0,
            sellPrice = 30.0,
            currentStock = 10.0,
            unit = "كجم",
            isActive = true
        )
        val item = PurchaseCartItem(product = prod, quantity = 3.0, unitBuyPrice = 20.0)
        var savedPrice: Double? = null

        composeRule.setContent {
            MaterialTheme {
                EditPurchaseItemPriceDialog(
                    item = item,
                    currency = "ج.م",
                    onDismiss = {},
                    onConfirm = { savedPrice = it }
                )
            }
        }

        // Last purchase price and sell price shown
        composeRule.onNodeWithText("آخر سعر شراء: 20.00 ج.م", substring = true).assertExists()
        composeRule.onNodeWithText("سعر البيع الحالي: 30.00 ج.م", substring = true).assertExists()

        // Invalid text disables save with error
        composeRule.onNodeWithTag("purchase_price_edit_input").performTextReplacement("abc")
        composeRule.onNodeWithText("صيغة المبلغ غير صالحة").assertExists()
        composeRule.onNodeWithTag("purchase_price_edit_save_button").assertIsNotEnabled()

        // Arabic digits above sell price show warning
        composeRule.onNodeWithTag("purchase_price_edit_input").performTextReplacement("٣٥٫٥٠")
        composeRule.onNodeWithTag("purchase_price_dialog_above_sell_warning").assertExists()
        composeRule.onNodeWithTag("purchase_price_preview_total").assertTextContains("106.50", substring = true)

        // Switch to line total mode and enter Arabic digits "١٠٠" for qty 3
        composeRule.onNodeWithTag("purchase_price_mode_total").performClick()
        composeRule.onNodeWithTag("purchase_price_edit_input").performTextReplacement("١٠٠")
        composeRule.onNodeWithTag("purchase_price_preview_unit").assertTextContains("33.3333", substring = true)
        composeRule.onNodeWithTag("purchase_price_preview_total").assertTextContains("100.00", substring = true)
        composeRule.onNodeWithTag("purchase_price_dialog_above_sell_warning").assertExists()

        composeRule.onNodeWithTag("purchase_price_edit_save_button").assertIsEnabled().performClick()
        composeRule.waitForIdle()

        assertNotNull(savedPrice)
        assertEquals(33.3333, savedPrice!!, 0.00001)
        assertEquals(100.0, calcLineGross(savedPrice!!, 3.0), 0.0)
    }

    @Test
    fun createPurchase_acceptsDerivedUnitPriceForNonExactDivision_andPreservesWeightedAverageCost() = runBlocking {
        val prod = ProductEntity(
            id = "p_avg_1",
            name = "زيت طعام",
            buyPrice = 20.0,
            sellPrice = 40.0,
            currentStock = 10.0,
            isActive = true
        )
        db.productDao().insertProduct(prod)

        // Qty = 7, desired line total = 100.00 (naive round2(100/7)=14.29 -> 14.29*7=100.03 which fails createPurchase!)
        val derivedUnit = PurchaseCartItem.deriveUnitBuyPriceFromTotal(100.0, 7.0)!!
        val cartItem = PurchaseCartItem(product = prod, quantity = 7.0, unitBuyPrice = derivedUnit)
        assertEquals(100.0, cartItem.subtotal, 0.0)

        val expectedAvgCost = PurchaseReturnCalculator.applyWeightedAverageCost(
            currentStock = 10.0,
            currentCost = 20.0,
            qtyToAdd = 7.0,
            unitBuyCost = derivedUnit
        )

        val purchase = PurchaseEntity(
            id = "po_derived_1",
            supplierId = null,
            supplierName = "مورد عام",
            totalAmount = 100.0,
            finalAmount = 100.0,
            paidAmount = 100.0,
            remainingAmount = 0.0,
            paidAtPurchase = 100.0,
            creditAtPurchase = 0.0,
            paymentMethod = "نقدي",
            accountId = "acc_cash"
        )
        val itemEntity = PurchaseItemEntity(
            purchaseId = purchase.id,
            productId = prod.id,
            productName = prod.name,
            unitBuyPrice = cartItem.unitBuyPrice,
            quantity = cartItem.quantity,
            subtotal = cartItem.subtotal
        )

        val saved = repo.createPurchase(purchase, listOf(itemEntity), admin)
        assertEquals(100.0, saved.finalAmount, 0.0)
        val updatedProd = db.productDao().getProductById(prod.id)!!
        assertEquals(17.0, updatedProd.currentStock, 0.0001)
        assertEquals(expectedAvgCost, updatedProd.buyPrice, 0.0001)
    }
}
