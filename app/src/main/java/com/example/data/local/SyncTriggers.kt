package com.example.data.local

import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.model.SyncEventEntity
import com.example.data.model.SyncStateEntity

/**
 * ينشئ ويثبّت مشغّلات SQLite (triggers) لتتبّع الإضافة والتعديل والحذف تلقائياً على:
 * 1) الجداول الأساسية الـ9 (تحديث `updatedAt`/`deviceId`، مسح tombstone عند إعادة الإدراج، وإضافة سجل إلى `sync_outbox`).
 * 2) الجداول التشغيلية الـ20 (إضافة سجل إلى `sync_outbox` عند الإدراج، وأحداث `sync_events` عند الإلغاء أو تغيير حالة الطلب).
 *
 * الضمانات:
 * - لا تُعدّل `updatedAt` ولا تُضيف إلى `sync_outbox` عند تغيير الأعمدة المشتقة أو المحلية فقط
 *   (`currentStock`, `balance`, `imageUri`, `activeUserId`, `sampleDataLoaded`, `pinCode`, `pinHash`, `pinSalt`, `mustChangePin`).
 * - تتوقف المشغّلات تماماً عندما تكون `sync_state['applyingRemote'] != '0'`.
 * - مُرقّمة عبر `sync_state['sync_triggers_version']` لإعادة بنائها تلقائياً وبأمان عند أي ترقية.
 */
object SyncTriggers {

    const val TRIGGERS_VERSION = "11"

    private const val NOW_MS_EXPR =
        "CAST((julianday('now') - 2440587.5) * 86400000 AS INTEGER)"

    private const val NOT_APPLYING_REMOTE =
        "COALESCE((SELECT value FROM sync_state WHERE key = '${SyncStateEntity.KEY_APPLYING_REMOTE}'), '0') = '0'"

    private const val DEVICE_ID_EXPR =
        "NULLIF((SELECT value FROM sync_state WHERE key = '${SyncStateEntity.KEY_DEVICE_ID}'), '')"

    private const val ACTOR_USER_ID_EXPR =
        "NULLIF((SELECT value FROM sync_state WHERE key = '${SyncStateEntity.KEY_ACTIVE_USER_ID}'), '')"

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
                "minStock", "maxStock", "unit", "allowDecimalQty", "supplierId", "isActive",
                "hasExpiry", "expiryDate", "batchNumber", "itemType",
                "recipeNotes", "createdAt"
            ),
            hasAggregatedColumns = true // excludes currentStock, imageUri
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
                "creditLimit", "creditDays", "isUnreliable", "unreliableReason",
                "customerType", "defaultPriceTier", "defaultDiscountPercent",
                "isActive", "createdAt"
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
                "username", "fullName", "role", "permissions", "isActive",
                "pinHash", "pinSalt", "mustChangePin", "createdAt"
            ),
            hasAggregatedColumns = true // excludes plaintext pinCode
        ),
        TrackedTableSpec(
            tableName = "store_settings",
            trackedUpdateColumns = listOf(
                "storeName", "phone", "whatsapp", "email", "address", "taxNumber",
                "commercialRegistration", "currencySymbol", "currencyCode", "invoicePrefix",
                "invoiceFooterNotes", "showLogo", "showTax", "defaultTaxPercent",
                "allowNegativeStock", "allowSellingReservedStock", "requirePinOnLaunch", "defaultCountryCode",
                "inactivityLockMinutes", "fontSizeScale", "appThemeMode",
                "invoicePaperSize", "invoiceTitle", "invoiceHeaderNotes", "invoiceTerms",
                "showInvoiceTerms", "invoiceLogoBase64", "logoThreshold", "invoiceQrMode",
                "invoiceQrValue", "invoiceQrCaption", "invoiceAccentColor", "showCashierName",
                "showPartyDetails", "showItemCodes", "showInvoiceBarcode", "showReprintLabel",
                "printFontScale", "showStoreAddress", "showStorePhone", "showTaxNumber",
                "showCommercialReg", "shippingCompaniesJson", "waybillPaperSize",
                "waybillShowLogo", "waybillFooterNote", "whatsappShippingTemplate",
                "whatsappPaymentReminderTemplate", "mediaEnabled"
            ),
            hasAggregatedColumns = true // excludes activeUserId, sampleDataLoaded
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
        ),
        TrackedTableSpec(
            tableName = "media_assets",
            trackedUpdateColumns = listOf(
                "ownerType", "ownerId", "kind", "sortOrder", "isPrimary",
                "mime", "sizeBytes", "width", "height", "pageCount",
                "contentHash", "thumbHash", "displayName", "createdAt",
                "createdBy", "deleted"
            ),
            hasAggregatedColumns = false
        )
    )

    val TRACKED_TABLE_NAMES: Set<String> = TRACKED_TABLES.map { it.tableName }.toSet()

    val OPERATIONAL_TABLE_NAMES: List<String> = listOf(
        "sales",
        "sale_items",
        "sale_item_materials",
        "purchases",
        "purchase_items",
        "returns",
        "return_items",
        "stock_movements",
        "financial_transactions",
        "customer_ledger",
        "supplier_ledger",
        "expenses",
        "incomes",
        "orders",
        "order_items",
        "order_item_materials",
        "order_shipments",
        "inventory_counts",
        "inventory_count_items",
        "audit_logs",
        "damaged_stock_entries"
    )

    fun seedSyncStateDefaults(db: SupportSQLiteDatabase) {
        db.execSQL(
            "INSERT OR IGNORE INTO `sync_state` (`key`, `value`) VALUES ('${SyncStateEntity.KEY_APPLYING_REMOTE}', '0')"
        )
        db.execSQL(
            "INSERT OR IGNORE INTO `sync_state` (`key`, `value`) VALUES ('${SyncStateEntity.KEY_DEVICE_ID}', '')"
        )
    }

    /**
     * يثبّت أو يحدّث كل مشغّلات تتبّع التغييرات بأمان.
     * عند اختلاف إصدار المشغّلات ([TRIGGERS_VERSION]) أو عند `forceReinstall = true`
     * يُسقط كل مشغّلات `trg_sync_*` القديمة أولاً ويعيد إنشاءها بنظافة.
     */
    fun installAll(db: SupportSQLiteDatabase, forceReinstall: Boolean = false) {
        if (db.isReadOnly) return
        if (!tableExists(db, "sync_state") || !tableExists(db, "sync_tombstones")) return

        seedSyncStateDefaults(db)

        val hasOutbox = tableExists(db, "sync_outbox")
        val hasEvents = tableExists(db, "sync_events")
        val hasOutboxActorUserId = hasOutbox && columnExists(db, "sync_outbox", "actorUserId")
        if (hasOutbox && !hasOutboxActorUserId) {
            // لا نركّب مشغّلات تكتب في sync_outbox.actorUserId قبل MIGRATION_29_30 التي تضيف العمود،
            // ونُسقط أي مشغّلات قديمة إن وُجدت حتى لا تفشل عمليات الإدخال/التحديث أثناء الترقية.
            dropAllSyncTriggers(db)
            return
        }
        val targetVersion = if (hasOutbox && hasEvents) TRIGGERS_VERSION else "1"

        val currentVersion = getSyncStateValue(db, SyncStateEntity.KEY_TRIGGERS_VERSION)
        val shouldRebuild = forceReinstall || currentVersion != targetVersion

        if (shouldRebuild) {
            dropAllSyncTriggers(db)
        }

        // 1. مشغّلات الجداول الأساسية الـ9
        for (spec in TRACKED_TABLES) {
            if (!tableExists(db, spec.tableName)) continue
            val t = spec.tableName
            val colsCsv = spec.trackedUpdateColumns.joinToString(", ") { "`$it`" }
            val outboxInsertUpsert = if (hasOutbox) {
                "INSERT INTO `sync_outbox` (`tableName`, `entityId`, `opType`, `createdAt`, `uploaded`, `actorUserId`) VALUES ('$t', CAST(NEW.`id` AS TEXT), 'UPSERT', $NOW_MS_EXPR, 0, $ACTOR_USER_ID_EXPR);"
            } else {
                ""
            }
            val outboxInsertDelete = if (hasOutbox) {
                "INSERT INTO `sync_outbox` (`tableName`, `entityId`, `opType`, `createdAt`, `uploaded`, `actorUserId`) VALUES ('$t', CAST(OLD.`id` AS TEXT), 'DELETE', $NOW_MS_EXPR, 0, $ACTOR_USER_ID_EXPR);"
            } else {
                ""
            }

            // AFTER INSERT: update updatedAt/deviceId + delete stale tombstone + enqueue outbox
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
                    DELETE FROM `sync_tombstones`
                    WHERE `entityType` = '$t' AND `entityId` = CAST(NEW.`id` AS TEXT);
                    $outboxInsertUpsert
                END;
                """.trimIndent()
            )

            // AFTER UPDATE OF <non-aggregated, non-local, non-sensitive columns>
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
                    SET `updatedAt` = MAX($NOW_MS_EXPR, COALESCE(OLD.`updatedAt`, 0) + 1),
                        `deviceId` = $DEVICE_ID_EXPR
                    WHERE `id` = NEW.`id`;
                    $outboxInsertUpsert
                END;
                """.trimIndent()
            )

            // AFTER DELETE -> tombstone + outbox DELETE
            db.execSQL(
                """
                CREATE TRIGGER IF NOT EXISTS `trg_sync_${t}_ad`
                AFTER DELETE ON `$t`
                WHEN $NOT_APPLYING_REMOTE
                BEGIN
                    INSERT OR REPLACE INTO `sync_tombstones` (`entityType`, `entityId`, `deletedAt`, `deviceId`)
                    VALUES ('$t', CAST(OLD.`id` AS TEXT), $NOW_MS_EXPR, $DEVICE_ID_EXPR);
                    $outboxInsertDelete
                END;
                """.trimIndent()
            )
        }

        // 2. مشغّلات الجداول التشغيلية الـ20 (Append-Only -> sync_outbox)
        if (hasOutbox) {
            for (t in OPERATIONAL_TABLE_NAMES) {
                if (!tableExists(db, t)) continue
                db.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS `trg_sync_op_${t}_ai`
                    AFTER INSERT ON `$t`
                    WHEN $NOT_APPLYING_REMOTE
                    BEGIN
                        INSERT INTO `sync_outbox` (`tableName`, `entityId`, `opType`, `createdAt`, `uploaded`, `actorUserId`)
                        VALUES ('$t', CAST(NEW.`id` AS TEXT), 'UPSERT', $NOW_MS_EXPR, 0, $ACTOR_USER_ID_EXPR);
                    END;
                    """.trimIndent()
                )
            }

            // تحديثات الشحنات (باستثناء printedCount و lastPrintedAt المحليين)
            if (tableExists(db, "order_shipments")) {
                db.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS `trg_sync_op_order_shipments_au`
                    AFTER UPDATE OF `shippingCompany`, `trackingNumber`, `trackingUrl`, `receiverPhone2`, `governorate`, `city`, `parcelCount`, `weightKg`, `codAmount`, `allowOpenPackage`, `isFragile`, `deliveryNotes`, `showItemsOnLabel` ON `order_shipments`
                    WHEN $NOT_APPLYING_REMOTE AND (
                        NEW.`shippingCompany` IS NOT OLD.`shippingCompany` OR
                        NEW.`trackingNumber` IS NOT OLD.`trackingNumber` OR
                        NEW.`trackingUrl` IS NOT OLD.`trackingUrl` OR
                        NEW.`receiverPhone2` IS NOT OLD.`receiverPhone2` OR
                        NEW.`governorate` IS NOT OLD.`governorate` OR
                        NEW.`city` IS NOT OLD.`city` OR
                        NEW.`parcelCount` IS NOT OLD.`parcelCount` OR
                        NEW.`weightKg` IS NOT OLD.`weightKg` OR
                        NEW.`codAmount` IS NOT OLD.`codAmount` OR
                        NEW.`allowOpenPackage` IS NOT OLD.`allowOpenPackage` OR
                        NEW.`isFragile` IS NOT OLD.`isFragile` OR
                        NEW.`deliveryNotes` IS NOT OLD.`deliveryNotes` OR
                        NEW.`showItemsOnLabel` IS NOT OLD.`showItemsOnLabel`
                    )
                    BEGIN
                        INSERT INTO `sync_outbox` (`tableName`, `entityId`, `opType`, `createdAt`, `uploaded`, `actorUserId`)
                        VALUES ('order_shipments', CAST(NEW.`id` AS TEXT), 'UPSERT', $NOW_MS_EXPR, 0, $ACTOR_USER_ID_EXPR);
                    END;
                    """.trimIndent()
                )
            }

            // تحديثات جلسات الجرد
            if (tableExists(db, "inventory_counts")) {
                db.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS `trg_sync_op_inventory_counts_au`
                    AFTER UPDATE OF `title`, `status`, `notes`, `totalSystemQty`, `totalActualQty`, `totalVarianceQty` ON `inventory_counts`
                    WHEN $NOT_APPLYING_REMOTE AND (
                        NEW.`title` IS NOT OLD.`title` OR
                        NEW.`status` IS NOT OLD.`status` OR
                        NEW.`notes` IS NOT OLD.`notes` OR
                        NEW.`totalSystemQty` IS NOT OLD.`totalSystemQty` OR
                        NEW.`totalActualQty` IS NOT OLD.`totalActualQty` OR
                        NEW.`totalVarianceQty` IS NOT OLD.`totalVarianceQty`
                    )
                    BEGIN
                        INSERT INTO `sync_outbox` (`tableName`, `entityId`, `opType`, `createdAt`, `uploaded`, `actorUserId`)
                        VALUES ('inventory_counts', CAST(NEW.`id` AS TEXT), 'UPSERT', $NOW_MS_EXPR, 0, $ACTOR_USER_ID_EXPR);
                    END;
                    """.trimIndent()
                )
            }

            // تحديثات بيانات رأس الطلب غير المرتبطة بالحالة (مثل إعادة ربط العميل عند الدمج أو التحديث المباشر)
            // ملاحظة: updateOrderWithOutcome يعطّل المشغّلات ويرسل حدث ORDER_EDIT الذري.
            if (tableExists(db, "orders")) {
                db.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS `trg_sync_op_orders_au`
                    AFTER UPDATE OF `customerId`, `customerName`, `customerPhone`, `address`, `source`,
                        `itemsTotal`, `shippingCost`, `discount`, `finalAmount`, `paymentMethod`, `notes` ON `orders`
                    WHEN $NOT_APPLYING_REMOTE AND (
                        NEW.`customerId` IS NOT OLD.`customerId` OR
                        NEW.`customerName` IS NOT OLD.`customerName` OR
                        NEW.`customerPhone` IS NOT OLD.`customerPhone` OR
                        NEW.`address` IS NOT OLD.`address` OR
                        NEW.`source` IS NOT OLD.`source` OR
                        NEW.`itemsTotal` IS NOT OLD.`itemsTotal` OR
                        NEW.`shippingCost` IS NOT OLD.`shippingCost` OR
                        NEW.`discount` IS NOT OLD.`discount` OR
                        NEW.`finalAmount` IS NOT OLD.`finalAmount` OR
                        NEW.`paymentMethod` IS NOT OLD.`paymentMethod` OR
                        NEW.`notes` IS NOT OLD.`notes`
                    )
                    BEGIN
                        INSERT INTO `sync_outbox` (`tableName`, `entityId`, `opType`, `createdAt`, `uploaded`, `actorUserId`)
                        VALUES ('orders', CAST(NEW.`id` AS TEXT), 'UPSERT', $NOW_MS_EXPR, 0, $ACTOR_USER_ID_EXPR);
                    END;
                    """.trimIndent()
                )
            }

            // تحديثات قيود كشف حساب العميل (باستثناء runningBalance المشتق محلياً)
            if (tableExists(db, "customer_ledger")) {
                db.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS `trg_sync_op_customer_ledger_au`
                    AFTER UPDATE OF `customerId`, `date`, `type`, `refId`, `refNumber`, `debit`, `credit`, `userId`, `notes` ON `customer_ledger`
                    WHEN $NOT_APPLYING_REMOTE AND (
                        NEW.`customerId` IS NOT OLD.`customerId` OR
                        NEW.`date` IS NOT OLD.`date` OR
                        NEW.`type` IS NOT OLD.`type` OR
                        NEW.`refId` IS NOT OLD.`refId` OR
                        NEW.`refNumber` IS NOT OLD.`refNumber` OR
                        NEW.`debit` IS NOT OLD.`debit` OR
                        NEW.`credit` IS NOT OLD.`credit` OR
                        NEW.`userId` IS NOT OLD.`userId` OR
                        NEW.`notes` IS NOT OLD.`notes`
                    )
                    BEGIN
                        INSERT INTO `sync_outbox` (`tableName`, `entityId`, `opType`, `createdAt`, `uploaded`, `actorUserId`)
                        VALUES ('customer_ledger', CAST(NEW.`id` AS TEXT), 'UPSERT', $NOW_MS_EXPR, 0, $ACTOR_USER_ID_EXPR);
                    END;
                    """.trimIndent()
                )
            }
        }

        // 3. مشغّلات أحداث تغيير الحالة غير القابلة للتعديل (sync_events)
        if (hasOutbox && hasEvents) {
            // أي حدث يُدرج في sync_events يُضاف تلقائياً إلى sync_outbox
            db.execSQL(
                """
                CREATE TRIGGER IF NOT EXISTS `trg_sync_events_ai`
                AFTER INSERT ON `sync_events`
                WHEN $NOT_APPLYING_REMOTE
                BEGIN
                    INSERT INTO `sync_outbox` (`tableName`, `entityId`, `opType`, `createdAt`, `uploaded`, `actorUserId`)
                    VALUES ('sync_events', NEW.`id`, 'EVENT', $NOW_MS_EXPR, 0, $ACTOR_USER_ID_EXPR);
                END;
                """.trimIndent()
            )

            // إلغاء فاتورة بيع (VOID) -> حدث SALE_VOID
            if (tableExists(db, "sales")) {
                db.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS `trg_sync_ev_sale_void`
                    AFTER UPDATE OF `status` ON `sales`
                    WHEN $NOT_APPLYING_REMOTE AND NEW.`status` = 'VOIDED' AND OLD.`status` != 'VOIDED'
                    BEGIN
                        INSERT INTO `sync_events` (`id`, `eventType`, `targetId`, `payloadJson`, `hlc`, `deviceId`, `createdAt`)
                        VALUES (
                            'ev_sv_' || lower(hex(randomblob(12))),
                            '${SyncEventEntity.TYPE_SALE_VOID}',
                            NEW.`id`,
                            '{"status":"VOIDED"}',
                            '',
                            $DEVICE_ID_EXPR,
                            $NOW_MS_EXPR
                        );
                    END;
                    """.trimIndent()
                )
            }

            // إلغاء فاتورة شراء (VOID) -> حدث PURCHASE_VOID
            if (tableExists(db, "purchases")) {
                db.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS `trg_sync_ev_purchase_void`
                    AFTER UPDATE OF `status` ON `purchases`
                    WHEN $NOT_APPLYING_REMOTE AND NEW.`status` = 'VOIDED' AND OLD.`status` != 'VOIDED'
                    BEGIN
                        INSERT INTO `sync_events` (`id`, `eventType`, `targetId`, `payloadJson`, `hlc`, `deviceId`, `createdAt`)
                        VALUES (
                            'ev_pv_' || lower(hex(randomblob(12))),
                            '${SyncEventEntity.TYPE_PURCHASE_VOID}',
                            NEW.`id`,
                            '{"status":"VOIDED"}',
                            '',
                            $DEVICE_ID_EXPR,
                            $NOW_MS_EXPR
                        );
                    END;
                    """.trimIndent()
                )
            }

            // تحديث حالة أو تسوية طلب أونلاين -> حدث ORDER_STATUS
            if (tableExists(db, "orders")) {
                db.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS `trg_sync_ev_order_status`
                    AFTER UPDATE OF `status`, `paymentStatus`, `deliveredAt`, `saleId`, `customerId`,
                        `depositAmount`, `depositAccountId`, `depositTxId`, `depositResolution`,
                        `actualShippingCost`, `shippingExpenseId`, `deliveryAccountId` ON `orders`
                    WHEN $NOT_APPLYING_REMOTE AND (
                        NEW.`status` IS NOT OLD.`status` OR
                        NEW.`paymentStatus` IS NOT OLD.`paymentStatus` OR
                        NEW.`deliveredAt` IS NOT OLD.`deliveredAt` OR
                        NEW.`saleId` IS NOT OLD.`saleId` OR
                        NEW.`customerId` IS NOT OLD.`customerId` OR
                        NEW.`depositAmount` IS NOT OLD.`depositAmount` OR
                        NEW.`depositAccountId` IS NOT OLD.`depositAccountId` OR
                        NEW.`depositTxId` IS NOT OLD.`depositTxId` OR
                        NEW.`depositResolution` IS NOT OLD.`depositResolution` OR
                        NEW.`actualShippingCost` IS NOT OLD.`actualShippingCost` OR
                        NEW.`shippingExpenseId` IS NOT OLD.`shippingExpenseId` OR
                        NEW.`deliveryAccountId` IS NOT OLD.`deliveryAccountId`
                    )
                    BEGIN
                        INSERT INTO `sync_events` (`id`, `eventType`, `targetId`, `payloadJson`, `hlc`, `deviceId`, `createdAt`)
                        VALUES (
                            'ev_os_' || lower(hex(randomblob(12))),
                            '${SyncEventEntity.TYPE_ORDER_STATUS}',
                            NEW.`id`,
                            '{"status":"' || replace(COALESCE(NEW.`status`, ''), '"', '') ||
                                '","paymentStatus":"' || replace(COALESCE(NEW.`paymentStatus`, ''), '"', '') ||
                                '","deliveredAt":' || COALESCE(CAST(NEW.`deliveredAt` AS TEXT), 'null') ||
                                ',"saleId":' || CASE WHEN NEW.`saleId` IS NULL THEN 'null' ELSE '"' || replace(NEW.`saleId`, '"', '') || '"' END ||
                                ',"customerId":' || CASE WHEN NEW.`customerId` IS NULL THEN 'null' ELSE '"' || replace(NEW.`customerId`, '"', '') || '"' END ||
                                ',"depositAmount":' || COALESCE(CAST(NEW.`depositAmount` AS TEXT), '0.0') ||
                                ',"depositAccountId":' || CASE WHEN NEW.`depositAccountId` IS NULL THEN 'null' ELSE '"' || replace(NEW.`depositAccountId`, '"', '') || '"' END ||
                                ',"depositTxId":' || CASE WHEN NEW.`depositTxId` IS NULL THEN 'null' ELSE '"' || replace(NEW.`depositTxId`, '"', '') || '"' END ||
                                ',"depositResolution":"' || replace(COALESCE(NEW.`depositResolution`, ''), '"', '') || '"' ||
                                ',"actualShippingCost":' || COALESCE(CAST(NEW.`actualShippingCost` AS TEXT), 'null') ||
                                ',"shippingExpenseId":' || CASE WHEN NEW.`shippingExpenseId` IS NULL THEN 'null' ELSE '"' || replace(NEW.`shippingExpenseId`, '"', '') || '"' END ||
                                ',"deliveryAccountId":' || CASE WHEN NEW.`deliveryAccountId` IS NULL THEN 'null' ELSE '"' || replace(NEW.`deliveryAccountId`, '"', '') || '"' END ||
                                '}',
                            '',
                            $DEVICE_ID_EXPR,
                            $NOW_MS_EXPR
                        );
                    END;
                    """.trimIndent()
                )
            }
        }

        db.execSQL(
            "INSERT OR REPLACE INTO `sync_state` (`key`, `value`) VALUES ('${SyncStateEntity.KEY_TRIGGERS_VERSION}', '$targetVersion')"
        )
    }

    private fun dropAllSyncTriggers(db: SupportSQLiteDatabase) {
        val names = mutableListOf<String>()
        db.query("SELECT name FROM sqlite_master WHERE type = 'trigger' AND name LIKE 'trg_sync_%'").use { c ->
            while (c.moveToNext()) {
                names.add(c.getString(0))
            }
        }
        for (name in names) {
            db.execSQL("DROP TRIGGER IF EXISTS `$name`")
        }
    }

    private fun getSyncStateValue(db: SupportSQLiteDatabase, key: String): String? {
        db.query("SELECT value FROM `sync_state` WHERE `key` = ? LIMIT 1", arrayOf(key)).use { c ->
            return if (c.moveToFirst()) c.getString(0) else null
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

    private fun columnExists(db: SupportSQLiteDatabase, tableName: String, columnName: String): Boolean {
        db.query("PRAGMA table_info(`$tableName`)").use { cursor ->
            val nameIdx = cursor.getColumnIndex("name")
            if (nameIdx < 0) return false
            while (cursor.moveToNext()) {
                if (cursor.getString(nameIdx) == columnName) return true
            }
            return false
        }
    }
}
