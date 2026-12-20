package com.example.util

import com.example.data.model.StoreSettingsEntity
import java.util.Locale

/**
 * المصدر الموحّد للتحقق من إعدادات المتجر ([StoreSettingsEntity]) وتطبيعها ودمجها حقلًا بحقل،
 * ويُستخدم في واجهة الإعدادات ([SettingsScreen] / [PrintSettingsSection]) وفي [StoreRepository.updateSettings]
 * وكذلك لتصحيح القيم بالقص الآمن أثناء الاستعادة ([BackupHelper]) والمزامنة ([SyncLocalApplier]).
 */
object StoreSettingsValidator {

    const val MIN_TAX_PERCENT = 0.0
    const val MAX_TAX_PERCENT = 100.0
    const val FALLBACK_TAX_PERCENT = 14.0

    const val MAX_STORE_NAME_LENGTH = 100
    const val MAX_CURRENCY_SYMBOL_LENGTH = 12
    const val MAX_INVOICE_PREFIX_LENGTH = 12
    const val MAX_INVOICE_TITLE_LENGTH = 60

    const val MIN_INACTIVITY_LOCK_MINUTES = 0
    const val MAX_INACTIVITY_LOCK_MINUTES = 60

    const val MIN_LOGO_THRESHOLD = 20
    const val MAX_LOGO_THRESHOLD = 90

    val ALLOWED_FONT_SCALES = setOf("SMALL", "MEDIUM", "LARGE")
    val ALLOWED_THEME_MODES = setOf("SYSTEM", "LIGHT", "DARK")
    val ALLOWED_PAPER_SIZES = setOf("A4", "A5", "A6", "THERMAL_80", "THERMAL_58")
    val ALLOWED_WAYBILL_PAPER_SIZES = setOf("A4", "A5", "A6", "LABEL_100X150", "THERMAL_80", "THERMAL_58")
    val ALLOWED_QR_MODES = setOf("NONE", "WHATSAPP", "LINK", "TEXT", "INVOICE")

    private val PREFIX_FORBIDDEN_CHARS = setOf('?', '*', '<', '>', ':', '"', '\\', '|', '\n', '\r', '\t')
    private val HEX_COLOR_REGEX = Regex("^#([0-9A-Fa-f]{6}|[0-9A-Fa-f]{8})$")

    data class FieldValidationResult<T>(
        val isValid: Boolean,
        val value: T? = null,
        val normalizedText: String = "",
        val errorMessage: String? = null
    )

    data class SanitizedSettingsResult(
        val sanitized: StoreSettingsEntity,
        val adjustments: List<String>
    )

    data class SettingsFieldDiff(
        val key: String,
        val labelAr: String,
        val oldValue: String,
        val newValue: String,
        val isSensitive: Boolean
    )

    data class MergeSettingsOutcome(
        val merged: StoreSettingsEntity,
        val remoteChangedFields: List<String>,
        val fieldDiffs: List<SettingsFieldDiff>
    )

    fun stripDirectionalAndControlChars(input: String): String {
        if (input.isEmpty()) return input
        val sb = StringBuilder(input.length)
        for (ch in input) {
            val isDirectionalOrInvisible = ch == '\u200E' || ch == '\u200F' ||
                ch == '\uFEFF' || ch == '\u200B' || ch == '\u200C' || ch == '\u200D' ||
                ch in '\u202A'..'\u202E' || ch in '\u2066'..'\u2069'
            if (!isDirectionalOrInvisible && !ch.isISOControl()) {
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    /**
     * يطبّع إدخال الرقم العشري:
     * - يزيل محارف الاتجاه والتحكم
     * - يحوّل الأرقام العربية (٠-٩) والفارسية (۰-۹) إلى 0-9
     * - يحوّل الفاصل العشري العربي (٫) أو الفاصلة (,) إلى نقطة (.)
     */
    fun normalizeDecimalInput(raw: String): String {
        val stripped = stripDirectionalAndControlChars(raw)
        val asciiDigits = PhoneNumberFormatter.normalizeArabicDigits(stripped)
        val sb = StringBuilder(asciiDigits.length)
        for (ch in asciiDigits) {
            when (ch) {
                '\u066B', ',', '،' -> sb.append('.')
                else -> sb.append(ch)
            }
        }
        return sb.toString().trim()
    }

    fun validateTaxPercentInput(raw: String): FieldValidationResult<Double> {
        val normalized = normalizeDecimalInput(raw)
        if (normalized.isEmpty()) {
            return FieldValidationResult(
                isValid = false,
                normalizedText = normalized,
                errorMessage = "يرجى إدخال نسبة الضريبة (من 0 إلى 100)"
            )
        }
        val parsed = normalized.toDoubleOrNull()
        if (parsed == null || !parsed.isFinite()) {
            return FieldValidationResult(
                isValid = false,
                normalizedText = normalized,
                errorMessage = "نسبة الضريبة غير صالحة، أدخل أرقاماً فقط (مثال: 14 أو 15.5)"
            )
        }
        if (parsed < MIN_TAX_PERCENT || parsed > MAX_TAX_PERCENT) {
            return FieldValidationResult(
                isValid = false,
                normalizedText = normalized,
                errorMessage = "نسبة الضريبة يجب أن تكون بين 0% و 100%"
            )
        }
        return FieldValidationResult(
            isValid = true,
            value = parsed,
            normalizedText = normalized,
            errorMessage = null
        )
    }

    fun validateTaxPercentValue(value: Double): FieldValidationResult<Double> {
        if (!value.isFinite()) {
            return FieldValidationResult(
                isValid = false,
                errorMessage = "نسبة الضريبة غير صالحة"
            )
        }
        if (value < MIN_TAX_PERCENT || value > MAX_TAX_PERCENT) {
            return FieldValidationResult(
                isValid = false,
                errorMessage = "نسبة الضريبة يجب أن تكون بين 0% و 100%"
            )
        }
        return FieldValidationResult(isValid = true, value = value)
    }

    fun validateStoreName(raw: String): FieldValidationResult<String> {
        val clean = stripDirectionalAndControlChars(raw).trim()
        if (clean.isEmpty()) {
            return FieldValidationResult(
                isValid = false,
                errorMessage = "يرجى إدخال اسم المتجر"
            )
        }
        if (clean.length > MAX_STORE_NAME_LENGTH) {
            return FieldValidationResult(
                isValid = false,
                errorMessage = "اسم المتجر يجب ألا يتجاوز $MAX_STORE_NAME_LENGTH حرفاً"
            )
        }
        return FieldValidationResult(isValid = true, value = clean, normalizedText = clean)
    }

    fun validateCurrencySymbol(raw: String): FieldValidationResult<String> {
        val clean = stripDirectionalAndControlChars(raw).trim()
        if (clean.isEmpty()) {
            return FieldValidationResult(
                isValid = false,
                errorMessage = "يرجى إدخال رمز العملة"
            )
        }
        if (clean.length > MAX_CURRENCY_SYMBOL_LENGTH) {
            return FieldValidationResult(
                isValid = false,
                errorMessage = "رمز العملة يجب ألا يتجاوز $MAX_CURRENCY_SYMBOL_LENGTH حرفاً"
            )
        }
        return FieldValidationResult(isValid = true, value = clean, normalizedText = clean)
    }

    fun validateInvoiceTitle(raw: String): FieldValidationResult<String> {
        val clean = stripDirectionalAndControlChars(raw).trim()
        if (clean.isEmpty()) {
            return FieldValidationResult(
                isValid = false,
                errorMessage = "يرجى إدخال عنوان الفاتورة"
            )
        }
        if (clean.length > MAX_INVOICE_TITLE_LENGTH) {
            return FieldValidationResult(
                isValid = false,
                errorMessage = "عنوان الفاتورة يجب ألا يتجاوز $MAX_INVOICE_TITLE_LENGTH حرفاً"
            )
        }
        return FieldValidationResult(isValid = true, value = clean, normalizedText = clean)
    }

    fun validateInvoicePrefix(raw: String): FieldValidationResult<String> {
        val clean = PhoneNumberFormatter.normalizeArabicDigits(stripDirectionalAndControlChars(raw)).trim()
        if (clean.length > MAX_INVOICE_PREFIX_LENGTH) {
            return FieldValidationResult(
                isValid = false,
                normalizedText = clean,
                errorMessage = "بادئة الفاتورة يجب ألا تتجاوز $MAX_INVOICE_PREFIX_LENGTH حرفاً"
            )
        }
        if (clean.any { it in PREFIX_FORBIDDEN_CHARS || it.isWhitespace() }) {
            return FieldValidationResult(
                isValid = false,
                normalizedText = clean,
                errorMessage = "بادئة الفاتورة لا يجب أن تحتوي على مسافات أو رموز غير صالحة (مثل ? * < > : \\ |)"
            )
        }
        if (clean.isNotEmpty() && !clean.all { it.isLetterOrDigit() || it in setOf('-', '_', '/', '#', '.') }) {
            return FieldValidationResult(
                isValid = false,
                normalizedText = clean,
                errorMessage = "بادئة الفاتورة تقبل حروفاً وأرقاماً والرموز (- _ / # .) فقط"
            )
        }
        return FieldValidationResult(isValid = true, value = clean, normalizedText = clean)
    }

    fun validateInactivityLockMinutes(minutes: Int): FieldValidationResult<Int> {
        if (minutes < MIN_INACTIVITY_LOCK_MINUTES || minutes > MAX_INACTIVITY_LOCK_MINUTES) {
            return FieldValidationResult(
                isValid = false,
                errorMessage = "مهلة قفل الخمول يجب أن تكون بين $MIN_INACTIVITY_LOCK_MINUTES و $MAX_INACTIVITY_LOCK_MINUTES دقيقة"
            )
        }
        return FieldValidationResult(isValid = true, value = minutes)
    }

    fun validateFontScale(raw: String, fieldLabelAr: String = "حجم الخط"): FieldValidationResult<String> {
        val normalized = raw.trim().uppercase(Locale.ROOT)
        if (normalized !in ALLOWED_FONT_SCALES) {
            return FieldValidationResult(
                isValid = false,
                errorMessage = "$fieldLabelAr غير صالح (المسموح: SMALL أو MEDIUM أو LARGE)"
            )
        }
        return FieldValidationResult(isValid = true, value = normalized, normalizedText = normalized)
    }

    fun validateThemeMode(raw: String): FieldValidationResult<String> {
        val normalized = raw.trim().uppercase(Locale.ROOT)
        if (normalized !in ALLOWED_THEME_MODES) {
            return FieldValidationResult(
                isValid = false,
                errorMessage = "وضع المظهر غير صالح"
            )
        }
        return FieldValidationResult(isValid = true, value = normalized, normalizedText = normalized)
    }

    fun validatePaperSize(raw: String, isWaybill: Boolean = false): FieldValidationResult<String> {
        val upper = raw.trim().uppercase(Locale.ROOT)
        val allowed = if (isWaybill) ALLOWED_WAYBILL_PAPER_SIZES else ALLOWED_PAPER_SIZES
        if (upper !in allowed) {
            return FieldValidationResult(
                isValid = false,
                errorMessage = "مقاس الورق غير مدعوم"
            )
        }
        val canonical = if (upper == "LABEL_100X150") "LABEL_100x150" else upper
        return FieldValidationResult(isValid = true, value = canonical, normalizedText = canonical)
    }

    fun validateQrMode(raw: String): FieldValidationResult<String> {
        val upper = raw.trim().uppercase(Locale.ROOT)
        if (upper !in ALLOWED_QR_MODES) {
            return FieldValidationResult(
                isValid = false,
                errorMessage = "وضع رمز QR غير صالح"
            )
        }
        return FieldValidationResult(isValid = true, value = upper, normalizedText = upper)
    }

    fun validateLogoThreshold(threshold: Int): FieldValidationResult<Int> {
        if (threshold !in MIN_LOGO_THRESHOLD..MAX_LOGO_THRESHOLD) {
            return FieldValidationResult(
                isValid = false,
                errorMessage = "عتبة وضوح الشعار يجب أن تكون بين $MIN_LOGO_THRESHOLD و $MAX_LOGO_THRESHOLD"
            )
        }
        return FieldValidationResult(isValid = true, value = threshold)
    }

    fun validateAccentColor(raw: String): FieldValidationResult<String> {
        val clean = raw.trim().uppercase(Locale.ROOT)
        if (!HEX_COLOR_REGEX.matches(clean)) {
            return FieldValidationResult(
                isValid = false,
                normalizedText = clean,
                errorMessage = "كود اللون غير صالح، استخدم صيغة مثل #0B2A5B"
            )
        }
        return FieldValidationResult(isValid = true, value = clean, normalizedText = clean)
    }

    fun validateCountryCode(raw: String): PhoneNumberFormatter.CountryCodeValidation {
        return PhoneNumberFormatter.validateCountryCode(raw)
    }

    /**
     * يتحقق من صحة جميع الحقول قبل الحفظ من الواجهة أو من [StoreRepository.updateSettings].
     * يرفض أي قيمة غير صالحة برسالة عربية واضحة دون أي تحويل صامت.
     */
    fun validateForSave(settings: StoreSettingsEntity): Result<StoreSettingsEntity> {
        val nameRes = validateStoreName(settings.storeName)
        if (!nameRes.isValid) return Result.failure(IllegalArgumentException(nameRes.errorMessage))

        val currencyRes = validateCurrencySymbol(settings.currencySymbol)
        if (!currencyRes.isValid) return Result.failure(IllegalArgumentException(currencyRes.errorMessage))

        val taxRes = validateTaxPercentValue(settings.defaultTaxPercent)
        if (!taxRes.isValid) return Result.failure(IllegalArgumentException(taxRes.errorMessage))

        val countryRes = validateCountryCode(settings.defaultCountryCode)
        if (!countryRes.isValid) return Result.failure(IllegalArgumentException(countryRes.errorMessage))

        val prefixRes = validateInvoicePrefix(settings.invoicePrefix)
        if (!prefixRes.isValid) return Result.failure(IllegalArgumentException(prefixRes.errorMessage))

        val titleRes = validateInvoiceTitle(settings.invoiceTitle)
        if (!titleRes.isValid) return Result.failure(IllegalArgumentException(titleRes.errorMessage))

        val lockRes = validateInactivityLockMinutes(settings.inactivityLockMinutes)
        if (!lockRes.isValid) return Result.failure(IllegalArgumentException(lockRes.errorMessage))

        val fontRes = validateFontScale(settings.fontSizeScale, "حجم خط التطبيق")
        if (!fontRes.isValid) return Result.failure(IllegalArgumentException(fontRes.errorMessage))

        val printFontRes = validateFontScale(settings.printFontScale, "حجم خط الطباعة")
        if (!printFontRes.isValid) return Result.failure(IllegalArgumentException(printFontRes.errorMessage))

        val themeRes = validateThemeMode(settings.appThemeMode)
        if (!themeRes.isValid) return Result.failure(IllegalArgumentException(themeRes.errorMessage))

        val paperRes = validatePaperSize(settings.invoicePaperSize, isWaybill = false)
        if (!paperRes.isValid) return Result.failure(IllegalArgumentException(paperRes.errorMessage))

        val waybillPaperRes = validatePaperSize(settings.waybillPaperSize, isWaybill = true)
        if (!waybillPaperRes.isValid) return Result.failure(IllegalArgumentException(waybillPaperRes.errorMessage))

        val qrRes = validateQrMode(settings.invoiceQrMode)
        if (!qrRes.isValid) return Result.failure(IllegalArgumentException(qrRes.errorMessage))

        val thresholdRes = validateLogoThreshold(settings.logoThreshold)
        if (!thresholdRes.isValid) return Result.failure(IllegalArgumentException(thresholdRes.errorMessage))

        val accentRes = validateAccentColor(settings.invoiceAccentColor)
        if (!accentRes.isValid) return Result.failure(IllegalArgumentException(accentRes.errorMessage))

        return Result.success(
            settings.copy(
                id = 1,
                storeName = nameRes.value!!,
                phone = stripDirectionalAndControlChars(settings.phone).trim(),
                whatsapp = stripDirectionalAndControlChars(settings.whatsapp).trim(),
                email = stripDirectionalAndControlChars(settings.email).trim(),
                address = stripDirectionalAndControlChars(settings.address).trim(),
                taxNumber = stripDirectionalAndControlChars(settings.taxNumber).trim(),
                commercialRegistration = stripDirectionalAndControlChars(settings.commercialRegistration).trim(),
                currencySymbol = currencyRes.value!!,
                currencyCode = settings.currencyCode.trim().uppercase(Locale.ROOT).ifBlank { "EGP" },
                invoicePrefix = prefixRes.value!!,
                invoiceFooterNotes = settings.invoiceFooterNotes.trim(),
                defaultTaxPercent = taxRes.value!!,
                defaultCountryCode = countryRes.normalizedWithPlus,
                inactivityLockMinutes = lockRes.value!!,
                fontSizeScale = fontRes.value!!,
                appThemeMode = themeRes.value!!,
                invoicePaperSize = paperRes.value!!,
                invoiceTitle = titleRes.value!!,
                invoiceHeaderNotes = settings.invoiceHeaderNotes.trim(),
                invoiceTerms = settings.invoiceTerms.trim(),
                logoThreshold = thresholdRes.value!!,
                invoiceQrMode = qrRes.value!!,
                invoiceQrValue = settings.invoiceQrValue.trim(),
                invoiceQrCaption = settings.invoiceQrCaption.trim(),
                invoiceAccentColor = accentRes.value!!,
                printFontScale = printFontRes.value!!,
                waybillPaperSize = waybillPaperRes.value!!,
                waybillFooterNote = settings.waybillFooterNote.trim(),
                whatsappShippingTemplate = settings.whatsappShippingTemplate.trim().ifBlank {
                    StoreSettingsEntity.DEFAULT_WHATSAPP_SHIPPING_TEMPLATE
                },
                whatsappPaymentReminderTemplate = settings.whatsappPaymentReminderTemplate.trim().ifBlank {
                    StoreSettingsEntity.DEFAULT_WHATSAPP_PAYMENT_REMINDER_TEMPLATE
                }
            )
        )
    }

    /**
     * يُستخدم فقط في مساري الاستعادة ([BackupHelper]) والمزامنة ([SyncLocalApplier]):
     * لا يرفض أبداً؛ بل يقص القيم الخارجة عن النطاق إلى أقرب قيمة مسموحة ويسجّل التعديلات.
     */
    fun sanitizeForRestoreOrSync(settings: StoreSettingsEntity): SanitizedSettingsResult {
        val adjustments = mutableListOf<String>()

        val storeName = stripDirectionalAndControlChars(settings.storeName).trim().let { clean ->
            when {
                clean.isEmpty() -> {
                    adjustments += "storeName: فارغ -> متجري"
                    "متجري"
                }
                clean.length > MAX_STORE_NAME_LENGTH -> {
                    adjustments += "storeName: قص الطول إلى $MAX_STORE_NAME_LENGTH"
                    clean.take(MAX_STORE_NAME_LENGTH)
                }
                else -> clean
            }
        }

        val currencySymbol = stripDirectionalAndControlChars(settings.currencySymbol).trim().let { clean ->
            when {
                clean.isEmpty() -> {
                    adjustments += "currencySymbol: فارغ -> ج.م"
                    "ج.م"
                }
                clean.length > MAX_CURRENCY_SYMBOL_LENGTH -> {
                    adjustments += "currencySymbol: قص الطول إلى $MAX_CURRENCY_SYMBOL_LENGTH"
                    clean.take(MAX_CURRENCY_SYMBOL_LENGTH)
                }
                else -> clean
            }
        }

        val defaultTaxPercent = when {
            !settings.defaultTaxPercent.isFinite() -> {
                adjustments += "defaultTaxPercent: ${settings.defaultTaxPercent} -> $FALLBACK_TAX_PERCENT"
                FALLBACK_TAX_PERCENT
            }
            settings.defaultTaxPercent < MIN_TAX_PERCENT || settings.defaultTaxPercent > MAX_TAX_PERCENT -> {
                val clamped = settings.defaultTaxPercent.coerceIn(MIN_TAX_PERCENT, MAX_TAX_PERCENT)
                adjustments += "defaultTaxPercent: ${settings.defaultTaxPercent} -> $clamped"
                clamped
            }
            else -> settings.defaultTaxPercent
        }

        val countryRes = PhoneNumberFormatter.validateCountryCode(settings.defaultCountryCode)
        val defaultCountryCode = if (countryRes.isValid) {
            countryRes.normalizedWithPlus
        } else {
            adjustments += "defaultCountryCode: '${settings.defaultCountryCode}' -> ${PhoneNumberFormatter.DEFAULT_COUNTRY_CODE}"
            PhoneNumberFormatter.DEFAULT_COUNTRY_CODE
        }

        val cleanPrefixRaw = PhoneNumberFormatter.normalizeArabicDigits(stripDirectionalAndControlChars(settings.invoicePrefix))
            .filter { ch -> ch !in PREFIX_FORBIDDEN_CHARS && !ch.isWhitespace() && (ch.isLetterOrDigit() || ch in setOf('-', '_', '/', '#', '.')) }
            .take(MAX_INVOICE_PREFIX_LENGTH)
        if (cleanPrefixRaw != settings.invoicePrefix) {
            adjustments += "invoicePrefix: '${settings.invoicePrefix}' -> '$cleanPrefixRaw'"
        }

        val inactivityLockMinutes = settings.inactivityLockMinutes.coerceIn(MIN_INACTIVITY_LOCK_MINUTES, MAX_INACTIVITY_LOCK_MINUTES)
        if (inactivityLockMinutes != settings.inactivityLockMinutes) {
            adjustments += "inactivityLockMinutes: ${settings.inactivityLockMinutes} -> $inactivityLockMinutes"
        }

        val fontSizeScale = settings.fontSizeScale.trim().uppercase(Locale.ROOT).let { upper ->
            if (upper in ALLOWED_FONT_SCALES) upper else {
                adjustments += "fontSizeScale: '${settings.fontSizeScale}' -> MEDIUM"
                "MEDIUM"
            }
        }

        val printFontScale = settings.printFontScale.trim().uppercase(Locale.ROOT).let { upper ->
            if (upper in ALLOWED_FONT_SCALES) upper else {
                adjustments += "printFontScale: '${settings.printFontScale}' -> MEDIUM"
                "MEDIUM"
            }
        }

        val appThemeMode = settings.appThemeMode.trim().uppercase(Locale.ROOT).let { upper ->
            if (upper in ALLOWED_THEME_MODES) upper else {
                adjustments += "appThemeMode: '${settings.appThemeMode}' -> SYSTEM"
                "SYSTEM"
            }
        }

        val invoicePaperSize = settings.invoicePaperSize.trim().uppercase(Locale.ROOT).let { upper ->
            if (upper in ALLOWED_PAPER_SIZES) upper else {
                adjustments += "invoicePaperSize: '${settings.invoicePaperSize}' -> A4"
                "A4"
            }
        }

        val waybillPaperSize = settings.waybillPaperSize.trim().uppercase(Locale.ROOT).let { upper ->
            when {
                upper == "LABEL_100X150" -> "LABEL_100x150"
                upper in ALLOWED_WAYBILL_PAPER_SIZES -> upper
                else -> {
                    adjustments += "waybillPaperSize: '${settings.waybillPaperSize}' -> A6"
                    "A6"
                }
            }
        }

        val invoiceQrMode = settings.invoiceQrMode.trim().uppercase(Locale.ROOT).let { upper ->
            if (upper in ALLOWED_QR_MODES) upper else {
                adjustments += "invoiceQrMode: '${settings.invoiceQrMode}' -> NONE"
                "NONE"
            }
        }

        val logoThreshold = settings.logoThreshold.coerceIn(MIN_LOGO_THRESHOLD, MAX_LOGO_THRESHOLD)
        if (logoThreshold != settings.logoThreshold) {
            adjustments += "logoThreshold: ${settings.logoThreshold} -> $logoThreshold"
        }

        val invoiceTitle = stripDirectionalAndControlChars(settings.invoiceTitle).trim().let { clean ->
            when {
                clean.isEmpty() -> {
                    adjustments += "invoiceTitle: فارغ -> فاتورة"
                    "فاتورة"
                }
                clean.length > MAX_INVOICE_TITLE_LENGTH -> {
                    adjustments += "invoiceTitle: قص الطول إلى $MAX_INVOICE_TITLE_LENGTH"
                    clean.take(MAX_INVOICE_TITLE_LENGTH)
                }
                else -> clean
            }
        }

        val invoiceAccentColor = settings.invoiceAccentColor.trim().uppercase(Locale.ROOT).let { clean ->
            if (HEX_COLOR_REGEX.matches(clean)) clean else {
                adjustments += "invoiceAccentColor: '${settings.invoiceAccentColor}' -> #0B2A5B"
                "#0B2A5B"
            }
        }

        val sanitized = settings.copy(
            id = 1,
            storeName = storeName,
            currencySymbol = currencySymbol,
            defaultTaxPercent = defaultTaxPercent,
            defaultCountryCode = defaultCountryCode,
            invoicePrefix = cleanPrefixRaw,
            inactivityLockMinutes = inactivityLockMinutes,
            fontSizeScale = fontSizeScale,
            printFontScale = printFontScale,
            appThemeMode = appThemeMode,
            invoicePaperSize = invoicePaperSize,
            waybillPaperSize = waybillPaperSize,
            invoiceQrMode = invoiceQrMode,
            logoThreshold = logoThreshold,
            invoiceTitle = invoiceTitle,
            invoiceAccentColor = invoiceAccentColor
        )
        return SanitizedSettingsResult(sanitized = sanitized, adjustments = adjustments)
    }

    private data class FieldDescriptor<T>(
        val key: String,
        val labelAr: String,
        val isSensitive: Boolean,
        val getter: (StoreSettingsEntity) -> T,
        val setter: (StoreSettingsEntity, T) -> StoreSettingsEntity,
        val formatter: (T) -> String = { it.toString() }
    )

    private fun boolLabel(value: Boolean): String = if (value) "مفعّل" else "معطّل"

    private val FIELD_DESCRIPTORS: List<FieldDescriptor<Any?>> = listOf(
        FieldDescriptor("storeName", "اسم المتجر", false, { it.storeName }, { s, v -> s.copy(storeName = v as String) }),
        FieldDescriptor("phone", "هاتف المتجر", false, { it.phone }, { s, v -> s.copy(phone = v as String) }),
        FieldDescriptor("whatsapp", "واتساب المتجر", false, { it.whatsapp }, { s, v -> s.copy(whatsapp = v as String) }),
        FieldDescriptor("email", "البريد الإلكتروني", false, { it.email }, { s, v -> s.copy(email = v as String) }),
        FieldDescriptor("address", "عنوان المتجر", false, { it.address }, { s, v -> s.copy(address = v as String) }),
        FieldDescriptor("taxNumber", "الرقم الضريبي", true, { it.taxNumber }, { s, v -> s.copy(taxNumber = v as String) }),
        FieldDescriptor("commercialRegistration", "السجل التجاري", false, { it.commercialRegistration }, { s, v -> s.copy(commercialRegistration = v as String) }),
        FieldDescriptor("currencySymbol", "رمز العملة", true, { it.currencySymbol }, { s, v -> s.copy(currencySymbol = v as String) }),
        FieldDescriptor("currencyCode", "كود العملة", true, { it.currencyCode }, { s, v -> s.copy(currencyCode = v as String) }),
        FieldDescriptor("invoicePrefix", "بادئة الفواتير", true, { it.invoicePrefix }, { s, v -> s.copy(invoicePrefix = v as String) }),
        FieldDescriptor("invoiceFooterNotes", "تذييل الفاتورة", false, { it.invoiceFooterNotes }, { s, v -> s.copy(invoiceFooterNotes = v as String) }),
        FieldDescriptor("showLogo", "إظهار الشعار", false, { it.showLogo }, { s, v -> s.copy(showLogo = v as Boolean) }, { boolLabel(it as Boolean) }),
        FieldDescriptor("showTax", "تطبيق الضريبة تلقائياً", true, { it.showTax }, { s, v -> s.copy(showTax = v as Boolean) }, { boolLabel(it as Boolean) }),
        FieldDescriptor("defaultTaxPercent", "نسبة الضريبة %", true, { it.defaultTaxPercent }, { s, v -> s.copy(defaultTaxPercent = v as Double) }),
        FieldDescriptor("allowNegativeStock", "السماح بالمخزون السالب", true, { it.allowNegativeStock }, { s, v -> s.copy(allowNegativeStock = v as Boolean) }, { boolLabel(it as Boolean) }),
        FieldDescriptor("allowSellingReservedStock", "السماح ببيع المحجوز", true, { it.allowSellingReservedStock }, { s, v -> s.copy(allowSellingReservedStock = v as Boolean) }, { boolLabel(it as Boolean) }),
        FieldDescriptor("requirePinOnLaunch", "قفل التطبيق عند الفتح", true, { it.requirePinOnLaunch }, { s, v -> s.copy(requirePinOnLaunch = v as Boolean) }, { boolLabel(it as Boolean) }),
        FieldDescriptor("defaultCountryCode", "كود الدولة الافتراضي", true, { it.defaultCountryCode }, { s, v -> s.copy(defaultCountryCode = v as String) }),
        FieldDescriptor("activeUserId", "المستخدم النشط", false, { it.activeUserId }, { s, v -> s.copy(activeUserId = v as String?) }),
        FieldDescriptor("sampleDataLoaded", "بيانات تجريبية", false, { it.sampleDataLoaded }, { s, v -> s.copy(sampleDataLoaded = v as Boolean) }, { boolLabel(it as Boolean) }),
        FieldDescriptor("inactivityLockMinutes", "مهلة قفل الخمول", true, { it.inactivityLockMinutes }, { s, v -> s.copy(inactivityLockMinutes = v as Int) }),
        FieldDescriptor("fontSizeScale", "حجم خط التطبيق", true, { it.fontSizeScale }, { s, v -> s.copy(fontSizeScale = v as String) }),
        FieldDescriptor("appThemeMode", "مظهر التطبيق", false, { it.appThemeMode }, { s, v -> s.copy(appThemeMode = v as String) }),
        FieldDescriptor("invoicePaperSize", "مقاس ورق الفاتورة", true, { it.invoicePaperSize }, { s, v -> s.copy(invoicePaperSize = v as String) }),
        FieldDescriptor("invoiceTitle", "عنوان الفاتورة", false, { it.invoiceTitle }, { s, v -> s.copy(invoiceTitle = v as String) }),
        FieldDescriptor("invoiceHeaderNotes", "ملاحظات أعلى الفاتورة", false, { it.invoiceHeaderNotes }, { s, v -> s.copy(invoiceHeaderNotes = v as String) }),
        FieldDescriptor("invoiceTerms", "شروط الفاتورة", false, { it.invoiceTerms }, { s, v -> s.copy(invoiceTerms = v as String) }),
        FieldDescriptor("showInvoiceTerms", "إظهار شروط الفاتورة", false, { it.showInvoiceTerms }, { s, v -> s.copy(showInvoiceTerms = v as Boolean) }, { boolLabel(it as Boolean) }),
        FieldDescriptor("invoiceLogoBase64", "شعار الفاتورة", false, { it.invoiceLogoBase64 }, { s, v -> s.copy(invoiceLogoBase64 = v as String) }, { if ((it as String).isBlank()) "بدون شعار" else "شعار (${it.length} حرف)" }),
        FieldDescriptor("logoThreshold", "عتبة وضوح الشعار", false, { it.logoThreshold }, { s, v -> s.copy(logoThreshold = v as Int) }),
        FieldDescriptor("invoiceQrMode", "وضع رمز QR", false, { it.invoiceQrMode }, { s, v -> s.copy(invoiceQrMode = v as String) }),
        FieldDescriptor("invoiceQrValue", "قيمة رمز QR", false, { it.invoiceQrValue }, { s, v -> s.copy(invoiceQrValue = v as String) }),
        FieldDescriptor("invoiceQrCaption", "عنوان رمز QR", false, { it.invoiceQrCaption }, { s, v -> s.copy(invoiceQrCaption = v as String) }),
        FieldDescriptor("invoiceAccentColor", "لون هوية الفاتورة", false, { it.invoiceAccentColor }, { s, v -> s.copy(invoiceAccentColor = v as String) }),
        FieldDescriptor("showCashierName", "إظهار اسم الكاشير", false, { it.showCashierName }, { s, v -> s.copy(showCashierName = v as Boolean) }, { boolLabel(it as Boolean) }),
        FieldDescriptor("showPartyDetails", "إظهار بيانات العميل/المورد", false, { it.showPartyDetails }, { s, v -> s.copy(showPartyDetails = v as Boolean) }, { boolLabel(it as Boolean) }),
        FieldDescriptor("showItemCodes", "إظهار أكواد الأصناف", false, { it.showItemCodes }, { s, v -> s.copy(showItemCodes = v as Boolean) }, { boolLabel(it as Boolean) }),
        FieldDescriptor("showInvoiceBarcode", "إظهار باركود الفاتورة", false, { it.showInvoiceBarcode }, { s, v -> s.copy(showInvoiceBarcode = v as Boolean) }, { boolLabel(it as Boolean) }),
        FieldDescriptor("showReprintLabel", "إظهار علامة نسخة", false, { it.showReprintLabel }, { s, v -> s.copy(showReprintLabel = v as Boolean) }, { boolLabel(it as Boolean) }),
        FieldDescriptor("printFontScale", "حجم خط الطباعة", true, { it.printFontScale }, { s, v -> s.copy(printFontScale = v as String) }),
        FieldDescriptor("showStoreAddress", "إظهار عنوان المتجر", false, { it.showStoreAddress }, { s, v -> s.copy(showStoreAddress = v as Boolean) }, { boolLabel(it as Boolean) }),
        FieldDescriptor("showStorePhone", "إظهار هاتف المتجر", false, { it.showStorePhone }, { s, v -> s.copy(showStorePhone = v as Boolean) }, { boolLabel(it as Boolean) }),
        FieldDescriptor("showTaxNumber", "إظهار الرقم الضريبي", true, { it.showTaxNumber }, { s, v -> s.copy(showTaxNumber = v as Boolean) }, { boolLabel(it as Boolean) }),
        FieldDescriptor("showCommercialReg", "إظهار السجل التجاري", false, { it.showCommercialReg }, { s, v -> s.copy(showCommercialReg = v as Boolean) }, { boolLabel(it as Boolean) }),
        FieldDescriptor("shippingCompaniesJson", "شركات الشحن", false, { it.shippingCompaniesJson }, { s, v -> s.copy(shippingCompaniesJson = v as String) }),
        FieldDescriptor("waybillPaperSize", "مقاس ورق البوليصة", false, { it.waybillPaperSize }, { s, v -> s.copy(waybillPaperSize = v as String) }),
        FieldDescriptor("waybillShowLogo", "إظهار الشعار في البوليصة", false, { it.waybillShowLogo }, { s, v -> s.copy(waybillShowLogo = v as Boolean) }, { boolLabel(it as Boolean) }),
        FieldDescriptor("waybillFooterNote", "ملاحظة تذييل البوليصة", false, { it.waybillFooterNote }, { s, v -> s.copy(waybillFooterNote = v as String) }),
        FieldDescriptor("whatsappShippingTemplate", "قالب رسالة الشحن", false, { it.whatsappShippingTemplate }, { s, v -> s.copy(whatsappShippingTemplate = v as String) }),
        FieldDescriptor("whatsappPaymentReminderTemplate", "قالب تذكير الدفع", false, { it.whatsappPaymentReminderTemplate }, { s, v -> s.copy(whatsappPaymentReminderTemplate = v as String) }),
        FieldDescriptor("mediaEnabled", "تفعيل الوسائط والصور", false, { it.mediaEnabled }, { s, v -> s.copy(mediaEnabled = v as Boolean) }, { boolLabel(it as Boolean) })
    )

    private fun valuesEqual(a: Any?, b: Any?): Boolean {
        if (a is Double && b is Double) {
            return kotlin.math.abs(a - b) < 1e-9
        }
        return a == b
    }

    /**
     * يدمج فقط الحقول التي عدّلها المستخدم مقارنةً بـ [baseline] فوق أحدث صف مخزّن في قاعدة البيانات [latest]،
     * ويعيد قائمة بالحقول التي تغيّرت في [latest] من مصدر آخر (مثل المزامنة) منذ تحميل الشاشة.
     */
    fun mergeWithBaselineAndDiff(
        latest: StoreSettingsEntity,
        edited: StoreSettingsEntity,
        baseline: StoreSettingsEntity?
    ): MergeSettingsOutcome {
        var result = latest
        val remoteChangedFields = mutableListOf<String>()

        if (baseline == null) {
            result = edited.copy(id = latest.id, updatedAt = latest.updatedAt, deviceId = latest.deviceId)
        } else {
            for (desc in FIELD_DESCRIPTORS) {
                val baseVal = desc.getter(baseline)
                val editedVal = desc.getter(edited)
                val latestVal = desc.getter(latest)

                val userEditedField = !valuesEqual(editedVal, baseVal)
                val remoteChangedField = !valuesEqual(latestVal, baseVal)

                if (userEditedField) {
                    result = desc.setter(result, editedVal)
                    if (remoteChangedField && !valuesEqual(editedVal, latestVal)) {
                        remoteChangedFields += desc.labelAr
                    }
                } else if (remoteChangedField) {
                    remoteChangedFields += desc.labelAr
                }
            }
        }

        val diffs = computeDiffs(old = latest, new = result)
        return MergeSettingsOutcome(
            merged = result,
            remoteChangedFields = remoteChangedFields.distinct(),
            fieldDiffs = diffs
        )
    }

    fun computeDiffs(old: StoreSettingsEntity, new: StoreSettingsEntity): List<SettingsFieldDiff> {
        val diffs = mutableListOf<SettingsFieldDiff>()
        for (desc in FIELD_DESCRIPTORS) {
            val oldVal = desc.getter(old)
            val newVal = desc.getter(new)
            if (!valuesEqual(oldVal, newVal)) {
                diffs += SettingsFieldDiff(
                    key = desc.key,
                    labelAr = desc.labelAr,
                    oldValue = desc.formatter(oldVal),
                    newValue = desc.formatter(newVal),
                    isSensitive = desc.isSensitive
                )
            }
        }
        return diffs
    }

    /**
     * يدمج التعديلات غير المحفوظة من الشاشة مع أحدث صف قادم من التدفق دون طمس ما لم يلمسه المستخدم.
     */
    fun mergeIncomingSettingsIntoDraft(
        currentDraft: StoreSettingsEntity,
        oldBaseline: StoreSettingsEntity,
        newBaseline: StoreSettingsEntity
    ): StoreSettingsEntity {
        var nextDraft = newBaseline
        for (desc in FIELD_DESCRIPTORS) {
            val draftVal = desc.getter(currentDraft)
            val oldBaseVal = desc.getter(oldBaseline)
            if (!valuesEqual(draftVal, oldBaseVal)) {
                nextDraft = desc.setter(nextDraft, draftVal)
            }
        }
        return nextDraft
    }
}
