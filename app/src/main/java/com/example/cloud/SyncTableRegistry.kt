package com.example.cloud

import com.example.util.EntityJsonCodec

enum class SyncTableKind {
    /** جداول البيانات الأساسية (LWW عبر HLC مع حذف منطقي Tombstones) */
    MASTER,
    /** جداول العمليات والحركات (Append-Only بمعرّفات UUID غير قابلة للتعديل) */
    OPERATIONAL,
    /** أحداث تغيير الحالة غير القابلة للتعديل (VOID / ORDER_STATUS) */
    EVENT
}

/**
 * تعريف جدول واحد مشمول في المزامنة الكاملة عبر Google Drive (`appDataFolder`).
 */
data class SyncTableSpec(
    val tableName: String,
    val labelAr: String,
    val kind: SyncTableKind,
    val excludedColumns: Set<String> = emptySet()
)

/**
 * إحصائيات محلية لكل جدول (عدد الصفوف المحلية وعدد التعديلات المعلّقة للرفع).
 */
data class SyncTableStats(
    val tableName: String,
    val labelAr: String,
    val kind: SyncTableKind = SyncTableKind.MASTER,
    val localCount: Int = 0,
    val pendingUploadCount: Int = 0,
    val lastSyncedAt: Long = 0L
)

/**
 * السجل الكامل لجميع الجداول المشمولة في المزامنة عبر Google Drive:
 * - 9 جداول أساسية (Master Data)
 * - 20 جدولاً تشغيلياً (Operational Append-Only)
 * - جدول أحداث الحالة (`sync_events`)
 * مرتّبة بعناية وفق المفاتيح الأجنبية (FK order).
 */
object SyncTableRegistry {

    // Master tables (9)
    const val TABLE_CATEGORIES = "categories"
    const val TABLE_SUPPLIERS = "suppliers"
    const val TABLE_PRODUCTS = "products"
    const val TABLE_SERVICE_RECIPE_ITEMS = "service_recipe_items"
    const val TABLE_CUSTOMERS = "customers"
    const val TABLE_ACCOUNTS = "accounts"
    const val TABLE_USERS = "users"
    const val TABLE_STORE_SETTINGS = "store_settings"
    const val TABLE_NOTES = "notes"
    const val TABLE_MEDIA_ASSETS = "media_assets"

    // Operational tables (20)
    const val TABLE_SALES = "sales"
    const val TABLE_SALE_ITEMS = "sale_items"
    const val TABLE_SALE_ITEM_MATERIALS = "sale_item_materials"
    const val TABLE_PURCHASES = "purchases"
    const val TABLE_PURCHASE_ITEMS = "purchase_items"
    const val TABLE_RETURNS = "returns"
    const val TABLE_RETURN_ITEMS = "return_items"
    const val TABLE_STOCK_MOVEMENTS = "stock_movements"
    const val TABLE_FINANCIAL_TRANSACTIONS = "financial_transactions"
    const val TABLE_CUSTOMER_LEDGER = "customer_ledger"
    const val TABLE_SUPPLIER_LEDGER = "supplier_ledger"
    const val TABLE_EXPENSES = "expenses"
    const val TABLE_INCOMES = "incomes"
    const val TABLE_ORDERS = "orders"
    const val TABLE_ORDER_ITEMS = "order_items"
    const val TABLE_ORDER_ITEM_MATERIALS = "order_item_materials"
    const val TABLE_ORDER_SHIPMENTS = "order_shipments"
    const val TABLE_INVENTORY_COUNTS = "inventory_counts"
    const val TABLE_INVENTORY_COUNT_ITEMS = "inventory_count_items"
    const val TABLE_AUDIT_LOGS = "audit_logs"
    const val TABLE_DAMAGED_STOCK_ENTRIES = "damaged_stock_entries"

    // Append-only state events (1)
    const val TABLE_SYNC_EVENTS = "sync_events"

    const val KEY_JOIN_IN_PROGRESS = "join_in_progress"
    const val KEY_JOIN_WIPE_COMPLETED = "join_wipe_completed"
    const val KEY_JOIN_PENDING_TABLES = "join_pending_tables"

    /** الحقول المشتقة المتغيرة على `sales` — لا تُزامَن بـ LWW بل يُعاد حسابها محلياً من المرتجعات والسداد وأحداث VOID. */
    val SALE_EXCLUDED_MUTABLE_COLUMNS: Set<String> = setOf(
        "status",
        "returnedAmount",
        "refundedCash",
        "debtOffsetAmount",
        "creditIssued",
        "paidAmount",
        "remainingAmount"
    )

    /** الحقول المشتقة المتغيرة على `purchases` — لا تُزامَن بـ LWW بل يُعاد حسابها محلياً من المدفوعات وأحداث VOID. */
    val PURCHASE_EXCLUDED_MUTABLE_COLUMNS: Set<String> = setOf(
        "status",
        "paidAmount",
        "remainingAmount"
    )

    val MASTER_TABLES: List<SyncTableSpec> = listOf(
        SyncTableSpec(
            tableName = TABLE_CATEGORIES,
            labelAr = "تصنيفات الأصناف",
            kind = SyncTableKind.MASTER
        ),
        SyncTableSpec(
            tableName = TABLE_SUPPLIERS,
            labelAr = "الموردون",
            kind = SyncTableKind.MASTER,
            excludedColumns = setOf("balance")
        ),
        SyncTableSpec(
            tableName = TABLE_PRODUCTS,
            labelAr = "الأصناف والخدمات والخامات",
            kind = SyncTableKind.MASTER,
            excludedColumns = setOf("currentStock", "imageUri")
        ),
        SyncTableSpec(
            tableName = TABLE_SERVICE_RECIPE_ITEMS,
            labelAr = "وصفات الخدمات",
            kind = SyncTableKind.MASTER
        ),
        SyncTableSpec(
            tableName = TABLE_CUSTOMERS,
            labelAr = "العملاء",
            kind = SyncTableKind.MASTER,
            excludedColumns = setOf("balance", "phoneNormalized")
        ),
        SyncTableSpec(
            tableName = TABLE_ACCOUNTS,
            labelAr = "الحسابات والخزائن",
            kind = SyncTableKind.MASTER,
            excludedColumns = setOf("balance")
        ),
        SyncTableSpec(
            tableName = TABLE_USERS,
            labelAr = "المستخدمون والصلاحيات",
            kind = SyncTableKind.MASTER,
            excludedColumns = EntityJsonCodec.USER_SYNC_EXCLUDED_FIELDS
        ),
        SyncTableSpec(
            tableName = TABLE_STORE_SETTINGS,
            labelAr = "إعدادات المتجر",
            kind = SyncTableKind.MASTER,
            excludedColumns = setOf("activeUserId", "sampleDataLoaded")
        ),
        SyncTableSpec(
            tableName = TABLE_NOTES,
            labelAr = "الملاحظات",
            kind = SyncTableKind.MASTER
        ),
        SyncTableSpec(
            tableName = TABLE_MEDIA_ASSETS,
            labelAr = "الوسائط والصور والمستندات",
            kind = SyncTableKind.MASTER
        )
    )

    val OPERATIONAL_TABLES: List<SyncTableSpec> = listOf(
        SyncTableSpec(
            tableName = TABLE_SALES,
            labelAr = "فواتير المبيعات",
            kind = SyncTableKind.OPERATIONAL,
            excludedColumns = SALE_EXCLUDED_MUTABLE_COLUMNS
        ),
        SyncTableSpec(
            tableName = TABLE_SALE_ITEMS,
            labelAr = "بنود المبيعات",
            kind = SyncTableKind.OPERATIONAL
        ),
        SyncTableSpec(
            tableName = TABLE_SALE_ITEM_MATERIALS,
            labelAr = "خامات المبيعات",
            kind = SyncTableKind.OPERATIONAL
        ),
        SyncTableSpec(
            tableName = TABLE_PURCHASES,
            labelAr = "فواتير المشتريات",
            kind = SyncTableKind.OPERATIONAL,
            excludedColumns = PURCHASE_EXCLUDED_MUTABLE_COLUMNS
        ),
        SyncTableSpec(
            tableName = TABLE_PURCHASE_ITEMS,
            labelAr = "بنود المشتريات",
            kind = SyncTableKind.OPERATIONAL
        ),
        SyncTableSpec(
            tableName = TABLE_RETURNS,
            labelAr = "المرتجعات",
            kind = SyncTableKind.OPERATIONAL
        ),
        SyncTableSpec(
            tableName = TABLE_RETURN_ITEMS,
            labelAr = "بنود المرتجعات",
            kind = SyncTableKind.OPERATIONAL
        ),
        SyncTableSpec(
            tableName = TABLE_STOCK_MOVEMENTS,
            labelAr = "حركات المخزون",
            kind = SyncTableKind.OPERATIONAL,
            excludedColumns = setOf("remainingStockAfter")
        ),
        SyncTableSpec(
            tableName = TABLE_FINANCIAL_TRANSACTIONS,
            labelAr = "المعاملات المالية",
            kind = SyncTableKind.OPERATIONAL
        ),
        SyncTableSpec(
            tableName = TABLE_CUSTOMER_LEDGER,
            labelAr = "كشف حساب العملاء",
            kind = SyncTableKind.OPERATIONAL,
            excludedColumns = setOf("runningBalance")
        ),
        SyncTableSpec(
            tableName = TABLE_SUPPLIER_LEDGER,
            labelAr = "كشف حساب الموردين",
            kind = SyncTableKind.OPERATIONAL,
            excludedColumns = setOf("runningBalance")
        ),
        SyncTableSpec(
            tableName = TABLE_EXPENSES,
            labelAr = "المصروفات",
            kind = SyncTableKind.OPERATIONAL,
            excludedColumns = setOf("receiptUri")
        ),
        SyncTableSpec(
            tableName = TABLE_INCOMES,
            labelAr = "الإيرادات",
            kind = SyncTableKind.OPERATIONAL
        ),
        SyncTableSpec(
            tableName = TABLE_ORDERS,
            labelAr = "الطلبات الأونلاين",
            kind = SyncTableKind.OPERATIONAL
        ),
        SyncTableSpec(
            tableName = TABLE_ORDER_ITEMS,
            labelAr = "بنود الطلبات",
            kind = SyncTableKind.OPERATIONAL
        ),
        SyncTableSpec(
            tableName = TABLE_ORDER_ITEM_MATERIALS,
            labelAr = "خامات الطلبات",
            kind = SyncTableKind.OPERATIONAL
        ),
        SyncTableSpec(
            tableName = TABLE_ORDER_SHIPMENTS,
            labelAr = "شحنات الطلبات",
            kind = SyncTableKind.OPERATIONAL,
            excludedColumns = setOf("printedCount", "lastPrintedAt")
        ),
        SyncTableSpec(
            tableName = TABLE_INVENTORY_COUNTS,
            labelAr = "جلسات الجرد",
            kind = SyncTableKind.OPERATIONAL
        ),
        SyncTableSpec(
            tableName = TABLE_INVENTORY_COUNT_ITEMS,
            labelAr = "بنود الجرد",
            kind = SyncTableKind.OPERATIONAL
        ),
        SyncTableSpec(
            tableName = TABLE_AUDIT_LOGS,
            labelAr = "سجل التدقيق",
            kind = SyncTableKind.OPERATIONAL
        ),
        SyncTableSpec(
            tableName = TABLE_DAMAGED_STOCK_ENTRIES,
            labelAr = "حركات رصيد التالف",
            kind = SyncTableKind.OPERATIONAL
        )
    )

    val EVENT_TABLES: List<SyncTableSpec> = listOf(
        SyncTableSpec(
            tableName = TABLE_SYNC_EVENTS,
            labelAr = "أحداث الحالة",
            kind = SyncTableKind.EVENT
        )
    )

    val ALL_TABLES: List<SyncTableSpec> = MASTER_TABLES + OPERATIONAL_TABLES + EVENT_TABLES

    /** للتوافق مع الكود الذي يشير إلى الجداول الأساسية. */
    val TABLES: List<SyncTableSpec> = MASTER_TABLES

    val TABLE_NAMES: List<String> = MASTER_TABLES.map { it.tableName }

    val ALL_TABLE_NAMES: List<String> = ALL_TABLES.map { it.tableName }

    val BY_TABLE_NAME: Map<String, SyncTableSpec> = ALL_TABLES.associateBy { it.tableName }

    /**
     * الجداول الداخلية المحلية لنظام المزامنة التي لا تُرفع بحد ذاتها كبيانات متجر (مُستثناة بشكل موثّق في اختبار اكتمال المخطط).
     */
    val DOCUMENTED_LOCAL_ONLY_TABLES: Set<String> = setOf(
        "sync_tombstones",
        "sync_state",
        "sync_outbox",
        "sync_conflicts",
        "inventory_count_drafts",
        "inventory_count_draft_items",
        "media_local_state",
        "lan_sync_log",
        "lan_peers",
        "lan_rejected_operations"
    )

    fun pushCursorKey(tableName: String): String = "push_cursor_$tableName"

    fun pullCursorKey(tableName: String): String = "pull_cursor_$tableName"
}
