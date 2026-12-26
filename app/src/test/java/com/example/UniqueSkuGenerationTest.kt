package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.model.Permissions
import com.example.data.model.ProductEntity
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.data.repository.StoreRepository
import com.example.util.DuplicateEntityException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UniqueSkuGenerationTest {

    private lateinit var db: AppDatabase
    private lateinit var repoDev0: StoreRepository
    private lateinit var repoDev2: StoreRepository
    private lateinit var admin: UserEntity

    @Before
    fun setup() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repoDev0 = StoreRepository(db, deviceIndexProvider = { 0 })
        repoDev2 = StoreRepository(db, deviceIndexProvider = { 2 })

        admin = UserEntity(
            id = "u_admin_sku",
            username = "admin_sku",
            fullName = "المدير",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            isActive = true
        )
        db.userDao().insertUser(admin)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun generateUniqueSku_checksDb_incrementsPastMax_andSkipsOldFormats() = runBlocking {
        // Seed legacy SKUs that must remain completely untouched
        val legacyShort = ProductEntity(id = "p_leg_1", name = "قديم 1", sku = "SKU-123", sellPrice = 10.0)
        val legacyCustom = ProductEntity(id = "p_leg_2", name = "قديم 2", sku = "OLD-ABC", sellPrice = 20.0)
        val legacyArabic = ProductEntity(id = "p_leg_3", name = "قديم 3", sku = "SKU-١٠٠٥", sellPrice = 30.0)
        val legacyHuge = ProductEntity(id = "p_leg_4", name = "قديم 4", sku = "SKU-999999999999999999999999", sellPrice = 40.0)
        db.productDao().insertProduct(legacyShort)
        db.productDao().insertProduct(legacyCustom)
        db.productDao().insertProduct(legacyArabic)
        db.productDao().insertProduct(legacyHuge)

        // Device 0 advances past 1005 (Arabic normalized) -> SKU-1006
        val nextSku = repoDev0.generateUniqueSku()
        assertEquals("SKU-1006", nextSku)

        // Legacy SKUs untouched
        assertEquals("SKU-123", db.productDao().getProductById("p_leg_1")!!.sku)
        assertEquals("OLD-ABC", db.productDao().getProductById("p_leg_2")!!.sku)
        assertEquals("SKU-١٠٠٥", db.productDao().getProductById("p_leg_3")!!.sku)
    }

    @Test
    fun generateUniqueSku_multiDeviceNamespaces_neverCollideOffline() = runBlocking {
        // Simulate offline generation from 3 devices on empty/separate views
        val dev0Sku1 = StoreRepository.generateUniqueSku(emptyList(), deviceIndex = 0)
        val dev1Sku1 = StoreRepository.generateUniqueSku(emptyList(), deviceIndex = 1)
        val dev2Sku1 = StoreRepository.generateUniqueSku(emptyList(), deviceIndex = 2)

        assertEquals("SKU-1001", dev0Sku1)
        assertEquals("SKU-D1-1001", dev1Sku1)
        assertEquals("SKU-D2-1001", dev2Sku1)

        // After device 0 inserts SKU-1001, device 2 still generates SKU-D2-1001 and advances independently
        repoDev0.insertProduct(ProductEntity(id = "p_d0_1", name = "منتج جهاز 0", sku = "", sellPrice = 10.0), admin)
        repoDev2.insertProduct(ProductEntity(id = "p_d2_1", name = "منتج جهاز 2 أ", sku = "", sellPrice = 15.0), admin)
        repoDev2.insertProduct(ProductEntity(id = "p_d2_2", name = "منتج جهاز 2 ب", sku = "", sellPrice = 25.0), admin)

        assertEquals("SKU-1001", db.productDao().getProductById("p_d0_1")!!.sku)
        assertEquals("SKU-D2-1001", db.productDao().getProductById("p_d2_1")!!.sku)
        assertEquals("SKU-D2-1002", db.productDao().getProductById("p_d2_2")!!.sku)
    }

    @Test
    fun insertProduct_resolvesCollidingAutoSku_whileRejectingCollidingManualSku() = runBlocking {
        val p1 = ProductEntity(id = "p_auto_1", name = "تلقائي 1", sku = "SKU-D2-1001", sellPrice = 10.0)
        val p2 = ProductEntity(id = "p_auto_2", name = "تلقائي 2", sku = "SKU-D2-1001", sellPrice = 20.0)
        repoDev2.insertProduct(p1, admin)
        repoDev2.insertProduct(p2, admin)

        val saved1 = db.productDao().getProductById("p_auto_1")!!
        val saved2 = db.productDao().getProductById("p_auto_2")!!
        assertEquals("SKU-D2-1001", saved1.sku)
        assertEquals("SKU-D2-1002", saved2.sku)

        // Manual custom SKU duplicate must still be rejected
        repoDev0.insertProduct(ProductEntity(id = "p_man_1", name = "يدوي 1", sku = "MY-CUSTOM-1", sellPrice = 10.0), admin)
        var rejected = false
        try {
            repoDev0.insertProduct(ProductEntity(id = "p_man_2", name = "يدوي 2", sku = "MY-CUSTOM-1", sellPrice = 20.0), admin)
        } catch (_: DuplicateEntityException) {
            rejected = true
        }
        assertTrue("Duplicate manual custom SKU must be rejected", rejected)

        // Updating existing product preserves its legacy SKU unchanged
        repoDev0.updateProduct(saved1.copy(name = "تلقائي 1 معدل"), admin)
        assertEquals("SKU-D2-1001", db.productDao().getProductById("p_auto_1")!!.sku)
    }
}
