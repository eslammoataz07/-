package com.example.util

/**
 * Unified phone number normalization, validation, and formatting for WhatsApp,
 * QR payloads, duplicate detection, and UI live previews.
 *
 * All formatted WhatsApp outputs conform to E.164 digits-only (no leading '+'),
 * length 8..15 digits, or null when invalid.
 */
object PhoneNumberFormatter {

    const val MIN_E164_DIGITS = 8
    const val MAX_E164_DIGITS = 15
    const val DEFAULT_COUNTRY_CODE = "+20"
    const val INVALID_PHONE_MESSAGE_AR = "رقم الهاتف غير صالح، تأكد منه أو أضف كود الدولة"

    private val COMMON_TRUNK_ZERO_COUNTRY_CODES = listOf(
        "966", "971", "965", "974", "973", "968", "962", "961", "963", "964", "967", "970",
        "212", "213", "216", "218", "249",
        "20", "44", "49", "33", "90"
    )

    data class CountryCodeValidation(
        val isValid: Boolean,
        val normalizedWithPlus: String = "",
        val digitsOnly: String = "",
        val errorMessage: String? = null
    )

    /**
     * Converts Eastern Arabic (٠-٩) and Persian (۰-۹) digits to ASCII 0-9.
     */
    fun normalizeArabicDigits(input: String): String {
        if (input.isEmpty()) return input
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when (ch) {
                in '\u0660'..'\u0669' -> sb.append(('0'.code + (ch.code - '\u0660'.code)).toChar())
                in '\u06F0'..'\u06F9' -> sb.append(('0'.code + (ch.code - '\u06F0'.code)).toChar())
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    /**
     * Strips Unicode directional / zero-width formatting characters commonly inserted
     * when copying phone numbers from contacts or messaging apps.
     */
    private fun stripDirectionalMarks(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            val isDirectionalOrInvisible = ch == '\u200E' || ch == '\u200F' ||
                ch == '\uFEFF' || ch == '\u200B' || ch == '\u200C' || ch == '\u200D' ||
                ch in '\u202A'..'\u202E' || ch in '\u2066'..'\u2069'
            if (!isDirectionalOrInvisible) sb.append(ch)
        }
        return sb.toString()
    }

    /**
     * Validates a default country code (optional '+' followed by 1..3 digits, not starting with '0').
     * Supports Arabic/Persian digits and trims whitespace.
     */
    fun validateCountryCode(raw: String): CountryCodeValidation {
        val cleaned = normalizeArabicDigits(stripDirectionalMarks(raw)).trim()
        if (cleaned.isEmpty()) {
            return CountryCodeValidation(
                isValid = false,
                errorMessage = "يرجى إدخال كود الدولة الافتراضي (مثال: +20)"
            )
        }
        val withoutPlus = if (cleaned.startsWith("+")) cleaned.drop(1) else cleaned
        if (withoutPlus.isEmpty() || !withoutPlus.all { it in '0'..'9' }) {
            return CountryCodeValidation(
                isValid = false,
                errorMessage = "كود الدولة يجب أن يحتوي على أرقام فقط (مثال: +20 أو +966)"
            )
        }
        if (withoutPlus.startsWith("0")) {
            return CountryCodeValidation(
                isValid = false,
                errorMessage = "كود الدولة لا يبدأ بصفر (اكتب +20 بدلاً من 0020)"
            )
        }
        if (withoutPlus.length !in 1..3) {
            return CountryCodeValidation(
                isValid = false,
                errorMessage = "كود الدولة يجب أن يكون من 1 إلى 3 أرقام (مثال: +20)"
            )
        }
        return CountryCodeValidation(
            isValid = true,
            normalizedWithPlus = "+$withoutPlus",
            digitsOnly = withoutPlus,
            errorMessage = null
        )
    }

    /**
     * Formats any local or international phone number into E.164 digits-only (no '+')
     * suitable for WhatsApp links (`phone=<digits>`) and `wa.me/<digits>`.
     *
     * Returns `null` if the input is blank, contains unexpected letters/symbols,
     * cannot be resolved to a country-coded number, or falls outside 8..15 digits.
     */
    fun formatForWhatsApp(
        rawPhone: String,
        defaultCountryCode: String = DEFAULT_COUNTRY_CODE
    ): String? {
        val cleaned = normalizeArabicDigits(stripDirectionalMarks(rawPhone)).trim()
        if (cleaned.isEmpty()) return null

        // Reject any letters or disallowed characters; allow digits, leading '+', and common separators.
        for ((index, ch) in cleaned.withIndex()) {
            val allowed = when {
                ch in '0'..'9' -> true
                ch == '+' -> index == 0
                ch.isWhitespace() -> true
                ch == '-' || ch == '(' || ch == ')' || ch == '.' || ch == '/' -> true
                else -> false
            }
            if (!allowed) return null
        }

        val hasLeadingPlus = cleaned.startsWith("+")
        val digitsOnly = cleaned.filter { it in '0'..'9' }
        if (digitsOnly.isEmpty()) return null

        val codeValidation = validateCountryCode(defaultCountryCode)
        val defaultCodeDigits = if (codeValidation.isValid) codeValidation.digitsOnly else ""

        val resolved: String = when {
            hasLeadingPlus || digitsOnly.startsWith("00") -> {
                val intl = if (hasLeadingPlus) digitsOnly else digitsOnly.drop(2)
                if (intl.isEmpty() || intl.startsWith("0")) return null
                stripRedundantTrunkZeroAfterCountryCode(intl, defaultCodeDigits, cleaned)
            }
            else -> {
                if (defaultCodeDigits.isEmpty()) return null

                // Case 1: Starts with default country code + redundant trunk '0' (e.g., "20 010 1234 5678")
                if (digitsOnly.startsWith("${defaultCodeDigits}0")) {
                    val restWithoutTrunkZero = digitsOnly.substring(defaultCodeDigits.length).trimStart('0')
                    val candidate = defaultCodeDigits + restWithoutTrunkZero
                    if (restWithoutTrunkZero.isNotEmpty() && candidate.length >= defaultCodeDigits.length + 8) {
                        candidate
                    } else {
                        // Treat as local number whose local digits happen to begin with defaultCodeDigits + '0'
                        val local = digitsOnly.trimStart('0')
                        if (local.isEmpty()) return null
                        defaultCodeDigits + local
                    }
                } else if (
                    digitsOnly.startsWith(defaultCodeDigits) &&
                    digitsOnly.length >= defaultCodeDigits.length + 8
                ) {
                    // Case 2: Already prefixed with country code and long enough to be full international
                    digitsOnly
                } else {
                    // Case 3: Local number -> strip leading trunk zeros and prepend default country code
                    val local = digitsOnly.trimStart('0')
                    if (local.isEmpty()) return null
                    defaultCodeDigits + local
                }
            }
        }

        if (resolved.length !in MIN_E164_DIGITS..MAX_E164_DIGITS) return null
        if (!resolved.all { it in '0'..'9' }) return null
        if (resolved.startsWith("0")) return null
        return resolved
    }

    /**
     * Canonical normalization function for `customers.phoneNormalized` and all phone matching:
     * - Prefers [rawPhone]; falls back to [rawWhatsapp] if [rawPhone] is blank.
     * - Delegates to [formatForWhatsApp] first so Arabic/Persian digits, directional marks,
     *   formatting characters, `00`/`+`, trunk zeros, and [defaultCountryCode] all map identically.
     * - Falls back cleanly for short/partial legacy numbers so duplicate detection never weakens.
     */
    fun normalizeForMatching(
        rawPhone: String,
        rawWhatsapp: String = "",
        defaultCountryCode: String = DEFAULT_COUNTRY_CODE
    ): String {
        val primary = rawPhone.trim().ifBlank { rawWhatsapp.trim() }
        if (primary.isEmpty()) return ""

        formatForWhatsApp(primary, defaultCountryCode)?.let { return it }

        val cleaned = normalizeArabicDigits(stripDirectionalMarks(primary)).trim()
        val digits = cleaned.filter { it in '0'..'9' }
        if (digits.isEmpty()) return ""

        val codeValidation = validateCountryCode(defaultCountryCode)
        val codeDigits = if (codeValidation.isValid) {
            codeValidation.digitsOnly
        } else {
            normalizeArabicDigits(defaultCountryCode).filter { it in '0'..'9' }.ifBlank { "20" }
        }

        return when {
            cleaned.startsWith("+") -> digits.trimStart('0')
            digits.startsWith("00") -> digits.drop(2).trimStart('0')
            digits.startsWith(codeDigits) -> digits
            else -> {
                val local = digits.trimStart('0')
                if (local.isEmpty()) "" else codeDigits + local
            }
        }
    }

    /**
     * Removes an accidental national trunk '0' immediately after the country code
     * in international inputs such as "+20 010 1234 5678", "0020 01012345678", or "+44 (0)7700 900123".
     */
    private fun stripRedundantTrunkZeroAfterCountryCode(
        intlDigits: String,
        defaultCodeDigits: String,
        cleanedRaw: String
    ): String {
        // 1) Explicit "(0)" notation right after country code, e.g. "+44 (0) 7700 900123"
        val explicitParenZero = Regex("""^(?:\+|00)([1-9]\d{0,2})[\s\-.]*\(0+\)[\s\-.]*(\d[\d\s\-./()]*)$""")
            .matchEntire(cleanedRaw)
        if (explicitParenZero != null) {
            val cc = explicitParenZero.groupValues[1]
            val rest = explicitParenZero.groupValues[2].filter { it in '0'..'9' }
            val candidate = cc + rest
            if (candidate.length in MIN_E164_DIGITS..MAX_E164_DIGITS) {
                return candidate
            }
        }

        // 2) Matches the store's default country code (excluding Italy 39 where leading 0 is significant)
        if (defaultCodeDigits.isNotEmpty() && defaultCodeDigits != "39" &&
            intlDigits.startsWith("${defaultCodeDigits}0")
        ) {
            val rest = intlDigits.substring(defaultCodeDigits.length).trimStart('0')
            val candidate = defaultCodeDigits + rest
            if (rest.isNotEmpty() && candidate.length >= defaultCodeDigits.length + 8 &&
                candidate.length <= MAX_E164_DIGITS
            ) {
                return candidate
            }
        }

        // 3) Matches common international codes where a trunk '0' right after CC is redundant
        for (cc in COMMON_TRUNK_ZERO_COUNTRY_CODES) {
            if (intlDigits.startsWith("${cc}0")) {
                val rest = intlDigits.substring(cc.length).trimStart('0')
                val candidate = cc + rest
                if (rest.isNotEmpty() && candidate.length >= cc.length + 8 &&
                    candidate.length <= MAX_E164_DIGITS
                ) {
                    return candidate
                }
            }
        }

        return intlDigits
    }

    /**
     * Produces a clean human-readable international preview (e.g. "+20 10 1234 5678"),
     * or null if the phone number is invalid.
     */
    fun formatForDisplay(
        rawPhone: String,
        defaultCountryCode: String = DEFAULT_COUNTRY_CODE
    ): String? {
        val digits = formatForWhatsApp(rawPhone, defaultCountryCode) ?: return null
        val codeValidation = validateCountryCode(defaultCountryCode)
        val matchedCode = when {
            codeValidation.isValid && digits.startsWith(codeValidation.digitsOnly) -> codeValidation.digitsOnly
            else -> COMMON_TRUNK_ZERO_COUNTRY_CODES.firstOrNull { digits.startsWith(it) }
                ?: if (digits.startsWith("1") && digits.length == 11) "1" else null
        }

        if (matchedCode == null || digits.length <= matchedCode.length) {
            return "+$digits"
        }

        val subscriber = digits.substring(matchedCode.length)
        val groupedSubscriber = when (subscriber.length) {
            10 -> if (matchedCode == "1") {
                "${subscriber.substring(0, 3)} ${subscriber.substring(3, 6)} ${subscriber.substring(6)}"
            } else {
                "${subscriber.substring(0, 2)} ${subscriber.substring(2, 6)} ${subscriber.substring(6)}"
            }
            9 -> "${subscriber.substring(0, 2)} ${subscriber.substring(2, 5)} ${subscriber.substring(5)}"
            8 -> "${subscriber.substring(0, 4)} ${subscriber.substring(4)}"
            else -> subscriber.chunked(3).joinToString(" ")
        }
        return "+$matchedCode $groupedSubscriber"
    }
}
