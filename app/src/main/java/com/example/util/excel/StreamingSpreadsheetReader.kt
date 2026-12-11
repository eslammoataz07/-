package com.example.util.excel

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipInputStream

/**
 * خيارات الأمان وحدود القراءة المتدفقة لملفات Excel (.xlsx) و CSV.
 */
data class SpreadsheetReadLimits(
    val maxFileSizeBytes: Long = 150L * 1024L * 1024L, // 150 MB
    val maxZipEntries: Int = 500,
    val maxUncompressedTotalBytes: Long = 1500L * 1024L * 1024L, // 1.5 GB (يسمح بملفات 200k-1M صف مع حماية من zip-bomb)
    val maxColumnsPerRow: Int = 200,
    val maxSharedStrings: Int = 2_000_000
)

class SpreadsheetSecurityException(message: String) : SecurityException(message)

/**
 * قارئ متدفق حقيقي (True Streaming) لملفات `.xlsx` (عبر ZipInputStream + XmlPullParser)
 * وملفات `.csv` (UTF-8 مع أو بدون BOM) بذاكرة ثابتة تقريباً مهما كان عدد الصفوف.
 *
 * يدعم ملفات Excel الحقيقية:
 * - `sharedStrings.xml` (بما فيها النصوص المنسقة `<si><r><t>`)
 * - `inlineStr` و `t="str"` (نتائج الصيغ المحفوظة مع تجاهل `<f>`)
 * - الأرقام وتواريخ Excel التسلسلية (Serial Dates مع اكتشاف أنماط التاريخ في `styles.xml`)
 * - الخلايا والأعمدة الفارغة المتخطاة عبر تحليل مرجع الخلية (`C5`, `AA12`)
 * - الأوراق المتعددة (بترتيب `workbook.xml` مع تجاهل أوراق «تعليمات» الاختياري)
 * - حماية ضد XXE و zip-bomb والماكرو والروابط الخارجية
 */
object StreamingSpreadsheetReader {

    enum class FileFormat { XLSX, CSV }

    fun detectFormat(file: File, fileNameHint: String? = null): FileFormat {
        val hint = (fileNameHint ?: file.name).lowercase(Locale.ROOT)
        // فحص التوقيع السحري لـ ZIP (PK\x03\x04)
        val header = ByteArray(4)
        val read = FileInputStream(file).use { it.read(header) }
        if (read >= 2 && header[0] == 0x50.toByte() && header[1] == 0x4B.toByte()) {
            return FileFormat.XLSX
        }
        if (hint.endsWith(".csv") || hint.endsWith(".txt")) {
            return FileFormat.CSV
        }
        if (hint.endsWith(".xlsx")) {
            throw IllegalArgumentException("الملف المختار ليس ملف Excel (.xlsx) صالحاً.")
        }
        return FileFormat.CSV
    }

    /**
     * يقرأ الملف صفاً بصف ويستدعي [onRow] لكل صف:
     * @param sheetName اسم الورقة (أو "CSV")
     * @param sheetIndex ترتيب الورقة (0-based)
     * @param rowNumber رقم الصف في الورقة (1-based كما يظهر في Excel)
     * @param cells قيم الأعمدة في الصف (فهرس 0 = العمود A)
     */
    fun streamRows(
        file: File,
        fileNameHint: String? = null,
        skipInstructionSheets: Boolean = true,
        limits: SpreadsheetReadLimits = SpreadsheetReadLimits(),
        isCancelled: () -> Boolean = { false },
        onRow: (sheetName: String, sheetIndex: Int, rowNumber: Int, cells: List<String>) -> Unit
    ) {
        if (!file.exists() || !file.isFile) {
            throw IllegalArgumentException("الملف غير موجود.")
        }
        if (file.length() > limits.maxFileSizeBytes) {
            throw SpreadsheetSecurityException("حجم الملف يتجاوز الحد المسموح به (${limits.maxFileSizeBytes / (1024 * 1024)} ميجابايت).")
        }
        when (detectFormat(file, fileNameHint)) {
            FileFormat.XLSX -> streamXlsx(file, skipInstructionSheets, limits, isCancelled, onRow)
            FileFormat.CSV -> streamCsv(file, limits, isCancelled, onRow)
        }
    }

    private fun streamCsv(
        file: File,
        limits: SpreadsheetReadLimits,
        isCancelled: () -> Boolean,
        onRow: (String, Int, Int, List<String>) -> Unit
    ) {
        BufferedReader(InputStreamReader(BufferedInputStream(FileInputStream(file), 64 * 1024), Charsets.UTF_8), 64 * 1024).use { reader ->
            var rowNum = 0
            var delimiter: Char? = null
            var firstLine = true

            while (true) {
                if (isCancelled()) return
                val rawRow = readLogicalCsvRecord(reader) ?: break
                var line = rawRow
                if (firstLine) {
                    firstLine = false
                    if (line.startsWith("\uFEFF")) {
                        line = line.substring(1)
                    }
                    delimiter = detectCsvDelimiter(line)
                }
                if (line.isBlank()) continue
                rowNum++
                val cells = parseCsvLine(line, delimiter ?: ',', limits.maxColumnsPerRow)
                onRow("CSV", 0, rowNum, cells)
            }
        }
    }

    private fun detectCsvDelimiter(headerLine: String): Char {
        var commas = 0
        var semicolons = 0
        var inQuotes = false
        for (ch in headerLine) {
            when (ch) {
                '"' -> inQuotes = !inQuotes
                ',' -> if (!inQuotes) commas++
                ';' -> if (!inQuotes) semicolons++
            }
        }
        return if (semicolons > commas) ';' else ','
    }

    private fun readLogicalCsvRecord(reader: BufferedReader): String? {
        val firstLine = reader.readLine() ?: return null
        var quoteCount = countQuotes(firstLine)
        if (quoteCount % 2 == 0) return firstLine

        val sb = StringBuilder(firstLine)
        var extraLines = 0
        while (quoteCount % 2 != 0 && extraLines < 50) {
            val next = reader.readLine() ?: break
            sb.append('\n').append(next)
            quoteCount += countQuotes(next)
            extraLines++
        }
        return sb.toString()
    }

    private fun countQuotes(s: String): Int {
        var c = 0
        for (i in 0 until s.length) if (s[i] == '"') c++
        return c
    }

    private fun parseCsvLine(line: String, delimiter: Char, maxCols: Int): List<String> {
        val result = ArrayList<String>(24)
        val cell = StringBuilder()
        var i = 0
        val len = line.length
        var inQuotes = false

        while (i < len) {
            val ch = line[i]
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < len && line[i + 1] == '"') {
                        cell.append('"')
                        i += 2
                        continue
                    } else {
                        inQuotes = false
                    }
                } else {
                    cell.append(ch)
                }
            } else {
                when (ch) {
                    '"' -> if (cell.isEmpty()) inQuotes = true else cell.append(ch)
                    delimiter -> {
                        if (result.size < maxCols) result.add(cell.toString())
                        cell.setLength(0)
                    }
                    else -> cell.append(ch)
                }
            }
            i++
        }
        if (result.size < maxCols) result.add(cell.toString())
        return result
    }

    // -------------------------------------------------------------------------
    // True Streaming XLSX Reader (2 lightweight ZIP passes: metadata/SST -> sheets)
    // -------------------------------------------------------------------------

    private data class SheetMeta(val name: String, val path: String)

    private class BoundedInputStream(
        input: InputStream,
        private val maxTotalBytes: Long,
        private val sharedCounter: LongArray
    ) : FilterInputStream(input) {
        override fun read(): Int {
            val b = super.read()
            if (b != -1) {
                sharedCounter[0] += 1L
                if (sharedCounter[0] > maxTotalBytes) {
                    throw SpreadsheetSecurityException("تم رفض الملف: حجم البيانات بعد فك الضغط يتجاوز الحد الآمن.")
                }
            }
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = super.read(b, off, len)
            if (n > 0) {
                sharedCounter[0] += n.toLong()
                if (sharedCounter[0] > maxTotalBytes) {
                    throw SpreadsheetSecurityException("تم رفض الملف: حجم البيانات بعد فك الضغط يتجاوز الحد الآمن.")
                }
            }
            return n
        }

        // Do NOT close underlying ZipInputStream when XmlPullParser finishes a single entry
        override fun close() = Unit
    }

    private fun createSecureParser(): XmlPullParser {
        val factory = XmlPullParserFactory.newInstance()
        factory.isNamespaceAware = true
        runCatching { factory.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false) }
        runCatching { factory.setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        return factory.newPullParser()
    }

    private fun streamXlsx(
        file: File,
        skipInstructionSheets: Boolean,
        limits: SpreadsheetReadLimits,
        isCancelled: () -> Boolean,
        onRow: (String, Int, Int, List<String>) -> Unit
    ) {
        val totalBytesCounter = longArrayOf(0L)
        var workbookSheets = emptyList<Pair<String, String>>() // (name, rId)
        val relIdToTarget = HashMap<String, String>()
        val sharedStrings = ArrayList<String>()
        val dateStyleIndices = HashSet<Int>()
        val fallbackSheetPaths = ArrayList<String>()

        // Pass 1: استخراج workbook.xml، العلاقات، styles.xml، و sharedStrings.xml مع فحص الأمان
        ZipInputStream(BufferedInputStream(FileInputStream(file), 64 * 1024)).use { zis ->
            var entryCount = 0
            while (true) {
                if (isCancelled()) return
                val entry = zis.nextEntry ?: break
                entryCount++
                if (entryCount > limits.maxZipEntries) {
                    throw SpreadsheetSecurityException("عدد الملفات الداخلية داخل ملف Excel يتجاوز الحد الآمن (${limits.maxZipEntries}).")
                }
                val name = entry.name.replace('\\', '/').trimStart('/')
                if (name.contains("..")) {
                    throw SpreadsheetSecurityException("مسار غير آمن داخل أرشيف ملف Excel.")
                }
                val bounded = BoundedInputStream(zis, limits.maxUncompressedTotalBytes, totalBytesCounter)
                when {
                    name.equals("xl/workbook.xml", ignoreCase = true) -> {
                        workbookSheets = parseWorkbookSheets(bounded)
                    }
                    name.equals("xl/_rels/workbook.xml.rels", ignoreCase = true) -> {
                        parseWorkbookRels(bounded, relIdToTarget)
                    }
                    name.equals("xl/styles.xml", ignoreCase = true) -> {
                        parseDateStyleIndices(bounded, dateStyleIndices)
                    }
                    name.equals("xl/sharedStrings.xml", ignoreCase = true) -> {
                        parseSharedStrings(bounded, sharedStrings, limits.maxSharedStrings, isCancelled)
                    }
                    name.startsWith("xl/worksheets/sheet", ignoreCase = true) && name.endsWith(".xml", ignoreCase = true) -> {
                        fallbackSheetPaths.add(name)
                    }
                    // تجاهل الماكرو (vbaProject.bin) والروابط الخارجية والرسومات عمداً لأسباب أمنية
                }
                zis.closeEntry()
            }
        }

        // تحديد الأوراق المطلوب قراءتها بترتيب المصنف
        val resolvedSheets: List<SheetMeta> = if (workbookSheets.isNotEmpty()) {
            workbookSheets.mapNotNull { (sheetName, rId) ->
                val target = relIdToTarget[rId] ?: return@mapNotNull null
                val normalizedPath = if (target.startsWith("/")) {
                    target.trimStart('/')
                } else if (target.startsWith("xl/")) {
                    target
                } else {
                    "xl/${target.trimStart('/')}"
                }
                SheetMeta(sheetName, normalizedPath)
            }
        } else {
            fallbackSheetPaths.sorted().mapIndexed { idx, path ->
                SheetMeta("ورقة ${idx + 1}", path)
            }
        }

        val targetSheets = resolvedSheets.filter { sheet ->
            if (!skipInstructionSheets) true
            else !isInstructionSheetName(sheet.name)
        }
        val pathToSheetIndex = targetSheets.withIndex().associate { (idx, meta) ->
            meta.path.lowercase(Locale.ROOT) to (idx to meta.name)
        }
        if (pathToSheetIndex.isEmpty()) return

        // Pass 2: قراءة الأوراق صفاً بصف بتدفق كامل وذاكرة ثابتة
        ZipInputStream(BufferedInputStream(FileInputStream(file), 64 * 1024)).use { zis ->
            while (true) {
                if (isCancelled()) return
                val entry = zis.nextEntry ?: break
                val name = entry.name.replace('\\', '/').trimStart('/').lowercase(Locale.ROOT)
                val target = pathToSheetIndex[name]
                if (target != null) {
                    val bounded = BoundedInputStream(zis, limits.maxUncompressedTotalBytes, totalBytesCounter)
                    parseWorksheetStreaming(
                        input = bounded,
                        sheetName = target.second,
                        sheetIndex = target.first,
                        sharedStrings = sharedStrings,
                        dateStyleIndices = dateStyleIndices,
                        maxCols = limits.maxColumnsPerRow,
                        isCancelled = isCancelled,
                        onRow = onRow
                    )
                }
                zis.closeEntry()
            }
        }
    }

    private fun isInstructionSheetName(name: String): Boolean {
        val norm = name.trim().lowercase(Locale.ROOT)
        return norm == "تعليمات" ||
            norm == "التعليمات" ||
            norm == "إرشادات" ||
            norm == "instructions" ||
            norm == "readme" ||
            norm == "help"
    }

    private fun parseWorkbookSheets(input: InputStream): List<Pair<String, String>> {
        val result = ArrayList<Pair<String, String>>()
        val parser = createSecureParser()
        parser.setInput(input, "UTF-8")
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name == "sheet") {
                val name = parser.getAttributeValue(null, "name") ?: ""
                var rId: String? = null
                for (i in 0 until parser.attributeCount) {
                    if (parser.getAttributeName(i) == "id") {
                        rId = parser.getAttributeValue(i)
                        break
                    }
                }
                if (!rId.isNullOrBlank()) {
                    result.add(name to rId)
                }
            }
            event = parser.next()
        }
        return result
    }

    private fun parseWorkbookRels(input: InputStream, out: MutableMap<String, String>) {
        val parser = createSecureParser()
        parser.setInput(input, "UTF-8")
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name == "Relationship") {
                val id = parser.getAttributeValue(null, "Id")
                val target = parser.getAttributeValue(null, "Target")
                if (!id.isNullOrBlank() && !target.isNullOrBlank()) {
                    out[id] = target
                }
            }
            event = parser.next()
        }
    }

    private fun parseDateStyleIndices(input: InputStream, outDateStyles: MutableSet<Int>) {
        val customDateFmtIds = HashSet<Int>()
        val parser = createSecureParser()
        parser.setInput(input, "UTF-8")
        var inCellXfs = false
        var xfIdx = 0
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "numFmt" -> {
                        val id = parser.getAttributeValue(null, "numFmtId")?.toIntOrNull()
                        val code = parser.getAttributeValue(null, "formatCode").orEmpty().lowercase(Locale.ROOT)
                        if (id != null && looksLikeDateFormat(code)) {
                            customDateFmtIds.add(id)
                        }
                    }
                    "cellXfs" -> {
                        inCellXfs = true
                        xfIdx = 0
                    }
                    "xf" -> if (inCellXfs) {
                        val numFmtId = parser.getAttributeValue(null, "numFmtId")?.toIntOrNull() ?: 0
                        if (numFmtId in BUILTIN_DATE_FMT_IDS || numFmtId in customDateFmtIds) {
                            outDateStyles.add(xfIdx)
                        }
                        xfIdx++
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name == "cellXfs") inCellXfs = false
                }
            }
            event = parser.next()
        }
    }

    private fun looksLikeDateFormat(formatCode: String): Boolean {
        if (formatCode.isBlank()) return false
        val stripped = formatCode.replace(Regex("\"[^\"]*\""), "").replace(Regex("\\[[^\\]]*\\]"), "")
        return (stripped.contains('y') || stripped.contains('d')) && !stripped.contains('#') && !stripped.contains("0.0")
    }

    private fun parseSharedStrings(
        input: InputStream,
        out: MutableList<String>,
        maxSharedStrings: Int,
        isCancelled: () -> Boolean
    ) {
        val parser = createSecureParser()
        parser.setInput(input, "UTF-8")
        val sb = StringBuilder()
        var inSi = false
        var inT = false
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (isCancelled()) return
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "si" -> {
                        inSi = true
                        sb.setLength(0)
                    }
                    "t" -> if (inSi) inT = true
                }
                XmlPullParser.TEXT -> {
                    if (inT) sb.append(parser.text ?: "")
                }
                XmlPullParser.END_TAG -> when (parser.name) {
                    "t" -> inT = false
                    "si" -> {
                        if (out.size >= maxSharedStrings) {
                            throw SpreadsheetSecurityException("عدد النصوص المشتركة في ملف Excel يتجاوز الحد المسموح.")
                        }
                        out.add(sb.toString())
                        inSi = false
                    }
                }
            }
            event = parser.next()
        }
    }

    private fun parseWorksheetStreaming(
        input: InputStream,
        sheetName: String,
        sheetIndex: Int,
        sharedStrings: List<String>,
        dateStyleIndices: Set<Int>,
        maxCols: Int,
        isCancelled: () -> Boolean,
        onRow: (String, Int, Int, List<String>) -> Unit
    ) {
        val parser = createSecureParser()
        parser.setInput(input, "UTF-8")

        var inRow = false
        var rowNumber = 0
        val rowCells = ArrayList<String>(24)
        var nextImplicitCol = 0

        var inCell = false
        var cellCol = 0
        var cellType = ""
        var cellStyle = -1
        var inV = false
        var inIs = false
        var inT = false
        var inF = false
        val valueBuf = StringBuilder()

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (isCancelled()) return
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "row" -> {
                        inRow = true
                        val rAttr = parser.getAttributeValue(null, "r")?.toIntOrNull()
                        rowNumber = rAttr ?: (rowNumber + 1)
                        rowCells.clear()
                        nextImplicitCol = 0
                    }
                    "c" -> if (inRow) {
                        inCell = true
                        val ref = parser.getAttributeValue(null, "r")
                        cellCol = if (!ref.isNullOrBlank()) parseColumnIndexFromRef(ref) else nextImplicitCol
                        nextImplicitCol = cellCol + 1
                        cellType = parser.getAttributeValue(null, "t").orEmpty()
                        cellStyle = parser.getAttributeValue(null, "s")?.toIntOrNull() ?: -1
                        valueBuf.setLength(0)
                        inV = false
                        inIs = false
                        inT = false
                        inF = false
                    }
                    "f" -> if (inCell) {
                        // نتجاهل نص الصيغة عمداً ونقرأ القيمة المحسوبة المخزنة في <v> فقط
                        inF = true
                    }
                    "v" -> if (inCell && !inF) {
                        inV = true
                    }
                    "is" -> if (inCell) {
                        inIs = true
                    }
                    "t" -> if (inCell && inIs) {
                        inT = true
                    }
                }
                XmlPullParser.TEXT -> {
                    if (inV || inT) {
                        valueBuf.append(parser.text ?: "")
                    }
                }
                XmlPullParser.END_TAG -> when (parser.name) {
                    "f" -> inF = false
                    "v" -> inV = false
                    "t" -> inT = false
                    "is" -> inIs = false
                    "c" -> if (inCell) {
                        if (cellCol in 0 until maxCols) {
                            val raw = valueBuf.toString()
                            val resolved = when (cellType) {
                                "s" -> {
                                    val idx = raw.trim().toIntOrNull()
                                    if (idx != null && idx in sharedStrings.indices) sharedStrings[idx] else ""
                                }
                                "inlineStr", "str" -> raw
                                "b" -> if (raw.trim() == "1" || raw.equals("true", ignoreCase = true)) "1" else "0"
                                "e" -> "" // خطأ صيغة (#REF!, #DIV/0!, ...)
                                else -> {
                                    if (cellStyle in dateStyleIndices) {
                                        val serial = raw.trim().toDoubleOrNull()
                                        if (serial != null && serial > 1.0 && serial < 200_000.0) {
                                            excelSerialToIsoDate(serial)
                                        } else {
                                            raw
                                        }
                                    } else {
                                        raw
                                    }
                                }
                            }
                            while (rowCells.size <= cellCol) {
                                rowCells.add("")
                            }
                            rowCells[cellCol] = resolved
                        }
                        inCell = false
                    }
                    "row" -> if (inRow) {
                        if (rowCells.any { it.isNotBlank() }) {
                            onRow(sheetName, sheetIndex, rowNumber, ArrayList(rowCells))
                        }
                        inRow = false
                    }
                }
            }
            event = parser.next()
        }
    }

    internal fun parseColumnIndexFromRef(cellRef: String): Int {
        var col = 0
        for (i in 0 until cellRef.length) {
            val ch = cellRef[i]
            if (ch in 'A'..'Z') {
                col = col * 26 + (ch - 'A' + 1)
            } else if (ch in 'a'..'z') {
                col = col * 26 + (ch - 'a' + 1)
            } else {
                break
            }
        }
        return (col - 1).coerceAtLeast(0)
    }

    internal fun excelSerialToIsoDate(serial: Double): String {
        val wholeDays = serial.toInt()
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear()
            // Excel 1900 epoch with Lotus 1-2-3 leap-year offset = 1899-12-30
            set(1899, Calendar.DECEMBER, 30, 0, 0, 0)
            add(Calendar.DAY_OF_YEAR, wholeDays)
        }
        val df = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return df.format(cal.time)
    }

    private val BUILTIN_DATE_FMT_IDS = setOf(14, 15, 16, 17, 18, 19, 20, 21, 22, 45, 46, 47)
}
