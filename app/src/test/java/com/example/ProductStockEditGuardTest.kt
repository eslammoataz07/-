package com.example

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.model.ItemType
import com.example.data.model.Permissions
import com.example.data.model.ProductEntity
import com.example.data.model.UserEntity
import com.example.data.repository.StoreRepository
import com.example.ui.MainViewModel
import com.example.ui.screens.ProductFormDialog
import kotlinx.coroutines.flow.first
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
class ProductStockEditGuardTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var db: AppDatabase
    private lateinit var repo: StoreRepository
    private lateinit var admin: UserEntity
    private lateinit var editorOnly: UserEntity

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
            permissions = Permissions.getAllPermissions().joinToString(",")
        )
        editorOnly = UserEntity(
            id = "editor_1",
            fullName = "محرر أصناف",
            username = "editor",
            pinHash = "hash",
            role = "CUSTOM",
            isActive = true,
            permissions = "${Permissions.PRODUCTS_VIEW},${Permissions.PRODUCTS_EDIT}"
        )
        db.userDao().insertUser(admin)
        db.userDao().insertUser(editorOnly)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun productFormDialog_displaysRealNegativeStock_andMarksUntouchedOnSave() {
        val app = ApplicationProvider.getApplicationContext<MatgariApp>()
        val vm = MainViewModel(app)
        val negProduct = ProductEntity(
            id = "p_neg_1",
            name = "صنف سالب",
            itemType = ItemType.PRODUCT.name,
            unit = "قطعة",
            currentStock = -3.0
        )

        var savedExpected: Double? = null
        var savedEdited: Boolean? = null
        var savedProduct: ProductEntity? = null

        composeRule.setContent {
            MaterialTheme {
                ProductFormDialog(
                    product = negProduct,
                    categories = emptyList(),
                    allProducts = emptyList(),
                    isNew = false,
                    currency = "ج.م",
                    viewModel = vm,
                    canAdjustInventory = true,
                    onDismiss = {},
                    onSaveWithRecipe = { _, _ -> },
                    onSaveWithStockMeta = { prod, _, expectedStock, stockEdited ->
                        savedProduct = prod
                        savedExpected = expectedStock
                        savedEdited = stockEdited
                    }
                )
            }
        }

        // Real negative stock must be shown, NOT "0"
        composeRule.onNodeWithTag("product_current_stock_input").assert(hasText("-3"))

        // Change name only without touching stock
        composeRule.onNodeWithTag("product_name_input").performTextReplacement("صنف سالب محدث")
        composeRule.onNodeWithTag("save_product_button")
            .assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertNotNull(savedProduct)
        assertEquals("صنف سالب محدث", savedProduct!!.name)
        assertEquals(-3.0, savedExpected!!, 0.0001)
        assertEquals(false, savedEdited)
    }

    @Test
    fun productFormDialog_disablesStockField_whenUserLacksInventoryAdjust() {
        val app = ApplicationProvider.getApplicationContext<MatgariApp>()
        val vm = MainViewModel(app)
        val prod = ProductEntity(
            id = "p_perm_ui",
            name = "صنف",
            itemType = ItemType.PRODUCT.name,
            unit = "قطعة",
            currentStock = 5.0
        )

        composeRule.setContent {
            MaterialTheme {
                ProductFormDialog(
                    product = prod,
                    categories = emptyList(),
                    allProducts = emptyList(),
                    isNew = false,
                    currency = "ج.م",
                    viewModel = vm,
                    canAdjustInventory = false,
                    onDismiss = {},
                    onSaveWithRecipe = { _, _ -> }
                )
            }
        }

        composeRule.onNodeWithTag("product_current_stock_input").assertIsNotEnabled()
        composeRule.onNodeWithText("يتطلب صلاحية تعديل المخزون").assertExists()
    }

    @Test
    fun updateProductWithRecipe_untouchedStock_keepsLiveDbStock_evenNegativeOrChanged() = runBlocking {
        val prod = ProductEntity(
            id = "p_live_1",
            name = "صنف متزامن",
            sellPrice = 50.0,
            currentStock = 10.0,
            isActive = true
        )
        db.productDao().insertProduct(prod)

        // Concurrent sale drops stock to -2.0 while edit dialog is open
        db.productDao().updateProduct(prod.copy(currentStock = -2.0))

        // Editor WITHOUT INVENTORY_ADJUST saves new name/price without touching stock
        repo.updateProductWithRecipe(
            product = prod.copy(name = "اسم جديد", sellPrice = 60.0, currentStock = 10.0),
            recipe = emptyList(),
            currentUser = editorOnly,
            expectedCurrentStock = 10.0,
            stockEdited = false
        )

        val after = db.productDao().getProductById(prod.id)!!
        assertEquals("اسم جديد", after.name)
        assertEquals(60.0, after.sellPrice, 0.0001)
        assertEquals(-2.0, after.currentStock, 0.0001)
        assertTrue(db.stockMovementDao().getMovementsForProduct(prod.id).first().isEmpty())
    }

    @Test
    fun updateProductWithRecipe_touchedStockWithStaleExpected_throwsWithCurrentDbBalance() = runBlocking {
        val prod = ProductEntity(
            id = "p_stale_1",
            name = "صنف تعارض",
            unit = "قطعة",
            currentStock = 10.0,
            isActive = true
        )
        db.productDao().insertProduct(prod)

        // DB changes while dialog is open
        db.productDao().updateProduct(prod.copy(currentStock = 7.0))

        val error = try {
            repo.updateProductWithRecipe(
                product = prod.copy(currentStock = 12.0),
                recipe = emptyList(),
                currentUser = admin,
                expectedCurrentStock = 10.0,
                stockEdited = true
            )
            null
        } catch (e: IllegalStateException) {
            e
        }

        assertNotNull("Expected IllegalStateException on stale stock edit", error)
        assertTrue("Message should mention current DB balance 7: ${error!!.message}", error.message!!.contains("7"))
        assertEquals(7.0, db.productDao().getProductById(prod.id)!!.currentStock, 0.0001)
    }

    @Test
    fun updateProductWithRecipe_changingStockRequiresInventoryAdjust_onBothNewAndLegacyPaths() = runBlocking {
        val prod = ProductEntity(
            id = "p_sec_1",
            name = "صنف محمي",
            currentStock = 10.0,
            isActive = true
        )
        db.productDao().insertProduct(prod)

        // Path 1: Explicit stockEdited = true
        val err1 = try {
            repo.updateProductWithRecipe(
                product = prod.copy(currentStock = 15.0),
                recipe = emptyList(),
                currentUser = editorOnly,
                expectedCurrentStock = 10.0,
                stockEdited = true
            )
            null
        } catch (e: SecurityException) {
            e
        }
        assertNotNull("Expected SecurityException for stockEdited=true without INVENTORY_ADJUST", err1)
        assertEquals(10.0, db.productDao().getProductById(prod.id)!!.currentStock, 0.0001)

        // Path 2: Legacy 3-arg call attempting to change stock
        val err2 = try {
            repo.updateProductWithRecipe(prod.copy(currentStock = 20.0), emptyList(), editorOnly)
            null
        } catch (e: SecurityException) {
            e
        }
        assertNotNull("Expected SecurityException for legacy call changing stock without INVENTORY_ADJUST", err2)
        assertEquals(10.0, db.productDao().getProductById(prod.id)!!.currentStock, 0.0001)

        // Admin WITH INVENTORY_ADJUST and matching expected stock succeeds
        repo.updateProductWithRecipe(
            product = prod.copy(currentStock = 14.0),
            recipe = emptyList(),
            currentUser = admin,
            expectedCurrentStock = 10.0,
            stockEdited = true
        )
        assertEquals(14.0, db.productDao().getProductById(prod.id)!!.currentStock, 0.0001)
        assertEquals(1, db.stockMovementDao().getMovementsForProduct(prod.id).first().size)
    }
}
