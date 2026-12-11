package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.ConnectToStoreResult
import com.example.cloud.InMemoryDriveSyncTransport
import com.example.cloud.InitialSyncChoice
import com.example.cloud.SyncEngine
import com.example.cloud.SyncKeyStore
import com.example.data.local.AppDatabase
import com.example.data.model.CategoryEntity
import com.example.data.model.Permissions
import com.example.data.model.ProductEntity
import com.example.data.model.StockMovementType
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.data.repository.StoreRepository
import com.example.util.excel.DuplicateBarcodePolicy
import com.example.util.excel.IssueSeverity
import com.example.util.excel.ProductExcelManager
import com.example.util.excel.ProductExcelMapper
import com.example.util.excel.ProductImportMode
import com.example.util.excel.ProductImportOptions
import com.example.util.excel.StreamingSheetSpec
import com.example.util.excel.StreamingSpreadsheetReader
import com.example.util.excel.StreamingXlsxWorkbook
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
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * اختبارات الجزء 2: استيراد وتصدير المنتجات المتدفق (Excel .xlsx و CSV) + فحص الباركودات المكررة.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ProductExcelImportExportTest {

    private lateinit var app: MatgariApp
    private lateinit var db: AppDatabase
    private lateinit var repo: StoreRepository
    private lateinit var tempDir: File

    private val adminUser = UserEntity(
        id = "u_admin",
        username = "admin",
        fullName = "مدير المتجر",
        role = UserRole.ADMIN.name,
        permissions = Permissions.getAllPermissions().joinToString(",")
    )

    private val cashierUser = UserEntity(
        id = "u_sales",
        username = "cashier",
        fullName = "كاشير المبيعات",
        role = UserRole.SALES.name,
        permissions = Permissions.getDefaultPermissionsForRole(UserRole.SALES).joinToString(",")
    )

    private val warehouseNoCostUser = UserEntity(
        id = "u_wh",
        username = "warehouse",
        fullName = "أمين المخزن",
        role = UserRole.WAREHOUSE.name,
        permissions = Permissions.getDefaultPermissionsForRole(UserRole.WAREHOUSE).joinToString(",")
    )

    private val editorNoStockNoCostUser = UserEntity(
        id = "u_editor_limited",
        username = "editor",
        fullName = "محرر أصناف محدود",
        role = UserRole.CUSTOM.name,
        permissions = setOf(Permissions.PRODUCTS_VIEW, Permissions.PRODUCTS_EDIT).joinToString(",")
    )

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        repo = StoreRepository(db)
        tempDir = File(app.cacheDir, "excel_tests_${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        db.close()
        tempDir.deleteRecursively()
    }

    @Test
    fun templateGeneration_hasTextFormattedBarcodeAndInstructionsSheet_andImportsCleanly() = runBlocking {
        val templateFile = File(tempDir, "template.xlsx")
        ProductExcelManager.generateTemplateXlsx(templateFile, includeCostColumn = true)
        assertTrue(templateFile.exists() && templateFile.length() > 500)

        // تحقق من وجود تنسيق النص الصريح numFmtId="49" داخل styles.xml
        val stylesXml = readZipEntryText(templateFile, "xl/styles.xml")
        assertTrue("styles.xml must define explicit Text (@) numFmtId=49", stylesXml.contains("numFmtId=\"49\""))

        // تحقق من أن القارئ يتخطى ورقة «تعليمات» ويقرأ صفي المثال بنجاح ويحافظ على الأصفار البادئة
        val preview = repo.previewProductsExcelImport(
            file = templateFile,
            currentUser = adminUser
        )
        assertEquals(2, preview.totalDataRows)
        assertEquals(2, preview.newCount)
        assertEquals(0, preview.errorCount)

        val result = repo.importProductsFromExcel(
            context = app,
            file = templateFile,
            currentUser = adminUser
        )
        assertEquals(2, result.addedCount)
        assertEquals(0, result.errorCount)
        assertNotNull("Verified safety backup must be created before writing", result.safetyBackupPath)
        assertTrue(File(result.safetyBackupPath!!).exists())

        val tea = db.productDao().getProductByBarcode("0012345678905")
        assertNotNull("Leading zero barcode must be preserved exactly", tea)
        assertEquals("0012345678905", tea!!.barcode)
        assertEquals(60.0, tea.currentStock, 0.001)
    }

    @Test
    fun realExcelStyleXlsx_withSharedStringsRichTextSerialDatesSkippedCellsFormulasAndMultipleSheets() = runBlocking {
        val excelFile = File(tempDir, "real_excel.xlsx")
        createRealExcelStyleXlsx(excelFile)

        val res = repo.importProductsFromExcel(
            context = app,
            file = excelFile,
            currentUser = adminUser
        )
        assertEquals(0, res.errorCount)
        assertEquals(2, res.addedCount)

        val p1 = db.productDao().getProductByBarcode("0098765432101")
        assertNotNull("Rich-text sharedStrings product must be imported", p1)
        assertEquals("لبن جهينة كامل الدسم", p1!!.name)
        assertEquals(45.5, p1.sellPrice, 0.001) // cached formula <v>45.5</v>, ignoring <f>
        assertEquals(12.0, p1.currentStock, 0.001)
        assertTrue(p1.hasExpiry)
        assertEquals("2026-12-31", ProductExcelMapper.formatDateIso(p1.expiryDate))

        val p2 = db.productDao().getProductByBarcode("6229999999991")
        assertNotNull("Second data sheet must also be imported while skipping تعليمات", p2)
        assertEquals("عصير بيتي مانجو", p2!!.name)
        assertEquals(18.0, p2.sellPrice, 0.001)
    }

    @Test
    fun utf8CsvWithBom_arabicIndicDigits_normalizedCategories_andScientificNotationWarning() = runBlocking {
        // إنشاء تصنيف مسبق بهمزة مختلفة للتأكد من عدم تكرار التصنيف عند التطبيع
        db.categoryDao().insertCategory(CategoryEntity(id = "cat_existing", name = "الألبان"))

        val csvFile = File(tempDir, "products_ar.csv")
        val csvContent = buildString {
            append("\uFEFF") // UTF-8 BOM
            append("اسم المنتج,الباركود,كود الصنف,التصنيف,سعر الشراء,سعر البيع,الكمية,نشط,النوع\n")
            append("\"جبنة بيضاء ٥٠٠ جم\",\"0055500011122\",\"SKU-AR-1\",\"الالبان\",\"١٠٠٫٥٠\",\"١٢٥٫٧٥\",\"٢٠\",\"نعم\",\"منتج\"\n")
            append("\"منتج باركود علمي\",\"6.22E+12\",\"SKU-SCI\",\"ألبان   جديدة\",\"50\",\"40\",\"5\",\"لا\",\"منتج\"\n")
        }
        csvFile.writeText(csvContent, Charsets.UTF_8)

        val errReport = File(tempDir, "warnings_report.xlsx")
        val preview = repo.previewProductsExcelImport(
            file = csvFile,
            fileNameHint = "products_ar.csv",
            currentUser = adminUser,
            errorReportOutputFile = errReport
        )
        assertEquals(StreamingSpreadsheetReader.FileFormat.CSV, preview.fileFormat)
        assertEquals(2, preview.totalDataRows)
        assertEquals(2, preview.newCount)
        assertEquals(0, preview.errorCount)
        assertTrue("Scientific notation barcode + sell<buy must produce >= 2 warnings", preview.warningCount >= 2)
        assertNotNull(preview.errorReportFile)
        assertTrue(preview.errorReportFile!!.exists())

        val result = repo.importProductsFromExcel(
            context = app,
            file = csvFile,
            fileNameHint = "products_ar.csv",
            currentUser = adminUser
        )
        assertEquals(2, result.addedCount)

        val cheese = db.productDao().getProductByBarcode("0055500011122")!!
        assertEquals("cat_existing", cheese.categoryId) // matched normalized "الألبان" vs "الالبان" without duplicating
        assertEquals(100.50, cheese.buyPrice, 0.001)
        assertEquals(125.75, cheese.sellPrice, 0.001)
        assertEquals(20.0, cheese.currentStock, 0.001)
        assertTrue(cheese.isActive)

        val sci = db.productDao().getProductBySku("SKU-SCI")!!
        assertFalse(sci.isActive)
        // فقط تصنيفان: "الألبان" الموجود + "ألبان جديدة" الجديد
        assertEquals(2, db.categoryDao().getAllCategoriesList().size)
    }

    @Test
    fun duplicateBarcodes_rejectedByDefault_allowedWithWarningWhenConfigured_andDetectedByInspector() = runBlocking {
        // منتج موجود في القاعدة
        db.productDao().insertProduct(ProductEntity(id = "p_db", name = "منتج أصلي", barcode = "6220001112223"))

        val csv = File(tempDir, "dups.csv")
        csv.writeText(
            "اسم المنتج,الباركود,سعر البيع\n" +
                "منتج جديد سليم,6220001112224,25\n" +
                "منتج مكرر مع نفس الملف,6220001112224,30\n" +
                "منتج جديد آخر,6220001112225,40\n",
            Charsets.UTF_8
        )

        // 1. الافتراضي: رفض الصف المكرر داخل الملف مع استمرار الصفوف السليمة
        val errFile = File(tempDir, "dup_errors.xlsx")
        val resReject = repo.importProductsFromExcel(
            context = app,
            file = csv,
            currentUser = adminUser,
            options = ProductImportOptions(
                mode = ProductImportMode.ADD_ONLY,
                duplicateBarcodePolicy = DuplicateBarcodePolicy.REJECT_ROW
            ),
            errorReportOutputFile = errFile
        )
        assertEquals(2, resReject.addedCount)
        assertEquals(1, resReject.errorCount)
        assertNotNull(resReject.errorReportFile)

        // 2. أداة فحص الباركودات المكررة تكتشف التكرار (مثلاً بعد مزامنة جهازين) وتسمح بإصلاحه
        db.productDao().insertProduct(ProductEntity(id = "p_sync_dup", name = "منتج من جهاز آخر", barcode = "6220001112223"))
        val dupGroups = repo.findDuplicateBarcodes(adminUser)
        assertEquals(1, dupGroups.size)
        assertEquals("6220001112223", dupGroups.first().barcode)
        assertEquals(2, dupGroups.first().products.size)

        // إصلاح التكرار
        repo.resolveDuplicateBarcode("p_sync_dup", "6220001119999", adminUser)
        assertTrue("Duplicates should be resolved after edit", repo.findDuplicateBarcodes(adminUser).isEmpty())
    }

    @Test
    fun mixedValidAndInvalidRows_continuesByDefault_andStopsWhenStopOnFirstErrorChecked() = runBlocking {
        val csv = File(tempDir, "mixed.csv")
        csv.writeText(
            "اسم المنتج,سعر البيع,الباركود\n" +
                "صنف سليم 1,50,100001\n" +
                ",30,100002\n" + // خطأ: اسم فارغ
                "صنف سعر غير رقمي,abc,100003\n" + // خطأ: سعر غير رقمي
                "صنف سعر سالب,-15,100004\n" + // خطأ: سعر سالب
                "صنف سليم 2,80,100005\n",
            Charsets.UTF_8
        )

        // 1. إيقاف عند أول خطأ (في وضع المعاينة أولاً)
        val stopPreview = repo.previewProductsExcelImport(
            file = csv,
            currentUser = adminUser,
            options = ProductImportOptions(stopOnFirstError = true)
        )
        assertEquals(1, stopPreview.newCount)
        assertEquals(1, stopPreview.errorCount)

        // 2. الوضع العادي: السليم ينجح والفاسد يُسجل في ملف الأخطاء
        val errReport = File(tempDir, "mixed_errors.xlsx")
        val res = repo.importProductsFromExcel(
            context = app,
            file = csv,
            currentUser = adminUser,
            options = ProductImportOptions(stopOnFirstError = false),
            errorReportOutputFile = errReport
        )
        assertEquals(2, res.addedCount)
        assertEquals(3, res.errorCount)
        assertNotNull(res.errorReportFile)
        assertTrue(res.errorReportFile!!.exists())
    }

    @Test
    fun midImportCancellation_stopsCleanlyAndKeepsEarlierCommittedBatchesIntact() = runBlocking {
        // إنشاء ملف CSV من 1200 صف؛ مع batchSize=200 نلغي بعد إتمام دفعتين (400 صف)
        val csv = File(tempDir, "cancel_1200.csv")
        csv.bufferedWriter(Charsets.UTF_8).use { w ->
            w.write("اسم المنتج,الباركود,سعر البيع\n")
            for (i in 1..1200) {
                w.write("منتج $i,BC-${100000 + i},25\n")
            }
        }

        val cancelFlag = AtomicBoolean(false)
        val result = repo.importProductsFromExcel(
            context = app,
            file = csv,
            currentUser = adminUser,
            options = ProductImportOptions(batchSize = 200),
            isCancelled = { cancelFlag.get() },
            onProgress = { progress ->
                if (progress.committedBatches >= 2) {
                    cancelFlag.set(true)
                }
            }
        )

        assertTrue("Result must report cancelled = true", result.cancelled)
        assertTrue("Earlier batches must remain committed (>= 400)", result.addedCount >= 400)
        assertTrue("Import must stop before all 1200 rows", result.addedCount < 1200)
        assertEquals(result.addedCount, db.productDao().getProductCount())
    }

    @Test
    fun stockImport_createsStockMovements_andMatchesDerivedStockAfterTwoDeviceSync() = runBlocking {
        val dbA = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        val dbB = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        val repoA = StoreRepository(dbA)
        val transport = InMemoryDriveSyncTransport()
        app.getSharedPreferences("ks_excel_sync_a", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("ks_excel_sync_b", Context.MODE_PRIVATE).edit().clear().commit()
        val ksA = SyncKeyStore(app, "ks_excel_sync_a")
        val ksB = SyncKeyStore(app, "ks_excel_sync_b")
        val engineA = SyncEngine(dbA, transport, ksA, { "dev_excel_A" }, { "جهاز A" })
        val engineB = SyncEngine(dbB, transport, ksB, { "dev_excel_B" }, { "جهاز B" })

        try {
            // 1. إنشاء المتجر على جهاز A ومزامنته مع جهاز B
            assertTrue(engineA.createNewStore("tok", "store_excel", "متجري", "SyncPass#2026").isSuccess)
            val connectRes = engineB.connectToExistingStore(
                accessToken = "tok",
                syncPassword = "SyncPass#2026",
                initialChoice = InitialSyncChoice.USE_CLOUD,
                createSafetyBackup = { File(tempDir, "sb.json").apply { writeText("{}") }.absolutePath }
            )
            assertTrue(connectRes.getOrNull() is ConnectToStoreResult.Connected)

            // 2. استيراد منتجات جديدة بكميات افتتاحية على جهاز A
            val csv1 = File(tempDir, "sync_stock_1.csv")
            csv1.writeText(
                "اسم المنتج,الباركود,سعر البيع,الكمية\n" +
                    "سكر الأسرة 1 كجم,6221111111111,35,50\n" +
                    "أرز الضحى 1 كجم,6222222222222,42,30\n",
                Charsets.UTF_8
            )
            val res1 = repoA.importProductsFromExcel(
                context = app,
                file = csv1,
                currentUser = adminUser
            )
            assertEquals(2, res1.addedCount)

            // تحقق من إنشاء حركات INITIAL_STOCK
            val movementsA1 = dbA.stockMovementDao().getAllMovements().first()
            assertEquals(2, movementsA1.size)
            assertTrue(movementsA1.all { it.type == StockMovementType.INITIAL_STOCK.name })

            // 3. تحديث كمية السكر من 50 إلى 35 بالاستيراد (تسوية -15)
            val csv2 = File(tempDir, "sync_stock_2.csv")
            csv2.writeText(
                "اسم المنتج,الباركود,الكمية\n" +
                    "سكر الأسرة 1 كجم,6221111111111,35\n",
                Charsets.UTF_8
            )
            val res2 = repoA.importProductsFromExcel(
                context = app,
                file = csv2,
                currentUser = adminUser,
                options = ProductImportOptions(mode = ProductImportMode.UPDATE_ONLY)
            )
            assertEquals(1, res2.updatedCount)

            // 4. مزامنة A -> السحابة -> B
            assertTrue(engineA.syncNow("tok").isSuccess)
            assertTrue(engineB.syncNow("tok").isSuccess)

            // 5. التحقق أن الرصيد المشتق على جهاز B يطابق تماماً جهاز A
            val sugarA = dbA.productDao().getProductByBarcode("6221111111111")!!
            val sugarB = dbB.productDao().getProductByBarcode("6221111111111")!!
            val riceB = dbB.productDao().getProductByBarcode("6222222222222")!!
            assertEquals(35.0, sugarA.currentStock, 0.001)
            assertEquals(35.0, sugarB.currentStock, 0.001)
            assertEquals(30.0, riceB.currentStock, 0.001)
        } finally {
            dbA.close()
            dbB.close()
        }
    }

    @Test
    fun rbacEnforcement_cashierCannotImport_noCostUserCannotExportOrOverwriteCost_noStockUserIgnoresStock() = runBlocking {
        // منتج مبدئي في القاعدة بتكلفة 80 ورصيد 10
        db.productDao().insertProduct(
            ProductEntity(
                id = "p_rbac",
                name = "ساعة ذكية",
                barcode = "6227777777777",
                buyPrice = 80.0,
                sellPrice = 150.0,
                currentStock = 10.0
            )
        )

        val csv = File(tempDir, "rbac.csv")
        csv.writeText(
            "اسم المنتج,الباركود,سعر الشراء,سعر البيع,الكمية\n" +
                "ساعة ذكية,6227777777777,999,160,500\n",
            Charsets.UTF_8
        )

        // 1. الكاشير (لا يملك PRODUCTS_EDIT) يُرفض بـ SecurityException
        try {
            repo.importProductsFromExcel(context = app, file = csv, currentUser = cashierUser)
            fail("Cashier without PRODUCTS_EDIT must be rejected with SecurityException")
        } catch (_: SecurityException) {
            // expected
        }

        // 2. تصدير بواسطة أمين المخزن (لا يملك PRODUCTS_VIEW_COST): عمود سعر الشراء غير موجود إطلاقاً
        val exportRes = repo.exportProductsToExcel(
            outputDir = tempDir,
            baseFileName = "export_no_cost",
            currentUser = warehouseNoCostUser
        )
        assertFalse(exportRes.includedCostColumn)
        val headerRow = mutableListOf<String>()
        StreamingSpreadsheetReader.streamRows(exportRes.files.first()) { _, _, rowNum, cells ->
            if (rowNum == 1) headerRow.addAll(cells)
        }
        assertFalse("Cost column must NOT appear for user without PRODUCTS_VIEW_COST", headerRow.any { it.contains("سعر الشراء") })

        // 3. مستخدم يملك PRODUCTS_EDIT فقط (بدون PRODUCTS_VIEW_COST وبدون INVENTORY_ADJUST):
        // يحدث سعر البيع فقط، ولا يغير سعر الشراء ولا الكمية ويبلغ المستخدم بذلك
        val resLimited = repo.importProductsFromExcel(
            context = app,
            file = csv,
            currentUser = editorNoStockNoCostUser
        )
        assertEquals(1, resLimited.updatedCount)
        assertTrue(resLimited.stockIgnoredNoPermission)
        assertTrue(resLimited.costIgnoredNoPermission)

        val updated = db.productDao().getProductById("p_rbac")!!
        assertEquals(160.0, updated.sellPrice, 0.001)
        assertEquals("buyPrice must remain untouched without PRODUCTS_VIEW_COST", 80.0, updated.buyPrice, 0.001)
        assertEquals("currentStock must remain untouched without INVENTORY_ADJUST", 10.0, updated.currentStock, 0.001)

        // تحقق من تسجيل سجل التدقيق
        val logs = db.auditLogDao().getAllLogs().first()
        assertTrue(logs.any { it.action.contains("استيراد منتجات") })
        assertTrue(logs.any { it.action.contains("تصدير منتجات") })
    }

    @Test
    fun exportAutoSplitsAcrossSheetsAndFiles_whenExceedingConfigurableThreshold() = runBlocking {
        // إدراج 125 منتج مع حد 50 صف لكل ورقة -> 3 أوراق (أو 3 ملفات عند splitIntoSeparateFiles=true)
        val batch = (1..125).map { i ->
            ProductEntity(
                id = String.format("p_%05d", i),
                name = "منتج تقسيم $i",
                barcode = String.format("00100000%05d", i),
                sellPrice = i * 1.5
            )
        }
        db.productDao().insertProducts(batch)

        // 1. تقسيم على عدة أوراق داخل ملف واحد
        val multiSheet = repo.exportProductsToExcel(
            outputDir = tempDir,
            baseFileName = "split_sheets",
            currentUser = adminUser,
            maxRowsPerSheet = 50,
            splitIntoSeparateFiles = false
        )
        assertEquals(125, multiSheet.totalExported)
        assertEquals(1, multiSheet.files.size)
        assertEquals(3, multiSheet.totalSheets)

        var readRows = 0
        val sheetNamesSeen = LinkedHashSet<String>()
        StreamingSpreadsheetReader.streamRows(multiSheet.files.first()) { sheetName, _, rowNum, _ ->
            sheetNamesSeen.add(sheetName)
            if (rowNum > 1) readRows++
        }
        assertEquals(3, sheetNamesSeen.size)
        assertEquals(125, readRows)

        // 2. تقسيم على عدة ملفات منفصلة
        val multiFile = repo.exportProductsToExcel(
            outputDir = tempDir,
            baseFileName = "split_files",
            currentUser = adminUser,
            maxRowsPerSheet = 50,
            splitIntoSeparateFiles = true
        )
        assertEquals(125, multiFile.totalExported)
        assertEquals(3, multiFile.files.size)
        assertTrue(multiFile.files.all { it.exists() && it.length() > 0L })
    }

    @Test
    fun benchmark_100kProducts_streamingExport_andReimportRoundTrip_and200kStreamingImport() = runBlocking {
        val runtime = Runtime.getRuntime()
        fun usedMb(): Long {
            System.gc()
            return (runtime.totalMemory() - runtime.freeMemory()) / (1024L * 1024L)
        }

        // =========================================================================
        // 1) تصدير 100,000 منتج متدفق + إعادة استيرادها (Round-trip)
        // =========================================================================
        val exportCount = 100_000
        db.runInTransaction {
            val sql = db.openHelper.writableDatabase
            val stmt = sql.compileStatement(
                "INSERT INTO products (id, name, sku, barcode, description, categoryId, brand, buyPrice, sellPrice, wholesalePrice, specialPrice, minAllowedPrice, minStock, maxStock, currentStock, unit, supplierId, isActive, hasExpiry, expiryDate, batchNumber, imageUri, itemType, recipeNotes, createdAt, updatedAt, deviceId) " +
                    "VALUES (?, ?, ?, ?, '', NULL, '', ?, ?, 0.0, 0.0, 0.0, 5.0, 1000.0, ?, 'قطعة', NULL, 1, 0, NULL, '', NULL, 'PRODUCT', '', 1700000000000, 1700000000000, NULL)"
            )
            for (i in 1..exportCount) {
                stmt.clearBindings()
                stmt.bindString(1, String.format("p_%06d", i))
                stmt.bindString(2, "منتج اختبار $i")
                stmt.bindString(3, String.format("SKU-%06d", i))
                stmt.bindString(4, String.format("00622%08d", i))
                stmt.bindDouble(5, 10.0 + (i % 50))
                stmt.bindDouble(6, 20.0 + (i % 50))
                stmt.bindDouble(7, (i % 100).toDouble())
                stmt.executeInsert()
            }
            stmt.close()
        }
        assertEquals(exportCount, db.productDao().getProductCount())

        val memBeforeExport = usedMb()
        val exportStart = System.currentTimeMillis()
        val exportRes = ProductExcelManager.exportProductsStreaming(
            db = db,
            repository = repo,
            outputDir = tempDir,
            baseFileName = "bench_100k",
            actor = adminUser,
            compressionLevel = Deflater.BEST_SPEED
        )
        val exportMs = System.currentTimeMillis() - exportStart
        val memAfterExport = usedMb()

        assertEquals(exportCount, exportRes.totalExported)
        assertEquals(1, exportRes.files.size)
        val exportedFile = exportRes.files.first()
        assertTrue(exportedFile.exists() && exportedFile.length() > 100_000L)
        println(
            "BENCHMARK_100K_EXPORT: rows=$exportCount, elapsedMs=$exportMs, fileSizeKB=${exportedFile.length() / 1024}, " +
                "heapBeforeMB=$memBeforeExport, heapAfterMB=$memAfterExport, heapDeltaMB=${memAfterExport - memBeforeExport}"
        )

        // إعادة استيراد الـ 100,000 منتج إلى قاعدة بيانات جديدة للتحقق من Round-Trip الكامل
        val dbRoundTrip = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val repoRoundTrip = StoreRepository(dbRoundTrip)
        try {
            val rtStart = System.currentTimeMillis()
            val rtRes = ProductExcelManager.executeImport(
                context = app,
                db = dbRoundTrip,
                repository = repoRoundTrip,
                file = exportedFile,
                actor = adminUser,
                options = ProductImportOptions(batchSize = 2000, requireSafetyBackup = false)
            )
            val rtMs = System.currentTimeMillis() - rtStart
            assertEquals(exportCount, rtRes.addedCount)
            assertEquals(0, rtRes.errorCount)
            assertEquals(exportCount, dbRoundTrip.productDao().getProductCount())

            val sample1 = dbRoundTrip.productDao().getProductById("p_000001")!!
            assertEquals("0062200000001", sample1.barcode)
            assertEquals("منتج اختبار 1", sample1.name)
            assertEquals(11.0, sample1.buyPrice, 0.001)
            assertEquals(21.0, sample1.sellPrice, 0.001)

            val sampleLast = dbRoundTrip.productDao().getProductById("p_100000")!!
            assertEquals("0062200100000", sampleLast.barcode)
            println("BENCHMARK_100K_ROUNDTRIP_IMPORT: rows=$exportCount, elapsedMs=$rtMs")
        } finally {
            dbRoundTrip.close()
        }

        // =========================================================================
        // 2) استيراد 200,000 صف متدفق (Streaming 200k XLSX) وقياس الزمن والذاكرة
        // =========================================================================
        val rows200k = 200_000
        val file200k = File(tempDir, "bench_200k.xlsx")
        val spec = StreamingSheetSpec(
            name = "منتجات 200 الف",
            headers = listOf("اسم المنتج *", "الباركود", "كود الصنف (SKU)", "سعر الشراء", "سعر البيع"),
            colWidths = listOf(24.0, 18.0, 16.0, 14.0, 14.0),
            textColumnIndices = setOf(1, 2)
        )
        StreamingXlsxWorkbook(FileOutputStream(file200k), listOf(spec), Deflater.BEST_SPEED).use { wb ->
            wb.beginSheet(0).use { sheet ->
                for (i in 1..rows200k) {
                    sheet.writeRow(
                        listOf("منتج ضخم $i", String.format("00999%08d", i), String.format("B200-%06d", i), 15.0, 25.0),
                        useZebra = false
                    )
                }
            }
        }

        val db200k = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val repo200k = StoreRepository(db200k)
        try {
            val memBefore200k = usedMb()
            val start200k = System.currentTimeMillis()
            val res200k = ProductExcelManager.executeImport(
                context = app,
                db = db200k,
                repository = repo200k,
                file = file200k,
                actor = adminUser,
                options = ProductImportOptions(batchSize = 2000, requireSafetyBackup = false)
            )
            val elapsed200kMs = System.currentTimeMillis() - start200k
            val memAfter200k = usedMb()

            assertEquals(rows200k, res200k.addedCount)
            assertEquals(0, res200k.errorCount)
            assertEquals(rows200k, db200k.productDao().getProductCount())

            println(
                "BENCHMARK_200K_IMPORT: rows=$rows200k, elapsedMs=$elapsed200kMs, fileSizeKB=${file200k.length() / 1024}, " +
                    "heapBeforeMB=$memBefore200k, heapAfterMB=$memAfter200k, heapDeltaMB=${memAfter200k - memBefore200k}"
            )
        } finally {
            db200k.close()
        }
    }

    // -------------------------------------------------------------------------
    // Helpers for building a real-Microsoft-Excel-style .xlsx archive
    // -------------------------------------------------------------------------

    private fun createRealExcelStyleXlsx(file: File) {
        ZipOutputStream(FileOutputStream(file)).use { zos ->
            fun put(path: String, xml: String) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(xml.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }

            put(
                "[Content_Types].xml",
                """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                  <Default Extension="xml" ContentType="application/xml"/>
                </Types>
                """.trimIndent()
            )
            put(
                "_rels/.rels",
                """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
                </Relationships>
                """.trimIndent()
            )
            put(
                "xl/workbook.xml",
                """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                  <sheets>
                    <sheet name="تعليمات" sheetId="1" r:id="rId1"/>
                    <sheet name="الأصناف 1" sheetId="2" r:id="rId2"/>
                    <sheet name="الأصناف 2" sheetId="3" r:id="rId3"/>
                  </sheets>
                </workbook>
                """.trimIndent()
            )
            put(
                "xl/_rels/workbook.xml.rels",
                """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet2.xml"/>
                  <Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet3.xml"/>
                  <Relationship Id="rId4" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/sharedStrings" Target="sharedStrings.xml"/>
                  <Relationship Id="rId5" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
                </Relationships>
                """.trimIndent()
            )
            // Style index 1 = built-in date format numFmtId="14" (yyyy-mm-dd)
            put(
                "xl/styles.xml",
                """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <cellXfs count="2">
                    <xf numFmtId="0"/>
                    <xf numFmtId="14" applyNumberFormat="1"/>
                  </cellXfs>
                </styleSheet>
                """.trimIndent()
            )
            // sharedStrings with rich text (<r><t>) in index 6
            put(
                "xl/sharedStrings.xml",
                """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" count="10" uniqueCount="10">
                  <si><t>اسم المنتج</t></si>
                  <si><t>الباركود</t></si>
                  <si><t>سعر البيع</t></si>
                  <si><t>الكمية</t></si>
                  <si><t>تاريخ الانتهاء</t></si>
                  <si><t>له صلاحية</t></si>
                  <si><r><t xml:space="preserve">لبن جهينة </t></r><r><t>كامل الدسم</t></r></si>
                  <si><t>0098765432101</t></si>
                  <si><t>عصير بيتي مانجو</t></si>
                  <si><t>6229999999991</t></si>
                </sst>
                """.trimIndent()
            )
            // Sheet 1: تعليمات (يجب تجاهلها)
            put(
                "xl/worksheets/sheet1.xml",
                """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <sheetData>
                    <row r="1"><c r="A1" t="inlineStr"><is><t>ملاحظات عامة لا يجب استيرادها</t></is></c></row>
                  </sheetData>
                </worksheet>
                """.trimIndent()
            )
            // Sheet 2: لاحظ تخطي العمود C (فارغ) واستخدام صيغة مع قيمة محسوبة وتاريخ Excel تسلسلي 46387 (= 2026-12-31)
            put(
                "xl/worksheets/sheet2.xml",
                """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <sheetData>
                    <row r="1">
                      <c r="A1" t="s"><v>0</v></c>
                      <c r="B1" t="s"><v>1</v></c>
                      <c r="D1" t="s"><v>2</v></c>
                      <c r="E1" t="s"><v>3</v></c>
                      <c r="F1" t="s"><v>4</v></c>
                      <c r="G1" t="s"><v>5</v></c>
                    </row>
                    <row r="2">
                      <c r="A2" t="s"><v>6</v></c>
                      <c r="B2" t="s"><v>7</v></c>
                      <c r="D2"><f>40+5.5</f><v>45.5</v></c>
                      <c r="E2"><v>12</v></c>
                      <c r="F2" s="1"><v>46387</v></c>
                      <c r="G2" t="b"><v>1</v></c>
                    </row>
                  </sheetData>
                </worksheet>
                """.trimIndent()
            )
            // Sheet 3: ورقة بيانات ثانية
            put(
                "xl/worksheets/sheet3.xml",
                """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <sheetData>
                    <row r="1">
                      <c r="A1" t="s"><v>0</v></c>
                      <c r="B1" t="s"><v>1</v></c>
                      <c r="C1" t="s"><v>2</v></c>
                    </row>
                    <row r="2">
                      <c r="A2" t="s"><v>8</v></c>
                      <c r="B2" t="s"><v>9</v></c>
                      <c r="C2"><v>18</v></c>
                    </row>
                  </sheetData>
                </worksheet>
                """.trimIndent()
            )
        }
    }

    private fun readZipEntryText(zipFile: File, targetPath: String): String {
        java.util.zip.ZipFile(zipFile).use { zf ->
            val entry = zf.getEntry(targetPath) ?: return ""
            return zf.getInputStream(entry).bufferedReader(Charsets.UTF_8).readText()
        }
    }
}
