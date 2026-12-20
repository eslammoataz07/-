package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.SyncLocalApplier
import com.example.cloud.SyncLogLine
import com.example.cloud.SyncTableRegistry
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.util.BackupHelper
import com.example.util.EntityJsonCodec
import com.example.util.PhoneNumberFormatter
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
@Config(sdk = [36])
class Point2CustomerPhoneNormalizedTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repo: StoreRepository
    private lateinit var admin: UserEntity

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        repo = StoreRepository(db)
        admin = UserEntity(
            id = "admin_p2",
            username = "admin_p2",
            fullName = "مدير اختبار 2",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            isActive = true
        )
        runBlocking {
            db.userDao().insertUser(admin)
            db.storeSettingsDao().updateSettings(
                StoreSettingsEntity(id = 1, storeName = "متجر اختبار الهواتف", defaultCountryCode = "+20")
            )
        }
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun multiplePhoneFormats_produceIdenticalPhoneNormalized_andMatchViaIndex() = runBlocking {
        val variants = listOf(
            "01012345678",
            "+20 101-234-5678",
            "00201012345678",
            "٠١٠١٢٣٤٥٦٧٨",
            "+20 (0)10 1234 5678",
            "20 010 1234 5678"
        )
        for (raw in variants) {
            assertEquals(
                "Variant '$raw' must normalize identically",
                "201012345678",
                PhoneNumberFormatter.normalizeForMatching(raw, defaultCountryCode = "+20")
            )
        }

        // Insert customer with Arabic digits
        repo.insertCustomer(
            CustomerEntity(id = "cust_arabic", name = "أحمد علي", phone = "٠١٠١٢٣٤٥٦٧٨"),
            admin
        )
        val saved = db.customerDao().getCustomerById("cust_arabic")!!
        assertEquals("201012345678", saved.phoneNormalized)

        // Duplicate insertion with formatted international syntax must be rejected via indexed lookup
        try {
            repo.insertCustomer(
                CustomerEntity(id = "cust_dup", name = "مكرر", phone = "+20 101-234-5678"),
                admin
            )
            fail("Expected DuplicateEntityException for duplicate normalized phone")
        } catch (expected: com.example.util.DuplicateEntityException) {
            assertTrue(expected.message!!.contains("أحمد علي"))
        }

        // Order creation with different format links existing customer, never creates duplicate
        val prod = ProductEntity(id = "p_ord", name = "صنف", buyPrice = 10.0, sellPrice = 20.0, currentStock = 10.0)
        db.productDao().insertProduct(prod)
        val outcome = repo.createOrderWithOutcome(
            order = OrderEntity(
                customerName = "اسم مختلف تماماً",
                customerPhone = "00201012345678",
                itemsTotal = 20.0,
                finalAmount = 20.0
            ),
            items = listOf(
                OrderItemEntity(
                    orderId = "",
                    productId = prod.id,
                    productName = prod.name,
                    unitPrice = 20.0,
                    buyCost = 10.0,
                    quantity = 1.0,
                    subtotal = 20.0
                )
            ),
            currentUser = admin
        )
        assertEquals("cust_arabic", outcome.order.customerId)
        assertNull(outcome.autoCreatedCustomer)
        assertEquals(1, db.customerDao().getCustomersCount())
    }

    @Test
    fun migration21To22_backfillsCustomersPhoneNormalizedInBatches_andCreatesIndex() = runBlocking {
        val dbName = "mig_21_22_p2_${UUID.randomUUID()}.db"
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()

        val schemaFile = File("schemas/com.example.data.local.AppDatabase/21.json").takeIf { it.exists() }
            ?: File("app/schemas/com.example.data.local.AppDatabase/21.json")
        assertTrue("21.json schema must exist", schemaFile.exists())
        val entitiesArr = JSONObject(schemaFile.readText()).getJSONObject("database").getJSONArray("entities")

        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(21) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        for (i in 0 until entitiesArr.length()) {
                            val entity = entitiesArr.getJSONObject(i)
                            val tableName = entity.getString("tableName")
                            db.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", tableName))
                            val indices = entity.optJSONArray("indices")
                            if (indices != null) {
                                for (j in 0 until indices.length()) {
                                    db.execSQL(
                                        indices.getJSONObject(j).getString("createSql")
                                            .replace("\${TABLE_NAME}", tableName)
                                    )
                                }
                            }
                        }
                        // Store uses +966 (Saudi Arabia)
                        db.execSQL(
                            "INSERT INTO store_settings (id, storeName, phone, whatsapp, email, address, taxNumber, commercialRegistration, currencySymbol, currencyCode, invoicePrefix, invoiceFooterNotes, showLogo, showTax, defaultTaxPercent, allowNegativeStock, allowSellingReservedStock, requirePinOnLaunch, defaultCountryCode, activeUserId, sampleDataLoaded, inactivityLockMinutes, fontSizeScale, appThemeMode, invoicePaperSize, invoiceTitle, invoiceHeaderNotes, invoiceTerms, showInvoiceTerms, invoiceLogoBase64, logoThreshold, invoiceQrMode, invoiceQrValue, invoiceQrCaption, invoiceAccentColor, showCashierName, showPartyDetails, showItemCodes, showInvoiceBarcode, showReprintLabel, printFontScale, showStoreAddress, showStorePhone, showTaxNumber, showCommercialReg, shippingCompaniesJson, waybillPaperSize, waybillShowLogo, waybillFooterNote, whatsappShippingTemplate, whatsappPaymentReminderTemplate, updatedAt, deviceId) " +
                                "VALUES (1, 'متجر سعودي', '', '', '', '', '', '', 'ر.س', 'SAR', 'INV', '', 1, 0, 15.0, 0, 0, 0, '+966', NULL, 0, 0, 'NORMAL', 'SYSTEM', 'THERMAL_80', 'فاتورة', '', '', 0, '', 140, 'NONE', '', '', 'CLASSIC', 1, 1, 1, 0, 1, 'NORMAL', 1, 1, 1, 1, '[]', 'THERMAL_80', 1, '', '', '', 1000, NULL)"
                        )
                        // Insert 560 legacy customers to exercise batched keyset backfill (>500)
                        for (k in 1..560) {
                            val cid = String.format("c_mig_%04d", k)
                            val phone = if (k == 1) "٠٥٠١٢٣٤٥٦٧" else String.format("050%07d", k)
                            db.execSQL(
                                "INSERT INTO customers (id, name, phone, whatsapp, email, address, notes, balance, creditLimit, creditDays, isUnreliable, unreliableReason, isActive, createdAt, updatedAt, deviceId) " +
                                    "VALUES ('$cid', 'عميل $k', '$phone', '', '', '', '', 0.0, 0.0, 0, 0, '', 1, 1000, 1000, NULL)"
                            )
                        }
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                })
                .build()
        )
        helper.writableDatabase.close()
        helper.close()

        val upgradedDb = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .addMigrations(AppDatabase.MIGRATION_21_22, AppDatabase.MIGRATION_22_23, AppDatabase.MIGRATION_23_24, AppDatabase.MIGRATION_24_25)
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        try {
            assertEquals("966501234567", upgradedDb.customerDao().getCustomerById("c_mig_0001")!!.phoneNormalized)
            assertEquals("966500000560", upgradedDb.customerDao().getCustomerById("c_mig_0560")!!.phoneNormalized)

            val indices = mutableSetOf<String>()
            upgradedDb.openHelper.readableDatabase.query("PRAGMA index_list('customers')").use { c ->
                while (c.moveToNext()) indices.add(c.getString(1))
            }
            assertTrue("index_customers_phoneNormalized must exist", "index_customers_phoneNormalized" in indices)
        } finally {
            upgradedDb.close()
            dbFile.delete()
        }
    }

    @Test
    fun changingDefaultCountryCode_recomputesAllCustomersWithProgress_andDoesNotEnqueueSyncOutbox() = runBlocking {
        repo.insertCustomer(CustomerEntity(id = "c_local_1", name = "عميل محلي", phone = "0501234567"), admin)
        repo.insertCustomer(CustomerEntity(id = "c_intl_1", name = "عميل دولي", phone = "+201098765432"), admin)
        assertEquals("20501234567", db.customerDao().getCustomerById("c_local_1")!!.phoneNormalized)
        assertEquals("201098765432", db.customerDao().getCustomerById("c_intl_1")!!.phoneNormalized)

        // Clear outbox before changing country code
        db.openHelper.writableDatabase.execSQL("DELETE FROM sync_outbox")

        val progressEvents = mutableListOf<Pair<Int, Int>>()
        val currentSettings = db.storeSettingsDao().getSettings()!!
        repo.updateSettings(
            settings = currentSettings.copy(defaultCountryCode = "+966"),
            currentUser = admin,
            onPhoneRecomputeProgress = { processed, total -> progressEvents.add(processed to total) }
        )

        assertEquals("966501234567", db.customerDao().getCustomerById("c_local_1")!!.phoneNormalized)
        // International number with explicit +20 stays +20!
        assertEquals("201098765432", db.customerDao().getCustomerById("c_intl_1")!!.phoneNormalized)
        assertTrue("Progress callbacks must be emitted", progressEvents.isNotEmpty())
        assertEquals(2 to 2, progressEvents.last())

        // Verify local phoneNormalized recomputation did NOT enqueue any customer outbox rows
        assertEquals(0, db.syncDao().countPendingOutboxForTable("customers"))
    }

    @Test
    fun syncAndBackup_excludePhoneNormalizedFromPayload_andRecomputeLocally() = runBlocking {
        val cust = CustomerEntity(id = "c_sync_1", name = "عميل مزامنة", phone = "01022223333")
        repo.insertCustomer(cust, admin)
        val stored = db.customerDao().getCustomerById("c_sync_1")!!
        assertEquals("201022223333", stored.phoneNormalized)

        // 1) EntityJsonCodec must NOT include phoneNormalized
        val encoded = EntityJsonCodec.encodeCustomer(stored)
        assertFalse("Sync/backup JSON must NEVER contain phoneNormalized", encoded.has("phoneNormalized"))

        // 2) Backup JSON must NOT contain phoneNormalized, and restore must recompute it
        val backupJson = BackupHelper.createFullBackupJson(db)
        val customersJson = JSONObject(backupJson).getJSONArray("customers")
        for (i in 0 until customersJson.length()) {
            assertFalse(
                "Backup customer JSON must NOT contain phoneNormalized",
                customersJson.getJSONObject(i).has("phoneNormalized")
            )
        }

        val restoredDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        try {
            assertTrue(BackupHelper.restoreBackupJson(restoredDb, backupJson))
            assertEquals("201022223333", restoredDb.customerDao().getCustomerById("c_sync_1")!!.phoneNormalized)
        } finally {
            restoredDb.close()
        }

        // 3) SyncLocalApplier computes phoneNormalized locally from incoming customer without phoneNormalized
        val peerDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        try {
            peerDb.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1, defaultCountryCode = "+20"))
            val applier = SyncLocalApplier(peerDb)
            applier.applyLinesChunked(
                lines = listOf(
                    SyncLogLine(
                        table = SyncTableRegistry.TABLE_CUSTOMERS,
                        id = "c_sync_1",
                        op = "UPSERT",
                        hlc = "1700000010000-0000-devA",
                        deviceId = "devA",
                        updatedAt = 1700000010000L,
                        payload = encoded
                    )
                ),
                isSnapshot = true
            )
            assertEquals("201022223333", peerDb.customerDao().getCustomerById("c_sync_1")!!.phoneNormalized)
            assertEquals(1, peerDb.customerDao().findCustomersByNormalizedPhone("201022223333").size)
        } finally {
            peerDb.close()
        }
    }

    @Test
    fun benchmark50000Customers_indexedLookupVsFullScan_andVerifyQueryPlanUsesIndex() = runBlocking {
        val totalCustomers = 50_000
        val sqlite = db.openHelper.writableDatabase
        // Suppress sync outbox triggers during bulk benchmark fixture seeding
        db.syncDao().setApplyingRemote(true)
        sqlite.beginTransaction()
        try {
            val stmt = sqlite.compileStatement(
                "INSERT INTO customers (id, name, phone, phoneNormalized, whatsapp, email, address, notes, balance, creditLimit, creditDays, isUnreliable, unreliableReason, isActive, createdAt, updatedAt, deviceId) " +
                    "VALUES (?, ?, ?, ?, '', '', '', '', 0.0, 0.0, 0, 0, '', 1, ?, ?, NULL)"
            )
            try {
                for (i in 1..totalCustomers) {
                    val localPhone = String.format("010%08d", i)
                    val normPhone = String.format("2010%08d", i)
                    stmt.clearBindings()
                    stmt.bindString(1, "bench_c_$i")
                    stmt.bindString(2, "عميل قياس $i")
                    stmt.bindString(3, localPhone)
                    stmt.bindString(4, normPhone)
                    stmt.bindLong(5, 1700000000000L + i)
                    stmt.bindLong(6, 1700000000000L + i)
                    stmt.executeInsert()
                }
            } finally {
                stmt.close()
            }
            sqlite.setTransactionSuccessful()
        } finally {
            sqlite.endTransaction()
            db.syncDao().setApplyingRemote(false)
        }

        assertEquals(totalCustomers, db.customerDao().getCustomersCount())

        // Verify SQLite Query Plan uses index_customers_phoneNormalized!
        val targetNorm = String.format("2010%08d", 48_765)
        val planLines = mutableListOf<String>()
        sqlite.query("EXPLAIN QUERY PLAN SELECT * FROM customers WHERE phoneNormalized = ?", arrayOf(targetNorm)).use { c ->
            while (c.moveToNext()) {
                planLines.add(c.getString(c.columnCount - 1))
            }
        }
        val planText = planLines.joinToString(" | ")
        assertTrue(
            "EXPLAIN QUERY PLAN must use index_customers_phoneNormalized, got: $planText",
            planText.contains("index_customers_phoneNormalized", ignoreCase = true)
        )

        // Warm-up
        assertEquals(1, db.customerDao().findCustomersByNormalizedPhone(targetNorm).size)

        // Measure BEFORE (legacy full-table scan + runtime normalization per row)
        val beforeStart = System.nanoTime()
        val all = db.customerDao().getAllCustomersList()
        val beforeFound = all.filter {
            PhoneNumberFormatter.normalizeForMatching(it.phone, it.whatsapp, "+20") == targetNorm
        }
        val beforeMs = (System.nanoTime() - beforeStart) / 1_000_000.0
        val beforeMatches = beforeFound.size

        // Measure AFTER (indexed SQL query on phoneNormalized, averaged over 10 lookups)
        val afterIterations = 10
        val afterStart = System.nanoTime()
        var afterMatches = 0
        repeat(afterIterations) {
            val found = db.customerDao().findCustomersByNormalizedPhone(targetNorm)
            afterMatches = found.size
        }
        val afterMs = (System.nanoTime() - afterStart) / 1_000_000.0 / afterIterations

        println("BENCHMARK_POINT2_50K_CUSTOMERS: BEFORE_FULL_SCAN_MS=${"%.2f".format(beforeMs)}, AFTER_INDEXED_AVG_MS=${"%.2f".format(afterMs)}, PLAN=$planText")
        assertEquals(1, beforeMatches)
        assertEquals(1, afterMatches)
        assertTrue(
            "Indexed lookup ($afterMs ms) must be dramatically faster than full scan ($beforeMs ms)",
            afterMs < beforeMs / 5.0
        )
    }
}
