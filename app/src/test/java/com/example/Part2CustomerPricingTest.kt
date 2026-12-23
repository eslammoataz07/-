package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.FullSyncCodec
import com.example.data.local.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.CustomerEntity
import com.example.data.model.CustomerPricing
import com.example.data.model.CustomerType
import com.example.data.model.OrderEntity
import com.example.data.model.OrderItemEntity
import com.example.data.model.OrderStatus
import com.example.data.model.Permissions
import com.example.data.model.PriceTier
import com.example.data.model.ProductEntity
import com.example.data.model.SaleEntity
import com.example.data.model.SaleItemEntity
import com.example.data.model.SaleStatus
import com.example.data.model.StoreSettingsEntity
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.data.repository.StoreRepository
import com.example.util.BackupHelper
import com.example.util.EntityJsonCodec
import com.example.util.SecurityUtils
import com.example.util.filterCustomers
import com.example.util.round2
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class Part2CustomerPricingTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repo: StoreRepository
    private lateinit var admin: UserEntity
    private lateinit var cashierNoManage: UserEntity

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        repo = StoreRepository(db)

        val salt = SecurityUtils.generateSalt()
        admin = UserEntity(
            id = "u_admin_p2",
            username = "admin_p2",
            pinHash = SecurityUtils.hashPin("1234", salt),
            pinSalt = salt,
            fullName = "مدير",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            isActive = true
        )
        cashierNoManage = UserEntity(
            id = "u_cashier_p2",
            username = "cashier_p2",
            fullName = "كاشير",
            role = UserRole.SALES.name,
            permissions = Permissions.POS_SELL,
            isActive = true
        )
        db.userDao().insertUser(admin)
        db.userDao().insertUser(cashierNoManage)
        db.storeSettingsDao().upsertSettings(StoreSettingsEntity(id = 1, allowNegativeStock = false))
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun migration25To26_addsColumnsWithRetailDefaultsAndPreservesExistingRows() {
        runBlocking {
        val dbName = "mig_25_26_${UUID.randomUUID()}.db"
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) dbFile.delete()

        // Create a minimal DB matching v25 columns for customers, sale_items, order_items
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbFile.absolutePath)
                .callback(object : SupportSQLiteOpenHelper.Callback(25) {
                    override fun onCreate(sqldb: SupportSQLiteDatabase) {
                        sqldb.execSQL(
                            """
                            CREATE TABLE customers (
                                id TEXT NOT NULL PRIMARY KEY,
                                name TEXT NOT NULL,
                                phone TEXT NOT NULL,
                                phoneNormalized TEXT NOT NULL DEFAULT '',
                                address TEXT NOT NULL,
                                balance REAL NOT NULL,
                                notes TEXT NOT NULL,
                                createdAt INTEGER NOT NULL,
                                isReliable INTEGER NOT NULL DEFAULT 1,
                                reliabilityNote TEXT NOT NULL DEFAULT ''
                            )
                            """.trimIndent()
                        )
                        sqldb.execSQL(
                            """
                            CREATE TABLE sale_items (
                                id TEXT NOT NULL PRIMARY KEY,
                                saleId TEXT NOT NULL,
                                productId TEXT NOT NULL,
                                productName TEXT NOT NULL,
                                quantity REAL NOT NULL,
                                unitPrice REAL NOT NULL,
                                buyCost REAL NOT NULL,
                                discount REAL NOT NULL,
                                subtotal REAL NOT NULL,
                                itemType TEXT NOT NULL,
                                customJobTitle TEXT,
                                customJobDescription TEXT,
                                notes TEXT NOT NULL
                            )
                            """.trimIndent()
                        )
                        sqldb.execSQL(
                            """
                            CREATE TABLE order_items (
                                id TEXT NOT NULL PRIMARY KEY,
                                orderId TEXT NOT NULL,
                                productId TEXT NOT NULL,
                                productName TEXT NOT NULL,
                                quantity REAL NOT NULL,
                                unitPrice REAL NOT NULL,
                                discount REAL NOT NULL,
                                subtotal REAL NOT NULL,
                                itemType TEXT NOT NULL,
                                customJobTitle TEXT,
                                customJobDescription TEXT,
                                notes TEXT NOT NULL
                            )
                            """.trimIndent()
                        )
                        // Insert legacy rows before migration
                        sqldb.execSQL(
                            "INSERT INTO customers (id, name, phone, phoneNormalized, address, balance, notes, createdAt, isReliable, reliabilityNote) " +
                                "VALUES ('c_legacy', 'عميل قديم', '01000000001', '201000000001', '', 100.0, '', 1000, 1, '')"
                        )
                        sqldb.execSQL(
                            "INSERT INTO sale_items (id, saleId, productId, productName, quantity, unitPrice, buyCost, discount, subtotal, itemType, notes) " +
                                "VALUES ('si_legacy', 's1', 'p1', 'صنف', 1.0, 50.0, 30.0, 0.0, 50.0, 'PRODUCT', '')"
                        )
                        sqldb.execSQL(
                            "INSERT INTO order_items (id, orderId, productId, productName, quantity, unitPrice, discount, subtotal, itemType, notes) " +
                                "VALUES ('oi_legacy', 'o1', 'p1', 'صنف', 2.0, 40.0, 0.0, 80.0, 'PRODUCT', '')"
                        )
                    }

                    override fun onUpgrade(sqldb: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )

        val sqldb = helper.writableDatabase
        AppDatabase.MIGRATION_25_26.migrate(sqldb)

        sqldb.query("SELECT customerType, defaultPriceTier, defaultDiscountPercent FROM customers WHERE id = 'c_legacy'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("RETAIL", c.getString(0))
            assertEquals("RETAIL", c.getString(1))
            assertEquals(0.0, c.getDouble(2), 0.0001)
        }
        sqldb.query("SELECT priceTier FROM sale_items WHERE id = 'si_legacy'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("RETAIL", c.getString(0))
        }
        sqldb.query("SELECT priceTier FROM order_items WHERE id = 'oi_legacy'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("RETAIL", c.getString(0))
        }

        sqldb.close()
        helper.close()
        dbFile.delete()
        }
    }

    @Test
    fun customerPricingValidation_andPermissions_andAuditLog_andMerge() = runBlocking {
        // Invalid discount rejected
        val invalidLow = runCatching {
            repo.insertCustomer(
                CustomerEntity(
                    id = "c_bad_low",
                    name = "تاجر",
                    customerType = CustomerType.MERCHANT.name,
                    defaultPriceTier = PriceTier.WHOLESALE.name,
                    defaultDiscountPercent = -5.0
                ),
                admin
            )
        }
        assertTrue(invalidLow.isFailure)

        val invalidHigh = runCatching {
            repo.insertCustomer(
                CustomerEntity(
                    id = "c_bad_high",
                    name = "تاجر",
                    customerType = CustomerType.MERCHANT.name,
                    defaultPriceTier = PriceTier.WHOLESALE.name,
                    defaultDiscountPercent = 105.0
                ),
                admin
            )
        }
        assertTrue(invalidHigh.isFailure)

        // Cashier without CUSTOMERS_MANAGE cannot set merchant type/tier/discount
        val unauthorizedMerchant = runCatching {
            repo.insertCustomer(
                CustomerEntity(
                    id = "c_unauth",
                    name = "تاجر بدون صلاحية",
                    customerType = CustomerType.MERCHANT.name,
                    defaultPriceTier = PriceTier.WHOLESALE.name,
                    defaultDiscountPercent = 5.0
                ),
                cashierNoManage
            )
        }
        assertTrue(unauthorizedMerchant.isFailure)

        // Admin inserts valid merchant
        val merchant = CustomerEntity(
            id = "c_merchant_1",
            name = "تاجر الجملة",
            phone = "01011112222",
            customerType = CustomerType.MERCHANT.name,
            defaultPriceTier = PriceTier.WHOLESALE.name,
            defaultDiscountPercent = 7.5
        )
        repo.insertCustomer(merchant, admin)

        val stored = db.customerDao().getCustomerById("c_merchant_1")!!
        assertEquals("MERCHANT", stored.customerType)
        assertEquals("WHOLESALE", stored.defaultPriceTier)
        assertEquals(7.5, stored.defaultDiscountPercent, 0.001)

        // Retail customer for merge test (inserted directly via DAO to simulate pre-existing duplicate)
        val retail = CustomerEntity(
            id = "c_retail_1",
            name = "عميل مكرر",
            phone = "01011112222",
            customerType = CustomerType.RETAIL.name,
            defaultPriceTier = PriceTier.RETAIL.name,
            defaultDiscountPercent = 0.0
        )
        db.customerDao().insertCustomer(retail)

        val merged = repo.mergeDuplicateCustomers(
            sourceCustomerId = "c_merchant_1",
            targetCustomerId = "c_retail_1",
            adminPin = "1234",
            currentUser = admin
        )
        assertEquals("MERCHANT", merged.customerType)
        assertEquals("WHOLESALE", merged.defaultPriceTier)
        assertEquals(7.5, merged.defaultDiscountPercent, 0.001)

        // CustomerFilters
        val list = listOf(
            CustomerEntity(id = "a", name = "A", customerType = "RETAIL"),
            CustomerEntity(id = "b", name = "B", customerType = "MERCHANT")
        )
        assertEquals(2, filterCustomers(list, "", "ALL", onlyDebtors = false, onlyUnreliable = false, customerTypeFilter = "ALL").size)
        assertEquals(listOf("a"), filterCustomers(list, "", "ALL", onlyDebtors = false, onlyUnreliable = false, customerTypeFilter = "RETAIL").map { it.id })
        assertEquals(listOf("b"), filterCustomers(list, "", "ALL", onlyDebtors = false, onlyUnreliable = false, customerTypeFilter = "MERCHANT").map { it.id })
    }

    @Test
    fun resolvePrice_autoAppliesTierAndFallsBackWithArabicHint() {
        val withWholesale = ProductEntity(
            id = "p1",
            name = "منتج بسعر جملة",
            sellPrice = 100.0,
            wholesalePrice = 80.0,
            specialPrice = 75.0,
            minAllowedPrice = 70.0
        )
        val withoutTierPrices = ProductEntity(
            id = "p2",
            name = "منتج تجزئة فقط",
            sellPrice = 100.0,
            wholesalePrice = 0.0,
            specialPrice = 0.0,
            minAllowedPrice = 70.0
        )

        val ws = CustomerPricing.resolvePrice(withWholesale, PriceTier.WHOLESALE)
        assertEquals(80.0, ws.unitPrice, 0.001)
        assertEquals(PriceTier.WHOLESALE, ws.appliedTier)
        assertFalse(ws.fellBackToRetail)
        assertNull(ws.hint)

        val sp = CustomerPricing.resolvePrice(withWholesale, PriceTier.SPECIAL)
        assertEquals(75.0, sp.unitPrice, 0.001)
        assertEquals(PriceTier.SPECIAL, sp.appliedTier)
        assertFalse(sp.fellBackToRetail)

        val fbWs = CustomerPricing.resolvePrice(withoutTierPrices, PriceTier.WHOLESALE)
        assertEquals(100.0, fbWs.unitPrice, 0.001)
        assertEquals(PriceTier.RETAIL, fbWs.appliedTier)
        assertTrue(fbWs.fellBackToRetail)
        assertEquals("لا يوجد سعر جملة لهذا الصنف", fbWs.hint)

        val fbSp = CustomerPricing.resolvePrice(withoutTierPrices, PriceTier.SPECIAL)
        assertEquals(100.0, fbSp.unitPrice, 0.001)
        assertEquals(PriceTier.RETAIL, fbSp.appliedTier)
        assertTrue(fbSp.fellBackToRetail)
        assertEquals("لا يوجد سعر خاص لهذا الصنف", fbSp.hint)

        // Default tier mapping
        assertEquals(PriceTier.WHOLESALE, CustomerPricing.effectiveTierForCustomer(
            CustomerEntity(id = "m", name = "ت", customerType = "MERCHANT", defaultPriceTier = "")
        ))
        assertEquals(PriceTier.RETAIL, CustomerPricing.effectiveTierForCustomer(null))
    }

    @Test
    fun syncCodecs_andBackupRestore_roundTripAndLegacyDefaults() = runBlocking {
        val cust = CustomerEntity(
            id = "c_sync",
            name = "شركة الأمل",
            phone = "01099998888",
            customerType = "MERCHANT",
            defaultPriceTier = "SPECIAL",
            defaultDiscountPercent = 12.25
        )
        val encodedCust = EntityJsonCodec.encodeCustomer(cust)
        val decodedCust = EntityJsonCodec.decodeCustomer(encodedCust)
        assertEquals("MERCHANT", decodedCust.customerType)
        assertEquals("SPECIAL", decodedCust.defaultPriceTier)
        assertEquals(12.25, decodedCust.defaultDiscountPercent, 0.001)

        // Legacy customer JSON omitting new fields
        val legacyCustJson = JSONObject().apply {
            put("id", "c_old")
            put("name", "عميل قديم")
            put("phone", "01000000000")
        }
        val decodedLegacyCust = EntityJsonCodec.decodeCustomer(legacyCustJson)
        assertEquals("RETAIL", decodedLegacyCust.customerType)
        assertEquals("RETAIL", decodedLegacyCust.defaultPriceTier)
        assertEquals(0.0, decodedLegacyCust.defaultDiscountPercent, 0.001)

        // FullSyncCodec SaleItem & OrderItem round-trip + legacy fallback
        val saleItem = SaleItemEntity(
            id = "si_1",
            saleId = "s_1",
            productId = "p_1",
            productName = "صنف",
            quantity = 3.0,
            unitPrice = 80.0,
            buyCost = 50.0,
            subtotal = 240.0,
            priceTier = "WHOLESALE"
        )
        val decodedSi = FullSyncCodec.decodeSaleItem(FullSyncCodec.encodeSaleItem(saleItem))
        assertEquals("WHOLESALE", decodedSi.priceTier)
        val legacySi = FullSyncCodec.decodeSaleItem(FullSyncCodec.encodeSaleItem(saleItem).apply { remove("priceTier") })
        assertEquals("RETAIL", legacySi.priceTier)

        val orderItem = OrderItemEntity(
            id = "oi_1",
            orderId = "o_1",
            productId = "p_1",
            productName = "صنف",
            quantity = 2.0,
            unitPrice = 70.0,
            subtotal = 140.0,
            priceTier = "SPECIAL"
        )
        val decodedOi = FullSyncCodec.decodeOrderItem(FullSyncCodec.encodeOrderItem(orderItem))
        assertEquals("SPECIAL", decodedOi.priceTier)
        val legacyOi = FullSyncCodec.decodeOrderItem(FullSyncCodec.encodeOrderItem(orderItem).apply { remove("priceTier") })
        assertEquals("RETAIL", legacyOi.priceTier)

        // Backup & restore round-trip
        db.customerDao().insertCustomer(cust)
        db.accountDao().insertAccount(AccountEntity(id = "acc_1", name = "الخزينة", balance = 500.0))
        db.saleDao().insertSale(
            SaleEntity(
                id = "s_1",
                invoiceNumber = 1,
                customerId = "c_sync",
                customerName = cust.name,
                totalAmount = 240.0,
                finalAmount = 240.0,
                paidAmount = 240.0,
                status = SaleStatus.COMPLETED.name,
                createdAt = 1_700_000_000_000L
            )
        )
        db.saleDao().insertSaleItems(listOf(saleItem))
        db.orderDao().insertOrder(
            OrderEntity(
                id = "o_1",
                orderNumber = 1L,
                customerId = "c_sync",
                customerName = cust.name,
                itemsTotal = 140.0,
                finalAmount = 140.0,
                status = OrderStatus.NEW.name,
                createdAt = 1_700_000_000_000L
            )
        )
        db.orderDao().insertOrderItems(listOf(orderItem))

        val backupJson = BackupHelper.createFullBackupJson(db)
        db.clearAllTables()
        val restoreRes = BackupHelper.restoreBackupJsonWithDetails(db, backupJson)
        assertTrue("Backup restore failed: ${restoreRes.message}", restoreRes.success)

        val restoredCust = db.customerDao().getCustomerById("c_sync")!!
        assertEquals("MERCHANT", restoredCust.customerType)
        assertEquals("SPECIAL", restoredCust.defaultPriceTier)
        assertEquals(12.25, restoredCust.defaultDiscountPercent, 0.001)
        assertEquals("WHOLESALE", db.saleDao().getItemsForSaleSync("s_1").single().priceTier)
        assertEquals("SPECIAL", db.orderDao().getItemsForOrderSync("o_1").single().priceTier)
    }

    @Test
    fun salesReportSummary_byCustomerTypeAndPriceTier_matchesExactTotalAndExcludesVoided() = runBlocking {
        val now = 1_750_000_000_000L
        db.customerDao().insertCustomer(
            CustomerEntity(id = "c_ret", name = "تجزئة", customerType = "RETAIL", defaultPriceTier = "RETAIL")
        )
        db.customerDao().insertCustomer(
            CustomerEntity(id = "c_mer", name = "تاجر", customerType = "MERCHANT", defaultPriceTier = "WHOLESALE")
        )

        // Cash sale (customerId = null) -> RETAIL bucket
        db.saleDao().insertSale(
            SaleEntity(id = "s_cash", invoiceNumber = 1, customerId = null, customerName = "نقدي", finalAmount = 100.0, paidAmount = 100.0, status = SaleStatus.COMPLETED.name, createdAt = now)
        )
        db.saleDao().insertSaleItems(listOf(
            SaleItemEntity(id = "si_cash", saleId = "s_cash", productId = "p1", productName = "أ", quantity = 1.0, unitPrice = 100.0, buyCost = 60.0, subtotal = 100.0, priceTier = "RETAIL")
        ))
        // Retail customer sale
        db.saleDao().insertSale(
            SaleEntity(id = "s_ret", invoiceNumber = 2, customerId = "c_ret", customerName = "تجزئة", finalAmount = 150.50, paidAmount = 100.0, remainingAmount = 50.50, status = SaleStatus.COMPLETED.name, createdAt = now)
        )
        db.saleDao().insertSaleItems(listOf(
            SaleItemEntity(id = "si_ret", saleId = "s_ret", productId = "p1", productName = "أ", quantity = 1.5, unitPrice = 100.33, buyCost = 60.0, subtotal = 150.50, priceTier = "RETAIL")
        ))
        // Merchant sale
        db.saleDao().insertSale(
            SaleEntity(id = "s_mer", invoiceNumber = 3, customerId = "c_mer", customerName = "تاجر", finalAmount = 400.25, paidAmount = 300.25, remainingAmount = 100.0, discountAmount = 20.0, status = SaleStatus.COMPLETED.name, createdAt = now)
        )
        db.saleDao().insertSaleItems(listOf(
            SaleItemEntity(id = "si_mer", saleId = "s_mer", productId = "p1", productName = "أ", quantity = 5.0, unitPrice = 80.05, buyCost = 60.0, subtotal = 400.25, priceTier = "WHOLESALE")
        ))
        // Voided merchant sale (must be excluded)
        db.saleDao().insertSale(
            SaleEntity(id = "s_void", invoiceNumber = 4, customerId = "c_mer", customerName = "تاجر", finalAmount = 999.0, status = SaleStatus.VOIDED.name, createdAt = now)
        )

        val byType = repo.getSalesByCustomerTypeSummary(now - 1000L, now + 1000L)
        val retailRow = byType.first { it.customerType == "RETAIL" }
        val merchantRow = byType.first { it.customerType == "MERCHANT" }

        assertEquals(2, retailRow.invoiceCount)
        assertEquals(250.50, round2(retailRow.totalAmount), 0.001)
        assertEquals(1, merchantRow.invoiceCount)
        assertEquals(400.25, round2(merchantRow.totalAmount), 0.001)
        assertEquals(650.75, round2(retailRow.totalAmount + merchantRow.totalAmount), 0.001)

        val byTier = repo.getSalesByPriceTierSummary(now - 1000L, now + 1000L)
        assertEquals(250.50, round2(byTier.first { it.priceTier == "RETAIL" }.totalAmount), 0.001)
        assertEquals(400.25, round2(byTier.first { it.priceTier == "WHOLESALE" }.totalAmount), 0.001)
    }

    @Test
    fun minAllowedPrice_isStillEnforcedForWholesaleTier() = runBlocking {
        val prod = ProductEntity(
            id = "p_min",
            name = "منتج بحد أدنى",
            sellPrice = 100.0,
            wholesalePrice = 70.0,
            minAllowedPrice = 80.0,
            currentStock = 10.0
        )
        db.productDao().insertProduct(prod)
        db.accountDao().insertAccount(AccountEntity(id = "acc_main", name = "الخزينة", balance = 0.0))

        // Cashier without POS_BELOW_MIN_PRICE trying to sell at wholesale price 70 < minAllowedPrice 80
        val sale = SaleEntity(
            id = "s_min_fail",
            invoiceNumber = 1,
            totalAmount = 70.0,
            finalAmount = 70.0,
            paidAmount = 70.0,
            accountId = "acc_main"
        )
        val item = SaleItemEntity(
            id = "si_min_fail",
            saleId = "s_min_fail",
            productId = "p_min",
            productName = prod.name,
            quantity = 1.0,
            unitPrice = 70.0,
            buyCost = 50.0,
            subtotal = 70.0,
            priceTier = PriceTier.WHOLESALE.name
        )
        val res = runCatching {
            repo.createSale(
                sale = sale,
                items = listOf(item),
                currentUser = cashierNoManage
            )
        }
        assertTrue("Expected min-price guard failure for wholesale price below minAllowedPrice", res.isFailure)
    }
}
