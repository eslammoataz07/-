package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.model.Permissions
import com.example.data.model.ProductEntity
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.data.repository.StoreRepository
import kotlinx.coroutines.flow.first
import com.example.ui.navigation.AppScreen
import com.example.util.barcode.BarcodeBitmapEncoder
import com.example.util.barcode.BarcodeLabelItem
import com.example.util.barcode.BarcodeLayoutMath
import com.example.util.barcode.BarcodePdfRenderer
import com.example.util.barcode.BarcodePrintConfig
import com.example.util.barcode.BarcodePrintMode
import com.example.util.barcode.BarcodeSymbology
import com.example.util.barcode.BarcodeTemplateStore
import com.example.util.barcode.BarcodeValidator
import com.example.util.barcode.InternalBarcodeGenerator
import com.example.util.barcode.LabelPriceMode
import com.example.util.barcode.LabelTextAlign
import com.example.util.barcode.PageSizePreset
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.EnumMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class BarcodePrintingAndGeneratorTest {

    private lateinit var context: Context
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "barcode_test_${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    // -------------------------------------------------------------------------
    // 1. EAN-13 & EAN-8 check digits, auto-fix, Arabic digits & symbology rules
    // -------------------------------------------------------------------------

    @Test
    fun ean13_and_ean8_checkDigits_validation_and_autoFix() {
        // GS1 standard EAN-13 test vectors
        assertEquals(1, BarcodeValidator.computeEan13CheckDigit("400638133393"))
        assertTrue(BarcodeValidator.isValidEan13("4006381333931"))
        assertFalse(BarcodeValidator.isValidEan13("4006381333930"))

        assertEquals(7, BarcodeValidator.computeEan13CheckDigit("590123412345"))
        assertTrue(BarcodeValidator.isValidEan13("5901234123457"))

        // Auto-fix 12 digits -> append check digit
        val fixed12 = BarcodeValidator.validateOrFixEan13("400638133393")
        assertTrue(fixed12.isValid)
        assertTrue(fixed12.wasAutoFixed)
        assertEquals("4006381333931", fixed12.normalizedValue)

        // Auto-fix wrong check digit on 13 digits
        val fixedWrong = BarcodeValidator.validateOrFixEan13("4006381333939")
        assertTrue(fixedWrong.isValid)
        assertTrue(fixedWrong.wasAutoFixed)
        assertEquals("4006381333931", fixedWrong.normalizedValue)

        // Arabic-Indic digits normalized automatically
        val arabicEan = BarcodeValidator.validateOrFixEan13("٤٠٠٦٣٨١٣٣٣٩٣")
        assertTrue(arabicEan.isValid)
        assertEquals("4006381333931", arabicEan.normalizedValue)

        // GS1 standard EAN-8 test vectors
        assertEquals(4, BarcodeValidator.computeEan8CheckDigit("9638507"))
        assertTrue(BarcodeValidator.isValidEan8("96385074"))
        assertFalse(BarcodeValidator.isValidEan8("96385079"))

        assertEquals(7, BarcodeValidator.computeEan8CheckDigit("5512345"))
        val fixedEan8 = BarcodeValidator.validateOrFixEan8("55123450")
        assertTrue(fixedEan8.isValid)
        assertTrue(fixedEan8.wasAutoFixed)
        assertEquals("55123457", fixedEan8.normalizedValue)

        // Code39 & Code128 validation
        assertTrue(BarcodeValidator.validateForSymbology("sku-1234", BarcodeSymbology.CODE_39).isValid)
        assertEquals("SKU-1234", BarcodeValidator.validateForSymbology("sku-1234", BarcodeSymbology.CODE_39).normalizedValue)
        assertFalse(BarcodeValidator.validateForSymbology("منتج-123", BarcodeSymbology.CODE_128).isValid)
        assertTrue(BarcodeValidator.validateForSymbology("منتج-123", BarcodeSymbology.QR_CODE).isValid)
    }

    // -------------------------------------------------------------------------
    // 2. ZXing round-trip encode & decode for all 5 symbologies + fallback
    // -------------------------------------------------------------------------

    @Test
    fun zxing_roundTrip_encodeAndDecode_allSupportedSymbologies_and_fallback() {
        val cases = listOf(
            Triple("SKU-2026-0091", BarcodeSymbology.CODE_128, BarcodeFormat.CODE_128),
            Triple("4006381333931", BarcodeSymbology.EAN_13, BarcodeFormat.EAN_13),
            Triple("96385074", BarcodeSymbology.EAN_8, BarcodeFormat.EAN_8),
            Triple("ITEM-42A", BarcodeSymbology.CODE_39, BarcodeFormat.CODE_39),
            Triple("MATGARI-QR-9988", BarcodeSymbology.QR_CODE, BarcodeFormat.QR_CODE)
        )

        for ((value, symbology, expectedFormat) in cases) {
            val encoded = BarcodeBitmapEncoder.encode(
                rawValue = value,
                requestedSymbology = symbology,
                widthPx = 420,
                heightPx = if (symbology == BarcodeSymbology.QR_CODE) 420 else 160,
                quietZoneModules = 6
            )
            assertNotNull("Expected non-null bitmap for $symbology", encoded.bitmap)
            assertFalse("Unexpected fallback for valid $symbology", encoded.usedFallback)
            assertEquals(symbology, encoded.effectiveSymbology)

            val decoded = decodeBitmapWithZxing(encoded.bitmap!!, expectedFormat)
            assertEquals("Round-trip mismatch for $symbology", value, decoded.text)
            assertEquals("Format mismatch for $symbology", expectedFormat, decoded.barcodeFormat)
            encoded.bitmap?.recycle()
        }

        // Invalid EAN-13 payload falls back cleanly to Code128 with warning instead of crashing
        val fallbackRes = BarcodeBitmapEncoder.encode(
            rawValue = "ABC-7788",
            requestedSymbology = BarcodeSymbology.EAN_13,
            widthPx = 420,
            heightPx = 150,
            quietZoneModules = 6,
            allowFallbackToCode128 = true
        )
        assertNotNull(fallbackRes.bitmap)
        assertTrue(fallbackRes.usedFallback)
        assertEquals(BarcodeSymbology.CODE_128, fallbackRes.effectiveSymbology)
        assertNotNull(fallbackRes.warningMessageAr)
        val decodedFallback = decodeBitmapWithZxing(fallbackRes.bitmap!!, BarcodeFormat.CODE_128)
        assertEquals("ABC-7788", decodedFallback.text)
        fallbackRes.bitmap?.recycle()
    }

    // -------------------------------------------------------------------------
    // 3. Unit conversion (mm -> pt), grid presets, thermal roll, landscape, offsets
    // -------------------------------------------------------------------------

    @Test
    fun layoutMath_mmToPt_gridPresets_thermalRoll_landscape_and_offsets() {
        assertEquals(72f, BarcodeLayoutMath.mmToPt(25.4f), 0.01f)
        assertEquals(25.4f, BarcodeLayoutMath.ptToMm(72f), 0.01f)
        assertEquals(203, BarcodeLayoutMath.mmToPx(25.4f, 203))

        // Standard A4 presets
        val p3x8 = BarcodePrintConfig.forSheetPreset(BarcodePrintConfig.SHEET_PRESETS[0])
        val l3x8 = BarcodeLayoutMath.computePageLayout(p3x8)
        assertEquals(24, l3x8.labelsPerPage)
        assertEquals(210f, l3x8.pageWidthMm, 0.01f)
        assertEquals(297f, l3x8.pageHeightMm, 0.01f)

        val p4x10 = BarcodePrintConfig.forSheetPreset(BarcodePrintConfig.SHEET_PRESETS[1])
        assertEquals(40, BarcodeLayoutMath.computePageLayout(p4x10).labelsPerPage)

        val p5x13 = BarcodePrintConfig.forSheetPreset(BarcodePrintConfig.SHEET_PRESETS[2])
        assertEquals(65, BarcodeLayoutMath.computePageLayout(p5x13).labelsPerPage)

        // Thermal roll 50x30 -> 1 label per page
        val roll50x30 = BarcodePrintConfig.forThermalPreset(BarcodePrintConfig.THERMAL_ROLL_PRESETS[0])
        val lRoll = BarcodeLayoutMath.computePageLayout(roll50x30)
        assertEquals(1, lRoll.labelsPerPage)
        assertEquals(50f, lRoll.pageWidthMm, 0.01f)
        assertEquals(30f, lRoll.pageHeightMm, 0.01f)

        // Landscape swaps dimensions
        val landscapeLayout = BarcodeLayoutMath.computePageLayout(p3x8.copy(landscape = true))
        assertEquals(297f, landscapeLayout.pageWidthMm, 0.01f)
        assertEquals(210f, landscapeLayout.pageHeightMm, 0.01f)

        // X/Y offset calibration shifts cell rect by exact mm converted to pt
        val baseRect = l3x8.cellRectPt(0)
        val shiftedLayout = BarcodeLayoutMath.computePageLayout(
            p3x8.copy(offsetXMm = 2.5f, offsetYMm = -1.5f)
        )
        val shiftedRect = shiftedLayout.cellRectPt(0)
        assertEquals(BarcodeLayoutMath.mmToPt(2.5f), shiftedRect.left - baseRect.left, 0.02f)
        assertEquals(BarcodeLayoutMath.mmToPt(-1.5f), shiftedRect.top - baseRect.top, 0.02f)

        // Page count math
        assertEquals(0, BarcodeLayoutMath.computeTotalPages(0, 24))
        assertEquals(1, BarcodeLayoutMath.computeTotalPages(65, 65))
        assertEquals(2, BarcodeLayoutMath.computeTotalPages(66, 65))
        assertEquals(154, BarcodeLayoutMath.computeTotalPages(10_000, 65))
    }

    // -------------------------------------------------------------------------
    // 4. Long Arabic product name layout without clipping + PNG & preview rendering
    // -------------------------------------------------------------------------

    @Test
    fun arabicLongProductName_shrinksCleanly_and_previewBitmapsRenderNonBlank() = runBlocking {
        val longArabicName = "زيت زيتون بكر ممتاز معصور على البارد إنتاج موسم خاص عبوة عائلية فاخرة 1000 مل"
        val layout = BarcodePdfRenderer.fitArabicTextLayout(
            text = longArabicName,
            availableWidthPx = 120f,
            maxHeightPx = 22f,
            initialTextSizePx = 10f,
            minTextSizePx = 4.2f,
            maxLines = 2,
            typeface = Typeface.DEFAULT_BOLD,
            align = LabelTextAlign.CENTER
        )
        assertTrue("Expected <= 2 lines, got ${layout.lineCount}", layout.lineCount <= 2)
        assertTrue(
            "Expected font size to shrink below initial 10px, got ${layout.paint.textSize}",
            layout.paint.textSize < 10f
        )

        val rollCfg = BarcodePrintConfig.forThermalPreset(BarcodePrintConfig.THERMAL_ROLL_PRESETS[0])
            .copy(symbology = BarcodeSymbology.EAN_13)
        val sampleItem = BarcodeLabelItem(
            productId = "p1",
            productName = longArabicName,
            barcodeValue = "4006381333931",
            sku = "OIL-1000",
            sellPrice = 245.5,
            currency = "ج.م",
            storeName = "متجر البركة",
            copies = 3
        )

        val singleBmp = BarcodePdfRenderer.renderSingleLabelPreviewBitmap(context, sampleItem, rollCfg, 400)
        assertTrue(singleBmp.width >= 300 && singleBmp.height >= 100)
        assertTrue("Single label bitmap must contain dark ink pixels", hasBlackPixels(singleBmp))
        singleBmp.recycle()

        val pageCfg = BarcodePrintConfig.forSheetPreset(BarcodePrintConfig.SHEET_PRESETS[0])
            .copy(symbology = BarcodeSymbology.EAN_13)
        val pageBmp = BarcodePdfRenderer.renderFullPagePreviewBitmap(context, listOf(sampleItem), pageCfg, 500)
        assertTrue(pageBmp.width >= 400 && pageBmp.height >= 500)
        assertTrue("Full page preview bitmap must contain dark ink pixels", hasBlackPixels(pageBmp))
        pageBmp.recycle()

        val pngFile = BarcodePdfRenderer.exportSingleLabelPng(
            context = context,
            item = sampleItem,
            config = rollCfg,
            outputFile = File(tempDir, "single_label.png")
        )
        assertTrue(pngFile.exists() && pngFile.length() > 100L)
    }

    // -------------------------------------------------------------------------
    // 5. Internal EAN-13 generator uniqueness across 2 devices + skip existing DB
    // -------------------------------------------------------------------------

    @Test
    fun internalEan13Generator_uniquenessAcrossTwoDevices_and_skipsExistingBarcodes() {
        val prefsA = context.getSharedPreferences("test_gen_dev_a_${System.nanoTime()}", Context.MODE_PRIVATE)
        val prefsB = context.getSharedPreferences("test_gen_dev_b_${System.nanoTime()}", Context.MODE_PRIVATE)
        val genDevice0 = InternalBarcodeGenerator(prefsA) { 0 }
        val genDevice1 = InternalBarcodeGenerator(prefsB) { 1 }

        val preExisting = setOf(
            InternalBarcodeGenerator.formatInternalEan13(0, 1L),
            InternalBarcodeGenerator.formatInternalEan13(0, 2L)
        )

        val idsA = (1..500).map { "prod_a_$it" }
        val idsB = (1..500).map { "prod_b_$it" }

        val batchA = genDevice0.generateBatch(idsA, preExisting)
        val batchB = genDevice1.generateBatch(idsB, preExisting)

        val setA = batchA.values.toSet()
        val setB = batchB.values.toSet()

        assertEquals(500, setA.size)
        assertEquals(500, setB.size)

        // Zero collisions between Device 0 and Device 1 even completely offline
        assertTrue("Devices must never collide", setA.intersect(setB).isEmpty())

        // Pre-existing barcodes must be skipped
        for (existing in preExisting) {
            assertFalse("Must skip existing barcode $existing", existing in setA)
        }

        // Format and GS1 check digit verification
        setA.forEach { code ->
            assertEquals(13, code.length)
            assertTrue("Device 0 internal EAN-13 must start with 200, got $code", code.startsWith("200"))
            assertTrue("Invalid EAN-13 check digit: $code", BarcodeValidator.isValidEan13(code))
        }
        setB.forEach { code ->
            assertEquals(13, code.length)
            assertTrue("Device 1 internal EAN-13 must start with 201, got $code", code.startsWith("201"))
            assertTrue("Invalid EAN-13 check digit: $code", BarcodeValidator.isValidEan13(code))
        }

        // Next sequential call continues monotonically without reusing prior numbers
        val nextA = genDevice0.generateNext(setA + preExisting)
        assertFalse(nextA in setA)
        assertTrue(BarcodeValidator.isValidEan13(nextA))
    }

    // -------------------------------------------------------------------------
    // 6. Named template persistence (save / restore / update / delete)
    // -------------------------------------------------------------------------

    @Test
    fun barcodeTemplateStore_savesRestoresUpdatesAndDeletesTemplates() {
        val prefsName = "test_barcode_tpl_${System.nanoTime()}"
        val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val store = BarcodeTemplateStore(prefs)

        assertTrue(store.listTemplates().isEmpty())

        val thermalCfg = BarcodePrintConfig.forThermalPreset(BarcodePrintConfig.THERMAL_ROLL_PRESETS[0]).copy(
            offsetXMm = 1.5f,
            offsetYMm = -1.0f,
            symbology = BarcodeSymbology.EAN_13,
            priceMode = LabelPriceMode.WHOLESALE_PRICE,
            showSku = true,
            showDate = true,
            showBorder = false,
            dpi = 300,
            pureBlackAndWhite = true
        )
        val sheetCfg = BarcodePrintConfig.forSheetPreset(BarcodePrintConfig.SHEET_PRESETS[1]).copy(
            symbology = BarcodeSymbology.CODE_128,
            textAlign = LabelTextAlign.RIGHT
        )

        val savedThermal = store.saveTemplate("حراري 50×30 مخزن", thermalCfg)
        val savedSheet = store.saveTemplate("ورق A4 4×10", sheetCfg)

        // Reload from fresh store instance backed by the same SharedPreferences
        val reloadedStore = BarcodeTemplateStore(prefs)
        val loaded = reloadedStore.listTemplates()
        assertEquals(2, loaded.size)

        val loadedThermal = loaded.first { it.id == savedThermal.id }
        assertEquals("حراري 50×30 مخزن", loadedThermal.name)
        assertEquals(BarcodePrintMode.THERMAL_ROLL, loadedThermal.config.mode)
        assertEquals(50f, loadedThermal.config.pageWidthMm, 0.01f)
        assertEquals(30f, loadedThermal.config.pageHeightMm, 0.01f)
        assertEquals(1.5f, loadedThermal.config.offsetXMm, 0.01f)
        assertEquals(-1.0f, loadedThermal.config.offsetYMm, 0.01f)
        assertEquals(BarcodeSymbology.EAN_13, loadedThermal.config.symbology)
        assertEquals(LabelPriceMode.WHOLESALE_PRICE, loadedThermal.config.priceMode)
        assertTrue(loadedThermal.config.showSku)
        assertTrue(loadedThermal.config.showDate)
        assertFalse(loadedThermal.config.showBorder)
        assertEquals(300, loadedThermal.config.dpi)

        // Delete one template
        reloadedStore.deleteTemplate(savedSheet.id)
        assertEquals(1, reloadedStore.listTemplates().size)
        assertEquals(savedThermal.id, reloadedStore.listTemplates().first().id)
    }

    // -------------------------------------------------------------------------
    // 7. 10,000-label streaming PDF generation, multi-PDF split & memory benchmark
    // -------------------------------------------------------------------------

    @Test
    fun streamingPdf_10000Labels_multiPdfSplit_and_boundedMemory() = runBlocking {
        val items = (1..20).map { i ->
            BarcodeLabelItem(
                productId = "p_$i",
                productName = "منتج متجري رقم $i عبوة قياسية",
                barcodeValue = InternalBarcodeGenerator.formatInternalEan13(0, i.toLong()),
                sku = "SKU-$i",
                sellPrice = 15.0 + i * 2.5,
                currency = "ج.م",
                storeName = "متجري",
                copies = 500
            )
        } // 20 * 500 = 10,000 labels

        val config = BarcodePrintConfig.forSheetPreset(BarcodePrintConfig.SHEET_PRESETS[2]) // A4 5x13 = 65/page -> 154 pages
            .copy(symbology = BarcodeSymbology.EAN_13)

        System.gc()
        val rt = Runtime.getRuntime()
        val memBeforeMb = (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L)
        val t0 = System.nanoTime()

        val progressUpdates = mutableListOf<Int>()
        val result = BarcodePdfRenderer.generateBarcodePdfsStreaming(
            context = context,
            items = items,
            config = config,
            outputDir = File(tempDir, "bench_10k"),
            baseFileName = "bench_10k",
            maxPagesPerPdf = 50,
            onProgress = { p -> progressUpdates.add(p.renderedPages) }
        )

        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        System.gc()
        val memAfterMb = (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L)
        val deltaMb = memAfterMb - memBeforeMb

        assertFalse(result.cancelled)
        assertEquals(10_000, result.totalLabelsRendered)
        assertEquals(154, result.totalPagesRendered)
        assertEquals(4, result.pdfFiles.size) // 50 + 50 + 50 + 4 pages
        assertTrue(progressUpdates.isNotEmpty())
        assertEquals(154, progressUpdates.last())

        var totalBytes = 0L
        result.pdfFiles.forEach { file ->
            assertTrue("PDF file must exist: ${file.name}", file.exists())
            assertTrue("PDF file must not be empty: ${file.name}", file.length() > 0L)
            totalBytes += file.length()
        }

        println(
            "BARCODE_BENCH_10K: labels=${result.totalLabelsRendered}, pages=${result.totalPagesRendered}, " +
                "files=${result.pdfFiles.size}, totalSizeKB=${totalBytes / 1024}, " +
                "elapsedMs=$elapsedMs, heapBeforeMB=$memBeforeMb, heapAfterMB=$memAfterMb, deltaMB=$deltaMb"
        )
        assertTrue("Heap growth must stay bounded (< 200 MB), delta=$deltaMb MB", deltaMb < 200L)
    }

    // -------------------------------------------------------------------------
    // 8. Cancellation stops streaming PDF cleanly mid-job
    // -------------------------------------------------------------------------

    @Test
    fun streamingPdf_cancellationStopsCleanlyMidJob() = runBlocking {
        val items = listOf(
            BarcodeLabelItem(
                productId = "p_cancel",
                productName = "صنف اختبار الإلغاء",
                barcodeValue = "4006381333931",
                sellPrice = 50.0,
                copies = 10_000
            )
        )
        val config = BarcodePrintConfig.forSheetPreset(BarcodePrintConfig.SHEET_PRESETS[2])
        val cancelFlag = AtomicBoolean(false)

        val res = BarcodePdfRenderer.generateBarcodePdfsStreaming(
            context = context,
            items = items,
            config = config,
            outputDir = File(tempDir, "cancel_job"),
            baseFileName = "cancel_test",
            maxPagesPerPdf = 50,
            isCancelled = { cancelFlag.get() },
            onProgress = { progress ->
                if (progress.renderedPages >= 10) {
                    cancelFlag.set(true)
                }
            }
        )

        assertTrue("Expected job to report cancelled=true", res.cancelled)
        assertTrue("Expected job to stop well before all 154 pages, got ${res.totalPagesRendered}", res.totalPagesRendered in 10..40)
    }

    // -------------------------------------------------------------------------
    // 9. RBAC enforcement on barcode printing vs internal barcode generation
    // -------------------------------------------------------------------------

    @Test
    fun rbac_cashierCanViewBarcodeScreen_butCannotGenerateOrSaveBarcodes_adminSucceedsWithAudit() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = StoreRepository(db)

            val adminUser = UserEntity(
                id = "u_admin",
                username = "admin",
                fullName = "مدير المتجر",
                role = UserRole.ADMIN.name,
                permissions = Permissions.getAllPermissions().joinToString(",")
            )
            val cashierUser = UserEntity(
                id = "u_cashier",
                username = "cashier",
                fullName = "كاشير",
                role = UserRole.SALES.name,
                permissions = setOf(Permissions.POS_SELL, Permissions.PRODUCTS_VIEW).joinToString(",")
            )
            db.userDao().insertUser(adminUser)
            db.userDao().insertUser(cashierUser)

            // Insert 3 products (2 without barcodes, 1 with valid barcode)
            val p1 = ProductEntity(id = "nb_1", name = "صنف بدون باركود 1", barcode = "", sellPrice = 25.0)
            val p2 = ProductEntity(id = "nb_2", name = "صنف بدون باركود 2", barcode = "   ", sellPrice = 30.0)
            val p3 = ProductEntity(id = "nb_3", name = "صنف بباركود جاهز", barcode = "4006381333931", sellPrice = 40.0)
            db.productDao().insertProducts(listOf(p1, p2, p3))

            // Verify screen permission metadata: BarcodePrint only requires PRODUCTS_VIEW
            assertEquals(Permissions.PRODUCTS_VIEW, AppScreen.requiredPermission(AppScreen.BarcodePrint))
            assertTrue(AppScreen.canAccess(cashierUser, AppScreen.BarcodePrint))
            assertTrue(AppScreen.canAccess(adminUser, AppScreen.BarcodePrint))

            // Cashier (PRODUCTS_VIEW only) can view products without barcode
            val missingAsCashier = repo.getProductsWithoutBarcode(cashierUser)
            assertEquals(2, missingAsCashier.size)

            // Cashier CANNOT generate/save internal barcodes
            try {
                repo.assignGeneratedBarcodes(
                    assignments = mapOf("nb_1" to InternalBarcodeGenerator.formatInternalEan13(0, 100L)),
                    currentUser = cashierUser
                )
                fail("Expected SecurityException for Cashier calling assignGeneratedBarcodes")
            } catch (_: SecurityException) {
                // Expected
            }
            assertEquals("", db.productDao().getProductById("nb_1")?.barcode)

            // Admin (has PRODUCTS_EDIT) can generate & persist unique internal barcodes + audit log
            val genPrefs = context.getSharedPreferences("test_rbac_gen_${System.nanoTime()}", Context.MODE_PRIVATE)
            val generator = InternalBarcodeGenerator(genPrefs) { 2 }
            val existing = repo.getAllNonEmptyBarcodes()
            val generated = generator.generateBatch(listOf("nb_1", "nb_2"), existing)

            val updatedCount = repo.assignGeneratedBarcodes(generated, adminUser)
            assertEquals(2, updatedCount)
            assertTrue(repo.getProductsWithoutBarcode(adminUser).isEmpty())

            val saved1 = db.productDao().getProductById("nb_1")!!.barcode
            val saved2 = db.productDao().getProductById("nb_2")!!.barcode
            assertTrue(BarcodeValidator.isValidEan13(saved1))
            assertTrue(BarcodeValidator.isValidEan13(saved2))
            assertTrue(saved1 != saved2)

            // Verify audit log recorded
            val audits = db.auditLogDao().getLogsPaged(20).first()
            assertTrue(
                "Expected audit log for internal barcode generation",
                audits.any { it.action == "توليد باركود داخلي للمنتجات" && it.userId == adminUser.id }
            )
        } finally {
            db.close()
        }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun decodeBitmapWithZxing(bitmap: Bitmap, expectedFormat: BarcodeFormat): com.google.zxing.Result {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val source = RGBLuminanceSource(w, h, pixels)
        val binaryBitmap = BinaryBitmap(HybridBinarizer(source))
        val hints = EnumMap<DecodeHintType, Any>(DecodeHintType::class.java).apply {
            put(DecodeHintType.TRY_HARDER, true)
            put(DecodeHintType.POSSIBLE_FORMATS, listOf(expectedFormat))
        }
        return MultiFormatReader().decode(binaryBitmap, hints)
    }

    private fun hasBlackPixels(bitmap: Bitmap): Boolean {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        for (px in pixels) {
            if (Color.red(px) < 40 && Color.green(px) < 40 && Color.blue(px) < 40) {
                return true
            }
        }
        return false
    }
}
