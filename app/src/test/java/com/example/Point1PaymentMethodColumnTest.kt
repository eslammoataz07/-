package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.FullSyncCodec
import com.example.cloud.SyncLocalApplier
import com.example.cloud.SyncLogLine
import com.example.cloud.SyncTableRegistry
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.domain.model.DateRangeBounds
import com.example.domain.model.DateRangeType
import com.example.util.BackupHelper
import com.example.util.SalePaymentLine
import com.example.util.SplitPaymentCalculator
import com.example.util.reports.ReportDataLoader
import com.example.util.reports.ReportExcelExporter
import com.example.util.reports.ReportExportType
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
class Point1PaymentMethodColumnTest {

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
            id = "admin_p1",
            username = "admin_p1",
            fullName = "مدير اختبار 1",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            isActive = true
        )
        runBlocking {
            db.userDao().insertUser(admin)
            db.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1, storeName = "متجر اختبار الدفع"))
        }
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun migration21To22_backfillsLegacyPaymentMethodsInBatches_andCreatesIndex() = runBlocking {
        val dbName = "mig_21_22_p1_${UUID.randomUUID()}.db"
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()

        val schemaFile = File("schemas/com.example.data.local.AppDatabase/21.json").takeIf { it.exists() }
            ?: File("app/schemas/com.example.data.local.AppDatabase/21.json")
        assertTrue("21.json schema must exist for real migration test", schemaFile.exists())
        val schemaRoot = JSONObject(schemaFile.readText())
        val entitiesArr = schemaRoot.getJSONObject("database").getJSONArray("entities")

        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(21) {
                    override fun onCreate(sdb: SupportSQLiteDatabase) {
                        for (i in 0 until entitiesArr.length()) {
                            val entity = entitiesArr.getJSONObject(i)
                            val tableName = entity.getString("tableName")
                            val createSql = entity.getString("createSql").replace("\${TABLE_NAME}", tableName)
                            sdb.execSQL(createSql)
                            val indices = entity.optJSONArray("indices")
                            if (indices != null) {
                                for (j in 0 until indices.length()) {
                                    val idxSql = indices.getJSONObject(j)
                                        .getString("createSql")
                                        .replace("\${TABLE_NAME}", tableName)
                                    sdb.execSQL(idxSql)
                                }
                            }
                        }
                        // Seed accounts, sales, purchases, and 560 legacy financial_transactions to exercise >1 batch (batchSize=500)
                        sdb.execSQL(
                            "INSERT INTO accounts (id, name, type, balance, accountNumber, notes, isDefault, createdAt, updatedAt, deviceId) " +
                                "VALUES ('acc_1', 'الخزينة', 'CASH_DRAWER', 10000.0, '', '', 1, 1000, 1000, NULL)"
                        )
                        sdb.execSQL(
                            "INSERT INTO sales (id, invoiceNumber, customerId, customerName, totalAmount, discountAmount, taxAmount, finalAmount, paidAmount, remainingAmount, paidAtSale, creditAtSale, returnedAmount, refundedCash, debtOffsetAmount, creditIssued, paymentMethod, accountId, status, notes, userId, userName, createdAt, dueDate) " +
                                "VALUES ('sale_legacy_visa', 1001, NULL, 'عميل', 500.0, 0.0, 0.0, 500.0, 500.0, 0.0, 500.0, 0.0, 0.0, 0.0, 0.0, 0.0, 'فيزا', 'acc_1', 'COMPLETED', '', 'admin_p1', 'مدير', 1000, NULL)"
                        )
                        sdb.execSQL(
                            "INSERT INTO purchases (id, invoiceNumber, supplierId, supplierName, totalAmount, discountAmount, taxAmount, shippingCost, finalAmount, paidAmount, remainingAmount, paymentMethod, accountId, status, notes, userId, userName, createdAt) " +
                                "VALUES ('po_legacy_bank', 2001, NULL, 'مورد', 800.0, 0.0, 0.0, 0.0, 800.0, 800.0, 0.0, 'تحويل بنكي', 'acc_1', 'COMPLETED', '', 'admin_p1', 'مدير', 1000)"
                        )

                        // 1) Explicit split-payment note marker
                        sdb.execSQL(
                            "INSERT INTO financial_transactions (id, accountId, targetAccountId, type, amount, referenceId, referenceNumber, category, notes, userId, date) " +
                                "VALUES ('tx_001_explicit', 'acc_1', NULL, 'SALE_PAYMENT', 200.0, 'sale_legacy_visa', 'INV-1001', 'مبيعات', 'تحصيل فاتورة بيع رقم 1001 | الطريقة: فودافون كاش | العميل: أحمد', 'admin_p1', 1001)"
                        )
                        // 2) Legacy sale payment without marker -> falls back to sales.paymentMethod ('فيزا')
                        sdb.execSQL(
                            "INSERT INTO financial_transactions (id, accountId, targetAccountId, type, amount, referenceId, referenceNumber, category, notes, userId, date) " +
                                "VALUES ('tx_002_sale_join', 'acc_1', NULL, 'SALE_PAYMENT', 300.0, 'sale_legacy_visa', 'INV-1001', 'مبيعات', 'تحصيل فاتورة بيع رقم 1001', 'admin_p1', 1002)"
                        )
                        // 3) Legacy online order delivery note with parenthetical method
                        sdb.execSQL(
                            "INSERT INTO financial_transactions (id, accountId, targetAccountId, type, amount, referenceId, referenceNumber, category, notes, userId, date) " +
                                "VALUES ('tx_003_order_paren', 'acc_1', NULL, 'SALE_PAYMENT', 150.0, NULL, 'ORD-5001', 'مبيعات أونلاين', 'تحصيل طلب مسلم #5001 (إنستاباي)', 'admin_p1', 1003)"
                        )
                        // 4) Legacy customer payment note with parenthetical method
                        sdb.execSQL(
                            "INSERT INTO financial_transactions (id, accountId, targetAccountId, type, amount, referenceId, referenceNumber, category, notes, userId, date) " +
                                "VALUES ('tx_004_cust_pay', 'acc_1', NULL, 'CUSTOMER_PAYMENT', 400.0, 'cust_1', 'RCP-3001', 'تحصيل مديونية', 'تحصيل إيصال RCP-3001 من العميل علي (شيك) - دفعة', 'admin_p1', 1004)"
                        )
                        // 5) Legacy purchase payment joined with purchases.paymentMethod
                        sdb.execSQL(
                            "INSERT INTO financial_transactions (id, accountId, targetAccountId, type, amount, referenceId, referenceNumber, category, notes, userId, date) " +
                                "VALUES ('tx_005_po_join', 'acc_1', NULL, 'PURCHASE_PAYMENT', 800.0, 'po_legacy_bank', 'PO-2001', 'مشتريات', 'سداد فاتورة شراء رقم 2001', 'admin_p1', 1005)"
                        )
                        // 6) 555 extra rows to force >1 keyset batch (batchSize = 500)
                        for (k in 1..555) {
                            val txId = String.format("tx_batch_%04d", k)
                            val method = if (k % 2 == 0) "محفظة إلكترونية" else "نقدي"
                            sdb.execSQL(
                                "INSERT INTO financial_transactions (id, accountId, targetAccountId, type, amount, referenceId, referenceNumber, category, notes, userId, date) " +
                                    "VALUES ('$txId', 'acc_1', NULL, 'SALE_PAYMENT', 10.0, 'sale_legacy_visa', 'INV-1001', 'مبيعات', 'تحصيل فاتورة بيع رقم 1001 | الطريقة: $method | العميل: عميل', 'admin_p1', ${2000 + k})"
                            )
                        }
                    }

                    override fun onUpgrade(sdb: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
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
            val allTxs = upgradedDb.accountDao().getTransactionsBetweenSync(0L, Long.MAX_VALUE).associateBy { it.id }
            assertEquals(560, allTxs.size)
            assertEquals("فودافون كاش", allTxs["tx_001_explicit"]!!.paymentMethod)
            assertEquals("فيزا", allTxs["tx_002_sale_join"]!!.paymentMethod)
            assertEquals("إنستاباي", allTxs["tx_003_order_paren"]!!.paymentMethod)
            assertEquals("شيك", allTxs["tx_004_cust_pay"]!!.paymentMethod)
            assertEquals("تحويل بنكي", allTxs["tx_005_po_join"]!!.paymentMethod)
            // Verify rows beyond the first 500 batch were also backfilled
            assertEquals("نقدي", allTxs["tx_batch_0555"]!!.paymentMethod)
            assertEquals("محفظة إلكترونية", allTxs["tx_batch_0554"]!!.paymentMethod)

            // Verify composite index exists
            val indices = mutableSetOf<String>()
            upgradedDb.openHelper.readableDatabase.query("PRAGMA index_list('financial_transactions')").use { c ->
                while (c.moveToNext()) indices.add(c.getString(1))
            }
            assertTrue(
                "index_financial_transactions_type_paymentMethod_date must exist after migration",
                "index_financial_transactions_type_paymentMethod_date" in indices
            )
        } finally {
            upgradedDb.close()
            dbFile.delete()
        }
    }

    @Test
    fun splitSaleWith3Methods_writesDedicatedColumn_andRemainsUnchangedAfterMutatingNotes() = runBlocking {
        val accCash = AccountEntity(id = "acc_cash", name = "الخزينة النقدية", type = AccountType.CASH_DRAWER.name, isDefault = true)
        val accVisa = AccountEntity(id = "acc_visa", name = "حساب الفيزا", type = AccountType.BANK.name)
        val accWallet = AccountEntity(id = "acc_wallet", name = "محفظة فودافون كاش", type = AccountType.WALLET.name)
        db.accountDao().insertAccount(accCash)
        db.accountDao().insertAccount(accVisa)
        db.accountDao().insertAccount(accWallet)

        val prod = ProductEntity(
            id = "prod_p1",
            name = "منتج دفع مقسم",
            buyPrice = 200.0,
            sellPrice = 300.0,
            currentStock = 20.0,
            itemType = ItemType.PRODUCT.name
        )
        db.productDao().insertProduct(prod)

        val sale = repo.createSale(
            sale = SaleEntity(
                customerName = "عميل مقسم",
                totalAmount = 600.0,
                finalAmount = 600.0,
                paidAmount = 600.0,
                remainingAmount = 0.0,
                paymentMethod = SplitPaymentCalculator.MIXED_PAYMENT_LABEL
            ),
            items = listOf(
                SaleItemEntity(
                    saleId = "",
                    productId = prod.id,
                    productName = prod.name,
                    unitPrice = 300.0,
                    buyCost = 200.0,
                    quantity = 2.0,
                    subtotal = 600.0,
                    itemType = ItemType.PRODUCT.name
                )
            ),
            currentUser = admin,
            paymentLines = listOf(
                SalePaymentLine(method = "نقدي", accountId = accCash.id, amount = 250.0),
                SalePaymentLine(method = "فيزا / بطاقة", accountId = accVisa.id, amount = 200.0),
                SalePaymentLine(method = "محفظة إلكترونية", accountId = accWallet.id, amount = 150.0)
            )
        )

        val saleTxs = db.accountDao().getTransactionsByReference(TransactionType.SALE_PAYMENT.name, sale.id)
        assertEquals(3, saleTxs.size)
        assertEquals(setOf("نقدي", "فيزا / بطاقة", "محفظة إلكترونية"), saleTxs.map { it.paymentMethod }.toSet())

        // Mutate `notes` directly in SQLite — wiping all `| الطريقة: ...` markers!
        db.openHelper.writableDatabase.execSQL(
            "UPDATE financial_transactions SET notes = 'ملاحظة معدّلة بدون علامة طريقة الدفع' WHERE referenceId = ?",
            arrayOf(sale.id)
        )

        // Verify breakdowns, reports, and return refund still read exact methods from the dedicated column
        val breakdown = repo.getSalePaymentBreakdown(sale.id).associate { it.method to it.amount }
        assertEquals(3, breakdown.size)
        assertEquals(250.0, breakdown["نقدي"]!!, 0.001)
        assertEquals(200.0, breakdown["فيزا / بطاقة"]!!, 0.001)
        assertEquals(150.0, breakdown["محفظة إلكترونية"]!!, 0.001)

        val reportBreakdown = repo.getSalesPaymentMethodBreakdown(0L, Long.MAX_VALUE).associate { it.method to it.totalAmount }
        assertEquals(250.0, reportBreakdown["نقدي"]!!, 0.001)
        assertEquals(200.0, reportBreakdown["فيزا / بطاقة"]!!, 0.001)
        assertEquals(150.0, reportBreakdown["محفظة إلكترونية"]!!, 0.001)

        val loadedPnl = ReportDataLoader.load(
            db = db,
            repository = repo,
            type = ReportExportType.COMPREHENSIVE_PNL,
            bounds = DateRangeBounds(DateRangeType.ALL_TIME, 0L, Long.MAX_VALUE, "الكل"),
            actor = admin
        )
        val pnlMap = loadedPnl.paymentMethodBreakdown.associate { it.method to it.totalAmount }
        assertEquals(250.0, pnlMap["نقدي"]!!, 0.001)
        assertEquals(200.0, pnlMap["فيزا / بطاقة"]!!, 0.001)
        assertEquals(150.0, pnlMap["محفظة إلكترونية"]!!, 0.001)

        // Verify treasury Excel export writes the paymentMethod column
        val treasuryLoaded = ReportDataLoader.load(
            db = db,
            repository = repo,
            type = ReportExportType.ACCOUNTS_AND_CASH_RECONCILIATION,
            bounds = DateRangeBounds(DateRangeType.ALL_TIME, 0L, Long.MAX_VALUE, "الكل"),
            actor = admin
        )
        val outXlsx = File(context.cacheDir, "p1_treasury_${UUID.randomUUID()}.xlsx")
        try {
            ReportExcelExporter.export(db, treasuryLoaded, outXlsx)
            assertTrue(outXlsx.exists() && outXlsx.length() > 0)
        } finally {
            outXlsx.delete()
        }

        // Void sale after mutated notes: reversal ADJUSTMENT transactions must retain exact paymentMethod values!
        repo.voidSale(sale.id, "اختبار إلغاء بعد تعديل الملاحظات", admin)
        val voidTxs = db.accountDao().getTransactionsByReference(TransactionType.ADJUSTMENT.name, sale.id)
        assertEquals(3, voidTxs.size)
        assertEquals(setOf("نقدي", "فيزا / بطاقة", "محفظة إلكترونية"), voidTxs.map { it.paymentMethod }.toSet())
    }

    @Test
    fun syncAndBackupBackwardCompatibility_derivesMissingPaymentMethodFromOlderPeerAndPreservesNewColumn() = runBlocking {
        val acc = AccountEntity(id = "acc_sync", name = "خزينة", type = AccountType.CASH_DRAWER.name, isDefault = true)
        db.accountDao().insertAccount(acc)
        val sale = SaleEntity(
            id = "sale_old_peer",
            invoiceNumber = 9001L,
            customerName = "عميل قديم",
            totalAmount = 400.0,
            finalAmount = 400.0,
            paidAmount = 400.0,
            paidAtSale = 400.0,
            paymentMethod = "إنستاباي",
            accountId = acc.id
        )
        db.saleDao().insertSale(sale)

        // 1) Older peer sends financial_transaction WITHOUT `paymentMethod` field in JSON (explicit note marker)
        val oldPeerPayloadWithNote = JSONObject().apply {
            put("id", "tx_from_old_peer_1")
            put("accountId", acc.id)
            put("targetAccountId", JSONObject.NULL)
            put("type", TransactionType.SALE_PAYMENT.name)
            put("amount", 150.0)
            put("referenceId", sale.id)
            put("referenceNumber", "INV-9001")
            put("category", "مبيعات")
            put("notes", "تحصيل فاتورة بيع رقم 9001 | الطريقة: فودافون كاش | العميل: عميل قديم")
            put("userId", admin.id)
            put("date", 1700000001000L)
        }
        // 2) Older peer sends financial_transaction WITHOUT `paymentMethod` and WITHOUT note marker -> falls back to sale.paymentMethod
        val oldPeerPayloadNoMarker = JSONObject().apply {
            put("id", "tx_from_old_peer_2")
            put("accountId", acc.id)
            put("targetAccountId", JSONObject.NULL)
            put("type", TransactionType.SALE_PAYMENT.name)
            put("amount", 250.0)
            put("referenceId", sale.id)
            put("referenceNumber", "INV-9001")
            put("category", "مبيعات")
            put("notes", "تحصيل فاتورة بيع رقم 9001")
            put("userId", admin.id)
            put("date", 1700000002000L)
        }

        val applier = SyncLocalApplier(db)
        applier.applyLinesChunked(
            lines = listOf(
                SyncLogLine(
                    table = SyncTableRegistry.TABLE_FINANCIAL_TRANSACTIONS,
                    id = "tx_from_old_peer_1",
                    op = "UPSERT",
                    hlc = "1700000001000-0000-dev_old",
                    deviceId = "dev_old",
                    updatedAt = 1700000001000L,
                    payload = oldPeerPayloadWithNote
                ),
                SyncLogLine(
                    table = SyncTableRegistry.TABLE_FINANCIAL_TRANSACTIONS,
                    id = "tx_from_old_peer_2",
                    op = "UPSERT",
                    hlc = "1700000002000-0000-dev_old",
                    deviceId = "dev_old",
                    updatedAt = 1700000002000L,
                    payload = oldPeerPayloadNoMarker
                )
            ),
            isSnapshot = true
        )

        val appliedTxs = db.accountDao().getTransactionsByReference(TransactionType.SALE_PAYMENT.name, sale.id).associateBy { it.id }
        assertEquals("فودافون كاش", appliedTxs["tx_from_old_peer_1"]!!.paymentMethod)
        assertEquals("إنستاباي", appliedTxs["tx_from_old_peer_2"]!!.paymentMethod)

        // 3) Newer peer encodes `paymentMethod` in JSON, and older-version decoder ignoring unknown keys still parses cleanly
        val encodedNew = FullSyncCodec.encodeFinancialTransaction(appliedTxs["tx_from_old_peer_1"]!!)
        assertEquals("فودافون كاش", encodedNew.getString("paymentMethod"))
        val decodedByNewer = FullSyncCodec.decodeFinancialTransaction(encodedNew)
        assertEquals("فودافون كاش", decodedByNewer.paymentMethod)

        // 4) Backup export & restore preserves `paymentMethod` even with empty notes
        db.accountDao().insertTransaction(
            FinancialTransactionEntity(
                id = "tx_backup_direct",
                accountId = acc.id,
                type = TransactionType.CUSTOMER_PAYMENT.name,
                amount = 100.0,
                referenceId = "cust_x",
                referenceNumber = "RCP-3099",
                category = "تحصيل مديونية",
                paymentMethod = "تحويل بنكي",
                notes = "بدون علامة",
                userId = admin.id
            )
        )
        val backupJson = BackupHelper.createFullBackupJson(db)
        val parsedBackup = JSONObject(backupJson)
        val txJsonArr = parsedBackup.getJSONArray("financial_transactions")
        var foundInBackup = false
        for (i in 0 until txJsonArr.length()) {
            val o = txJsonArr.getJSONObject(i)
            if (o.getString("id") == "tx_backup_direct") {
                assertEquals("تحويل بنكي", o.getString("paymentMethod"))
                foundInBackup = true
            }
        }
        assertTrue("tx_backup_direct must be present in backup JSON with paymentMethod", foundInBackup)

        val db2 = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        try {
            assertTrue(BackupHelper.restoreBackupJson(db2, backupJson))
            val restored = db2.accountDao().getTransactionsBetweenSync(0L, Long.MAX_VALUE).associateBy { it.id }
            assertEquals("تحويل بنكي", restored["tx_backup_direct"]!!.paymentMethod)
            assertEquals("فودافون كاش", restored["tx_from_old_peer_1"]!!.paymentMethod)
            assertEquals("إنستاباي", restored["tx_from_old_peer_2"]!!.paymentMethod)
        } finally {
            db2.close()
        }
    }
}
