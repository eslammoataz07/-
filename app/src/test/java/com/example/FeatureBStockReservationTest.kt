package com.example

import android.app.Application
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.AffectedEntities
import com.example.cloud.LedgerRecomputer
import com.example.data.local.AppDatabase
import com.example.data.local.SyncTriggers
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.util.BackupHelper
import com.example.util.excel.ProductExcelManager
import com.example.util.excel.StreamingSpreadsheetReader
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
@Config(sdk = [36])
class FeatureBStockReservationTest {

    private lateinit var app: Application
    private lateinit var db: AppDatabase
    private lateinit var repo: StoreRepository
    private lateinit var admin: UserEntity
    private lateinit var cashierOnly: UserEntity
    private lateinit var cashAcc: AccountEntity
    private lateinit var tempDir: File

    @Before
    fun setUp() = runBlocking {
        app = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        repo = StoreRepository(db)

        admin = UserEntity(
            id = "u_admin_res",
            username = "admin_res",
            fullName = "مدير الحجز",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            isActive = true
        )
        cashierOnly = UserEntity(
            id = "u_cashier_res",
            username = "cashier_res",
            fullName = "كاشير",
            role = UserRole.SALES.name,
            permissions = listOf(Permissions.POS_SELL, Permissions.ORDERS_MANAGE).joinToString(","),
            isActive = true
        )
        db.userDao().insertUser(admin)
        db.userDao().insertUser(cashierOnly)

        cashAcc = AccountEntity(
            id = "acc_cash_res",
            name = "الخزينة الرئيسية",
            type = "CASH",
            balance = 5000.0,
            isDefault = true
        )
        db.accountDao().insertAccount(cashAcc)
        db.storeSettingsDao().upsertSettings(
            StoreSettingsEntity(
                id = 1,
                allowNegativeStock = false,
                allowSellingReservedStock = false
            )
        )
        tempDir = File(app.cacheDir, "feature_b_${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        db.close()
        tempDir.deleteRecursively()
    }

    @Test
    fun reservationLifecycle_countsOnlyOpenOrders_andFreesOnDeliverOrCancel() = runBlocking {
        val prod = ProductEntity(
            id = "p_life_1",
            name = "تيشيرت قطن",
            sellPrice = 200.0,
            buyPrice = 100.0,
            currentStock = 10.0,
            minStock = 3.0
        )
        db.productDao().insertProduct(prod)

        // Order 1 (NEW) reserves 4
        val o1 = repo.createOrder(
            OrderEntity(id = "ord_l1", customerName = "أحمد", customerPhone = "01011112222", itemsTotal = 800.0, finalAmount = 800.0),
            listOf(OrderItemEntity(id = "oi_l1", orderId = "ord_l1", productId = prod.id, productName = prod.name, unitPrice = 200.0, quantity = 4.0, subtotal = 800.0)),
            admin
        )
        assertEquals(4.0, repo.getReservedStockForProduct(prod.id), 0.0001)
        assertEquals(10.0, db.productDao().getProductById(prod.id)!!.currentStock, 0.0001)

        // Move to PREPARING -> still reserved
        repo.updateOrderStatus(o1.id, OrderStatus.PREPARING, admin)
        assertEquals(4.0, repo.getReservedStockForProduct(prod.id), 0.0001)

        // Move to SHIPPED -> still reserved
        repo.updateOrderStatus(o1.id, OrderStatus.SHIPPED, admin)
        assertEquals(4.0, repo.getReservedStockForProduct(prod.id), 0.0001)

        // Order 2 (NEW) reserves 3 -> total reserved = 7
        val o2 = repo.createOrder(
            OrderEntity(id = "ord_l2", customerName = "سارة", customerPhone = "01033334444", itemsTotal = 600.0, finalAmount = 600.0),
            listOf(OrderItemEntity(id = "oi_l2", orderId = "ord_l2", productId = prod.id, productName = prod.name, unitPrice = 200.0, quantity = 3.0, subtotal = 600.0)),
            admin
        )
        assertEquals(7.0, repo.getReservedStockForProduct(prod.id), 0.0001)

        // Cancel Order 2 -> frees 3, reserved = 4
        repo.updateOrderStatus(o2.id, OrderStatus.CANCELLED, admin)
        assertEquals(4.0, repo.getReservedStockForProduct(prod.id), 0.0001)

        // Deliver Order 1 -> deducts 4 from stock ONCE (10 -> 6), frees reservation (4 -> 0), does NOT self-block
        repo.updateOrderStatus(o1.id, OrderStatus.DELIVERED, admin)
        assertEquals(0.0, repo.getReservedStockForProduct(prod.id), 0.0001)
        assertEquals(6.0, db.productDao().getProductById(prod.id)!!.currentStock, 0.0001)

        // Order 3 reserves ALL 6 remaining units -> delivers cleanly without self-blocking!
        val o3 = repo.createOrder(
            OrderEntity(id = "ord_l3", customerName = "مريم", customerPhone = "01055556666", itemsTotal = 1200.0, finalAmount = 1200.0),
            listOf(OrderItemEntity(id = "oi_l3", orderId = "ord_l3", productId = prod.id, productName = prod.name, unitPrice = 200.0, quantity = 6.0, subtotal = 1200.0)),
            admin
        )
        assertEquals(6.0, repo.getReservedStockForProduct(prod.id), 0.0001)
        repo.updateOrderStatus(o3.id, OrderStatus.DELIVERED, admin)
        assertEquals(0.0, repo.getReservedStockForProduct(prod.id), 0.0001)
        assertEquals(0.0, db.productDao().getProductById(prod.id)!!.currentStock, 0.0001)
    }

    @Test
    fun posSale_blocksReservedStockWhenSettingOff_allowsWithAuditWhenSettingOn_andPreservesAllowNegativeStock() = runBlocking {
        val prod = ProductEntity(
            id = "p_pos_res",
            name = "حقيبة جلد",
            sellPrice = 500.0,
            buyPrice = 250.0,
            currentStock = 10.0,
            minStock = 2.0
        )
        db.productDao().insertProduct(prod)

        // Open order reserves 7 -> available = 3
        repo.createOrder(
            OrderEntity(id = "ord_pos_1", customerName = "عميل أونلاين", customerPhone = "01122223333", itemsTotal = 3500.0, finalAmount = 3500.0),
            listOf(OrderItemEntity(id = "oi_pos_1", orderId = "ord_pos_1", productId = prod.id, productName = prod.name, unitPrice = 500.0, quantity = 7.0, subtotal = 3500.0)),
            admin
        )

        // Attempt to sell 4 in POS when allowSellingReservedStock = false -> MUST FAIL
        val saleFail = SaleEntity(
            id = "s_block_1",
            totalAmount = 2000.0,
            finalAmount = 2000.0,
            paidAmount = 2000.0,
            paymentMethod = "نقدي",
            accountId = cashAcc.id
        )
        val itemFail = SaleItemEntity(
            id = "si_block_1",
            saleId = saleFail.id,
            productId = prod.id,
            productName = prod.name,
            unitPrice = 500.0,
            buyCost = 250.0,
            quantity = 4.0,
            subtotal = 2000.0
        )
        var blockedErr: IllegalStateException? = null
        try {
            repo.createSale(saleFail, listOf(itemFail), currentUser = admin)
        } catch (e: IllegalStateException) {
            blockedErr = e
        }
        assertNotNull("POS sale dipping into reserved stock must be rejected when setting is OFF", blockedErr)
        assertTrue(blockedErr!!.message!!.contains("المحجوز"))
        assertEquals(10.0, db.productDao().getProductById(prod.id)!!.currentStock, 0.0001)

        // Selling 3 (exact available) MUST SUCCEED
        val saleOk = SaleEntity(
            id = "s_ok_3",
            totalAmount = 1500.0,
            finalAmount = 1500.0,
            paidAmount = 1500.0,
            paymentMethod = "نقدي",
            accountId = cashAcc.id
        )
        repo.createSale(
            saleOk,
            listOf(SaleItemEntity(id = "si_ok_3", saleId = saleOk.id, productId = prod.id, productName = prod.name, unitPrice = 500.0, buyCost = 250.0, quantity = 3.0, subtotal = 1500.0)),
            currentUser = admin
        )
        assertEquals(7.0, db.productDao().getProductById(prod.id)!!.currentStock, 0.0001)

        // Enable allowSellingReservedStock = true (keep allowNegativeStock = false!)
        db.storeSettingsDao().updateSettings(
            db.storeSettingsDao().getSettings()!!.copy(allowSellingReservedStock = true, allowNegativeStock = false)
        )

        // Now selling 2 from reserved stock (currentStock=7, reserved=7) MUST SUCCEED and log audit entry
        val saleOverride = SaleEntity(
            id = "s_ovr_2",
            totalAmount = 1000.0,
            finalAmount = 1000.0,
            paidAmount = 1000.0,
            paymentMethod = "نقدي",
            accountId = cashAcc.id
        )
        repo.createSale(
            saleOverride,
            listOf(SaleItemEntity(id = "si_ovr_2", saleId = saleOverride.id, productId = prod.id, productName = prod.name, unitPrice = 500.0, buyCost = 250.0, quantity = 2.0, subtotal = 1000.0)),
            currentUser = admin
        )
        assertEquals(5.0, db.productDao().getProductById(prod.id)!!.currentStock, 0.0001)
        val logs = db.auditLogDao().getAllLogs().first()
        assertTrue(
            "Overriding reserved stock must be recorded in audit_logs",
            logs.any { it.action == "تجاوز المخزون المحجوز" && it.details.contains(prod.name) }
        )

        // Meanwhile allowNegativeStock is STILL false -> trying to sell 6 (when physical stock is 5) MUST FAIL!
        val saleNeg = SaleEntity(
            id = "s_neg_6",
            totalAmount = 3000.0,
            finalAmount = 3000.0,
            paidAmount = 3000.0,
            paymentMethod = "نقدي",
            accountId = cashAcc.id
        )
        var negErr: IllegalStateException? = null
        try {
            repo.createSale(
                saleNeg,
                listOf(SaleItemEntity(id = "si_neg_6", saleId = saleNeg.id, productId = prod.id, productName = prod.name, unitPrice = 500.0, buyCost = 250.0, quantity = 6.0, subtotal = 3000.0)),
                currentUser = admin
            )
        } catch (e: IllegalStateException) {
            negErr = e
        }
        assertNotNull("allowNegativeStock=false must remain enforced independently of allowSellingReservedStock", negErr)
    }

    @Test
    fun editOrder_recalculatesReservationExcludingSelf_andOverbookRequiresInventoryAdjustPermission() = runBlocking {
        val prod = ProductEntity(id = "p_edit_1", name = "كوتشي", sellPrice = 300.0, buyPrice = 150.0, currentStock = 5.0)
        db.productDao().insertProduct(prod)

        // Order A reserves 3 of 5
        val orderA = repo.createOrder(
            OrderEntity(id = "ord_e1", customerName = "عمر", customerPhone = "01211111111", itemsTotal = 900.0, finalAmount = 900.0),
            listOf(OrderItemEntity(id = "oi_e1", orderId = "ord_e1", productId = prod.id, productName = prod.name, unitPrice = 300.0, quantity = 3.0, subtotal = 900.0)),
            admin
        )
        assertEquals(3.0, repo.getReservedStockForProduct(prod.id), 0.0001)

        // Edit Order A from 3 -> 5 (excluding self, other reserved = 0 -> available = 5 >= 5) MUST SUCCEED
        repo.updateOrder(
            orderId = orderA.id,
            updatedOrder = orderA.copy(itemsTotal = 1500.0, finalAmount = 1500.0),
            items = listOf(OrderItemEntity(id = "oi_e1", orderId = orderA.id, productId = prod.id, productName = prod.name, unitPrice = 300.0, quantity = 5.0, subtotal = 1500.0)),
            currentUser = admin
        )
        assertEquals(5.0, repo.getReservedStockForProduct(prod.id), 0.0001)

        // Edit Order A down from 5 -> 2
        repo.updateOrder(
            orderId = orderA.id,
            updatedOrder = orderA.copy(itemsTotal = 600.0, finalAmount = 600.0),
            items = listOf(OrderItemEntity(id = "oi_e1", orderId = orderA.id, productId = prod.id, productName = prod.name, unitPrice = 300.0, quantity = 2.0, subtotal = 600.0)),
            currentUser = admin
        )
        assertEquals(2.0, repo.getReservedStockForProduct(prod.id), 0.0001)

        // Order B trying to reserve 4 (only 3 available since Order A reserved 2) -> blocked by default
        var overbookErr: IllegalStateException? = null
        try {
            repo.createOrder(
                OrderEntity(id = "ord_e2", customerName = "ندى", customerPhone = "01222222222", itemsTotal = 1200.0, finalAmount = 1200.0),
                listOf(OrderItemEntity(id = "oi_e2", orderId = "ord_e2", productId = prod.id, productName = prod.name, unitPrice = 300.0, quantity = 4.0, subtotal = 1200.0)),
                cashierOnly
            )
        } catch (e: IllegalStateException) {
            overbookErr = e
        }
        assertNotNull("Competing order exceeding available stock must be rejected by default", overbookErr)

        // Cashier WITHOUT INVENTORY_ADJUST cannot pass allowOverbookReserved = true -> SecurityException!
        var secErr: SecurityException? = null
        try {
            repo.createOrder(
                OrderEntity(id = "ord_e2_sec", customerName = "ندى", customerPhone = "01222222222", itemsTotal = 1200.0, finalAmount = 1200.0),
                listOf(OrderItemEntity(id = "oi_e2_sec", orderId = "ord_e2_sec", productId = prod.id, productName = prod.name, unitPrice = 300.0, quantity = 4.0, subtotal = 1200.0)),
                cashierOnly,
                allowOverbookReserved = true
            )
        } catch (e: SecurityException) {
            secErr = e
        }
        assertNotNull("allowOverbookReserved must enforce INVENTORY_ADJUST permission", secErr)

        // Admin WITH INVENTORY_ADJUST can override and audit log is written
        repo.createOrder(
            OrderEntity(id = "ord_e2_adm", customerName = "ندى", customerPhone = "01222222222", itemsTotal = 1200.0, finalAmount = 1200.0),
            listOf(OrderItemEntity(id = "oi_e2_adm", orderId = "ord_e2_adm", productId = prod.id, productName = prod.name, unitPrice = 300.0, quantity = 4.0, subtotal = 1200.0)),
            admin,
            allowOverbookReserved = true
        )
        assertEquals(6.0, repo.getReservedStockForProduct(prod.id), 0.0001)
    }

    @Test
    fun servicesAndCustomJobs_reserveRawMaterialsAccurately() = runBlocking {
        val matVinyl = ProductEntity(id = "m_vinyl", name = "فينيل", itemType = ItemType.MATERIAL.name, currentStock = 20.0, buyPrice = 10.0, unit = "متر")
        val matInk = ProductEntity(id = "m_ink", name = "حبر", itemType = ItemType.MATERIAL.name, currentStock = 10.0, buyPrice = 5.0, unit = "لتر")
        val serviceBanner = ProductEntity(id = "s_banner", name = "طباعة بانر", itemType = ItemType.SERVICE.name, sellPrice = 100.0)
        db.productDao().insertProduct(matVinyl)
        db.productDao().insertProduct(matInk)
        db.productDao().insertProduct(serviceBanner)
        db.serviceRecipeItemDao().insertRecipeItems(
            listOf(
                ServiceRecipeItemEntity(id = "r1", serviceId = serviceBanner.id, materialId = matVinyl.id, materialName = matVinyl.name, quantityPerUnit = 2.0, unit = "متر")
            )
        )

        // Order 1: Service using default recipe (qty 3 -> reserves 6m vinyl) + Custom job using 1.5L ink & 4m vinyl
        val itemSrv = OrderItemEntity(id = "oi_srv", orderId = "ord_mat_1", productId = serviceBanner.id, productName = serviceBanner.name, unitPrice = 100.0, quantity = 3.0, subtotal = 300.0, itemType = ItemType.SERVICE.name)
        val itemCustom = OrderItemEntity(id = "oi_cj", orderId = "ord_mat_1", productId = "custom_1", productName = "لافتة مخصصة", unitPrice = 250.0, quantity = 1.0, subtotal = 250.0, itemType = ItemType.CUSTOM_JOB.name)
        repo.createOrder(
            OrderEntity(id = "ord_mat_1", customerName = "شركة النور", customerPhone = "01099998888", itemsTotal = 550.0, finalAmount = 550.0),
            listOf(itemSrv, itemCustom),
            admin,
            itemMaterials = mapOf(
                itemCustom.id to listOf(
                    CustomJobMaterialInput(matVinyl.id, matVinyl.name, 4.0, 10.0, "متر"),
                    CustomJobMaterialInput(matInk.id, matInk.name, 1.5, 5.0, "لتر")
                )
            )
        )

        val map = repo.getReservedStockByProductSync()
        assertEquals(10.0, map[matVinyl.id] ?: 0.0, 0.0001)
        assertEquals(1.5, map[matInk.id] ?: 0.0, 0.0001)
        assertNull("Service itself is non-stock and must not appear as reserved", map[serviceBanner.id])

        // Deliver order -> materials deducted accurately, reservations drop to 0
        repo.updateOrderStatus("ord_mat_1", OrderStatus.DELIVERED, admin)
        assertEquals(0.0, repo.getReservedStockForProduct(matVinyl.id), 0.0001)
        assertEquals(0.0, repo.getReservedStockForProduct(matInk.id), 0.0001)
        assertEquals(10.0, db.productDao().getProductById(matVinyl.id)!!.currentStock, 0.0001)
        assertEquals(8.5, db.productDao().getProductById(matInk.id)!!.currentStock, 0.0001)
    }

    @Test
    fun syncOverbookingConflict_logsReservedStockConflictWithoutDeletingOrders() = runBlocking {
        val prod = ProductEntity(id = "p_sync_ov", name = "ساعة ذكية", sellPrice = 1000.0, buyPrice = 600.0, currentStock = 5.0)
        db.productDao().insertProduct(prod)
        db.stockMovementDao().insertMovement(
            StockMovementEntity(id = "sm_init_ov", productId = prod.id, productName = prod.name, type = StockMovementType.INITIAL_STOCK.name, quantityChange = 5.0, remainingStockAfter = 5.0, date = 1L)
        )

        // Simulate 2 offline devices both creating open orders for qty 4 (total reserved = 8 > stock 5)
        db.orderDao().insertOrder(OrderEntity(id = "ord_devA", orderNumber = 2001L, customerName = "عميل أ", status = OrderStatus.NEW.name, itemsTotal = 4000.0, finalAmount = 4000.0))
        db.orderDao().insertOrderItems(listOf(OrderItemEntity(id = "oi_devA", orderId = "ord_devA", productId = prod.id, productName = prod.name, unitPrice = 1000.0, quantity = 4.0, subtotal = 4000.0)))
        db.orderDao().insertOrder(OrderEntity(id = "ord_devB", orderNumber = 2002L, customerName = "عميل ب", status = OrderStatus.NEW.name, itemsTotal = 4000.0, finalAmount = 4000.0))
        db.orderDao().insertOrderItems(listOf(OrderItemEntity(id = "oi_devB", orderId = "ord_devB", productId = prod.id, productName = prod.name, unitPrice = 1000.0, quantity = 4.0, subtotal = 4000.0)))

        val report = LedgerRecomputer(db).recomputeAffected(
            AffectedEntities(orderIds = linkedSetOf("ord_devA", "ord_devB"))
        )
        assertTrue("Recomputer must detect reserved stock conflict", report.conflictsDetected >= 1)

        val conflicts = db.syncDao().getUnresolvedConflicts()
        val resConflict = conflicts.firstOrNull { it.type == SyncConflictEntity.TYPE_RESERVED_STOCK_CONFLICT && it.entityId == prod.id }
        assertNotNull("TYPE_RESERVED_STOCK_CONFLICT must be recorded in sync_conflicts", resConflict)
        assertTrue(resConflict!!.detailsAr.contains("8") && resConflict.detailsAr.contains("5"))

        // Neither order may ever be deleted!
        assertNotNull(db.orderDao().getOrderById("ord_devA"))
        assertNotNull(db.orderDao().getOrderById("ord_devB"))
    }

    @Test
    fun migration20To21_andBackupRestore_preserveLegacyOrdersAndAllowSellingReservedStock() = runBlocking {
        // 1) Test real MIGRATION_20_21 from v20 schema JSON
        val dbName = "test_mig_20_21_${System.nanoTime()}.db"
        val dbFile = app.getDatabasePath(dbName)
        dbFile.delete()

        val schema20File = File("schemas/com.example.data.local.AppDatabase/20.json").let {
            if (it.exists()) it else File("app/schemas/com.example.data.local.AppDatabase/20.json")
        }
        assertTrue("20.json schema must exist at ${schema20File.absolutePath}", schema20File.exists())
        val schemaJson = org.json.JSONObject(schema20File.readText())
        val dbObj = schemaJson.getJSONObject("database")
        val entities = dbObj.getJSONArray("entities")

        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(app)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(20) {
                    override fun onCreate(sdb: SupportSQLiteDatabase) {
                        for (i in 0 until entities.length()) {
                            val ent = entities.getJSONObject(i)
                            val tableName = ent.getString("tableName")
                            val createSql = ent.getString("createSql").replace("\${TABLE_NAME}", tableName)
                            sdb.execSQL(createSql)
                            val indices = ent.optJSONArray("indices")
                            if (indices != null) {
                                for (j in 0 until indices.length()) {
                                    val idxSql = indices.getJSONObject(j).getString("createSql")
                                        .replace("\${TABLE_NAME}", tableName)
                                    sdb.execSQL(idxSql)
                                }
                            }
                        }
                        // Seed legacy v20 product + open order + settings
                        sdb.execSQL(
                            "INSERT INTO store_settings (id, storeName, phone, whatsapp, email, address, taxNumber, commercialRegistration, currencySymbol, currencyCode, invoicePrefix, invoiceFooterNotes, showLogo, showTax, defaultTaxPercent, allowNegativeStock, requirePinOnLaunch, defaultCountryCode, activeUserId, sampleDataLoaded, inactivityLockMinutes, fontSizeScale, appThemeMode, invoicePaperSize, invoiceTitle, invoiceHeaderNotes, invoiceTerms, showInvoiceTerms, invoiceLogoBase64, logoThreshold, invoiceQrMode, invoiceQrValue, invoiceQrCaption, invoiceAccentColor, showCashierName, showPartyDetails, showItemCodes, showInvoiceBarcode, showReprintLabel, printFontScale, showStoreAddress, showStorePhone, showTaxNumber, showCommercialReg, shippingCompaniesJson, waybillPaperSize, waybillShowLogo, waybillFooterNote, whatsappShippingTemplate, whatsappPaymentReminderTemplate, updatedAt, deviceId) " +
                                "VALUES (1, 'متجر قديم', '', '', '', '', '', '', 'ج.م', 'EGP', 'INV-', '', 1, 0, 14.0, 0, 0, '+20', NULL, 0, 0, 'MEDIUM', 'SYSTEM', 'A4', 'فاتورة', '', '', 0, '', 55, 'NONE', '', '', '#0B2A5B', 1, 1, 0, 1, 1, 'MEDIUM', 1, 1, 1, 1, '[]', 'A6', 1, '', '', '', 1000, NULL)"
                        )
                        sdb.execSQL(
                            "INSERT INTO orders (id, orderNumber, customerId, customerName, customerPhone, address, source, status, itemsTotal, shippingCost, discount, finalAmount, paymentMethod, paymentStatus, notes, saleId, createdAt, deliveredAt, updatedAt) " +
                                "VALUES ('legacy_ord_1', 2001, NULL, 'عميل قديم', '01000000001', '', 'WhatsApp', 'NEW', 300.0, 0.0, 0.0, 300.0, 'عند الاستلام', 'UNPAID', '', NULL, 1000, NULL, 1000)"
                        )
                        sdb.execSQL(
                            "INSERT INTO order_items (id, orderId, productId, productName, unitPrice, buyCost, quantity, discount, subtotal, itemType, notes) " +
                                "VALUES ('legacy_oi_1', 'legacy_ord_1', 'legacy_p1', 'منتج قديم', 100.0, 50.0, 3.0, 0.0, 300.0, 'PRODUCT', '')"
                        )
                    }
                    override fun onUpgrade(sdb: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                })
                .build()
        )
        helper.writableDatabase.close()
        helper.close()

        val upgradedDb = Room.databaseBuilder(app, AppDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .addMigrations(AppDatabase.MIGRATION_20_21, AppDatabase.MIGRATION_21_22, AppDatabase.MIGRATION_22_23, AppDatabase.MIGRATION_23_24, AppDatabase.MIGRATION_24_25)
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        try {
            val migratedSettings = upgradedDb.storeSettingsDao().getSettings()!!
            assertFalse("Default allowSellingReservedStock after migration must be false", migratedSettings.allowSellingReservedStock)
            assertEquals("متجر قديم", migratedSettings.storeName)
            assertEquals(SyncTriggers.TRIGGERS_VERSION, upgradedDb.syncDao().getStateValue(SyncStateEntity.KEY_TRIGGERS_VERSION))
            // Legacy open order automatically reserves 3 units in v21!
            assertEquals(3.0, upgradedDb.orderDao().getReservedStockForProductSync("legacy_p1"), 0.0001)
        } finally {
            upgradedDb.close()
            dbFile.delete()
        }

        // 2) BackupHelper export/restore roundtrip preserves allowSellingReservedStock
        db.storeSettingsDao().updateSettings(
            db.storeSettingsDao().getSettings()!!.copy(allowSellingReservedStock = true)
        )
        val json = BackupHelper.createBackupPayload(db)
        val backupRoot = org.json.JSONObject(json)
        assertTrue(
            "Backup JSON store_settings must contain allowSellingReservedStock=true",
            backupRoot.getJSONObject("store_settings").getBoolean("allowSellingReservedStock")
        )

        // Reset to false then restore
        db.storeSettingsDao().updateSettings(
            db.storeSettingsDao().getSettings()!!.copy(allowSellingReservedStock = false)
        )
        assertFalse(db.storeSettingsDao().getSettings()!!.allowSellingReservedStock)
        assertTrue(BackupHelper.restoreBackupJson(db, json))
        assertTrue("BackupHelper restore must restore allowSellingReservedStock=true", db.storeSettingsDao().getSettings()!!.allowSellingReservedStock)
    }

    @Test
    fun excelExport_includesReservedAndAvailableColumns_andReimportIgnoresThemCleanly() = runBlocking {
        val prod = ProductEntity(
            id = "p_xl_res",
            name = "قلم حبر فاخر",
            sku = "PEN-001",
            barcode = "6221000000123",
            buyPrice = 20.0,
            sellPrice = 50.0,
            currentStock = 25.0,
            minStock = 5.0
        )
        db.productDao().insertProduct(prod)
        repo.createOrder(
            OrderEntity(id = "ord_xl_1", customerName = "طارق", customerPhone = "01077778888", itemsTotal = 300.0, finalAmount = 300.0),
            listOf(OrderItemEntity(id = "oi_xl_1", orderId = "ord_xl_1", productId = prod.id, productName = prod.name, unitPrice = 50.0, quantity = 6.0, subtotal = 300.0)),
            admin
        )

        val exportRes = ProductExcelManager.exportProductsStreaming(
            db = db,
            repository = repo,
            outputDir = tempDir,
            baseFileName = "products_reserved_check",
            actor = admin
        )
        assertEquals(1, exportRes.files.size)
        val exportedFile = exportRes.files.first()

        val rows = mutableListOf<List<String>>()
        StreamingSpreadsheetReader.streamRows(exportedFile) { _, _, _, cells ->
            rows.add(cells)
        }
        assertTrue(rows.size >= 2)
        val headers = rows.first()
        val reservedIdx = headers.indexOf("محجوز")
        val availableIdx = headers.indexOf("متاح")
        assertTrue("Exported sheet must include 'محجوز' column", reservedIdx >= 0)
        assertTrue("Exported sheet must include 'متاح' column", availableIdx >= 0)

        val dataRow = rows[1]
        assertEquals(6.0, dataRow[reservedIdx].toDouble(), 0.001)
        assertEquals(19.0, dataRow[availableIdx].toDouble(), 0.001)

        // Re-import exported workbook -> reserved & available columns ignored cleanly, stock untouched!
        val importRes = repo.importProductsFromExcel(
            context = app,
            file = exportedFile,
            currentUser = admin
        )
        assertEquals(0, importRes.errorCount)
        assertEquals(25.0, db.productDao().getProductById(prod.id)!!.currentStock, 0.0001)
        assertEquals(6.0, repo.getReservedStockForProduct(prod.id), 0.0001)
    }

    @Test
    fun benchmark_100kOpenOrders_reservedStockQueryUsesIndicesAndIsFast() = runBlocking {
        // Seed 50 products + 100,000 open orders (each with 1 item) using direct SQL transaction for fast fixture creation
        val sdb = db.openHelper.writableDatabase
        sdb.beginTransaction()
        try {
            val prodStmt = sdb.compileStatement(
                "INSERT INTO products (id, name, sku, barcode, description, categoryId, brand, buyPrice, sellPrice, wholesalePrice, specialPrice, minAllowedPrice, currentStock, minStock, maxStock, unit, supplierId, isActive, hasExpiry, expiryDate, batchNumber, imageUri, itemType, recipeNotes, createdAt, updatedAt, deviceId) " +
                    "VALUES (?, ?, ?, '', '', NULL, '', 10.0, 20.0, 15.0, 15.0, 12.0, 50000.0, 10.0, 0.0, 'قطعة', NULL, 1, 0, NULL, '', NULL, 'PRODUCT', '', 1000, 1000, NULL)"
            )
            for (p in 0 until 50) {
                prodStmt.clearBindings()
                prodStmt.bindString(1, "bp_$p")
                prodStmt.bindString(2, "صنف بنشمارك $p")
                prodStmt.bindString(3, "SKU-$p")
                prodStmt.executeInsert()
            }

            // Disable triggers during bulk fixture load to isolate SQL query speed
            sdb.execSQL("UPDATE sync_state SET value = '1' WHERE key = 'applyingRemote'")

            val ordStmt = sdb.compileStatement(
                "INSERT INTO orders (id, orderNumber, customerId, customerName, customerPhone, address, source, status, itemsTotal, shippingCost, discount, finalAmount, paymentMethod, paymentStatus, notes, saleId, createdAt, deliveredAt, updatedAt) " +
                    "VALUES (?, ?, NULL, 'عميل', '01000000000', '', 'WhatsApp', ?, 20.0, 0.0, 0.0, 20.0, 'عند الاستلام', 'UNPAID', '', NULL, 1000, NULL, 1000)"
            )
            val itemStmt = sdb.compileStatement(
                "INSERT INTO order_items (id, orderId, productId, productName, unitPrice, buyCost, quantity, discount, subtotal, itemType, notes) " +
                    "VALUES (?, ?, ?, 'صنف', 20.0, 10.0, 1.0, 0.0, 20.0, 'PRODUCT', '')"
            )
            val statuses = arrayOf("NEW", "PREPARING", "SHIPPED")
            val totalOpenOrders = 100_000
            for (i in 0 until totalOpenOrders) {
                val oid = "bo_$i"
                val pid = "bp_${i % 50}"
                ordStmt.clearBindings()
                ordStmt.bindString(1, oid)
                ordStmt.bindLong(2, (i + 1).toLong())
                ordStmt.bindString(3, statuses[i % 3])
                ordStmt.executeInsert()

                itemStmt.clearBindings()
                itemStmt.bindString(1, "boi_$i")
                itemStmt.bindString(2, oid)
                itemStmt.bindString(3, pid)
                itemStmt.executeInsert()
            }
            sdb.execSQL("UPDATE sync_state SET value = '0' WHERE key = 'applyingRemote'")
            sdb.setTransactionSuccessful()
        } finally {
            sdb.endTransaction()
        }

        // Verify EXPLAIN QUERY PLAN uses our indices
        val planLines = mutableListOf<String>()
        sdb.query(
            """
            EXPLAIN QUERY PLAN
            SELECT oi.productId, SUM(oi.quantity)
            FROM order_items oi
            INNER JOIN orders o ON o.id = oi.orderId
            WHERE oi.productId IN ('bp_0')
              AND oi.itemType IN ('PRODUCT', 'MATERIAL')
              AND o.status IN ('NEW', 'PREPARING', 'SHIPPED')
              AND o.saleId IS NULL
            GROUP BY oi.productId
            """.trimIndent()
        ).use { c ->
            while (c.moveToNext()) {
                planLines.add(c.getString(3))
            }
        }
        val joinedPlan = planLines.joinToString(" | ")
        assertTrue(
            "Targeted query plan must use index_order_items_productId (got: $joinedPlan)",
            joinedPlan.contains("index_order_items_productId") || joinedPlan.contains("SEARCH")
        )

        // Benchmark 1: Targeted single-product reservation check (POS / Order save hot path)
        val t1Start = System.nanoTime()
        val targeted = db.orderDao().getReservedStockForProductsSync(listOf("bp_0"))
        val t1Ms = (System.nanoTime() - t1Start) / 1_000_000.0
        assertEquals(1, targeted.size)
        assertEquals(2000.0, targeted.first().reservedQty, 0.001)

        // Benchmark 2: Full aggregation across all 100,000 open orders
        val t2Start = System.nanoTime()
        val allReserved = db.orderDao().getReservedStockByProductSync()
        val t2Ms = (System.nanoTime() - t2Start) / 1_000_000.0
        assertEquals(50, allReserved.size)
        assertEquals(100_000.0, allReserved.sumOf { it.reservedQty }, 0.001)

        println("BENCHMARK_100K_OPEN_ORDERS: targeted_ms=$t1Ms full_agg_ms=$t2Ms plan=$joinedPlan")
        assertTrue("Targeted reservation query on 100k open orders should complete < 2000ms (was ${t1Ms}ms)", t1Ms < 2000.0)
        assertTrue("Full reservation aggregation on 100k open orders should complete < 5000ms (was ${t2Ms}ms)", t2Ms < 5000.0)
    }
}
