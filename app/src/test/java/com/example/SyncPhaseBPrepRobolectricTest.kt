package com.example

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.swipeUp
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.DeviceIdentity
import com.example.cloud.SyncChangeTracker
import com.example.data.local.AppDatabase
import com.example.data.local.SyncTriggers
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.ui.MainViewModel
import com.example.ui.screens.BackupScreen
import com.example.ui.theme.MatgariTheme
import com.example.util.BackupHelper
import com.example.util.IntegrityChecker
import com.example.util.IntegrityEntityType
import com.example.util.InvoiceNumbering
import com.example.util.SecurityUtils
import com.example.util.round2
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID
import kotlin.math.abs
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SyncPhaseBPrepRobolectricTest {

    private fun createInMemoryDb(context: Context): AppDatabase {
        return Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
    }

    private fun findSchemaFileOrNull(version: Int): File? {
        val candidates = listOf(
            File("schemas/com.example.data.local.AppDatabase/$version.json"),
            File("app/schemas/com.example.data.local.AppDatabase/$version.json")
        )
        return candidates.firstOrNull { it.exists() }
    }

    private fun findSchemaFile(version: Int): File {
        return findSchemaFileOrNull(version)
            ?: error("Could not locate Room schema $version.json")
    }

    // =========================================================================
    // 1. Migration 16 -> 17 + Full Room Schema Validation
    // =========================================================================
    @Test
    fun `phaseB_1_migration16To17_preservesData_backfillsUpdatedAt_andPassesRoomSchemaValidation`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "test_mig_16_17_${System.currentTimeMillis()}.db"
        val dbFile = context.getDatabasePath(dbName)
        if (dbFile.exists()) dbFile.delete()

        val schema16File = findSchemaFileOrNull(16)
        val baseSchema = JSONObject((schema16File ?: findSchemaFile(14)).readText())
        val needsUpgradeFrom14 = schema16File == null
        val dbMeta = baseSchema.getJSONObject("database")
        val entities = dbMeta.getJSONArray("entities")
        val setupQueries = dbMeta.getJSONArray("setupQueries")

        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(object : SupportSQLiteOpenHelper.Callback(16) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    for (i in 0 until entities.length()) {
                        val ent = entities.getJSONObject(i)
                        val tableName = ent.getString("tableName")
                        val createSql = ent.getString("createSql").replace("\${TABLE_NAME}", tableName)
                        db.execSQL(createSql)
                        val indices = ent.optJSONArray("indices")
                        if (indices != null) {
                            for (j in 0 until indices.length()) {
                                val idxSql = indices.getJSONObject(j)
                                    .getString("createSql")
                                    .replace("\${TABLE_NAME}", tableName)
                                db.execSQL(idxSql)
                            }
                        }
                    }
                    for (i in 0 until setupQueries.length()) {
                        db.execSQL(setupQueries.getString(i))
                    }
                    if (needsUpgradeFrom14) {
                        AppDatabase.MIGRATION_14_15.migrate(db)
                        AppDatabase.MIGRATION_15_16.migrate(db)
                    }

                    // Seed rows in all 9 tracked tables with known createdAt/updatedAt timestamps
                    db.execSQL(
                        "INSERT INTO users (id, username, pinCode, pinHash, pinSalt, mustChangePin, fullName, role, permissions, isActive, createdAt) " +
                            "VALUES ('u_mig', 'admin', '', 'h', 's', 0, 'مدير الهجرة', 'ADMIN', '', 1, 1111111)"
                    )
                    db.execSQL(
                        "INSERT INTO categories (id, name, description, parentId, iconName, createdAt) " +
                            "VALUES ('cat_mig', 'قسم الهجرة', '', NULL, 'category', 2222222)"
                    )
                    db.execSQL(
                        "INSERT INTO products (id, name, sku, barcode, description, categoryId, brand, buyPrice, sellPrice, wholesalePrice, specialPrice, minAllowedPrice, minStock, maxStock, currentStock, unit, supplierId, isActive, hasExpiry, expiryDate, batchNumber, imageUri, itemType, recipeNotes, createdAt) " +
                            "VALUES ('p_mig', 'صنف هجرة', 'SKU1', 'BC1', '', 'cat_mig', '', 10.0, 20.0, 0.0, 0.0, 0.0, 2.0, 0.0, 15.0, 'قطعة', NULL, 1, 0, NULL, '', NULL, 'PRODUCT', '', 3333333)"
                    )
                    db.execSQL(
                        "INSERT INTO service_recipe_items (id, serviceId, materialId, materialName, quantityPerUnit, unit) " +
                            "VALUES ('sri_mig', 'svc_1', 'p_mig', 'صنف هجرة', 2.0, 'قطعة')"
                    )
                    db.execSQL(
                        "INSERT INTO customers (id, name, phone, whatsapp, email, address, notes, balance, creditLimit, isUnreliable, unreliableReason, isActive, createdAt) " +
                            "VALUES ('c_mig', 'عميل هجرة', '0100', '', '', '', '', 150.0, 0.0, 0, '', 1, 4444444)"
                    )
                    db.execSQL(
                        "INSERT INTO suppliers (id, name, phone, whatsapp, email, address, notes, balance, isActive, createdAt) " +
                            "VALUES ('s_mig', 'مورد هجرة', '0111', '', '', '', '', 250.0, 1, 5555555)"
                    )
                    db.execSQL(
                        "INSERT INTO accounts (id, name, type, balance, accountNumber, notes, isDefault, createdAt) " +
                            "VALUES ('acc_mig', 'خزينة هجرة', 'CASH', 900.0, '', '', 0, 6666666)"
                    )
                    db.execSQL(
                        "INSERT INTO store_settings (id, storeName, phone, whatsapp, email, address, taxNumber, commercialRegistration, currencySymbol, currencyCode, invoicePrefix, invoiceFooterNotes, showLogo, showTax, defaultTaxPercent, allowNegativeStock, requirePinOnLaunch, defaultCountryCode, activeUserId, sampleDataLoaded, inactivityLockMinutes, fontSizeScale, appThemeMode, invoicePaperSize, invoiceTitle, invoiceHeaderNotes, invoiceTerms, showInvoiceTerms, invoiceLogoBase64, logoThreshold, invoiceQrMode, invoiceQrValue, invoiceQrCaption, invoiceAccentColor, showCashierName, showPartyDetails, showItemCodes, showInvoiceBarcode, showReprintLabel, printFontScale, showStoreAddress, showStorePhone, showTaxNumber, showCommercialReg, shippingCompaniesJson, waybillPaperSize, waybillShowLogo, waybillFooterNote, whatsappShippingTemplate) " +
                            "VALUES (1, 'متجر الهجرة', '', '', '', '', '', '', 'ج.م', 'EGP', 'INV-', '', 1, 0, 0.0, 0, 0, '+20', NULL, 0, 5, 'MEDIUM', 'SYSTEM', 'THERMAL_80', 'فاتورة بيع', '', '', 0, '', 140, 'NONE', '', '', '#0F4C81', 1, 1, 0, 1, 1, 'NORMAL', 1, 1, 0, 0, '[]', 'A6', 1, '', '')"
                    )
                    db.execSQL(
                        "INSERT INTO notes (id, title, content, colorKey, isPinned, isArchived, isChecklist, checklistJson, ownerUserId, ownerName, isShared, reminderAt, createdAt, updatedAt, deletedAt) " +
                            "VALUES ('n_mig', 'ملاحظة هجرة', 'محتوى', 'DEFAULT', 0, 0, 0, '[]', 'u_mig', 'مدير الهجرة', 0, NULL, 7777777, 8888888, NULL)"
                    )
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
            })
            .build()

        val helper = FrameworkSQLiteOpenHelperFactory().create(config)
        helper.writableDatabase.close()
        helper.close()

        // Now open with Room v21 using MIGRATION_16_17..MIGRATION_20_21 — Room validates exact v21 schema!
        val roomDb = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .addMigrations(
                AppDatabase.MIGRATION_16_17,
                AppDatabase.MIGRATION_17_18,
                AppDatabase.MIGRATION_18_19,
                AppDatabase.MIGRATION_19_20,
                AppDatabase.MIGRATION_20_21,
                AppDatabase.MIGRATION_21_22,
                AppDatabase.MIGRATION_22_23,
                AppDatabase.MIGRATION_23_24,
                AppDatabase.MIGRATION_24_25
            )
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()

        try {
            val user = roomDb.userDao().getUserById("u_mig")
            assertNotNull(user)
            assertEquals(1111111L, user!!.updatedAt)
            assertNull(user.deviceId)

            val cat = roomDb.categoryDao().getAllCategories().first().first { it.id == "cat_mig" }
            assertEquals(2222222L, cat.updatedAt)

            val prod = roomDb.productDao().getProductById("p_mig")!!
            assertEquals("صنف هجرة", prod.name)
            assertEquals(15.0, prod.currentStock, 0.0001)
            assertEquals(3333333L, prod.updatedAt)

            val sri = roomDb.serviceRecipeItemDao().getAllRecipeItems().first().first { it.id == "sri_mig" }
            assertTrue("service_recipe_items.updatedAt must be backfilled > 0", sri.updatedAt > 0L)

            val cust = roomDb.customerDao().getCustomerById("c_mig")!!
            assertEquals(150.0, cust.balance, 0.001)
            assertEquals(4444444L, cust.updatedAt)

            val sup = roomDb.supplierDao().getSupplierById("s_mig")!!
            assertEquals(250.0, sup.balance, 0.001)
            assertEquals(5555555L, sup.updatedAt)

            val acc = roomDb.accountDao().getAccountById("acc_mig")!!
            assertEquals(900.0, acc.balance, 0.001)
            assertEquals(6666666L, acc.updatedAt)

            val settings = roomDb.storeSettingsDao().getSettings()!!
            assertEquals("متجر الهجرة", settings.storeName)
            assertTrue("store_settings.updatedAt must be backfilled > 0", settings.updatedAt > 0L)

            val note = roomDb.noteDao().getNoteById("n_mig")!!
            assertEquals(8888888L, note.updatedAt)
            assertNull(note.deviceId)

            // Verify sync_state initialized
            assertEquals("0", roomDb.syncDao().getStateValue(SyncStateEntity.KEY_APPLYING_REMOTE))

            // Verify triggers installed in sqlite_master
            val triggerNames = mutableSetOf<String>()
            roomDb.openHelper.readableDatabase.query("SELECT name FROM sqlite_master WHERE type='trigger'").use { c ->
                while (c.moveToNext()) triggerNames.add(c.getString(0))
            }
            for (table in SyncTriggers.TRACKED_TABLE_NAMES) {
                assertTrue("Missing ai trigger for $table", triggerNames.contains("trg_sync_${table}_ai"))
                assertTrue("Missing au trigger for $table", triggerNames.contains("trg_sync_${table}_au"))
                assertTrue("Missing ad trigger for $table", triggerNames.contains("trg_sync_${table}_ad"))
            }
        } finally {
            roomDb.close()
            dbFile.delete()
        }
    }

    // =========================================================================
    // 2. SQLite Triggers: INSERT, UPDATE (excluding balance/stock), DELETE tombstones, applyingRemote guard
    // =========================================================================
    @Test
    fun `phaseB_2_triggers_trackChanges_ignoreAggregatedColumns_recordTombstones_andRespectApplyingRemote`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryDb(context)
        try {
            db.syncDao().setDeviceId("device-alpha-01")

            // A) INSERT sets updatedAt > 0 and deviceId = 'device-alpha-01'
            val prod = ProductEntity(
                id = "p_trg_1",
                name = "ورق طباعة",
                currentStock = 20.0,
                sellPrice = 50.0,
                updatedAt = 0L,
                deviceId = null
            )
            db.productDao().insertProduct(prod)
            val insertedProd = db.productDao().getProductById("p_trg_1")!!
            assertTrue("INSERT trigger must set updatedAt > 0", insertedProd.updatedAt > 0L)
            assertEquals("device-alpha-01", insertedProd.deviceId)

            val cust = CustomerEntity(id = "c_trg_1", name = "عميل اختبار", balance = 100.0, updatedAt = 0L)
            db.customerDao().insertCustomer(cust)
            assertEquals("device-alpha-01", db.customerDao().getCustomerById("c_trg_1")!!.deviceId)

            val sup = SupplierEntity(id = "s_trg_1", name = "مورد اختبار", balance = 200.0, updatedAt = 0L)
            db.supplierDao().insertSupplier(sup)
            assertEquals("device-alpha-01", db.supplierDao().getSupplierById("s_trg_1")!!.deviceId)

            val acc = AccountEntity(id = "a_trg_1", name = "خزينة اختبار", balance = 500.0, updatedAt = 0L)
            db.accountDao().insertAccount(acc)
            assertEquals("device-alpha-01", db.accountDao().getAccountById("a_trg_1")!!.deviceId)

            // B) Set old baseline timestamps under applyingRemote = true
            val baselineTs = 1_000_000L
            db.syncDao().setApplyingRemote(true)
            val sql = db.openHelper.writableDatabase
            sql.execSQL("UPDATE products SET updatedAt = $baselineTs, deviceId = 'remote-old' WHERE id = 'p_trg_1'")
            sql.execSQL("UPDATE customers SET updatedAt = $baselineTs, deviceId = 'remote-old' WHERE id = 'c_trg_1'")
            sql.execSQL("UPDATE suppliers SET updatedAt = $baselineTs, deviceId = 'remote-old' WHERE id = 's_trg_1'")
            sql.execSQL("UPDATE accounts SET updatedAt = $baselineTs, deviceId = 'remote-old' WHERE id = 'a_trg_1'")
            db.syncDao().setApplyingRemote(false)

            // C) Updating ONLY aggregated columns must NOT bump updatedAt or deviceId
            db.productDao().adjustStock("p_trg_1", -3.0)
            db.productDao().setStock("p_trg_1", 12.0)
            val reloadedP = db.productDao().getProductById("p_trg_1")!!
            assertEquals(baselineTs, reloadedP.updatedAt)
            assertEquals("remote-old", reloadedP.deviceId)
            // Even full-row Room @Update that ONLY changes currentStock must NOT bump updatedAt
            db.productDao().updateProduct(reloadedP.copy(currentStock = 9.0))
            val afterFullUpdateStockOnly = db.productDao().getProductById("p_trg_1")!!
            assertEquals(baselineTs, afterFullUpdateStockOnly.updatedAt)
            assertEquals("remote-old", afterFullUpdateStockOnly.deviceId)

            db.customerDao().setCustomerBalance("c_trg_1", 350.0)
            assertEquals(baselineTs, db.customerDao().getCustomerById("c_trg_1")!!.updatedAt)
            db.supplierDao().updateSupplierBalance("s_trg_1", 75.0)
            assertEquals(baselineTs, db.supplierDao().getSupplierById("s_trg_1")!!.updatedAt)
            db.accountDao().adjustAccountBalance("a_trg_1", -50.0)
            assertEquals(baselineTs, db.accountDao().getAccountById("a_trg_1")!!.updatedAt)

            // D) Updating non-aggregated column MUST bump updatedAt and set deviceId
            db.productDao().updateProduct(afterFullUpdateStockOnly.copy(sellPrice = 65.0))
            val updatedPriceProd = db.productDao().getProductById("p_trg_1")!!
            assertTrue("Non-aggregated update must bump updatedAt", updatedPriceProd.updatedAt > baselineTs)
            assertEquals("device-alpha-01", updatedPriceProd.deviceId)

            val loadedCust = db.customerDao().getCustomerById("c_trg_1")!!
            db.customerDao().updateCustomer(loadedCust.copy(phone = "0123456789"))
            assertTrue(db.customerDao().getCustomerById("c_trg_1")!!.updatedAt > baselineTs)

            // E) DELETE records tombstone
            db.customerDao().deleteCustomer(db.customerDao().getCustomerById("c_trg_1")!!)
            val tombstones = db.syncDao().getAllTombstones()
            assertEquals(1, tombstones.size)
            assertEquals("customers", tombstones[0].entityType)
            assertEquals("c_trg_1", tombstones[0].entityId)
            assertEquals("device-alpha-01", tombstones[0].deviceId)
            assertTrue(tombstones[0].deletedAt > 0L)

            // F) applyingRemote = true suppresses INSERT, UPDATE, and DELETE triggers
            db.syncDao().setApplyingRemote(true)
            val remoteProd = ProductEntity(
                id = "p_remote_1",
                name = "صنف سحابي",
                updatedAt = 555_555L,
                deviceId = "device-beta-99"
            )
            db.productDao().insertProduct(remoteProd)
            val fetchedRemote = db.productDao().getProductById("p_remote_1")!!
            assertEquals(555_555L, fetchedRemote.updatedAt)
            assertEquals("device-beta-99", fetchedRemote.deviceId)

            db.productDao().updateProduct(fetchedRemote.copy(name = "صنف سحابي محدث"))
            assertEquals(555_555L, db.productDao().getProductById("p_remote_1")!!.updatedAt)

            val tombstonesBeforeRemoteDelete = db.syncDao().getAllTombstones().size
            db.productDao().deleteProduct(db.productDao().getProductById("p_remote_1")!!)
            assertEquals(tombstonesBeforeRemoteDelete, db.syncDao().getAllTombstones().size)
            db.syncDao().setApplyingRemote(false)
        } finally {
            db.close()
        }
    }

    // =========================================================================
    // 3. SyncChangeTracker
    // =========================================================================
    @Test
    fun `phaseB_3_syncChangeTracker_countsChanges_returnsOrderedIds_andRejectsInvalidTables`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryDb(context)
        try {
            val tracker = SyncChangeTracker(db)
            db.syncDao().setApplyingRemote(true)
            db.categoryDao().insertCategory(CategoryEntity(id = "c1", name = "أ", updatedAt = 100L))
            db.categoryDao().insertCategory(CategoryEntity(id = "c2", name = "ب", updatedAt = 300L))
            db.categoryDao().insertCategory(CategoryEntity(id = "c3", name = "ج", updatedAt = 200L))
            db.productDao().insertProduct(ProductEntity(id = "p1", name = "ص1", updatedAt = 250L))
            db.syncDao().setApplyingRemote(false)

            // Add a tombstone at deletedAt > 150
            db.openHelper.writableDatabase.execSQL(
                "INSERT INTO sync_tombstones (entityType, entityId, deletedAt, deviceId) VALUES ('categories', 'c_del', 400, 'dev1')"
            )

            assertEquals(4, tracker.countChangesSince(150L)) // c2(300), c3(200), p1(250), tombstone(400)
            assertEquals(listOf("c3", "c2"), tracker.getChangedRowIds("categories", 150L, 10))
            assertEquals(listOf("c3"), tracker.getChangedRowIds("categories", 150L, 1))

            var threw = false
            try {
                tracker.getChangedRowIds("sales; DROP TABLE products", 0L, 10)
            } catch (_: IllegalArgumentException) {
                threw = true
            }
            assertTrue("Untracked/invalid table name must throw IllegalArgumentException", threw)
        } finally {
            db.close()
        }
    }

    // =========================================================================
    // 4. InvoiceNumbering & Per-Device Range Isolation
    // =========================================================================
    @Test
    fun `phaseB_4_invoiceNumbering_composeFormatParse_andMultiDeviceRangeIsolation`() = runBlocking {
        // Pure math assertions
        assertEquals(1001L, InvoiceNumbering.compose(0, 1001L))
        assertEquals(0, InvoiceNumbering.deviceIndexOf(1001L))
        assertEquals(1001L, InvoiceNumbering.seqOf(1001L))
        assertEquals("1001", InvoiceNumbering.format(1001L))

        val d2Num = InvoiceNumbering.compose(2, 1001L)
        assertEquals(20_001_001L, d2Num)
        assertEquals(2, InvoiceNumbering.deviceIndexOf(d2Num))
        assertEquals(1001L, InvoiceNumbering.seqOf(d2Num))
        assertEquals("D2-1001", InvoiceNumbering.format(d2Num))

        assertEquals(1001L, InvoiceNumbering.parse("1001"))
        assertEquals(1001L, InvoiceNumbering.parse("#1001"))
        assertEquals(20_001_001L, InvoiceNumbering.parse("D2-1001"))
        assertEquals(20_001_001L, InvoiceNumbering.parse("d2-1001"))
        assertEquals(20_001_001L, InvoiceNumbering.parse("#D2-1001"))
        assertEquals(20_001_001L, InvoiceNumbering.parse("20001001"))
        assertEquals(20_001_001L, InvoiceNumbering.parse("D٢-١٠٠١")) // Arabic-Indic digits
        assertNull(InvoiceNumbering.parse("أحمد محمد"))

        // DeviceIdentity deviceIndex default & clamping
        val context = ApplicationProvider.getApplicationContext<Context>()
        val identity = DeviceIdentity(context)
        identity.deviceIndex = 0
        assertEquals(0, identity.deviceIndex)
        identity.deviceIndex = 2
        assertEquals(2, identity.deviceIndex)
        identity.deviceIndex = 0 // restore default

        // Repository multi-device range isolation on shared DB
        val db = createInMemoryDb(context)
        try {
            var activeDeviceIdx = 0
            val repo = StoreRepository(db, deviceIndexProvider = { activeDeviceIdx })
            repo.initializeCleanDatabase(seedLegacyDefaultPin = false)
            val admin = db.userDao().getAllUsersList().first()
            val prod = ProductEntity(id = "p_num_1", name = "قلم", buyPrice = 5.0, sellPrice = 10.0, currentStock = 100.0)
            repo.insertProductWithRecipe(prod, emptyList(), admin)

            // Device 0 generates traditional numbers: 1001, 5001, 8001, 2001
            activeDeviceIdx = 0
            val saleD0 = repo.createSale(
                sale = SaleEntity(customerName = "عميل نقدي", totalAmount = 10.0, finalAmount = 10.0, paidAmount = 10.0, paymentMethod = "CASH", accountId = "acc_cash"),
                items = listOf(SaleItemEntity(saleId = "", productId = prod.id, productName = prod.name, unitPrice = 10.0, buyCost = 5.0, quantity = 1.0, subtotal = 10.0)),
                currentUser = admin
            )
            assertEquals(1001L, saleD0.invoiceNumber)
            assertEquals("1001", InvoiceNumbering.format(saleD0.invoiceNumber))

            val purD0 = repo.createPurchase(
                purchase = PurchaseEntity(supplierName = "مورد عام", totalAmount = 50.0, finalAmount = 50.0, paidAmount = 50.0, paymentMethod = "CASH", accountId = "acc_cash"),
                items = listOf(PurchaseItemEntity(purchaseId = "", productId = prod.id, productName = prod.name, unitBuyPrice = 5.0, quantity = 10.0, subtotal = 50.0)),
                currentUser = admin
            )
            assertEquals(5001L, purD0.invoiceNumber)

            val ordD0 = repo.createOrder(
                order = OrderEntity(customerName = "عميل طلب", itemsTotal = 10.0, finalAmount = 10.0),
                items = listOf(OrderItemEntity(orderId = "", productId = prod.id, productName = prod.name, unitPrice = 10.0, quantity = 1.0, subtotal = 10.0)),
                currentUser = admin
            )
            assertEquals(2001L, ordD0.orderNumber)

            // Device 2 generates in its own range (20_000_001 -> "D2-1") without affecting Device 0!
            activeDeviceIdx = 2
            val saleD2 = repo.createSale(
                sale = SaleEntity(customerName = "عميل جهاز 2", totalAmount = 10.0, finalAmount = 10.0, paidAmount = 10.0, paymentMethod = "CASH", accountId = "acc_cash"),
                items = listOf(SaleItemEntity(saleId = "", productId = prod.id, productName = prod.name, unitPrice = 10.0, buyCost = 5.0, quantity = 1.0, subtotal = 10.0)),
                currentUser = admin
            )
            assertEquals(20_000_001L, saleD2.invoiceNumber)
            assertEquals("D2-1", InvoiceNumbering.format(saleD2.invoiceNumber))

            val saleD2Second = repo.createSale(
                sale = SaleEntity(customerName = "عميل جهاز 2 ثاني", totalAmount = 10.0, finalAmount = 10.0, paidAmount = 10.0, paymentMethod = "CASH", accountId = "acc_cash"),
                items = listOf(SaleItemEntity(saleId = "", productId = prod.id, productName = prod.name, unitPrice = 10.0, buyCost = 5.0, quantity = 1.0, subtotal = 10.0)),
                currentUser = admin
            )
            assertEquals(20_000_002L, saleD2Second.invoiceNumber)
            assertEquals("D2-2", InvoiceNumbering.format(saleD2Second.invoiceNumber))

            // Switch back to Device 0 -> next sale MUST still be 1002 (not 20_000_003!)
            activeDeviceIdx = 0
            val saleD0Second = repo.createSale(
                sale = SaleEntity(customerName = "عميل جهاز 0 ثاني", totalAmount = 10.0, finalAmount = 10.0, paidAmount = 10.0, paymentMethod = "CASH", accountId = "acc_cash"),
                items = listOf(SaleItemEntity(saleId = "", productId = prod.id, productName = prod.name, unitPrice = 10.0, buyCost = 5.0, quantity = 1.0, subtotal = 10.0)),
                currentUser = admin
            )
            assertEquals(1002L, saleD0Second.invoiceNumber)

            // Search using "D2-1" finds Device 2's sale!
            val searchD2 = repo.getSalesHistoryPaged("D2-1", 50).first()
            assertEquals(1, searchD2.size)
            assertEquals(saleD2.id, searchD2[0].id)

            val searchD0 = repo.getSalesHistoryPaged("#1002", 50).first()
            assertEquals(1, searchD0.size)
            assertEquals(saleD0Second.id, searchD0[0].id)
        } finally {
            db.close()
        }
    }

    // =========================================================================
    // 5. BackupHelper: Sync Metadata Round-Trip, Legacy Compatibility, & applyingRemote Guard
    // =========================================================================
    @Test
    fun `phaseB_5_backupHelper_roundTripsSyncMetadata_supportsLegacyJson_andRestoresWithApplyingRemoteGuard`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = createInMemoryDb(context)
        try {
            db.syncDao().setDeviceId("dev-source-9")
            db.syncDao().setApplyingRemote(true)
            db.categoryDao().insertCategory(CategoryEntity(id = "cat_bk", name = "تصنيف نسخ", updatedAt = 777_001L, deviceId = "dev-origin"))
            db.productDao().insertProduct(ProductEntity(id = "p_bk", name = "صنف نسخ", updatedAt = 777_002L, deviceId = "dev-origin"))
            db.customerDao().insertCustomer(CustomerEntity(id = "c_bk", name = "عميل نسخ", updatedAt = 777_003L, deviceId = "dev-origin"))
            db.accountDao().insertAccount(AccountEntity(id = "acc_cash", name = "الخزينة", updatedAt = 777_004L, deviceId = "dev-origin"))
            db.storeSettingsDao().updateSettings(StoreSettingsEntity(storeName = "متجر النسخ", updatedAt = 777_005L, deviceId = "dev-origin"))
            db.syncDao().setApplyingRemote(false)

            // Create tombstone to confirm it is NOT exported
            db.openHelper.writableDatabase.execSQL(
                "INSERT INTO sync_tombstones (entityType, entityId, deletedAt, deviceId) VALUES ('categories', 'old_del', 999, 'dev-source-9')"
            )

            val jsonStr = BackupHelper.createFullBackupJson(db)
            val root = JSONObject(jsonStr)
            assertFalse("Backup must NOT include sync_tombstones", root.has("sync_tombstones"))
            assertFalse("Backup must NOT include sync_state", root.has("sync_state"))
            assertFalse("Backup must NOT include deviceIndex", root.has("deviceIndex"))

            // Verify exported sync columns
            val productsJson = root.getJSONArray("products")
            assertEquals(777_002L, productsJson.getJSONObject(0).getLong("updatedAt"))
            assertEquals("dev-origin", productsJson.getJSONObject(0).getString("deviceId"))

            // Restore into a fresh DB with a different deviceId
            val db2 = createInMemoryDb(context)
            try {
                db2.syncDao().setDeviceId("dev-target-2")
                val outcome = BackupHelper.restoreBackupJsonWithDetails(db2, jsonStr)
                assertTrue("Restore should succeed: ${outcome.message}", outcome.success)

                // applyingRemote must be reset to '0' after restore
                assertEquals("0", db2.syncDao().getStateValue(SyncStateEntity.KEY_APPLYING_REMOTE))
                // No tombstones should be generated during restore
                assertTrue("Restore must not generate tombstones", db2.syncDao().getAllTombstones().isEmpty())

                // Original updatedAt and deviceId must be preserved (triggers suppressed during restore)
                val restoredProd = db2.productDao().getProductById("p_bk")!!
                assertEquals(777_002L, restoredProd.updatedAt)
                assertEquals("dev-origin", restoredProd.deviceId)
                assertEquals(777_003L, db2.customerDao().getCustomerById("c_bk")!!.updatedAt)
                assertEquals("dev-origin", db2.customerDao().getCustomerById("c_bk")!!.deviceId)

                // Legacy JSON compatibility: strip updatedAt & deviceId from JSON and restore again
                val legacyRoot = JSONObject(jsonStr)
                for (arrKey in listOf("categories", "products", "customers", "accounts")) {
                    val arr = legacyRoot.getJSONArray(arrKey)
                    for (i in 0 until arr.length()) {
                        arr.getJSONObject(i).remove("updatedAt")
                        arr.getJSONObject(i).remove("deviceId")
                    }
                }
                legacyRoot.getJSONObject("store_settings").remove("updatedAt")
                legacyRoot.getJSONObject("store_settings").remove("deviceId")

                val legacyOutcome = BackupHelper.restoreBackupJsonWithDetails(db2, legacyRoot.toString())
                assertTrue("Legacy backup without updatedAt/deviceId must restore cleanly", legacyOutcome.success)
                val legacyProd = db2.productDao().getProductById("p_bk")!!
                assertTrue("Legacy restore sets fallback updatedAt > 0", legacyProd.updatedAt > 0L)
                assertNull("Legacy restore sets null deviceId", legacyProd.deviceId)
                assertEquals("0", db2.syncDao().getStateValue(SyncStateEntity.KEY_APPLYING_REMOTE))
            } finally {
                db2.close()
            }
        } finally {
            db.close()
        }
    }

    // =========================================================================
    // 6. Seeded Random Invariant Tests: 0 Discrepancies Across All Operations
    // =========================================================================
    @Test
    fun `phaseB_6_seededRandomInvariantTests_zeroDiscrepanciesAcrossAllOperations`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        for (seed in listOf(20260501L, 99887766L)) {
            val db = createInMemoryDb(context)
            try {
                val repo = StoreRepository(db, deviceIndexProvider = { 0 })
                repo.initializeCleanDatabase(seedLegacyDefaultPin = false)
                val admin = db.userDao().getAllUsersList().first()
                val rng = Random(seed)

                // Seed accounts (including non-zero opening balance!), products, material, service+recipe, customers, suppliers
                val accBank = AccountEntity(id = "acc_bank", name = "بنك تجريبي", type = AccountType.BANK.name, balance = 5000.0)
                repo.insertAccount(accBank, admin)
                val accWallet = AccountEntity(id = "acc_wallet", name = "محفظة تجريبية", type = AccountType.WALLET.name, balance = 1250.50)
                repo.insertAccount(accWallet, admin)
                val accountIds = listOf("acc_cash", "acc_bank", "acc_wallet")

                // Give acc_cash initial funds via personal deposit
                repo.recordPersonalDeposit(10_000.0, "acc_cash", "تمويل افتتاحي", currentUser = admin)

                val prod1 = ProductEntity(id = "p_1", name = "صنف أ", buyPrice = 40.0, sellPrice = 75.0, currentStock = 100.0)
                val prod2 = ProductEntity(id = "p_2", name = "صنف ب", buyPrice = 15.5, sellPrice = 30.0, currentStock = 80.0)
                val mat1 = ProductEntity(id = "m_1", name = "خامة ورق", itemType = ItemType.MATERIAL.name, buyPrice = 5.0, sellPrice = 0.0, currentStock = 200.0)
                val svc1 = ProductEntity(id = "svc_1", name = "خدمة طباعة", itemType = ItemType.SERVICE.name, buyPrice = 10.0, sellPrice = 50.0, currentStock = 0.0)
                repo.insertProductWithRecipe(prod1, emptyList(), admin)
                repo.insertProductWithRecipe(prod2, emptyList(), admin)
                repo.insertProductWithRecipe(mat1, emptyList(), admin)
                repo.insertProductWithRecipe(
                    svc1,
                    listOf(ServiceRecipeItemEntity(serviceId = svc1.id, materialId = mat1.id, materialName = mat1.name, quantityPerUnit = 2.0, unit = "ورقة")),
                    admin
                )
                val stockedProductIds = listOf(prod1.id, prod2.id, mat1.id)

                val cust1 = CustomerEntity(id = "c_1", name = "عميل آجل 1", balance = 250.0)
                val cust2 = CustomerEntity(id = "c_2", name = "عميل آجل 2", balance = -80.0) // credit opening
                repo.insertCustomer(cust1, admin)
                repo.insertCustomer(cust2, admin)
                val customerIds = listOf(cust1.id, cust2.id)

                val sup1 = SupplierEntity(id = "s_1", name = "مورد 1", balance = 400.0)
                val sup2 = SupplierEntity(id = "s_2", name = "مورد 2", balance = 0.0)
                repo.insertSupplier(sup1, admin)
                repo.insertSupplier(sup2, admin)
                val supplierIds = listOf(sup1.id, sup2.id)

                val activeSales = mutableListOf<SaleEntity>()
                val activePurchases = mutableListOf<PurchaseEntity>()
                val expensesList = mutableListOf<ExpenseEntity>()
                val incomesList = mutableListOf<IncomeEntity>()

                // Execute 65 mixed random operations per seed covering EVERY balance/stock pathway
                repeat(65) { step ->
                    when (rng.nextInt(15)) {
                        0, 1 -> {
                            // Create Sale (product + service + custom job with material)
                            val cId = if (rng.nextBoolean()) customerIds[rng.nextInt(customerIds.size)] else null
                            val cName = if (cId != null) db.customerDao().getCustomerById(cId)!!.name else "عميل نقدي"
                            val accId = accountIds[rng.nextInt(accountIds.size)]
                            val saleId = UUID.randomUUID().toString()
                            val qty1 = (rng.nextInt(1, 5)).toDouble()
                            val item1 = SaleItemEntity(saleId = saleId, productId = prod1.id, productName = prod1.name, unitPrice = 75.0, buyCost = 40.0, quantity = qty1, subtotal = round2(qty1 * 75.0))
                            val itemSvc = SaleItemEntity(saleId = saleId, productId = svc1.id, productName = svc1.name, unitPrice = 50.0, buyCost = 10.0, quantity = 1.0, subtotal = 50.0, itemType = ItemType.SERVICE.name)
                            val customItemId = UUID.randomUUID().toString()
                            val itemCustom = SaleItemEntity(id = customItemId, saleId = saleId, productId = "", productName = "شغل مخصص $step", unitPrice = 100.0, buyCost = 10.0, quantity = 1.0, subtotal = 100.0, itemType = ItemType.CUSTOM_JOB.name)
                            val total = round2(item1.subtotal + itemSvc.subtotal + itemCustom.subtotal)
                            val paid = if (cId == null) total else when (rng.nextInt(3)) {
                                0 -> total
                                1 -> round2(total * 0.5)
                                else -> 0.0
                            }
                            val rem = round2(total - paid)
                            val saved = repo.createSale(
                                sale = SaleEntity(
                                    id = saleId,
                                    customerId = cId,
                                    customerName = cName,
                                    totalAmount = total,
                                    finalAmount = total,
                                    paidAmount = paid,
                                    remainingAmount = rem,
                                    paidAtSale = paid,
                                    creditAtSale = rem,
                                    paymentMethod = if (rem > 0) "CREDIT" else "CASH",
                                    accountId = accId
                                ),
                                items = listOf(item1, itemSvc, itemCustom),
                                materialsPerItem = mapOf(customItemId to listOf(CustomJobMaterialInput(mat1.id, mat1.name, 1.5, 5.0, "ورقة"))),
                                currentUser = admin
                            )
                            activeSales.add(saved)
                        }
                        2 -> {
                            // Void Sale
                            if (activeSales.isNotEmpty()) {
                                val target = activeSales.removeAt(rng.nextInt(activeSales.size))
                                if (target.status != SaleStatus.VOIDED.name) {
                                    repo.voidSale(target.id, "إلغاء اختبار عشوائي", admin)
                                }
                            }
                        }
                        3 -> {
                            // Sale Return (partial)
                            if (activeSales.isNotEmpty()) {
                                val target = activeSales.removeAt(rng.nextInt(activeSales.size))
                                val items = db.saleDao().getItemsForSaleSync(target.id)
                                val returnable = items.firstOrNull { it.itemType == ItemType.PRODUCT.name && it.quantity >= 1.0 }
                                if (returnable != null) {
                                    val refundMode = if (target.customerId != null && rng.nextBoolean()) "AUTO" else "CASH"
                                    repo.createSaleReturn(
                                        saleId = target.id,
                                        itemsToReturn = listOf(
                                            ReturnItemEntity(
                                                returnId = "",
                                                saleItemId = returnable.id,
                                                productId = returnable.productId,
                                                productName = returnable.productName,
                                                unitPrice = returnable.unitPrice,
                                                unitCost = returnable.buyCost,
                                                quantity = 1.0,
                                                subtotal = returnable.unitPrice
                                            )
                                        ),
                                        reason = "مرتجع اختبار",
                                        refundAccountId = accountIds[rng.nextInt(accountIds.size)],
                                        currentUser = admin,
                                        refundMode = refundMode
                                    )
                                }
                            }
                        }
                        4 -> {
                            // Create Purchase
                            val sId = supplierIds[rng.nextInt(supplierIds.size)]
                            val sName = db.supplierDao().getSupplierById(sId)!!.name
                            val accId = accountIds[rng.nextInt(accountIds.size)]
                            val qty = rng.nextInt(2, 10).toDouble()
                            val total = round2(qty * 16.0)
                            val paid = round2(total * listOf(0.0, 0.5, 1.0)[rng.nextInt(3)])
                            val savedP = repo.createPurchase(
                                purchase = PurchaseEntity(
                                    supplierId = sId,
                                    supplierName = sName,
                                    totalAmount = total,
                                    finalAmount = total,
                                    paidAmount = paid,
                                    remainingAmount = round2(total - paid),
                                    paymentMethod = if (paid < total) "CREDIT" else "CASH",
                                    accountId = accId
                                ),
                                items = listOf(PurchaseItemEntity(purchaseId = "", productId = prod2.id, productName = prod2.name, unitBuyPrice = 16.0, quantity = qty, subtotal = total)),
                                currentUser = admin
                            )
                            activePurchases.add(savedP)
                        }
                        5 -> {
                            // Void Purchase
                            if (activePurchases.isNotEmpty()) {
                                val target = activePurchases.removeAt(rng.nextInt(activePurchases.size))
                                repo.voidPurchase(target.id, "إلغاء شراء اختبار", admin)
                            }
                        }
                        6 -> {
                            // Customer payment / credit payout / manual balance adjustment
                            val cId = customerIds[rng.nextInt(customerIds.size)]
                            val cust = db.customerDao().getCustomerById(cId)!!
                            val accId = accountIds[rng.nextInt(accountIds.size)]
                            when (rng.nextInt(3)) {
                                0 -> repo.recordCustomerPayment(cId, round2(rng.nextDouble(10.0, 120.0)), accId, "تحصيل", admin)
                                1 -> {
                                    if (cust.balance < -5.0) {
                                        repo.payoutCustomerCredit(cId, round2(minOf(abs(cust.balance), 20.0)), accId, "رد رصيد", admin)
                                    } else {
                                        repo.adjustCustomerBalance(cId, -15.0, "خصم تسوية", admin)
                                    }
                                }
                                else -> repo.adjustCustomerBalance(cId, round2(if (rng.nextBoolean()) 25.0 else -12.5), "تسوية عميل", admin)
                            }
                        }
                        7 -> {
                            // Supplier payment
                            val sId = supplierIds[rng.nextInt(supplierIds.size)]
                            val accId = accountIds[rng.nextInt(accountIds.size)]
                            repo.recordSupplierPayment(sId, round2(rng.nextDouble(10.0, 100.0)), accId, "سداد مورد", admin)
                        }
                        8 -> {
                            // Transfer between accounts
                            val from = accountIds[rng.nextInt(accountIds.size)]
                            val to = accountIds.first { it != from }
                            repo.transferBetweenAccounts(from, to, round2(rng.nextDouble(20.0, 150.0)), "تحويل اختبار", admin)
                        }
                        9 -> {
                            // Insert or Delete Expense
                            if (expensesList.isNotEmpty() && rng.nextBoolean()) {
                                repo.deleteExpenseSafe(expensesList.removeAt(0), admin)
                            } else {
                                val exp = ExpenseEntity(
                                    category = "تشغيل $step",
                                    amount = round2(rng.nextDouble(10.0, 80.0)),
                                    accountId = accountIds[rng.nextInt(accountIds.size)],
                                    notes = "مصروف $step"
                                )
                                repo.addExpense(exp, admin)
                                expensesList.add(exp)
                            }
                        }
                        10 -> {
                            // Insert or Delete Income
                            if (incomesList.isNotEmpty() && rng.nextBoolean()) {
                                repo.deleteIncomeSafe(incomesList.removeAt(0), admin)
                            } else {
                                val inc = IncomeEntity(
                                    source = "إيراد إضافي $step",
                                    amount = round2(rng.nextDouble(15.0, 90.0)),
                                    accountId = accountIds[rng.nextInt(accountIds.size)],
                                    notes = "إيراد $step"
                                )
                                repo.addIncome(inc, admin)
                                incomesList.add(inc)
                            }
                        }
                        11 -> {
                            // Personal withdrawal / deposit
                            val accId = accountIds[rng.nextInt(accountIds.size)]
                            val amt = round2(rng.nextDouble(10.0, 70.0))
                            if (rng.nextBoolean()) {
                                repo.recordPersonalWithdrawal(amt, accId, "مسحوبات", currentUser = admin)
                            } else {
                                repo.recordPersonalDeposit(amt, accId, "إيداع", currentUser = admin)
                            }
                        }
                        12 -> {
                            // Stock adjustment via adjustProductStock OR updateProductWithRecipe stock edit
                            val pId = stockedProductIds[rng.nextInt(stockedProductIds.size)]
                            val currentP = db.productDao().getProductById(pId)!!
                            val newQty = round2((currentP.currentStock + rng.nextDouble(-3.0, 6.0)).coerceAtLeast(10.0))
                            if (rng.nextBoolean()) {
                                val movType = if (newQty >= currentP.currentStock) StockMovementType.ADJUSTMENT_INCREASE else StockMovementType.ADJUSTMENT_DECREASE
                                repo.adjustProductStock(pId, newQty, "تعديل يدوي", movType, admin)
                            } else {
                                repo.updateProductWithRecipe(currentP.copy(currentStock = newQty, sellPrice = currentP.sellPrice), emptyList(), admin)
                            }
                        }
                        13 -> {
                            // Inventory Count
                            val pCurrent = db.productDao().getProductById(prod2.id)!!
                            val actual = round2((pCurrent.currentStock + rng.nextDouble(-2.0, 4.0)).coerceAtLeast(5.0))
                            repo.approveInventoryCount(
                                adjustments = mapOf(pCurrent.id to actual),
                                title = "جرد $step",
                                notes = "جرد اختبار",
                                currentUser = admin
                            )
                        }
                        else -> {
                            // Create Online Order & Deliver it (converts to Sale + deducts stock + posts account/customer ledger)
                            val cId = customerIds[rng.nextInt(customerIds.size)]
                            val cObj = db.customerDao().getCustomerById(cId)!!
                            val ordId = UUID.randomUUID().toString()
                            val order = repo.createOrder(
                                order = OrderEntity(
                                    id = ordId,
                                    customerId = cObj.id,
                                    customerName = cObj.name,
                                    customerPhone = "010000000",
                                    itemsTotal = 75.0,
                                    finalAmount = 75.0,
                                    paymentMethod = if (rng.nextBoolean()) "CASH" else "CREDIT"
                                ),
                                items = listOf(
                                    OrderItemEntity(
                                        orderId = ordId,
                                        productId = prod1.id,
                                        productName = prod1.name,
                                        unitPrice = 75.0,
                                        buyCost = 40.0,
                                        quantity = 1.0,
                                        subtotal = 75.0
                                    )
                                ),
                                currentUser = admin
                            )
                            repo.updateOrderStatus(order.id, OrderStatus.DELIVERED, admin)
                        }
                    }
                }

                // After 65 mixed random operations, IntegrityChecker MUST report ZERO discrepancies!
                val discrepancies = IntegrityChecker(db).checkAll()
                assertTrue(
                    "Seed $seed produced unexpected integrity discrepancies:\n${IntegrityChecker.formatReportAr(discrepancies)}",
                    discrepancies.isEmpty()
                )
            } finally {
                db.close()
            }
        }
    }

    // =========================================================================
    // 7. BackupScreen UI Test: IntegrityChecker Card, Copy Report, Admin-Only Reconcile + PIN + Backup
    // =========================================================================
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `phaseB_7_backupScreen_integrityCheckerCard_checkCopyAndAdminPinReconciliation`() = runComposeUiTest {
        val app = ApplicationProvider.getApplicationContext<MatgariApp>()
        val adminPin = "4321"
        val salt = SecurityUtils.generateSalt()
        val hash = SecurityUtils.hashPin(adminPin, salt)
        val adminUser = UserEntity(
            id = "admin_integrity_test",
            username = "admin_int",
            pinHash = hash,
            pinSalt = salt,
            fullName = "مدير الفحص",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            isActive = true
        )

        runBlocking {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                app.database.clearAllTables()
            }
            app.repository.initializeCleanDatabase(seedLegacyDefaultPin = false)
            app.database.userDao().insertUser(adminUser)
            app.authManager.syncInitialSecurityState()

            // Inject 3 artificial discrepancies via direct SQL (simulating legacy pre-ledger data)
            app.database.customerDao().insertCustomer(
                CustomerEntity(id = "c_disc", name = "عميل فرق قديم", balance = 320.0)
            )
            app.database.productDao().insertProduct(
                ProductEntity(id = "p_disc", name = "صنف فرق قديم", currentStock = 14.0, buyPrice = 10.0, sellPrice = 20.0)
            )
            app.database.openHelper.writableDatabase.execSQL(
                "UPDATE accounts SET balance = balance + 150.0 WHERE id = 'acc_cash'"
            )
        }

        val vm = MainViewModel(app)
        vm.authManager.setCurrentUserForTesting(adminUser)

        setContent {
            MatgariTheme {
                BackupScreen(viewModel = vm, onBack = {})
            }
        }

        waitForIdle()

        // Scroll to the Balance Integrity Checker button and click "فحص الآن"
        onNode(hasTestTag("backup_screen")).performScrollToNode(hasTestTag("integrity_check_card"))
        onNode(hasTestTag("integrity_check_card")).assertExists()
        onNode(hasTestTag("backup_screen")).performScrollToNode(hasTestTag("integrity_check_now_btn"))
        onNode(hasTestTag("integrity_check_now_btn")).performClick()
        waitUntil(timeoutMillis = 5_000L) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            vm.integrityCheckState.value.hasChecked && !vm.integrityCheckState.value.isChecking
        }
        waitForIdle()

        // Verify discrepancy list, old-data note, copy button, and Admin-only reconcile button
        onNode(hasTestTag("backup_screen")).performTouchInput { swipeUp() }
        waitForIdle()
        onNode(hasTestTag("integrity_old_data_note")).assertExists()
        onNode(hasText(IntegrityChecker.OLD_DATA_EXPLANATION_AR, substring = true)).assertExists()
        onNode(hasTestTag("integrity_discrepancies_list")).assertExists()

        // Click "نسخ التقرير" and verify clipboard contents
        onNode(hasTestTag("backup_screen")).performTouchInput { swipeUp() }
        waitForIdle()
        onNode(hasTestTag("integrity_copy_report_btn")).performClick()
        waitForIdle()
        val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clipText = clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
        assertTrue("Copied report should mention عميل فرق قديم. Actual: '$clipText'", clipText.contains("عميل فرق قديم"))
        assertTrue("Copied report should include old data note", clipText.contains(IntegrityChecker.OLD_DATA_EXPLANATION_AR))

        // Record stored balances before reconciliation — they MUST NOT change!
        val custBalanceBefore = runBlocking { app.database.customerDao().getCustomerById("c_disc")!!.balance }
        val accBalanceBefore = runBlocking { app.database.accountDao().getAccountById("acc_cash")!!.balance }
        val prodStockBefore = runBlocking { app.database.productDao().getProductById("p_disc")!!.currentStock }

        // Open Admin-only "تسوية الفروق" preview & PIN dialog
        onNode(hasTestTag("integrity_reconcile_btn")).performClick()
        waitForIdle()
        onNode(hasTestTag("integrity_reconcile_dialog")).assertExists()
        onNode(hasText("عدد قيود التسوية", substring = true)).assertExists()

        // Enter Admin PIN and confirm
        onNode(hasTestTag("integrity_reconcile_pin_input")).performTextInput(adminPin)
        onNode(hasTestTag("integrity_reconcile_confirm_btn")).performClick()
        waitUntil(timeoutMillis = 5_000L) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            !vm.integrityCheckState.value.isReconciling && vm.integrityCheckState.value.discrepancies.isEmpty()
        }
        waitForIdle()

        // Verify "سليم ✓" badge is shown after reconciliation
        onNode(hasTestTag("backup_screen")).performScrollToNode(hasTestTag("integrity_check_ok_badge"))
        onNode(hasTestTag("integrity_check_ok_badge")).assertExists()
        onNode(hasText("سليم ✓")).assertExists()

        // Verify stored balances & stock did NOT change, ADJUSTMENT entries exist, and AuditLog recorded
        runBlocking {
            assertEquals(custBalanceBefore, app.database.customerDao().getCustomerById("c_disc")!!.balance, 0.001)
            assertEquals(accBalanceBefore, app.database.accountDao().getAccountById("acc_cash")!!.balance, 0.001)
            assertEquals(prodStockBefore, app.database.productDao().getProductById("p_disc")!!.currentStock, 0.0001)

            val custLedger = app.database.customerLedgerDao().getLedgerForCustomerSync("c_disc")
            assertTrue(custLedger.any { it.type == CustomerLedgerType.ADJUSTMENT.name && it.notes == IntegrityChecker.SYNC_ADJUSTMENT_NOTE })

            val accTx = app.database.accountDao().getAllTransactions().first().filter { it.accountId == "acc_cash" && it.type == TransactionType.ADJUSTMENT.name }
            assertTrue(accTx.any { it.notes == IntegrityChecker.SYNC_ADJUSTMENT_NOTE })

            val stockMov = app.database.stockMovementDao().getAllMovements().first().filter { it.productId == "p_disc" }
            assertTrue(stockMov.any { it.notes == IntegrityChecker.SYNC_ADJUSTMENT_NOTE })

            val auditLogs = app.database.auditLogDao().getAllLogs().first()
            assertTrue(auditLogs.any { it.action == "تسوية فروق سلامة الأرصدة" })

            assertTrue("IntegrityChecker must now return 0 discrepancies", IntegrityChecker(app.database).checkAll().isEmpty())
        }

        // Verify non-admin user does NOT see the "تسوية الفروق" button even if discrepancies exist
        val salesUser = UserEntity(
            id = "sales_int_test",
            username = "sales_int",
            fullName = "بائع",
            role = UserRole.SALES.name,
            isActive = true
        )
        runBlocking {
            app.database.openHelper.writableDatabase.execSQL("UPDATE customers SET balance = balance + 50.0 WHERE id = 'c_disc'")
        }
        vm.authManager.setCurrentUserForTesting(salesUser)
        vm.runIntegrityCheck()
        waitUntil(timeoutMillis = 5_000L) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            vm.integrityCheckState.value.discrepancies.isNotEmpty()
        }
        waitForIdle()
        onNode(hasTestTag("integrity_reconcile_btn")).assertDoesNotExist()
    }
}
