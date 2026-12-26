package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.util.UnitPolicy
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AdjustStockRoundingTest {

    private lateinit var db: AppDatabase
    private lateinit var repo: StoreRepository
    private lateinit var admin: UserEntity
    private lateinit var account: AccountEntity

    @Before
    fun setup() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = StoreRepository(db)

        admin = UserEntity(
            id = "u_admin_qty",
            username = "admin_qty",
            fullName = "المدير",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            isActive = true
        )
        db.userDao().insertUser(admin)

        account = AccountEntity(
            id = "acc_qty_1",
            name = "الخزينة",
            type = AccountType.CASH_DRAWER.name,
            balance = 0.0,
            isDefault = true
        )
        repo.insertAccount(account, admin)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun adjustStock_from0_3_minus0_1_minus0_2_equalsExactZero() = runBlocking {
        val product = ProductEntity(
            id = "p_qty_dao",
            name = "سكر سايب",
            sku = "SKU-QTY-1",
            unit = "كجم",
            allowDecimalQty = true,
            buyPrice = 20.0,
            sellPrice = 30.0,
            currentStock = 0.3
        )
        repo.insertProduct(product, admin)

        // Direct DAO calls
        db.productDao().adjustStock(product.id, -0.1)
        assertEquals(0.2, db.productDao().getProductById(product.id)!!.currentStock, 0.0)

        db.productDao().adjustStock(product.id, -0.2)
        val finalStock = db.productDao().getProductById(product.id)!!.currentStock
        assertEquals(0.0, finalStock, 0.0)
        assertEquals("Must be +0.0 not -0.0", 0, java.lang.Double.compare(finalStock, 0.0))
    }

    @Test
    fun createSale_decimalStock0_3_sell0_1_then0_2_equalsExactZero() = runBlocking {
        val product = ProductEntity(
            id = "p_qty_sale",
            name = "بن مطحون",
            sku = "SKU-QTY-2",
            unit = "كجم",
            allowDecimalQty = true,
            buyPrice = 100.0,
            sellPrice = 200.0,
            currentStock = 0.3
        )
        repo.insertProduct(product, admin)

        val sale1Id = "sale_qty_1"
        repo.createSale(
            sale = SaleEntity(
                id = sale1Id,
                customerName = "عميل نقدي",
                totalAmount = 20.0,
                finalAmount = 20.0,
                paidAmount = 20.0,
                remainingAmount = 0.0,
                paymentMethod = "نقدي",
                accountId = account.id
            ),
            items = listOf(
                SaleItemEntity(
                    id = "si_qty_1",
                    saleId = sale1Id,
                    productId = product.id,
                    productName = product.name,
                    unitPrice = 200.0,
                    buyCost = 100.0,
                    quantity = 0.1,
                    subtotal = 20.0
                )
            ),
            currentUser = admin
        )
        assertEquals(0.2, db.productDao().getProductById(product.id)!!.currentStock, 0.0)

        val sale2Id = "sale_qty_2"
        repo.createSale(
            sale = SaleEntity(
                id = sale2Id,
                customerName = "عميل نقدي",
                totalAmount = 40.0,
                finalAmount = 40.0,
                paidAmount = 40.0,
                remainingAmount = 0.0,
                paymentMethod = "نقدي",
                accountId = account.id
            ),
            items = listOf(
                SaleItemEntity(
                    id = "si_qty_2",
                    saleId = sale2Id,
                    productId = product.id,
                    productName = product.name,
                    unitPrice = 200.0,
                    buyCost = 100.0,
                    quantity = 0.2,
                    subtotal = 40.0
                )
            ),
            currentUser = admin
        )
        val after = db.productDao().getProductById(product.id)!!.currentStock
        assertEquals(0.0, after, 0.0)
        assertEquals("Must be +0.0 not -0.0", 0, java.lang.Double.compare(after, 0.0))
        assertTrue(UnitPolicy.isZeroQty(after))
    }
}
