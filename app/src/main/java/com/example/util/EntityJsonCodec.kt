package com.example.util

import com.example.data.model.AccountEntity
import com.example.data.model.AccountType
import com.example.data.model.CategoryEntity
import com.example.data.model.CustomerEntity
import com.example.data.model.CustomerType
import com.example.data.model.ItemType
import com.example.data.model.MediaAssetEntity
import com.example.data.model.MediaKind
import com.example.data.model.MediaOwnerType
import com.example.data.model.NoteColorKey
import com.example.data.model.NoteEntity
import com.example.data.model.PriceTier
import com.example.data.model.ProductEntity
import com.example.data.model.ServiceRecipeItemEntity
import com.example.data.model.StoreSettingsEntity
import com.example.data.model.SupplierEntity
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import org.json.JSONObject

/**
 * محوّل JSON موحّد للكيانات الأساسية التسعة بين النسخ الاحتياطي ([BackupHelper])
 * ومزامنة البيانات الأساسية السحابية ([com.example.cloud.SyncLocalApplier]).
 *
 * الضمانات الأمنية:
 * - لا يُصدّر [encodeUser] أبداً حقول كلمات المرور أو التشفير (pinCode, pinHash, pinSalt,
 *   mustChangePin, recovery*, biometric*) عند `includeCredentials = false` (الافتراضي والدائم للمزامنة).
 * - عند فك التشفير ([decode*]) مع تمرير [existing] و [excludedFields]، تُحفظ القيم المحلية
 *   للأعمدة المستبعدة (مثل الأرصدة والمخزون والصور وبيانات PIN المحلية) دون استبدال.
 */
object EntityJsonCodec {

    private fun JSONObject.putIfAllowed(
        key: String,
        value: Any?,
        excludedFields: Set<String>
    ) {
        if (key in excludedFields) return
        put(key, value ?: JSONObject.NULL)
    }

    private fun JSONObject.optNullableString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key).takeIf { it.isNotEmpty() }
    }

    private fun JSONObject.optNullableLong(key: String): Long? {
        if (!has(key) || isNull(key)) return null
        return optLong(key)
    }

    private fun JSONObject.optDoubleSafe(key: String, default: Double): Double {
        if (!has(key) || isNull(key)) return default
        val v = optDouble(key, default)
        return if (v.isNaN() || v.isInfinite()) default else v
    }

    // -------------------------------------------------------------------------
    // 1. Categories
    // -------------------------------------------------------------------------

    fun encodeCategory(
        c: CategoryEntity,
        excludedFields: Set<String> = emptySet()
    ): JSONObject = JSONObject().apply {
        putIfAllowed("id", c.id, excludedFields)
        putIfAllowed("name", c.name, excludedFields)
        putIfAllowed("description", c.description, excludedFields)
        putIfAllowed("parentId", c.parentId, excludedFields)
        putIfAllowed("iconName", c.iconName, excludedFields)
        putIfAllowed("createdAt", c.createdAt, excludedFields)
        putIfAllowed("updatedAt", c.updatedAt, excludedFields)
        putIfAllowed("deviceId", c.deviceId, excludedFields)
    }

    fun decodeCategory(
        obj: JSONObject,
        existing: CategoryEntity? = null,
        excludedFields: Set<String> = emptySet()
    ): CategoryEntity {
        val now = System.currentTimeMillis()
        val createdAt = if ("createdAt" in excludedFields && existing != null) {
            existing.createdAt
        } else {
            obj.optLong("createdAt", existing?.createdAt ?: now)
        }
        val updatedAt = if ("updatedAt" in excludedFields && existing != null) {
            existing.updatedAt
        } else {
            obj.optLong("updatedAt", existing?.updatedAt ?: createdAt)
        }
        val deviceId = if ("deviceId" in excludedFields) {
            existing?.deviceId
        } else {
            if (obj.has("deviceId")) obj.optNullableString("deviceId") else existing?.deviceId
        }
        return CategoryEntity(
            id = obj.getString("id"),
            name = obj.optString("name", existing?.name ?: ""),
            description = obj.optString("description", existing?.description ?: ""),
            parentId = if ("parentId" in excludedFields) existing?.parentId else obj.optNullableString("parentId"),
            iconName = obj.optString("iconName", existing?.iconName ?: "category"),
            createdAt = createdAt,
            updatedAt = updatedAt,
            deviceId = deviceId
        )
    }

    // -------------------------------------------------------------------------
    // 2. Suppliers
    // -------------------------------------------------------------------------

    fun encodeSupplier(
        s: SupplierEntity,
        excludedFields: Set<String> = emptySet()
    ): JSONObject = JSONObject().apply {
        putIfAllowed("id", s.id, excludedFields)
        putIfAllowed("name", s.name, excludedFields)
        putIfAllowed("phone", s.phone, excludedFields)
        putIfAllowed("whatsapp", s.whatsapp, excludedFields)
        putIfAllowed("email", s.email, excludedFields)
        putIfAllowed("address", s.address, excludedFields)
        putIfAllowed("notes", s.notes, excludedFields)
        putIfAllowed("balance", s.balance, excludedFields)
        putIfAllowed("isActive", s.isActive, excludedFields)
        putIfAllowed("createdAt", s.createdAt, excludedFields)
        putIfAllowed("updatedAt", s.updatedAt, excludedFields)
        putIfAllowed("deviceId", s.deviceId, excludedFields)
    }

    fun decodeSupplier(
        obj: JSONObject,
        existing: SupplierEntity? = null,
        excludedFields: Set<String> = emptySet()
    ): SupplierEntity {
        val now = System.currentTimeMillis()
        val createdAt = obj.optLong("createdAt", existing?.createdAt ?: now)
        return SupplierEntity(
            id = obj.getString("id"),
            name = obj.optString("name", existing?.name ?: ""),
            phone = obj.optString("phone", existing?.phone ?: ""),
            whatsapp = obj.optString("whatsapp", existing?.whatsapp ?: ""),
            email = obj.optString("email", existing?.email ?: ""),
            address = obj.optString("address", existing?.address ?: ""),
            notes = obj.optString("notes", existing?.notes ?: ""),
            balance = if ("balance" in excludedFields) {
                existing?.balance ?: 0.0
            } else {
                obj.optDoubleSafe("balance", existing?.balance ?: 0.0)
            },
            isActive = obj.optBoolean("isActive", existing?.isActive ?: true),
            createdAt = createdAt,
            updatedAt = obj.optLong("updatedAt", existing?.updatedAt ?: createdAt),
            deviceId = if (obj.has("deviceId")) obj.optNullableString("deviceId") else existing?.deviceId
        )
    }

    // -------------------------------------------------------------------------
    // 3. Products / Services / Materials
    // -------------------------------------------------------------------------

    fun encodeProduct(
        p: ProductEntity,
        excludedFields: Set<String> = emptySet()
    ): JSONObject = JSONObject().apply {
        putIfAllowed("id", p.id, excludedFields)
        putIfAllowed("name", p.name, excludedFields)
        putIfAllowed("sku", p.sku, excludedFields)
        putIfAllowed("barcode", p.barcode, excludedFields)
        putIfAllowed("description", p.description, excludedFields)
        putIfAllowed("categoryId", p.categoryId, excludedFields)
        putIfAllowed("brand", p.brand, excludedFields)
        putIfAllowed("buyPrice", p.buyPrice, excludedFields)
        putIfAllowed("sellPrice", p.sellPrice, excludedFields)
        putIfAllowed("wholesalePrice", p.wholesalePrice, excludedFields)
        putIfAllowed("specialPrice", p.specialPrice, excludedFields)
        putIfAllowed("minAllowedPrice", p.minAllowedPrice, excludedFields)
        putIfAllowed("minStock", p.minStock, excludedFields)
        putIfAllowed("maxStock", p.maxStock, excludedFields)
        putIfAllowed("currentStock", p.currentStock, excludedFields)
        putIfAllowed("unit", p.unit, excludedFields)
        putIfAllowed("allowDecimalQty", p.allowDecimalQty, excludedFields)
        putIfAllowed("supplierId", p.supplierId, excludedFields)
        putIfAllowed("isActive", p.isActive, excludedFields)
        putIfAllowed("hasExpiry", p.hasExpiry, excludedFields)
        putIfAllowed("expiryDate", p.expiryDate, excludedFields)
        putIfAllowed("batchNumber", p.batchNumber, excludedFields)
        putIfAllowed("imageUri", p.imageUri, excludedFields)
        putIfAllowed("itemType", p.itemType, excludedFields)
        putIfAllowed("recipeNotes", p.recipeNotes, excludedFields)
        putIfAllowed("createdAt", p.createdAt, excludedFields)
        putIfAllowed("updatedAt", p.updatedAt, excludedFields)
        putIfAllowed("deviceId", p.deviceId, excludedFields)
    }

    fun decodeProduct(
        obj: JSONObject,
        existing: ProductEntity? = null,
        excludedFields: Set<String> = emptySet()
    ): ProductEntity {
        val now = System.currentTimeMillis()
        val createdAt = obj.optLong("createdAt", existing?.createdAt ?: now)
        val resolvedUnit = obj.optString("unit", existing?.unit ?: "قطعة")
        val resolvedAllowDecimalQty = if (obj.has("allowDecimalQty") && !obj.isNull("allowDecimalQty")) {
            obj.optBoolean("allowDecimalQty", existing?.allowDecimalQty ?: UnitPolicy.allowsDecimal(resolvedUnit))
        } else {
            existing?.allowDecimalQty ?: UnitPolicy.allowsDecimal(resolvedUnit)
        }
        return ProductEntity(
            id = obj.getString("id"),
            name = obj.optString("name", existing?.name ?: ""),
            sku = obj.optString("sku", existing?.sku ?: ""),
            barcode = obj.optString("barcode", existing?.barcode ?: ""),
            description = obj.optString("description", existing?.description ?: ""),
            categoryId = if ("categoryId" in excludedFields) existing?.categoryId else obj.optNullableString("categoryId"),
            brand = obj.optString("brand", existing?.brand ?: ""),
            buyPrice = obj.optDoubleSafe("buyPrice", existing?.buyPrice ?: 0.0),
            sellPrice = obj.optDoubleSafe("sellPrice", existing?.sellPrice ?: 0.0),
            wholesalePrice = obj.optDoubleSafe("wholesalePrice", existing?.wholesalePrice ?: 0.0),
            specialPrice = obj.optDoubleSafe("specialPrice", existing?.specialPrice ?: 0.0),
            minAllowedPrice = obj.optDoubleSafe("minAllowedPrice", existing?.minAllowedPrice ?: 0.0),
            minStock = obj.optDoubleSafe("minStock", existing?.minStock ?: 5.0),
            maxStock = obj.optDoubleSafe("maxStock", existing?.maxStock ?: 1000.0),
            currentStock = if ("currentStock" in excludedFields) {
                existing?.currentStock ?: 0.0
            } else {
                obj.optDoubleSafe("currentStock", existing?.currentStock ?: 0.0)
            },
            unit = resolvedUnit,
            allowDecimalQty = resolvedAllowDecimalQty,
            supplierId = if ("supplierId" in excludedFields) existing?.supplierId else obj.optNullableString("supplierId"),
            isActive = obj.optBoolean("isActive", existing?.isActive ?: true),
            hasExpiry = obj.optBoolean("hasExpiry", existing?.hasExpiry ?: false),
            expiryDate = obj.optNullableLong("expiryDate"),
            batchNumber = obj.optString("batchNumber", existing?.batchNumber ?: ""),
            imageUri = if ("imageUri" in excludedFields) {
                existing?.imageUri
            } else {
                obj.optNullableString("imageUri")
            },
            itemType = obj.optString("itemType", existing?.itemType ?: ItemType.PRODUCT.name),
            recipeNotes = obj.optString("recipeNotes", existing?.recipeNotes ?: ""),
            createdAt = createdAt,
            updatedAt = obj.optLong("updatedAt", existing?.updatedAt ?: createdAt),
            deviceId = if (obj.has("deviceId")) obj.optNullableString("deviceId") else existing?.deviceId
        )
    }

    // -------------------------------------------------------------------------
    // 4. Service Recipe Items
    // -------------------------------------------------------------------------

    fun encodeServiceRecipeItem(
        sr: ServiceRecipeItemEntity,
        excludedFields: Set<String> = emptySet()
    ): JSONObject = JSONObject().apply {
        putIfAllowed("id", sr.id, excludedFields)
        putIfAllowed("serviceId", sr.serviceId, excludedFields)
        putIfAllowed("materialId", sr.materialId, excludedFields)
        putIfAllowed("materialName", sr.materialName, excludedFields)
        putIfAllowed("quantityPerUnit", sr.quantityPerUnit, excludedFields)
        putIfAllowed("unit", sr.unit, excludedFields)
        putIfAllowed("updatedAt", sr.updatedAt, excludedFields)
        putIfAllowed("deviceId", sr.deviceId, excludedFields)
    }

    fun decodeServiceRecipeItem(
        obj: JSONObject,
        existing: ServiceRecipeItemEntity? = null,
        excludedFields: Set<String> = emptySet()
    ): ServiceRecipeItemEntity {
        val now = System.currentTimeMillis()
        return ServiceRecipeItemEntity(
            id = obj.getString("id"),
            serviceId = obj.optString("serviceId", existing?.serviceId ?: ""),
            materialId = obj.optString("materialId", existing?.materialId ?: ""),
            materialName = obj.optString("materialName", existing?.materialName ?: ""),
            quantityPerUnit = obj.optDoubleSafe("quantityPerUnit", existing?.quantityPerUnit ?: 1.0),
            unit = obj.optString("unit", existing?.unit ?: ""),
            updatedAt = obj.optLong("updatedAt", existing?.updatedAt ?: now),
            deviceId = if (obj.has("deviceId")) obj.optNullableString("deviceId") else existing?.deviceId
        )
    }

    // -------------------------------------------------------------------------
    // 5. Customers
    // -------------------------------------------------------------------------

    fun encodeCustomer(
        c: CustomerEntity,
        excludedFields: Set<String> = emptySet()
    ): JSONObject = JSONObject().apply {
        putIfAllowed("id", c.id, excludedFields)
        putIfAllowed("name", c.name, excludedFields)
        putIfAllowed("phone", c.phone, excludedFields)
        putIfAllowed("whatsapp", c.whatsapp, excludedFields)
        putIfAllowed("email", c.email, excludedFields)
        putIfAllowed("address", c.address, excludedFields)
        putIfAllowed("notes", c.notes, excludedFields)
        putIfAllowed("balance", c.balance, excludedFields)
        putIfAllowed("creditLimit", c.creditLimit, excludedFields)
        putIfAllowed("creditDays", c.creditDays, excludedFields)
        putIfAllowed("isUnreliable", c.isUnreliable, excludedFields)
        putIfAllowed("unreliableReason", c.unreliableReason, excludedFields)
        putIfAllowed("customerType", c.customerType, excludedFields)
        putIfAllowed("defaultPriceTier", c.defaultPriceTier, excludedFields)
        putIfAllowed("defaultDiscountPercent", c.defaultDiscountPercent, excludedFields)
        putIfAllowed("isActive", c.isActive, excludedFields)
        putIfAllowed("createdAt", c.createdAt, excludedFields)
        putIfAllowed("updatedAt", c.updatedAt, excludedFields)
        putIfAllowed("deviceId", c.deviceId, excludedFields)
    }

    fun decodeCustomer(
        obj: JSONObject,
        existing: CustomerEntity? = null,
        excludedFields: Set<String> = emptySet()
    ): CustomerEntity {
        val now = System.currentTimeMillis()
        val createdAt = obj.optLong("createdAt", existing?.createdAt ?: now)
        val rawCustomerType = if (obj.has("customerType")) {
            obj.optString("customerType", CustomerType.RETAIL.name)
        } else {
            existing?.customerType ?: CustomerType.RETAIL.name
        }
        val customerType = CustomerType.normalize(rawCustomerType)
        val rawTier = if (obj.has("defaultPriceTier")) {
            obj.optString("defaultPriceTier", CustomerType.defaultPriceTierFor(customerType).name)
        } else {
            existing?.defaultPriceTier ?: CustomerType.defaultPriceTierFor(customerType).name
        }
        val defaultPriceTier = PriceTier.normalize(rawTier)
        val defaultDiscountPercent = if (obj.has("defaultDiscountPercent")) {
            obj.optDoubleSafe("defaultDiscountPercent", existing?.defaultDiscountPercent ?: 0.0)
                .coerceIn(0.0, 100.0)
        } else {
            existing?.defaultDiscountPercent ?: 0.0
        }
        return CustomerEntity(
            id = obj.getString("id"),
            name = obj.optString("name", existing?.name ?: ""),
            phone = obj.optString("phone", existing?.phone ?: ""),
            whatsapp = obj.optString("whatsapp", existing?.whatsapp ?: ""),
            email = obj.optString("email", existing?.email ?: ""),
            address = obj.optString("address", existing?.address ?: ""),
            notes = obj.optString("notes", existing?.notes ?: ""),
            balance = if ("balance" in excludedFields) {
                existing?.balance ?: 0.0
            } else {
                obj.optDoubleSafe("balance", existing?.balance ?: 0.0)
            },
            creditLimit = obj.optDoubleSafe("creditLimit", existing?.creditLimit ?: 0.0),
            creditDays = obj.optInt("creditDays", existing?.creditDays ?: 0).coerceAtLeast(0),
            isUnreliable = obj.optBoolean("isUnreliable", existing?.isUnreliable ?: false),
            unreliableReason = obj.optString("unreliableReason", existing?.unreliableReason ?: ""),
            customerType = customerType,
            defaultPriceTier = defaultPriceTier,
            defaultDiscountPercent = defaultDiscountPercent,
            isActive = obj.optBoolean("isActive", existing?.isActive ?: true),
            createdAt = createdAt,
            updatedAt = obj.optLong("updatedAt", existing?.updatedAt ?: createdAt),
            deviceId = if (obj.has("deviceId")) obj.optNullableString("deviceId") else existing?.deviceId
        )
    }

    // -------------------------------------------------------------------------
    // 6. Accounts
    // -------------------------------------------------------------------------

    fun encodeAccount(
        a: AccountEntity,
        excludedFields: Set<String> = emptySet()
    ): JSONObject = JSONObject().apply {
        putIfAllowed("id", a.id, excludedFields)
        putIfAllowed("name", a.name, excludedFields)
        putIfAllowed("type", a.type, excludedFields)
        putIfAllowed("balance", a.balance, excludedFields)
        putIfAllowed("accountNumber", a.accountNumber, excludedFields)
        putIfAllowed("notes", a.notes, excludedFields)
        putIfAllowed("isDefault", a.isDefault, excludedFields)
        putIfAllowed("createdAt", a.createdAt, excludedFields)
        putIfAllowed("updatedAt", a.updatedAt, excludedFields)
        putIfAllowed("deviceId", a.deviceId, excludedFields)
    }

    fun decodeAccount(
        obj: JSONObject,
        existing: AccountEntity? = null,
        excludedFields: Set<String> = emptySet()
    ): AccountEntity {
        val now = System.currentTimeMillis()
        val createdAt = obj.optLong("createdAt", existing?.createdAt ?: now)
        return AccountEntity(
            id = obj.getString("id"),
            name = obj.optString("name", existing?.name ?: ""),
            type = obj.optString("type", existing?.type ?: AccountType.CASH_DRAWER.name),
            balance = if ("balance" in excludedFields) {
                existing?.balance ?: 0.0
            } else {
                obj.optDoubleSafe("balance", existing?.balance ?: 0.0)
            },
            accountNumber = obj.optString("accountNumber", existing?.accountNumber ?: ""),
            notes = obj.optString("notes", existing?.notes ?: ""),
            isDefault = obj.optBoolean("isDefault", existing?.isDefault ?: false),
            createdAt = createdAt,
            updatedAt = obj.optLong("updatedAt", existing?.updatedAt ?: createdAt),
            deviceId = if (obj.has("deviceId")) obj.optNullableString("deviceId") else existing?.deviceId
        )
    }

    // -------------------------------------------------------------------------
    // 7. Users
    // - BackupHelper (includeCredentials = false) NEVER exports any PIN fields.
    // - Encrypted Drive sync (AES-256-GCM) syncs ONLY PBKDF2 pinHash, pinSalt,
    //   and mustChangePin; NEVER plaintext pinCode, lockouts, biometrics, or patternHash.
    // -------------------------------------------------------------------------

    /** الحقول المحظور تصديرها في النسخ الاحتياطية (JSON/ملف) — تبقى النسخ خالية تماماً من بيانات الدخول. */
    val USER_SENSITIVE_FIELDS: Set<String> = setOf(
        "pinCode",
        "pinHash",
        "pinSalt",
        "mustChangePin",
        "failedAttempts",
        "lockedUntil",
        "lastLoginAt",
        "recoveryQuestion",
        "recoveryAnswer",
        "recoveryHash",
        "recoverySalt",
        "biometricEnabled",
        "biometricKey",
        "patternHash"
    )

    /** الحقول المحظور مزامنتها على جدول `users` حتى داخل القناة المشفّرة (محلية للجهاز فقط). */
    val USER_SYNC_EXCLUDED_FIELDS: Set<String> = setOf(
        "pinCode",
        "failedAttempts",
        "lockedUntil",
        "lastLoginAt",
        "recoveryQuestion",
        "recoveryAnswer",
        "recoveryHash",
        "recoverySalt",
        "biometricEnabled",
        "biometricKey",
        "patternHash"
    )

    fun encodeUser(
        u: UserEntity,
        includeCredentials: Boolean = false,
        excludedFields: Set<String> = emptySet()
    ): JSONObject {
        // النسخ الاحتياطية (includeCredentials = false) لا تُصدّر أبداً بيانات PIN أو الاسترداد أو البصمة
        val effectiveExcluded = if (includeCredentials) {
            excludedFields
        } else {
            excludedFields + USER_SENSITIVE_FIELDS
        }
        return JSONObject().apply {
            putIfAllowed("id", u.id, effectiveExcluded)
            putIfAllowed("username", u.username, effectiveExcluded)
            if (includeCredentials) {
                putIfAllowed("pinCode", u.pinCode, effectiveExcluded)
                putIfAllowed("pinHash", u.pinHash, effectiveExcluded)
                putIfAllowed("pinSalt", u.pinSalt, effectiveExcluded)
                putIfAllowed("mustChangePin", u.mustChangePin, effectiveExcluded)
            }
            putIfAllowed("fullName", u.fullName, effectiveExcluded)
            putIfAllowed("role", u.role, effectiveExcluded)
            putIfAllowed("permissions", u.permissions, effectiveExcluded)
            putIfAllowed("isActive", u.isActive, effectiveExcluded)
            putIfAllowed("createdAt", u.createdAt, effectiveExcluded)
            putIfAllowed("updatedAt", u.updatedAt, effectiveExcluded)
            putIfAllowed("deviceId", u.deviceId, effectiveExcluded)
        }
    }

    /**
     * ترميز مستخدم للمزامنة المشفّرة (AES-256-GCM) بين الأجهزة المتساوية:
     * يضمّن حقول المستخدم + `pinHash`, `pinSalt`, `mustChangePin` (PBKDF2)، ولا يضمّن أبداً
     * `pinCode` النصي أو عدّادات القفل أو البصمة أو النقش أو أسئلة الاسترداد.
     */
    fun encodeUserForEncryptedSync(u: UserEntity): JSONObject = JSONObject().apply {
        put("id", u.id)
        put("username", u.username)
        put("fullName", u.fullName)
        put("role", u.role)
        put("permissions", u.permissions)
        put("isActive", u.isActive)
        put("createdAt", u.createdAt)
        put("pinHash", u.pinHash)
        put("pinSalt", u.pinSalt)
        put("mustChangePin", u.mustChangePin)
        put("updatedAt", u.updatedAt)
        put("deviceId", u.deviceId ?: JSONObject.NULL)
    }

    /**
     * فك ترميز مستخدم قادم من المزامنة المشفّرة بين الأجهزة المتساوية:
     * يطبّق كل حقول المستخدم + `pinHash`/`pinSalt`/`mustChangePin` (ويُبقي `pinCode = ""` دائماً).
     */
    fun decodeUserForEncryptedSync(
        obj: JSONObject,
        existing: UserEntity? = null,
        overrideDeviceId: String? = null
    ): UserEntity {
        val now = System.currentTimeMillis()
        val incomingHash = obj.optString("pinHash", "")
        val incomingSalt = obj.optString("pinSalt", "")

        val resolvedDeviceId = when {
            overrideDeviceId != null -> overrideDeviceId
            obj.has("deviceId") -> obj.optNullableString("deviceId")
            else -> existing?.deviceId
        }

        val createdAt = obj.optLong("createdAt", existing?.createdAt ?: now)
        val resolvedHash = if (obj.has("pinHash") && obj.has("pinSalt")) {
            incomingHash
        } else {
            existing?.pinHash ?: ""
        }
        val resolvedSalt = if (obj.has("pinHash") && obj.has("pinSalt")) {
            incomingSalt
        } else {
            existing?.pinSalt ?: ""
        }
        val resolvedMustChange = if (obj.has("mustChangePin")) {
            obj.optBoolean("mustChangePin", false)
        } else {
            existing?.mustChangePin ?: false
        }

        return UserEntity(
            id = obj.getString("id"),
            username = obj.optString("username", existing?.username ?: ""),
            pinCode = "", // Never accept plaintext PIN from sync
            pinHash = resolvedHash,
            pinSalt = resolvedSalt,
            mustChangePin = resolvedMustChange,
            fullName = obj.optString("fullName", existing?.fullName ?: ""),
            role = obj.optString("role", existing?.role ?: UserRole.CUSTOM.name),
            permissions = obj.optString("permissions", existing?.permissions ?: ""),
            isActive = obj.optBoolean("isActive", existing?.isActive ?: true),
            createdAt = createdAt,
            updatedAt = obj.optLong("updatedAt", existing?.updatedAt ?: createdAt),
            deviceId = resolvedDeviceId
        )
    }

    /**
     * فك ترميز مستخدم للنسخ الاحتياطي ([BackupHelper]): يحافظ على بيانات PIN المحلية دون استبدالها من النسخة.
     */
    fun decodeUserForSync(
        obj: JSONObject,
        existing: UserEntity? = null,
        excludedFields: Set<String> = USER_SENSITIVE_FIELDS,
        overrideDeviceId: String? = null
    ): UserEntity {
        val now = System.currentTimeMillis()
        val createdAt = obj.optLong("createdAt", existing?.createdAt ?: now)
        val effectiveExcluded = excludedFields + USER_SENSITIVE_FIELDS

        val pinCode = existing?.pinCode ?: ""
        val pinHash = existing?.pinHash ?: ""
        val pinSalt = existing?.pinSalt ?: ""
        val mustChangePin = if (existing != null) existing.mustChangePin else true

        val resolvedDeviceId = when {
            overrideDeviceId != null -> overrideDeviceId
            "deviceId" in effectiveExcluded -> existing?.deviceId
            obj.has("deviceId") -> obj.optNullableString("deviceId")
            else -> existing?.deviceId
        }

        return UserEntity(
            id = obj.getString("id"),
            username = obj.optString("username", existing?.username ?: ""),
            pinCode = pinCode,
            pinHash = pinHash,
            pinSalt = pinSalt,
            mustChangePin = mustChangePin,
            fullName = obj.optString("fullName", existing?.fullName ?: ""),
            role = obj.optString("role", existing?.role ?: UserRole.CUSTOM.name),
            permissions = obj.optString("permissions", existing?.permissions ?: ""),
            isActive = obj.optBoolean("isActive", existing?.isActive ?: true),
            createdAt = createdAt,
            updatedAt = obj.optLong("updatedAt", existing?.updatedAt ?: createdAt),
            deviceId = resolvedDeviceId
        )
    }

    // -------------------------------------------------------------------------
    // 8. Store Settings
    // -------------------------------------------------------------------------

    fun encodeStoreSettings(
        s: StoreSettingsEntity,
        excludedFields: Set<String> = emptySet()
    ): JSONObject = JSONObject().apply {
        putIfAllowed("id", s.id, excludedFields)
        putIfAllowed("storeName", s.storeName, excludedFields)
        putIfAllowed("phone", s.phone, excludedFields)
        putIfAllowed("whatsapp", s.whatsapp, excludedFields)
        putIfAllowed("email", s.email, excludedFields)
        putIfAllowed("address", s.address, excludedFields)
        putIfAllowed("taxNumber", s.taxNumber, excludedFields)
        putIfAllowed("commercialRegistration", s.commercialRegistration, excludedFields)
        putIfAllowed("currencySymbol", s.currencySymbol, excludedFields)
        putIfAllowed("currencyCode", s.currencyCode, excludedFields)
        putIfAllowed("invoicePrefix", s.invoicePrefix, excludedFields)
        putIfAllowed("invoiceFooterNotes", s.invoiceFooterNotes, excludedFields)
        putIfAllowed("showLogo", s.showLogo, excludedFields)
        putIfAllowed("showTax", s.showTax, excludedFields)
        putIfAllowed("defaultTaxPercent", s.defaultTaxPercent, excludedFields)
        putIfAllowed("allowNegativeStock", s.allowNegativeStock, excludedFields)
        putIfAllowed("allowSellingReservedStock", s.allowSellingReservedStock, excludedFields)
        putIfAllowed("requirePinOnLaunch", s.requirePinOnLaunch, excludedFields)
        putIfAllowed("defaultCountryCode", s.defaultCountryCode, excludedFields)
        putIfAllowed("activeUserId", s.activeUserId, excludedFields)
        putIfAllowed("sampleDataLoaded", s.sampleDataLoaded, excludedFields)
        putIfAllowed("inactivityLockMinutes", s.inactivityLockMinutes, excludedFields)
        putIfAllowed("fontSizeScale", s.fontSizeScale, excludedFields)
        putIfAllowed("appThemeMode", s.appThemeMode, excludedFields)
        putIfAllowed("invoicePaperSize", s.invoicePaperSize, excludedFields)
        putIfAllowed("invoiceTitle", s.invoiceTitle, excludedFields)
        putIfAllowed("invoiceHeaderNotes", s.invoiceHeaderNotes, excludedFields)
        putIfAllowed("invoiceTerms", s.invoiceTerms, excludedFields)
        putIfAllowed("showInvoiceTerms", s.showInvoiceTerms, excludedFields)
        putIfAllowed("invoiceLogoBase64", s.invoiceLogoBase64, excludedFields)
        putIfAllowed("logoThreshold", s.logoThreshold, excludedFields)
        putIfAllowed("invoiceQrMode", s.invoiceQrMode, excludedFields)
        putIfAllowed("invoiceQrValue", s.invoiceQrValue, excludedFields)
        putIfAllowed("invoiceQrCaption", s.invoiceQrCaption, excludedFields)
        putIfAllowed("invoiceAccentColor", s.invoiceAccentColor, excludedFields)
        putIfAllowed("showCashierName", s.showCashierName, excludedFields)
        putIfAllowed("showPartyDetails", s.showPartyDetails, excludedFields)
        putIfAllowed("showItemCodes", s.showItemCodes, excludedFields)
        putIfAllowed("showInvoiceBarcode", s.showInvoiceBarcode, excludedFields)
        putIfAllowed("showReprintLabel", s.showReprintLabel, excludedFields)
        putIfAllowed("printFontScale", s.printFontScale, excludedFields)
        putIfAllowed("showStoreAddress", s.showStoreAddress, excludedFields)
        putIfAllowed("showStorePhone", s.showStorePhone, excludedFields)
        putIfAllowed("showTaxNumber", s.showTaxNumber, excludedFields)
        putIfAllowed("showCommercialReg", s.showCommercialReg, excludedFields)
        putIfAllowed("shippingCompaniesJson", s.shippingCompaniesJson, excludedFields)
        putIfAllowed("waybillPaperSize", s.waybillPaperSize, excludedFields)
        putIfAllowed("waybillShowLogo", s.waybillShowLogo, excludedFields)
        putIfAllowed("waybillFooterNote", s.waybillFooterNote, excludedFields)
        putIfAllowed("whatsappShippingTemplate", s.whatsappShippingTemplate, excludedFields)
        putIfAllowed("whatsappPaymentReminderTemplate", s.whatsappPaymentReminderTemplate, excludedFields)
        putIfAllowed("mediaEnabled", s.mediaEnabled, excludedFields)
        putIfAllowed("updatedAt", s.updatedAt, excludedFields)
        putIfAllowed("deviceId", s.deviceId, excludedFields)
    }

    fun decodeStoreSettings(
        obj: JSONObject,
        existing: StoreSettingsEntity? = null,
        excludedFields: Set<String> = emptySet()
    ): StoreSettingsEntity {
        val defaults = StoreSettingsEntity()
        fun str(key: String, def: String, ex: String?): String =
            if (key in excludedFields && ex != null) ex else obj.optString(key, def)
        fun bool(key: String, def: Boolean, ex: Boolean?): Boolean =
            if (key in excludedFields && ex != null) ex else obj.optBoolean(key, def)
        fun intVal(key: String, def: Int, ex: Int?): Int =
            if (key in excludedFields && ex != null) ex else obj.optInt(key, def)
        fun dbl(key: String, def: Double, ex: Double?): Double =
            if (key in excludedFields && ex != null) ex else obj.optDoubleSafe(key, def)

        return StoreSettingsEntity(
            id = 1,
            storeName = str("storeName", defaults.storeName, existing?.storeName),
            phone = str("phone", defaults.phone, existing?.phone),
            whatsapp = str("whatsapp", defaults.whatsapp, existing?.whatsapp),
            email = str("email", defaults.email, existing?.email),
            address = str("address", defaults.address, existing?.address),
            taxNumber = str("taxNumber", defaults.taxNumber, existing?.taxNumber),
            commercialRegistration = str("commercialRegistration", defaults.commercialRegistration, existing?.commercialRegistration),
            currencySymbol = str("currencySymbol", defaults.currencySymbol, existing?.currencySymbol),
            currencyCode = str("currencyCode", defaults.currencyCode, existing?.currencyCode),
            invoicePrefix = str("invoicePrefix", defaults.invoicePrefix, existing?.invoicePrefix),
            invoiceFooterNotes = str("invoiceFooterNotes", defaults.invoiceFooterNotes, existing?.invoiceFooterNotes),
            showLogo = bool("showLogo", defaults.showLogo, existing?.showLogo),
            showTax = bool("showTax", defaults.showTax, existing?.showTax),
            defaultTaxPercent = dbl("defaultTaxPercent", defaults.defaultTaxPercent, existing?.defaultTaxPercent),
            allowNegativeStock = bool("allowNegativeStock", defaults.allowNegativeStock, existing?.allowNegativeStock),
            allowSellingReservedStock = bool("allowSellingReservedStock", defaults.allowSellingReservedStock, existing?.allowSellingReservedStock),
            requirePinOnLaunch = bool("requirePinOnLaunch", defaults.requirePinOnLaunch, existing?.requirePinOnLaunch),
            defaultCountryCode = str("defaultCountryCode", defaults.defaultCountryCode, existing?.defaultCountryCode),
            activeUserId = if ("activeUserId" in excludedFields) {
                existing?.activeUserId
            } else {
                if (obj.has("activeUserId")) obj.optNullableString("activeUserId") else existing?.activeUserId
            },
            sampleDataLoaded = bool("sampleDataLoaded", defaults.sampleDataLoaded, existing?.sampleDataLoaded),
            inactivityLockMinutes = intVal("inactivityLockMinutes", defaults.inactivityLockMinutes, existing?.inactivityLockMinutes),
            fontSizeScale = str("fontSizeScale", defaults.fontSizeScale, existing?.fontSizeScale),
            appThemeMode = str("appThemeMode", defaults.appThemeMode, existing?.appThemeMode),
            invoicePaperSize = str("invoicePaperSize", defaults.invoicePaperSize, existing?.invoicePaperSize),
            invoiceTitle = str("invoiceTitle", defaults.invoiceTitle, existing?.invoiceTitle),
            invoiceHeaderNotes = str("invoiceHeaderNotes", defaults.invoiceHeaderNotes, existing?.invoiceHeaderNotes),
            invoiceTerms = str("invoiceTerms", defaults.invoiceTerms, existing?.invoiceTerms),
            showInvoiceTerms = bool("showInvoiceTerms", defaults.showInvoiceTerms, existing?.showInvoiceTerms),
            invoiceLogoBase64 = str("invoiceLogoBase64", defaults.invoiceLogoBase64, existing?.invoiceLogoBase64),
            logoThreshold = intVal("logoThreshold", defaults.logoThreshold, existing?.logoThreshold),
            invoiceQrMode = str("invoiceQrMode", defaults.invoiceQrMode, existing?.invoiceQrMode),
            invoiceQrValue = str("invoiceQrValue", defaults.invoiceQrValue, existing?.invoiceQrValue),
            invoiceQrCaption = str("invoiceQrCaption", defaults.invoiceQrCaption, existing?.invoiceQrCaption),
            invoiceAccentColor = str("invoiceAccentColor", defaults.invoiceAccentColor, existing?.invoiceAccentColor),
            showCashierName = bool("showCashierName", defaults.showCashierName, existing?.showCashierName),
            showPartyDetails = bool("showPartyDetails", defaults.showPartyDetails, existing?.showPartyDetails),
            showItemCodes = bool("showItemCodes", defaults.showItemCodes, existing?.showItemCodes),
            showInvoiceBarcode = bool("showInvoiceBarcode", defaults.showInvoiceBarcode, existing?.showInvoiceBarcode),
            showReprintLabel = bool("showReprintLabel", defaults.showReprintLabel, existing?.showReprintLabel),
            printFontScale = str("printFontScale", defaults.printFontScale, existing?.printFontScale),
            showStoreAddress = bool("showStoreAddress", defaults.showStoreAddress, existing?.showStoreAddress),
            showStorePhone = bool("showStorePhone", defaults.showStorePhone, existing?.showStorePhone),
            showTaxNumber = bool("showTaxNumber", defaults.showTaxNumber, existing?.showTaxNumber),
            showCommercialReg = bool("showCommercialReg", defaults.showCommercialReg, existing?.showCommercialReg),
            shippingCompaniesJson = str("shippingCompaniesJson", defaults.shippingCompaniesJson, existing?.shippingCompaniesJson),
            waybillPaperSize = str("waybillPaperSize", defaults.waybillPaperSize, existing?.waybillPaperSize),
            waybillShowLogo = bool("waybillShowLogo", defaults.waybillShowLogo, existing?.waybillShowLogo),
            waybillFooterNote = str("waybillFooterNote", defaults.waybillFooterNote, existing?.waybillFooterNote),
            whatsappShippingTemplate = str("whatsappShippingTemplate", defaults.whatsappShippingTemplate, existing?.whatsappShippingTemplate),
            whatsappPaymentReminderTemplate = str("whatsappPaymentReminderTemplate", defaults.whatsappPaymentReminderTemplate, existing?.whatsappPaymentReminderTemplate),
            mediaEnabled = bool("mediaEnabled", defaults.mediaEnabled, existing?.mediaEnabled),
            updatedAt = if ("updatedAt" in excludedFields && existing != null) existing.updatedAt else obj.optLong("updatedAt", existing?.updatedAt ?: defaults.updatedAt),
            deviceId = if ("deviceId" in excludedFields) existing?.deviceId else if (obj.has("deviceId")) obj.optNullableString("deviceId") else existing?.deviceId
        )
    }

    // -------------------------------------------------------------------------
    // 9. Notes
    // -------------------------------------------------------------------------

    fun encodeNote(
        n: NoteEntity,
        excludedFields: Set<String> = emptySet()
    ): JSONObject = JSONObject().apply {
        putIfAllowed("id", n.id, excludedFields)
        putIfAllowed("title", n.title, excludedFields)
        putIfAllowed("content", n.content, excludedFields)
        putIfAllowed("colorKey", n.colorKey, excludedFields)
        putIfAllowed("isPinned", n.isPinned, excludedFields)
        putIfAllowed("isArchived", n.isArchived, excludedFields)
        putIfAllowed("isChecklist", n.isChecklist, excludedFields)
        putIfAllowed("checklistJson", n.checklistJson, excludedFields)
        putIfAllowed("ownerUserId", n.ownerUserId, excludedFields)
        putIfAllowed("ownerName", n.ownerName, excludedFields)
        putIfAllowed("isShared", n.isShared, excludedFields)
        putIfAllowed("reminderAt", n.reminderAt, excludedFields)
        putIfAllowed("createdAt", n.createdAt, excludedFields)
        putIfAllowed("updatedAt", n.updatedAt, excludedFields)
        putIfAllowed("deletedAt", n.deletedAt, excludedFields)
        putIfAllowed("deviceId", n.deviceId, excludedFields)
    }

    fun decodeNote(
        obj: JSONObject,
        existing: NoteEntity? = null,
        excludedFields: Set<String> = emptySet()
    ): NoteEntity {
        val now = System.currentTimeMillis()
        val createdAt = obj.optLong("createdAt", existing?.createdAt ?: now)
        return NoteEntity(
            id = obj.getString("id"),
            title = obj.optString("title", existing?.title ?: ""),
            content = obj.optString("content", existing?.content ?: ""),
            colorKey = obj.optString("colorKey", existing?.colorKey ?: NoteColorKey.DEFAULT.name),
            isPinned = obj.optBoolean("isPinned", existing?.isPinned ?: false),
            isArchived = obj.optBoolean("isArchived", existing?.isArchived ?: false),
            isChecklist = obj.optBoolean("isChecklist", existing?.isChecklist ?: false),
            checklistJson = obj.optString("checklistJson", existing?.checklistJson ?: "[]"),
            ownerUserId = obj.optString("ownerUserId", existing?.ownerUserId ?: ""),
            ownerName = obj.optString("ownerName", existing?.ownerName ?: ""),
            isShared = obj.optBoolean("isShared", existing?.isShared ?: false),
            reminderAt = if (obj.has("reminderAt")) obj.optNullableLong("reminderAt") else existing?.reminderAt,
            createdAt = createdAt,
            updatedAt = obj.optLong("updatedAt", existing?.updatedAt ?: createdAt),
            deletedAt = if (obj.has("deletedAt")) obj.optNullableLong("deletedAt") else existing?.deletedAt,
            deviceId = if (obj.has("deviceId")) obj.optNullableString("deviceId") else existing?.deviceId
        )
    }

    // -------------------------------------------------------------------------
    // 10. Media Assets (metadata ONLY — zero bytes, zero local paths)
    // -------------------------------------------------------------------------

    fun encodeMediaAsset(
        m: MediaAssetEntity,
        excludedFields: Set<String> = emptySet()
    ): JSONObject = JSONObject().apply {
        putIfAllowed("id", m.id, excludedFields)
        putIfAllowed("ownerType", m.ownerType, excludedFields)
        putIfAllowed("ownerId", m.ownerId, excludedFields)
        putIfAllowed("kind", m.kind, excludedFields)
        putIfAllowed("sortOrder", m.sortOrder, excludedFields)
        putIfAllowed("isPrimary", m.isPrimary, excludedFields)
        putIfAllowed("mime", m.mime, excludedFields)
        putIfAllowed("sizeBytes", m.sizeBytes, excludedFields)
        putIfAllowed("width", m.width, excludedFields)
        putIfAllowed("height", m.height, excludedFields)
        putIfAllowed("pageCount", m.pageCount, excludedFields)
        putIfAllowed("contentHash", m.contentHash, excludedFields)
        putIfAllowed("thumbHash", m.thumbHash, excludedFields)
        putIfAllowed("displayName", m.displayName, excludedFields)
        putIfAllowed("createdAt", m.createdAt, excludedFields)
        putIfAllowed("createdBy", m.createdBy, excludedFields)
        putIfAllowed("updatedAt", m.updatedAt, excludedFields)
        putIfAllowed("deleted", m.deleted, excludedFields)
        putIfAllowed("deviceId", m.deviceId, excludedFields)
    }

    fun decodeMediaAsset(
        obj: JSONObject,
        existing: MediaAssetEntity? = null,
        excludedFields: Set<String> = emptySet()
    ): MediaAssetEntity {
        val now = System.currentTimeMillis()
        val createdAt = obj.optLong("createdAt", existing?.createdAt ?: now)
        return MediaAssetEntity(
            id = obj.getString("id"),
            ownerType = obj.optString("ownerType", existing?.ownerType ?: MediaOwnerType.PRODUCT.name),
            ownerId = obj.optString("ownerId", existing?.ownerId ?: ""),
            kind = obj.optString("kind", existing?.kind ?: MediaKind.IMAGE.name),
            sortOrder = obj.optInt("sortOrder", existing?.sortOrder ?: 0),
            isPrimary = obj.optBoolean("isPrimary", existing?.isPrimary ?: false),
            mime = obj.optString("mime", existing?.mime ?: "image/jpeg"),
            sizeBytes = obj.optLong("sizeBytes", existing?.sizeBytes ?: 0L),
            width = obj.optInt("width", existing?.width ?: 0),
            height = obj.optInt("height", existing?.height ?: 0),
            pageCount = obj.optInt("pageCount", existing?.pageCount ?: 1).coerceAtLeast(1),
            contentHash = obj.optString("contentHash", existing?.contentHash ?: ""),
            thumbHash = obj.optString("thumbHash", existing?.thumbHash ?: ""),
            displayName = obj.optString("displayName", existing?.displayName ?: ""),
            createdAt = createdAt,
            createdBy = obj.optString("createdBy", existing?.createdBy ?: ""),
            updatedAt = obj.optLong("updatedAt", existing?.updatedAt ?: createdAt),
            deleted = obj.optBoolean("deleted", existing?.deleted ?: false),
            deviceId = if (obj.has("deviceId")) obj.optNullableString("deviceId") else existing?.deviceId
        )
    }
}
