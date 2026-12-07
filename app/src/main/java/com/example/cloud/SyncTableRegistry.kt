package com.example.cloud

import com.example.util.EntityJsonCodec

/**
 * تعريف جدول واحد مشمول في مزامنة البيانات الأساسية السحابية.
 * يطابق حصرياً المجموعات التسعة المعرّفة في `firestore.rules`.
 */
data class SyncTableSpec(
    val tableName: String,
    val collectionName: String,
    val labelAr: String,
    val primaryWriteOnly: Boolean = false,
    val excludedColumns: Set<String> = emptySet()
)

/**
 * إحصائيات محلية لكل جدول أساسي (عدد الصفوف المحلية وعدد التعديلات المعلّقة للرفع).
 */
data class SyncTableStats(
    val tableName: String,
    val labelAr: String,
    val localCount: Int = 0,
    val pendingUploadCount: Int = 0,
    val lastSyncedAt: Long = 0L
)

/**
 * سجل الجداول الأساسية التسعة المشمولة بالمزامنة السحابية مرتّبة بحسب المفاتيح الأجنبية (FK order).
 * لا تُضاف أي جداول خارج المجموعات التسعة المعتمدة في `firestore.rules`.
 */
object SyncTableRegistry {

    const val TABLE_CATEGORIES = "categories"
    const val TABLE_SUPPLIERS = "suppliers"
    const val TABLE_PRODUCTS = "products"
    const val TABLE_SERVICE_RECIPE_ITEMS = "service_recipe_items"
    const val TABLE_CUSTOMERS = "customers"
    const val TABLE_ACCOUNTS = "accounts"
    const val TABLE_USERS = "users"
    const val TABLE_STORE_SETTINGS = "store_settings"
    const val TABLE_NOTES = "notes"

    const val KEY_JOIN_IN_PROGRESS = "join_in_progress"
    const val KEY_JOIN_WIPE_COMPLETED = "join_wipe_completed"
    const val KEY_JOIN_PENDING_TABLES = "join_pending_tables"

    /**
     * الترتيب يراعي المفاتيح الأجنبية:
     * التصنيفات -> الموردون -> الأصناف -> وصفات الخدمات -> العملاء -> الحسابات -> المستخدمون -> الإعدادات -> الملاحظات.
     */
    val TABLES: List<SyncTableSpec> = listOf(
        SyncTableSpec(
            tableName = TABLE_CATEGORIES,
            collectionName = "t_categories",
            labelAr = "تصنيفات الأصناف"
        ),
        SyncTableSpec(
            tableName = TABLE_SUPPLIERS,
            collectionName = "t_suppliers",
            labelAr = "الموردون",
            excludedColumns = setOf("balance")
        ),
        SyncTableSpec(
            tableName = TABLE_PRODUCTS,
            collectionName = "t_products",
            labelAr = "الأصناف والخدمات والخامات",
            excludedColumns = setOf("currentStock", "imageUri")
        ),
        SyncTableSpec(
            tableName = TABLE_SERVICE_RECIPE_ITEMS,
            collectionName = "t_service_recipe_items",
            labelAr = "وصفات الخدمات"
        ),
        SyncTableSpec(
            tableName = TABLE_CUSTOMERS,
            collectionName = "t_customers",
            labelAr = "العملاء",
            excludedColumns = setOf("balance")
        ),
        SyncTableSpec(
            tableName = TABLE_ACCOUNTS,
            collectionName = "t_accounts",
            labelAr = "الحسابات والخزائن",
            excludedColumns = setOf("balance")
        ),
        SyncTableSpec(
            tableName = TABLE_USERS,
            collectionName = "t_users",
            labelAr = "المستخدمون والصلاحيات",
            primaryWriteOnly = true,
            excludedColumns = EntityJsonCodec.USER_SENSITIVE_FIELDS
        ),
        SyncTableSpec(
            tableName = TABLE_STORE_SETTINGS,
            collectionName = "t_store_settings",
            labelAr = "إعدادات المتجر",
            excludedColumns = setOf("activeUserId")
        ),
        SyncTableSpec(
            tableName = TABLE_NOTES,
            collectionName = "t_notes",
            labelAr = "الملاحظات"
        )
    )

    val TABLE_NAMES: List<String> = TABLES.map { it.tableName }

    val BY_TABLE_NAME: Map<String, SyncTableSpec> = TABLES.associateBy { it.tableName }

    val BY_COLLECTION_NAME: Map<String, SyncTableSpec> = TABLES.associateBy { it.collectionName }

    val ALLOWED_COLLECTIONS: Set<String> = TABLES.map { it.collectionName }.toSet()

    fun pushCursorKey(tableName: String): String = "push_cursor_$tableName"

    fun pullCursorKey(tableName: String): String = "pull_cursor_$tableName"

    fun lastPullServerTimeKey(tableName: String): String = "last_pull_server_ts_$tableName"
}
