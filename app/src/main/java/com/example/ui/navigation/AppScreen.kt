package com.example.ui.navigation

import com.example.data.model.Permissions
import com.example.data.model.UserEntity

sealed class AppScreen(val route: String, val title: String = route) {
    object Dashboard : AppScreen("dashboard", "الرئيسية")
    object Pos : AppScreen("pos", "نقطة البيع")
    object Products : AppScreen("products", "الأصناف")
    object Inventory : AppScreen("inventory", "المخزون")
    object More : AppScreen("more", "المزيد")

    // Sub-screens
    object Orders : AppScreen("orders", "الطلبات")
    object Purchases : AppScreen("purchases", "المشتريات")
    object Customers : AppScreen("customers", "العملاء")
    object Suppliers : AppScreen("suppliers", "الموردين")
    object Accounts : AppScreen("accounts", "الحسابات والخزائن")
    object ExpensesIncome : AppScreen("expenses_income", "المصروفات والإيرادات")
    object Returns : AppScreen("returns", "المرتجعات")
    object Reports : AppScreen("reports", "التقارير")
    object ActivityLog : AppScreen("activity_log", "سجل النشاطات")
    object Users : AppScreen("users", "المستخدمين والصلاحيات")
    object Backup : AppScreen("backup", "النسخ الاحتياطي")
    object Settings : AppScreen("settings", "الإعدادات")
    object About : AppScreen("about", "عن التطبيق")
    object BarcodePrint : AppScreen("barcode_print", "طباعة الباركود")

    companion object {
        /**
         * Centralized map (AppScreen -> required Permission, or null if open to any active logged-in user)
         */
        val screenPermissionMap: Map<AppScreen, String?> by lazy {
            mapOf(
                Dashboard to null,
                More to null,
                About to null,
                Pos to Permissions.POS_SELL,
                Products to Permissions.PRODUCTS_VIEW,
                Inventory to Permissions.INVENTORY_ADJUST,
                Orders to Permissions.ORDERS_MANAGE,
                Purchases to Permissions.PURCHASES_MANAGE,
                Customers to Permissions.CUSTOMERS_VIEW,
                Suppliers to Permissions.SUPPLIERS_MANAGE,
                Accounts to Permissions.ACCOUNTS_VIEW,
                ExpensesIncome to Permissions.EXPENSES_MANAGE,
                Returns to Permissions.SALES_RETURN,
                Reports to Permissions.REPORTS_SALES,
                ActivityLog to Permissions.AUDIT_VIEW,
                Users to Permissions.USERS_MANAGE,
                Backup to Permissions.BACKUP_RESTORE,
                Settings to Permissions.SETTINGS_EDIT,
                BarcodePrint to Permissions.PRODUCTS_VIEW
            )
        }

        val settingsAccessPermissions: Set<String> = setOf(
            Permissions.SETTINGS_EDIT,
            Permissions.USERS_MANAGE,
            Permissions.BACKUP_RESTORE,
            Permissions.DATA_WIPE
        )

        val screenPermissionsMap: Map<AppScreen, Set<String>> by lazy {
            screenPermissionMap.mapValues { (screen, perm) ->
                if (screen is Settings) {
                    settingsAccessPermissions
                } else if (perm != null) {
                    setOf(perm)
                } else {
                    emptySet()
                }
            }
        }

        val routePermissionMap: Map<String, String?> by lazy {
            screenPermissionMap.entries.associate { (k, v) -> k.route to v }
        }

        fun values(): List<AppScreen> = screenPermissionMap.keys.toList()

        fun requiredPermission(screen: AppScreen): String? = screenPermissionMap[screen]

        fun requiredPermissions(screen: AppScreen): Set<String> = screenPermissionsMap[screen] ?: emptySet()

        fun canAccess(user: UserEntity?, screen: AppScreen): Boolean {
            if (user == null || !user.isActive) return false
            val requiredSet = requiredPermissions(screen)
            if (requiredSet.isEmpty()) return true
            return requiredSet.any { user.hasPermission(it) }
        }

        fun fromRoute(route: String?): AppScreen? {
            if (route.isNullOrBlank()) return null
            return values().firstOrNull { it.route == route }
        }

        val Saver: androidx.compose.runtime.saveable.Saver<AppScreen, String> =
            androidx.compose.runtime.saveable.Saver(
                save = { it.route },
                restore = { route -> fromRoute(route) ?: Dashboard }
            )
    }
}


