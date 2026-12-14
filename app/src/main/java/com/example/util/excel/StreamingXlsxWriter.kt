package com.example.util.excel

import java.io.BufferedOutputStream
import java.io.BufferedWriter
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.util.Locale
import java.util.TimeZone
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * قيمة تاريخ/وقت حقيقية لـ Excel (رقم تسلسلي بتوقيت محدد مثل Africa/Cairo)
 * بدل تخزين التاريخ كنص عادي حتى يعمل الفرز والتصفية في Excel وGoogle Sheets.
 */
data class ExcelDateValue(
    val epochMillis: Long,
    val timeZone: TimeZone = TimeZone.getTimeZone("Africa/Cairo")
) {
    /** تحويل Unix epoch millis إلى الرقم التسلسلي القياسي لـ Excel (1900 date system) */
    fun toExcelSerialDate(): Double {
        val offsetMillis = timeZone.getOffset(epochMillis).toLong()
        val localMillis = epochMillis + offsetMillis
        return (localMillis.toDouble() / 86_400_000.0) + 25569.0
    }
}

/**
 * مواصفات ورقة في مصنف Excel متدفق (Streaming XLSX).
 */
data class StreamingSheetSpec(
    val name: String,
    val headers: List<String>,
    val colWidths: List<Double>,
    /** فهارس الأعمدة (0-based) التي يجب تنسيقها كنص صريح (`@` / numFmtId=49) مثل الباركود وSKU */
    val textColumnIndices: Set<Int> = emptySet(),
    /** فهارس الأعمدة (0-based) التي تُنسق كعملة (`#,##0.00`) */
    val currencyColumnIndices: Set<Int> = emptySet(),
    /** فهارس الأعمدة (0-based) التي تُنسق كتاريخ/وقت (`yyyy-mm-dd hh:mm`) */
    val dateColumnIndices: Set<Int> = emptySet(),
    val rightToLeft: Boolean = true,
    val freezeHeaderRow: Boolean = true
)

/**
 * كاتب OpenXML (.xlsx) متدفق بالكامل بذاكرة ثابتة O(1):
 * - يكتب صفاً بصف مباشرة إلى ZipOutputStream عبر BufferedWriter بدون تحميل الورقة أو sharedStrings في الذاكرة.
 * - يستخدم `t="inlineStr"` القياسي المدعوم في Microsoft Excel وGoogle Sheets وLibreOffice وWPS Office وApple Numbers.
 * - يدعم تنسيق النص الصريح (`@`, numFmtId="49") لأعمدة الباركود والـ SKU لمنع التحويل العلمي أو حذف الأصفار البادئة.
 * - يدعم أعمدة العملة (`#,##0.00`) والتاريخ الحقيقي (`yyyy-mm-dd hh:mm`) وصفوف الإجماليات البارزة.
 * - يعقّم المحارف غير الصالحة في XML 1.0 ويهرب محارف XML بكفاءة عالية.
 */
class StreamingXlsxWorkbook(
    outputStream: OutputStream,
    private val sheetSpecs: List<StreamingSheetSpec>,
    compressionLevel: Int = Deflater.DEFAULT_COMPRESSION,
    private val useSharedStrings: Boolean = false
) : Closeable {

    private val zos = ZipOutputStream(BufferedOutputStream(outputStream, 64 * 1024)).apply {
        setLevel(compressionLevel)
    }
    private val writer = BufferedWriter(OutputStreamWriter(zos, Charsets.UTF_8), 64 * 1024)
    private var headerPartsWritten = false
    private var currentSheetIndex = -1
    private var sheetOpen = false
    private var closed = false
    private val sharedStringIndex = if (useSharedStrings) LinkedHashMap<String, Int>() else null
    private val sharedStringList = if (useSharedStrings) ArrayList<String>() else null
    private var sharedStringTotalCount = 0

    private fun internSharedString(text: String): Int {
        sharedStringTotalCount++
        val map = sharedStringIndex!!
        return map.getOrPut(text) {
            val idx = sharedStringList!!.size
            sharedStringList.add(text)
            idx
        }
    }

    init {
        require(sheetSpecs.isNotEmpty()) { "يجب تحديد ورقة واحدة على الأقل" }
    }

    private fun ensureWorkbookHeaderWritten() {
        if (headerPartsWritten) return
        headerPartsWritten = true
        writeStaticEntry("[Content_Types].xml", buildContentTypesXml())
        writeStaticEntry("_rels/.rels", ROOT_RELS_XML)
        writeStaticEntry("xl/_rels/workbook.xml.rels", buildWorkbookRelsXml())
        writeStaticEntry("xl/workbook.xml", buildWorkbookXml())
        writeStaticEntry("xl/styles.xml", STYLES_XML)
    }

    private fun writeStaticEntry(path: String, xml: String) {
        zos.putNextEntry(ZipEntry(path))
        writer.write(xml)
        writer.flush()
        zos.closeEntry()
    }

    /**
     * يفتح الورقة التالية بالترتيب ويكتب ترويستها (الصف 1) ويُرجع [SheetRowWriter] لكتابة الصفوف بالتدفق.
     */
    fun beginSheet(sheetIndex: Int): SheetRowWriter {
        ensureWorkbookHeaderWritten()
        if (sheetOpen) {
            throw IllegalStateException("الورقة السابقة ما زالت مفتوحة — أغلقها قبل فتح ورقة جديدة")
        }
        require(sheetIndex in sheetSpecs.indices) { "فهرس ورقة غير صالح: $sheetIndex" }
        currentSheetIndex = sheetIndex
        val spec = sheetSpecs[sheetIndex]
        val sheetNum = sheetIndex + 1

        zos.putNextEntry(ZipEntry("xl/worksheets/sheet$sheetNum.xml"))
        sheetOpen = true

        writer.write("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n")
        writer.write("<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\">\n")
        writer.write("  <sheetViews>\n")
        val rtlAttr = if (spec.rightToLeft) " rightToLeft=\"1\"" else ""
        val selectedAttr = if (sheetIndex == 0) " tabSelected=\"1\"" else ""
        writer.write("    <sheetView$selectedAttr workbookViewId=\"0\"$rtlAttr>\n")
        if (spec.freezeHeaderRow && spec.headers.isNotEmpty()) {
            writer.write("      <pane ySplit=\"1\" topLeftCell=\"A2\" activePane=\"bottomLeft\" state=\"frozen\"/>\n")
        }
        writer.write("    </sheetView>\n")
        writer.write("  </sheetViews>\n")
        writer.write("  <sheetFormatPr defaultRowHeight=\"22\" baseColWidth=\"15\"/>\n")

        if (spec.colWidths.isNotEmpty()) {
            writer.write("  <cols>\n")
            for (i in spec.colWidths.indices) {
                val col1 = i + 1
                val w = spec.colWidths[i]
                val styleAttr = if (i in spec.textColumnIndices) " style=\"5\"" else ""
                writer.write("    <col min=\"$col1\" max=\"$col1\" width=\"$w\" customWidth=\"1\"$styleAttr/>\n")
            }
            writer.write("  </cols>\n")
        }

        writer.write("  <sheetData>\n")

        val rowWriter = SheetRowWriter(spec)
        if (spec.headers.isNotEmpty()) {
            rowWriter.writeHeaderRow(spec.headers)
        }
        return rowWriter
    }

    inner class SheetRowWriter internal constructor(
        private val spec: StreamingSheetSpec
    ) : Closeable {
        private var currentRowNumber = 0
        private var dataRowCount = 0
        private var closedSheet = false

        internal fun writeHeaderRow(headers: List<String>) {
            currentRowNumber = 1
            writer.write("<row r=\"1\" ht=\"28\" customHeight=\"1\">")
            for (colIdx in headers.indices) {
                val colRef = columnLetter(colIdx)
                writer.write("<c r=\"")
                writer.write(colRef)
                if (useSharedStrings) {
                    val idx = internSharedString(headers[colIdx])
                    writer.write("1\" s=\"1\" t=\"s\"><v>")
                    writer.write(idx.toString())
                    writer.write("</v></c>")
                } else {
                    writer.write("1\" s=\"1\" t=\"inlineStr\"><is><t xml:space=\"preserve\">")
                    writeEscapedXml(writer, headers[colIdx])
                    writer.write("</t></is></c>")
                }
            }
            writer.write("</row>\n")
        }

        fun writeRow(cells: List<Any?>, useZebra: Boolean = true, wrapNotesStyle: Boolean = false) {
            if (closedSheet) throw IllegalStateException("الورقة مغلقة بالفعل")
            currentRowNumber++
            val isZebra = useZebra && (dataRowCount % 2 == 1)
            dataRowCount++

            writer.write("<row r=\"")
            writer.write(currentRowNumber.toString())
            writer.write("\">")

            for (colIdx in cells.indices) {
                val cellVal = cells[colIdx] ?: continue
                val forceText = colIdx in spec.textColumnIndices
                val isCurrencyCol = colIdx in spec.currencyColumnIndices
                val isDateCol = colIdx in spec.dateColumnIndices

                if (!forceText && cellVal is ExcelDateValue) {
                    val serial = cellVal.toExcelSerialDate()
                    if (!serial.isNaN() && !serial.isInfinite()) {
                        val styleIdx = if (isZebra) 11 else 10
                        writer.write("<c r=\"")
                        writer.write(columnLetter(colIdx))
                        writer.write(currentRowNumber.toString())
                        writer.write("\" s=\"")
                        writer.write(styleIdx.toString())
                        writer.write("\"><v>")
                        writer.write(String.format(Locale.US, "%.8f", serial))
                        writer.write("</v></c>")
                    }
                } else if (!forceText && cellVal is Number) {
                    val d = cellVal.toDouble()
                    if (!d.isNaN() && !d.isInfinite()) {
                        val styleIdx = when {
                            isDateCol -> if (isZebra) 11 else 10
                            isCurrencyCol -> if (isZebra) 9 else 8
                            else -> if (isZebra) 4 else 3
                        }
                        writer.write("<c r=\"")
                        writer.write(columnLetter(colIdx))
                        writer.write(currentRowNumber.toString())
                        writer.write("\" s=\"")
                        writer.write(styleIdx.toString())
                        writer.write("\"><v>")
                        writer.write(formatNumericCell(cellVal))
                        writer.write("</v></c>")
                    }
                } else {
                    val text = cellVal.toString()
                    if (text.isEmpty() && !forceText) continue
                    val styleIdx = when {
                        wrapNotesStyle -> 7
                        forceText && isZebra -> 6
                        forceText -> 5
                        isZebra -> 2
                        else -> 0
                    }
                    writer.write("<c r=\"")
                    writer.write(columnLetter(colIdx))
                    writer.write(currentRowNumber.toString())
                    writer.write("\" s=\"")
                    writer.write(styleIdx.toString())
                    if (useSharedStrings) {
                        val idx = internSharedString(text)
                        writer.write("\" t=\"s\"><v>")
                        writer.write(idx.toString())
                        writer.write("</v></c>")
                    } else {
                        writer.write("\" t=\"inlineStr\"><is><t xml:space=\"preserve\">")
                        writeEscapedXml(writer, text)
                        writer.write("</t></is></c>")
                    }
                }
            }

            writer.write("</row>\n")
        }

        /**
         * يكتب صف إجماليات بارز (Bold + خلفية مميزة + حد علوي مزدوج/عريض) بذاكرة O(1).
         */
        fun writeTotalRow(cells: List<Any?>) {
            if (closedSheet) throw IllegalStateException("الورقة مغلقة بالفعل")
            currentRowNumber++
            dataRowCount++

            writer.write("<row r=\"")
            writer.write(currentRowNumber.toString())
            writer.write("\" ht=\"26\" customHeight=\"1\">")

            for (colIdx in cells.indices) {
                val cellVal = cells[colIdx]
                val isCurrencyCol = colIdx in spec.currencyColumnIndices
                val colRef = columnLetter(colIdx)

                if (cellVal == null) {
                    writer.write("<c r=\"")
                    writer.write(colRef)
                    writer.write(currentRowNumber.toString())
                    writer.write("\" s=\"12\"/>")
                } else if (cellVal is Number) {
                    val d = cellVal.toDouble()
                    if (!d.isNaN() && !d.isInfinite()) {
                        val styleIdx = if (isCurrencyCol) 14 else 13
                        writer.write("<c r=\"")
                        writer.write(colRef)
                        writer.write(currentRowNumber.toString())
                        writer.write("\" s=\"")
                        writer.write(styleIdx.toString())
                        writer.write("\"><v>")
                        writer.write(formatNumericCell(cellVal))
                        writer.write("</v></c>")
                    }
                } else {
                    val text = cellVal.toString()
                    writer.write("<c r=\"")
                    writer.write(colRef)
                    writer.write(currentRowNumber.toString())
                    writer.write("\" s=\"12\"")
                    if (useSharedStrings) {
                        val idx = internSharedString(text)
                        writer.write(" t=\"s\"><v>")
                        writer.write(idx.toString())
                        writer.write("</v></c>")
                    } else {
                        writer.write(" t=\"inlineStr\"><is><t xml:space=\"preserve\">")
                        writeEscapedXml(writer, text)
                        writer.write("</t></is></c>")
                    }
                }
            }

            writer.write("</row>\n")
        }

        /**
         * يكتب صف عنوان قسم مميز داخل أوراق الملخص.
         */
        fun writeSectionRow(title: String, spanCols: Int = spec.headers.size.coerceAtLeast(2)) {
            if (closedSheet) throw IllegalStateException("الورقة مغلقة بالفعل")
            currentRowNumber++
            dataRowCount++

            writer.write("<row r=\"")
            writer.write(currentRowNumber.toString())
            writer.write("\" ht=\"24\" customHeight=\"1\">")
            for (colIdx in 0 until spanCols) {
                val colRef = columnLetter(colIdx)
                if (colIdx == 0) {
                    writer.write("<c r=\"")
                    writer.write(colRef)
                    writer.write(currentRowNumber.toString())
                    writer.write("\" s=\"15\"")
                    if (useSharedStrings) {
                        val idx = internSharedString(title)
                        writer.write(" t=\"s\"><v>")
                        writer.write(idx.toString())
                        writer.write("</v></c>")
                    } else {
                        writer.write(" t=\"inlineStr\"><is><t xml:space=\"preserve\">")
                        writeEscapedXml(writer, title)
                        writer.write("</t></is></c>")
                    }
                } else {
                    writer.write("<c r=\"")
                    writer.write(colRef)
                    writer.write(currentRowNumber.toString())
                    writer.write("\" s=\"15\"/>")
                }
            }
            writer.write("</row>\n")
        }

        fun rowsWritten(): Int = dataRowCount

        override fun close() {
            if (closedSheet) return
            closedSheet = true
            writer.write("  </sheetData>\n</worksheet>")
            writer.flush()
            zos.closeEntry()
            sheetOpen = false
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching {
            if (sheetOpen) {
                writer.write("  </sheetData>\n</worksheet>")
                writer.flush()
                zos.closeEntry()
                sheetOpen = false
            }
            if (useSharedStrings) {
                ensureWorkbookHeaderWritten()
                zos.putNextEntry(ZipEntry("xl/sharedStrings.xml"))
                val list = sharedStringList.orEmpty()
                writer.write("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n")
                writer.write("<sst xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" count=\"$sharedStringTotalCount\" uniqueCount=\"${list.size}\">\n")
                for (s in list) {
                    writer.write("  <si><t xml:space=\"preserve\">")
                    writeEscapedXml(writer, s)
                    writer.write("</t></si>\n")
                }
                writer.write("</sst>")
                writer.flush()
                zos.closeEntry()
            }
            writer.flush()
            zos.close()
        }
    }

    private fun buildContentTypesXml(): String {
        val sb = StringBuilder(512)
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n")
        sb.append("<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">\n")
        sb.append("  <Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>\n")
        sb.append("  <Default Extension=\"xml\" ContentType=\"application/xml\"/>\n")
        sb.append("  <Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>\n")
        sb.append("  <Override PartName=\"/xl/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml\"/>\n")
        if (useSharedStrings) {
            sb.append("  <Override PartName=\"/xl/sharedStrings.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sharedStrings+xml\"/>\n")
        }
        for (i in sheetSpecs.indices) {
            val n = i + 1
            sb.append("  <Override PartName=\"/xl/worksheets/sheet$n.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>\n")
        }
        sb.append("</Types>")
        return sb.toString()
    }

    private fun buildWorkbookRelsXml(): String {
        val sb = StringBuilder(512)
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n")
        sb.append("<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">\n")
        var relId = 1
        for (i in sheetSpecs.indices) {
            val n = i + 1
            sb.append("  <Relationship Id=\"rId$relId\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet$n.xml\"/>\n")
            relId++
        }
        sb.append("  <Relationship Id=\"rId$relId\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/>\n")
        if (useSharedStrings) {
            relId++
            sb.append("  <Relationship Id=\"rId$relId\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/sharedStrings\" Target=\"sharedStrings.xml\"/>\n")
        }
        sb.append("</Relationships>")
        return sb.toString()
    }

    private fun buildWorkbookXml(): String {
        val sb = StringBuilder(512)
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n")
        sb.append("<workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\">\n")
        sb.append("  <sheets>\n")
        val usedNames = HashSet<String>()
        for (i in sheetSpecs.indices) {
            val n = i + 1
            val rawName = sanitizeSheetName(sheetSpecs[i].name.ifBlank { "ورقة $n" })
            val uniqueName = if (usedNames.add(rawName)) rawName else sanitizeSheetName("${rawName.take(26)}_$n")
            sb.append("    <sheet name=\"")
            sb.append(escapeXml(uniqueName))
            sb.append("\" sheetId=\"$n\" r:id=\"rId$n\"/>\n")
        }
        sb.append("  </sheets>\n</workbook>")
        return sb.toString()
    }

    companion object {
        // Cache A..ZZ column names for hot path speed (no per-cell StringBuilder allocation)
        private val COL_CACHE: Array<String> = Array(256) { computeColumnLetter(it) }

        fun columnLetter(colIndex: Int): String {
            return if (colIndex in COL_CACHE.indices) COL_CACHE[colIndex] else computeColumnLetter(colIndex)
        }

        private fun computeColumnLetter(colIndex: Int): String {
            var c = colIndex
            val sb = StringBuilder(3)
            while (c >= 0) {
                sb.insert(0, ('A'.code + (c % 26)).toChar())
                c = (c / 26) - 1
            }
            return sb.toString()
        }

        fun sanitizeSheetName(name: String): String {
            val cleaned = name.replace(Regex("[\\\\/*?:\\[\\]]"), " ").trim()
            return cleaned.ifBlank { "ورقة" }.take(31)
        }

        private fun formatNumericCell(num: Number): String {
            return when (num) {
                is Int, is Long, is Short, is Byte -> num.toString()
                else -> {
                    val d = num.toDouble()
                    if (d == kotlin.math.floor(d) && kotlin.math.abs(d) < 1e12) {
                        String.format(Locale.US, "%.2f", d)
                    } else {
                        String.format(Locale.US, "%.4f", d).trimEnd('0').let {
                            if (it.endsWith(".")) "${it}0" else it
                        }
                    }
                }
            }
        }

        fun escapeXml(text: String): String {
            val sb = StringBuilder(text.length + 8)
            for (ch in text) {
                when (ch) {
                    '&' -> sb.append("&amp;")
                    '<' -> sb.append("&lt;")
                    '>' -> sb.append("&gt;")
                    '"' -> sb.append("&quot;")
                    '\'' -> sb.append("&apos;")
                    else -> if (isValidXml10Char(ch)) sb.append(ch)
                }
            }
            return sb.toString()
        }

        private fun writeEscapedXml(writer: BufferedWriter, text: String) {
            for (i in 0 until text.length) {
                val ch = text[i]
                when (ch) {
                    '&' -> writer.write("&amp;")
                    '<' -> writer.write("&lt;")
                    '>' -> writer.write("&gt;")
                    '"' -> writer.write("&quot;")
                    '\'' -> writer.write("&apos;")
                    else -> if (isValidXml10Char(ch)) writer.write(ch.code)
                }
            }
        }

        private fun isValidXml10Char(ch: Char): Boolean {
            val c = ch.code
            return c == 0x9 || c == 0xA || c == 0xD || (c in 0x20..0xD7FF) || (c in 0xE000..0xFFFD)
        }

        fun open(
            file: File,
            sheetSpecs: List<StreamingSheetSpec>,
            useSharedStrings: Boolean = false
        ): StreamingXlsxWorkbook {
            file.parentFile?.mkdirs()
            return StreamingXlsxWorkbook(FileOutputStream(file), sheetSpecs, useSharedStrings = useSharedStrings)
        }

        private val ROOT_RELS_XML = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
            </Relationships>
        """.trimIndent()

        private val STYLES_XML = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
              <numFmts count="2">
                <numFmt numFmtId="164" formatCode="#,##0.00"/>
                <numFmt numFmtId="165" formatCode="yyyy-mm-dd hh:mm"/>
              </numFmts>
              <fonts count="3">
                <font>
                  <sz val="11"/>
                  <color theme="1"/>
                  <name val="Calibri"/>
                  <family val="2"/>
                </font>
                <font>
                  <b/>
                  <sz val="11"/>
                  <color rgb="FFFFFFFF"/>
                  <name val="Calibri"/>
                  <family val="2"/>
                </font>
                <font>
                  <b/>
                  <sz val="11"/>
                  <color rgb="FF0F172A"/>
                  <name val="Calibri"/>
                  <family val="2"/>
                </font>
              </fonts>
              <fills count="6">
                <fill><patternFill patternType="none"/></fill>
                <fill><patternFill patternType="gray125"/></fill>
                <fill><patternFill patternType="solid"><fgColor rgb="FF1E3A8A"/></patternFill></fill>
                <fill><patternFill patternType="solid"><fgColor rgb="FFF1F5F9"/></patternFill></fill>
                <fill><patternFill patternType="solid"><fgColor rgb="FFE2E8F0"/></patternFill></fill>
                <fill><patternFill patternType="solid"><fgColor rgb="FFDBEAFE"/></patternFill></fill>
              </fills>
              <borders count="3">
                <border><left/><right/><top/><bottom/><diagonal/></border>
                <border>
                  <left style="thin"><color rgb="FFCBD5E1"/></left>
                  <right style="thin"><color rgb="FFCBD5E1"/></right>
                  <top style="thin"><color rgb="FFCBD5E1"/></top>
                  <bottom style="thin"><color rgb="FFCBD5E1"/></bottom>
                  <diagonal/>
                </border>
                <border>
                  <left style="thin"><color rgb="FF94A3B8"/></left>
                  <right style="thin"><color rgb="FF94A3B8"/></right>
                  <top style="medium"><color rgb="FF1E3A8A"/></top>
                  <bottom style="double"><color rgb="FF1E3A8A"/></bottom>
                  <diagonal/>
                </border>
              </borders>
              <cellStyleXfs count="1">
                <xf numFmtId="0" fontId="0" fillId="0" borderId="0"/>
              </cellStyleXfs>
              <cellXfs count="16">
                <!-- 0: Standard Text -->
                <xf numFmtId="0" fontId="0" fillId="0" borderId="1" xfId="0" applyFont="1" applyBorder="1" applyAlignment="1">
                  <alignment horizontal="center" vertical="center"/>
                </xf>
                <!-- 1: Header -->
                <xf numFmtId="0" fontId="1" fillId="2" borderId="1" xfId="0" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1">
                  <alignment horizontal="center" vertical="center" wrapText="1"/>
                </xf>
                <!-- 2: Zebra Text -->
                <xf numFmtId="0" fontId="0" fillId="3" borderId="1" xfId="0" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1">
                  <alignment horizontal="center" vertical="center"/>
                </xf>
                <!-- 3: Number 0.00 -->
                <xf numFmtId="2" fontId="0" fillId="0" borderId="1" xfId="0" applyFont="1" applyNumberFormat="1" applyBorder="1" applyAlignment="1">
                  <alignment horizontal="right" vertical="center"/>
                </xf>
                <!-- 4: Zebra Number 0.00 -->
                <xf numFmtId="2" fontId="0" fillId="3" borderId="1" xfId="0" applyFont="1" applyNumberFormat="1" applyFill="1" applyBorder="1" applyAlignment="1">
                  <alignment horizontal="right" vertical="center"/>
                </xf>
                <!-- 5: Explicit Text (@) for Barcodes / SKU -->
                <xf numFmtId="49" fontId="0" fillId="0" borderId="1" xfId="0" applyFont="1" applyNumberFormat="1" applyBorder="1" applyAlignment="1">
                  <alignment horizontal="center" vertical="center"/>
                </xf>
                <!-- 6: Zebra Explicit Text (@) for Barcodes / SKU -->
                <xf numFmtId="49" fontId="0" fillId="3" borderId="1" xfId="0" applyFont="1" applyNumberFormat="1" applyFill="1" applyBorder="1" applyAlignment="1">
                  <alignment horizontal="center" vertical="center"/>
                </xf>
                <!-- 7: Wrapped Right-Aligned Instructions Text -->
                <xf numFmtId="0" fontId="0" fillId="0" borderId="1" xfId="0" applyFont="1" applyBorder="1" applyAlignment="1">
                  <alignment horizontal="right" vertical="center" wrapText="1"/>
                </xf>
                <!-- 8: Currency #,##0.00 -->
                <xf numFmtId="164" fontId="0" fillId="0" borderId="1" xfId="0" applyFont="1" applyNumberFormat="1" applyBorder="1" applyAlignment="1">
                  <alignment horizontal="right" vertical="center"/>
                </xf>
                <!-- 9: Zebra Currency #,##0.00 -->
                <xf numFmtId="164" fontId="0" fillId="3" borderId="1" xfId="0" applyFont="1" applyNumberFormat="1" applyFill="1" applyBorder="1" applyAlignment="1">
                  <alignment horizontal="right" vertical="center"/>
                </xf>
                <!-- 10: Date/Time yyyy-mm-dd hh:mm -->
                <xf numFmtId="165" fontId="0" fillId="0" borderId="1" xfId="0" applyFont="1" applyNumberFormat="1" applyBorder="1" applyAlignment="1">
                  <alignment horizontal="center" vertical="center"/>
                </xf>
                <!-- 11: Zebra Date/Time yyyy-mm-dd hh:mm -->
                <xf numFmtId="165" fontId="0" fillId="3" borderId="1" xfId="0" applyFont="1" applyNumberFormat="1" applyFill="1" applyBorder="1" applyAlignment="1">
                  <alignment horizontal="center" vertical="center"/>
                </xf>
                <!-- 12: Total Row Text -->
                <xf numFmtId="0" fontId="2" fillId="4" borderId="2" xfId="0" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1">
                  <alignment horizontal="center" vertical="center"/>
                </xf>
                <!-- 13: Total Row Number -->
                <xf numFmtId="2" fontId="2" fillId="4" borderId="2" xfId="0" applyFont="1" applyNumberFormat="1" applyFill="1" applyBorder="1" applyAlignment="1">
                  <alignment horizontal="right" vertical="center"/>
                </xf>
                <!-- 14: Total Row Currency #,##0.00 -->
                <xf numFmtId="164" fontId="2" fillId="4" borderId="2" xfId="0" applyFont="1" applyNumberFormat="1" applyFill="1" applyBorder="1" applyAlignment="1">
                  <alignment horizontal="right" vertical="center"/>
                </xf>
                <!-- 15: Section Banner -->
                <xf numFmtId="0" fontId="2" fillId="5" borderId="1" xfId="0" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1">
                  <alignment horizontal="right" vertical="center"/>
                </xf>
              </cellXfs>
            </styleSheet>
        """.trimIndent()
    }
}
