package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.SyncTriggers
import com.example.data.model.CustomerEntity
import com.example.data.model.SyncStateEntity
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FullMigrationChainToV31Test {

    private fun loadSchemaJson(version: Int): JSONObject {
        val candidates = listOf(
            File("schemas/com.example.data.local.AppDatabase/$version.json"),
            File("app/schemas/com.example.data.local.AppDatabase/$version.json")
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate Room schema $version.json from ${File(".").absolutePath}")
        return JSONObject(file.readText(Charsets.UTF_8)).getJSONObject("database")
    }

    private fun execSchemaTables(db: SupportSQLiteDatabase, schemaDb: JSONObject) {
        val entities = schemaDb.getJSONArray("entities")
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
        val setupQueries = schemaDb.optJSONArray("setupQueries")
        if (setupQueries != null) {
            for (i in 0 until setupQueries.length()) {
                db.execSQL(setupQueries.getString(i))
            }
        }
    }

    private fun hasColumn(db: SupportSQLiteDatabase, table: String, column: String): Boolean {
        db.query("PRAGMA table_info(`$table`)").use { c ->
            val nameIdx = c.getColumnIndex("name")
            while (c.moveToNext()) {
                if (c.getString(nameIdx) == column) return true
            }
        }
        return false
    }

    private fun runChainMigrationTest(
        startVersion: Int,
        baseSchemaVersion: Int,
        preMigrations: List<androidx.room.migration.Migration>,
        seedSql: (SupportSQLiteDatabase) -> Unit
    ) = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "full_chain_v${startVersion}_to_31_${System.nanoTime()}.db"
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) dbFile.delete()

        val schemaDb = loadSchemaJson(baseSchemaVersion)

        var hadOutboxBeforeUpgrade = false

        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(object : SupportSQLiteOpenHelper.Callback(startVersion) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    execSchemaTables(db, schemaDb)
                    seedSql(db)
                    for (m in preMigrations) {
                        m.migrate(db)
                    }
                    // Guard check: if starting before v30, SyncTriggers.installAll MUST NOT
                    // install triggers writing sync_outbox.actorUserId when the column is absent.
                    hadOutboxBeforeUpgrade = hasTable(db, "sync_outbox")
                    if (startVersion < 30 && hadOutboxBeforeUpgrade) {
                        SyncTriggers.installAll(db, forceReinstall = true)
                        assertFalse(
                            "sync_outbox.actorUserId must not exist yet at v$startVersion",
                            hasColumn(db, "sync_outbox", "actorUserId")
                        )
                        // Updating customers must succeed without 'no column named actorUserId'
                        db.execSQL(
                            "UPDATE customers SET name = 'عميل محفوظ v$startVersion' WHERE id = 'c_chain_$startVersion'"
                        )
                    }
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
            })
            .build()

        val rawHelper = FrameworkSQLiteOpenHelperFactory().create(config)
        rawHelper.writableDatabase.close()
        rawHelper.close()

        val upgradedDb = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .addMigrations(*AppDatabase.ALL_MIGRATIONS)
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()

        try {
            // 1. Seeded data integrity across customers, products, purchases, orders
            val customer = upgradedDb.customerDao().getCustomerById("c_chain_$startVersion")
            assertNotNull("Customer missing after v$startVersion->v31", customer)
            assertEquals(
                if (startVersion < 30 && hadOutboxBeforeUpgrade) {
                    "عميل محفوظ v$startVersion"
                } else {
                    "عميل سلسلة $startVersion"
                },
                customer!!.name
            )
            assertEquals(325.5, customer.balance, 0.001)

            val product = upgradedDb.productDao().getProductById("p_chain_$startVersion")
            assertNotNull("Product missing after v$startVersion->v31", product)
            assertEquals("منتج سلسلة $startVersion", product!!.name)
            assertEquals(42.0, product.currentStock, 0.001)
            assertEquals(150.0, product.sellPrice, 0.001)

            val purchase = upgradedDb.purchaseDao().getPurchaseById("po_chain_$startVersion")
            assertNotNull("Purchase missing after v$startVersion->v31", purchase)
            assertEquals(1000.0, purchase!!.finalAmount, 0.001)
            assertEquals(600.0, purchase.paidAmount, 0.001)
            assertEquals(400.0, purchase.remainingAmount, 0.001)

            val order = upgradedDb.orderDao().getOrderById("ord_chain_$startVersion")
            assertNotNull("Order missing after v$startVersion->v31", order)
            assertEquals(1000L + startVersion, order!!.orderNumber)
            assertEquals(450.0, order.finalAmount, 0.001)
            assertEquals("CONFIRMED", order.status)

            // 2. sync_outbox.actorUserId exists and triggers are installed at latest version
            val sq = upgradedDb.openHelper.writableDatabase
            assertTrue(
                "sync_outbox.actorUserId must exist after v$startVersion->v31",
                hasColumn(sq, "sync_outbox", "actorUserId")
            )
            assertEquals(
                SyncTriggers.TRIGGERS_VERSION,
                upgradedDb.syncDao().getStateValue(SyncStateEntity.KEY_TRIGGERS_VERSION)
            )

            // 3. Re-running MIGRATION_29_30 must NOT fail with duplicate column
            AppDatabase.MIGRATION_29_30.migrate(sq)

            // 4. Post-upgrade writes fire sync triggers into sync_outbox without error
            upgradedDb.customerDao().insertCustomer(
                CustomerEntity(id = "c_after_$startVersion", name = "عميل بعد الترقية $startVersion", phone = "010999900$startVersion")
            )
            assertTrue(upgradedDb.syncDao().countPendingOutboxForTable("customers") >= 1)
        } finally {
            upgradedDb.close()
            dbFile.delete()
        }
    }

    private fun hasTable(db: SupportSQLiteDatabase, table: String): Boolean {
        db.query("SELECT name FROM sqlite_master WHERE type='table' AND name='$table'").use { c ->
            return c.moveToFirst()
        }
    }

    private fun seedV14Rows(db: SupportSQLiteDatabase, tag: Int) {
        db.execSQL(
            "INSERT INTO customers (id, name, phone, whatsapp, email, address, notes, balance, creditLimit, isUnreliable, unreliableReason, isActive, createdAt) " +
                "VALUES ('c_chain_$tag', 'عميل سلسلة $tag', '010000000$tag', '', '', 'القاهرة', '', 325.5, 1000.0, 0, '', 1, 10000)"
        )
        db.execSQL(
            "INSERT INTO products (id, name, sku, barcode, description, categoryId, brand, buyPrice, sellPrice, wholesalePrice, specialPrice, minAllowedPrice, minStock, maxStock, currentStock, unit, supplierId, isActive, hasExpiry, expiryDate, batchNumber, imageUri, itemType, recipeNotes, createdAt) " +
                "VALUES ('p_chain_$tag', 'منتج سلسلة $tag', 'SKU-$tag', 'BC-$tag', '', NULL, '', 90.0, 150.0, 0.0, 0.0, 0.0, 5.0, 0.0, 42.0, 'قطعة', NULL, 1, 0, NULL, '', NULL, 'PRODUCT', '', 10000)"
        )
        db.execSQL(
            "INSERT INTO purchases (id, invoiceNumber, supplierId, supplierName, totalAmount, discountAmount, taxAmount, shippingCost, finalAmount, paidAmount, remainingAmount, paymentMethod, accountId, status, notes, userId, userName, createdAt) " +
                "VALUES ('po_chain_$tag', 'PO-CHAIN-$tag', NULL, 'مورد عام', 1000.0, 0.0, 0.0, 0.0, 1000.0, 600.0, 400.0, 'نقدي', NULL, 'PARTIAL', '', 'u1', 'مدير', 10000)"
        )
        db.execSQL(
            "INSERT INTO orders (id, orderNumber, customerId, customerName, customerPhone, address, source, status, itemsTotal, shippingCost, discount, finalAmount, paymentMethod, paymentStatus, notes, saleId, createdAt, deliveredAt) " +
                "VALUES ('ord_chain_$tag', ${1000 + tag}, 'c_chain_$tag', 'عميل سلسلة $tag', '010000000$tag', 'القاهرة', 'WHATSAPP', 'CONFIRMED', 400.0, 50.0, 0.0, 450.0, 'COD', 'UNPAID', '', NULL, 10000, NULL)"
        )
    }

    @Test
    fun migrateFromV16ToV31_preservesAllDataAndGuardsTriggers() = runChainMigrationTest(
        startVersion = 16,
        baseSchemaVersion = 14,
        preMigrations = listOf(AppDatabase.MIGRATION_14_15, AppDatabase.MIGRATION_15_16),
        seedSql = { seedV14Rows(it, 16) }
    )

    @Test
    fun migrateFromV18ToV31_preservesAllDataAndGuardsTriggers() = runChainMigrationTest(
        startVersion = 18,
        baseSchemaVersion = 14,
        preMigrations = listOf(
            AppDatabase.MIGRATION_14_15,
            AppDatabase.MIGRATION_15_16,
            AppDatabase.MIGRATION_16_17,
            AppDatabase.MIGRATION_17_18
        ),
        seedSql = { seedV14Rows(it, 18) }
    )

    @Test
    fun migrateFromV19ToV31_preservesAllDataAndGuardsTriggers() = runChainMigrationTest(
        startVersion = 19,
        baseSchemaVersion = 14,
        preMigrations = listOf(
            AppDatabase.MIGRATION_14_15,
            AppDatabase.MIGRATION_15_16,
            AppDatabase.MIGRATION_16_17,
            AppDatabase.MIGRATION_17_18,
            AppDatabase.MIGRATION_18_19
        ),
        seedSql = { seedV14Rows(it, 19) }
    )

    @Test
    fun migrateFromV21ToV31_preservesAllDataAndGuardsTriggers() = runChainMigrationTest(
        startVersion = 21,
        baseSchemaVersion = 20,
        preMigrations = listOf(AppDatabase.MIGRATION_20_21),
        seedSql = { db ->
            db.execSQL(
                "INSERT INTO customers (id, name, phone, whatsapp, email, address, notes, balance, creditLimit, creditDays, isUnreliable, unreliableReason, isActive, createdAt, updatedAt, deviceId) " +
                    "VALUES ('c_chain_21', 'عميل سلسلة 21', '01000000021', '', '', 'الجيزة', '', 325.5, 1000.0, 30, 0, '', 1, 10000, 10000, NULL)"
            )
            db.execSQL(
                "INSERT INTO products (id, name, sku, barcode, description, categoryId, brand, buyPrice, sellPrice, wholesalePrice, specialPrice, minAllowedPrice, minStock, maxStock, currentStock, unit, supplierId, isActive, hasExpiry, expiryDate, batchNumber, imageUri, itemType, recipeNotes, createdAt, updatedAt, deviceId) " +
                    "VALUES ('p_chain_21', 'منتج سلسلة 21', 'SKU-21', 'BC-21', '', NULL, '', 90.0, 150.0, 0.0, 0.0, 0.0, 5.0, 0.0, 42.0, 'قطعة', NULL, 1, 0, NULL, '', NULL, 'PRODUCT', '', 10000, 10000, NULL)"
            )
            db.execSQL(
                "INSERT INTO purchases (id, invoiceNumber, supplierId, supplierName, totalAmount, discountAmount, taxAmount, shippingCost, finalAmount, paidAmount, remainingAmount, paymentMethod, accountId, status, notes, userId, userName, createdAt) " +
                    "VALUES ('po_chain_21', 'PO-CHAIN-21', NULL, 'مورد عام', 1000.0, 0.0, 0.0, 0.0, 1000.0, 600.0, 400.0, 'نقدي', NULL, 'PARTIAL', '', 'u1', 'مدير', 10000)"
            )
            db.execSQL(
                "INSERT INTO orders (id, orderNumber, customerId, customerName, customerPhone, address, source, status, itemsTotal, shippingCost, discount, finalAmount, paymentMethod, paymentStatus, notes, saleId, createdAt, deliveredAt, updatedAt) " +
                    "VALUES ('ord_chain_21', 1021, 'c_chain_21', 'عميل سلسلة 21', '01000000021', 'الجيزة', 'WHATSAPP', 'CONFIRMED', 400.0, 50.0, 0.0, 450.0, 'COD', 'UNPAID', '', NULL, 10000, NULL, 10000)"
            )
        }
    )

    @Test
    fun migrateFromV23ToV31_preservesAllDataAndGuardsTriggers() = runChainMigrationTest(
        startVersion = 23,
        baseSchemaVersion = 23,
        preMigrations = emptyList(),
        seedSql = { db ->
            db.execSQL(
                "INSERT INTO customers (id, name, phone, phoneNormalized, whatsapp, email, address, notes, balance, creditLimit, creditDays, isUnreliable, unreliableReason, isActive, createdAt, updatedAt, deviceId) " +
                    "VALUES ('c_chain_23', 'عميل سلسلة 23', '01000000023', '201000000023', '', '', 'الإسكندرية', '', 325.5, 1000.0, 30, 0, '', 1, 10000, 10000, NULL)"
            )
            db.execSQL(
                "INSERT INTO products (id, name, sku, barcode, description, categoryId, brand, buyPrice, sellPrice, wholesalePrice, specialPrice, minAllowedPrice, minStock, maxStock, currentStock, unit, supplierId, isActive, hasExpiry, expiryDate, batchNumber, imageUri, itemType, recipeNotes, createdAt, updatedAt, deviceId) " +
                    "VALUES ('p_chain_23', 'منتج سلسلة 23', 'SKU-23', 'BC-23', '', NULL, '', 90.0, 150.0, 0.0, 0.0, 0.0, 5.0, 0.0, 42.0, 'قطعة', NULL, 1, 0, NULL, '', NULL, 'PRODUCT', '', 10000, 10000, NULL)"
            )
            db.execSQL(
                "INSERT INTO purchases (id, invoiceNumber, supplierId, supplierName, totalAmount, discountAmount, taxAmount, shippingCost, finalAmount, paidAmount, remainingAmount, paidAtPurchase, creditAtPurchase, paymentMethod, accountId, status, notes, userId, userName, createdAt) " +
                    "VALUES ('po_chain_23', 'PO-CHAIN-23', NULL, 'مورد عام', 1000.0, 0.0, 0.0, 0.0, 1000.0, 600.0, 400.0, 600.0, 400.0, 'نقدي', NULL, 'PARTIAL', '', 'u1', 'مدير', 10000)"
            )
            db.execSQL(
                "INSERT INTO orders (id, orderNumber, customerId, customerName, customerPhone, address, source, status, itemsTotal, shippingCost, discount, finalAmount, paymentMethod, paymentStatus, notes, saleId, createdAt, deliveredAt, updatedAt) " +
                    "VALUES ('ord_chain_23', 1023, 'c_chain_23', 'عميل سلسلة 23', '01000000023', 'الإسكندرية', 'WHATSAPP', 'CONFIRMED', 400.0, 50.0, 0.0, 450.0, 'COD', 'UNPAID', '', NULL, 10000, NULL, 10000)"
            )
        }
    )
}
