package com.example.util.excel

import android.content.Context
import androidx.room.withTransaction
import com.example.cloud.CloudSyncManager
import com.example.data.local.AppDatabase
import com.example.data.model.AuditLogEntity
import com.example.data.model.CategoryEntity
import com.example.data.model.ItemType
import com.example.data.model.Permissions
import com.example.data.model.ProductEntity
import com.example.data.model.StockMovementEntity
import com.example.data.model.StockMovementType
import com.example.data.model.SupplierEntity
import com.example.data.model.UserEntity
import com.example.data.repository.StoreRepository
import com.example.util.BackupHelper
import com.example.util.DatabaseBackupUtils
import com.example.util.excel.ProductExcelMapper.ProductColumn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.zip.Deflater
import kotlin.math.abs

enum class ProductImportMode(val labelAr: String) {
    ADD_ONLY("إضافة الجديد فقط"),
    UPDATE_ONLY("تحديث الموجود فقط"),
    ADD_AND_UPDATE("إضافة الجديد وتحديث الموجود")
}

enum class DuplicateBarcodePolicy(val labelAr: String) {
    REJECT_ROW("رفض الصف المكرر (موصى به)"),
    ALLOW_WITH_WARNING("السماح مع تحذير")
}

enum class IssueSeverity(val labelAr: String) {
    ERROR("خطأ"),
    WARNING("تحذير")
}

data class ImportRowIssue(
    val sheetName: String,
    val rowNumber: Int,
    val severity: IssueSeverity,
    val fieldName: String,
    val messageAr: String,
    val rawValue: String = ""
)

data class ProductImportOptions(
    val mode: ProductImportMode = ProductImportMode.ADD_AND_UPDATE,
    val stopOnFirstError: Boolean = false,
    val autoCreateSuppliers: Boolean = false,
    val duplicateBarcodePolicy: DuplicateBarcodePolicy = DuplicateBarcodePolicy.REJECT_ROW,
    val batchSize: Int = 500,
    val requireSafetyBackup: Boolean = true
)

data class ProductImportPreview(
    val fileFormat: StreamingSpreadsheetReader.FileFormat,
    val totalDataRows: Int,
    val newCount: Int,
    val updateCount: Int,
    val skippedCount: Int,
    val errorCount: Int,
    val warningCount: Int,
    val missingRequiredNameColumn: Boolean,
    val detectedColumnsCount: Int,
    val stockColumnPresent: Boolean,
    val stockIgnoredNoPermission: Boolean,
    val costColumnPresent: Boolean,
    val costIgnoredNoPermission: Boolean,
    val sampleIssues: List<ImportRowIssue>,
    val errorReportFile: File?,
    val cancelled: Boolean = false
)

data class ProductImportProgress(
    val processedRows: Int,
    val totalRowsEstimate: Int,
    val addedCount: Int,
    val updatedCount: Int,
    val skippedCount: Int,
    val errorCount: Int,
    val warningCount: Int,
    val committedBatches: Int
)

data class ProductImportResult(
    val addedCount: Int,
    val updatedCount: Int,
    val skippedCount: Int,
    val errorCount: Int,
    val warningCount: Int,
    val committedBatches: Int,
    val failedBatches: Int,
    val cancelled: Boolean,
    val safetyBackupPath: String?,
    val errorReportFile: File?,
    val stockIgnoredNoPermission: Boolean,
    val costIgnoredNoPermission: Boolean,
    val sampleIssues: List<ImportRowIssue>
)

data class ProductExportResult(
    val files: List<File>,
    val totalExported: Int,
    val totalSheets: Int,
    val includedCostColumn: Boolean
)

/**
 * مدير استيراد وتصدير المنتجات المتدفق (Streaming Excel / CSV):
 * - تصدير متدفق بذاكرة ثابتة بلا حد أقصى (يقسّم تلقائياً على أوراق أو ملفات عند تجاوز الحد، الافتراضي 1,000,000 صف).
 * - استيراد متدفق حقيقي لملفات `.xlsx` (بما فيها ملفات Microsoft Excel الحقيقية) و `.csv` (UTF-8 مع/بدون BOM).
 * - معاينة كاملة قبل الكتابة (Dry-Run)، ملف أخطاء `.xlsx`، نسخة أمان محلية متحقق منها قبل الكتابة،
 *   دفعات ~500 صف في معاملات Room منفصلة مع دعم الإلغاء، احترام صارم للصلاحيات وسجل التدقيق،
 *   وحساب المخزون المشتق عبر حركات `StockMovementEntity` لضمان تطابق المزامنة بين الأجهزة.
 */
object ProductExcelManager {

    const val DEFAULT_MAX_ROWS_PER_SHEET = 1_000_000
    const val DEFAULT_MAX_SHEETS_PER_FILE = 10
    private const val MAX_SAMPLE_ISSUES_IN_MEMORY = 200
    private const val DB_READ_PAGE_SIZE = 1000

    /**
     * يولّد ملف نموذج Excel جاهز للتعبئة يتضمن ورقة «نموذج المنتجات» (بصفَّي مثال وتنسيق نصي صريح للباركود وSKU)
     * وورقة «تعليمات» بالعربية.
     */
    suspend fun generateTemplateXlsx(
        outputFile: File,
        includeCostColumn: Boolean = true
    ): File = withContext(Dispatchers.IO) {
        val columns = ProductExcelMapper.columnsForTemplate(includeCostColumn)
        val textColIndices = columns.mapIndexedNotNull { idx, col -> if (col.isTextFormatted) idx else null }.toSet()

        val dataSheetSpec = StreamingSheetSpec(
            name = "نموذج المنتجات",
            headers = columns.map { it.headerAr },
            colWidths = columns.map { it.width },
            textColumnIndices = textColIndices,
            rightToLeft = true,
            freezeHeaderRow = true
        )

        val instructionsSpec = StreamingSheetSpec(
            name = "تعليمات",
            headers = listOf("البند / العمود", "الإلزامية", "الوصف والقيم المقبولة"),
            colWidths = listOf(26.0, 14.0, 62.0),
            rightToLeft = true,
            freezeHeaderRow = true
        )

        StreamingXlsxWorkbook.open(outputFile, listOf(dataSheetSpec, instructionsSpec)).use { wb ->
            wb.beginSheet(0).use { sheet ->
                val sample1 = ProductEntity(
                    id = "",
                    name = "شاي العروسة 250 جم",
                    sku = "TEA-001",
                    barcode = "0012345678905",
                    description = "عبوة شاي ناعم 250 جرام",
                    brand = "العروسة",
                    buyPrice = 42.50,
                    sellPrice = 55.00,
                    wholesalePrice = 48.00,
                    specialPrice = 52.00,
                    minAllowedPrice = 45.00,
                    minStock = 10.0,
                    maxStock = 500.0,
                    currentStock = 60.0,
                    unit = "علبة",
                    isActive = true,
                    hasExpiry = true,
                    expiryDate = ProductExcelMapper.parseFlexibleDateMillis("2027-06-30"),
                    batchNumber = "B-2026-01",
                    itemType = ItemType.PRODUCT.name,
                    recipeNotes = ""
                )
                val sample2 = ProductEntity(
                    id = "",
                    name = "زيت ذرة عافية 1 لتر",
                    sku = "OIL-002",
                    barcode = "6221000000001",
                    description = "زيت ذرة نقي عبوة 1 لتر",
                    brand = "عافية",
                    buyPrice = 85.00,
                    sellPrice = 105.00,
                    wholesalePrice = 95.00,
                    specialPrice = 100.00,
                    minAllowedPrice = 90.00,
                    minStock = 5.0,
                    maxStock = 300.0,
                    currentStock = 25.0,
                    unit = "زجاجة",
                    isActive = true,
                    hasExpiry = true,
                    expiryDate = ProductExcelMapper.parseFlexibleDateMillis("2027-12-31"),
                    batchNumber = "B-2026-02",
                    itemType = ItemType.PRODUCT.name,
                    recipeNotes = ""
                )
                val fakeCats = mapOf("cat1" to "المشروبات", "cat2" to "الزيوت والسمن")
                val fakeSups = mapOf("sup1" to "شركة النور للتوزيع")

                sheet.writeRow(
                    ProductExcelMapper.productToExportRow(
                        sample1.copy(categoryId = "cat1", supplierId = "sup1"),
                        columns,
                        fakeCats,
                        fakeSups
                    )
                )
                sheet.writeRow(
                    ProductExcelMapper.productToExportRow(
                        sample2.copy(categoryId = "cat2", supplierId = "sup1"),
                        columns,
                        fakeCats,
                        fakeSups
                    )
                )
            }

            wb.beginSheet(1).use { help ->
                val tips = listOf(
                    listOf("اسم المنتج *", "إلزامي", "اسم المنتج كما يظهر في نقاط البيع والفواتير. لا يجوز تركه فارغاً."),
                    listOf("الباركود و كود الصنف (SKU)", "اختياري", "منسّقان كنص (@) للحفاظ على الأصفار البادئة مثل 0012345678905 ومنع تحويل Excel إلى 6.22E+12. لا تغيّر تنسيق العمود إلى رقم."),
                    listOf("مطابقة المنتجات عند التحديث", "ملاحظة", "يبحث التطبيق بالترتيب: معرّف النظام (إن وُجد في ملف مُصدّر) ← الباركود ← كود الصنف (SKU) ← إضافة كمنتج جديد."),
                    listOf("الأسعار (الشراء / البيع / الجملة)", "اختياري", "أرقام عشرية (يدعم الأرقام الإنجليزية والعربية ٠-٩ وفواصل الآلاف). لا يُسمح بأسعار سالبة. استيراد سعر الشراء يتطلب صلاحية رؤية التكلفة."),
                    listOf("الكمية / الرصيد", "اختياري", "يتطلب صلاحية تعديل المخزون. عند الاستيراد يتم تسجيل حركة مخزون تلقائية (رصيد افتتاحي أو تسوية) لضمان دقة الجرد والمزامنة بين الأجهزة."),
                    listOf("التصنيف والمورد", "اختياري", "تتم المطابقة بالاسم العربي بعد التطبيع. التصنيفات الجديدة تُنشأ تلقائياً، والموردون حسب خيار الاستيراد."),
                    listOf("نشط / له صلاحية", "اختياري", "يقبل: نعم / لا أو 1 / 0 أو true / false."),
                    listOf("تاريخ الانتهاء", "اختياري", "يُفضل الصيغة YYYY-MM-DD مثل 2027-12-31 (يدعم أيضاً تواريخ Excel القياسية)."),
                    listOf("النوع", "اختياري", "القيم المقبولة: منتج / خدمة / خامة (الافتراضي: منتج)."),
                    listOf("الأمان وعدم الحذف", "ملاحظة", "الاستيراد لا يحذف أي منتج موجود غير مذكور في الملف، ويُنشئ التطبيق نسخة أمان محلية تلقائياً قبل أي كتابة.")
                )
                for (tip in tips) {
                    help.writeRow(tip, useZebra = false, wrapNotesStyle = true)
                }
            }
        }
        outputFile
    }

    /**
     * تصدير المنتجات بتدفق حقيقي (Keyset Pagination -> StreamingXlsxWorkbook) بذاكرة ثابتة.
     * - يفرض صلاحية `PRODUCTS_VIEW`، ويُدرج عمود `سعر الشراء` فقط لمن يملك `PRODUCTS_VIEW_COST`.
     * - لا يوجد حد أقصى: يُقسّم تلقائياً على أوراق أو ملفات متعددة عند تجاوز [maxRowsPerSheet].
     */
    suspend fun exportProductsStreaming(
        db: AppDatabase,
        repository: StoreRepository,
        outputDir: File,
        baseFileName: String = defaultExportFileName(),
        actor: UserEntity?,
        maxRowsPerSheet: Int = DEFAULT_MAX_ROWS_PER_SHEET,
        maxSheetsPerFile: Int = DEFAULT_MAX_SHEETS_PER_FILE,
        splitIntoSeparateFiles: Boolean = false,
        compressionLevel: Int = Deflater.DEFAULT_COMPRESSION,
        isCancelled: () -> Boolean = { false },
        onProgress: ((exportedRows: Int, totalRows: Int) -> Unit)? = null
    ): ProductExportResult = withContext(Dispatchers.IO) {
        val validActor = repository.requireAuthorizedActor(
            actor,
            Permissions.PRODUCTS_VIEW,
            "تصدير المنتجات إلى Excel"
        )
        val includeCost = validActor.hasPermission(Permissions.PRODUCTS_VIEW_COST)
        val columns = ProductExcelMapper.columnsForExport(includeCost)
        val textColIndices = columns.mapIndexedNotNull { idx, col -> if (col.isTextFormatted) idx else null }.toSet()
        val effectiveRowsPerSheet = maxRowsPerSheet.coerceAtLeast(1)
        val effectiveSheetsPerFile = if (splitIntoSeparateFiles) 1 else maxSheetsPerFile.coerceAtLeast(1)

        val categoryNameById = db.categoryDao().getAllCategoriesList().associate { it.id to it.name }
        val supplierNameById = db.supplierDao().getAllSuppliersList().associate { it.id to it.name }
        val reservedByProductId = db.orderDao().getReservedStockByProductSync().associate { it.productId to it.reservedQty }
        val totalCount = db.productDao().getProductCount()

        outputDir.mkdirs()

        val totalSheetsNeeded = if (totalCount == 0) 1 else ((totalCount + effectiveRowsPerSheet - 1) / effectiveRowsPerSheet)
        val totalFilesNeeded = (totalSheetsNeeded + effectiveSheetsPerFile - 1) / effectiveSheetsPerFile

        val createdFiles = ArrayList<File>(totalFilesNeeded)
        var exportedTotal = 0
        var lastId = ""
        var currentPage = emptyList<ProductEntity>()
        var pageCursor = 0

        suspend fun nextProduct(): ProductEntity? {
            if (pageCursor < currentPage.size) {
                return currentPage[pageCursor++]
            }
            currentPage = db.productDao().getProductsPageAfterId(lastId, DB_READ_PAGE_SIZE)
            pageCursor = 0
            if (currentPage.isEmpty()) return null
            lastId = currentPage.last().id
            return currentPage[pageCursor++]
        }

        val cleanBaseName = baseFileName.removeSuffix(".xlsx")
        var sheetsWritten = 0

        for (fileIdx in 0 until totalFilesNeeded) {
            if (isCancelled()) break
            val remainingSheets = totalSheetsNeeded - (fileIdx * effectiveSheetsPerFile)
            val sheetsInThisFile = minOf(effectiveSheetsPerFile, remainingSheets)
            val outFile = if (totalFilesNeeded == 1) {
                File(outputDir, "$cleanBaseName.xlsx")
            } else {
                File(outputDir, "${cleanBaseName}_part${fileIdx + 1}.xlsx")
            }

            val specs = (0 until sheetsInThisFile).map { localSheetIdx ->
                val globalSheetNum = (fileIdx * effectiveSheetsPerFile) + localSheetIdx + 1
                val sheetTitle = if (totalSheetsNeeded == 1) "المنتجات" else "المنتجات $globalSheetNum"
                StreamingSheetSpec(
                    name = sheetTitle,
                    headers = columns.map { it.headerAr },
                    colWidths = columns.map { it.width },
                    textColumnIndices = textColIndices,
                    rightToLeft = true,
                    freezeHeaderRow = true
                )
            }

            StreamingXlsxWorkbook(FileOutputStream(outFile), specs, compressionLevel).use { wb ->
                for (localSheetIdx in 0 until sheetsInThisFile) {
                    if (isCancelled()) break
                    wb.beginSheet(localSheetIdx).use { sheetWriter ->
                        var rowsInSheet = 0
                        while (rowsInSheet < effectiveRowsPerSheet) {
                            if (isCancelled()) break
                            val p = nextProduct() ?: break
                            sheetWriter.writeRow(
                                ProductExcelMapper.productToExportRow(
                                    product = p,
                                    columns = columns,
                                    categoryNameById = categoryNameById,
                                    supplierNameById = supplierNameById,
                                    reservedQty = reservedByProductId[p.id] ?: 0.0
                                )
                            )
                            rowsInSheet++
                            exportedTotal++
                            if (exportedTotal % 1000 == 0) {
                                onProgress?.invoke(exportedTotal, totalCount)
                            }
                        }
                    }
                    sheetsWritten++
                }
            }
            createdFiles.add(outFile)
        }

        onProgress?.invoke(exportedTotal, totalCount)

        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = validActor.id,
                userName = validActor.fullName,
                action = "تصدير منتجات إلى Excel",
                details = "تم تصدير $exportedTotal منتج في ${createdFiles.size} ملف ($sheetsWritten ورقة) — عمود التكلفة: ${if (includeCost) "مشمول" else "مخفي حسب الصلاحية"}"
            )
        )

        ProductExportResult(
            files = createdFiles,
            totalExported = exportedTotal,
            totalSheets = sheetsWritten,
            includedCostColumn = includeCost
        )
    }

    /**
     * معاينة كاملة لملف Excel/CSV قبل الكتابة (Dry-Run) بتدفق حقيقي.
     * تحسب الإحصاءات بدقة، تكتشف التعارضات والأخطاء والتحذيرات، وتولّد ملف أخطاء `.xlsx` إن وُجدت ملاحظات.
     */
    suspend fun previewImport(
        db: AppDatabase,
        repository: StoreRepository,
        file: File,
        fileNameHint: String? = null,
        actor: UserEntity?,
        options: ProductImportOptions = ProductImportOptions(),
        errorReportOutputFile: File? = null,
        limits: SpreadsheetReadLimits = SpreadsheetReadLimits(),
        isCancelled: () -> Boolean = { false },
        onProgress: ((processedRows: Int) -> Unit)? = null
    ): ProductImportPreview = withContext(Dispatchers.IO) {
        val validActor = repository.requireAuthorizedActor(
            actor,
            Permissions.PRODUCTS_EDIT,
            "معاينة استيراد المنتجات من Excel"
        )
        val canViewCost = validActor.hasPermission(Permissions.PRODUCTS_VIEW_COST)
        val canAdjustStock = validActor.hasPermission(Permissions.INVENTORY_ADJUST)

        val format = StreamingSpreadsheetReader.detectFormat(file, fileNameHint)
        val lookup = loadCompactLookup(db)

        val seenBarcodesInFile = HashMap<String, String>() // barcode -> targetProductKey
        val seenSkusInFile = HashMap<String, String>() // skuLower -> targetProductKey

        val sampleIssues = ArrayList<ImportRowIssue>(minOf(MAX_SAMPLE_ISSUES_IN_MEMORY, 64))
        val issueWriter = IssueReportStreamWriter(errorReportOutputFile)

        var totalDataRows = 0
        var newCount = 0
        var updateCount = 0
        var skippedCount = 0
        var errorCount = 0
        var warningCount = 0
        var missingNameCol = false
        var detectedColsCount = 0
        var stockColPresent = false
        var costColPresent = false
        var cancelled = false
        var stopRequested = false

        var activeSheetIndex = -1
        var colMap: Map<ProductColumn, Int> = emptyMap()
        var sheetHeaderInvalid = false

        fun recordIssue(issue: ImportRowIssue) {
            if (issue.severity == IssueSeverity.ERROR) errorCount++ else warningCount++
            if (sampleIssues.size < MAX_SAMPLE_ISSUES_IN_MEMORY) {
                sampleIssues.add(issue)
            }
            issueWriter.write(issue)
        }

        try {
            StreamingSpreadsheetReader.streamRows(
                file = file,
                fileNameHint = fileNameHint,
                skipInstructionSheets = true,
                limits = limits,
                isCancelled = {
                    if (isCancelled()) cancelled = true
                    cancelled || stopRequested
                }
            ) { sheetName, sheetIndex, rowNumber, cells ->
                if (sheetIndex != activeSheetIndex) {
                    activeSheetIndex = sheetIndex
                    colMap = ProductExcelMapper.mapHeadersToColumns(cells)
                    if (colMap.size > detectedColsCount) detectedColsCount = colMap.size
                    if (colMap.containsKey(ProductColumn.CURRENT_STOCK)) stockColPresent = true
                    if (colMap.containsKey(ProductColumn.BUY_PRICE)) costColPresent = true

                    sheetHeaderInvalid = !colMap.containsKey(ProductColumn.NAME)
                    if (sheetHeaderInvalid) {
                        missingNameCol = true
                        recordIssue(
                            ImportRowIssue(
                                sheetName = sheetName,
                                rowNumber = rowNumber,
                                severity = IssueSeverity.ERROR,
                                fieldName = ProductColumn.NAME.headerAr,
                                messageAr = "الورقة لا تحتوي على عمود «اسم المنتج» الإلزامي.",
                                rawValue = cells.take(6).joinToString(" | ")
                            )
                        )
                        if (options.stopOnFirstError) stopRequested = true
                    }
                    return@streamRows
                }

                if (sheetHeaderInvalid) return@streamRows

                totalDataRows++
                if (totalDataRows % 2000 == 0) {
                    onProgress?.invoke(totalDataRows)
                }

                val parsed = parseAndValidateRow(
                    sheetName = sheetName,
                    rowNumber = rowNumber,
                    cells = cells,
                    colMap = colMap,
                    lookup = lookup,
                    seenBarcodesInFile = seenBarcodesInFile,
                    seenSkusInFile = seenSkusInFile,
                    options = options,
                    canViewCost = canViewCost,
                    canAdjustStock = canAdjustStock
                )

                for (issue in parsed.issues) {
                    recordIssue(issue)
                }

                if (parsed.hasError) {
                    if (options.stopOnFirstError) stopRequested = true
                    return@streamRows
                }

                when (parsed.action) {
                    RowAction.INSERT -> {
                        newCount++
                        val syntheticKey = parsed.targetId
                        if (parsed.barcode.isNotEmpty()) seenBarcodesInFile[parsed.barcode] = syntheticKey
                        if (parsed.sku.isNotEmpty()) seenSkusInFile[parsed.sku.lowercase(Locale.ROOT)] = syntheticKey
                    }
                    RowAction.UPDATE -> {
                        updateCount++
                        val existingId = parsed.targetId
                        if (parsed.barcode.isNotEmpty()) seenBarcodesInFile[parsed.barcode] = existingId
                        if (parsed.sku.isNotEmpty()) seenSkusInFile[parsed.sku.lowercase(Locale.ROOT)] = existingId
                    }
                    RowAction.SKIP -> skippedCount++
                }
            }
        } finally {
            issueWriter.close()
        }

        val finalErrorFile = issueWriter.writtenFileOrNull()

        ProductImportPreview(
            fileFormat = format,
            totalDataRows = totalDataRows,
            newCount = newCount,
            updateCount = updateCount,
            skippedCount = skippedCount,
            errorCount = errorCount,
            warningCount = warningCount,
            missingRequiredNameColumn = missingNameCol && totalDataRows == 0,
            detectedColumnsCount = detectedColsCount,
            stockColumnPresent = stockColPresent,
            stockIgnoredNoPermission = stockColPresent && !canAdjustStock,
            costColumnPresent = costColPresent,
            costIgnoredNoPermission = costColPresent && !canViewCost,
            sampleIssues = sampleIssues,
            errorReportFile = finalErrorFile,
            cancelled = cancelled
        )
    }

    /**
     * تنفيذ الاستيراد المتدفق الفعلي على دفعات (500 صف / معاملة Room) مع:
     * - التحقق من الصلاحيات داخل `StoreRepository`.
     * - إنشاء نسخة أمان محلية متحقق منها قبل أي كتابة.
     * - قمع إرسال المزامنة لكل صف واستبداله بمزامنة واحدة مجمّعة في النهاية عبر `CloudSyncManager`.
     * - تسجيل حركات مخزون مشتقة (`StockMovementEntity`) عند إنشاء أو تعديل الكميات.
     * - الحفاظ على الدفعات السابقة عند الإلغاء أو فشل دفعة لاحقة.
     */
    suspend fun executeImport(
        context: Context,
        db: AppDatabase,
        repository: StoreRepository,
        file: File,
        fileNameHint: String? = null,
        actor: UserEntity?,
        options: ProductImportOptions = ProductImportOptions(),
        totalRowsEstimate: Int = 0,
        errorReportOutputFile: File? = null,
        safetyBackupCreator: (suspend () -> File?)? = null,
        cloudSyncManager: CloudSyncManager? = null,
        syncScope: CoroutineScope? = null,
        limits: SpreadsheetReadLimits = SpreadsheetReadLimits(),
        isCancelled: () -> Boolean = { false },
        onProgress: ((ProductImportProgress) -> Unit)? = null
    ): ProductImportResult = withContext(Dispatchers.IO) {
        val validActor = repository.requireAuthorizedActor(
            actor,
            Permissions.PRODUCTS_EDIT,
            "استيراد المنتجات من Excel"
        )
        val canViewCost = validActor.hasPermission(Permissions.PRODUCTS_VIEW_COST)
        val canAdjustStock = validActor.hasPermission(Permissions.INVENTORY_ADJUST)

        // 1. إنشاء نسخة أمان محلية متحقق منها قبل تعديل أي بيانات
        val safetyBackupFile: File? = if (options.requireSafetyBackup) {
            createVerifiedSafetyBackup(context, db, safetyBackupCreator)
                ?: throw IllegalStateException("تعذر إنشاء نسخة الأمان المحلية قبل الاستيراد — تم إيقاف الاستيراد حفاظاً على بياناتك.")
        } else {
            null
        }

        val lookup = loadCompactLookup(db)
        val categoriesByNormName = HashMap<String, CategoryEntity>().apply {
            db.categoryDao().getAllCategoriesList().forEach { cat ->
                val key = ProductExcelMapper.normalizeArabicKey(cat.name)
                if (key.isNotEmpty()) putIfAbsent(key, cat)
            }
        }
        val suppliersByNormName = HashMap<String, SupplierEntity>().apply {
            db.supplierDao().getAllSuppliersList().forEach { sup ->
                val key = ProductExcelMapper.normalizeArabicKey(sup.name)
                if (key.isNotEmpty()) putIfAbsent(key, sup)
            }
        }

        val seenBarcodesInFile = HashMap<String, String>()
        val seenSkusInFile = HashMap<String, String>()
        val sampleIssues = ArrayList<ImportRowIssue>(minOf(MAX_SAMPLE_ISSUES_IN_MEMORY, 64))
        val issueWriter = IssueReportStreamWriter(errorReportOutputFile)

        var processedRows = 0
        var addedCount = 0
        var updatedCount = 0
        var skippedCount = 0
        var errorCount = 0
        var warningCount = 0
        var committedBatches = 0
        var failedBatches = 0
        var stockColPresent = false
        var costColPresent = false
        var cancelled = false
        var stopRequested = false

        val batchSize = options.batchSize.coerceIn(1, 5000)
        val pendingBatch = ArrayList<ParsedImportRow>(batchSize)

        fun recordIssue(issue: ImportRowIssue) {
            if (issue.severity == IssueSeverity.ERROR) errorCount++ else warningCount++
            if (sampleIssues.size < MAX_SAMPLE_ISSUES_IN_MEMORY) {
                sampleIssues.add(issue)
            }
            issueWriter.write(issue)
        }

        suspend fun flushBatch() {
            if (pendingBatch.isEmpty()) return
            val batchCopy = ArrayList(pendingBatch)
            pendingBatch.clear()

            try {
                var batchAdded = 0
                var batchUpdated = 0

                db.withTransaction {
                    val now = System.currentTimeMillis()
                    val toInsertProducts = ArrayList<ProductEntity>()
                    val toUpdateProducts = ArrayList<ProductEntity>()
                    val toInsertMovements = ArrayList<StockMovementEntity>()

                    // تحميل المنتجات المطلوب تحديثها في هذه الدفعة مرة واحدة
                    val updateIds = batchCopy.mapNotNull { if (it.action == RowAction.UPDATE) it.targetId else null }
                    val existingMap = if (updateIds.isNotEmpty()) {
                        db.productDao().getProductsByIds(updateIds).associateBy { it.id }
                    } else {
                        emptyMap()
                    }

                    for (row in batchCopy) {
                        val categoryId = resolveOrCreateCategoryId(db, row.categoryName, categoriesByNormName, now)
                        val supplierId = resolveOrCreateSupplierId(
                            db,
                            row.supplierName,
                            suppliersByNormName,
                            options.autoCreateSuppliers,
                            now
                        )

                        if (row.action == RowAction.INSERT) {
                            val itemType = row.itemType ?: ItemType.PRODUCT.name
                            val buyPrice = if (canViewCost) (row.buyPrice ?: 0.0) else 0.0
                            val targetStock = if (canAdjustStock && itemType != ItemType.SERVICE.name) {
                                com.example.util.UnitPolicy.roundQty(row.currentStock ?: 0.0)
                            } else {
                                0.0
                            }
                            val resolvedUnit = row.unit?.takeIf { it.isNotBlank() } ?: "قطعة"
                            val entity = ProductEntity(
                                id = row.targetId,
                                name = row.name,
                                sku = row.sku,
                                barcode = row.barcode,
                                description = row.description.orEmpty(),
                                categoryId = categoryId,
                                brand = row.brand.orEmpty(),
                                buyPrice = buyPrice,
                                sellPrice = row.sellPrice ?: 0.0,
                                wholesalePrice = row.wholesalePrice ?: 0.0,
                                specialPrice = row.specialPrice ?: 0.0,
                                minAllowedPrice = row.minAllowedPrice ?: 0.0,
                                minStock = com.example.util.UnitPolicy.roundQty(row.minStock ?: 5.0),
                                maxStock = com.example.util.UnitPolicy.roundQty(row.maxStock ?: 1000.0),
                                currentStock = targetStock,
                                unit = resolvedUnit,
                                allowDecimalQty = com.example.util.UnitPolicy.allowsDecimal(resolvedUnit),
                                supplierId = supplierId,
                                isActive = row.isActive ?: true,
                                hasExpiry = row.hasExpiry ?: (row.expiryDate != null),
                                expiryDate = row.expiryDate,
                                batchNumber = row.batchNumber.orEmpty(),
                                itemType = itemType,
                                recipeNotes = row.recipeNotes.orEmpty(),
                                createdAt = now,
                                updatedAt = now
                            )
                            toInsertProducts.add(entity)
                            if (itemType != ItemType.SERVICE.name && abs(targetStock) > 0.0001) {
                                toInsertMovements.add(
                                    StockMovementEntity(
                                        productId = entity.id,
                                        productName = entity.name,
                                        type = StockMovementType.INITIAL_STOCK.name,
                                        quantityChange = targetStock,
                                        remainingStockAfter = targetStock,
                                        notes = "رصيد افتتاحي من استيراد Excel",
                                        userId = validActor.id,
                                        referenceNumber = entity.sku,
                                        date = now
                                    )
                                )
                            }
                            batchAdded++
                        } else if (row.action == RowAction.UPDATE) {
                            val existing = existingMap[row.targetId] ?: continue
                            val itemType = row.itemType ?: existing.itemType
                            val buyPrice = if (canViewCost && row.buyPricePresent) {
                                row.buyPrice ?: existing.buyPrice
                            } else {
                                existing.buyPrice
                            }
                            val newStock = if (canAdjustStock && row.currentStockPresent && row.currentStock != null && itemType != ItemType.SERVICE.name) {
                                com.example.util.UnitPolicy.roundQty(row.currentStock)
                            } else {
                                com.example.util.UnitPolicy.roundQty(existing.currentStock)
                            }
                            val resolvedUnit = if (row.unitPresent && !row.unit.isNullOrBlank()) row.unit else existing.unit
                            val resolvedAllowDecimalQty = if (row.unitPresent && !row.unit.isNullOrBlank()) {
                                existing.allowDecimalQty || com.example.util.UnitPolicy.allowsDecimal(resolvedUnit)
                            } else {
                                existing.allowDecimalQty
                            }
                            val updated = existing.copy(
                                name = if (row.name.isNotBlank()) row.name else existing.name,
                                sku = if (row.skuPresent) row.sku else existing.sku,
                                barcode = if (row.barcodePresent) row.barcode else existing.barcode,
                                description = if (row.descriptionPresent) row.description.orEmpty() else existing.description,
                                categoryId = if (row.categoryPresent) categoryId else existing.categoryId,
                                brand = if (row.brandPresent) row.brand.orEmpty() else existing.brand,
                                buyPrice = buyPrice,
                                sellPrice = if (row.sellPricePresent && row.sellPrice != null) row.sellPrice else existing.sellPrice,
                                wholesalePrice = if (row.wholesalePricePresent && row.wholesalePrice != null) row.wholesalePrice else existing.wholesalePrice,
                                specialPrice = if (row.specialPricePresent && row.specialPrice != null) row.specialPrice else existing.specialPrice,
                                minAllowedPrice = if (row.minAllowedPricePresent && row.minAllowedPrice != null) row.minAllowedPrice else existing.minAllowedPrice,
                                minStock = if (row.minStockPresent && row.minStock != null) com.example.util.UnitPolicy.roundQty(row.minStock) else existing.minStock,
                                maxStock = if (row.maxStockPresent && row.maxStock != null) com.example.util.UnitPolicy.roundQty(row.maxStock) else existing.maxStock,
                                currentStock = newStock,
                                unit = resolvedUnit,
                                allowDecimalQty = resolvedAllowDecimalQty,
                                supplierId = if (row.supplierPresent) supplierId else existing.supplierId,
                                isActive = if (row.isActivePresent && row.isActive != null) row.isActive else existing.isActive,
                                hasExpiry = if (row.hasExpiryPresent && row.hasExpiry != null) row.hasExpiry else existing.hasExpiry,
                                expiryDate = if (row.expiryDatePresent) row.expiryDate else existing.expiryDate,
                                batchNumber = if (row.batchNumberPresent) row.batchNumber.orEmpty() else existing.batchNumber,
                                itemType = itemType,
                                recipeNotes = if (row.recipeNotesPresent) row.recipeNotes.orEmpty() else existing.recipeNotes,
                                updatedAt = maxOf(now, existing.updatedAt + 1L)
                            )
                            toUpdateProducts.add(updated)

                            if (canAdjustStock && row.currentStockPresent && row.currentStock != null && itemType != ItemType.SERVICE.name) {
                                val delta = com.example.util.UnitPolicy.roundQty(newStock - existing.currentStock)
                                if (abs(delta) > com.example.util.UnitPolicy.QTY_EPSILON) {
                                    toInsertMovements.add(
                                        StockMovementEntity(
                                            productId = updated.id,
                                            productName = updated.name,
                                            type = if (delta > 0) {
                                                StockMovementType.ADJUSTMENT_INCREASE.name
                                            } else {
                                                StockMovementType.ADJUSTMENT_DECREASE.name
                                            },
                                            quantityChange = delta,
                                            remainingStockAfter = newStock,
                                            notes = "تسوية رصيد المخزون من استيراد Excel",
                                            userId = validActor.id,
                                            referenceNumber = updated.sku,
                                            date = now
                                        )
                                    )
                                }
                            }
                            batchUpdated++
                        }
                    }

                    if (toInsertProducts.isNotEmpty()) {
                        db.productDao().insertProducts(toInsertProducts)
                    }
                    if (toUpdateProducts.isNotEmpty()) {
                        db.productDao().updateProducts(toUpdateProducts)
                    }
                    if (toInsertMovements.isNotEmpty()) {
                        db.stockMovementDao().insertMovements(toInsertMovements)
                    }
                }

                // تحديث فهرس البحث بعد نجاح المعاملة
                for (row in batchCopy) {
                    val prev = lookup.byId[row.targetId]
                    val effectiveBarcode = if (row.action == RowAction.INSERT || row.barcodePresent) row.barcode else prev?.barcode.orEmpty()
                    val effectiveSku = if (row.action == RowAction.INSERT || row.skuPresent) row.sku else prev?.sku.orEmpty()
                    val effectiveStock = if (canAdjustStock && row.currentStock != null) row.currentStock else (prev?.currentStock ?: 0.0)
                    val effectiveBuy = if (canViewCost && row.buyPrice != null) row.buyPrice else (prev?.buyPrice ?: 0.0)
                    lookup.putOrUpdate(row.targetId, effectiveBarcode, effectiveSku, effectiveStock, effectiveBuy)
                }

                addedCount += batchAdded
                updatedCount += batchUpdated
                committedBatches++
            } catch (e: Exception) {
                failedBatches++
                recordIssue(
                    ImportRowIssue(
                        sheetName = batchCopy.first().sheetName,
                        rowNumber = batchCopy.first().rowNumber,
                        severity = IssueSeverity.ERROR,
                        fieldName = "الدفعة",
                        messageAr = "فشل حفظ دفعة مكونة من ${batchCopy.size} صف (${e.message ?: "خطأ قاعدة بيانات"})؛ تم الحفاظ على الدفعات السابقة."
                    )
                )
                if (options.stopOnFirstError) stopRequested = true
            }

            onProgress?.invoke(
                ProductImportProgress(
                    processedRows = processedRows,
                    totalRowsEstimate = totalRowsEstimate,
                    addedCount = addedCount,
                    updatedCount = updatedCount,
                    skippedCount = skippedCount,
                    errorCount = errorCount,
                    warningCount = warningCount,
                    committedBatches = committedBatches
                )
            )
        }

        cloudSyncManager?.beginBulkLocalMutation()
        try {
            var activeSheetIndex = -1
            var colMap: Map<ProductColumn, Int> = emptyMap()
            var sheetHeaderInvalid = false

            // لأن StreamingSpreadsheetReader.streamRows غير suspend، نجمع دفعة بحجم batchSize
            // ثم نفرغها مباشرة بعد انتهاء كل دفعة عبر جسر غير معطّل؟
            // لتجنب تحميل كل الصفوف في الذاكرة واستخدام suspend withTransaction لكل دفعة (500 صف)،
            // نستدعي flushBatch بداخل runBlocking(Dispatchers.IO) على خيط IO المخصص أو نستخدم callback متزامن.
            // هنا نحن بالفعل داخل withContext(Dispatchers.IO)، لذا kotlinx.coroutines.runBlocking آمن 100% ولا يحجز Main thread.
            StreamingSpreadsheetReader.streamRows(
                file = file,
                fileNameHint = fileNameHint,
                skipInstructionSheets = true,
                limits = limits,
                isCancelled = {
                    if (isCancelled()) cancelled = true
                    cancelled || stopRequested
                }
            ) { sheetName, sheetIndex, rowNumber, cells ->
                if (sheetIndex != activeSheetIndex) {
                    if (pendingBatch.isNotEmpty()) {
                        kotlinx.coroutines.runBlocking { flushBatch() }
                    }
                    activeSheetIndex = sheetIndex
                    colMap = ProductExcelMapper.mapHeadersToColumns(cells)
                    if (colMap.containsKey(ProductColumn.CURRENT_STOCK)) stockColPresent = true
                    if (colMap.containsKey(ProductColumn.BUY_PRICE)) costColPresent = true
                    sheetHeaderInvalid = !colMap.containsKey(ProductColumn.NAME)
                    if (sheetHeaderInvalid) {
                        recordIssue(
                            ImportRowIssue(
                                sheetName = sheetName,
                                rowNumber = rowNumber,
                                severity = IssueSeverity.ERROR,
                                fieldName = ProductColumn.NAME.headerAr,
                                messageAr = "الورقة لا تحتوي على عمود «اسم المنتج» الإلزامي."
                            )
                        )
                        if (options.stopOnFirstError) stopRequested = true
                    }
                    return@streamRows
                }

                if (sheetHeaderInvalid) return@streamRows

                processedRows++
                val parsed = parseAndValidateRow(
                    sheetName = sheetName,
                    rowNumber = rowNumber,
                    cells = cells,
                    colMap = colMap,
                    lookup = lookup,
                    seenBarcodesInFile = seenBarcodesInFile,
                    seenSkusInFile = seenSkusInFile,
                    options = options,
                    canViewCost = canViewCost,
                    canAdjustStock = canAdjustStock
                )

                for (issue in parsed.issues) {
                    recordIssue(issue)
                }

                if (parsed.hasError) {
                    if (options.stopOnFirstError) stopRequested = true
                    return@streamRows
                }

                if (parsed.action == RowAction.SKIP) {
                    skippedCount++
                    return@streamRows
                }

                if (parsed.barcode.isNotEmpty()) {
                    seenBarcodesInFile[parsed.barcode] = parsed.targetId
                }
                if (parsed.sku.isNotEmpty()) {
                    seenSkusInFile[parsed.sku.lowercase(Locale.ROOT)] = parsed.targetId
                }

                pendingBatch.add(parsed)
                if (pendingBatch.size >= batchSize) {
                    kotlinx.coroutines.runBlocking { flushBatch() }
                }
            }

            if (pendingBatch.isNotEmpty() && !cancelled) {
                flushBatch()
            } else if (pendingBatch.isNotEmpty() && cancelled) {
                // عند الإلغاء نتوقف فوراً ونحافظ على الدفعات التي التزمت مسبقاً فقط
                pendingBatch.clear()
            }

            // سجل تدقيق ملخّص واحد
            val summaryDetails = buildString {
                append("ملف: ${fileNameHint ?: file.name}")
                append(" | الوضع: ${options.mode.labelAr}")
                append(" | مضاف: $addedCount")
                append(" | محدث: $updatedCount")
                append(" | متخطى: $skippedCount")
                append(" | أخطاء: $errorCount")
                append(" | تحذيرات: $warningCount")
                if (cancelled) append(" | أُلغي في المنتصف")
            }
            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = validActor.id,
                    userName = validActor.fullName,
                    action = "استيراد منتجات من Excel",
                    details = summaryDetails
                )
            )
        } finally {
            issueWriter.close()
            cloudSyncManager?.endBulkLocalMutation(syncScope)
        }

        onProgress?.invoke(
            ProductImportProgress(
                processedRows = processedRows,
                totalRowsEstimate = maxOf(totalRowsEstimate, processedRows),
                addedCount = addedCount,
                updatedCount = updatedCount,
                skippedCount = skippedCount,
                errorCount = errorCount,
                warningCount = warningCount,
                committedBatches = committedBatches
            )
        )

        ProductImportResult(
            addedCount = addedCount,
            updatedCount = updatedCount,
            skippedCount = skippedCount,
            errorCount = errorCount,
            warningCount = warningCount,
            committedBatches = committedBatches,
            failedBatches = failedBatches,
            cancelled = cancelled,
            safetyBackupPath = safetyBackupFile?.absolutePath,
            errorReportFile = issueWriter.writtenFileOrNull(),
            stockIgnoredNoPermission = stockColPresent && !canAdjustStock,
            costIgnoredNoPermission = costColPresent && !canViewCost,
            sampleIssues = sampleIssues
        )
    }

    // -------------------------------------------------------------------------
    // Internal Helpers
    // -------------------------------------------------------------------------

    private enum class RowAction { INSERT, UPDATE, SKIP }

    private data class ExistingSummary(
        val id: String,
        val barcode: String,
        val sku: String,
        val currentStock: Double,
        val buyPrice: Double
    )

    private class CompactProductLookup {
        val byId = HashMap<String, ExistingSummary>()
        val byBarcode = HashMap<String, String>() // trimmed barcode -> productId
        val bySkuLower = HashMap<String, String>() // lower trimmed sku -> productId

        fun putOrUpdate(id: String, barcode: String, sku: String, currentStock: Double, buyPrice: Double) {
            val prev = byId[id]
            if (prev != null) {
                if (prev.barcode.isNotEmpty() && byBarcode[prev.barcode] == id) byBarcode.remove(prev.barcode)
                val prevSku = prev.sku.lowercase(Locale.ROOT)
                if (prevSku.isNotEmpty() && bySkuLower[prevSku] == id) bySkuLower.remove(prevSku)
            }
            val cleanBarcode = barcode.trim()
            val cleanSku = sku.trim()
            byId[id] = ExistingSummary(id, cleanBarcode, cleanSku, currentStock, buyPrice)
            if (cleanBarcode.isNotEmpty()) byBarcode[cleanBarcode] = id
            if (cleanSku.isNotEmpty()) bySkuLower[cleanSku.lowercase(Locale.ROOT)] = id
        }
    }

    private suspend fun loadCompactLookup(db: AppDatabase): CompactProductLookup {
        val lookup = CompactProductLookup()
        var lastId = ""
        while (true) {
            val page = db.productDao().getProductLookupPageAfterId(lastId, DB_READ_PAGE_SIZE)
            if (page.isEmpty()) break
            for (item in page) {
                lookup.putOrUpdate(item.id, item.barcode, item.sku, item.currentStock, item.buyPrice)
            }
            lastId = page.last().id
        }
        return lookup
    }

    private data class ParsedImportRow(
        val sheetName: String,
        val rowNumber: Int,
        val action: RowAction,
        val targetId: String,
        val hasError: Boolean,
        val issues: List<ImportRowIssue>,
        val name: String = "",
        val sku: String = "",
        val skuPresent: Boolean = false,
        val barcode: String = "",
        val barcodePresent: Boolean = false,
        val description: String? = null,
        val descriptionPresent: Boolean = false,
        val categoryName: String? = null,
        val categoryPresent: Boolean = false,
        val brand: String? = null,
        val brandPresent: Boolean = false,
        val buyPrice: Double? = null,
        val buyPricePresent: Boolean = false,
        val sellPrice: Double? = null,
        val sellPricePresent: Boolean = false,
        val wholesalePrice: Double? = null,
        val wholesalePricePresent: Boolean = false,
        val specialPrice: Double? = null,
        val specialPricePresent: Boolean = false,
        val minAllowedPrice: Double? = null,
        val minAllowedPricePresent: Boolean = false,
        val minStock: Double? = null,
        val minStockPresent: Boolean = false,
        val maxStock: Double? = null,
        val maxStockPresent: Boolean = false,
        val currentStock: Double? = null,
        val currentStockPresent: Boolean = false,
        val unit: String? = null,
        val unitPresent: Boolean = false,
        val supplierName: String? = null,
        val supplierPresent: Boolean = false,
        val isActive: Boolean? = null,
        val isActivePresent: Boolean = false,
        val hasExpiry: Boolean? = null,
        val hasExpiryPresent: Boolean = false,
        val expiryDate: Long? = null,
        val expiryDatePresent: Boolean = false,
        val batchNumber: String? = null,
        val batchNumberPresent: Boolean = false,
        val itemType: String? = null,
        val recipeNotes: String? = null,
        val recipeNotesPresent: Boolean = false
    )

    private fun parseAndValidateRow(
        sheetName: String,
        rowNumber: Int,
        cells: List<String>,
        colMap: Map<ProductColumn, Int>,
        lookup: CompactProductLookup,
        seenBarcodesInFile: Map<String, String>,
        seenSkusInFile: Map<String, String>,
        options: ProductImportOptions,
        canViewCost: Boolean,
        canAdjustStock: Boolean
    ): ParsedImportRow {
        fun raw(col: ProductColumn): String? {
            val idx = colMap[col] ?: return null
            return if (idx in cells.indices) cells[idx] else ""
        }

        val issues = ArrayList<ImportRowIssue>(2)
        var hasError = false

        fun addError(col: ProductColumn, msg: String, value: String = "") {
            hasError = true
            issues.add(ImportRowIssue(sheetName, rowNumber, IssueSeverity.ERROR, col.headerAr, msg, value))
        }

        fun addWarning(col: ProductColumn, msg: String, value: String = "") {
            issues.add(ImportRowIssue(sheetName, rowNumber, IssueSeverity.WARNING, col.headerAr, msg, value))
        }

        val rawId = ProductExcelMapper.cleanCodeCell(raw(ProductColumn.ID))
        val name = raw(ProductColumn.NAME)?.trim().orEmpty()
        val barcodeRaw = raw(ProductColumn.BARCODE)
        val barcode = ProductExcelMapper.cleanCodeCell(barcodeRaw)
        val skuRaw = raw(ProductColumn.SKU)
        val sku = ProductExcelMapper.cleanCodeCell(skuRaw)

        // التحقق من الصيغة العلمية للباركود (مثل 6.22E+12)
        if (barcode.isNotEmpty() && ProductExcelMapper.looksLikeScientificNotation(barcode)) {
            addWarning(
                ProductColumn.BARCODE,
                "الباركود يظهر بصيغة علمية ($barcode) وربما حوّله Excel لرقم؛ يُنصح بتنسيق عمود الباركود كنص (@).",
                barcode
            )
        }

        // المطابقة بالترتيب: id -> barcode -> sku -> جديد
        val matchedId: String? = when {
            rawId.isNotEmpty() && lookup.byId.containsKey(rawId) -> rawId
            barcode.isNotEmpty() && lookup.byBarcode.containsKey(barcode) -> lookup.byBarcode[barcode]
            sku.isNotEmpty() && lookup.bySkuLower.containsKey(sku.lowercase(Locale.ROOT)) -> lookup.bySkuLower[sku.lowercase(Locale.ROOT)]
            else -> null
        }

        val action = when (options.mode) {
            ProductImportMode.ADD_ONLY -> if (matchedId != null) RowAction.SKIP else RowAction.INSERT
            ProductImportMode.UPDATE_ONLY -> if (matchedId != null) RowAction.UPDATE else RowAction.SKIP
            ProductImportMode.ADD_AND_UPDATE -> if (matchedId != null) RowAction.UPDATE else RowAction.INSERT
        }

        val targetId = matchedId ?: rawId.ifBlank { UUID.randomUUID().toString() }

        if (action == RowAction.SKIP) {
            return ParsedImportRow(
                sheetName = sheetName,
                rowNumber = rowNumber,
                action = RowAction.SKIP,
                targetId = targetId,
                hasError = false,
                issues = issues
            )
        }

        if (name.isBlank()) {
            addError(ProductColumn.NAME, "اسم المنتج مطلوب ولا يمكن أن يكون فارغاً.")
        }

        // فحص تكرار الباركود مع منتج آخر في قاعدة البيانات أو في نفس الملف
        if (barcode.isNotEmpty()) {
            val dbOwner = lookup.byBarcode[barcode]
            val fileOwner = seenBarcodesInFile[barcode]
            val conflictsWithDb = dbOwner != null && dbOwner != targetId
            val conflictsWithFile = fileOwner != null && fileOwner != targetId
            if (conflictsWithDb || conflictsWithFile) {
                val msg = if (conflictsWithFile) {
                    "باركود مكرر داخل نفس الملف ($barcode)."
                } else {
                    "الباركود ($barcode) مستخدم بالفعل لمنتج آخر في المتجر."
                }
                if (options.duplicateBarcodePolicy == DuplicateBarcodePolicy.REJECT_ROW) {
                    addError(ProductColumn.BARCODE, msg, barcode)
                } else {
                    addWarning(ProductColumn.BARCODE, "$msg (تم السماح بناءً على إعداداتك)", barcode)
                }
            }
        }

        // تحليل الأرقام
        fun parseNonNegative(col: ProductColumn, allowNegative: Boolean = false): Double? {
            val v = raw(col) ?: return null
            return try {
                val d = ProductExcelMapper.parseFlexibleDouble(v)
                if (d != null && !allowNegative && d < 0.0) {
                    addError(col, "القيمة لا يمكن أن تكون سالبة ($v).", v)
                    null
                } else {
                    d
                }
            } catch (e: NumberFormatException) {
                addError(col, "قيمة رقمية غير صالحة: $v", v)
                null
            }
        }

        val buyPrice = if (canViewCost) parseNonNegative(ProductColumn.BUY_PRICE) else null
        val sellPrice = parseNonNegative(ProductColumn.SELL_PRICE)
        val wholesalePrice = parseNonNegative(ProductColumn.WHOLESALE_PRICE)
        val specialPrice = parseNonNegative(ProductColumn.SPECIAL_PRICE)
        val minAllowedPrice = parseNonNegative(ProductColumn.MIN_ALLOWED_PRICE)
        val minStock = parseNonNegative(ProductColumn.MIN_STOCK)
        val maxStock = parseNonNegative(ProductColumn.MAX_STOCK)
        val currentStock = if (canAdjustStock) parseNonNegative(ProductColumn.CURRENT_STOCK, allowNegative = true) else null

        // تحذير إذا كان سعر البيع أقل من سعر الشراء
        val effectiveBuy = buyPrice ?: lookup.byId[targetId]?.buyPrice ?: 0.0
        val effectiveSell = sellPrice ?: 0.0
        if (canViewCost && effectiveBuy > 0.0 && effectiveSell > 0.0 && effectiveSell < effectiveBuy) {
            addWarning(
                ProductColumn.SELL_PRICE,
                "سعر البيع ($effectiveSell) أقل من سعر الشراء ($effectiveBuy).",
                effectiveSell.toString()
            )
        }

        // تحليل القيم المنطقية والنوع والتاريخ
        val isActive = try {
            raw(ProductColumn.IS_ACTIVE)?.let { ProductExcelMapper.parseFlexibleBoolean(it) }
        } catch (e: IllegalArgumentException) {
            addError(ProductColumn.IS_ACTIVE, e.message ?: "قيمة غير صالحة", raw(ProductColumn.IS_ACTIVE).orEmpty())
            null
        }

        val hasExpiry = try {
            raw(ProductColumn.HAS_EXPIRY)?.let { ProductExcelMapper.parseFlexibleBoolean(it) }
        } catch (e: IllegalArgumentException) {
            addError(ProductColumn.HAS_EXPIRY, e.message ?: "قيمة غير صالحة", raw(ProductColumn.HAS_EXPIRY).orEmpty())
            null
        }

        val itemType = try {
            raw(ProductColumn.ITEM_TYPE)?.let { ProductExcelMapper.parseItemType(it) }
        } catch (e: IllegalArgumentException) {
            addError(ProductColumn.ITEM_TYPE, e.message ?: "نوع غير صالح", raw(ProductColumn.ITEM_TYPE).orEmpty())
            null
        }

        val expiryDate = try {
            raw(ProductColumn.EXPIRY_DATE)?.let { ProductExcelMapper.parseFlexibleDateMillis(it) }
        } catch (e: IllegalArgumentException) {
            addError(ProductColumn.EXPIRY_DATE, e.message ?: "تاريخ غير صالح", raw(ProductColumn.EXPIRY_DATE).orEmpty())
            null
        }

        return ParsedImportRow(
            sheetName = sheetName,
            rowNumber = rowNumber,
            action = action,
            targetId = targetId,
            hasError = hasError,
            issues = issues,
            name = name,
            sku = sku,
            skuPresent = colMap.containsKey(ProductColumn.SKU),
            barcode = barcode,
            barcodePresent = colMap.containsKey(ProductColumn.BARCODE),
            description = raw(ProductColumn.DESCRIPTION)?.trim(),
            descriptionPresent = colMap.containsKey(ProductColumn.DESCRIPTION),
            categoryName = raw(ProductColumn.CATEGORY)?.trim(),
            categoryPresent = colMap.containsKey(ProductColumn.CATEGORY),
            brand = raw(ProductColumn.BRAND)?.trim(),
            brandPresent = colMap.containsKey(ProductColumn.BRAND),
            buyPrice = buyPrice,
            buyPricePresent = colMap.containsKey(ProductColumn.BUY_PRICE),
            sellPrice = sellPrice,
            sellPricePresent = colMap.containsKey(ProductColumn.SELL_PRICE),
            wholesalePrice = wholesalePrice,
            wholesalePricePresent = colMap.containsKey(ProductColumn.WHOLESALE_PRICE),
            specialPrice = specialPrice,
            specialPricePresent = colMap.containsKey(ProductColumn.SPECIAL_PRICE),
            minAllowedPrice = minAllowedPrice,
            minAllowedPricePresent = colMap.containsKey(ProductColumn.MIN_ALLOWED_PRICE),
            minStock = minStock,
            minStockPresent = colMap.containsKey(ProductColumn.MIN_STOCK),
            maxStock = maxStock,
            maxStockPresent = colMap.containsKey(ProductColumn.MAX_STOCK),
            currentStock = currentStock,
            currentStockPresent = colMap.containsKey(ProductColumn.CURRENT_STOCK),
            unit = raw(ProductColumn.UNIT)?.trim(),
            unitPresent = colMap.containsKey(ProductColumn.UNIT),
            supplierName = raw(ProductColumn.SUPPLIER)?.trim(),
            supplierPresent = colMap.containsKey(ProductColumn.SUPPLIER),
            isActive = isActive,
            isActivePresent = colMap.containsKey(ProductColumn.IS_ACTIVE),
            hasExpiry = hasExpiry,
            hasExpiryPresent = colMap.containsKey(ProductColumn.HAS_EXPIRY),
            expiryDate = expiryDate,
            expiryDatePresent = colMap.containsKey(ProductColumn.EXPIRY_DATE),
            batchNumber = raw(ProductColumn.BATCH_NUMBER)?.trim(),
            batchNumberPresent = colMap.containsKey(ProductColumn.BATCH_NUMBER),
            itemType = itemType,
            recipeNotes = raw(ProductColumn.RECIPE_NOTES)?.trim(),
            recipeNotesPresent = colMap.containsKey(ProductColumn.RECIPE_NOTES)
        )
    }

    private suspend fun resolveOrCreateCategoryId(
        db: AppDatabase,
        rawName: String?,
        cache: MutableMap<String, CategoryEntity>,
        now: Long
    ): String? {
        val trimmed = rawName?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed == "-" || trimmed == "بدون تصنيف") return null
        val key = ProductExcelMapper.normalizeArabicKey(trimmed)
        if (key.isEmpty()) return null
        cache[key]?.let { return it.id }

        val created = CategoryEntity(
            id = UUID.randomUUID().toString(),
            name = trimmed,
            createdAt = now,
            updatedAt = now
        )
        db.categoryDao().insertCategory(created)
        cache[key] = created
        return created.id
    }

    private suspend fun resolveOrCreateSupplierId(
        db: AppDatabase,
        rawName: String?,
        cache: MutableMap<String, SupplierEntity>,
        autoCreate: Boolean,
        now: Long
    ): String? {
        val trimmed = rawName?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed == "-") return null
        val key = ProductExcelMapper.normalizeArabicKey(trimmed)
        if (key.isEmpty()) return null
        cache[key]?.let { return it.id }
        if (!autoCreate) return null

        val created = SupplierEntity(
            id = UUID.randomUUID().toString(),
            name = trimmed,
            createdAt = now,
            updatedAt = now
        )
        db.supplierDao().insertSupplier(created)
        cache[key] = created
        return created.id
    }

    private suspend fun createVerifiedSafetyBackup(
        context: Context,
        db: AppDatabase,
        customCreator: (suspend () -> File?)?
    ): File? {
        if (customCreator != null) {
            return customCreator()?.takeIf { it.exists() && it.length() > 0L }
        }
        // 1. محاولة النسخة المباشرة لملف قاعدة البيانات مع التحقق PRAGMA integrity_check
        val sqliteBackup = runCatching {
            DatabaseBackupUtils.backupDatabaseFile(context, "safety_pre_excel_import", db)
        }.getOrNull()
        if (sqliteBackup != null && sqliteBackup.exists() && sqliteBackup.length() > 0L) {
            return sqliteBackup
        }

        // 2. بديل مُتحقق منه (مفيد أيضاً لقواعد البيانات في الذاكرة): نسخة JSON مضغوطة بـ GZIP مع تحقق قراءة فعلي
        return runCatching {
            val backupDir = File(context.filesDir, "db_backups").apply { mkdirs() }
            val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val jsonGzFile = File(backupDir, "safety_pre_excel_import_$ts.json.gz")
            val json = BackupHelper.createFullBackupJson(db)
            val compressed = BackupHelper.gzipCompress(json.toByteArray(Charsets.UTF_8))
            FileOutputStream(jsonGzFile).use { it.write(compressed) }
            // تحقق من سلامة النسخة المكتوبة فعلياً
            val verifyBytes = jsonGzFile.readBytes()
            val verifyJson = String(BackupHelper.gzipDecompress(verifyBytes), Charsets.UTF_8)
            val parsed = JSONObject(verifyJson)
            if (!parsed.has("version")) {
                jsonGzFile.delete()
                null
            } else {
                jsonGzFile
            }
        }.getOrNull()
    }

    private class IssueReportStreamWriter(private val targetFile: File?) {
        private var workbook: StreamingXlsxWorkbook? = null
        private var sheetWriter: StreamingXlsxWorkbook.SheetRowWriter? = null
        private var count = 0

        fun write(issue: ImportRowIssue) {
            if (targetFile == null) return
            if (workbook == null) {
                val spec = StreamingSheetSpec(
                    name = "الأخطاء والتحذيرات",
                    headers = listOf("الورقة", "رقم الصف", "النوع", "الحقل", "الوصف", "القيمة الأصلية"),
                    colWidths = listOf(16.0, 12.0, 12.0, 20.0, 48.0, 24.0),
                    textColumnIndices = setOf(5),
                    rightToLeft = true,
                    freezeHeaderRow = true
                )
                workbook = StreamingXlsxWorkbook.open(targetFile, listOf(spec))
                sheetWriter = workbook?.beginSheet(0)
            }
            sheetWriter?.writeRow(
                listOf(
                    issue.sheetName,
                    issue.rowNumber,
                    issue.severity.labelAr,
                    issue.fieldName,
                    issue.messageAr,
                    issue.rawValue
                )
            )
            count++
        }

        fun close() {
            runCatching { sheetWriter?.close() }
            runCatching { workbook?.close() }
            sheetWriter = null
            workbook = null
        }

        fun writtenFileOrNull(): File? = if (count > 0 && targetFile?.exists() == true) targetFile else null
    }

    fun defaultExportFileName(): String {
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        return "منتجات_متجري_$ts"
    }
}
