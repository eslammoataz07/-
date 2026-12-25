package com.example.cloud.lan

import com.example.cloud.SyncLogLine
import com.example.cloud.SyncTableRegistry
import com.example.data.model.LanDeviceRole
import com.example.data.model.Permissions
import com.example.data.model.StockMovementType
import com.example.data.model.SyncEventEntity
import com.example.data.model.UserEntity

data class LanPermissionDecision(
    val allowed: Boolean,
    val requiredPermission: String,
    val reasonAr: String = ""
)

/**
 * سياسة تطبيق صلاحيات الأجهزة الفرعية على الجهاز الرئيسي (Hub-side Enforcement).
 * القاعدة الإلزامية:
 *   الصلاحية الفعلية = المشترك (التقاطع) بين صلاحية نوع الجهاز وصلاحية المستخدم المنفّذ للعملية.
 * - لا يُكتفى بالواجهة على الجهاز الفرعي.
 * - إذا مُنع نوع الجهاز من عملية معيّنة تُرفض حتى لو كان المستخدم مديراً.
 * - إذا لم يملك المستخدم الصلاحية تُرفض حتى لو كان نوع الجهاز «مدير».
 */
object LanDevicePermissionPolicy {

    private val CASHIER_PERMISSIONS: Set<String> = setOf(
        Permissions.POS_SELL,
        Permissions.POS_DISCOUNT,
        Permissions.POS_PRICE_TIER,
        Permissions.POS_BELOW_MIN_PRICE,
        Permissions.SALES_VIEW_ALL,
        Permissions.SALES_RETURN,
        Permissions.ORDERS_MANAGE,
        Permissions.PRODUCTS_VIEW,
        Permissions.CUSTOMERS_VIEW,
        Permissions.CUSTOMERS_MANAGE,
        Permissions.CUSTOMERS_COLLECT,
        Permissions.ACCOUNTS_VIEW
    )

    private val WAREHOUSE_PERMISSIONS: Set<String> = setOf(
        Permissions.PRODUCTS_VIEW,
        Permissions.PRODUCTS_EDIT,
        Permissions.PRODUCTS_VIEW_COST,
        Permissions.INVENTORY_ADJUST,
        Permissions.INVENTORY_WRITE_OFF,
        Permissions.PURCHASES_MANAGE,
        Permissions.SUPPLIERS_MANAGE,
        Permissions.ORDERS_MANAGE
    )

    private val ADMIN_PERMISSIONS: Set<String> = Permissions.getAllPermissions().toSet()

    fun allowedPermissionsForDeviceRole(role: LanDeviceRole): Set<String> = when (role) {
        LanDeviceRole.CASHIER -> CASHIER_PERMISSIONS
        LanDeviceRole.WAREHOUSE -> WAREHOUSE_PERMISSIONS
        LanDeviceRole.ADMIN -> ADMIN_PERMISSIONS
    }

    /**
     * يحسب الصلاحية الفعلية = تقاطع صلاحيات نوع الجهاز مع صلاحيات المستخدم.
     */
    fun effectivePermissions(deviceRole: LanDeviceRole, user: UserEntity): Set<String> {
        if (!user.isActive) return emptySet()
        return allowedPermissionsForDeviceRole(deviceRole).intersect(user.getEffectivePermissions())
    }

    /**
     * يحدد الصلاحية المطلوبة لسطر مزامنة وارد حسب الجدول ونوع العملية ومحتوى السطر.
     * القيمة null تعني جدول سجل داخلي (مثل audit_logs) يتطلب فقط مستخدماً نشطاً.
     */
    fun requiredPermissionForLine(line: SyncLogLine): String? {
        val payload = line.payload
        return when (line.table) {
            SyncTableRegistry.TABLE_SALES,
            SyncTableRegistry.TABLE_SALE_ITEMS,
            SyncTableRegistry.TABLE_SALE_ITEM_MATERIALS -> Permissions.POS_SELL

            SyncTableRegistry.TABLE_RETURNS,
            SyncTableRegistry.TABLE_RETURN_ITEMS -> Permissions.SALES_RETURN

            SyncTableRegistry.TABLE_ORDERS,
            SyncTableRegistry.TABLE_ORDER_ITEMS,
            SyncTableRegistry.TABLE_ORDER_ITEM_MATERIALS,
            SyncTableRegistry.TABLE_ORDER_SHIPMENTS -> Permissions.ORDERS_MANAGE

            SyncTableRegistry.TABLE_CATEGORIES,
            SyncTableRegistry.TABLE_PRODUCTS,
            SyncTableRegistry.TABLE_SERVICE_RECIPE_ITEMS,
            SyncTableRegistry.TABLE_MEDIA_ASSETS -> Permissions.PRODUCTS_EDIT

            SyncTableRegistry.TABLE_INVENTORY_COUNTS,
            SyncTableRegistry.TABLE_INVENTORY_COUNT_ITEMS -> Permissions.INVENTORY_ADJUST

            SyncTableRegistry.TABLE_DAMAGED_STOCK_ENTRIES -> Permissions.INVENTORY_WRITE_OFF

            SyncTableRegistry.TABLE_PURCHASES,
            SyncTableRegistry.TABLE_PURCHASE_ITEMS,
            SyncTableRegistry.TABLE_SUPPLIER_LEDGER -> Permissions.PURCHASES_MANAGE

            SyncTableRegistry.TABLE_SUPPLIERS -> Permissions.SUPPLIERS_MANAGE

            SyncTableRegistry.TABLE_CUSTOMERS -> Permissions.CUSTOMERS_MANAGE

            SyncTableRegistry.TABLE_CUSTOMER_LEDGER -> {
                val entryType = payload?.optString("type", "")?.uppercase().orEmpty()
                when {
                    entryType.contains("RETURN") || entryType.contains("DEBT_OFFSET") || entryType.contains("CREDIT") ->
                        Permissions.SALES_RETURN
                    entryType.contains("SALE") -> Permissions.POS_SELL
                    entryType.contains("ADJUST") -> Permissions.CUSTOMERS_ADJUST_BALANCE
                    else -> Permissions.CUSTOMERS_COLLECT
                }
            }

            SyncTableRegistry.TABLE_STOCK_MOVEMENTS -> {
                val movType = payload?.optString("type", "")?.uppercase().orEmpty()
                when {
                    movType == StockMovementType.SALE_RETURN.name -> Permissions.SALES_RETURN
                    movType == StockMovementType.PURCHASE_RETURN.name -> Permissions.PURCHASES_MANAGE
                    movType == StockMovementType.DAMAGE.name ||
                        movType == StockMovementType.DAMAGE_RESTORE.name ||
                        movType == StockMovementType.LOSS.name ||
                        movType.contains("DAMAGED") ||
                        movType.contains("WRITE_OFF") -> Permissions.INVENTORY_WRITE_OFF
                    movType.contains("PURCHASE") -> Permissions.PURCHASES_MANAGE
                    movType.contains("RETURN") -> Permissions.SALES_RETURN
                    movType.startsWith("SALE") || movType.startsWith("ORDER") -> Permissions.POS_SELL
                    else -> Permissions.INVENTORY_ADJUST
                }
            }

            SyncTableRegistry.TABLE_FINANCIAL_TRANSACTIONS -> {
                val txType = payload?.optString("type", "")?.uppercase().orEmpty()
                val refType = payload?.optString("referenceType", "")?.uppercase().orEmpty()
                when {
                    refType.contains("PURCHASE_RETURN") || txType.contains("PURCHASE_RETURN") ->
                        Permissions.PURCHASES_MANAGE
                    refType.contains("SALE_RETURN") || txType.contains("SALE_RETURN") ||
                        refType.contains("RETURN") || txType.contains("RETURN") -> Permissions.SALES_RETURN
                    refType.contains("SALE") || txType.contains("SALE") -> Permissions.POS_SELL
                    refType.contains("CUSTOMER") || txType.contains("COLLECTION") || txType.contains("CUSTOMER_PAYMENT") ->
                        Permissions.CUSTOMERS_COLLECT
                    refType.contains("PURCHASE") || refType.contains("SUPPLIER") || txType.contains("PURCHASE") || txType.contains("SUPPLIER") ->
                        Permissions.PURCHASES_MANAGE
                    refType.contains("TRANSFER") || txType.contains("TRANSFER") -> Permissions.ACCOUNTS_TRANSFER
                    else -> Permissions.EXPENSES_MANAGE
                }
            }

            SyncTableRegistry.TABLE_EXPENSES,
            SyncTableRegistry.TABLE_INCOMES -> Permissions.EXPENSES_MANAGE

            SyncTableRegistry.TABLE_ACCOUNTS -> Permissions.SETTINGS_EDIT
            SyncTableRegistry.TABLE_USERS -> Permissions.USERS_MANAGE
            SyncTableRegistry.TABLE_STORE_SETTINGS -> Permissions.SETTINGS_EDIT

            SyncTableRegistry.TABLE_SYNC_EVENTS -> {
                val evType = payload?.optString("eventType", "")?.uppercase().orEmpty()
                when (evType) {
                    SyncEventEntity.TYPE_SALE_VOID,
                    "VOID_SALE" -> Permissions.SALES_VOID
                    SyncEventEntity.TYPE_PURCHASE_VOID,
                    SyncEventEntity.TYPE_PURCHASE_RETURN_VOID,
                    "VOID_PURCHASE" -> Permissions.PURCHASES_MANAGE
                    SyncEventEntity.TYPE_ORDER_STATUS,
                    SyncEventEntity.TYPE_ORDER_EDIT -> Permissions.ORDERS_MANAGE
                    SyncEventEntity.TYPE_CUSTOMER_MERGE -> Permissions.CUSTOMERS_MANAGE
                    else -> Permissions.SETTINGS_EDIT
                }
            }

            SyncTableRegistry.TABLE_AUDIT_LOGS,
            SyncTableRegistry.TABLE_NOTES -> null

            else -> Permissions.SETTINGS_EDIT
        }
    }

    /**
     * يُقيّم ما إذا كان مسموحاً للجهاز الرئيسي بقبول السطر الوارد.
     */
    fun evaluate(
        line: SyncLogLine,
        deviceRole: LanDeviceRole,
        actingUser: UserEntity?
    ): LanPermissionDecision {
        val required = requiredPermissionForLine(line)

        if (actingUser == null) {
            return LanPermissionDecision(
                allowed = false,
                requiredPermission = required ?: "ACTIVE_USER",
                reasonAr = "لم يُعثر على المستخدم المنفّذ للعملية على الجهاز الرئيسي"
            )
        }
        if (!actingUser.isActive) {
            return LanPermissionDecision(
                allowed = false,
                requiredPermission = required ?: "ACTIVE_USER",
                reasonAr = "المستخدم «${actingUser.fullName.ifBlank { actingUser.username }}» غير نشط"
            )
        }

        if (required == null) {
            return LanPermissionDecision(allowed = true, requiredPermission = "ACTIVE_USER")
        }

        val deviceAllowed = allowedPermissionsForDeviceRole(deviceRole).contains(required)
        val userAllowed = actingUser.hasPermission(required)
        val permLabel = Permissions.getPermissionDescription(required)
        val userName = actingUser.fullName.ifBlank { actingUser.username }

        return when {
            !deviceAllowed && !userAllowed -> LanPermissionDecision(
                allowed = false,
                requiredPermission = required,
                reasonAr = "مرفوض: نوع الجهاز (${deviceRole.labelAr}) والمستخدم «$userName» كلاهما لا يملك صلاحية «$permLabel»"
            )
            !deviceAllowed -> LanPermissionDecision(
                allowed = false,
                requiredPermission = required,
                reasonAr = "مرفوض: نوع الجهاز (${deviceRole.labelAr}) لا يسمح بصلاحية «$permLabel» حتى لو كان المستخدم «$userName» يملكها"
            )
            !userAllowed -> LanPermissionDecision(
                allowed = false,
                requiredPermission = required,
                reasonAr = "مرفوض: المستخدم «$userName» لا يملك صلاحية «$permLabel» على هذا الجهاز"
            )
            else -> LanPermissionDecision(allowed = true, requiredPermission = required)
        }
    }
}
