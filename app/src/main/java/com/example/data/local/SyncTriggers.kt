package com.example.data.local

import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.model.SyncStateEntity

/**
 * ينشئ ويثبّت مشغّلات SQLite (triggers) لتتبّع الإضافة والتعديل والحذف على الجداول الأساسية
 * تلقائياً دون تعديل مسارات الكتابة في المستودع.
 *
 * الضمانات:
 * - لا تُعدّل updatedAt عند تغيير أعمدة الأرصدة/المخزون المجمّعة وحدها (currentStock و balance).
 * - تتوقف المشغّلات تماماً عندما تكون sync_state['applyingRemote'] != '0'.
 * - تسجّل الحذف في sync_tombstones مع وقت الحذف ومعرّف الجهاز.
 */
object SyncTriggers {

    private const val NOW_MS_EXPR =
        "CAST((julianday('now') - 2440587.5) * 86400000 AS INTEGER)"

    private const val NOT_APPLYING_REMOTE =
        "COALESCE((SELECT value FROM sync_state WHERE key = '${SyncStateEntity.KEY_APPLYING_REMOTE}'), '0') = '0'"

    private const val DEVICE_ID_EXPR =
        "NULLIF((SELECT value FROM sync_state WHERE key = '${SyncStateEntity.KEY_DEVICE_ID}'), '')"

    data class TrackedTableSpec(
        val tableName: String,
        val trackedUpdateColumns: List<String>,
        val hasAggregatedColumns: Boolean
    )

    val TRACKED_TABLES: List<TrackedTableSpec> = listOf(
        TrackedTableSpec(
            tableName = "products",
            trackedUpdateColumns = listOf(
                "name", "sku", "barcode", "description", "categoryId", "brand",
                "buyPrice", "sellPrice", "wholesalePrice", "specialPrice", "minAllowedPrice",
                "minStock", "maxStock", "unit", "supplierId", "isActive",
                "hasExpiry", "expiryDate", "batchNumber", "imageUri", "itemType",
                "recipeNotes", "createdAt"
            ),
            hasAggregatedColumns = true // excludes currentStock
        ),
        TrackedTableSpec(
            tableName = "categories",
            trackedUpdateColumns = listOf(
                "name", "description", "parentId", "iconName", "createdAt"
            ),
            hasAggregatedColumns = false
        ),
        TrackedTableSpec(
            tableName = "customers",
            trackedUpdateColumns = listOf(
                "name", "phone", "whatsapp", "email", "address", "notes",
                "creditLimit", "isUnreliable", "unreliableReason", "isActive", "createdAt"
            ),
            hasAggregatedColumns = true // excludes balance
        ),
        TrackedTableSpec(
            tableName = "suppliers",
            trackedUpdateColumns = listOf(
                "name", "phone", "whatsapp", "email", "address", "notes",
                "isActive", "createdAt"
            ),
            hasAggregatedColumns = true // excludes balance
        ),
        TrackedTableSpec(
            tableName = "accounts",
            trackedUpdateColumns = listOf(
                "name", "type", "accountNumber", "notes", "isDefault", "createdAt"
            ),
            hasAggregatedColumns = true // excludes balance
        ),
        TrackedTableSpec(
            tableName = "users",
            trackedUpdateColumns = listOf(
                "username", "pinCode", "pinHash", "pinSalt", "mustChangePin",
                "fullName", "role", "permissions", "isActive", "createdAt"
            ),
            hasAggregatedColumns = false
        ),
        TrackedTableSpec(
            tableName = "store_settings",
            trackedUpdateColumns = listOf(
                "storeName", "phone", "whatsapp", "email", "address", "taxNumber",
                "commercialRegistration", "currencySymbol", "currencyCode", "invoicePrefix",
                "invoiceFooterNotes", "showLogo", "showTax", "defaultTaxPercent",
                "allowNegativeStock", "requirePinOnLaunch", "defaultCountryCode", "activeUserId",
                "sampleDataLoaded", "inactivityLockMinutes", "fontSizeScale", "appThemeMode",
                "invoicePaperSize", "invoiceTitle", "invoiceHeaderNotes", "invoiceTerms",
                "showInvoiceTerms", "invoiceLogoBase64", "logoThreshold", "invoiceQrMode",
                "invoiceQrValue", "invoiceQrCaption", "invoiceAccentColor", "showCashierName",
                "showPartyDetails", "showItemCodes", "showInvoiceBarcode", "showReprintLabel",
                "printFontScale", "showStoreAddress", "showStorePhone", "showTaxNumber",
                "showCommercialReg", "shippingCompaniesJson", "waybillPaperSize",
                "waybillShowLogo", "waybillFooterNote", "whatsappShippingTemplate"
            ),
            hasAggregatedColumns = false
        ),
        TrackedTableSpec(
            tableName = "service_recipe_items",
            trackedUpdateColumns = listOf(
                "serviceId", "materialId", "materialName", "quantityPerUnit", "unit"
            ),
            hasAggregatedColumns = false
        ),
        TrackedTableSpec(
            tableName = "notes",
            trackedUpdateColumns = listOf(
                "title", "content", "colorKey", "isPinned", "isArchived",
                "isChecklist", "checklistJson", "ownerUserId", "ownerName",
                "isShared", "reminderAt", "createdAt", "deletedAt"
            ),
            hasAggregatedColumns = false
        )
    )

    val TRACKED_TABLE_NAMES: Set<String> = TRACKED_TABLES.map { it.tableName }.toSet()

    fun seedSyncStateDefaults(db: SupportSQLiteDatabase) {
        db.execSQL(
            "INSERT OR IGNORE INTO `sync_state` (`key`, `value`) VALUES ('${SyncStateEntity.KEY_APPLYING_REMOTE}', '0')"
        )
        db.execSQL(
            "INSERT OR IGNORE INTO `sync_state` (`key`, `value`) VALUES ('${SyncStateEntity.KEY_DEVICE_ID}', '')"
        )
    }

    /**
     * يثبّت كل مشغّلات تتبّع التغييرات بأمان (CREATE TRIGGER IF NOT EXISTS).
     * يُستدعى من MIGRATION_16_17 ومن RoomDatabase.Callback.onOpen.
     */
    fun installAll(db: SupportSQLiteDatabase) {
        if (db.isReadOnly) return
        if (!tableExists(db, "sync_state") || !tableExists(db, "sync_tombstones")) return

        seedSyncStateDefaults(db)

        for (spec in TRACKED_TABLES) {
            if (!tableExists(db, spec.tableName)) continue
            val t = spec.tableName
            val colsCsv = spec.trackedUpdateColumns.joinToString(", ") { "`$it`" }

            // 1. AFTER INSERT
            db.execSQL(
                """
                CREATE TRIGGER IF NOT EXISTS `trg_sync_${t}_ai`
                AFTER INSERT ON `$t`
                WHEN $NOT_APPLYING_REMOTE
                BEGIN
                    UPDATE `$t`
                    SET `updatedAt` = $NOW_MS_EXPR,
                        `deviceId` = $DEVICE_ID_EXPR
                    WHERE `id` = NEW.`id`;
                END;
                """.trimIndent()
            )

            // 2. AFTER UPDATE OF <non-aggregated, non-sync columns>
            // For tables with aggregated columns (balance / currentStock), also verify that
            // at least one non-aggregated column actually changed so even full-row @Update calls
            // that only modify balance/currentStock do not bump updatedAt.
            val updateGuard = if (spec.hasAggregatedColumns) {
                val anyChangedExpr = spec.trackedUpdateColumns.joinToString(" OR ") { col ->
                    "NEW.`$col` IS NOT OLD.`$col`"
                }
                "$NOT_APPLYING_REMOTE AND ($anyChangedExpr)"
            } else {
                NOT_APPLYING_REMOTE
            }

            db.execSQL(
                """
                CREATE TRIGGER IF NOT EXISTS `trg_sync_${t}_au`
                AFTER UPDATE OF $colsCsv ON `$t`
                WHEN $updateGuard
                BEGIN
                    UPDATE `$t`
                    SET `updatedAt` = $NOW_MS_EXPR,
                        `deviceId` = $DEVICE_ID_EXPR
                    WHERE `id` = NEW.`id`;
                END;
                """.trimIndent()
            )

            // 3. AFTER DELETE -> tombstone
            db.execSQL(
                """
                CREATE TRIGGER IF NOT EXISTS `trg_sync_${t}_ad`
                AFTER DELETE ON `$t`
                WHEN $NOT_APPLYING_REMOTE
                BEGIN
                    INSERT OR REPLACE INTO `sync_tombstones` (`entityType`, `entityId`, `deletedAt`, `deviceId`)
                    VALUES ('$t', CAST(OLD.`id` AS TEXT), $NOW_MS_EXPR, $DEVICE_ID_EXPR);
                END;
                """.trimIndent()
            )
        }
    }

    private fun tableExists(db: SupportSQLiteDatabase, tableName: String): Boolean {
        db.query(
            "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?",
            arrayOf(tableName)
        ).use { cursor ->
            return cursor.moveToFirst()
        }
    }
}
