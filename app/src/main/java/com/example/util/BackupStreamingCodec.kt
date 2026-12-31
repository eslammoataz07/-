package com.example.util

import android.database.Cursor
import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import android.util.Log
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteStatement
import com.example.core.security.AuthManager
import com.example.data.local.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.AccountType
import com.example.data.model.CustomerType
import com.example.data.model.ItemType
import com.example.data.model.NoteColorKey
import com.example.data.model.OrderStatus
import com.example.data.model.Permissions
import com.example.data.model.PriceTier
import com.example.data.model.ReturnType
import com.example.data.model.SaleStatus
import com.example.data.model.StoreSettingsEntity
import com.example.data.model.TransactionType
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import java.io.InputStream
import java.io.InputStreamReader
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.UUID

/**
 * Low-memory, streaming JSON codec for full database backups and restores.
 *
 * - **Export**: Keyset-paginated (`WHERE id > ? ORDER BY id ASC LIMIT ?`, default page size 2000)
 *   directly from SQLite cursors into [JsonWriter] — zero Room entity or JSONObject list allocation.
 * - **Verify**: Single-pass [DigestInputStream] (SHA-256) + strict [JsonReader] validating syntax,
 *   schema version, optional core table presence, exact EOF, and record counts into [BackupRecordSummary].
 * - **Restore**: Streams arrays via strict [JsonReader] directly into precompiled [SupportSQLiteStatement]s
 *   inside the caller's single atomic transaction, preserving all existing safeguards (legacy defaults,
 *   settings sanitization, phone normalization, payment method backfill, user credential preservation,
 *   active admin & default cash account guarantees).
 */
internal object BackupStreamingCodec {

    const val DEFAULT_PAGE_SIZE = 2000
    const val SUPPORTED_BACKUP_VERSION = 2

    private enum class ColType {
        STRING,
        NULLABLE_STRING,
        LONG,
        NULLABLE_LONG,
        INT,
        DOUBLE,
        NULLABLE_DOUBLE,
        BOOLEAN
    }

    private data class ColDef(
        val name: String,
        val type: ColType,
        val defaultString: String = "",
        val defaultLong: Long = 0L,
        val defaultInt: Int = 0,
        val defaultDouble: Double = 0.0,
        val defaultBool: Boolean = false
    )

    private data class TableDef(
        val jsonKey: String,
        val tableName: String,
        val columns: List<ColDef>,
        val insertVerb: String = "INSERT OR REPLACE"
    ) {
        val selectColumnsSql: String = columns.joinToString(", ") { "`${it.name}`" }
        val insertSql: String =
            "$insertVerb INTO `$tableName` (${columns.joinToString(", ") { "`${it.name}`" }}) " +
                "VALUES (${columns.joinToString(", ") { "?" }})"
        val columnIndexByName: Map<String, Int> = columns.withIndex().associate { (i, c) -> c.name to i }
    }

    private fun s(name: String, def: String = "") = ColDef(name, ColType.STRING, defaultString = def)
    private fun ns(name: String) = ColDef(name, ColType.NULLABLE_STRING)
    private fun l(name: String, def: Long = 0L) = ColDef(name, ColType.LONG, defaultLong = def)
    private fun nl(name: String) = ColDef(name, ColType.NULLABLE_LONG)
    private fun i(name: String, def: Int = 0) = ColDef(name, ColType.INT, defaultInt = def)
    private fun d(name: String, def: Double = 0.0) = ColDef(name, ColType.DOUBLE, defaultDouble = def)
    private fun nd(name: String) = ColDef(name, ColType.NULLABLE_DOUBLE)
    private fun b(name: String, def: Boolean = false) = ColDef(name, ColType.BOOLEAN, defaultBool = def)

    // Exact export order & schema-aligned columns matching BackupHelper v2 + AppDatabase v24
    private val PRODUCTS_DEF = TableDef(
        jsonKey = "products",
        tableName = "products",
        columns = listOf(
            s("id"), s("name"), s("sku"), s("barcode"), s("description"),
            ns("categoryId"), s("brand"),
            d("buyPrice"), d("sellPrice"), d("wholesalePrice"), d("specialPrice"),
            d("minAllowedPrice"), d("minStock", 5.0), d("maxStock", 1000.0), d("currentStock"),
            s("unit", "قطعة"), b("allowDecimalQty"), ns("supplierId"),
            b("isActive", true), b("hasExpiry"), nl("expiryDate"), s("batchNumber"),
            ns("imageUri"), s("itemType", ItemType.PRODUCT.name), s("recipeNotes"),
            l("createdAt"), l("updatedAt"), ns("deviceId")
        )
    )

    private val CATEGORIES_DEF = TableDef(
        jsonKey = "categories",
        tableName = "categories",
        columns = listOf(
            s("id"), s("name"), s("description"), ns("parentId"),
            s("iconName", "category"), l("createdAt"), l("updatedAt"), ns("deviceId")
        )
    )

    private val CUSTOMERS_DEF = TableDef(
        jsonKey = "customers",
        tableName = "customers",
        columns = listOf(
            s("id"), s("name"), s("phone"), s("phoneNormalized"), s("whatsapp"),
            s("email"), s("address"), s("notes"), d("balance"), d("creditLimit"),
            i("creditDays"), b("isUnreliable"), s("unreliableReason"),
            s("customerType", CustomerType.RETAIL.name),
            s("defaultPriceTier", PriceTier.RETAIL.name),
            d("defaultDiscountPercent"),
            b("isActive", true), l("createdAt"), l("updatedAt"), ns("deviceId")
        )
    )

    // Export omits derived phoneNormalized to match legacy BackupHelper JSON keys exactly
    private val CUSTOMERS_EXPORT_COLS = CUSTOMERS_DEF.columns.filter { it.name != "phoneNormalized" }

    private val SUPPLIERS_DEF = TableDef(
        jsonKey = "suppliers",
        tableName = "suppliers",
        columns = listOf(
            s("id"), s("name"), s("phone"), s("whatsapp"), s("email"),
            s("address"), s("notes"), d("balance"), b("isActive", true),
            l("createdAt"), l("updatedAt"), ns("deviceId")
        )
    )

    private val ACCOUNTS_DEF = TableDef(
        jsonKey = "accounts",
        tableName = "accounts",
        columns = listOf(
            s("id"), s("name"), s("type", AccountType.CASH_DRAWER.name), d("balance"),
            s("accountNumber"), s("notes"), b("isDefault"),
            l("createdAt"), l("updatedAt"), ns("deviceId")
        )
    )

    private val SALES_DEF = TableDef(
        jsonKey = "sales",
        tableName = "sales",
        insertVerb = "INSERT OR IGNORE",
        columns = listOf(
            s("id"), l("invoiceNumber"), ns("customerId"), s("customerName", "عميل نقدي"),
            d("totalAmount"), d("discountAmount"), d("taxAmount"), d("finalAmount"),
            d("paidAmount"), d("remainingAmount"), d("paidAtSale"), d("creditAtSale"),
            d("returnedAmount"), d("refundedCash"), d("debtOffsetAmount"), d("creditIssued"),
            s("paymentMethod", "نقدي"), ns("accountId"),
            s("status", SaleStatus.COMPLETED.name), s("notes"),
            s("userId"), s("userName"), l("createdAt"), nl("dueDate")
        )
    )

    private val SALE_ITEMS_DEF = TableDef(
        jsonKey = "sale_items",
        tableName = "sale_items",
        columns = listOf(
            s("id"), s("saleId"), s("productId"), s("productName"), s("sku"),
            d("unitPrice"), d("buyCost"), d("quantity", 1.0), d("discount"),
            d("subtotal"), s("itemType", ItemType.PRODUCT.name), s("notes"),
            s("priceTier", PriceTier.RETAIL.name)
        )
    )

    private val PURCHASES_DEF = TableDef(
        jsonKey = "purchases",
        tableName = "purchases",
        columns = listOf(
            s("id"), l("invoiceNumber"), ns("supplierId"), s("supplierName", "مورد عام"),
            d("totalAmount"), d("discountAmount"), d("taxAmount"), d("shippingCost"),
            d("finalAmount"), d("paidAmount"), d("remainingAmount"),
            d("paidAtPurchase"), d("creditAtPurchase"),
            s("paymentMethod", "نقدي"), ns("accountId"), s("status", "COMPLETED"),
            s("notes"), s("userId"), s("userName"), l("createdAt")
        )
    )

    private val PURCHASE_ITEMS_DEF = TableDef(
        jsonKey = "purchase_items",
        tableName = "purchase_items",
        columns = listOf(
            s("id"), s("purchaseId"), s("productId"), s("productName"),
            d("unitBuyPrice"), d("quantity", 1.0), d("subtotal")
        )
    )

    private val EXPENSES_DEF = TableDef(
        jsonKey = "expenses",
        tableName = "expenses",
        columns = listOf(
            s("id"), s("category"), d("amount"), s("accountId"), s("accountName"),
            s("notes"), ns("receiptUri"), s("userId"), l("date"), ns("orderId")
        )
    )

    private val INCOMES_DEF = TableDef(
        jsonKey = "incomes",
        tableName = "incomes",
        columns = listOf(
            s("id"), s("source"), d("amount"), s("accountId"), s("accountName"),
            s("notes"), s("userId"), l("date")
        )
    )

    private val RETURNS_DEF = TableDef(
        jsonKey = "returns",
        tableName = "returns",
        insertVerb = "INSERT OR IGNORE",
        columns = listOf(
            s("id"), l("returnNumber"), s("type", ReturnType.SALE_RETURN.name),
            ns("originalInvoiceId"), l("originalInvoiceNumber"),
            ns("entityId"), s("entityName"),
            d("totalAmount"), d("cashRefunded"), d("debtOffset"), d("creditIssued"),
            s("refundMethod", "نقدي"), ns("accountId"), s("reason"),
            s("userId"), s("userName"), l("createdAt")
        )
    )

    private val RETURN_ITEMS_DEF = TableDef(
        jsonKey = "return_items",
        tableName = "return_items",
        columns = listOf(
            s("id"), s("returnId"), s("productId"), s("productName"),
            d("quantity", 1.0), d("unitPrice"), d("subtotal"),
            s("saleItemId"), s("itemType", ItemType.PRODUCT.name),
            d("unitCost"), d("netUnitPrice"), d("taxPortion")
        )
    )

    private val FINANCIAL_TX_DEF = TableDef(
        jsonKey = "financial_transactions",
        tableName = "financial_transactions",
        columns = listOf(
            s("id"), s("accountId"), ns("targetAccountId"), s("type"),
            d("amount"), ns("referenceId"), s("referenceNumber"),
            s("category"), s("paymentMethod"), s("notes"), s("userId"), l("date")
        )
    )

    private val STOCK_MOVEMENTS_DEF = TableDef(
        jsonKey = "stock_movements",
        tableName = "stock_movements",
        columns = listOf(
            s("id"), s("productId"), s("productName"), s("type"),
            d("quantityChange"), d("remainingStockAfter"),
            ns("referenceId"), s("referenceNumber"), s("notes"), s("userId"), l("date")
        )
    )

    private val ORDERS_DEF = TableDef(
        jsonKey = "orders",
        tableName = "orders",
        columns = listOf(
            s("id"), l("orderNumber", 2000L), ns("customerId"),
            s("customerName"), s("customerPhone"), s("address"),
            s("source", "WhatsApp"), s("status", OrderStatus.NEW.name),
            d("itemsTotal"), d("shippingCost"), d("discount"), d("finalAmount"),
            s("paymentMethod", "عند الاستلام"), s("paymentStatus", "UNPAID"),
            s("notes"), ns("saleId"), l("createdAt"), nl("deliveredAt"), l("updatedAt"),
            d("depositAmount", 0.0), ns("depositAccountId"), ns("depositTxId"),
            s("depositResolution", ""), nd("actualShippingCost"),
            ns("shippingExpenseId"), ns("deliveryAccountId")
        )
    )

    private val ORDER_ITEMS_DEF = TableDef(
        jsonKey = "order_items",
        tableName = "order_items",
        columns = listOf(
            s("id"), s("orderId"), s("productId"), s("productName"),
            d("unitPrice"), nd("buyCost"), d("quantity", 1.0), d("discount"),
            d("subtotal"), s("itemType", ItemType.PRODUCT.name), s("notes"),
            s("priceTier", PriceTier.RETAIL.name)
        )
    )

    private val ORDER_SHIPMENTS_DEF = TableDef(
        jsonKey = "order_shipments",
        tableName = "order_shipments",
        insertVerb = "INSERT OR IGNORE",
        columns = listOf(
            s("id"), s("orderId"), s("shippingCompany"), s("trackingNumber"),
            s("trackingUrl"), s("receiverPhone2"), s("governorate"), s("city"),
            i("parcelCount", 1), nd("weightKg"), d("codAmount"),
            b("allowOpenPackage"), b("isFragile"), s("deliveryNotes"),
            b("showItemsOnLabel", true), l("createdAt"), l("updatedAt"),
            i("printedCount"), nl("lastPrintedAt")
        )
    )

    private val ORDER_ITEM_MATERIALS_DEF = TableDef(
        jsonKey = "order_item_materials",
        tableName = "order_item_materials",
        columns = listOf(
            s("id"), s("orderId"), s("orderItemId"), s("materialId"),
            s("materialName"), d("quantity"), d("unitCost"), d("totalCost"), s("unit")
        )
    )

    private val NOTES_DEF = TableDef(
        jsonKey = "notes",
        tableName = "notes",
        columns = listOf(
            s("id"), s("title"), s("content"), s("colorKey", NoteColorKey.DEFAULT.name),
            b("isPinned"), b("isArchived"), b("isChecklist"), s("checklistJson", "[]"),
            s("ownerUserId"), s("ownerName"), b("isShared"), nl("reminderAt"),
            l("createdAt"), l("updatedAt"), nl("deletedAt"), ns("deviceId")
        )
    )

    // Metadata ONLY — image/PDF blobs are NEVER included in regular DB backups
    private val MEDIA_ASSETS_DEF = TableDef(
        jsonKey = "media_assets",
        tableName = "media_assets",
        columns = listOf(
            s("id"), s("ownerType", "PRODUCT"), s("ownerId"), s("kind", "IMAGE"),
            i("sortOrder"), b("isPrimary"), s("mime", "image/jpeg"),
            l("sizeBytes"), i("width"), i("height"), i("pageCount", 1),
            s("contentHash"), s("thumbHash"), s("displayName"),
            l("createdAt"), s("createdBy"), l("updatedAt"), b("deleted"), ns("deviceId")
        )
    )

    // Export NEVER includes sensitive user credential fields
    private val USERS_EXPORT_COLS = listOf(
        s("id"), s("username"), s("fullName"), s("role"),
        s("permissions"), b("isActive", true), l("createdAt"), l("updatedAt"), ns("deviceId")
    )

    private val SERVICE_RECIPE_ITEMS_DEF = TableDef(
        jsonKey = "service_recipe_items",
        tableName = "service_recipe_items",
        columns = listOf(
            s("id"), s("serviceId"), s("materialId"), s("materialName"),
            d("quantityPerUnit", 1.0), s("unit"), l("updatedAt"), ns("deviceId")
        )
    )

    private val SALE_ITEM_MATERIALS_DEF = TableDef(
        jsonKey = "sale_item_materials",
        tableName = "sale_item_materials",
        columns = listOf(
            s("id"), s("saleId"), s("saleItemId"), s("materialId"),
            s("materialName"), d("quantityConsumed"), d("unitCost"), d("totalCost"), s("unit")
        )
    )

    private val CUSTOMER_LEDGER_DEF = TableDef(
        jsonKey = "customer_ledger",
        tableName = "customer_ledger",
        columns = listOf(
            s("id"), s("customerId"), l("date"), s("type"), ns("refId"),
            s("refNumber"), d("debit"), d("credit"), d("runningBalance"),
            s("userId"), s("notes")
        )
    )

    private val SUPPLIER_LEDGER_DEF = TableDef(
        jsonKey = "supplier_ledger",
        tableName = "supplier_ledger",
        columns = listOf(
            s("id"), s("supplierId"), l("date"), s("type"), ns("refId"),
            s("refNumber"), d("debit"), d("credit"), d("runningBalance"),
            s("userId"), s("notes")
        )
    )

    private val AUDIT_LOGS_DEF = TableDef(
        jsonKey = "audit_logs",
        tableName = "audit_logs",
        columns = listOf(
            s("id"), s("action"), s("details"), s("userId"), s("userName"), l("timestamp")
        )
    )

    private val INVENTORY_COUNTS_DEF = TableDef(
        jsonKey = "inventory_counts",
        tableName = "inventory_counts",
        columns = listOf(
            s("id"), s("title"), ns("categoryId"),
            d("totalSystemQty"), d("totalActualQty"), d("totalVarianceQty"),
            s("status", "APPROVED"), s("notes"), s("userId"), l("date")
        )
    )

    private val INVENTORY_COUNT_ITEMS_DEF = TableDef(
        jsonKey = "inventory_count_items",
        tableName = "inventory_count_items",
        columns = listOf(
            s("id"), s("countId"), s("productId"), s("productName"),
            d("systemQty"), d("actualQty"), d("varianceQty"), d("unitCost")
        )
    )

    private val DAMAGED_STOCK_ENTRIES_DEF = TableDef(
        jsonKey = "damaged_stock_entries",
        tableName = "damaged_stock_entries",
        columns = listOf(
            s("id"), s("productId"), s("productName"),
            s("kind", "DAMAGE"), d("quantity"), d("unitCost"),
            s("reason", "OTHER"), s("notes"), ns("sourceEntryId"),
            l("createdAt"), s("createdBy"), s("deviceId")
        )
    )

    private val ALL_RESTORE_TABLES: Map<String, TableDef> = listOf(
        CATEGORIES_DEF,
        PRODUCTS_DEF,
        SERVICE_RECIPE_ITEMS_DEF,
        CUSTOMERS_DEF,
        CUSTOMER_LEDGER_DEF,
        SUPPLIERS_DEF,
        SUPPLIER_LEDGER_DEF,
        ACCOUNTS_DEF,
        SALES_DEF,
        SALE_ITEMS_DEF,
        SALE_ITEM_MATERIALS_DEF,
        PURCHASES_DEF,
        PURCHASE_ITEMS_DEF,
        RETURNS_DEF,
        RETURN_ITEMS_DEF,
        EXPENSES_DEF,
        INCOMES_DEF,
        FINANCIAL_TX_DEF,
        STOCK_MOVEMENTS_DEF,
        ORDERS_DEF,
        ORDER_ITEMS_DEF,
        ORDER_SHIPMENTS_DEF,
        ORDER_ITEM_MATERIALS_DEF,
        NOTES_DEF,
        MEDIA_ASSETS_DEF,
        AUDIT_LOGS_DEF,
        INVENTORY_COUNTS_DEF,
        INVENTORY_COUNT_ITEMS_DEF,
        DAMAGED_STOCK_ENTRIES_DEF
    ).associateBy { it.jsonKey }

    // Exposed strictly for schema-guard tests
    internal fun getBackupSchemaCoverage(): Map<String, Set<String>> {
        val map = LinkedHashMap<String, Set<String>>()
        for (def in ALL_RESTORE_TABLES.values) {
            map[def.tableName] = def.columns.map { it.name }.toSet()
        }
        map["users"] = USERS_EXPORT_COLS.map { it.name }.toSet()
        return map
    }

    // -------------------------------------------------------------------------
    // Streaming Export (Keyset Pagination -> JsonWriter)
    // -------------------------------------------------------------------------

    suspend fun writeFullBackupJson(
        db: AppDatabase,
        writer: JsonWriter,
        pageSize: Int = DEFAULT_PAGE_SIZE,
        exportedAt: Long = System.currentTimeMillis(),
        checkCancelled: () -> Unit = {}
    ): BackupRecordSummary {
        val sdb = db.openHelper.readableDatabase
        val counts = HashMap<String, Int>(32)
        var hasStoreSettings = false

        writer.beginObject()
        writer.name("version").value(SUPPORTED_BACKUP_VERSION)
        writer.name("exportedAt").value(exportedAt)
        writer.name("appName").value("متجري")

        // Exact same key order as legacy BackupHelper.createFullBackupJson
        counts["products"] = writeTableKeyset(sdb, writer, PRODUCTS_DEF.jsonKey, PRODUCTS_DEF.tableName, PRODUCTS_DEF.columns, pageSize, checkCancelled)
        counts["categories"] = writeTableKeyset(sdb, writer, CATEGORIES_DEF.jsonKey, CATEGORIES_DEF.tableName, CATEGORIES_DEF.columns, pageSize, checkCancelled)
        counts["customers"] = writeTableKeyset(sdb, writer, CUSTOMERS_DEF.jsonKey, CUSTOMERS_DEF.tableName, CUSTOMERS_EXPORT_COLS, pageSize, checkCancelled)
        counts["suppliers"] = writeTableKeyset(sdb, writer, SUPPLIERS_DEF.jsonKey, SUPPLIERS_DEF.tableName, SUPPLIERS_DEF.columns, pageSize, checkCancelled)
        counts["accounts"] = writeTableKeyset(sdb, writer, ACCOUNTS_DEF.jsonKey, ACCOUNTS_DEF.tableName, ACCOUNTS_DEF.columns, pageSize, checkCancelled)
        counts["sales"] = writeTableKeyset(sdb, writer, SALES_DEF.jsonKey, SALES_DEF.tableName, SALES_DEF.columns, pageSize, checkCancelled)
        counts["sale_items"] = writeTableKeyset(sdb, writer, SALE_ITEMS_DEF.jsonKey, SALE_ITEMS_DEF.tableName, SALE_ITEMS_DEF.columns, pageSize, checkCancelled)
        counts["purchases"] = writeTableKeyset(sdb, writer, PURCHASES_DEF.jsonKey, PURCHASES_DEF.tableName, PURCHASES_DEF.columns, pageSize, checkCancelled)
        counts["purchase_items"] = writeTableKeyset(sdb, writer, PURCHASE_ITEMS_DEF.jsonKey, PURCHASE_ITEMS_DEF.tableName, PURCHASE_ITEMS_DEF.columns, pageSize, checkCancelled)
        counts["expenses"] = writeTableKeyset(sdb, writer, EXPENSES_DEF.jsonKey, EXPENSES_DEF.tableName, EXPENSES_DEF.columns, pageSize, checkCancelled)
        counts["incomes"] = writeTableKeyset(sdb, writer, INCOMES_DEF.jsonKey, INCOMES_DEF.tableName, INCOMES_DEF.columns, pageSize, checkCancelled)
        counts["returns"] = writeTableKeyset(sdb, writer, RETURNS_DEF.jsonKey, RETURNS_DEF.tableName, RETURNS_DEF.columns, pageSize, checkCancelled)
        counts["return_items"] = writeTableKeyset(sdb, writer, RETURN_ITEMS_DEF.jsonKey, RETURN_ITEMS_DEF.tableName, RETURN_ITEMS_DEF.columns, pageSize, checkCancelled)
        counts["financial_transactions"] = writeTableKeyset(sdb, writer, FINANCIAL_TX_DEF.jsonKey, FINANCIAL_TX_DEF.tableName, FINANCIAL_TX_DEF.columns, pageSize, checkCancelled)
        counts["stock_movements"] = writeTableKeyset(sdb, writer, STOCK_MOVEMENTS_DEF.jsonKey, STOCK_MOVEMENTS_DEF.tableName, STOCK_MOVEMENTS_DEF.columns, pageSize, checkCancelled)

        // 16. Store Settings (single row object)
        checkCancelled()
        val settings = db.storeSettingsDao().getSettings()
        if (settings != null) {
            hasStoreSettings = true
            writer.name("store_settings")
            writeJsonObject(writer, EntityJsonCodec.encodeStoreSettings(settings))
        }

        counts["orders"] = writeTableKeyset(sdb, writer, ORDERS_DEF.jsonKey, ORDERS_DEF.tableName, ORDERS_DEF.columns, pageSize, checkCancelled)
        counts["order_items"] = writeTableKeyset(sdb, writer, ORDER_ITEMS_DEF.jsonKey, ORDER_ITEMS_DEF.tableName, ORDER_ITEMS_DEF.columns, pageSize, checkCancelled)
        counts["order_shipments"] = writeTableKeyset(sdb, writer, ORDER_SHIPMENTS_DEF.jsonKey, ORDER_SHIPMENTS_DEF.tableName, ORDER_SHIPMENTS_DEF.columns, pageSize, checkCancelled)
        counts["order_item_materials"] = writeTableKeyset(sdb, writer, ORDER_ITEM_MATERIALS_DEF.jsonKey, ORDER_ITEM_MATERIALS_DEF.tableName, ORDER_ITEM_MATERIALS_DEF.columns, pageSize, checkCancelled)
        counts["notes"] = writeTableKeyset(sdb, writer, NOTES_DEF.jsonKey, NOTES_DEF.tableName, NOTES_DEF.columns, pageSize, checkCancelled)
        counts["media_assets"] = writeTableKeyset(sdb, writer, MEDIA_ASSETS_DEF.jsonKey, MEDIA_ASSETS_DEF.tableName, MEDIA_ASSETS_DEF.columns, pageSize, checkCancelled)
        counts["users"] = writeTableKeyset(sdb, writer, "users", "users", USERS_EXPORT_COLS, pageSize, checkCancelled)
        counts["service_recipe_items"] = writeTableKeyset(sdb, writer, SERVICE_RECIPE_ITEMS_DEF.jsonKey, SERVICE_RECIPE_ITEMS_DEF.tableName, SERVICE_RECIPE_ITEMS_DEF.columns, pageSize, checkCancelled)
        counts["sale_item_materials"] = writeTableKeyset(sdb, writer, SALE_ITEM_MATERIALS_DEF.jsonKey, SALE_ITEM_MATERIALS_DEF.tableName, SALE_ITEM_MATERIALS_DEF.columns, pageSize, checkCancelled)
        counts["customer_ledger"] = writeTableKeyset(sdb, writer, CUSTOMER_LEDGER_DEF.jsonKey, CUSTOMER_LEDGER_DEF.tableName, CUSTOMER_LEDGER_DEF.columns, pageSize, checkCancelled)
        counts["supplier_ledger"] = writeTableKeyset(sdb, writer, SUPPLIER_LEDGER_DEF.jsonKey, SUPPLIER_LEDGER_DEF.tableName, SUPPLIER_LEDGER_DEF.columns, pageSize, checkCancelled)
        counts["audit_logs"] = writeTableKeyset(sdb, writer, AUDIT_LOGS_DEF.jsonKey, AUDIT_LOGS_DEF.tableName, AUDIT_LOGS_DEF.columns, pageSize, checkCancelled)
        counts["inventory_counts"] = writeTableKeyset(sdb, writer, INVENTORY_COUNTS_DEF.jsonKey, INVENTORY_COUNTS_DEF.tableName, INVENTORY_COUNTS_DEF.columns, pageSize, checkCancelled)
        counts["inventory_count_items"] = writeTableKeyset(sdb, writer, INVENTORY_COUNT_ITEMS_DEF.jsonKey, INVENTORY_COUNT_ITEMS_DEF.tableName, INVENTORY_COUNT_ITEMS_DEF.columns, pageSize, checkCancelled)
        counts["damaged_stock_entries"] = writeTableKeyset(sdb, writer, DAMAGED_STOCK_ENTRIES_DEF.jsonKey, DAMAGED_STOCK_ENTRIES_DEF.tableName, DAMAGED_STOCK_ENTRIES_DEF.columns, pageSize, checkCancelled)

        writer.endObject()
        writer.flush()

        return BackupRecordSummary(
            productsCount = counts["products"] ?: 0,
            categoriesCount = counts["categories"] ?: 0,
            customersCount = counts["customers"] ?: 0,
            suppliersCount = counts["suppliers"] ?: 0,
            accountsCount = counts["accounts"] ?: 0,
            salesCount = counts["sales"] ?: 0,
            saleItemsCount = counts["sale_items"] ?: 0,
            purchasesCount = counts["purchases"] ?: 0,
            purchaseItemsCount = counts["purchase_items"] ?: 0,
            returnsCount = counts["returns"] ?: 0,
            returnItemsCount = counts["return_items"] ?: 0,
            expensesCount = counts["expenses"] ?: 0,
            incomesCount = counts["incomes"] ?: 0,
            financialTransactionsCount = counts["financial_transactions"] ?: 0,
            stockMovementsCount = counts["stock_movements"] ?: 0,
            ordersCount = counts["orders"] ?: 0,
            orderItemsCount = counts["order_items"] ?: 0,
            usersCount = counts["users"] ?: 0,
            serviceRecipeItemsCount = counts["service_recipe_items"] ?: 0,
            saleItemMaterialsCount = counts["sale_item_materials"] ?: 0,
            customerLedgerCount = counts["customer_ledger"] ?: 0,
            supplierLedgerCount = counts["supplier_ledger"] ?: 0,
            auditLogsCount = counts["audit_logs"] ?: 0,
            inventoryCountsCount = counts["inventory_counts"] ?: 0,
            inventoryCountItemsCount = counts["inventory_count_items"] ?: 0,
            hasStoreSettings = hasStoreSettings
        )
    }

    private fun writeTableKeyset(
        sdb: SupportSQLiteDatabase,
        writer: JsonWriter,
        jsonKey: String,
        tableName: String,
        columns: List<ColDef>,
        pageSize: Int,
        checkCancelled: () -> Unit
    ): Int {
        val safePageSize = pageSize.coerceIn(100, 10_000)
        val selectCols = columns.joinToString(", ") { "`${it.name}`" }
        val firstSql = "SELECT $selectCols FROM `$tableName` ORDER BY `id` ASC LIMIT $safePageSize"
        val nextSql = "SELECT $selectCols FROM `$tableName` WHERE `id` > ? ORDER BY `id` ASC LIMIT $safePageSize"
        val idColIdx = columns.indexOfFirst { it.name == "id" }.coerceAtLeast(0)

        writer.name(jsonKey)
        writer.beginArray()
        var totalRows = 0
        var lastId: String? = null

        while (true) {
            checkCancelled()
            val cursor: Cursor = if (lastId == null) {
                sdb.query(firstSql)
            } else {
                sdb.query(nextSql, arrayOf(lastId))
            }
            var pageRows = 0
            cursor.use { c ->
                while (c.moveToNext()) {
                    writer.beginObject()
                    for (idx in columns.indices) {
                        val col = columns[idx]
                        writer.name(col.name)
                        writeCursorValue(writer, c, idx, col.type)
                    }
                    writer.endObject()
                    lastId = c.getString(idColIdx) ?: ""
                    pageRows++
                    totalRows++
                }
            }
            if (pageRows < safePageSize) break
        }
        writer.endArray()
        return totalRows
    }

    private fun writeCursorValue(writer: JsonWriter, cursor: Cursor, idx: Int, type: ColType) {
        if (cursor.isNull(idx)) {
            writer.nullValue()
            return
        }
        when (type) {
            ColType.STRING, ColType.NULLABLE_STRING -> writer.value(cursor.getString(idx))
            ColType.LONG, ColType.NULLABLE_LONG -> writer.value(cursor.getLong(idx))
            ColType.INT -> writer.value(cursor.getInt(idx))
            ColType.DOUBLE, ColType.NULLABLE_DOUBLE -> {
                val v = cursor.getDouble(idx)
                writer.value(if (v.isNaN() || v.isInfinite()) 0.0 else v)
            }
            ColType.BOOLEAN -> writer.value(cursor.getInt(idx) != 0)
        }
    }

    private fun writeJsonObject(writer: JsonWriter, obj: JSONObject) {
        writer.beginObject()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            writer.name(k)
            val v = obj.opt(k)
            when (v) {
                null, JSONObject.NULL -> writer.nullValue()
                is Boolean -> writer.value(v)
                is Int -> writer.value(v)
                is Long -> writer.value(v)
                is Double -> writer.value(if (v.isNaN() || v.isInfinite()) 0.0 else v)
                is Float -> writer.value(if (v.isNaN() || v.isInfinite()) 0.0 else v.toDouble())
                is Number -> writer.value(v.toDouble())
                is String -> writer.value(v)
                is JSONObject -> writeJsonObject(writer, v)
                is org.json.JSONArray -> {
                    writer.beginArray()
                    for (i in 0 until v.length()) {
                        val el = v.opt(i)
                        when (el) {
                            null, JSONObject.NULL -> writer.nullValue()
                            is Boolean -> writer.value(el)
                            is Number -> writer.value(el)
                            is String -> writer.value(el)
                            is JSONObject -> writeJsonObject(writer, el)
                            else -> writer.value(el.toString())
                        }
                    }
                    writer.endArray()
                }
                else -> writer.value(v.toString())
            }
        }
        writer.endObject()
    }

    // -------------------------------------------------------------------------
    // Streaming Verification (SHA-256 + Strict Structure + Record Summary)
    // -------------------------------------------------------------------------

    data class StreamVerificationResult(
        val version: Int,
        val jsonSha256: String,
        val recordSummary: BackupRecordSummary,
        val presentKeys: Set<String>
    )

    fun verifyJsonInputStream(
        input: InputStream,
        expectedSha256: String? = null,
        requireCoreTables: Boolean = false,
        checkCancelled: () -> Unit = {}
    ): StreamVerificationResult {
        val digest = MessageDigest.getInstance("SHA-256")
        val digestStream = DigestInputStream(input, digest)
        val counts = HashMap<String, Int>(32)
        val presentKeys = HashSet<String>(32)
        var hasStoreSettings = false
        var version = -1

        JsonReader(InputStreamReader(digestStream, Charsets.UTF_8)).use { reader ->
            reader.isLenient = false
            // Consume optional UTF-8 BOM handled gracefully by InputStreamReader if pre-stripped
            if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                throw IllegalArgumentException("ملف النسخة الاحتياطية غير صالح (يجب أن يبدأ بكائن JSON).")
            }
            reader.beginObject()
            while (reader.hasNext()) {
                checkCancelled()
                val key = reader.nextName()
                presentKeys.add(key)
                when (key) {
                    "version" -> {
                        version = readIntValue(reader, -1)
                    }
                    "store_settings" -> {
                        if (reader.peek() == JsonToken.NULL) {
                            reader.nextNull()
                        } else {
                            hasStoreSettings = true
                            reader.skipValue()
                        }
                    }
                    in ALL_RESTORE_TABLES.keys, "users" -> {
                        if (reader.peek() == JsonToken.NULL) {
                            reader.nextNull()
                            counts[key] = 0
                        } else {
                            var rowCount = 0
                            reader.beginArray()
                            while (reader.hasNext()) {
                                if (rowCount and 0x3FF == 0) checkCancelled()
                                if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                                    throw IllegalArgumentException("سجل غير صالح داخل جدول $key")
                                }
                                reader.skipValue()
                                rowCount++
                            }
                            reader.endArray()
                            counts[key] = rowCount
                        }
                    }
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            if (reader.peek() != JsonToken.END_DOCUMENT) {
                throw IllegalArgumentException("ملف النسخة الاحتياطية يحتوي على بيانات غير صالحة بعد نهاية JSON.")
            }
            // Drain any trailing whitespace/bytes inside use{} so SHA-256 covers the exact stream and AEAD hits EOF
            val drainBuf = ByteArray(8192)
            while (digestStream.read(drainBuf) >= 0) {
                checkCancelled()
            }
        }

        if (version !in 1..SUPPORTED_BACKUP_VERSION) {
            throw IllegalArgumentException(
                "إصدار ملف النسخة الاحتياطية ($version) غير متوافق مع هذا الإصدار من التطبيق (الإصدار المدعوم 1 إلى $SUPPORTED_BACKUP_VERSION)."
            )
        }

        if (requireCoreTables) {
            val required = listOf("products", "sales", "customers", "users")
            val missing = required.filter { it !in presentKeys }
            if (missing.isNotEmpty()) {
                throw IllegalStateException("بنية النسخة الاحتياطية غير مكتملة؛ الجداول المفقودة: ${missing.joinToString(", ")}")
            }
        }

        val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
        if (!expectedSha256.isNullOrBlank() && !actualSha.equals(expectedSha256, ignoreCase = true)) {
            throw SecurityException("بصمة التحقق SHA-256 للنسخة الاحتياطية غير مطابقة (الملف تالف أو معدل).")
        }

        val summary = BackupRecordSummary(
            productsCount = counts["products"] ?: 0,
            categoriesCount = counts["categories"] ?: 0,
            customersCount = counts["customers"] ?: 0,
            suppliersCount = counts["suppliers"] ?: 0,
            accountsCount = counts["accounts"] ?: 0,
            salesCount = counts["sales"] ?: 0,
            saleItemsCount = counts["sale_items"] ?: 0,
            purchasesCount = counts["purchases"] ?: 0,
            purchaseItemsCount = counts["purchase_items"] ?: 0,
            returnsCount = counts["returns"] ?: 0,
            returnItemsCount = counts["return_items"] ?: 0,
            expensesCount = counts["expenses"] ?: 0,
            incomesCount = counts["incomes"] ?: 0,
            financialTransactionsCount = counts["financial_transactions"] ?: 0,
            stockMovementsCount = counts["stock_movements"] ?: 0,
            ordersCount = counts["orders"] ?: 0,
            orderItemsCount = counts["order_items"] ?: 0,
            usersCount = counts["users"] ?: 0,
            serviceRecipeItemsCount = counts["service_recipe_items"] ?: 0,
            saleItemMaterialsCount = counts["sale_item_materials"] ?: 0,
            customerLedgerCount = counts["customer_ledger"] ?: 0,
            supplierLedgerCount = counts["supplier_ledger"] ?: 0,
            auditLogsCount = counts["audit_logs"] ?: 0,
            inventoryCountsCount = counts["inventory_counts"] ?: 0,
            inventoryCountItemsCount = counts["inventory_count_items"] ?: 0,
            hasStoreSettings = hasStoreSettings
        )
        return StreamVerificationResult(
            version = version,
            jsonSha256 = actualSha,
            recordSummary = summary,
            presentKeys = presentKeys
        )
    }

    // -------------------------------------------------------------------------
    // Streaming Restore (JsonReader -> Precompiled SupportSQLiteStatement)
    // -------------------------------------------------------------------------

    suspend fun restoreFromJsonStream(
        db: AppDatabase,
        input: InputStream,
        restoreWarnings: MutableList<String>,
        checkCancelled: () -> Unit = {}
    ) {
        val sdb = db.openHelper.writableDatabase

        // 1. Clean slate: purge all operational tables completely (same exact order as legacy BackupHelper)
        db.saleDao().deleteAllSaleItems()
        db.saleDao().deleteAllSales()
        db.purchaseDao().deleteAllPurchaseItems()
        db.purchaseDao().deleteAllPurchases()
        db.returnDao().deleteAllReturnItems()
        db.returnDao().deleteAllReturns()
        db.shipmentDao().deleteAllShipments()
        db.orderItemMaterialDao().deleteAll()
        db.noteDao().deleteAll()
        db.mediaDao().deleteAllAssets()
        db.orderDao().deleteAllOrderItems()
        db.orderDao().deleteAllOrders()
        db.stockMovementDao().deleteAllStockMovements()
        db.inventoryCountDao().deleteAllInventoryCountItems()
        db.inventoryCountDao().deleteAllInventoryCounts()
        db.accountDao().deleteAllTransactions()
        db.expenseDao().deleteAllExpenses()
        db.incomeDao().deleteAllIncomes()
        db.productDao().deleteAllProducts()
        db.categoryDao().deleteAllCategories()
        db.serviceRecipeItemDao().deleteAll()
        db.saleItemMaterialDao().deleteAll()
        db.customerDao().deleteAllCustomers()
        db.supplierDao().deleteAllSuppliers()
        db.customerLedgerDao().deleteAll()
        db.supplierLedgerDao().deleteAll()
        db.auditLogDao().deleteAllAuditLogs()
        db.accountDao().deleteNonDefaultAccounts()

        var version = -1
        var customersInserted = false
        var restoredDefaultCountryCode: String? = null
        val pendingTxMethodFixups = mutableListOf<Triple<String, String, String>>() // (txId, txType, refId)
        val pendingUsersJson = mutableListOf<JSONObject>() // users table is always tiny

        JsonReader(InputStreamReader(input, Charsets.UTF_8)).use { reader ->
            reader.isLenient = false
            reader.beginObject()
            while (reader.hasNext()) {
                checkCancelled()
                when (val key = reader.nextName()) {
                    "version" -> version = readIntValue(reader, -1)
                    "store_settings" -> {
                        if (reader.peek() == JsonToken.NULL) {
                            reader.nextNull()
                        } else {
                            val setObj = readJsonObject(reader)
                            val current = db.storeSettingsDao().getSettings() ?: StoreSettingsEntity()
                            val decoded = EntityJsonCodec.decodeStoreSettings(setObj, existing = current)
                            val sanitizedRes = StoreSettingsValidator.sanitizeForRestoreOrSync(decoded)
                            if (sanitizedRes.adjustments.isNotEmpty()) {
                                val warnMsg = "تم تصحيح قيم إعدادات متجاوزة للنطاق أثناء الاستعادة: ${sanitizedRes.adjustments.joinToString(" | ")}"
                                restoreWarnings += warnMsg
                                Log.w("BackupHelper", warnMsg)
                            }
                            db.storeSettingsDao().updateSettings(sanitizedRes.sanitized)
                            val ccValidation = PhoneNumberFormatter.validateCountryCode(sanitizedRes.sanitized.defaultCountryCode)
                            restoredDefaultCountryCode = if (ccValidation.isValid) {
                                ccValidation.normalizedWithPlus
                            } else {
                                PhoneNumberFormatter.DEFAULT_COUNTRY_CODE
                            }
                        }
                    }
                    "users" -> {
                        if (reader.peek() == JsonToken.NULL) {
                            reader.nextNull()
                        } else {
                            reader.beginArray()
                            while (reader.hasNext()) {
                                pendingUsersJson.add(readJsonObject(reader))
                            }
                            reader.endArray()
                        }
                    }
                    in ALL_RESTORE_TABLES.keys -> {
                        val def = ALL_RESTORE_TABLES.getValue(key)
                        if (reader.peek() == JsonToken.NULL) {
                            reader.nextNull()
                        } else {
                            val count = readAndInsertTable(
                                sdb = sdb,
                                reader = reader,
                                def = def,
                                pendingTxMethodFixups = pendingTxMethodFixups,
                                checkCancelled = checkCancelled
                            )
                            if (key == "customers" && count > 0) {
                                customersInserted = true
                            }
                        }
                    }
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            if (reader.peek() != JsonToken.END_DOCUMENT) {
                throw IllegalArgumentException("بيانات زائدة غير متوقعة بعد نهاية ملف JSON.")
            }
        }

        if (version !in 1..SUPPORTED_BACKUP_VERSION) {
            throw IllegalArgumentException("إصدار ملف النسخة الاحتياطية ($version) غير متوافق.")
        }

        // 2. Backfill financial_transactions.paymentMethod if any legacy row had a blank method
        if (pendingTxMethodFixups.isNotEmpty()) {
            val updateStmt = sdb.compileStatement("UPDATE `financial_transactions` SET `paymentMethod` = ? WHERE `id` = ?")
            updateStmt.use { stmt ->
                for ((txId, txType, refId) in pendingTxMethodFixups) {
                    checkCancelled()
                    val resolved = when (txType) {
                        TransactionType.SALE_PAYMENT.name -> {
                            val saleMethod = db.saleDao().getSaleById(refId)?.paymentMethod.orEmpty()
                            SplitPaymentCalculator.cleanSingleMethodLabel(saleMethod, "نقدي")
                        }
                        TransactionType.PURCHASE_PAYMENT.name -> {
                            val poMethod = db.purchaseDao().getPurchaseById(refId)?.paymentMethod.orEmpty()
                            SplitPaymentCalculator.cleanSingleMethodLabel(poMethod, "نقدي")
                        }
                        else -> ""
                    }
                    if (resolved.isNotEmpty()) {
                        stmt.clearBindings()
                        stmt.bindString(1, resolved)
                        stmt.bindString(2, txId)
                        stmt.executeUpdateDelete()
                    }
                }
            }
        }

        // 3. Recompute derived customers.phoneNormalized if store_settings used a non-default country code
        val effectiveCc = restoredDefaultCountryCode ?: PhoneNumberFormatter.DEFAULT_COUNTRY_CODE
        if (customersInserted && effectiveCc != PhoneNumberFormatter.DEFAULT_COUNTRY_CODE) {
            recomputeCustomerPhoneNormalized(sdb, effectiveCc, checkCancelled)
        }

        // 4. Restore Users (preserve local credentials, deduplicate usernames, add new users with forced PIN change)
        if (pendingUsersJson.isNotEmpty()) {
            val existingUsers = db.userDao().getAllUsersList().associateBy { it.id }
            val credExcluded = setOf("pinCode", "pinHash", "pinSalt", "mustChangePin")
            val usedNormalizedUsernames = existingUsers.values
                .map { AuthManager.normalizeUsername(it.username) }
                .filter { it.isNotEmpty() }
                .toMutableSet()

            fun deduplicateUsername(rawUsername: String, ownExistingUsername: String?): String {
                val baseNorm = AuthManager.normalizeUsername(rawUsername).ifEmpty { "user" }
                val ownNorm = ownExistingUsername?.let { AuthManager.normalizeUsername(it) }
                if (ownNorm == baseNorm) {
                    usedNormalizedUsernames.add(baseNorm)
                    return baseNorm
                }
                if (baseNorm !in usedNormalizedUsernames) {
                    usedNormalizedUsernames.add(baseNorm)
                    return baseNorm
                }
                var idx = 2
                while ("${baseNorm}_$idx" in usedNormalizedUsernames) idx++
                val resolved = "${baseNorm}_$idx"
                usedNormalizedUsernames.add(resolved)
                restoreWarnings += "تم تعديل اسم المستخدم المكرر أثناء الاستعادة من '$rawUsername' إلى '$resolved'"
                return resolved
            }

            for (obj in pendingUsersJson) {
                val userId = obj.getString("id")
                if (userId.isBlank()) {
                    throw IllegalArgumentException("سجل غير صالح في جدول users: حقل id مفقود أو فارغ.")
                }
                val existing = existingUsers[userId]
                if (existing == null) {
                    val salt = SecurityUtils.generateSalt()
                    val hash = SecurityUtils.hashPin("1234", salt)
                    val decoded = EntityJsonCodec.decodeUserForSync(obj = obj, excludedFields = credExcluded)
                    val finalUsername = deduplicateUsername(decoded.username, null)
                    db.userDao().insertUser(
                        decoded.copy(
                            username = finalUsername,
                            pinSalt = salt,
                            pinHash = hash,
                            mustChangePin = true
                        )
                    )
                } else {
                    val decoded = EntityJsonCodec.decodeUserForSync(
                        obj = obj,
                        existing = existing,
                        excludedFields = credExcluded,
                        overrideDeviceId = if (obj.has("deviceId")) null else existing.deviceId
                    )
                    val finalUsername = deduplicateUsername(decoded.username, existing.username)
                    db.userDao().updateUser(decoded.copy(username = finalUsername))
                }
            }
        }

        // 5. Guarantee active admin user & default cash drawer always exist
        if (db.userDao().getUserCount() == 0) {
            val salt = SecurityUtils.generateSalt()
            val hash = SecurityUtils.hashPin("1234", salt)
            db.userDao().insertUser(
                UserEntity(
                    id = "admin_user",
                    username = "admin",
                    pinHash = hash,
                    pinSalt = salt,
                    mustChangePin = true,
                    fullName = "مدير المتجر",
                    role = UserRole.ADMIN.name,
                    permissions = Permissions.getAllPermissions().joinToString(",")
                )
            )
        } else if (db.userDao().getActiveAdminCount() == 0) {
            val allUsers = db.userDao().getAllUsersList()
            val existingAdminCandidate = allUsers.firstOrNull { it.id == "admin_user" }
                ?: allUsers.firstOrNull { it.role == UserRole.ADMIN.name }
            if (existingAdminCandidate != null) {
                db.userDao().updateUser(
                    existingAdminCandidate.copy(
                        role = UserRole.ADMIN.name,
                        isActive = true,
                        permissions = Permissions.getAllPermissions().joinToString(",")
                    )
                )
                restoreWarnings += "تم تفعيل الحساب (${existingAdminCandidate.username}) إلى مدير نشط لعدم وجود مدير نشط في النسخة"
            } else {
                val usedNorms = allUsers.map { AuthManager.normalizeUsername(it.username) }.toSet()
                var adminUsername = "admin"
                if (adminUsername in usedNorms) {
                    var idx = 2
                    while ("admin_recovery_$idx" in usedNorms) idx++
                    adminUsername = if ("admin_recovery" !in usedNorms) "admin_recovery" else "admin_recovery_$idx"
                }
                val salt = SecurityUtils.generateSalt()
                val hash = SecurityUtils.hashPin("1234", salt)
                db.userDao().insertUser(
                    UserEntity(
                        id = "admin_user",
                        username = adminUsername,
                        pinHash = hash,
                        pinSalt = salt,
                        mustChangePin = true,
                        fullName = "مدير المتجر",
                        role = UserRole.ADMIN.name,
                        permissions = Permissions.getAllPermissions().joinToString(",")
                    )
                )
                restoreWarnings += "تم إنشاء حساب مدير افتراضي ($adminUsername) لعدم وجود مدير نشط في النسخة"
            }
        }

        val cashAcc = db.accountDao().getAccountById("acc_cash")
        if (cashAcc == null && db.accountDao().getAllAccounts().first().isEmpty()) {
            db.accountDao().insertAccount(
                AccountEntity(
                    id = "acc_cash",
                    name = "الخزينة الرئيسية (كاش)",
                    type = AccountType.CASH_DRAWER.name,
                    balance = 0.0,
                    isDefault = true
                )
            )
        }
    }

    private fun readAndInsertTable(
        sdb: SupportSQLiteDatabase,
        reader: JsonReader,
        def: TableDef,
        pendingTxMethodFixups: MutableList<Triple<String, String, String>>,
        checkCancelled: () -> Unit
    ): Int {
        val cols = def.columns
        val colCount = cols.size
        val idxByName = def.columnIndexByName
        val values = arrayOfNulls<Any>(colCount)
        val present = BooleanArray(colCount)
        var insertedCount = 0
        val now = System.currentTimeMillis()

        val stmt: SupportSQLiteStatement = sdb.compileStatement(def.insertSql)
        stmt.use {
            reader.beginArray()
            while (reader.hasNext()) {
                if (insertedCount and 0x1FF == 0) checkCancelled()
                java.util.Arrays.fill(values, null)
                java.util.Arrays.fill(present, false)

                reader.beginObject()
                while (reader.hasNext()) {
                    val colName = reader.nextName()
                    val colIdx = idxByName[colName]
                    if (colIdx == null) {
                        reader.skipValue()
                    } else {
                        val colDef = cols[colIdx]
                        if (reader.peek() == JsonToken.NULL) {
                            reader.nextNull()
                            values[colIdx] = null
                            present[colIdx] = false
                        } else {
                            values[colIdx] = readTypedValue(reader, colDef.type)
                            present[colIdx] = true
                        }
                    }
                }
                reader.endObject()

                val idColIdx = idxByName["id"]
                if (idColIdx != null) {
                    val rawId = if (present[idColIdx]) values[idColIdx] as? String else null
                    if (rawId.isNullOrBlank()) {
                        throw IllegalArgumentException("سجل غير صالح في جدول ${def.tableName}: حقل id مفقود أو فارغ.")
                    }
                }

                applyLegacyRowDefaults(def, idxByName, values, present, now, pendingTxMethodFixups)

                stmt.clearBindings()
                for (c in 0 until colCount) {
                    bindColumn(stmt, c + 1, cols[c], values[c], present[c], now)
                }
                stmt.executeInsert()
                insertedCount++
            }
            reader.endArray()
        }
        return insertedCount
    }

    private fun applyLegacyRowDefaults(
        def: TableDef,
        idxByName: Map<String, Int>,
        values: Array<Any?>,
        present: BooleanArray,
        now: Long,
        pendingTxMethodFixups: MutableList<Triple<String, String, String>>
    ) {
        when (def.jsonKey) {
            "products" -> {
                val allowIdx = idxByName.getValue("allowDecimalQty")
                if (!present[allowIdx]) {
                    val unitIdx = idxByName.getValue("unit")
                    val unit = (values[unitIdx] as? String) ?: "قطعة"
                    values[allowIdx] = UnitPolicy.allowsDecimal(unit)
                    present[allowIdx] = true
                }
                ensureCreatedUpdated(idxByName, values, present, now)
            }
            "categories", "suppliers", "accounts", "notes", "media_assets" -> {
                ensureCreatedUpdated(idxByName, values, present, now)
            }
            "customers" -> {
                ensureCreatedUpdated(idxByName, values, present, now)
                val normIdx = idxByName.getValue("phoneNormalized")
                if (!present[normIdx]) {
                    val phone = (values[idxByName.getValue("phone")] as? String).orEmpty()
                    val whatsapp = (values[idxByName.getValue("whatsapp")] as? String).orEmpty()
                    values[normIdx] = PhoneNumberFormatter.normalizeForMatching(
                        rawPhone = phone,
                        rawWhatsapp = whatsapp,
                        defaultCountryCode = PhoneNumberFormatter.DEFAULT_COUNTRY_CODE
                    )
                    present[normIdx] = true
                }
                val cdIdx = idxByName.getValue("creditDays")
                if (present[cdIdx]) {
                    values[cdIdx] = ((values[cdIdx] as? Int) ?: 0).coerceAtLeast(0)
                }
                val typeIdx = idxByName.getValue("customerType")
                val normType = CustomerType.normalize(values[typeIdx] as? String)
                values[typeIdx] = normType
                present[typeIdx] = true
                val tierIdx = idxByName.getValue("defaultPriceTier")
                values[tierIdx] = if (present[tierIdx]) {
                    PriceTier.normalize(values[tierIdx] as? String)
                } else {
                    CustomerType.defaultPriceTierFor(normType).name
                }
                present[tierIdx] = true
                val discIdx = idxByName.getValue("defaultDiscountPercent")
                values[discIdx] = ((values[discIdx] as? Double) ?: 0.0).coerceIn(0.0, 100.0)
                present[discIdx] = true
            }
            "sales" -> {
                val paidIdx = idxByName.getValue("paidAmount")
                val remIdx = idxByName.getValue("remainingAmount")
                val paidAtIdx = idxByName.getValue("paidAtSale")
                val credAtIdx = idxByName.getValue("creditAtSale")
                if (!present[paidAtIdx]) {
                    values[paidAtIdx] = (values[paidIdx] as? Double) ?: 0.0
                    present[paidAtIdx] = true
                }
                if (!present[credAtIdx]) {
                    values[credAtIdx] = (values[remIdx] as? Double) ?: 0.0
                    present[credAtIdx] = true
                }
                ensureTimestampField(idxByName, "createdAt", values, present, now)
            }
            "purchases" -> {
                val paidIdx = idxByName.getValue("paidAmount")
                val remIdx = idxByName.getValue("remainingAmount")
                val paidAtIdx = idxByName.getValue("paidAtPurchase")
                val credAtIdx = idxByName.getValue("creditAtPurchase")
                if (!present[paidAtIdx]) {
                    values[paidAtIdx] = (values[paidIdx] as? Double) ?: 0.0
                    present[paidAtIdx] = true
                }
                if (!present[credAtIdx]) {
                    values[credAtIdx] = (values[remIdx] as? Double) ?: 0.0
                    present[credAtIdx] = true
                }
                ensureTimestampField(idxByName, "createdAt", values, present, now)
            }
            "returns" -> ensureTimestampField(idxByName, "createdAt", values, present, now)
            "expenses", "incomes", "stock_movements", "customer_ledger", "supplier_ledger", "inventory_counts" -> {
                ensureTimestampField(idxByName, "date", values, present, now)
            }
            "audit_logs" -> ensureTimestampField(idxByName, "timestamp", values, present, now)
            "damaged_stock_entries" -> ensureTimestampField(idxByName, "createdAt", values, present, now)
            "service_recipe_items" -> ensureTimestampField(idxByName, "updatedAt", values, present, now)
            "orders" -> ensureCreatedUpdated(idxByName, values, present, now)
            "order_shipments" -> {
                val idIdx = idxByName.getValue("id")
                if (!present[idIdx] || (values[idIdx] as? String).isNullOrEmpty()) {
                    values[idIdx] = UUID.randomUUID().toString()
                    present[idIdx] = true
                }
                val pcIdx = idxByName.getValue("parcelCount")
                values[pcIdx] = ((values[pcIdx] as? Int) ?: 1).coerceAtLeast(1)
                present[pcIdx] = true
                ensureCreatedUpdated(idxByName, values, present, now)
            }
            "order_item_materials" -> {
                val idIdx = idxByName.getValue("id")
                if (!present[idIdx] || (values[idIdx] as? String).isNullOrEmpty()) {
                    values[idIdx] = UUID.randomUUID().toString()
                    present[idIdx] = true
                }
                val totalIdx = idxByName.getValue("totalCost")
                if (!present[totalIdx]) {
                    val qty = (values[idxByName.getValue("quantity")] as? Double) ?: 0.0
                    val unitCost = (values[idxByName.getValue("unitCost")] as? Double) ?: 0.0
                    values[totalIdx] = qty * unitCost
                    present[totalIdx] = true
                }
            }
            "financial_transactions" -> {
                ensureTimestampField(idxByName, "date", values, present, now)
                val pmIdx = idxByName.getValue("paymentMethod")
                val rawMethod = (values[pmIdx] as? String)?.trim().orEmpty()
                if (rawMethod.isEmpty()) {
                    val notes = (values[idxByName.getValue("notes")] as? String).orEmpty()
                    val explicit = SplitPaymentCalculator.extractExplicitMethodFromNote(notes)
                    if (explicit.isNotEmpty()) {
                        values[pmIdx] = explicit
                        present[pmIdx] = true
                    } else {
                        val txType = (values[idxByName.getValue("type")] as? String).orEmpty()
                        val refId = values[idxByName.getValue("referenceId")] as? String
                        val txId = values[idxByName.getValue("id")] as? String
                        if (!txId.isNullOrEmpty() && !refId.isNullOrEmpty() &&
                            (txType == TransactionType.SALE_PAYMENT.name || txType == TransactionType.PURCHASE_PAYMENT.name)
                        ) {
                            pendingTxMethodFixups.add(Triple(txId, txType, refId))
                        }
                    }
                }
            }
        }
    }

    private fun ensureTimestampField(
        idxByName: Map<String, Int>,
        field: String,
        values: Array<Any?>,
        present: BooleanArray,
        now: Long
    ) {
        val idx = idxByName[field] ?: return
        if (!present[idx]) {
            values[idx] = now
            present[idx] = true
        }
    }

    private fun ensureCreatedUpdated(
        idxByName: Map<String, Int>,
        values: Array<Any?>,
        present: BooleanArray,
        now: Long
    ) {
        val cIdx = idxByName["createdAt"]
        val uIdx = idxByName["updatedAt"]
        val createdVal = if (cIdx != null && present[cIdx]) {
            (values[cIdx] as? Long) ?: now
        } else {
            if (cIdx != null) {
                values[cIdx] = now
                present[cIdx] = true
            }
            now
        }
        if (uIdx != null && !present[uIdx]) {
            values[uIdx] = createdVal
            present[uIdx] = true
        }
    }

    private fun recomputeCustomerPhoneNormalized(
        sdb: SupportSQLiteDatabase,
        countryCode: String,
        checkCancelled: () -> Unit
    ) {
        val updateStmt = sdb.compileStatement("UPDATE `customers` SET `phoneNormalized` = ? WHERE `id` = ?")
        val firstSql = "SELECT `id`, `phone`, `whatsapp` FROM `customers` ORDER BY `id` ASC LIMIT $DEFAULT_PAGE_SIZE"
        val nextSql = "SELECT `id`, `phone`, `whatsapp` FROM `customers` WHERE `id` > ? ORDER BY `id` ASC LIMIT $DEFAULT_PAGE_SIZE"
        var lastId: String? = null
        updateStmt.use { stmt ->
            while (true) {
                checkCancelled()
                val batch = ArrayList<Pair<String, String>>(DEFAULT_PAGE_SIZE)
                val cursor = if (lastId == null) sdb.query(firstSql) else sdb.query(nextSql, arrayOf(lastId))
                cursor.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getString(0) ?: ""
                        val phone = c.getString(1) ?: ""
                        val wa = c.getString(2) ?: ""
                        val norm = PhoneNumberFormatter.normalizeForMatching(phone, wa, countryCode)
                        batch.add(id to norm)
                        lastId = id
                    }
                }
                for ((id, norm) in batch) {
                    stmt.clearBindings()
                    stmt.bindString(1, norm)
                    stmt.bindString(2, id)
                    stmt.executeUpdateDelete()
                }
                if (batch.size < DEFAULT_PAGE_SIZE) break
            }
        }
    }

    private fun bindColumn(
        stmt: SupportSQLiteStatement,
        bindIndex: Int,
        col: ColDef,
        rawVal: Any?,
        isPresent: Boolean,
        @Suppress("UNUSED_PARAMETER") now: Long
    ) {
        when (col.type) {
            ColType.STRING -> {
                val str = if (isPresent && rawVal is String) rawVal else col.defaultString
                stmt.bindString(bindIndex, str)
            }
            ColType.NULLABLE_STRING -> {
                val str = if (isPresent) (rawVal as? String)?.takeIf { it.isNotEmpty() } else null
                if (str == null) stmt.bindNull(bindIndex) else stmt.bindString(bindIndex, str)
            }
            ColType.LONG -> {
                val lv = if (isPresent && rawVal is Long) rawVal else col.defaultLong
                stmt.bindLong(bindIndex, lv)
            }
            ColType.NULLABLE_LONG -> {
                if (isPresent && rawVal is Long) stmt.bindLong(bindIndex, rawVal) else stmt.bindNull(bindIndex)
            }
            ColType.INT -> {
                val iv = if (isPresent && rawVal is Int) rawVal else col.defaultInt
                stmt.bindLong(bindIndex, iv.toLong())
            }
            ColType.DOUBLE -> {
                val dv = if (isPresent && rawVal is Double) rawVal else col.defaultDouble
                stmt.bindDouble(bindIndex, if (dv.isNaN() || dv.isInfinite()) col.defaultDouble else dv)
            }
            ColType.NULLABLE_DOUBLE -> {
                if (isPresent && rawVal is Double && !rawVal.isNaN() && !rawVal.isInfinite()) {
                    stmt.bindDouble(bindIndex, rawVal)
                } else {
                    stmt.bindNull(bindIndex)
                }
            }
            ColType.BOOLEAN -> {
                val bv = if (isPresent && rawVal is Boolean) rawVal else col.defaultBool
                stmt.bindLong(bindIndex, if (bv) 1L else 0L)
            }
        }
    }

    private fun readTypedValue(reader: JsonReader, type: ColType): Any? {
        return when (type) {
            ColType.STRING, ColType.NULLABLE_STRING -> readStringValue(reader)
            ColType.LONG, ColType.NULLABLE_LONG -> readLongValue(reader, 0L)
            ColType.INT -> readIntValue(reader, 0)
            ColType.DOUBLE, ColType.NULLABLE_DOUBLE -> readDoubleValue(reader, 0.0)
            ColType.BOOLEAN -> readBooleanValue(reader, false)
        }
    }

    private fun readStringValue(reader: JsonReader): String {
        return when (reader.peek()) {
            JsonToken.STRING -> reader.nextString()
            JsonToken.NUMBER -> reader.nextString()
            JsonToken.BOOLEAN -> reader.nextBoolean().toString()
            else -> throw IllegalArgumentException("قيمة نصية غير صالحة في ملف JSON")
        }
    }

    private fun readLongValue(reader: JsonReader, default: Long): Long {
        return when (reader.peek()) {
            JsonToken.NUMBER -> {
                val raw = reader.nextString()
                raw.toLongOrNull() ?: raw.toDoubleOrNull()?.toLong() ?: default
            }
            JsonToken.STRING -> {
                val raw = reader.nextString().trim()
                raw.toLongOrNull() ?: raw.toDoubleOrNull()?.toLong() ?: default
            }
            JsonToken.BOOLEAN -> if (reader.nextBoolean()) 1L else 0L
            else -> {
                reader.skipValue()
                default
            }
        }
    }

    private fun readIntValue(reader: JsonReader, default: Int): Int {
        return readLongValue(reader, default.toLong()).toInt()
    }

    private fun readDoubleValue(reader: JsonReader, default: Double): Double {
        val v = when (reader.peek()) {
            JsonToken.NUMBER -> reader.nextDouble()
            JsonToken.STRING -> reader.nextString().trim().toDoubleOrNull() ?: default
            else -> {
                reader.skipValue()
                default
            }
        }
        return if (v.isNaN() || v.isInfinite()) default else v
    }

    private fun readBooleanValue(reader: JsonReader, default: Boolean): Boolean {
        return when (reader.peek()) {
            JsonToken.BOOLEAN -> reader.nextBoolean()
            JsonToken.NUMBER -> reader.nextLong() != 0L
            JsonToken.STRING -> when (reader.nextString().trim().lowercase(java.util.Locale.ROOT)) {
                "true", "1", "yes" -> true
                "false", "0", "no" -> false
                else -> default
            }
            else -> {
                reader.skipValue()
                default
            }
        }
    }

    private fun readJsonObject(reader: JsonReader): JSONObject {
        val obj = JSONObject()
        reader.beginObject()
        while (reader.hasNext()) {
            val name = reader.nextName()
            when (reader.peek()) {
                JsonToken.NULL -> {
                    reader.nextNull()
                    obj.put(name, JSONObject.NULL)
                }
                JsonToken.BOOLEAN -> obj.put(name, reader.nextBoolean())
                JsonToken.NUMBER -> {
                    val raw = reader.nextString()
                    val asLong = raw.toLongOrNull()
                    if (asLong != null) {
                        obj.put(name, asLong)
                    } else {
                        obj.put(name, raw.toDoubleOrNull() ?: 0.0)
                    }
                }
                JsonToken.STRING -> obj.put(name, reader.nextString())
                JsonToken.BEGIN_OBJECT -> obj.put(name, readJsonObject(reader))
                JsonToken.BEGIN_ARRAY -> {
                    val arr = org.json.JSONArray()
                    reader.beginArray()
                    while (reader.hasNext()) {
                        when (reader.peek()) {
                            JsonToken.NULL -> { reader.nextNull(); arr.put(JSONObject.NULL) }
                            JsonToken.BOOLEAN -> arr.put(reader.nextBoolean())
                            JsonToken.NUMBER -> {
                                val r = reader.nextString()
                                arr.put(r.toLongOrNull() ?: r.toDoubleOrNull() ?: 0.0)
                            }
                            JsonToken.STRING -> arr.put(reader.nextString())
                            JsonToken.BEGIN_OBJECT -> arr.put(readJsonObject(reader))
                            else -> reader.skipValue()
                        }
                    }
                    reader.endArray()
                    obj.put(name, arr)
                }
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        return obj
    }
}
