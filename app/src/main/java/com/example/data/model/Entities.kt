package com.example.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey
import java.util.UUID

/**
 * Roles & Permissions
 */
enum class UserRole {
    ADMIN,
    SALES,
    WAREHOUSE,
    ACCOUNTANT,
    CUSTOM;

    fun getArabicName(): String = when (this) {
        ADMIN -> "مدير النظام"
        SALES -> "مسؤول مبيعات"
        WAREHOUSE -> "مسؤول مستودع"
        ACCOUNTANT -> "محاسب"
        CUSTOM -> "مخصص"
    }

    companion object {
        fun fromString(role: String): UserRole {
            return values().firstOrNull { it.name.equals(role, ignoreCase = true) } ?: CUSTOM
        }

        fun getArabicNameFor(role: String): String {
            return fromString(role).getArabicName()
        }
    }
}

object Permissions {
    // POS & Sales (المبيعات ونقاط البيع)
    const val POS_SELL = "POS_SELL"
    const val POS_DISCOUNT = "POS_DISCOUNT"
    const val POS_PRICE_TIER = "POS_PRICE_TIER"
    const val POS_BELOW_MIN_PRICE = "POS_BELOW_MIN_PRICE"
    const val SALES_VIEW_ALL = "SALES_VIEW_ALL"
    const val SALES_VOID = "SALES_VOID"
    const val SALES_RETURN = "SALES_RETURN"
    const val ORDERS_MANAGE = "ORDERS_MANAGE"

    // Products & Inventory (المنتجات والمخزون)
    const val PRODUCTS_VIEW = "PRODUCTS_VIEW"
    const val PRODUCTS_EDIT = "PRODUCTS_EDIT"
    const val PRODUCTS_VIEW_COST = "PRODUCTS_VIEW_COST" // رؤية سعر التكلفة والربح
    const val INVENTORY_ADJUST = "INVENTORY_ADJUST"
    const val INVENTORY_WRITE_OFF = "INVENTORY_WRITE_OFF"

    // Purchases & Suppliers (المشتريات والموردين)
    const val PURCHASES_MANAGE = "PURCHASES_MANAGE"
    const val SUPPLIERS_MANAGE = "SUPPLIERS_MANAGE"

    // Customers (العملاء والتحصيل)
    const val CUSTOMERS_VIEW = "CUSTOMERS_VIEW"
    const val CUSTOMERS_MANAGE = "CUSTOMERS_MANAGE"
    const val CUSTOMERS_COLLECT = "CUSTOMERS_COLLECT"
    const val CUSTOMERS_ADJUST_BALANCE = "CUSTOMERS_ADJUST_BALANCE"

    // Accounts & Expenses (الخزائن والمصروفات)
    const val EXPENSES_MANAGE = "EXPENSES_MANAGE"
    const val ACCOUNTS_VIEW = "ACCOUNTS_VIEW"
    const val ACCOUNTS_TRANSFER = "ACCOUNTS_TRANSFER"

    // Reports (التقارير والأرباح)
    const val REPORTS_SALES = "REPORTS_SALES"
    const val REPORTS_PROFIT = "REPORTS_PROFIT"

    // Administration (إدارة النظام والأمان)
    const val AUDIT_VIEW = "AUDIT_VIEW"
    const val USERS_MANAGE = "USERS_MANAGE"
    const val BACKUP_RESTORE = "BACKUP_RESTORE"
    const val SETTINGS_EDIT = "SETTINGS_EDIT"
    const val DATA_WIPE = "DATA_WIPE"

    data class PermissionDef(val key: String, val label: String, val group: String)

    fun getAllDefinitions(): List<PermissionDef> = listOf(
        // Sales
        PermissionDef(POS_SELL, "إجراء عمليات البيع (POS)", "المبيعات ونقاط البيع"),
        PermissionDef(POS_DISCOUNT, "تطبيق خصومات على الفواتير", "المبيعات ونقاط البيع"),
        PermissionDef(POS_PRICE_TIER, "تغيير فئة السعر يدوياً (تجزئة/جملة/خاص)", "المبيعات ونقاط البيع"),
        PermissionDef(POS_BELOW_MIN_PRICE, "البيع بسعر أقل من الحد الأدنى", "المبيعات ونقاط البيع"),
        PermissionDef(SALES_VIEW_ALL, "استعراض سجل المبيعات الكامل", "المبيعات ونقاط البيع"),
        PermissionDef(SALES_VOID, "إلغاء فواتير البيع", "المبيعات ونقاط البيع"),
        PermissionDef(SALES_RETURN, "إجراء مرتجعات مبيعات", "المبيعات ونقاط البيع"),
        PermissionDef(ORDERS_MANAGE, "إدارة الطلبات الأونلاين", "المبيعات ونقاط البيع"),

        // Products & Stock
        PermissionDef(PRODUCTS_VIEW, "استعراض قائمة الأصناف", "المنتجات والمخزون"),
        PermissionDef(PRODUCTS_EDIT, "إضافة وتعديل وحذف الأصناف", "المنتجات والمخزون"),
        PermissionDef(PRODUCTS_VIEW_COST, "الاطلاع على أسعار الشراء وهوامش الربح", "المنتجات والمخزون"),
        PermissionDef(INVENTORY_ADJUST, "تعديل المخزون والتسويات الجردية", "المنتجات والمخزون"),
        PermissionDef(INVENTORY_WRITE_OFF, "إعدام المخزون التالف (هالك)", "المنتجات والمخزون"),

        // Purchases & Suppliers
        PermissionDef(PURCHASES_MANAGE, "إدارة فواتير المشتريات", "المشتريات والموردين"),
        PermissionDef(SUPPLIERS_MANAGE, "إدارة الموردين وسداد المستحقات", "المشتريات والموردين"),

        // Customers
        PermissionDef(CUSTOMERS_VIEW, "استعراض بيانات العملاء", "العملاء والديون"),
        PermissionDef(CUSTOMERS_MANAGE, "إدارة وتصنيف التزام العملاء", "العملاء والديون"),
        PermissionDef(CUSTOMERS_COLLECT, "تحصيل دفعات وصرف مديونيات العملاء", "العملاء والديون"),
        PermissionDef(CUSTOMERS_ADJUST_BALANCE, "تعديل وتسوية أرصدة العملاء يدوياً", "العملاء والديون"),

        // Accounts & Expenses
        PermissionDef(EXPENSES_MANAGE, "تسجيل المصروفات والإيرادات", "الخزائن والمالية"),
        PermissionDef(ACCOUNTS_VIEW, "استعراض أرصدة الخزائن والحسابات", "الخزائن والمالية"),
        PermissionDef(ACCOUNTS_TRANSFER, "التحويل بين الحسابات والخزائن", "الخزائن والمالية"),

        // Reports
        PermissionDef(REPORTS_SALES, "استعراض تقارير المبيعات وحركات النشاط", "التقارير"),
        PermissionDef(REPORTS_PROFIT, "استعراض تقارير الأرباح وهوامش التجارة", "التقارير"),

        // Administration
        PermissionDef(AUDIT_VIEW, "استعراض سجل النشاطات والرقابة (Audit Log)", "إدارة النظام"),
        PermissionDef(USERS_MANAGE, "إدارة المستخدمين والصلاحيات", "إدارة النظام"),
        PermissionDef(BACKUP_RESTORE, "النسخ الاحتياطي واستعادة البيانات", "إدارة النظام"),
        PermissionDef(SETTINGS_EDIT, "تعديل إعدادات المتجر والفواتير", "إدارة النظام"),
        PermissionDef(DATA_WIPE, "تصفير وإعادة تعيين بيانات المتجر", "إدارة النظام")
    )

    fun getAllPermissions(): List<String> = getAllDefinitions().map { it.key }

    fun normalize(perm: String): String {
        return when (perm.uppercase()) {
            "VIEW_PRODUCTS" -> PRODUCTS_VIEW
            "ADD_PRODUCT", "EDIT_PRODUCT", "DELETE_PRODUCT" -> PRODUCTS_EDIT
            "VIEW_SALES" -> SALES_VIEW_ALL
            "CREATE_SALE" -> POS_SELL
            "VOID_SALE" -> SALES_VOID
            "MANAGE_RETURNS" -> SALES_RETURN
            "MANAGE_ORDERS", "ORDERS", "ORDERS_VIEW", "ORDERS_EDIT" -> ORDERS_MANAGE
            "MANAGE_PURCHASES" -> PURCHASES_MANAGE
            "MANAGE_CUSTOMERS" -> CUSTOMERS_VIEW
            "CUSTOMERS_EDIT" -> CUSTOMERS_MANAGE
            "MANAGE_SUPPLIERS" -> SUPPLIERS_MANAGE
            "MANAGE_INVENTORY" -> INVENTORY_ADJUST
            "MANAGE_EXPENSES", "MANAGE_INCOME" -> EXPENSES_MANAGE
            "MANAGE_ACCOUNTS" -> ACCOUNTS_VIEW
            "VIEW_REPORTS" -> REPORTS_SALES
            "VIEW_PROFITS" -> REPORTS_PROFIT
            "MANAGE_SETTINGS" -> SETTINGS_EDIT
            "MANAGE_USERS" -> USERS_MANAGE
            else -> perm.uppercase()
        }
    }

    fun normalize(raw: Set<String>): Set<String> =
        raw.map { normalize(it.trim()) }.filter { it.isNotBlank() }.toSet()

    fun getPermissionDescription(perm: String): String {
        val norm = normalize(perm)
        return getAllDefinitions().firstOrNull { it.key == norm }?.label ?: norm
    }

    fun getDefaultPermissionsForRole(role: UserRole): Set<String> {
        return when (role) {
            UserRole.ADMIN -> getAllPermissions().toSet()
            UserRole.SALES -> setOf(
                POS_SELL, POS_DISCOUNT, SALES_RETURN, ORDERS_MANAGE, PRODUCTS_VIEW, CUSTOMERS_VIEW, CUSTOMERS_MANAGE, CUSTOMERS_COLLECT
            )
            UserRole.ACCOUNTANT -> setOf(
                PRODUCTS_VIEW, PRODUCTS_VIEW_COST, SALES_VIEW_ALL, PURCHASES_MANAGE,
                SUPPLIERS_MANAGE, CUSTOMERS_VIEW, CUSTOMERS_MANAGE, CUSTOMERS_COLLECT, CUSTOMERS_ADJUST_BALANCE,
                EXPENSES_MANAGE, ACCOUNTS_VIEW, ACCOUNTS_TRANSFER, REPORTS_SALES, REPORTS_PROFIT
            )
            UserRole.WAREHOUSE -> setOf(
                PRODUCTS_VIEW, PRODUCTS_EDIT, INVENTORY_ADJUST, PURCHASES_MANAGE, SUPPLIERS_MANAGE
            )
            UserRole.CUSTOM -> emptySet()
        }
    }

    val SENSITIVE_PERMISSIONS: Set<String> = setOf(
        DATA_WIPE,
        BACKUP_RESTORE,
        USERS_MANAGE,
        SETTINGS_EDIT,
        REPORTS_PROFIT,
        PRODUCTS_VIEW_COST
    )

    fun isSensitivePermission(perm: String): Boolean =
        SENSITIVE_PERMISSIONS.contains(normalize(perm))

    val ADMIN_ONLY_GRANT_PERMISSIONS: Set<String> = setOf(
        USERS_MANAGE,
        SETTINGS_EDIT,
        DATA_WIPE,
        BACKUP_RESTORE,
        SALES_VOID
    )

    fun isAdminOnlyGrantPermission(perm: String): Boolean =
        ADMIN_ONLY_GRANT_PERMISSIONS.contains(normalize(perm))

    val PERMISSION_DEPENDENCIES: Map<String, Set<String>> = mapOf(
        PRODUCTS_EDIT to setOf(PRODUCTS_VIEW),
        PRODUCTS_VIEW_COST to setOf(PRODUCTS_VIEW),
        POS_DISCOUNT to setOf(POS_SELL),
        POS_BELOW_MIN_PRICE to setOf(POS_SELL),
        SALES_VIEW_ALL to setOf(POS_SELL),
        SALES_VOID to setOf(POS_SELL, SALES_VIEW_ALL),
        ORDERS_MANAGE to setOf(PRODUCTS_VIEW, CUSTOMERS_VIEW),
        CUSTOMERS_MANAGE to setOf(CUSTOMERS_VIEW),
        CUSTOMERS_COLLECT to setOf(CUSTOMERS_VIEW),
        CUSTOMERS_ADJUST_BALANCE to setOf(CUSTOMERS_VIEW),
        ACCOUNTS_TRANSFER to setOf(ACCOUNTS_VIEW),
        REPORTS_PROFIT to setOf(REPORTS_SALES)
    )

    fun getRequiredDependencies(perm: String): Set<String> {
        val norm = normalize(perm)
        val result = mutableSetOf<String>()
        val queue = ArrayDeque<String>()
        PERMISSION_DEPENDENCIES[norm]?.forEach { queue.add(it) }
        while (queue.isNotEmpty()) {
            val dep = queue.removeFirst()
            if (result.add(dep)) {
                PERMISSION_DEPENDENCIES[dep]?.forEach { queue.add(it) }
            }
        }
        return result
    }

    val TEMPLATE_ROLES: List<UserRole> = listOf(
        UserRole.SALES,
        UserRole.WAREHOUSE,
        UserRole.ACCOUNTANT
    )

    fun resolveRoleForPermissions(
        permissions: Set<String>,
        baseTemplateRole: UserRole?
    ): UserRole {
        val normalized = normalize(permissions)
        if (baseTemplateRole != null && baseTemplateRole in TEMPLATE_ROLES) {
            val baseDefaults = getDefaultPermissionsForRole(baseTemplateRole)
            if (normalized == baseDefaults) {
                return baseTemplateRole
            }
            return UserRole.CUSTOM
        }
        return UserRole.CUSTOM
    }

    fun canActorGrantPermission(actor: UserEntity?, permKey: String): Boolean {
        if (actor == null || actor.role == UserRole.ADMIN.name) return true
        val norm = normalize(permKey)
        if (isAdminOnlyGrantPermission(norm)) return false
        return actor.hasPermission(norm)
    }
}

@Entity(tableName = "users")
data class UserEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val username: String,
    val pinCode: String = "",
    val pinHash: String = "",
    val pinSalt: String = "",
    val mustChangePin: Boolean = false,
    val fullName: String,
    val role: String = UserRole.CUSTOM.name,
    val permissions: String = "", // Comma-separated permissions
    val isActive: Boolean = true,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val deviceId: String? = null
) {
    fun getEffectivePermissions(): Set<String> {
        if (role == UserRole.ADMIN.name) return Permissions.getAllPermissions().toSet()
        return if (permissions.isBlank() && role != UserRole.CUSTOM.name) {
            Permissions.getDefaultPermissionsForRole(UserRole.fromString(role))
        } else {
            permissions.split(",")
                .map { Permissions.normalize(it.trim()) }
                .filter { it.isNotBlank() }
                .toSet()
        }
    }

    fun hasPermission(permission: String): Boolean {
        if (!isActive) return false
        if (role == UserRole.ADMIN.name) return true
        val normalized = Permissions.normalize(permission)
        val userPerms = getEffectivePermissions()
        return userPerms.contains("ALL") || userPerms.contains(normalized)
    }
}

@Entity(tableName = "categories")
data class CategoryEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val description: String = "",
    val parentId: String? = null,
    val iconName: String = "category",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val deviceId: String? = null
)

enum class ItemType {
    PRODUCT,
    SERVICE,
    MATERIAL,
    CUSTOM_JOB;

    fun getArabicName(): String = when (this) {
        PRODUCT -> "منتج"
        SERVICE -> "خدمة"
        MATERIAL -> "خامة"
        CUSTOM_JOB -> "شغل مخصص"
    }

    companion object {
        fun fromString(type: String): ItemType {
            return values().firstOrNull { it.name.equals(type, ignoreCase = true) } ?: PRODUCT
        }
    }
}

@Entity(
    tableName = "products",
    indices = [
        androidx.room.Index(value = ["barcode"]),
        androidx.room.Index(value = ["categoryId"]),
        androidx.room.Index(value = ["sku"]),
        androidx.room.Index(value = ["itemType", "isActive"])
    ]
)
data class ProductEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val sku: String = "",
    val barcode: String = "",
    val description: String = "",
    val categoryId: String? = null,
    val brand: String = "",
    val buyPrice: Double = 0.0,
    val sellPrice: Double = 0.0,
    val wholesalePrice: Double = 0.0,
    val specialPrice: Double = 0.0,
    val minAllowedPrice: Double = 0.0,
    val minStock: Double = 5.0,
    val maxStock: Double = 1000.0,
    val currentStock: Double = 0.0,
    val unit: String = "قطعة", // piece, kg, box, meter, sheet...
    @androidx.room.ColumnInfo(defaultValue = "0")
    val allowDecimalQty: Boolean = false,
    val supplierId: String? = null,
    val isActive: Boolean = true,
    val hasExpiry: Boolean = false,
    val expiryDate: Long? = null,
    val batchNumber: String = "",
    val imageUri: String? = null,
    val itemType: String = ItemType.PRODUCT.name, // PRODUCT, SERVICE, MATERIAL
    val recipeNotes: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val deviceId: String? = null
)

@Entity(
    tableName = "service_recipe_items",
    indices = [
        androidx.room.Index(value = ["serviceId"]),
        androidx.room.Index(value = ["materialId"])
    ]
)
data class ServiceRecipeItemEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val serviceId: String,
    val materialId: String,
    val materialName: String = "",
    val quantityPerUnit: Double = 1.0,
    val unit: String = "",
    val updatedAt: Long = System.currentTimeMillis(),
    val deviceId: String? = null
)

@Entity(
    tableName = "sale_item_materials",
    indices = [
        androidx.room.Index(value = ["saleId"]),
        androidx.room.Index(value = ["materialId"])
    ]
)
data class SaleItemMaterialEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val saleId: String,
    val saleItemId: String,
    val materialId: String,
    val materialName: String,
    val quantityConsumed: Double,
    val unitCost: Double,
    val totalCost: Double,
    val unit: String = ""
)

data class CustomJobMaterialInput(
    val materialId: String,
    val materialName: String,
    val quantity: Double,
    val unitCost: Double,
    val unit: String = ""
) {
    val totalCost: Double get() = com.example.util.calcLineGross(unitCost, quantity)
}

@Entity(
    tableName = "customers",
    indices = [
        androidx.room.Index(value = ["phoneNormalized"])
    ]
)
data class CustomerEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val phone: String = "",
    val phoneNormalized: String = "",
    val whatsapp: String = "",
    val email: String = "",
    val address: String = "",
    val notes: String = "",
    val balance: Double = 0.0, // Positive = owes us, Negative = advance payment
    val creditLimit: Double = 0.0,
    val creditDays: Int = 0, // فترة السماح بالأيام (0 = بدون تاريخ استحقاق)
    val isUnreliable: Boolean = false,
    val unreliableReason: String = "",
    @androidx.room.ColumnInfo(defaultValue = "'RETAIL'")
    val customerType: String = CustomerType.RETAIL.name,
    @androidx.room.ColumnInfo(defaultValue = "'RETAIL'")
    val defaultPriceTier: String = PriceTier.RETAIL.name,
    @androidx.room.ColumnInfo(defaultValue = "0.0")
    val defaultDiscountPercent: Double = 0.0,
    val isActive: Boolean = true,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val deviceId: String? = null
)

@Entity(tableName = "suppliers")
data class SupplierEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val phone: String = "",
    val whatsapp: String = "",
    val email: String = "",
    val address: String = "",
    val notes: String = "",
    val balance: Double = 0.0, // Positive = we owe them
    val isActive: Boolean = true,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val deviceId: String? = null
)

enum class SaleStatus {
    COMPLETED,
    VOIDED,
    PARTIALLY_RETURNED,
    RETURNED
}

@Entity(
    tableName = "sales",
    indices = [
        androidx.room.Index(value = ["invoiceNumber"], unique = true),
        androidx.room.Index(value = ["customerId"]),
        androidx.room.Index(value = ["createdAt"]),
        androidx.room.Index(value = ["status", "createdAt"]),
        androidx.room.Index(value = ["customerId", "createdAt"]),
        androidx.room.Index(value = ["userId"]),
        androidx.room.Index(value = ["customerId", "status", "remainingAmount"])
    ]
)
data class SaleEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val invoiceNumber: Long = 0,
    val customerId: String? = null,
    val customerName: String = "عميل نقدي",
    val totalAmount: Double = 0.0,
    val discountAmount: Double = 0.0,
    val taxAmount: Double = 0.0,
    val finalAmount: Double = 0.0,
    val paidAmount: Double = 0.0,
    val remainingAmount: Double = 0.0,
    val paidAtSale: Double = 0.0, // Historical fixed paid amount at time of sale
    val creditAtSale: Double = 0.0, // Historical fixed debt amount at time of sale
    val returnedAmount: Double = 0.0,
    val refundedCash: Double = 0.0,
    val debtOffsetAmount: Double = 0.0,
    val creditIssued: Double = 0.0,
    val paymentMethod: String = "نقدي", // Cash, Card, Bank, Wallet, Credit (آجل)
    val accountId: String? = null,
    val status: String = SaleStatus.COMPLETED.name,
    val notes: String = "",
    val userId: String = "",
    val userName: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val dueDate: Long? = null // تاريخ الاستحقاق للفواتير الآجلة (null = بدون موعد استحقاق محدد)
) {
    val netFinalAmount: Double get() = com.example.util.round2(finalAmount - returnedAmount)
    val effectiveRemaining: Double get() = com.example.util.round2(maxOf(0.0, remainingAmount - debtOffsetAmount))
}

@Entity(
    tableName = "sale_items",
    indices = [
        androidx.room.Index(value = ["saleId"]),
        androidx.room.Index(value = ["productId"])
    ]
)
data class SaleItemEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val saleId: String,
    val productId: String,
    val productName: String,
    val sku: String = "",
    val unitPrice: Double,
    val buyCost: Double,
    val quantity: Double,
    val discount: Double = 0.0,
    val subtotal: Double,
    val itemType: String = ItemType.PRODUCT.name,
    val notes: String = "",
    @androidx.room.ColumnInfo(defaultValue = "'RETAIL'")
    val priceTier: String = PriceTier.RETAIL.name
)

@Entity(
    tableName = "purchases",
    indices = [
        androidx.room.Index(value = ["createdAt"]),
        androidx.room.Index(value = ["supplierId", "createdAt"]),
        androidx.room.Index(value = ["invoiceNumber"]),
        androidx.room.Index(value = ["supplierId", "status", "remainingAmount"])
    ]
)
data class PurchaseEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val invoiceNumber: Long = 0,
    val supplierId: String? = null,
    val supplierName: String = "مورد عام",
    val totalAmount: Double = 0.0,
    val discountAmount: Double = 0.0,
    val taxAmount: Double = 0.0,
    val shippingCost: Double = 0.0,
    val finalAmount: Double = 0.0,
    val paidAmount: Double = 0.0,
    val remainingAmount: Double = 0.0,
    val paidAtPurchase: Double = 0.0,
    val creditAtPurchase: Double = 0.0,
    val paymentMethod: String = "نقدي",
    val accountId: String? = null,
    val status: String = "COMPLETED", // COMPLETED, VOIDED
    val notes: String = "",
    val userId: String = "",
    val userName: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "purchase_items",
    indices = [
        androidx.room.Index(value = ["purchaseId"]),
        androidx.room.Index(value = ["productId"])
    ]
)
data class PurchaseItemEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val purchaseId: String,
    val productId: String,
    val productName: String,
    val unitBuyPrice: Double,
    val quantity: Double,
    val subtotal: Double
)

enum class ReturnType {
    SALE_RETURN,
    PURCHASE_RETURN
}

@Entity(
    tableName = "returns",
    indices = [
        androidx.room.Index(value = ["returnNumber"], unique = true),
        androidx.room.Index(value = ["createdAt"]),
        androidx.room.Index(value = ["originalInvoiceId"]),
        androidx.room.Index(value = ["entityId"]),
        androidx.room.Index(value = ["type", "createdAt"])
    ]
)
data class ReturnEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val returnNumber: Long = 0,
    val type: String = ReturnType.SALE_RETURN.name,
    val originalInvoiceId: String? = null,
    val originalInvoiceNumber: Long = 0,
    val entityId: String? = null, // Customer ID or Supplier ID
    val entityName: String = "",
    val totalAmount: Double = 0.0,
    val cashRefunded: Double = 0.0,
    val debtOffset: Double = 0.0,
    val creditIssued: Double = 0.0,
    val refundMethod: String = "نقدي", // Cash, Customer Credit, etc.
    val accountId: String? = null,
    val reason: String = "",
    val userId: String = "",
    val userName: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "return_items",
    indices = [
        androidx.room.Index(value = ["returnId"]),
        androidx.room.Index(value = ["saleItemId"]),
        androidx.room.Index(value = ["productId"])
    ]
)
data class ReturnItemEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val returnId: String = "",
    val productId: String,
    val productName: String,
    val quantity: Double,
    val unitPrice: Double,
    val subtotal: Double = 0.0,
    val saleItemId: String = "",
    val itemType: String = ItemType.PRODUCT.name,
    val unitCost: Double = 0.0, // Snapshot of SaleItem buyCost or PurchaseItem unitBuyPrice
    val netUnitPrice: Double = 0.0,
    val taxPortion: Double = 0.0
) {
    /**
     * Unified source line identifier: stores SaleItemEntity.id for SALE_RETURN
     * and PurchaseItemEntity.id for PURCHASE_RETURN (no Room schema migration required).
     */
    val sourceItemId: String
        get() = saleItemId
}

enum class AccountType {
    CASH_DRAWER,      // خزينة
    BANK,             // حساب بنكي
    WALLET,           // محفظة إلكترونية
    SHIPPING_COMPANY, // مع شركة الشحن
    OTHER
}

@Entity(tableName = "accounts")
data class AccountEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val name: String,
    val type: String = AccountType.CASH_DRAWER.name,
    val balance: Double = 0.0,
    val accountNumber: String = "",
    val notes: String = "",
    val isDefault: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val deviceId: String? = null
)

enum class TransactionType {
    INCOME,
    EXPENSE,
    SALE_PAYMENT,
    PURCHASE_PAYMENT,
    CUSTOMER_PAYMENT,
    SUPPLIER_PAYMENT,
    SALE_RETURN_REFUND,
    PURCHASE_RETURN_COLLECT,
    TRANSFER_IN,
    TRANSFER_OUT,
    ADJUSTMENT,
    PERSONAL_WITHDRAWAL, // سحب شخصي
    PERSONAL_DEPOSIT,    // إيداع شخصي
    CUSTOMER_CREDIT_PAYOUT, // صرف رصيد دائن للعميل
    INITIAL_BALANCE      // رصيد بداية المشروع
}

@Entity(
    tableName = "financial_transactions",
    indices = [
        androidx.room.Index(value = ["accountId"]),
        androidx.room.Index(value = ["date"]),
        androidx.room.Index(value = ["type", "date"]),
        androidx.room.Index(value = ["type", "paymentMethod", "date"]),
        androidx.room.Index(value = ["accountId", "date"]),
        androidx.room.Index(value = ["targetAccountId", "date"]),
        androidx.room.Index(value = ["type", "referenceId"])
    ]
)
data class FinancialTransactionEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val accountId: String,
    val targetAccountId: String? = null,
    val type: String,
    val amount: Double,
    val referenceId: String? = null,
    val referenceNumber: String = "",
    val category: String = "",
    val paymentMethod: String = "",
    val notes: String = "",
    val userId: String = "",
    val date: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "expenses",
    indices = [
        androidx.room.Index(value = ["date"]),
        androidx.room.Index(value = ["category", "date"]),
        androidx.room.Index(value = ["orderId"])
    ]
)
data class ExpenseEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val category: String, // إيجار, كهرباء, رواتب, صيانة, شحن طلبات...
    val amount: Double,
    val accountId: String,
    val accountName: String = "",
    val notes: String = "",
    val receiptUri: String? = null,
    val userId: String = "",
    val date: Long = System.currentTimeMillis(),
    val orderId: String? = null
)

@Entity(
    tableName = "incomes",
    indices = [
        androidx.room.Index(value = ["date"])
    ]
)
data class IncomeEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val source: String, // خدمات, عمولات, إيراد استثنائي...
    val amount: Double,
    val accountId: String,
    val accountName: String = "",
    val notes: String = "",
    val userId: String = "",
    val date: Long = System.currentTimeMillis()
)

enum class StockMovementType {
    INITIAL_STOCK,
    SALE,
    PURCHASE,
    SALE_RETURN,
    PURCHASE_RETURN,
    ADJUSTMENT_INCREASE,
    ADJUSTMENT_DECREASE,
    INVENTORY_SURPLUS,
    INVENTORY_DEFICIT,
    DAMAGE,
    DAMAGE_RESTORE,
    LOSS
}

@Entity(
    tableName = "stock_movements",
    indices = [
        androidx.room.Index(value = ["productId"]),
        androidx.room.Index(value = ["productId", "date"]),
        androidx.room.Index(value = ["date"])
    ]
)
data class StockMovementEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val productId: String,
    val productName: String,
    val type: String,
    val quantityChange: Double, // Positive or negative
    val remainingStockAfter: Double,
    val referenceId: String? = null,
    val referenceNumber: String = "",
    val notes: String = "",
    val userId: String = "",
    val date: Long = System.currentTimeMillis()
)

@Entity(tableName = "inventory_counts")
data class InventoryCountEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val title: String,
    val categoryId: String? = null,
    val totalSystemQty: Double = 0.0,
    val totalActualQty: Double = 0.0,
    val totalVarianceQty: Double = 0.0,
    val status: String = "APPROVED", // DRAFT, APPROVED
    val notes: String = "",
    val userId: String = "",
    val date: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "inventory_count_items",
    indices = [
        androidx.room.Index(value = ["countId"])
    ]
)
data class InventoryCountItemEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val countId: String,
    val productId: String,
    val productName: String,
    val systemQty: Double,
    val actualQty: Double,
    val varianceQty: Double,
    val unitCost: Double
)

@Entity(
    tableName = "inventory_count_drafts",
    indices = [
        androidx.room.Index(value = ["updatedAt"])
    ]
)
data class InventoryCountDraftEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val title: String = "",
    val notes: String = "",
    val categoryId: String? = null,
    val searchQuery: String = "",
    val filterMode: String = "ALL",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val userId: String = ""
)

@Entity(
    tableName = "inventory_count_draft_items",
    indices = [
        androidx.room.Index(value = ["draftId"]),
        androidx.room.Index(value = ["draftId", "productId"], unique = true)
    ]
)
data class InventoryCountDraftItemEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val draftId: String,
    val productId: String,
    val actualQty: Double,
    val systemQtyAtCount: Double,
    val countedAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

data class InventoryCountLineInput(
    val productId: String,
    val actualQty: Double,
    val systemQtyAtCount: Double,
    val countedAt: Long = System.currentTimeMillis()
)

data class PostCountStockChangeSummary(
    val productId: String,
    val movementCount: Int,
    val netChangeAfterCount: Double,
    val currentSystemStock: Double
)

@Entity(
    tableName = "audit_logs",
    indices = [
        androidx.room.Index(value = ["timestamp"]),
        androidx.room.Index(value = ["userId"])
    ]
)
data class AuditLogEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val userId: String = "",
    val userName: String = "",
    val action: String, // "إنشاء فاتورة بيع", "تعديل منتج", "تسجيل مصروف"...
    val details: String = "",
    val timestamp: Long = System.currentTimeMillis()
)

@Entity(tableName = "store_settings")
data class StoreSettingsEntity(
    @PrimaryKey val id: Int = 1,
    val storeName: String = "متجري",
    val phone: String = "",
    val whatsapp: String = "",
    val email: String = "store@matgari.com",
    val address: String = "القاهرة، جمهورية مصر العربية",
    val taxNumber: String = "",
    val commercialRegistration: String = "",
    val currencySymbol: String = "ج.م",
    val currencyCode: String = "EGP",
    val invoicePrefix: String = "INV-",
    val invoiceFooterNotes: String = "شكراً لتعاملكم معنا، البضاعة المباعة ترد وتستبدل خلال 14 يوماً وفقاً للشروط.",
    val showLogo: Boolean = true,
    val showTax: Boolean = false,
    val defaultTaxPercent: Double = 14.0,
    val allowNegativeStock: Boolean = false,
    val allowSellingReservedStock: Boolean = false,
    val requirePinOnLaunch: Boolean = false,
    val defaultCountryCode: String = "+20",
    val activeUserId: String? = null,
    val sampleDataLoaded: Boolean = false,
    val inactivityLockMinutes: Int = 0, // 0 = never, 1, 5, 15
    val fontSizeScale: String = "MEDIUM", // SMALL, MEDIUM, LARGE
    val appThemeMode: String = "SYSTEM", // SYSTEM, LIGHT, DARK
    val invoicePaperSize: String = "A4", // A4 | A5 | A6 | THERMAL_80 | THERMAL_58
    val invoiceTitle: String = "فاتورة",
    val invoiceHeaderNotes: String = "",
    val invoiceTerms: String = "",
    val showInvoiceTerms: Boolean = false,
    val invoiceLogoBase64: String = "",
    val logoThreshold: Int = 55,
    val invoiceQrMode: String = "NONE", // NONE | WHATSAPP | LINK | TEXT | INVOICE
    val invoiceQrValue: String = "",
    val invoiceQrCaption: String = "امسح للتواصل",
    val invoiceAccentColor: String = "#0B2A5B",
    val showCashierName: Boolean = true,
    val showPartyDetails: Boolean = true,
    val showItemCodes: Boolean = false,
    val showInvoiceBarcode: Boolean = true,
    val showReprintLabel: Boolean = true,
    val printFontScale: String = "MEDIUM", // SMALL | MEDIUM | LARGE
    val showStoreAddress: Boolean = true,
    val showStorePhone: Boolean = true,
    val showTaxNumber: Boolean = true,
    val showCommercialReg: Boolean = true,
    val shippingCompaniesJson: String = DEFAULT_SHIPPING_COMPANIES_JSON,
    val waybillPaperSize: String = "A6",
    val waybillShowLogo: Boolean = true,
    val waybillFooterNote: String = "",
    val whatsappShippingTemplate: String = DEFAULT_WHATSAPP_SHIPPING_TEMPLATE,
    val whatsappPaymentReminderTemplate: String = DEFAULT_WHATSAPP_PAYMENT_REMINDER_TEMPLATE,
    val mediaEnabled: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis(),
    val deviceId: String? = null
) {
    companion object {
        const val DEFAULT_SHIPPING_COMPANIES_JSON: String =
            """[{"name":"بوسطة","trackingUrlTemplate":""},{"name":"أرامكس","trackingUrlTemplate":""},{"name":"ماي لرز","trackingUrlTemplate":""},{"name":"J&T","trackingUrlTemplate":""},{"name":"مندوب المحل","trackingUrlTemplate":""},{"name":"استلام من الفرع","trackingUrlTemplate":""}]"""

        const val DEFAULT_WHATSAPP_SHIPPING_TEMPLATE: String =
            "مرحباً {الاسم}، تم شحن طلبك رقم #{رقم_الطلب} عبر شركة {الشركة}.\nرقم التتبع: {التتبع}\nالمبلغ المطلوب عند الاستلام: {المبلغ}\nرابط التتبع: {رابط_التتبع}"

        const val DEFAULT_WHATSAPP_PAYMENT_REMINDER_TEMPLATE: String =
            "مرحباً {الاسم}، نود تذكيركم بوجود رصيد مستحق بقيمة {المبلغ} {العملة} لدى {المتجر}{أقدم_فاتورة}. نشكركم على حسن تعاونكم."
    }
}

enum class OrderStatus {
    NEW,        // جديد
    PREPARING,  // قيد التجهيز
    SHIPPED,    // تم الشحن
    DELIVERED,  // تم التسليم
    CANCELLED,  // ملغي
    RETURNED    // مرتجع
}

@Entity(
    tableName = "orders",
    indices = [
        androidx.room.Index(value = ["status", "createdAt"]),
        androidx.room.Index(value = ["status", "saleId"]),
        androidx.room.Index(value = ["createdAt"]),
        androidx.room.Index(value = ["orderNumber"]),
        androidx.room.Index(value = ["customerId"])
    ]
)
data class OrderEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val orderNumber: Long = 0,
    val customerId: String? = null,
    val customerName: String = "",
    val customerPhone: String = "",
    val address: String = "",
    val source: String = "WhatsApp", // WhatsApp, Facebook, Instagram, Phone, Other
    val status: String = OrderStatus.NEW.name,
    val itemsTotal: Double = 0.0,
    val shippingCost: Double = 0.0,
    val discount: Double = 0.0,
    val finalAmount: Double = 0.0,
    val paymentMethod: String = "عند الاستلام",
    val paymentStatus: String = "UNPAID", // UNPAID, PARTIAL, PAID, REFUNDED, CREDITED
    val notes: String = "",
    val saleId: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val deliveredAt: Long? = null,
    val updatedAt: Long = createdAt,
    @androidx.room.ColumnInfo(defaultValue = "0.0")
    val depositAmount: Double = 0.0,
    val depositAccountId: String? = null,
    val depositTxId: String? = null,
    @androidx.room.ColumnInfo(defaultValue = "''")
    val depositResolution: String = "", // "", "APPLIED", "REFUNDED", "CREDITED"
    val actualShippingCost: Double? = null,
    val shippingExpenseId: String? = null,
    val deliveryAccountId: String? = null
)

enum class OrderDepositCancelAction {
    REFUND_CASH,
    CUSTOMER_CREDIT
}

@Entity(
    tableName = "order_items",
    indices = [
        androidx.room.Index(value = ["orderId"]),
        androidx.room.Index(value = ["productId"]),
        androidx.room.Index(value = ["orderId", "productId"])
    ]
)
data class OrderItemEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val orderId: String = "",
    val productId: String = "",
    val productName: String = "",
    val unitPrice: Double = 0.0,
    val buyCost: Double? = null,
    val quantity: Double = 1.0,
    val discount: Double = 0.0,
    val subtotal: Double = 0.0,
    val itemType: String = ItemType.PRODUCT.name,
    val notes: String = "",
    @androidx.room.ColumnInfo(defaultValue = "'RETAIL'")
    val priceTier: String = PriceTier.RETAIL.name
)

@Entity(
    tableName = "order_item_materials",
    indices = [
        androidx.room.Index(value = ["orderId"]),
        androidx.room.Index(value = ["orderItemId"]),
        androidx.room.Index(value = ["orderId", "materialId"]),
        androidx.room.Index(value = ["materialId"])
    ]
)
data class OrderItemMaterialEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val orderId: String = "",
    val orderItemId: String = "",
    val materialId: String = "",
    val materialName: String = "",
    val quantity: Double = 0.0,
    val unitCost: Double = 0.0,
    val totalCost: Double = 0.0,
    val unit: String = ""
)

@Entity(
    tableName = "order_shipments",
    indices = [
        androidx.room.Index(value = ["orderId"], unique = true)
    ]
)
data class ShipmentEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val orderId: String = "",
    val shippingCompany: String = "",
    val trackingNumber: String = "",
    val trackingUrl: String = "",
    val receiverPhone2: String = "",
    val governorate: String = "",
    val city: String = "",
    val parcelCount: Int = 1,
    val weightKg: Double? = null,
    val codAmount: Double = 0.0,
    val allowOpenPackage: Boolean = false,
    val isFragile: Boolean = false,
    val deliveryNotes: String = "",
    val showItemsOnLabel: Boolean = true,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val printedCount: Int = 0,
    val lastPrintedAt: Long? = null
)

enum class CustomerLedgerType {
    OPENING,
    SALE,
    PAYMENT,
    RETURN_DEBT_OFFSET,
    RETURN_CREDIT,
    CREDIT_PAYOUT,
    ADJUSTMENT,
    VOID
}

@Entity(
    tableName = "customer_ledger",
    indices = [
        androidx.room.Index(value = ["customerId"]),
        androidx.room.Index(value = ["date"]),
        androidx.room.Index(value = ["customerId", "date"]),
        androidx.room.Index(value = ["customerId", "refNumber"]),
        androidx.room.Index(value = ["refNumber"])
    ]
)
data class CustomerLedgerEntryEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val customerId: String,
    val date: Long = System.currentTimeMillis(),
    val type: String, // CustomerLedgerType
    val refId: String? = null,
    val refNumber: String = "",
    val debit: Double = 0.0, // مدين: زيادة مديونية العميل / مستحق لنا
    val credit: Double = 0.0, // دائن: سداد العميل / استحقاق له
    val runningBalance: Double = 0.0,
    val userId: String = "",
    val notes: String = ""
)

enum class SupplierLedgerType {
    OPENING,
    PURCHASE,
    PAYMENT,
    RETURN_DEBT_OFFSET,
    RETURN_CREDIT,
    ADJUSTMENT,
    VOID
}

@Entity(
    tableName = "supplier_ledger",
    indices = [
        androidx.room.Index(value = ["supplierId"]),
        androidx.room.Index(value = ["date"]),
        androidx.room.Index(value = ["supplierId", "date"]),
        androidx.room.Index(value = ["refNumber"])
    ]
)
data class SupplierLedgerEntryEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val supplierId: String,
    val date: Long = System.currentTimeMillis(),
    val type: String, // SupplierLedgerType
    val refId: String? = null,
    val refNumber: String = "",
    val debit: Double = 0.0, // مدين: مستحق للمورد (شراء آجل)
    val credit: Double = 0.0, // دائن: سداد للمورد
    val runningBalance: Double = 0.0,
    val userId: String = "",
    val notes: String = ""
)

enum class NoteColorKey(val labelAr: String) {
    DEFAULT("افتراضي"),
    YELLOW("أصفر"),
    GREEN("أخضر"),
    BLUE("أزرق"),
    RED("أحمر"),
    PURPLE("بنفسجي");

    companion object {
        fun fromKey(key: String?): NoteColorKey =
            entries.find { it.name.equals(key, ignoreCase = true) } ?: DEFAULT
    }
}

enum class NoteFilter(val labelAr: String) {
    ALL("الكل"),
    PINNED("المثبّتة"),
    CHECKLIST("القوائم"),
    ARCHIVED("المؤرشفة"),
    TRASH("المحذوفات")
}

data class NoteChecklistItem(
    val text: String,
    val done: Boolean = false
)

@Entity(
    tableName = "notes",
    indices = [
        androidx.room.Index(value = ["ownerUserId"]),
        androidx.room.Index(value = ["deletedAt"]),
        androidx.room.Index(value = ["updatedAt"])
    ]
)
data class NoteEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val title: String = "",
    val content: String = "",
    val colorKey: String = NoteColorKey.DEFAULT.name,
    val isPinned: Boolean = false,
    val isArchived: Boolean = false,
    val isChecklist: Boolean = false,
    val checklistJson: String = "[]",
    val ownerUserId: String = "",
    val ownerName: String = "",
    val isShared: Boolean = false,
    val reminderAt: Long? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val deletedAt: Long? = null,
    val deviceId: String? = null
)

enum class DamagedStockKind(val labelAr: String) {
    DAMAGE("تحويل لتالف"),
    RESTORE("إعادة للمخزون"),
    WRITE_OFF("إعدام / هالك");

    companion object {
        fun fromString(raw: String?): DamagedStockKind = when (raw?.trim()?.uppercase()) {
            RESTORE.name -> RESTORE
            WRITE_OFF.name -> WRITE_OFF
            else -> DAMAGE
        }
    }
}

enum class DamagedStockReason(val labelAr: String) {
    BROKEN("كسر / تلف فيزيائي"),
    EXPIRED("منتهي الصلاحية"),
    DEFECTIVE("عيب تصنيع"),
    WATER_DAMAGE("تلف مياه / رطوبة"),
    LOST("فقدان"),
    OTHER("سبب آخر");

    companion object {
        fun fromString(raw: String?): DamagedStockReason =
            entries.find { it.name.equals(raw?.trim(), ignoreCase = true) } ?: OTHER
    }
}

@Entity(
    tableName = "damaged_stock_entries",
    indices = [
        androidx.room.Index(value = ["productId"]),
        androidx.room.Index(value = ["createdAt"]),
        androidx.room.Index(value = ["productId", "createdAt"])
    ]
)
data class DamagedStockEntryEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val productId: String,
    val productName: String = "",
    val kind: String = DamagedStockKind.DAMAGE.name, // DAMAGE | RESTORE | WRITE_OFF
    val quantity: Double = 0.0, // Always > 0
    val unitCost: Double = 0.0,
    val reason: String = DamagedStockReason.OTHER.name,
    val notes: String = "",
    val sourceEntryId: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val createdBy: String = "",
    val deviceId: String = ""
)


