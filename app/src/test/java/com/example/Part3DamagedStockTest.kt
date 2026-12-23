package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.FullSyncCodec
import com.example.cloud.LedgerRecomputer
import com.example.data.local.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.DamagedStockEntryEntity
import com.example.data.model.DamagedStockKind
import com.example.data.model.DamagedStockReason
import com.example.data.model.ItemType
import com.example.data.model.Permissions
import com.example.data.model.ProductEntity
import com.example.data.model.StockMovementType
import com.example.data.model.StoreSettingsEntity
import com.example.data.model.SyncConflictEntity
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.data.repository.StoreRepository
import com.example.domain.model.DateRangeBounds
import com.example.domain.model.DateRangeType
import com.example.util.BackupHelper
import com.example.util.IntegrityChecker
import com.example.util.ProfitCalculator
import com.example.util.SecurityUtils
import com.example.util.reports.ReportDataLoader
import com.example.util.reports.ReportExcelExporter
import com.example.util.reports.ReportExportType
import com.example.util.reports.ReportPdfExporter
import com.example.util.round2
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class Part3DamagedStockTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repo: StoreRepository
    private lateinit var admin: UserEntity
    private lateinit var noAdjustUser: UserEntity
    private lateinit var mainAccount: AccountEntity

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
            id = "u_admin_p3",
            username = "admin_p3",
            pinHash = SecurityUtils.hashPin("1234", salt),
            pinSalt = salt,
            fullName = "مدير التالف",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            isActive = true
        )
        noAdjustUser = UserEntity(
            id = "u_sales_p3",
            username = "sales_p3",
            fullName = "بائع",
            role = UserRole.SALES.name,
            permissions = Permissions.POS_SELL,
            isActive = true
        )
        db.userDao().insertUser(admin)
        db.userDao().insertUser(noAdjustUser)
        db.storeSettingsDao().upsertSettings(
            StoreSettingsEntity(id = 1, allowNegativeStock = false, currencySymbol = "ج.م")
        )
        mainAccount = AccountEntity(id = "acc_p3", name = "الخزينة الرئيسية", balance = 0.0, isDefault = true)
        repo.insertAccount(mainAccount.copy(balance = 10000.0), admin)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun seedProduct(
        id: String = "p_dmg_1",
        name: String = "منتج تجريبي",
        itemType: String = ItemType.PRODUCT.name,
        buyPrice: Double = 50.0,
        sellPrice: Double = 80.0,
        initialStock: Double = 20.0
    ): ProductEntity {
        val prod = ProductEntity(
            id = id,
            name = name,
            sku = "SKU-$id",
            itemType = itemType,
            buyPrice = buyPrice,
            sellPrice = sellPrice,
            currentStock = 0.0,
            minStock = 2.0,
            isActive = true
        )
        db.productDao().insertProducts(listOf(prod))
        if (itemType != ItemType.SERVICE.name && initialStock > 0.0) {
            repo.adjustProductStock(prod.id, initialStock, "افتتاحي", StockMovementType.ADJUSTMENT_INCREASE, admin)
        }
        return db.productDao().getProductById(prod.id)!!
    }

    @Test
    fun migration26To27_createsTableAndIndicesAndPreservesExistingData() {
        runBlocking {
            val dbName = "mig_26_27_${UUID.randomUUID()}.db"
            val dbFile = context.getDatabasePath(dbName)
            dbFile.parentFile?.mkdirs()
            if (dbFile.exists()) dbFile.delete()

            val helper = FrameworkSQLiteOpenHelperFactory().create(
                SupportSQLiteOpenHelper.Configuration.builder(context)
                    .name(dbFile.absolutePath)
                    .callback(object : SupportSQLiteOpenHelper.Callback(26) {
                        override fun onCreate(sqldb: SupportSQLiteDatabase) {
                            sqldb.execSQL(
                                "CREATE TABLE products (id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, currentStock REAL NOT NULL)"
                            )
                            sqldb.execSQL(
                                "INSERT INTO products (id, name, currentStock) VALUES ('p_keep', 'صنف محفوظ', 15.0)"
                            )
                        }

                        override fun onUpgrade(sqldb: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                    })
                    .build()
            )

            val sqldb = helper.writableDatabase
            AppDatabase.MIGRATION_26_27.migrate(sqldb)

            // Existing data intact
            sqldb.query("SELECT name, currentStock FROM products WHERE id = 'p_keep'").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("صنف محفوظ", c.getString(0))
                assertEquals(15.0, c.getDouble(1), 0.0001)
            }

            // Table created and accepts insert
            sqldb.execSQL(
                "INSERT INTO damaged_stock_entries (id, productId, productName, kind, quantity, unitCost, reason, notes, sourceEntryId, createdAt, createdBy, deviceId) " +
                    "VALUES ('d1', 'p_keep', 'صنف محفوظ', 'DAMAGE', 2.0, 25.0, 'BROKEN', 'كسر', NULL, 1000, 'admin', 'dev1')"
            )
            sqldb.query("SELECT COUNT(*) FROM damaged_stock_entries").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(1, c.getInt(0))
            }

            // 3 indices present
            val indices = mutableSetOf<String>()
            sqldb.query("PRAGMA index_list('damaged_stock_entries')").use { c ->
                while (c.moveToNext()) {
                    indices.add(c.getString(1))
                }
            }
            assertTrue("Expected >= 3 indices, got $indices", indices.size >= 3)

            sqldb.close()
            helper.close()
            dbFile.delete()
        }
    }

    @Test
    fun fullLifecycle_damage_restore_writeOff_writeOffDirectly_andIntegrityCheck() = runBlocking {
        val prod = seedProduct(id = "p_life", buyPrice = 40.0, initialStock = 20.0)

        // 1. Mark 6 damaged
        val dmgEntry = repo.markStockDamaged(
            productId = prod.id,
            quantity = 6.0,
            reason = DamagedStockReason.BROKEN.name,
            notes = "سقوط كرتونة",
            currentUser = admin
        )
        assertEquals(DamagedStockKind.DAMAGE.name, dmgEntry.kind)
        assertEquals(14.0, db.productDao().getProductById(prod.id)!!.currentStock, 0.001)
        assertEquals(6.0, repo.getDamagedBalancesSync().single { it.productId == prod.id }.rawBalance, 0.001)

        // 2. Restore 2 back to sellable stock
        val restoreEntry = repo.restoreDamagedStock(
            productId = prod.id,
            quantity = 2.0,
            notes = "تبين أنها سليمة",
            currentUser = admin
        )
        assertEquals(DamagedStockKind.RESTORE.name, restoreEntry.kind)
        assertEquals(16.0, db.productDao().getProductById(prod.id)!!.currentStock, 0.001)
        assertEquals(4.0, repo.getDamagedBalancesSync().single { it.productId == prod.id }.rawBalance, 0.001)

        // 3. Write off 3 from damaged balance (no stock movement, no cash movement)
        val woEntry = repo.writeOffDamagedStock(
            productId = prod.id,
            quantity = 3.0,
            reason = DamagedStockReason.EXPIRED.name,
            notes = "إعدام تالف",
            currentUser = admin
        )
        assertEquals(DamagedStockKind.WRITE_OFF.name, woEntry.kind)
        assertEquals(16.0, db.productDao().getProductById(prod.id)!!.currentStock, 0.001)
        assertEquals(1.0, repo.getDamagedBalancesSync().single { it.productId == prod.id }.rawBalance, 0.001)

        // 4. Write off 2 directly from sellable stock (creates DAMAGE + WRITE_OFF + -2 stock movement)
        val (_, directWo) = repo.writeOffDirectly(
            productId = prod.id,
            quantity = 2.0,
            reason = DamagedStockReason.LOST.name,
            notes = "فقدان مباشر",
            currentUser = admin
        )
        assertEquals(DamagedStockKind.WRITE_OFF.name, directWo.kind)
        assertEquals(14.0, db.productDao().getProductById(prod.id)!!.currentStock, 0.001)
        assertEquals(1.0, repo.getDamagedBalancesSync().single { it.productId == prod.id }.rawBalance, 0.001)

        // Verify movement types exist
        val movements = db.stockMovementDao().getMovementsForProduct(prod.id).first()
        assertTrue(movements.any { it.type == StockMovementType.DAMAGE.name && it.quantityChange == -6.0 })
        assertTrue(movements.any { it.type == StockMovementType.DAMAGE_RESTORE.name && it.quantityChange == 2.0 })

        // Verify zero integrity discrepancies
        val discrepancies = IntegrityChecker(db).checkAll()
        assertTrue(
            "Expected empty discrepancies, got:\n${IntegrityChecker.formatReportAr(discrepancies)}",
            discrepancies.isEmpty()
        )
    }

    @Test
    fun validationGuards_permissions_serviceRejection_negativeStock_andIdempotency() = runBlocking {
        val prod = seedProduct(id = "p_guard", buyPrice = 30.0, initialStock = 5.0)
        val svc = seedProduct(id = "s_guard", name = "خدمة تصميم", itemType = ItemType.SERVICE.name, buyPrice = 0.0, initialStock = 0.0)

        // Unauthorized user rejected
        val unauth = runCatching {
            repo.markStockDamaged(prod.id, 1.0, DamagedStockReason.BROKEN.name, "", currentUser = noAdjustUser)
        }
        assertTrue(unauth.isFailure)

        // SERVICE rejected
        val svcRes = runCatching {
            repo.markStockDamaged(svc.id, 1.0, DamagedStockReason.BROKEN.name, "", currentUser = admin)
        }
        assertTrue(svcRes.isFailure)

        // Qty <= 0 rejected
        assertTrue(runCatching { repo.markStockDamaged(prod.id, 0.0, DamagedStockReason.BROKEN.name, "", currentUser = admin) }.isFailure)
        assertTrue(runCatching { repo.markStockDamaged(prod.id, -2.0, DamagedStockReason.BROKEN.name, "", currentUser = admin) }.isFailure)

        // Exceeding sellable stock rejected when allowNegativeStock == false
        assertTrue(runCatching { repo.markStockDamaged(prod.id, 6.0, DamagedStockReason.BROKEN.name, "", currentUser = admin) }.isFailure)

        // Idempotency with same entryId
        val fixedId = "dmg_idem_1"
        val e1 = repo.markStockDamaged(prod.id, 2.0, DamagedStockReason.BROKEN.name, "مرتين", admin, entryId = fixedId)
        val e2 = repo.markStockDamaged(prod.id, 2.0, DamagedStockReason.BROKEN.name, "مرتين", admin, entryId = fixedId)
        assertEquals(e1.id, e2.id)
        assertEquals(3.0, db.productDao().getProductById(prod.id)!!.currentStock, 0.001)
        assertEquals(2.0, repo.getDamagedBalancesSync().single { it.productId == prod.id }.rawBalance, 0.001)

        // Restore/WriteOff > damaged balance rejected
        assertTrue(runCatching { repo.restoreDamagedStock(prod.id, 3.0, "", currentUser = admin) }.isFailure)
        assertTrue(runCatching { repo.writeOffDamagedStock(prod.id, 3.0, DamagedStockReason.EXPIRED.name, "", currentUser = admin) }.isFailure)

        // allowNegativeStock == true allows marking > available
        db.storeSettingsDao().upsertSettings(
            StoreSettingsEntity(id = 1, allowNegativeStock = true, currencySymbol = "ج.م")
        )
        repo.markStockDamaged(prod.id, 5.0, DamagedStockReason.OTHER.name, "مسموح سالب", currentUser = admin)
        assertEquals(-2.0, db.productDao().getProductById(prod.id)!!.currentStock, 0.001)
        assertEquals(7.0, repo.getDamagedBalancesSync().single { it.productId == prod.id }.rawBalance, 0.001)
    }

    @Test
    fun financialImpact_damageAloneNoProfitDrop_writeOffDropsProfitWithoutCashImpact_andValuationExcludesDamaged() = runBlocking {
        val prod = seedProduct(id = "p_fin", name = "صنف مالي", buyPrice = 100.0, sellPrice = 150.0, initialStock = 10.0)
        val initialCash = db.accountDao().getAccountById(mainAccount.id)!!.balance
        val initialTxCount = db.accountDao().getAllTransactions().first().size

        // DAMAGE 4 units (cost 400) -> does NOT affect profit or cash
        repo.markStockDamaged(prod.id, 4.0, DamagedStockReason.BROKEN.name, "تالف فقط", admin)
        val woAfterDamage = repo.getDamagedWriteOffSummaryBetween(0L, Long.MAX_VALUE)
        assertEquals(0.0, woAfterDamage.totalLoss, 0.001)
        val pnlAfterDamage = ProfitCalculator.fromSqlAggregates(
            salesAgg = db.saleDao().getSalesPeriodAggregateSync(0L, Long.MAX_VALUE),
            cogsAgg = db.saleDao().getSaleItemsCogsAggregateSync(0L, Long.MAX_VALUE),
            returnsSummary = db.returnDao().getReturnsPeriodSummarySync(0L, Long.MAX_VALUE),
            returnItemsAgg = db.returnDao().getReturnItemsPeriodAggregateSync(0L, Long.MAX_VALUE),
            expensesSummary = db.expenseDao().getExpensesPeriodSummarySync(0L, Long.MAX_VALUE),
            incomesSummary = db.incomeDao().getIncomesPeriodSummarySync(0L, Long.MAX_VALUE),
            damagedWriteOffLoss = woAfterDamage.totalLoss,
            damagedWriteOffCount = woAfterDamage.entryCount
        )
        assertEquals(0.0, pnlAfterDamage.netProfit, 0.001)
        assertEquals(initialCash, db.accountDao().getAccountById(mainAccount.id)!!.balance, 0.001)
        assertEquals(initialTxCount, db.accountDao().getAllTransactions().first().size)

        // WRITE_OFF 2 of those 4 units (cost 200) -> reduces netProfit by 200, ZERO cash impact
        repo.writeOffDamagedStock(prod.id, 2.0, DamagedStockReason.EXPIRED.name, "منتهي", currentUser = admin)
        val woAfterWriteOff = repo.getDamagedWriteOffSummaryBetween(0L, Long.MAX_VALUE)
        assertEquals(200.0, woAfterWriteOff.totalLoss, 0.001)
        assertEquals(1, woAfterWriteOff.entryCount)
        assertEquals(2.0, woAfterWriteOff.totalQty, 0.001)

        val pnlAfterWriteOff = ProfitCalculator.fromSqlAggregates(
            salesAgg = db.saleDao().getSalesPeriodAggregateSync(0L, Long.MAX_VALUE),
            cogsAgg = db.saleDao().getSaleItemsCogsAggregateSync(0L, Long.MAX_VALUE),
            returnsSummary = db.returnDao().getReturnsPeriodSummarySync(0L, Long.MAX_VALUE),
            returnItemsAgg = db.returnDao().getReturnItemsPeriodAggregateSync(0L, Long.MAX_VALUE),
            expensesSummary = db.expenseDao().getExpensesPeriodSummarySync(0L, Long.MAX_VALUE),
            incomesSummary = db.incomeDao().getIncomesPeriodSummarySync(0L, Long.MAX_VALUE),
            damagedWriteOffLoss = woAfterWriteOff.totalLoss,
            damagedWriteOffCount = woAfterWriteOff.entryCount
        )
        assertEquals(-200.0, pnlAfterWriteOff.netProfit, 0.001)
        assertEquals(initialCash, db.accountDao().getAccountById(mainAccount.id)!!.balance, 0.001)
        assertEquals(initialTxCount, db.accountDao().getAllTransactions().first().size)

        // Inventory valuation excludes damaged stock (sellable = 6 * 100 = 600; damaged pending = 2 * 100 = 200)
        val invData = ReportDataLoader.load(
            db = db,
            repository = repo,
            type = ReportExportType.INVENTORY_AND_LOW_STOCK,
            bounds = DateRangeBounds(DateRangeType.ALL_TIME, 0L, Long.MAX_VALUE, "الكل"),
            actor = admin
        )
        val row = invData.inventoryRows.single { it.product.id == prod.id }
        assertEquals(6.0, row.physicalStock, 0.001)
        assertEquals(600.0, row.costValue ?: 0.0, 0.001)
        assertEquals(2.0, row.damagedPendingQty, 0.001)
        assertEquals(200.0, row.damagedPendingCostValue ?: 0.0, 0.001)
    }

    @Test
    fun syncCodecRoundTrip_andChronologicalOverdrawRecordsSyncConflictPreservingAllEvents() = runBlocking {
        val prod = seedProduct(id = "p_sync_dmg", buyPrice = 25.0, initialStock = 10.0)
        val base = DamagedStockEntryEntity(
            id = "e_dmg_1",
            productId = prod.id,
            productName = prod.name,
            kind = DamagedStockKind.DAMAGE.name,
            quantity = 3.0,
            unitCost = 25.0,
            reason = DamagedStockReason.BROKEN.name,
            notes = "جهاز أ",
            createdAt = 1000L,
            createdBy = "admin",
            deviceId = "dev_a"
        )
        // FullSyncCodec round-trip
        val encoded = FullSyncCodec.encodeDamagedStockEntry(base)
        val decoded = FullSyncCodec.decodeDamagedStockEntry(encoded)
        assertEquals(base.id, decoded.id)
        assertEquals(base.productId, decoded.productId)
        assertEquals(base.kind, decoded.kind)
        assertEquals(base.quantity, decoded.quantity, 0.0001)
        assertEquals(base.unitCost, decoded.unitCost, 0.0001)
        assertEquals(base.reason, decoded.reason)

        // Two devices concurrently restore 2 and write off 2 against 3 damaged
        val restoreDevA = base.copy(id = "e_res_a", kind = DamagedStockKind.RESTORE.name, quantity = 2.0, createdAt = 2000L, deviceId = "dev_a")
        val writeOffDevB = base.copy(id = "e_wo_b", kind = DamagedStockKind.WRITE_OFF.name, quantity = 2.0, createdAt = 2500L, deviceId = "dev_b")

        db.damagedStockDao().insertEntryIgnore(base)
        db.damagedStockDao().insertEntryIgnore(restoreDevA)
        db.damagedStockDao().insertEntryIgnore(writeOffDevB)

        LedgerRecomputer(db).recomputeAll()

        // All 3 events preserved
        val all = db.damagedStockDao().getAllEntriesSync()
        assertEquals(3, all.size)

        // Conflict recorded for overdraw
        val conflicts = db.syncDao().getAllConflicts()
        assertTrue(
            "Expected TYPE_DAMAGED_STOCK_OVERDRAW conflict, got: ${conflicts.map { it.type }}",
            conflicts.any { it.type == SyncConflictEntity.TYPE_DAMAGED_STOCK_OVERDRAW && it.entityId == prod.id }
        )
    }

    @Test
    fun backupRestoreRoundTrip_andLegacyBackupWithoutDamagedTable() = runBlocking {
        val prod = seedProduct(id = "p_bkp_dmg", buyPrice = 35.0, initialStock = 10.0)
        repo.markStockDamaged(prod.id, 3.0, DamagedStockReason.BROKEN.name, "نسخة", currentUser = admin)
        repo.writeOffDamagedStock(prod.id, 1.0, DamagedStockReason.EXPIRED.name, "هالك", currentUser = admin)

        val backupJson = BackupHelper.createFullBackupJson(db)
        assertTrue(JSONObject(backupJson).has("damaged_stock_entries"))

        // Wipe and restore
        db.damagedStockDao().deleteAllEntries()
        assertEquals(0, db.damagedStockDao().getAllEntriesSync().size)

        val outcome = BackupHelper.restoreBackupJsonWithDetails(db, backupJson)
        assertTrue("Restore failed: ${outcome.message}", outcome.success)
        assertEquals(2, db.damagedStockDao().getAllEntriesSync().size)
        assertEquals(2.0, repo.getDamagedBalancesSync().single { it.productId == prod.id }.rawBalance, 0.001)

        // Legacy backup without damaged_stock_entries still restores cleanly
        val legacyJson = JSONObject(backupJson).apply { remove("damaged_stock_entries") }.toString()
        val legacyOutcome = BackupHelper.restoreBackupJsonWithDetails(db, legacyJson)
        assertTrue("Legacy restore failed: ${legacyOutcome.message}", legacyOutcome.success)
    }

    @Test
    fun pdfAndExcelExports_includeDamagedWriteOffLossAndReportSection() = runBlocking {
        val prod = seedProduct(id = "p_exp_dmg", name = "صنف تصدير", buyPrice = 60.0, initialStock = 10.0)
        repo.markStockDamaged(prod.id, 3.0, DamagedStockReason.BROKEN.name, "تالف", currentUser = admin)
        repo.writeOffDamagedStock(prod.id, 1.0, DamagedStockReason.EXPIRED.name, "منتهي", currentUser = admin)

        val bounds = DateRangeBounds(DateRangeType.ALL_TIME, 0L, Long.MAX_VALUE, "الكل")
        val dmgData = ReportDataLoader.load(db, repo, ReportExportType.DAMAGED_AND_WRITEOFF, bounds, admin)
        val pnlData = ReportDataLoader.load(db, repo, ReportExportType.COMPREHENSIVE_PNL, bounds, admin)

        assertEquals(60.0, pnlData.unifiedReport?.damagedWriteOffLoss ?: 0.0, 0.001)
        assertEquals(2.0, dmgData.damagedPendingTotalQty, 0.001)
        assertEquals(120.0, dmgData.damagedPendingTotalCostValue ?: 0.0, 0.001)
        assertNotNull(dmgData.damagedWriteOffSummary)
        assertEquals(60.0, dmgData.damagedWriteOffSummary!!.totalLoss, 0.001)

        val pdfFile = File(context.cacheDir, "p3_dmg_${UUID.randomUUID()}.pdf")
        val xlsxFile = File(context.cacheDir, "p3_dmg_${UUID.randomUUID()}.xlsx")
        val pnlPdfFile = File(context.cacheDir, "p3_pnl_${UUID.randomUUID()}.pdf")
        val pnlXlsxFile = File(context.cacheDir, "p3_pnl_${UUID.randomUUID()}.xlsx")
        try {
            val (pdfRows, pdfPages) = ReportPdfExporter.export(context, db, dmgData, pdfFile)
            val pdfHeader = if (pdfFile.exists()) pdfFile.readBytes().take(5).toByteArray().toString(Charsets.US_ASCII) else ""
            assertTrue(
                "PDF export invalid: exists=${pdfFile.exists()} len=${pdfFile.length()} header=$pdfHeader pages=$pdfPages rows=$pdfRows",
                pdfFile.exists() && pdfFile.length() > 50 && pdfHeader == "%PDF-" && pdfPages >= 1 && pdfRows >= 1
            )

            val (xlsxRows, xlsxSheets) = ReportExcelExporter.export(db, dmgData, xlsxFile)
            assertTrue(
                "XLSX export invalid: exists=${xlsxFile.exists()} len=${xlsxFile.length()} sheets=$xlsxSheets rows=$xlsxRows",
                xlsxFile.exists() && xlsxFile.length() > 200 && xlsxSheets == 2 && xlsxRows >= 2
            )

            val (_, pnlPdfPages) = ReportPdfExporter.export(context, db, pnlData, pnlPdfFile)
            assertTrue(
                "PnL PDF invalid: exists=${pnlPdfFile.exists()} len=${pnlPdfFile.length()} pages=$pnlPdfPages",
                pnlPdfFile.exists() && pnlPdfFile.length() > 50 && pnlPdfPages >= 1
            )

            val (_, pnlXlsxSheets) = ReportExcelExporter.export(db, pnlData, pnlXlsxFile)
            assertTrue(
                "PnL XLSX invalid: exists=${pnlXlsxFile.exists()} len=${pnlXlsxFile.length()} sheets=$pnlXlsxSheets",
                pnlXlsxFile.exists() && pnlXlsxFile.length() > 200 && pnlXlsxSheets >= 1
            )
        } finally {
            pdfFile.delete()
            xlsxFile.delete()
            pnlPdfFile.delete()
            pnlXlsxFile.delete()
        }
    }
}
