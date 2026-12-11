package com.example.util.barcode

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

enum class BarcodePrintMode(val labelAr: String) {
    SHEET_GRID("ورق ملصقات (شبكة A4 / A5)"),
    THERMAL_ROLL("رول حراري (ملصق لكل صفحة)")
}

enum class PageSizePreset(val labelAr: String, val widthMm: Float, val heightMm: Float) {
    A4("A4 (210×297 مم)", 210f, 297f),
    A5("A5 (148×210 مم)", 148f, 210f),
    LETTER("Letter (215.9×279.4 مم)", 215.9f, 279.4f),
    CUSTOM("مقاس مخصص (مم)", 210f, 297f)
}

enum class LabelPriceMode(val labelAr: String) {
    SELL_PRICE("سعر البيع"),
    WHOLESALE_PRICE("سعر الجملة"),
    NONE("بدون سعر")
}

enum class LabelTextAlign(val labelAr: String) {
    CENTER("وسط"),
    RIGHT("يمين"),
    LEFT("يسار")
}

data class SheetGridPreset(
    val id: String,
    val labelAr: String,
    val pagePreset: PageSizePreset,
    val columns: Int,
    val rows: Int,
    val marginTopMm: Float,
    val marginBottomMm: Float,
    val marginLeftMm: Float,
    val marginRightMm: Float,
    val horizontalGapMm: Float,
    val verticalGapMm: Float
)

data class ThermalRollPreset(
    val id: String,
    val labelAr: String,
    val widthMm: Float,
    val heightMm: Float
)

data class BarcodePrintConfig(
    val mode: BarcodePrintMode = BarcodePrintMode.SHEET_GRID,
    val pagePreset: PageSizePreset = PageSizePreset.A4,
    val pageWidthMm: Float = 210f,
    val pageHeightMm: Float = 297f,
    val landscape: Boolean = false,
    // إعدادات الشبكة (عند SHEET_GRID)
    val columns: Int = 3,
    val rows: Int = 8,
    val marginTopMm: Float = 10f,
    val marginBottomMm: Float = 10f,
    val marginLeftMm: Float = 6f,
    val marginRightMm: Float = 6f,
    val horizontalGapMm: Float = 2.5f,
    val verticalGapMm: Float = 2.0f,
    // إعدادات معايرة الإزاحة X/Y بالمليمتر
    val offsetXMm: Float = 0f,
    val offsetYMm: Float = 0f,
    // إعدادات الباركود
    val symbology: BarcodeSymbology = BarcodeSymbology.CODE_128,
    val barcodeHeightFraction: Float = 0.44f, // نسبة ارتفاع الباركود داخل الملصق (0.25..0.65)
    val quietZoneModules: Int = 4,
    val showBarcodeDigits: Boolean = true,
    val autoFallbackToCode128: Boolean = true,
    // محتوى الملصق
    val showProductName: Boolean = true,
    val priceMode: LabelPriceMode = LabelPriceMode.SELL_PRICE,
    val showSku: Boolean = false,
    val showStoreName: Boolean = true,
    val showDate: Boolean = false,
    val fontSizePt: Float = 8.5f,
    val textAlign: LabelTextAlign = LabelTextAlign.CENTER,
    val maxNameLines: Int = 2,
    val showBorder: Boolean = true,
    val dpi: Int = 203,
    val pureBlackAndWhite: Boolean = true
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("mode", mode.name)
        put("pagePreset", pagePreset.name)
        put("pageWidthMm", pageWidthMm.toDouble())
        put("pageHeightMm", pageHeightMm.toDouble())
        put("landscape", landscape)
        put("columns", columns)
        put("rows", rows)
        put("marginTopMm", marginTopMm.toDouble())
        put("marginBottomMm", marginBottomMm.toDouble())
        put("marginLeftMm", marginLeftMm.toDouble())
        put("marginRightMm", marginRightMm.toDouble())
        put("horizontalGapMm", horizontalGapMm.toDouble())
        put("verticalGapMm", verticalGapMm.toDouble())
        put("offsetXMm", offsetXMm.toDouble())
        put("offsetYMm", offsetYMm.toDouble())
        put("symbology", symbology.name)
        put("barcodeHeightFraction", barcodeHeightFraction.toDouble())
        put("quietZoneModules", quietZoneModules)
        put("showBarcodeDigits", showBarcodeDigits)
        put("autoFallbackToCode128", autoFallbackToCode128)
        put("showProductName", showProductName)
        put("priceMode", priceMode.name)
        put("showSku", showSku)
        put("showStoreName", showStoreName)
        put("showDate", showDate)
        put("fontSizePt", fontSizePt.toDouble())
        put("textAlign", textAlign.name)
        put("maxNameLines", maxNameLines)
        put("showBorder", showBorder)
        put("dpi", dpi)
        put("pureBlackAndWhite", pureBlackAndWhite)
    }

    companion object {
        val SHEET_PRESETS: List<SheetGridPreset> = listOf(
            SheetGridPreset("a4_3x8", "A4 — 3×8 (24 ملصق)", PageSizePreset.A4, 3, 8, 12f, 12f, 7f, 7f, 2.5f, 0f),
            SheetGridPreset("a4_4x10", "A4 — 4×10 (40 ملصق)", PageSizePreset.A4, 4, 10, 10f, 10f, 5f, 5f, 2f, 1.5f),
            SheetGridPreset("a4_5x13", "A4 — 5×13 (65 ملصق)", PageSizePreset.A4, 5, 13, 10.5f, 10.5f, 5f, 5f, 2f, 0f)
        )

        val THERMAL_ROLL_PRESETS: List<ThermalRollPreset> = listOf(
            ThermalRollPreset("roll_50x30", "50×30 مم (الأشهر)", 50f, 30f),
            ThermalRollPreset("roll_40x25", "40×25 مم", 40f, 25f),
            ThermalRollPreset("roll_38x25", "38×25 مم", 38f, 25f),
            ThermalRollPreset("roll_58x40", "58×40 مم", 58f, 40f),
            ThermalRollPreset("roll_100x150", "100×150 مم (شحن)", 100f, 150f)
        )

        fun forSheetPreset(preset: SheetGridPreset, base: BarcodePrintConfig = BarcodePrintConfig()): BarcodePrintConfig {
            return base.copy(
                mode = BarcodePrintMode.SHEET_GRID,
                pagePreset = preset.pagePreset,
                pageWidthMm = preset.pagePreset.widthMm,
                pageHeightMm = preset.pagePreset.heightMm,
                landscape = false,
                columns = preset.columns,
                rows = preset.rows,
                marginTopMm = preset.marginTopMm,
                marginBottomMm = preset.marginBottomMm,
                marginLeftMm = preset.marginLeftMm,
                marginRightMm = preset.marginRightMm,
                horizontalGapMm = preset.horizontalGapMm,
                verticalGapMm = preset.verticalGapMm,
                dpi = 300
            )
        }

        fun forThermalPreset(preset: ThermalRollPreset, base: BarcodePrintConfig = BarcodePrintConfig()): BarcodePrintConfig {
            return base.copy(
                mode = BarcodePrintMode.THERMAL_ROLL,
                pagePreset = PageSizePreset.CUSTOM,
                pageWidthMm = preset.widthMm,
                pageHeightMm = preset.heightMm,
                landscape = false,
                columns = 1,
                rows = 1,
                marginTopMm = 1.5f,
                marginBottomMm = 1.5f,
                marginLeftMm = 1.5f,
                marginRightMm = 1.5f,
                horizontalGapMm = 0f,
                verticalGapMm = 0f,
                dpi = 203
            )
        }

        fun fromJson(obj: JSONObject): BarcodePrintConfig {
            return BarcodePrintConfig(
                mode = runCatching { BarcodePrintMode.valueOf(obj.optString("mode")) }.getOrDefault(BarcodePrintMode.SHEET_GRID),
                pagePreset = runCatching { PageSizePreset.valueOf(obj.optString("pagePreset")) }.getOrDefault(PageSizePreset.A4),
                pageWidthMm = obj.optDouble("pageWidthMm", 210.0).toFloat(),
                pageHeightMm = obj.optDouble("pageHeightMm", 297.0).toFloat(),
                landscape = obj.optBoolean("landscape", false),
                columns = obj.optInt("columns", 3).coerceIn(1, 20),
                rows = obj.optInt("rows", 8).coerceIn(1, 40),
                marginTopMm = obj.optDouble("marginTopMm", 10.0).toFloat(),
                marginBottomMm = obj.optDouble("marginBottomMm", 10.0).toFloat(),
                marginLeftMm = obj.optDouble("marginLeftMm", 6.0).toFloat(),
                marginRightMm = obj.optDouble("marginRightMm", 6.0).toFloat(),
                horizontalGapMm = obj.optDouble("horizontalGapMm", 2.5).toFloat(),
                verticalGapMm = obj.optDouble("verticalGapMm", 2.0).toFloat(),
                offsetXMm = obj.optDouble("offsetXMm", 0.0).toFloat(),
                offsetYMm = obj.optDouble("offsetYMm", 0.0).toFloat(),
                symbology = runCatching { BarcodeSymbology.valueOf(obj.optString("symbology")) }.getOrDefault(BarcodeSymbology.CODE_128),
                barcodeHeightFraction = obj.optDouble("barcodeHeightFraction", 0.44).toFloat().coerceIn(0.20f, 0.70f),
                quietZoneModules = obj.optInt("quietZoneModules", 4).coerceIn(0, 16),
                showBarcodeDigits = obj.optBoolean("showBarcodeDigits", true),
                autoFallbackToCode128 = obj.optBoolean("autoFallbackToCode128", true),
                showProductName = obj.optBoolean("showProductName", true),
                priceMode = runCatching { LabelPriceMode.valueOf(obj.optString("priceMode")) }.getOrDefault(LabelPriceMode.SELL_PRICE),
                showSku = obj.optBoolean("showSku", false),
                showStoreName = obj.optBoolean("showStoreName", true),
                showDate = obj.optBoolean("showDate", false),
                fontSizePt = obj.optDouble("fontSizePt", 8.5).toFloat().coerceIn(5f, 20f),
                textAlign = runCatching { LabelTextAlign.valueOf(obj.optString("textAlign")) }.getOrDefault(LabelTextAlign.CENTER),
                maxNameLines = obj.optInt("maxNameLines", 2).coerceIn(1, 3),
                showBorder = obj.optBoolean("showBorder", true),
                dpi = obj.optInt("dpi", 203).coerceIn(150, 600),
                pureBlackAndWhite = obj.optBoolean("pureBlackAndWhite", true)
            )
        }
    }
}

data class LabelRectPt(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
}

data class ComputedPageLayout(
    val pageWidthMm: Float,
    val pageHeightMm: Float,
    val pageWidthPt: Float,
    val pageHeightPt: Float,
    val columns: Int,
    val rows: Int,
    val labelsPerPage: Int,
    val labelWidthMm: Float,
    val labelHeightMm: Float,
    val labelWidthPt: Float,
    val labelHeightPt: Float,
    val marginLeftPt: Float,
    val marginTopPt: Float,
    val horizontalGapPt: Float,
    val verticalGapPt: Float,
    val offsetXPt: Float,
    val offsetYPt: Float
) {
    fun cellRectPt(indexOnPage: Int): LabelRectPt {
        val col = indexOnPage % columns
        val row = indexOnPage / columns
        val left = marginLeftPt + offsetXPt + col * (labelWidthPt + horizontalGapPt)
        val top = marginTopPt + offsetYPt + row * (labelHeightPt + verticalGapPt)
        return LabelRectPt(left, top, left + labelWidthPt, top + labelHeightPt)
    }
}

/**
 * حسابات التحويل الدقيقة من المليمتر إلى نقاط الطباعة (PDF Points = 72 pt/inch) وتوزيع الشبكة والصفحات.
 */
object BarcodeLayoutMath {

    const val POINTS_PER_INCH = 72f
    const val MM_PER_INCH = 25.4f

    fun mmToPt(mm: Float): Float = mm * POINTS_PER_INCH / MM_PER_INCH

    fun ptToMm(pt: Float): Float = pt * MM_PER_INCH / POINTS_PER_INCH

    fun mmToPx(mm: Float, dpi: Int): Int =
        ((mm * dpi.coerceIn(72, 1200)) / MM_PER_INCH).roundToInt().coerceAtLeast(1)

    fun computePageLayout(config: BarcodePrintConfig): ComputedPageLayout {
        val baseW = when (config.pagePreset) {
            PageSizePreset.CUSTOM -> config.pageWidthMm.coerceIn(15f, 500f)
            else -> config.pagePreset.widthMm
        }
        val baseH = when (config.pagePreset) {
            PageSizePreset.CUSTOM -> config.pageHeightMm.coerceIn(10f, 500f)
            else -> config.pagePreset.heightMm
        }

        val effPageWMm = if (config.landscape) baseH else baseW
        val effPageHMm = if (config.landscape) baseW else baseH

        val cols = if (config.mode == BarcodePrintMode.THERMAL_ROLL) 1 else config.columns.coerceIn(1, 20)
        val rows = if (config.mode == BarcodePrintMode.THERMAL_ROLL) 1 else config.rows.coerceIn(1, 40)

        val mLeft = config.marginLeftMm.coerceAtLeast(0f)
        val mRight = config.marginRightMm.coerceAtLeast(0f)
        val mTop = config.marginTopMm.coerceAtLeast(0f)
        val mBottom = config.marginBottomMm.coerceAtLeast(0f)
        val hGap = if (cols > 1) config.horizontalGapMm.coerceAtLeast(0f) else 0f
        val vGap = if (rows > 1) config.verticalGapMm.coerceAtLeast(0f) else 0f

        val usableW = max(5f, effPageWMm - mLeft - mRight - hGap * (cols - 1))
        val usableH = max(5f, effPageHMm - mTop - mBottom - vGap * (rows - 1))

        val labelWMm = usableW / cols
        val labelHMm = usableH / rows

        return ComputedPageLayout(
            pageWidthMm = effPageWMm,
            pageHeightMm = effPageHMm,
            pageWidthPt = mmToPt(effPageWMm),
            pageHeightPt = mmToPt(effPageHMm),
            columns = cols,
            rows = rows,
            labelsPerPage = cols * rows,
            labelWidthMm = labelWMm,
            labelHeightMm = labelHMm,
            labelWidthPt = mmToPt(labelWMm),
            labelHeightPt = mmToPt(labelHMm),
            marginLeftPt = mmToPt(mLeft),
            marginTopPt = mmToPt(mTop),
            horizontalGapPt = mmToPt(hGap),
            verticalGapPt = mmToPt(vGap),
            offsetXPt = mmToPt(config.offsetXMm),
            offsetYPt = mmToPt(config.offsetYMm)
        )
    }

    fun computeTotalPages(totalLabels: Int, labelsPerPage: Int): Int {
        if (totalLabels <= 0) return 0
        val perPage = labelsPerPage.coerceAtLeast(1)
        return ceil(totalLabels.toDouble() / perPage.toDouble()).toInt()
    }
}

data class SavedBarcodeTemplate(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val config: BarcodePrintConfig,
    val updatedAt: Long = System.currentTimeMillis()
)

/**
 * مخزن محلي للقوالب المسمّاة لطباعة الباركود (في SharedPreferences).
 */
class BarcodeTemplateStore(private val prefs: SharedPreferences) {

    constructor(context: Context) : this(
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    )

    fun listTemplates(): List<SavedBarcodeTemplate> {
        val raw = prefs.getString(KEY_TEMPLATES, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val cfgObj = o.optJSONObject("config") ?: return@mapNotNull null
                SavedBarcodeTemplate(
                    id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
                    name = o.optString("name").ifBlank { "قالب محفوظ" },
                    config = BarcodePrintConfig.fromJson(cfgObj),
                    updatedAt = o.optLong("updatedAt", System.currentTimeMillis())
                )
            }.sortedByDescending { it.updatedAt }
        }.getOrDefault(emptyList())
    }

    fun saveTemplate(name: String, config: BarcodePrintConfig, existingId: String? = null): SavedBarcodeTemplate {
        val cleanName = name.trim().ifBlank { "قالب باركود" }
        val current = listTemplates().toMutableList()
        val id = existingId ?: current.firstOrNull { it.name.equals(cleanName, ignoreCase = true) }?.id ?: UUID.randomUUID().toString()
        val saved = SavedBarcodeTemplate(id = id, name = cleanName, config = config, updatedAt = System.currentTimeMillis())
        current.removeAll { it.id == id }
        current.add(0, saved)
        persist(current)
        return saved
    }

    fun deleteTemplate(id: String) {
        val current = listTemplates().filterNot { it.id == id }
        persist(current)
    }

    private fun persist(list: List<SavedBarcodeTemplate>) {
        val arr = JSONArray()
        for (tpl in list) {
            arr.put(
                JSONObject().apply {
                    put("id", tpl.id)
                    put("name", tpl.name)
                    put("updatedAt", tpl.updatedAt)
                    put("config", tpl.config.toJson())
                }
            )
        }
        prefs.edit().putString(KEY_TEMPLATES, arr.toString()).apply()
    }

    companion object {
        const val PREFS_NAME = "matgari_barcode_templates_prefs"
        private const val KEY_TEMPLATES = "saved_templates_json"
    }
}
