package com.example.util.excel

import com.example.data.model.ItemType
import com.example.data.model.ProductEntity
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * تعريف أعمدة استيراد وتصدير المنتجات وتطبيع النصوص والأرقام والتواريخ العربية والإنجليزية.
 */
object ProductExcelMapper {

    enum class ProductColumn(
        val key: String,
        val headerAr: String,
        val width: Double,
        val isTextFormatted: Boolean = false,
        val aliases: Set<String>,
        val isExportOnly: Boolean = false
    ) {
        ID(
            key = "id",
            headerAr = "معرّف النظام (اختياري)",
            width = 24.0,
            isTextFormatted = true,
            aliases = setOf("id", "معرف", "معرف النظام", "معرف النظام اختياري", "productid", "product_id")
        ),
        NAME(
            key = "name",
            headerAr = "اسم المنتج *",
            width = 28.0,
            aliases = setOf("name", "اسم المنتج", "اسم الصنف", "اسم الصنف المنتج", "المنتج", "الصنف", "productname", "product_name")
        ),
        SKU(
            key = "sku",
            headerAr = "كود الصنف (SKU)",
            width = 18.0,
            isTextFormatted = true,
            aliases = setOf("sku", "كود", "كود الصنف", "كود الصنف sku", "كود المنتج", "رمز الصنف")
        ),
        BARCODE(
            key = "barcode",
            headerAr = "الباركود",
            width = 20.0,
            isTextFormatted = true,
            aliases = setOf("barcode", "الباركود", "باركود", "ean", "ean13", "upc")
        ),
        DESCRIPTION(
            key = "description",
            headerAr = "الوصف",
            width = 26.0,
            aliases = setOf("description", "الوصف", "وصف", "ملاحظات المنتج", "التفاصيل")
        ),
        CATEGORY(
            key = "category",
            headerAr = "التصنيف",
            width = 18.0,
            aliases = setOf("category", "categoryid", "category_id", "التصنيف", "تصنيف", "الفئة", "القسم")
        ),
        BRAND(
            key = "brand",
            headerAr = "العلامة التجارية",
            width = 16.0,
            aliases = setOf("brand", "العلامة التجارية", "الماركة", "البراند", "الشركة")
        ),
        BUY_PRICE(
            key = "buyPrice",
            headerAr = "سعر الشراء",
            width = 15.0,
            aliases = setOf("buyprice", "buy_price", "cost", "costprice", "سعر الشراء", "التكلفة", "سعر التكلفة")
        ),
        SELL_PRICE(
            key = "sellPrice",
            headerAr = "سعر البيع",
            width = 15.0,
            aliases = setOf("sellprice", "sell_price", "price", "سعر البيع", "السعر", "سعر القطاعي")
        ),
        WHOLESALE_PRICE(
            key = "wholesalePrice",
            headerAr = "سعر الجملة",
            width = 15.0,
            aliases = setOf("wholesaleprice", "wholesale_price", "سعر الجملة", "الجملة")
        ),
        SPECIAL_PRICE(
            key = "specialPrice",
            headerAr = "السعر الخاص",
            width = 15.0,
            aliases = setOf("specialprice", "special_price", "السعر الخاص", "سعر خاص")
        ),
        MIN_ALLOWED_PRICE(
            key = "minAllowedPrice",
            headerAr = "أدنى سعر مسموح",
            width = 16.0,
            aliases = setOf("minallowedprice", "min_allowed_price", "ادنى سعر مسموح", "اقل سعر مسموح", "الحد الادنى للسعر")
        ),
        MIN_STOCK(
            key = "minStock",
            headerAr = "حد الطلب (الحد الأدنى)",
            width = 16.0,
            aliases = setOf("minstock", "min_stock", "حد الطلب", "الحد الادنى", "الحد الادنى للمخزون", "حد الطلب الحد الادنى")
        ),
        MAX_STOCK(
            key = "maxStock",
            headerAr = "الحد الأقصى للمخزون",
            width = 16.0,
            aliases = setOf("maxstock", "max_stock", "الحد الاقصى", "الحد الاقصى للمخزون")
        ),
        CURRENT_STOCK(
            key = "currentStock",
            headerAr = "الكمية / الرصيد",
            width = 16.0,
            aliases = setOf("currentstock", "current_stock", "stock", "qty", "quantity", "الكمية", "الرصيد", "الرصيد الحالي", "الكمية الرصيد", "الكمية الحالية", "المخزون")
        ),
        RESERVED_STOCK(
            key = "reservedStock",
            headerAr = "محجوز",
            width = 14.0,
            aliases = setOf("reservedstock", "reserved_stock", "محجوز", "المخزون المحجوز", "الكمية المحجوزة"),
            isExportOnly = true
        ),
        AVAILABLE_STOCK(
            key = "availableStock",
            headerAr = "متاح",
            width = 14.0,
            aliases = setOf("availablestock", "available_stock", "متاح", "المتاح", "المتاح للبيع"),
            isExportOnly = true
        ),
        UNIT(
            key = "unit",
            headerAr = "الوحدة",
            width = 13.0,
            aliases = setOf("unit", "الوحدة", "وحدة", "وحدة القياس")
        ),
        SUPPLIER(
            key = "supplier",
            headerAr = "المورد",
            width = 18.0,
            aliases = setOf("supplier", "supplierid", "supplier_id", "المورد", "مورد", "اسم المورد")
        ),
        IS_ACTIVE(
            key = "isActive",
            headerAr = "نشط",
            width = 11.0,
            aliases = setOf("isactive", "is_active", "active", "نشط", "الحالة", "مفعل")
        ),
        HAS_EXPIRY(
            key = "hasExpiry",
            headerAr = "له صلاحية",
            width = 12.0,
            aliases = setOf("hasexpiry", "has_expiry", "له صلاحية", "صلاحية", "تاريخ صلاحية")
        ),
        EXPIRY_DATE(
            key = "expiryDate",
            headerAr = "تاريخ الانتهاء",
            width = 15.0,
            isTextFormatted = true,
            aliases = setOf("expirydate", "expiry_date", "تاريخ الانتهاء", "انتهاء الصلاحية", "تاريخ الصلاحية")
        ),
        BATCH_NUMBER(
            key = "batchNumber",
            headerAr = "رقم التشغيلة",
            width = 15.0,
            isTextFormatted = true,
            aliases = setOf("batchnumber", "batch_number", "batch", "رقم التشغيلة", "التشغيلة")
        ),
        ITEM_TYPE(
            key = "itemType",
            headerAr = "النوع",
            width = 13.0,
            aliases = setOf("itemtype", "item_type", "type", "النوع", "نوع الصنف", "نوع المنتج")
        ),
        RECIPE_NOTES(
            key = "recipeNotes",
            headerAr = "ملاحظات الوصفة",
            width = 22.0,
            aliases = setOf("recipenotes", "recipe_notes", "ملاحظات الوصفة", "الوصفة", "ملاحظات")
        )
    }

    fun columnsForTemplate(includeCostColumn: Boolean): List<ProductColumn> =
        ProductColumn.entries.filter { col ->
            col != ProductColumn.ID &&
                !col.isExportOnly &&
                (includeCostColumn || col != ProductColumn.BUY_PRICE)
        }

    fun columnsForExport(includeCostColumn: Boolean): List<ProductColumn> =
        ProductColumn.entries.filter { col ->
            includeCostColumn || col != ProductColumn.BUY_PRICE
        }

    fun mapHeadersToColumns(headerCells: List<String>): Map<ProductColumn, Int> {
        val result = LinkedHashMap<ProductColumn, Int>()
        val importableColumns = ProductColumn.entries.filter { !it.isExportOnly }
        val normalizedAliases = importableColumns.associateWith { col ->
            (col.aliases + normalizeHeader(col.headerAr) + normalizeHeader(col.key))
                .map { normalizeHeader(it) }
                .toSet()
        }
        for (i in headerCells.indices) {
            val h = normalizeHeader(headerCells[i])
            if (h.isBlank()) continue
            val matched = importableColumns.firstOrNull { col ->
                h in normalizedAliases[col].orEmpty()
            }
            if (matched != null && !result.containsKey(matched)) {
                result[matched] = i
            }
        }
        return result
    }

    fun normalizeHeader(raw: String): String {
        val noParens = raw
            .replace("*", " ")
            .replace("(", " ")
            .replace(")", " ")
            .replace("/", " ")
            .replace("-", " ")
            .replace("_", " ")
        return normalizeArabicKey(noParens)
    }

    /**
     * تطبيع النص العربي لمطابقة أسماء التصنيفات والموردين والعناوين بدون تكرارات بسبب الهمزات أو التشكيل أو المسافات.
     */
    fun normalizeArabicKey(raw: String): String {
        val sb = StringBuilder(raw.length)
        var lastWasSpace = true
        for (ch in raw.trim().lowercase(Locale.ROOT)) {
            when (ch) {
                // تجاهل التشكيل والتطويل
                in '\u064B'..'\u065F', '\u0670', '\u0640' -> continue
                'أ', 'إ', 'آ', 'ٱ' -> {
                    sb.append('ا')
                    lastWasSpace = false
                }
                'ة' -> {
                    sb.append('ه')
                    lastWasSpace = false
                }
                'ى' -> {
                    sb.append('ي')
                    lastWasSpace = false
                }
                else -> if (ch.isWhitespace()) {
                    if (!lastWasSpace) {
                        sb.append(' ')
                        lastWasSpace = true
                    }
                } else {
                    sb.append(ch)
                    lastWasSpace = false
                }
            }
        }
        return sb.toString().trim()
    }

    /**
     * تحويل الأرقام العربية-الهندية والفارسية إلى أرقام لاتينية وتنظيف الفواصل.
     */
    fun normalizeDigits(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            when (ch) {
                in '٠'..'٩' -> sb.append(('0'.code + (ch - '٠')).toChar())
                in '۰'..'۹' -> sb.append(('0'.code + (ch - '۰')).toChar())
                '٫' -> sb.append('.') // الفاصل العشري العربي
                '٬' -> sb.append(',') // فاصل الآلاف العربي
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    /**
     * تحليل رقم مرن يدعم الأرقام العربية، فواصل الآلاف، والفاصلة العشرية الأوروبية/العربية.
     * يُرجع null إذا كان النص فارغاً، ويرمي NumberFormatException إذا كان نصاً غير رقمي.
     */
    fun parseFlexibleDouble(raw: String?): Double? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed == "-") return null

        var normalized = normalizeDigits(trimmed)
            .replace("\u00A0", "")
            .replace(" ", "")
            .replace("ج.م", "")
            .replace("ر.س", "")
            .replace("د.إ", "")
            .replace("$", "")
            .replace("€", "")
            .replace("£", "")
            .trim()

        if (normalized.isEmpty()) return null

        val lastComma = normalized.lastIndexOf(',')
        val lastDot = normalized.lastIndexOf('.')

        normalized = when {
            lastComma >= 0 && lastDot >= 0 -> {
                if (lastComma > lastDot) {
                    // مثل 1.250,50 -> أوروبي
                    normalized.replace(".", "").replace(',', '.')
                } else {
                    // مثل 1,250.50 -> أمريكي
                    normalized.replace(",", "")
                }
            }
            lastComma >= 0 -> {
                val digitsAfterComma = normalized.length - lastComma - 1
                val commaCount = normalized.count { it == ',' }
                if (commaCount == 1 && digitsAfterComma != 3) {
                    // مثل 12,5 أو 12,50 -> فاصلة عشرية
                    normalized.replace(',', '.')
                } else {
                    // مثل 1,000 أو 1,000,000 -> فاصل آلاف
                    normalized.replace(",", "")
                }
            }
            else -> normalized
        }

        val parsed = normalized.toDoubleOrNull()
            ?: throw NumberFormatException("قيمة رقمية غير صالحة: $raw")
        if (parsed.isNaN() || parsed.isInfinite()) {
            throw NumberFormatException("قيمة رقمية غير صالحة: $raw")
        }
        return parsed
    }

    /**
     * تحليل القيم المنطقية بالعربية والإنجليزية.
     * يُرجع null إذا كان فارغاً، ويرمي IllegalArgumentException للقيم غير المفهومة.
     */
    fun parseFlexibleBoolean(raw: String?): Boolean? {
        val norm = normalizeArabicKey(normalizeDigits(raw.orEmpty()))
        if (norm.isEmpty()) return null
        return when (norm) {
            "نعم", "صح", "مفعل", "نشط", "true", "yes", "1", "y", "on" -> true
            "لا", "خطا", "معطل", "غير نشط", "موقوف", "false", "no", "0", "n", "off" -> false
            else -> throw IllegalArgumentException("قيمة منطقية غير صالحة: $raw (استخدم نعم/لا أو 1/0)")
        }
    }

    /**
     * تحليل نوع الصنف بالعربية والإنجليزية.
     */
    fun parseItemType(raw: String?): String {
        val norm = normalizeArabicKey(raw.orEmpty())
        if (norm.isEmpty()) return ItemType.PRODUCT.name
        return when (norm) {
            "منتج", "منتج مخزني", "صنف", "product", "item" -> ItemType.PRODUCT.name
            "خدمه", "service" -> ItemType.SERVICE.name
            "خامه", "خامه تصنيع", "ماده خام", "material", "raw material" -> ItemType.MATERIAL.name
            else -> throw IllegalArgumentException("نوع صنف غير معروف: $raw (القيم المسموحة: منتج / خدمة / خامة)")
        }
    }

    fun formatItemTypeArabic(itemType: String): String = when (itemType.uppercase(Locale.ROOT)) {
        ItemType.SERVICE.name -> "خدمة"
        ItemType.MATERIAL.name -> "خامة"
        else -> "منتج"
    }

    /**
     * تحليل التاريخ بصيغ شائعة أو رقم Excel التسلسلي.
     */
    fun parseFlexibleDateMillis(raw: String?): Long? {
        val trimmed = normalizeDigits(raw?.trim().orEmpty())
        if (trimmed.isEmpty() || trimmed == "-") return null

        // 1. رقم Excel التسلسلي (مثل 46022)
        val asNumber = trimmed.toDoubleOrNull()
        if (asNumber != null && asNumber > 20_000.0 && asNumber < 100_000.0 && !trimmed.contains('-') && !trimmed.contains('/')) {
            val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                clear()
                set(1899, Calendar.DECEMBER, 30, 0, 0, 0)
                add(Calendar.DAY_OF_YEAR, asNumber.toInt())
            }
            return cal.timeInMillis
        }

        val patterns = listOf(
            "yyyy-MM-dd",
            "yyyy/MM/dd",
            "dd/MM/yyyy",
            "dd-MM-yyyy",
            "d/M/yyyy",
            "d-M-yyyy",
            "yyyy-M-d",
            "yyyy/M/d"
        )
        for (pattern in patterns) {
            try {
                val df = SimpleDateFormat(pattern, Locale.US).apply {
                    isLenient = false
                    timeZone = TimeZone.getTimeZone("UTC")
                }
                val parsed = df.parse(trimmed)
                if (parsed != null) return parsed.time
            } catch (_: Exception) {
            }
        }
        throw IllegalArgumentException("صيغة تاريخ غير صالحة: $raw (استخدم YYYY-MM-DD مثل 2026-12-31)")
    }

    fun formatDateIso(millis: Long?): String {
        if (millis == null || millis <= 0L) return ""
        val df = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return df.format(Date(millis))
    }

    private val SCIENTIFIC_BARCODE_REGEX = Regex("^[+-]?\\d+(\\.\\d+)?[eE][+-]?\\d+$")

    fun looksLikeScientificNotation(value: String): Boolean {
        val cleaned = normalizeDigits(value.trim())
        return cleaned.isNotEmpty() && SCIENTIFIC_BARCODE_REGEX.matches(cleaned)
    }

    fun cleanCodeCell(raw: String?): String {
        val trimmed = normalizeDigits(raw?.trim().orEmpty())
        if (trimmed == "-") return ""
        return trimmed
    }

    fun productToExportRow(
        product: ProductEntity,
        columns: List<ProductColumn>,
        categoryNameById: Map<String, String>,
        supplierNameById: Map<String, String>,
        reservedQty: Double = 0.0
    ): List<Any?> {
        val isService = product.itemType == ItemType.SERVICE.name
        val effectiveReserved = if (isService) 0.0 else reservedQty
        val effectiveAvailable = if (isService) 0.0 else (product.currentStock - effectiveReserved)
        return columns.map { col ->
            when (col) {
                ProductColumn.ID -> product.id
                ProductColumn.NAME -> product.name
                ProductColumn.SKU -> product.sku
                ProductColumn.BARCODE -> product.barcode
                ProductColumn.DESCRIPTION -> product.description
                ProductColumn.CATEGORY -> product.categoryId?.let { categoryNameById[it] }.orEmpty()
                ProductColumn.BRAND -> product.brand
                ProductColumn.BUY_PRICE -> product.buyPrice
                ProductColumn.SELL_PRICE -> product.sellPrice
                ProductColumn.WHOLESALE_PRICE -> product.wholesalePrice
                ProductColumn.SPECIAL_PRICE -> product.specialPrice
                ProductColumn.MIN_ALLOWED_PRICE -> product.minAllowedPrice
                ProductColumn.MIN_STOCK -> product.minStock
                ProductColumn.MAX_STOCK -> product.maxStock
                ProductColumn.CURRENT_STOCK -> product.currentStock
                ProductColumn.RESERVED_STOCK -> effectiveReserved
                ProductColumn.AVAILABLE_STOCK -> effectiveAvailable
                ProductColumn.UNIT -> product.unit
                ProductColumn.SUPPLIER -> product.supplierId?.let { supplierNameById[it] }.orEmpty()
                ProductColumn.IS_ACTIVE -> if (product.isActive) "نعم" else "لا"
                ProductColumn.HAS_EXPIRY -> if (product.hasExpiry) "نعم" else "لا"
                ProductColumn.EXPIRY_DATE -> formatDateIso(product.expiryDate)
                ProductColumn.BATCH_NUMBER -> product.batchNumber
                ProductColumn.ITEM_TYPE -> formatItemTypeArabic(product.itemType)
                ProductColumn.RECIPE_NOTES -> product.recipeNotes
            }
        }
    }
}
