package com.example.util

import com.example.data.model.CustomerEntity
import com.example.data.model.ProductEntity
import com.example.data.model.SupplierEntity

class DuplicateEntityException(message: String) : IllegalArgumentException(message)

object DuplicateGuard {

    fun normalizeDigits(input: String): String {
        if (input.isEmpty()) return ""
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when (ch) {
                in '٠'..'٩' -> sb.append(('0'.code + (ch.code - '٠'.code)).toChar())
                in '۰'..'۹' -> sb.append(('0'.code + (ch.code - '۰'.code)).toChar())
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun normalizeProductName(name: String): String {
        return normalizeDigits(name)
            .trim()
            .replace(Regex("\\s+"), " ")
            .lowercase()
    }

    fun normalizeCode(code: String): String {
        return normalizeDigits(code)
            .trim()
            .replace(Regex("\\s+"), "")
            .lowercase()
    }

    fun normalizePhone(rawPhone: String): String {
        val ascii = normalizeDigits(rawPhone).trim()
        if (ascii.isEmpty()) return ""

        var digits = buildString {
            for (ch in ascii) {
                if (ch in '0'..'9') append(ch)
            }
        }
        if (digits.isEmpty()) return ""

        if (digits.startsWith("00")) {
            digits = digits.removePrefix("00")
        }

        if (digits.startsWith("200") && digits.length == 13) {
            digits = digits.removePrefix("20")
        } else if (digits.startsWith("20") && digits.length == 12) {
            digits = "0" + digits.removePrefix("20")
        } else if (digits.length == 10 && (digits.startsWith("10") || digits.startsWith("11") || digits.startsWith("12") || digits.startsWith("15"))) {
            digits = "0$digits"
        }

        return digits
    }

    /**
     * Normalizes a phone number to digits-only including country code via the unified
     * [PhoneNumberFormatter] (e.g. Egyptian "01012345678", "+20 10-1234-5678", "00201012345678",
     * "+20 010 1234 5678", and Arabic numerals "٠١٠١٢٣٤٥٦٧٨" all normalize to "201012345678"
     * when defaultCountryCode is "20").
     */
    fun normalizePhoneWithCountryCode(rawPhone: String, defaultCountryCode: String = "20"): String {
        return PhoneNumberFormatter.normalizeForMatching(
            rawPhone = rawPhone,
            rawWhatsapp = "",
            defaultCountryCode = defaultCountryCode
        )
    }

    fun validateProductUniqueness(
        candidate: ProductEntity,
        existingProducts: List<ProductEntity>,
        isDeactivatingOnly: Boolean = false
    ) {
        if (isDeactivatingOnly) return

        val others = existingProducts.filter { it.id != candidate.id }
        val normName = normalizeProductName(candidate.name)
        if (normName.isNotEmpty()) {
            val dupName = others.firstOrNull { normalizeProductName(it.name) == normName }
            if (dupName != null) {
                throw DuplicateEntityException("الصنف مسجل من قبل بنفس الاسم: ${dupName.name}")
            }
        }

        val normBarcode = normalizeCode(candidate.barcode)
        if (normBarcode.isNotEmpty()) {
            val dupBarcode = others.firstOrNull { normalizeCode(it.barcode) == normBarcode }
            if (dupBarcode != null) {
                throw DuplicateEntityException("الصنف مسجل من قبل بنفس الباركود: ${dupBarcode.name} (${candidate.barcode.trim()})")
            }
        }

        val normSku = normalizeCode(candidate.sku)
        if (normSku.isNotEmpty()) {
            val dupSku = others.firstOrNull { normalizeCode(it.sku) == normSku }
            if (dupSku != null) {
                throw DuplicateEntityException("الصنف مسجل من قبل بنفس الكود (SKU): ${dupSku.name} (${candidate.sku.trim()})")
            }
        }
    }

    fun validateCustomerPhoneUniqueness(
        candidate: CustomerEntity,
        existingCustomers: List<CustomerEntity>,
        isDeactivatingOnly: Boolean = false,
        defaultCountryCode: String = PhoneNumberFormatter.DEFAULT_COUNTRY_CODE
    ) {
        if (isDeactivatingOnly) return

        val normPhone = candidate.phoneNormalized.ifBlank {
            PhoneNumberFormatter.normalizeForMatching(candidate.phone, candidate.whatsapp, defaultCountryCode)
        }
        if (normPhone.isEmpty()) return

        val dupCustomer = existingCustomers.firstOrNull {
            val otherNorm = it.phoneNormalized.ifBlank {
                PhoneNumberFormatter.normalizeForMatching(it.phone, it.whatsapp, defaultCountryCode)
            }
            it.id != candidate.id && otherNorm == normPhone
        }
        if (dupCustomer != null) {
            throw DuplicateEntityException("العميل مسجل من قبل (${dupCustomer.name})")
        }
    }

    fun validateSupplierPhoneUniqueness(
        candidate: SupplierEntity,
        existingSuppliers: List<SupplierEntity>,
        isDeactivatingOnly: Boolean = false,
        defaultCountryCode: String = PhoneNumberFormatter.DEFAULT_COUNTRY_CODE
    ) {
        if (isDeactivatingOnly) return

        val normPhone = PhoneNumberFormatter.normalizeForMatching(
            rawPhone = candidate.phone,
            rawWhatsapp = candidate.whatsapp,
            defaultCountryCode = defaultCountryCode
        )
        if (normPhone.isEmpty()) return

        val dupSupplier = existingSuppliers.firstOrNull {
            val otherNorm = PhoneNumberFormatter.normalizeForMatching(
                rawPhone = it.phone,
                rawWhatsapp = it.whatsapp,
                defaultCountryCode = defaultCountryCode
            )
            it.id != candidate.id && otherNorm == normPhone
        }
        if (dupSupplier != null) {
            throw DuplicateEntityException("المورد مسجل من قبل (${dupSupplier.name})")
        }
    }
}
