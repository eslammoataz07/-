package com.example

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.data.repository.StoreFinanceLedgerDelegate
import com.example.data.repository.StoreRepository
import com.example.util.BackupHelper
import com.example.util.InvoiceNumbering
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Point3ReceiptNumberPerformanceTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repoDev0: StoreRepository
    private lateinit var repoDev2: StoreRepository
    private lateinit var admin: UserEntity
    private lateinit var cashAccount: AccountEntity

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        repoDev0 = StoreRepository(db, deviceIndexProvider = { 0 })
        repoDev2 = StoreRepository(db, deviceIndexProvider = { 2 })

        admin = UserEntity(
            id = "admin_p3",
            username = "admin_p3",
            fullName = "مدير الاختبار",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            isActive = true
        )
        db.userDao().insertUser(admin)

        cashAccount = AccountEntity(
            id = "acc_cash_p3",
            name = "الخزينة الرئيسية",
            type = AccountType.CASH_DRAWER.name,
            balance = 0.0,
            isDefault = true
        )
        db.accountDao().insertAccount(cashAccount)
        db.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1))
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun insertCustomerWithOpeningDebt(id: String, debt: Double): CustomerEntity {
        val c = CustomerEntity(
            id = id,
            name = "عميل $id",
            phone = "010${id.hashCode().and(0xFFFFFF).toString().padStart(8, '0').take(8)}",
            balance = debt,
            isActive = true
        )
        repoDev0.insertCustomer(c, admin)
        return db.customerDao().getCustomerById(id)!!
    }

    @Test
    fun twoDevices_allocateNonOverlappingSequentialReceipts_andHandleDigitLengthRollover() = runBlocking {
        val c = insertCustomerWithOpeningDebt("c_two_dev", 5000.0)

        // Device 0 starts at RCP-3001
        val r0a = repoDev0.recordCustomerPaymentWithReceipt(
            customerId = c.id, amount = 100.0, accountId = cashAccount.id, notes = "د0-1", currentUser = admin
        )
        assertEquals("RCP-3001", r0a.receiptNumber)

        val r0b = repoDev0.recordCustomerPaymentWithReceipt(
            customerId = c.id, amount = 100.0, accountId = cashAccount.id, notes = "د0-2", currentUser = admin
        )
        assertEquals("RCP-3002", r0b.receiptNumber)

        // Device 2 starts at RCP-D2-1 and never collides with Device 0
        val r2a = repoDev2.recordCustomerPaymentWithReceipt(
            customerId = c.id, amount = 100.0, accountId = cashAccount.id, notes = "د2-1", currentUser = admin
        )
        assertEquals("RCP-D2-1", r2a.receiptNumber)

        val r2b = repoDev2.recordCustomerPaymentWithReceipt(
            customerId = c.id, amount = 100.0, accountId = cashAccount.id, notes = "د2-2", currentUser = admin
        )
        assertEquals("RCP-D2-2", r2b.receiptNumber)

        // Verify numeric MAX handles 9999 -> 10000 rollover (lexicographical '9999' > '10000' would break!)
        // Also insert noise entries: conflict subrange (9,000,005), non-numeric suffix, VOID-RCP- prefix
        db.customerLedgerDao().insertEntries(
            listOf(
                CustomerLedgerEntryEntity(customerId = c.id, type = CustomerLedgerType.PAYMENT.name, refNumber = "RCP-9999", credit = 10.0),
                CustomerLedgerEntryEntity(customerId = c.id, type = CustomerLedgerType.PAYMENT.name, refNumber = "RCP-10000", credit = 10.0),
                CustomerLedgerEntryEntity(customerId = c.id, type = CustomerLedgerType.PAYMENT.name, refNumber = "RCP-9000005", credit = 10.0),
                CustomerLedgerEntryEntity(customerId = c.id, type = CustomerLedgerType.PAYMENT.name, refNumber = "RCP-99999-extra", credit = 10.0),
                CustomerLedgerEntryEntity(customerId = c.id, type = CustomerLedgerType.VOID.name, refNumber = "VOID-RCP-10000", debit = 10.0),
                CustomerLedgerEntryEntity(customerId = c.id, type = CustomerLedgerType.PAYMENT.name, refNumber = "RCP-D2-99", credit = 10.0),
                CustomerLedgerEntryEntity(customerId = c.id, type = CustomerLedgerType.PAYMENT.name, refNumber = "RCP-D2-100", credit = 10.0)
            )
        )

        val r0c = repoDev0.recordCustomerPaymentWithReceipt(
            customerId = c.id, amount = 50.0, accountId = cashAccount.id, notes = "بعد 10000", currentUser = admin
        )
        assertEquals("RCP-10001", r0c.receiptNumber)

        val r2c = repoDev2.recordCustomerPaymentWithReceipt(
            customerId = c.id, amount = 50.0, accountId = cashAccount.id, notes = "بعد D2-100", currentUser = admin
        )
        assertEquals("RCP-D2-101", r2c.receiptNumber)
    }

    @Test
    fun receiptNumbering_continuesSeamlesslyAfterBackupAndRestore() = runBlocking {
        val c = insertCustomerWithOpeningDebt("c_backup_rcp", 2000.0)
        val r1 = repoDev0.recordCustomerPaymentWithReceipt(
            customerId = c.id, amount = 150.0, accountId = cashAccount.id, notes = "أول", currentUser = admin
        )
        val r2 = repoDev0.recordCustomerPaymentWithReceipt(
            customerId = c.id, amount = 150.0, accountId = cashAccount.id, notes = "ثاني", currentUser = admin
        )
        val r2Dev2 = repoDev2.recordCustomerPaymentWithReceipt(
            customerId = c.id, amount = 100.0, accountId = cashAccount.id, notes = "جهاز 2", currentUser = admin
        )
        assertEquals("RCP-3001", r1.receiptNumber)
        assertEquals("RCP-3002", r2.receiptNumber)
        assertEquals("RCP-D2-1", r2Dev2.receiptNumber)

        val backupJson = BackupHelper.createFullBackupJson(db)
        val restoredDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        try {
            assertTrue(BackupHelper.restoreBackupJson(restoredDb, backupJson))
            val restoredRepo0 = StoreRepository(restoredDb, deviceIndexProvider = { 0 })
            val restoredRepo2 = StoreRepository(restoredDb, deviceIndexProvider = { 2 })

            val next0 = restoredRepo0.recordCustomerPaymentWithReceipt(
                customerId = c.id, amount = 200.0, accountId = cashAccount.id, notes = "بعد الاستعادة 0", currentUser = admin
            )
            val next2 = restoredRepo2.recordCustomerPaymentWithReceipt(
                customerId = c.id, amount = 200.0, accountId = cashAccount.id, notes = "بعد الاستعادة 2", currentUser = admin
            )
            assertEquals("RCP-3003", next0.receiptNumber)
            assertEquals("RCP-D2-2", next2.receiptNumber)
        } finally {
            restoredDb.close()
        }
    }

    @Test
    fun migration21To22_createsCustomerLedgerRefNumberIndex_andRoomValidatesSchema() = runBlocking {
        val dbName = "test_p3_mig21_22_${System.nanoTime()}.db"
        val dbFile: File = context.getDatabasePath(dbName)
        if (dbFile.exists()) dbFile.delete()

        // Create clean v22 DB then downgrade to v21 shape by dropping the v22 index & columns
        // so MIGRATION_21_22 runs end-to-end against an exact v21 database file!
        val initDb = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()
        initDb.openHelper.writableDatabase.use { sq ->
            sq.execSQL("DROP INDEX IF EXISTS `index_customer_ledger_refNumber`")
            sq.execSQL("DROP INDEX IF EXISTS `index_customers_phoneNormalized`")
            sq.execSQL("DROP INDEX IF EXISTS `index_financial_transactions_type_paymentMethod_date`")
            sq.execSQL("DROP INDEX IF EXISTS `index_purchases_supplierId_status_remainingAmount`")
            sq.execSQL("DROP INDEX IF EXISTS `index_supplier_ledger_refNumber`")
            // Re-create v21 versions of financial_transactions, customers, and purchases
            sq.execSQL("ALTER TABLE `customers` DROP COLUMN `phoneNormalized`")
            sq.execSQL("ALTER TABLE `financial_transactions` DROP COLUMN `paymentMethod`")
            sq.execSQL("ALTER TABLE `purchases` DROP COLUMN `paidAtPurchase`")
            sq.execSQL("ALTER TABLE `purchases` DROP COLUMN `creditAtPurchase`")
            sq.execSQL("DROP TABLE IF EXISTS `inventory_count_draft_items`")
            sq.execSQL("DROP TABLE IF EXISTS `inventory_count_drafts`")
            sq.execSQL("ALTER TABLE `products` DROP COLUMN `allowDecimalQty`")
            sq.execSQL("DROP TABLE IF EXISTS `media_local_state`")
            sq.execSQL("DROP TABLE IF EXISTS `media_assets`")
            sq.execSQL("DROP TABLE IF EXISTS `damaged_stock_entries`")
            sq.execSQL("DROP TABLE IF EXISTS `lan_rejected_operations`")
            sq.execSQL("DROP TABLE IF EXISTS `lan_peers`")
            sq.execSQL("DROP TABLE IF EXISTS `lan_sync_log`")
            sq.execSQL("ALTER TABLE `customers` DROP COLUMN `customerType`")
            sq.execSQL("ALTER TABLE `customers` DROP COLUMN `defaultPriceTier`")
            sq.execSQL("ALTER TABLE `customers` DROP COLUMN `defaultDiscountPercent`")
            sq.execSQL("ALTER TABLE `sale_items` DROP COLUMN `priceTier`")
            sq.execSQL("ALTER TABLE `order_items` DROP COLUMN `priceTier`")
            sq.execSQL("ALTER TABLE `sync_outbox` DROP COLUMN `actorUserId`")
            sq.execSQL("ALTER TABLE `orders` DROP COLUMN `depositAmount`")
            sq.execSQL("ALTER TABLE `orders` DROP COLUMN `depositAccountId`")
            sq.execSQL("ALTER TABLE `orders` DROP COLUMN `depositTxId`")
            sq.execSQL("ALTER TABLE `orders` DROP COLUMN `depositResolution`")
            sq.execSQL("ALTER TABLE `orders` DROP COLUMN `actualShippingCost`")
            sq.execSQL("ALTER TABLE `orders` DROP COLUMN `shippingExpenseId`")
            sq.execSQL("ALTER TABLE `orders` DROP COLUMN `deliveryAccountId`")
            sq.execSQL("DROP INDEX IF EXISTS `index_expenses_orderId`")
            sq.execSQL("ALTER TABLE `expenses` DROP COLUMN `orderId`")
            sq.execSQL("ALTER TABLE `store_settings` DROP COLUMN `mediaEnabled`")
            sq.execSQL("PRAGMA user_version = 21")
        }
        initDb.close()

        val migratedDb = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(*AppDatabase.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()
        try {
            val sq = migratedDb.openHelper.readableDatabase
            var indexExists = false
            sq.query(
                "SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = 'customer_ledger' AND name = 'index_customer_ledger_refNumber'"
            ).use { cursor ->
                indexExists = cursor.moveToFirst()
            }
            assertTrue("index_customer_ledger_refNumber must exist after MIGRATION_21_22", indexExists)
        } finally {
            migratedDb.close()
            dbFile.delete()
        }
    }

    @Test
    fun benchmark200000LedgerRows_sqlMaxVsLegacyFullScan_andVerifyCoveringIndex() = runBlocking {
        val totalRows = 200_000
        val dev0Receipts = 50_000   // RCP-3001 .. RCP-53000
        val dev2Receipts = 10_000   // RCP-D2-1 .. RCP-D2-10000
        val otherRows = totalRows - dev0Receipts - dev2Receipts // 140,000 SALE / RETURN / VOID rows

        val sqlite = db.openHelper.writableDatabase
        db.syncDao().setApplyingRemote(true)
        sqlite.beginTransaction()
        try {
            val stmt = sqlite.compileStatement(
                "INSERT INTO customer_ledger (id, customerId, date, type, refId, refNumber, debit, credit, runningBalance, userId, notes) " +
                    "VALUES (?, 'bench_cust', ?, ?, NULL, ?, ?, ?, 0.0, 'admin_p3', '')"
            )
            try {
                var rowId = 1
                // 140,000 non-receipt entries
                for (i in 1..otherRows) {
                    stmt.clearBindings()
                    stmt.bindString(1, "cl_${rowId++}")
                    stmt.bindLong(2, 1700000000000L + i)
                    stmt.bindString(3, if (i % 5 == 0) CustomerLedgerType.RETURN_DEBT_OFFSET.name else CustomerLedgerType.SALE.name)
                    stmt.bindString(4, if (i % 5 == 0) "RET-${8000 + i}" else "${1000 + i}")
                    stmt.bindDouble(5, 100.0)
                    stmt.bindDouble(6, 0.0)
                    stmt.executeInsert()
                }
                // 50,000 Device 0 receipts: RCP-3001 .. RCP-53000
                for (i in 1..dev0Receipts) {
                    stmt.clearBindings()
                    stmt.bindString(1, "cl_${rowId++}")
                    stmt.bindLong(2, 1700500000000L + i)
                    stmt.bindString(3, CustomerLedgerType.PAYMENT.name)
                    stmt.bindString(4, "RCP-${3000 + i}")
                    stmt.bindDouble(5, 0.0)
                    stmt.bindDouble(6, 50.0)
                    stmt.executeInsert()
                }
                // 10,000 Device 2 receipts: RCP-D2-1 .. RCP-D2-10000
                for (i in 1..dev2Receipts) {
                    stmt.clearBindings()
                    stmt.bindString(1, "cl_${rowId++}")
                    stmt.bindLong(2, 1700900000000L + i)
                    stmt.bindString(3, CustomerLedgerType.PAYMENT.name)
                    stmt.bindString(4, "RCP-D2-$i")
                    stmt.bindDouble(5, 0.0)
                    stmt.bindDouble(6, 50.0)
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

        // Verify row count == 200,000
        var actualCount = 0
        sqlite.query("SELECT COUNT(*) FROM customer_ledger").use { c ->
            if (c.moveToFirst()) actualCount = c.getInt(0)
        }
        assertEquals(totalRows, actualCount)

        // Verify EXPLAIN QUERY PLAN uses COVERING INDEX index_customer_ledger_refNumber
        val planMaxLines = mutableListOf<String>()
        sqlite.query(
            """
            EXPLAIN QUERY PLAN
            SELECT MAX(CAST(SUBSTR(refNumber, 5) AS INTEGER))
            FROM customer_ledger
            WHERE refNumber >= 'RCP-0'
              AND refNumber < 'RCP-:'
              AND LENGTH(SUBSTR(refNumber, 5)) > 0
              AND SUBSTR(refNumber, 5) NOT GLOB '*[^0-9]*'
              AND CAST(SUBSTR(refNumber, 5) AS INTEGER) BETWEEN 0 AND 8999999
            """.trimIndent()
        ).use { c ->
            while (c.moveToNext()) planMaxLines.add(c.getString(c.columnCount - 1))
        }
        val planMaxText = planMaxLines.joinToString(" | ")
        assertTrue(
            "EXPLAIN QUERY PLAN for MAX must use index_customer_ledger_refNumber, got: $planMaxText",
            planMaxText.contains("index_customer_ledger_refNumber", ignoreCase = true)
        )

        val planExistsLines = mutableListOf<String>()
        sqlite.query("EXPLAIN QUERY PLAN SELECT EXISTS(SELECT 1 FROM customer_ledger WHERE refNumber = 'RCP-53001')").use { c ->
            while (c.moveToNext()) planExistsLines.add(c.getString(c.columnCount - 1))
        }
        val planExistsText = planExistsLines.joinToString(" | ")
        assertTrue(
            "EXPLAIN QUERY PLAN for EXISTS must use index_customer_ledger_refNumber, got: $planExistsText",
            planExistsText.contains("index_customer_ledger_refNumber", ignoreCase = true)
        )

        // Helper for exact BEFORE legacy algorithm
        suspend fun legacyAllocate(deviceIdx: Int): String {
            val existingRefs = db.customerLedgerDao().getPaymentReceiptRefNumbers()
            val existingSet = existingRefs.toHashSet()
            val rangeStart = InvoiceNumbering.rangeStart(deviceIdx)
            val normalRangeEnd = InvoiceNumbering.normalRangeEnd(deviceIdx)
            val rangeLimit = InvoiceNumbering.rangeEnd(deviceIdx)
            val maxInRange = existingRefs
                .asSequence()
                .mapNotNull { ref ->
                    val raw = ref.removePrefix("RCP-")
                    InvoiceNumbering.parse(raw)
                }
                .filter { it in rangeStart..normalRangeEnd }
                .maxOrNull()
            var candidate = InvoiceNumbering.nextNumber(deviceIdx, maxInRange, 3000L)
            while ("RCP-${InvoiceNumbering.format(candidate)}" in existingSet) {
                candidate++
                if (candidate > rangeLimit) throw IllegalStateException("exhausted")
            }
            return "RCP-${InvoiceNumbering.format(candidate)}"
        }

        val delegate = StoreFinanceLedgerDelegate(db, repoDev0)

        // Warm-up
        assertEquals("RCP-53001", delegate.allocateNextReceiptNumber(0))
        assertEquals("RCP-D2-10001", delegate.allocateNextReceiptNumber(2))

        // Measure BEFORE (legacy full scan + Kotlin parse + HashSet)
        val beforeDev0Start = System.nanoTime()
        val beforeDev0Result = legacyAllocate(0)
        val beforeDev0Ms = (System.nanoTime() - beforeDev0Start) / 1_000_000.0

        val beforeDev2Start = System.nanoTime()
        val beforeDev2Result = legacyAllocate(2)
        val beforeDev2Ms = (System.nanoTime() - beforeDev2Start) / 1_000_000.0

        // Measure AFTER (indexed SQL MAX + EXISTS, averaged over 5 runs)
        val runs = 5
        val afterDev0Start = System.nanoTime()
        var afterDev0Result = ""
        repeat(runs) { afterDev0Result = delegate.allocateNextReceiptNumber(0) }
        val afterDev0Ms = ((System.nanoTime() - afterDev0Start) / 1_000_000.0) / runs

        val afterDev2Start = System.nanoTime()
        var afterDev2Result = ""
        repeat(runs) { afterDev2Result = delegate.allocateNextReceiptNumber(2) }
        val afterDev2Ms = ((System.nanoTime() - afterDev2Start) / 1_000_000.0) / runs

        assertEquals("RCP-53001", beforeDev0Result)
        assertEquals(beforeDev0Result, afterDev0Result)
        assertEquals("RCP-D2-10001", beforeDev2Result)
        assertEquals(beforeDev2Result, afterDev2Result)

        println(
            "BENCHMARK_POINT3_200K_LEDGER: " +
                "DEV0_BEFORE_MS=${String.format("%.2f", beforeDev0Ms)}, " +
                "DEV0_AFTER_AVG_MS=${String.format("%.2f", afterDev0Ms)}, " +
                "DEV2_BEFORE_MS=${String.format("%.2f", beforeDev2Ms)}, " +
                "DEV2_AFTER_AVG_MS=${String.format("%.2f", afterDev2Ms)}, " +
                "PLAN_MAX=$planMaxText, " +
                "PLAN_EXISTS=$planExistsText"
        )
    }
}
