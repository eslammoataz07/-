package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.local.dao.*
import com.example.data.model.*

@Database(
    entities = [
        UserEntity::class,
        CategoryEntity::class,
        ProductEntity::class,
        CustomerEntity::class,
        SupplierEntity::class,
        SaleEntity::class,
        SaleItemEntity::class,
        PurchaseEntity::class,
        PurchaseItemEntity::class,
        ReturnEntity::class,
        ReturnItemEntity::class,
        AccountEntity::class,
        FinancialTransactionEntity::class,
        ExpenseEntity::class,
        IncomeEntity::class,
        StockMovementEntity::class,
        InventoryCountEntity::class,
        InventoryCountItemEntity::class,
        InventoryCountDraftEntity::class,
        InventoryCountDraftItemEntity::class,
        AuditLogEntity::class,
        StoreSettingsEntity::class,
        OrderEntity::class,
        OrderItemEntity::class,
        ServiceRecipeItemEntity::class,
        SaleItemMaterialEntity::class,
        CustomerLedgerEntryEntity::class,
        SupplierLedgerEntryEntity::class,
        ShipmentEntity::class,
        OrderItemMaterialEntity::class,
        NoteEntity::class,
        SyncTombstoneEntity::class,
        SyncStateEntity::class,
        SyncOutboxEntity::class,
        SyncEventEntity::class,
        SyncConflictEntity::class,
        MediaAssetEntity::class,
        MediaLocalStateEntity::class,
        DamagedStockEntryEntity::class,
        LanSyncLogEntity::class,
        LanPeerEntity::class,
        LanRejectedOperationEntity::class
    ],
    version = AppDatabase.CURRENT_DB_VERSION,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {

    abstract fun userDao(): UserDao
    abstract fun categoryDao(): CategoryDao
    abstract fun productDao(): ProductDao
    abstract fun customerDao(): CustomerDao
    abstract fun supplierDao(): SupplierDao
    abstract fun saleDao(): SaleDao
    abstract fun purchaseDao(): PurchaseDao
    abstract fun returnDao(): ReturnDao
    abstract fun accountDao(): AccountDao
    abstract fun expenseDao(): ExpenseDao
    abstract fun incomeDao(): IncomeDao
    abstract fun stockMovementDao(): StockMovementDao
    abstract fun inventoryCountDao(): InventoryCountDao
    abstract fun auditLogDao(): AuditLogDao
    abstract fun storeSettingsDao(): StoreSettingsDao
    abstract fun orderDao(): OrderDao
    abstract fun serviceRecipeItemDao(): ServiceRecipeItemDao
    abstract fun saleItemMaterialDao(): SaleItemMaterialDao
    abstract fun customerLedgerDao(): CustomerLedgerDao
    abstract fun supplierLedgerDao(): SupplierLedgerDao
    abstract fun shipmentDao(): ShipmentDao
    abstract fun orderItemMaterialDao(): OrderItemMaterialDao
    abstract fun noteDao(): NoteDao
    abstract fun syncDao(): SyncDao
    abstract fun mediaDao(): MediaDao
    abstract fun damagedStockDao(): DamagedStockDao
    abstract fun lanSyncDao(): LanSyncDao

    companion object {
        const val CURRENT_DB_VERSION = 31

        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getNullableInstance(): AppDatabase? = INSTANCE

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Ensure tables introduced in version 2 exist without data destruction
                // (Columns added later in MIGRATION_3_4 and MIGRATION_4_5 are added sequentially by those migrations)
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS orders (
                        id TEXT NOT NULL PRIMARY KEY,
                        orderNumber INTEGER NOT NULL,
                        customerName TEXT NOT NULL,
                        customerPhone TEXT NOT NULL,
                        address TEXT NOT NULL,
                        source TEXT NOT NULL,
                        status TEXT NOT NULL,
                        itemsTotal REAL NOT NULL,
                        shippingCost REAL NOT NULL,
                        discount REAL NOT NULL,
                        finalAmount REAL NOT NULL,
                        paymentMethod TEXT NOT NULL,
                        paymentStatus TEXT NOT NULL,
                        notes TEXT NOT NULL,
                        saleId TEXT,
                        createdAt INTEGER NOT NULL,
                        deliveredAt INTEGER
                    )
                """.trimIndent())

                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS order_items (
                        id TEXT NOT NULL PRIMARY KEY,
                        orderId TEXT NOT NULL,
                        productId TEXT NOT NULL,
                        productName TEXT NOT NULL,
                        unitPrice REAL NOT NULL,
                        quantity REAL NOT NULL,
                        subtotal REAL NOT NULL
                    )
                """.trimIndent())
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE suppliers ADD COLUMN isActive INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE purchases ADD COLUMN status TEXT NOT NULL DEFAULT 'COMPLETED'")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE products ADD COLUMN itemType TEXT NOT NULL DEFAULT 'PRODUCT'")
                db.execSQL("ALTER TABLE products ADD COLUMN recipeNotes TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE sale_items ADD COLUMN itemType TEXT NOT NULL DEFAULT 'PRODUCT'")
                db.execSQL("ALTER TABLE sale_items ADD COLUMN notes TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE order_items ADD COLUMN itemType TEXT NOT NULL DEFAULT 'PRODUCT'")
                db.execSQL("ALTER TABLE order_items ADD COLUMN notes TEXT NOT NULL DEFAULT ''")

                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS service_recipe_items (
                        id TEXT NOT NULL PRIMARY KEY,
                        serviceId TEXT NOT NULL,
                        materialId TEXT NOT NULL,
                        materialName TEXT NOT NULL,
                        quantityPerUnit REAL NOT NULL,
                        unit TEXT NOT NULL DEFAULT ''
                    )
                """.trimIndent())

                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS sale_item_materials (
                        id TEXT NOT NULL PRIMARY KEY,
                        saleId TEXT NOT NULL,
                        saleItemId TEXT NOT NULL,
                        materialId TEXT NOT NULL,
                        materialName TEXT NOT NULL,
                        quantityConsumed REAL NOT NULL,
                        unitCost REAL NOT NULL,
                        totalCost REAL NOT NULL,
                        unit TEXT NOT NULL DEFAULT ''
                    )
                """.trimIndent())
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE orders ADD COLUMN customerId TEXT")
                db.execSQL("ALTER TABLE order_items ADD COLUMN buyCost REAL")
                db.execSQL("ALTER TABLE order_items ADD COLUMN discount REAL NOT NULL DEFAULT 0.0")
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE store_settings ADD COLUMN defaultCountryCode TEXT NOT NULL DEFAULT '+20'")
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 1. Users pinHash, pinSalt, mustChangePin
                db.execSQL("ALTER TABLE users ADD COLUMN pinHash TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE users ADD COLUMN pinSalt TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE users ADD COLUMN mustChangePin INTEGER NOT NULL DEFAULT 0")

                // Convert existing plaintext PINs to PBKDF2WithHmacSHA256 (120,000 iterations)
                val cursor = db.query("SELECT id, username, pinCode FROM users")
                while (cursor.moveToNext()) {
                    val id = cursor.getString(0)
                    val username = cursor.getString(1)
                    val rawPin = cursor.getString(2) ?: "1234"
                    val salt = com.example.util.SecurityUtils.generateSalt()
                    val hash = com.example.util.SecurityUtils.hashPin(if (rawPin.isNotBlank()) rawPin else "1234", salt)
                    val mustChange = if (username.equals("admin", ignoreCase = true) || rawPin == "1234") 1 else 0
                    db.execSQL(
                        "UPDATE users SET pinHash = ?, pinSalt = ?, mustChangePin = ?, pinCode = '' WHERE id = ?",
                        arrayOf(hash, salt, mustChange, id)
                    )
                }
                cursor.close()

                // 2. Sale Entity new columns & unique index
                db.execSQL("ALTER TABLE sales ADD COLUMN returnedAmount REAL NOT NULL DEFAULT 0.0")
                db.execSQL("ALTER TABLE sales ADD COLUMN refundedCash REAL NOT NULL DEFAULT 0.0")
                db.execSQL("ALTER TABLE sales ADD COLUMN debtOffsetAmount REAL NOT NULL DEFAULT 0.0")
                db.execSQL("ALTER TABLE sales ADD COLUMN creditIssued REAL NOT NULL DEFAULT 0.0")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_sales_invoiceNumber ON sales(invoiceNumber)")

                // 3. Return Entity new columns & unique index
                db.execSQL("ALTER TABLE returns ADD COLUMN cashRefunded REAL NOT NULL DEFAULT 0.0")
                db.execSQL("ALTER TABLE returns ADD COLUMN debtOffset REAL NOT NULL DEFAULT 0.0")
                db.execSQL("ALTER TABLE returns ADD COLUMN creditIssued REAL NOT NULL DEFAULT 0.0")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_returns_returnNumber ON returns(returnNumber)")

                // 4. ReturnItem Entity new columns
                db.execSQL("ALTER TABLE return_items ADD COLUMN saleItemId TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE return_items ADD COLUMN itemType TEXT NOT NULL DEFAULT 'PRODUCT'")
                db.execSQL("ALTER TABLE return_items ADD COLUMN unitCost REAL NOT NULL DEFAULT 0.0")
                db.execSQL("ALTER TABLE return_items ADD COLUMN netUnitPrice REAL NOT NULL DEFAULT 0.0")
                db.execSQL("ALTER TABLE return_items ADD COLUMN taxPortion REAL NOT NULL DEFAULT 0.0")

                // 5. Create customer_ledger table and indices
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS customer_ledger (
                        id TEXT NOT NULL PRIMARY KEY,
                        customerId TEXT NOT NULL,
                        date INTEGER NOT NULL,
                        type TEXT NOT NULL,
                        refId TEXT,
                        refNumber TEXT NOT NULL DEFAULT '',
                        debit REAL NOT NULL DEFAULT 0.0,
                        credit REAL NOT NULL DEFAULT 0.0,
                        runningBalance REAL NOT NULL DEFAULT 0.0,
                        userId TEXT NOT NULL DEFAULT '',
                        notes TEXT NOT NULL DEFAULT ''
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_customer_ledger_customerId ON customer_ledger(customerId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_customer_ledger_date ON customer_ledger(date)")

                // 6. Create supplier_ledger table and indices
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS supplier_ledger (
                        id TEXT NOT NULL PRIMARY KEY,
                        supplierId TEXT NOT NULL,
                        date INTEGER NOT NULL,
                        type TEXT NOT NULL,
                        refId TEXT,
                        refNumber TEXT NOT NULL DEFAULT '',
                        debit REAL NOT NULL DEFAULT 0.0,
                        credit REAL NOT NULL DEFAULT 0.0,
                        runningBalance REAL NOT NULL DEFAULT 0.0,
                        userId TEXT NOT NULL DEFAULT '',
                        notes TEXT NOT NULL DEFAULT ''
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_supplier_ledger_supplierId ON supplier_ledger(supplierId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_supplier_ledger_date ON supplier_ledger(date)")

                // 7. Backfill customer_ledger for existing customer balances as OPENING
                val now = System.currentTimeMillis()
                val custCursor = db.query("SELECT id, balance FROM customers WHERE balance != 0")
                while (custCursor.moveToNext()) {
                    val custId = custCursor.getString(0)
                    val bal = custCursor.getDouble(1)
                    val debit = if (bal > 0) bal else 0.0
                    val credit = if (bal < 0) -bal else 0.0
                    val ledgerId = "opening_cust_$custId"
                    db.execSQL(
                        "INSERT OR IGNORE INTO customer_ledger (id, customerId, date, type, refNumber, debit, credit, runningBalance, notes) VALUES (?, ?, ?, 'OPENING', 'OPENING-BAL', ?, ?, ?, 'رصيد افتتاحي سابق')",
                        arrayOf(ledgerId, custId, now, debit, credit, bal)
                    )
                }
                custCursor.close()

                // 8. Backfill supplier_ledger for existing supplier balances as OPENING
                val suppCursor = db.query("SELECT id, balance FROM suppliers WHERE balance != 0")
                while (suppCursor.moveToNext()) {
                    val suppId = suppCursor.getString(0)
                    val bal = suppCursor.getDouble(1)
                    val debit = if (bal > 0) bal else 0.0
                    val credit = if (bal < 0) -bal else 0.0
                    val ledgerId = "opening_supp_$suppId"
                    db.execSQL(
                        "INSERT OR IGNORE INTO supplier_ledger (id, supplierId, date, type, refNumber, debit, credit, runningBalance, notes) VALUES (?, ?, ?, 'OPENING', 'OPENING-BAL', ?, ?, ?, 'رصيد افتتاحي سابق')",
                        arrayOf(ledgerId, suppId, now, debit, credit, bal)
                    )
                }
                suppCursor.close()

                // 9. Backfill returnedAmount in sales from existing returns table
                db.execSQL("""
                    UPDATE sales SET returnedAmount = (
                        SELECT COALESCE(SUM(returns.totalAmount), 0.0) 
                        FROM returns 
                        WHERE returns.originalInvoiceId = sales.id
                    ) WHERE id IN (SELECT DISTINCT originalInvoiceId FROM returns WHERE originalInvoiceId IS NOT NULL)
                """.trimIndent())
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE sales ADD COLUMN paidAtSale REAL NOT NULL DEFAULT 0.0")
                db.execSQL("ALTER TABLE sales ADD COLUMN creditAtSale REAL NOT NULL DEFAULT 0.0")
                db.execSQL("UPDATE sales SET paidAtSale = paidAmount, creditAtSale = remainingAmount")
                db.execSQL("ALTER TABLE store_settings ADD COLUMN inactivityLockMinutes INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE store_settings ADD COLUMN fontSizeScale TEXT NOT NULL DEFAULT 'MEDIUM'")
                db.execSQL("ALTER TABLE store_settings ADD COLUMN appThemeMode TEXT NOT NULL DEFAULT 'SYSTEM'")
            }
        }

        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE customers ADD COLUMN isUnreliable INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE customers ADD COLUMN unreliableReason TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_products_barcode` ON `products` (`barcode`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_products_categoryId` ON `products` (`categoryId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_service_recipe_items_serviceId` ON `service_recipe_items` (`serviceId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_sale_items_saleId` ON `sale_items` (`saleId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_sale_items_productId` ON `sale_items` (`productId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_sale_item_materials_saleId` ON `sale_item_materials` (`saleId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_purchase_items_purchaseId` ON `purchase_items` (`purchaseId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_return_items_returnId` ON `return_items` (`returnId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_order_items_orderId` ON `order_items` (`orderId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_inventory_count_items_countId` ON `inventory_count_items` (`countId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_stock_movements_productId` ON `stock_movements` (`productId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_financial_transactions_accountId` ON `financial_transactions` (`accountId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_sales_customerId` ON `sales` (`customerId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_sales_createdAt` ON `sales` (`createdAt`)")
            }
        }

        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE store_settings ADD COLUMN invoicePaperSize TEXT NOT NULL DEFAULT 'A4'")
                db.execSQL("ALTER TABLE store_settings ADD COLUMN invoiceTitle TEXT NOT NULL DEFAULT 'فاتورة'")
                db.execSQL("ALTER TABLE store_settings ADD COLUMN invoiceHeaderNotes TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE store_settings ADD COLUMN invoiceTerms TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE store_settings ADD COLUMN showInvoiceTerms INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE store_settings ADD COLUMN invoiceLogoBase64 TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE store_settings ADD COLUMN logoThreshold INTEGER NOT NULL DEFAULT 55")
                db.execSQL("ALTER TABLE store_settings ADD COLUMN invoiceQrMode TEXT NOT NULL DEFAULT 'NONE'")
                db.execSQL("ALTER TABLE store_settings ADD COLUMN invoiceQrValue TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE store_settings ADD COLUMN invoiceQrCaption TEXT NOT NULL DEFAULT 'امسح للتواصل'")
                db.execSQL("ALTER TABLE store_settings ADD COLUMN invoiceAccentColor TEXT NOT NULL DEFAULT '#0B2A5B'")
                db.execSQL("ALTER TABLE store_settings ADD COLUMN showCashierName INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE store_settings ADD COLUMN showPartyDetails INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE store_settings ADD COLUMN showItemCodes INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE store_settings ADD COLUMN showInvoiceBarcode INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE store_settings ADD COLUMN showReprintLabel INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE store_settings ADD COLUMN printFontScale TEXT NOT NULL DEFAULT 'MEDIUM'")
                db.execSQL("ALTER TABLE store_settings ADD COLUMN showStoreAddress INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE store_settings ADD COLUMN showStorePhone INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE store_settings ADD COLUMN showTaxNumber INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE store_settings ADD COLUMN showCommercialReg INTEGER NOT NULL DEFAULT 1")
            }
        }

        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS order_shipments (
                        id TEXT NOT NULL PRIMARY KEY,
                        orderId TEXT NOT NULL,
                        shippingCompany TEXT NOT NULL,
                        trackingNumber TEXT NOT NULL,
                        trackingUrl TEXT NOT NULL,
                        receiverPhone2 TEXT NOT NULL,
                        governorate TEXT NOT NULL,
                        city TEXT NOT NULL,
                        parcelCount INTEGER NOT NULL,
                        weightKg REAL,
                        codAmount REAL NOT NULL,
                        allowOpenPackage INTEGER NOT NULL,
                        isFragile INTEGER NOT NULL,
                        deliveryNotes TEXT NOT NULL,
                        showItemsOnLabel INTEGER NOT NULL,
                        createdAt INTEGER NOT NULL,
                        updatedAt INTEGER NOT NULL,
                        printedCount INTEGER NOT NULL,
                        lastPrintedAt INTEGER
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_order_shipments_orderId ON order_shipments(orderId)"
                )
                val defaultCompaniesSql = StoreSettingsEntity.DEFAULT_SHIPPING_COMPANIES_JSON.replace("'", "''")
                val defaultWhatsappSql = StoreSettingsEntity.DEFAULT_WHATSAPP_SHIPPING_TEMPLATE.replace("'", "''")
                db.execSQL("ALTER TABLE store_settings ADD COLUMN shippingCompaniesJson TEXT NOT NULL DEFAULT '$defaultCompaniesSql'")
                db.execSQL("ALTER TABLE store_settings ADD COLUMN waybillPaperSize TEXT NOT NULL DEFAULT 'A6'")
                db.execSQL("ALTER TABLE store_settings ADD COLUMN waybillShowLogo INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE store_settings ADD COLUMN waybillFooterNote TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE store_settings ADD COLUMN whatsappShippingTemplate TEXT NOT NULL DEFAULT '$defaultWhatsappSql'")
            }
        }

        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_returns_createdAt` ON `returns` (`createdAt`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_expenses_date` ON `expenses` (`date`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_incomes_date` ON `incomes` (`date`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_return_items_returnId` ON `return_items` (`returnId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_purchases_createdAt` ON `purchases` (`createdAt`)")
            }
        }

        val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_financial_transactions_date` ON `financial_transactions` (`date`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_financial_transactions_type_date` ON `financial_transactions` (`type`, `date`)")
            }
        }

        val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `order_item_materials` (
                        `id` TEXT NOT NULL,
                        `orderId` TEXT NOT NULL,
                        `orderItemId` TEXT NOT NULL,
                        `materialId` TEXT NOT NULL,
                        `materialName` TEXT NOT NULL,
                        `quantity` REAL NOT NULL,
                        `unitCost` REAL NOT NULL,
                        `totalCost` REAL NOT NULL,
                        `unit` TEXT NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_order_item_materials_orderId` ON `order_item_materials` (`orderId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_order_item_materials_orderItemId` ON `order_item_materials` (`orderItemId`)")
            }
        }

        val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `notes` (
                        `id` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `content` TEXT NOT NULL,
                        `colorKey` TEXT NOT NULL,
                        `isPinned` INTEGER NOT NULL,
                        `isArchived` INTEGER NOT NULL,
                        `isChecklist` INTEGER NOT NULL,
                        `checklistJson` TEXT NOT NULL,
                        `ownerUserId` TEXT NOT NULL,
                        `ownerName` TEXT NOT NULL,
                        `isShared` INTEGER NOT NULL,
                        `reminderAt` INTEGER,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        `deletedAt` INTEGER,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_notes_ownerUserId` ON `notes` (`ownerUserId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_notes_deletedAt` ON `notes` (`deletedAt`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_notes_updatedAt` ON `notes` (`updatedAt`)")
            }
        }

        val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val nowMs = System.currentTimeMillis()

                // 1. Add updatedAt & deviceId to core tables that have createdAt
                val tablesWithCreatedAt = listOf(
                    "users",
                    "categories",
                    "products",
                    "customers",
                    "suppliers",
                    "accounts"
                )
                for (table in tablesWithCreatedAt) {
                    db.execSQL("ALTER TABLE `$table` ADD COLUMN `updatedAt` INTEGER NOT NULL DEFAULT 0")
                    db.execSQL("UPDATE `$table` SET `updatedAt` = CASE WHEN `createdAt` > 0 THEN `createdAt` ELSE $nowMs END")
                    db.execSQL("ALTER TABLE `$table` ADD COLUMN `deviceId` TEXT")
                }

                // 2. Add updatedAt & deviceId to core tables without createdAt
                val tablesWithoutCreatedAt = listOf(
                    "store_settings",
                    "service_recipe_items"
                )
                for (table in tablesWithoutCreatedAt) {
                    db.execSQL("ALTER TABLE `$table` ADD COLUMN `updatedAt` INTEGER NOT NULL DEFAULT 0")
                    db.execSQL("UPDATE `$table` SET `updatedAt` = $nowMs")
                    db.execSQL("ALTER TABLE `$table` ADD COLUMN `deviceId` TEXT")
                }

                // 3. notes already has updatedAt — add deviceId only
                db.execSQL("ALTER TABLE `notes` ADD COLUMN `deviceId` TEXT")

                // 4. Create sync_tombstones & sync_state tables
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `sync_tombstones` (
                        `entityType` TEXT NOT NULL,
                        `entityId` TEXT NOT NULL,
                        `deletedAt` INTEGER NOT NULL,
                        `deviceId` TEXT,
                        PRIMARY KEY(`entityType`, `entityId`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_sync_tombstones_deletedAt` ON `sync_tombstones` (`deletedAt`)"
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `sync_state` (
                        `key` TEXT NOT NULL,
                        `value` TEXT NOT NULL,
                        PRIMARY KEY(`key`)
                    )
                    """.trimIndent()
                )

                // 5. Seed sync_state defaults and install change-tracking triggers
                SyncTriggers.installAll(db)
            }
        }

        val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `sync_outbox` (
                        `seq` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `tableName` TEXT NOT NULL,
                        `entityId` TEXT NOT NULL,
                        `opType` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `uploaded` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_sync_outbox_uploaded_seq` ON `sync_outbox` (`uploaded`, `seq`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_sync_outbox_tableName_entityId` ON `sync_outbox` (`tableName`, `entityId`)"
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `sync_events` (
                        `id` TEXT NOT NULL,
                        `eventType` TEXT NOT NULL,
                        `targetId` TEXT NOT NULL,
                        `payloadJson` TEXT NOT NULL,
                        `hlc` TEXT NOT NULL,
                        `deviceId` TEXT,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_sync_events_targetId_eventType` ON `sync_events` (`targetId`, `eventType`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_sync_events_createdAt` ON `sync_events` (`createdAt`)"
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `sync_conflicts` (
                        `id` TEXT NOT NULL,
                        `type` TEXT NOT NULL,
                        `entityType` TEXT NOT NULL,
                        `entityId` TEXT NOT NULL,
                        `titleAr` TEXT NOT NULL,
                        `detailsAr` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `resolved` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_sync_conflicts_resolved_createdAt` ON `sync_conflicts` (`resolved`, `createdAt`)"
                )

                SyncTriggers.installAll(db, forceReinstall = true)
            }
        }

        val MIGRATION_18_19 = object : Migration(18, 19) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val statements = listOf(
                    "CREATE INDEX IF NOT EXISTS `index_products_sku` ON `products` (`sku`)",
                    "CREATE INDEX IF NOT EXISTS `index_products_itemType_isActive` ON `products` (`itemType`, `isActive`)",
                    "CREATE INDEX IF NOT EXISTS `index_service_recipe_items_materialId` ON `service_recipe_items` (`materialId`)",
                    "CREATE INDEX IF NOT EXISTS `index_sale_item_materials_materialId` ON `sale_item_materials` (`materialId`)",
                    "CREATE INDEX IF NOT EXISTS `index_sales_status_createdAt` ON `sales` (`status`, `createdAt`)",
                    "CREATE INDEX IF NOT EXISTS `index_sales_customerId_createdAt` ON `sales` (`customerId`, `createdAt`)",
                    "CREATE INDEX IF NOT EXISTS `index_sales_userId` ON `sales` (`userId`)",
                    "CREATE INDEX IF NOT EXISTS `index_purchases_supplierId_createdAt` ON `purchases` (`supplierId`, `createdAt`)",
                    "CREATE INDEX IF NOT EXISTS `index_purchases_invoiceNumber` ON `purchases` (`invoiceNumber`)",
                    "CREATE INDEX IF NOT EXISTS `index_purchase_items_productId` ON `purchase_items` (`productId`)",
                    "CREATE INDEX IF NOT EXISTS `index_returns_originalInvoiceId` ON `returns` (`originalInvoiceId`)",
                    "CREATE INDEX IF NOT EXISTS `index_returns_entityId` ON `returns` (`entityId`)",
                    "CREATE INDEX IF NOT EXISTS `index_returns_type_createdAt` ON `returns` (`type`, `createdAt`)",
                    "CREATE INDEX IF NOT EXISTS `index_return_items_saleItemId` ON `return_items` (`saleItemId`)",
                    "CREATE INDEX IF NOT EXISTS `index_return_items_productId` ON `return_items` (`productId`)",
                    "CREATE INDEX IF NOT EXISTS `index_financial_transactions_accountId_date` ON `financial_transactions` (`accountId`, `date`)",
                    "CREATE INDEX IF NOT EXISTS `index_financial_transactions_targetAccountId_date` ON `financial_transactions` (`targetAccountId`, `date`)",
                    "CREATE INDEX IF NOT EXISTS `index_financial_transactions_type_referenceId` ON `financial_transactions` (`type`, `referenceId`)",
                    "CREATE INDEX IF NOT EXISTS `index_expenses_category_date` ON `expenses` (`category`, `date`)",
                    "CREATE INDEX IF NOT EXISTS `index_stock_movements_productId_date` ON `stock_movements` (`productId`, `date`)",
                    "CREATE INDEX IF NOT EXISTS `index_stock_movements_date` ON `stock_movements` (`date`)",
                    "CREATE INDEX IF NOT EXISTS `index_audit_logs_timestamp` ON `audit_logs` (`timestamp`)",
                    "CREATE INDEX IF NOT EXISTS `index_audit_logs_userId` ON `audit_logs` (`userId`)",
                    "CREATE INDEX IF NOT EXISTS `index_orders_status_createdAt` ON `orders` (`status`, `createdAt`)",
                    "CREATE INDEX IF NOT EXISTS `index_orders_createdAt` ON `orders` (`createdAt`)",
                    "CREATE INDEX IF NOT EXISTS `index_orders_orderNumber` ON `orders` (`orderNumber`)",
                    "CREATE INDEX IF NOT EXISTS `index_order_items_productId` ON `order_items` (`productId`)",
                    "CREATE INDEX IF NOT EXISTS `index_customer_ledger_customerId_date` ON `customer_ledger` (`customerId`, `date`)",
                    "CREATE INDEX IF NOT EXISTS `index_supplier_ledger_supplierId_date` ON `supplier_ledger` (`supplierId`, `date`)"
                )
                statements.forEach { db.execSQL(it) }
            }
        }

        val MIGRATION_19_20 = object : Migration(19, 20) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val defaultReminderEscaped = StoreSettingsEntity.DEFAULT_WHATSAPP_PAYMENT_REMINDER_TEMPLATE.replace("'", "''")
                db.execSQL("ALTER TABLE `customers` ADD COLUMN `creditDays` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `sales` ADD COLUMN `dueDate` INTEGER")
                db.execSQL(
                    "ALTER TABLE `store_settings` ADD COLUMN `whatsappPaymentReminderTemplate` TEXT NOT NULL DEFAULT '$defaultReminderEscaped'"
                )
                db.execSQL("ALTER TABLE `orders` ADD COLUMN `updatedAt` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE `orders` SET `updatedAt` = `createdAt` WHERE `updatedAt` = 0")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_orders_customerId` ON `orders` (`customerId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_customer_ledger_customerId_refNumber` ON `customer_ledger` (`customerId`, `refNumber`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_sales_customerId_status_remainingAmount` ON `sales` (`customerId`, `status`, `remainingAmount`)")
                SyncTriggers.installAll(db, forceReinstall = true)
            }
        }

        val MIGRATION_20_21 = object : Migration(20, 21) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `store_settings` ADD COLUMN `allowSellingReservedStock` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_orders_status_saleId` ON `orders` (`status`, `saleId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_order_items_orderId_productId` ON `order_items` (`orderId`, `productId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_order_item_materials_orderId_materialId` ON `order_item_materials` (`orderId`, `materialId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_order_item_materials_materialId` ON `order_item_materials` (`materialId`)")
                SyncTriggers.installAll(db, forceReinstall = true)
            }
        }

        val MIGRATION_21_22 = object : Migration(21, 22) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `financial_transactions` ADD COLUMN `paymentMethod` TEXT NOT NULL DEFAULT ''")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_financial_transactions_type_paymentMethod_date` ON `financial_transactions` (`type`, `paymentMethod`, `date`)")

                // Batched keyset backfill (bounded RAM, no full-table load) for legacy financial_transactions
                val batchSize = 500
                var lastId = ""
                while (true) {
                    val updates = ArrayList<Pair<String, String>>(batchSize)
                    var rowsRead = 0
                    db.query(
                        """
                        SELECT t.id, t.type, t.notes, s.paymentMethod, p.paymentMethod
                        FROM financial_transactions t
                        LEFT JOIN sales s ON t.type = 'SALE_PAYMENT' AND t.referenceId = s.id
                        LEFT JOIN purchases p ON t.type = 'PURCHASE_PAYMENT' AND t.referenceId = p.id
                        WHERE t.id > ?
                        ORDER BY t.id ASC
                        LIMIT $batchSize
                        """.trimIndent(),
                        arrayOf(lastId)
                    ).use { cursor ->
                        while (cursor.moveToNext()) {
                            rowsRead++
                            val id = cursor.getString(0)
                            lastId = id
                            val type = cursor.getString(1) ?: ""
                            val notes = cursor.getString(2) ?: ""
                            val saleMethod = if (cursor.isNull(3)) "" else cursor.getString(3)
                            val purchaseMethod = if (cursor.isNull(4)) "" else cursor.getString(4)

                            val explicit = com.example.util.SplitPaymentCalculator.extractExplicitMethodFromNote(notes)
                            val resolved = when {
                                explicit.isNotEmpty() -> explicit
                                type == TransactionType.SALE_PAYMENT.name -> {
                                    // Support legacy online-order notes: "تحصيل طلب مسلم #N (Method)"
                                    val parenMethod = extractTrailingParentheticalMethod(notes)
                                    if (parenMethod.isNotEmpty()) {
                                        parenMethod
                                    } else {
                                        com.example.util.SplitPaymentCalculator.cleanSingleMethodLabel(saleMethod, "نقدي")
                                    }
                                }
                                type == TransactionType.PURCHASE_PAYMENT.name -> {
                                    com.example.util.SplitPaymentCalculator.cleanSingleMethodLabel(purchaseMethod, "نقدي")
                                }
                                type == TransactionType.CUSTOMER_PAYMENT.name -> {
                                    extractTrailingParentheticalMethod(notes)
                                }
                                else -> ""
                            }
                            if (resolved.isNotEmpty()) {
                                updates.add(id to resolved)
                            }
                        }
                    }
                    if (updates.isNotEmpty()) {
                        val stmt = db.compileStatement("UPDATE financial_transactions SET paymentMethod = ? WHERE id = ?")
                        try {
                            for ((txId, method) in updates) {
                                stmt.clearBindings()
                                stmt.bindString(1, method)
                                stmt.bindString(2, txId)
                                stmt.executeUpdateDelete()
                            }
                        } finally {
                            stmt.close()
                        }
                    }
                    if (rowsRead < batchSize) break
                }

                // Point 2: Indexed customers.phoneNormalized (local derived column, batched keyset backfill)
                db.execSQL("ALTER TABLE `customers` ADD COLUMN `phoneNormalized` TEXT NOT NULL DEFAULT ''")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_customers_phoneNormalized` ON `customers` (`phoneNormalized`)")

                var defaultCountryCode = com.example.util.PhoneNumberFormatter.DEFAULT_COUNTRY_CODE
                db.query("SELECT defaultCountryCode FROM store_settings WHERE id = 1 LIMIT 1").use { c ->
                    if (c.moveToFirst() && !c.isNull(0)) {
                        val stored = c.getString(0)?.trim().orEmpty()
                        if (stored.isNotEmpty()) defaultCountryCode = stored
                    }
                }

                var lastCustId = ""
                while (true) {
                    val custUpdates = ArrayList<Pair<String, String>>(batchSize)
                    var custRowsRead = 0
                    db.query(
                        "SELECT id, phone, whatsapp FROM customers WHERE id > ? ORDER BY id ASC LIMIT $batchSize",
                        arrayOf(lastCustId)
                    ).use { cursor ->
                        while (cursor.moveToNext()) {
                            custRowsRead++
                            val cid = cursor.getString(0)
                            lastCustId = cid
                            val rawPhone = if (cursor.isNull(1)) "" else cursor.getString(1)
                            val rawWa = if (cursor.isNull(2)) "" else cursor.getString(2)
                            val norm = com.example.util.PhoneNumberFormatter.normalizeForMatching(
                                rawPhone = rawPhone,
                                rawWhatsapp = rawWa,
                                defaultCountryCode = defaultCountryCode
                            )
                            if (norm.isNotEmpty()) {
                                custUpdates.add(cid to norm)
                            }
                        }
                    }
                    if (custUpdates.isNotEmpty()) {
                        val stmt = db.compileStatement("UPDATE customers SET phoneNormalized = ? WHERE id = ?")
                        try {
                            for ((cid, norm) in custUpdates) {
                                stmt.clearBindings()
                                stmt.bindString(1, norm)
                                stmt.bindString(2, cid)
                                stmt.executeUpdateDelete()
                            }
                        } finally {
                            stmt.close()
                        }
                    }
                    if (custRowsRead < batchSize) break
                }

                // Point 3: Index customer_ledger(refNumber) for fast SQL MAX receipt allocation
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_customer_ledger_refNumber` ON `customer_ledger` (`refNumber`)")

                SyncTriggers.installAll(db, forceReinstall = true)
            }

            private fun extractTrailingParentheticalMethod(notes: String): String {
                // Extracts method from legacy notes like "تحصيل طلب مسلم #1001 (إنستاباي)"
                // or "تحصيل إيصال RCP-1001 من العميل أحمد (فودافون كاش) - ملاحظة"
                val openIdx = notes.indexOf('(')
                if (openIdx < 0) return ""
                val closeIdx = notes.indexOf(')', openIdx + 1)
                if (closeIdx <= openIdx + 1) return ""
                val candidate = notes.substring(openIdx + 1, closeIdx).trim()
                if (candidate.isEmpty() || candidate.length > 40) return ""
                return com.example.util.SplitPaymentCalculator.cleanSingleMethodLabel(candidate, "")
            }
        }

        val MIGRATION_22_23 = object : Migration(22, 23) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 1. Add immutable creation snapshot columns to purchases (mirrors sales.paidAtSale/creditAtSale)
                db.execSQL("ALTER TABLE `purchases` ADD COLUMN `paidAtPurchase` REAL NOT NULL DEFAULT 0.0")
                db.execSQL("ALTER TABLE `purchases` ADD COLUMN `creditAtPurchase` REAL NOT NULL DEFAULT 0.0")
                db.execSQL("""
                    UPDATE `purchases`
                    SET
                        `creditAtPurchase` = ROUND(COALESCE(
                            (SELECT `debit` FROM `supplier_ledger` WHERE `type` = 'PURCHASE' AND `refId` = `purchases`.`id` LIMIT 1),
                            `remainingAmount`
                        ), 2),
                        `paidAtPurchase` = ROUND(COALESCE(
                            (SELECT `amount` FROM `financial_transactions` WHERE `type` = 'PURCHASE_PAYMENT' AND `referenceId` = `purchases`.`id` LIMIT 1),
                            MAX(0.0, `finalAmount` - COALESCE(
                                (SELECT `debit` FROM `supplier_ledger` WHERE `type` = 'PURCHASE' AND `refId` = `purchases`.`id` LIMIT 1),
                                `remainingAmount`
                            ))
                        ), 2)
                """.trimIndent())

                // 2. Indices for open-purchase FIFO allocation and fast supplier payment voucher SQL MAX lookup
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_purchases_supplierId_status_remainingAmount` ON `purchases` (`supplierId`, `status`, `remainingAmount`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_supplier_ledger_refNumber` ON `supplier_ledger` (`refNumber`)")

                SyncTriggers.installAll(db, forceReinstall = true)
            }
        }

        val MIGRATION_23_24 = object : Migration(23, 24) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 1. Add allowDecimalQty column to products (without touching currentStock)
                db.execSQL("ALTER TABLE `products` ADD COLUMN `allowDecimalQty` INTEGER NOT NULL DEFAULT 0")

                // Backfill allowDecimalQty = 1 for recognized decimal units in batches (without modifying currentStock)
                val idsToEnable = mutableListOf<String>()
                db.query("SELECT `id`, `unit` FROM `products`").use { cursor ->
                    while (cursor.moveToNext()) {
                        val id = cursor.getString(0)
                        val unit = cursor.getString(1)
                        if (com.example.util.UnitPolicy.allowsDecimal(unit)) {
                            idsToEnable.add(id)
                        }
                    }
                }
                val chunkSize = 200
                var offset = 0
                while (offset < idsToEnable.size) {
                    val end = minOf(offset + chunkSize, idsToEnable.size)
                    val chunk = idsToEnable.subList(offset, end)
                    val placeholders = chunk.joinToString(",") { "?" }
                    db.execSQL(
                        "UPDATE `products` SET `allowDecimalQty` = 1 WHERE `id` IN ($placeholders)",
                        chunk.toTypedArray<Any>()
                    )
                    offset = end
                }

                // 2. Local-only inventory count draft tables
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `inventory_count_drafts` (
                        `id` TEXT NOT NULL PRIMARY KEY,
                        `title` TEXT NOT NULL DEFAULT '',
                        `notes` TEXT NOT NULL DEFAULT '',
                        `categoryId` TEXT,
                        `searchQuery` TEXT NOT NULL DEFAULT '',
                        `filterMode` TEXT NOT NULL DEFAULT 'ALL',
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        `userId` TEXT NOT NULL DEFAULT ''
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_inventory_count_drafts_updatedAt` ON `inventory_count_drafts` (`updatedAt`)")

                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `inventory_count_draft_items` (
                        `id` TEXT NOT NULL PRIMARY KEY,
                        `draftId` TEXT NOT NULL,
                        `productId` TEXT NOT NULL,
                        `actualQty` REAL NOT NULL,
                        `systemQtyAtCount` REAL NOT NULL,
                        `countedAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_inventory_count_draft_items_draftId` ON `inventory_count_draft_items` (`draftId`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_inventory_count_draft_items_draftId_productId` ON `inventory_count_draft_items` (`draftId`, `productId`)")

                SyncTriggers.installAll(db, forceReinstall = true)
            }
        }

        val MIGRATION_24_25 = object : Migration(24, 25) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 1. Add synced store-wide mediaEnabled flag (default 0 / false)
                db.execSQL("ALTER TABLE `store_settings` ADD COLUMN `mediaEnabled` INTEGER NOT NULL DEFAULT 0")

                // 2. Synced MASTER table: media_assets (metadata only, NO blobs, NO local paths)
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `media_assets` (
                        `id` TEXT NOT NULL PRIMARY KEY,
                        `ownerType` TEXT NOT NULL,
                        `ownerId` TEXT NOT NULL,
                        `kind` TEXT NOT NULL,
                        `sortOrder` INTEGER NOT NULL,
                        `isPrimary` INTEGER NOT NULL,
                        `mime` TEXT NOT NULL,
                        `sizeBytes` INTEGER NOT NULL,
                        `width` INTEGER NOT NULL,
                        `height` INTEGER NOT NULL,
                        `pageCount` INTEGER NOT NULL,
                        `contentHash` TEXT NOT NULL,
                        `thumbHash` TEXT NOT NULL,
                        `displayName` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `createdBy` TEXT NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        `deleted` INTEGER NOT NULL,
                        `deviceId` TEXT
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_media_assets_ownerType_ownerId` ON `media_assets` (`ownerType`, `ownerId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_media_assets_contentHash` ON `media_assets` (`contentHash`)")

                // 3. Local-only table: media_local_state (excluded from sync & backup)
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `media_local_state` (
                        `hash` TEXT NOT NULL PRIMARY KEY,
                        `hasFull` INTEGER NOT NULL,
                        `hasThumb` INTEGER NOT NULL,
                        `uploadedFull` INTEGER NOT NULL,
                        `uploadedThumb` INTEGER NOT NULL,
                        `lastAccess` INTEGER NOT NULL,
                        `error` TEXT,
                        `sizeBytes` INTEGER NOT NULL,
                        `retryCount` INTEGER NOT NULL,
                        `lastAttemptAt` INTEGER NOT NULL
                    )
                """.trimIndent())

                SyncTriggers.installAll(db, forceReinstall = true)
            }
        }

        val MIGRATION_25_26 = object : Migration(25, 26) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `customers` ADD COLUMN `customerType` TEXT NOT NULL DEFAULT 'RETAIL'")
                db.execSQL("ALTER TABLE `customers` ADD COLUMN `defaultPriceTier` TEXT NOT NULL DEFAULT 'RETAIL'")
                db.execSQL("ALTER TABLE `customers` ADD COLUMN `defaultDiscountPercent` REAL NOT NULL DEFAULT 0.0")
                db.execSQL("ALTER TABLE `sale_items` ADD COLUMN `priceTier` TEXT NOT NULL DEFAULT 'RETAIL'")
                db.execSQL("ALTER TABLE `order_items` ADD COLUMN `priceTier` TEXT NOT NULL DEFAULT 'RETAIL'")

                SyncTriggers.installAll(db, forceReinstall = true)
            }
        }

        val MIGRATION_26_27 = object : Migration(26, 27) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `damaged_stock_entries` (
                        `id` TEXT NOT NULL PRIMARY KEY,
                        `productId` TEXT NOT NULL,
                        `productName` TEXT NOT NULL DEFAULT '',
                        `kind` TEXT NOT NULL DEFAULT 'DAMAGE',
                        `quantity` REAL NOT NULL DEFAULT 0.0,
                        `unitCost` REAL NOT NULL DEFAULT 0.0,
                        `reason` TEXT NOT NULL DEFAULT 'OTHER',
                        `notes` TEXT NOT NULL DEFAULT '',
                        `sourceEntryId` TEXT,
                        `createdAt` INTEGER NOT NULL DEFAULT 0,
                        `createdBy` TEXT NOT NULL DEFAULT '',
                        `deviceId` TEXT NOT NULL DEFAULT ''
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_damaged_stock_entries_productId` ON `damaged_stock_entries` (`productId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_damaged_stock_entries_createdAt` ON `damaged_stock_entries` (`createdAt`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_damaged_stock_entries_productId_createdAt` ON `damaged_stock_entries` (`productId`, `createdAt`)")

                SyncTriggers.installAll(db, forceReinstall = true)
            }
        }

        val MIGRATION_27_28 = object : Migration(27, 28) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `lan_sync_log` (
                        `lanSeq` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `eventKey` TEXT NOT NULL,
                        `originDeviceId` TEXT NOT NULL,
                        `originSeq` INTEGER NOT NULL,
                        `lineJson` TEXT NOT NULL,
                        `driveRelayed` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_lan_sync_log_eventKey` ON `lan_sync_log` (`eventKey`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_lan_sync_log_driveRelayed_lanSeq` ON `lan_sync_log` (`driveRelayed`, `lanSeq`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_lan_sync_log_originDeviceId_lanSeq` ON `lan_sync_log` (`originDeviceId`, `lanSeq`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `lan_peers` (
                        `deviceId` TEXT NOT NULL PRIMARY KEY,
                        `deviceName` TEXT NOT NULL,
                        `deviceIndex` INTEGER NOT NULL,
                        `tokenHash` TEXT NOT NULL,
                        `lastReceivedPeerSeq` INTEGER NOT NULL,
                        `lastAckedHubSeq` INTEGER NOT NULL,
                        `pairedAt` INTEGER NOT NULL,
                        `lastSeenAt` INTEGER NOT NULL,
                        `revoked` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_lan_peers_deviceIndex` ON `lan_peers` (`deviceIndex`)")

                SyncTriggers.installAll(db, forceReinstall = true)
            }
        }

        val MIGRATION_28_29 = object : Migration(28, 29) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `lan_peers` ADD COLUMN `deviceRole` TEXT NOT NULL DEFAULT 'CASHIER'")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `lan_rejected_operations` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `eventKey` TEXT NOT NULL,
                        `deviceId` TEXT NOT NULL,
                        `deviceName` TEXT NOT NULL,
                        `deviceRole` TEXT NOT NULL,
                        `userId` TEXT,
                        `tableName` TEXT NOT NULL,
                        `entityId` TEXT NOT NULL,
                        `opType` TEXT NOT NULL,
                        `requiredPermission` TEXT NOT NULL,
                        `reasonAr` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `acknowledged` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_lan_rejected_operations_eventKey` ON `lan_rejected_operations` (`eventKey`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_lan_rejected_operations_acknowledged_createdAt` ON `lan_rejected_operations` (`acknowledged`, `createdAt`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_lan_rejected_operations_deviceId_createdAt` ON `lan_rejected_operations` (`deviceId`, `createdAt`)")

                SyncTriggers.installAll(db, forceReinstall = true)
            }
        }

        private fun hasColumn(db: SupportSQLiteDatabase, tableName: String, columnName: String): Boolean {
            db.query("PRAGMA table_info(`$tableName`)").use { cursor ->
                val nameIdx = cursor.getColumnIndex("name")
                if (nameIdx < 0) return false
                while (cursor.moveToNext()) {
                    if (cursor.getString(nameIdx) == columnName) return true
                }
                return false
            }
        }

        private fun addColumnIfMissing(
            db: SupportSQLiteDatabase,
            tableName: String,
            columnName: String,
            definitionSql: String
        ) {
            if (!hasColumn(db, tableName, columnName)) {
                db.execSQL("ALTER TABLE `$tableName` ADD COLUMN `$columnName` $definitionSql")
            }
        }

        val MIGRATION_29_30 = object : Migration(29, 30) {
            override fun migrate(db: SupportSQLiteDatabase) {
                addColumnIfMissing(db, "sync_outbox", "actorUserId", "TEXT")
                addColumnIfMissing(db, "lan_rejected_operations", "groupKey", "TEXT NOT NULL DEFAULT ''")
                addColumnIfMissing(db, "lan_rejected_operations", "itemsJson", "TEXT NOT NULL DEFAULT '[]'")
                addColumnIfMissing(db, "lan_rejected_operations", "itemCount", "INTEGER NOT NULL DEFAULT 1")
                addColumnIfMissing(db, "lan_rejected_operations", "status", "TEXT NOT NULL DEFAULT 'PENDING'")
                SyncTriggers.installAll(db, forceReinstall = true)
            }
        }

        val MIGRATION_30_31 = object : Migration(30, 31) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `orders` ADD COLUMN `depositAmount` REAL NOT NULL DEFAULT 0.0")
                db.execSQL("ALTER TABLE `orders` ADD COLUMN `depositAccountId` TEXT")
                db.execSQL("ALTER TABLE `orders` ADD COLUMN `depositTxId` TEXT")
                db.execSQL("ALTER TABLE `orders` ADD COLUMN `depositResolution` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `orders` ADD COLUMN `actualShippingCost` REAL")
                db.execSQL("ALTER TABLE `orders` ADD COLUMN `shippingExpenseId` TEXT")
                db.execSQL("ALTER TABLE `orders` ADD COLUMN `deliveryAccountId` TEXT")
                db.execSQL("ALTER TABLE `expenses` ADD COLUMN `orderId` TEXT")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_expenses_orderId` ON `expenses` (`orderId`)")
                SyncTriggers.installAll(db, forceReinstall = true)
            }
        }

        val SYNC_TRIGGERS_CALLBACK = object : Callback() {
            override fun onOpen(db: SupportSQLiteDatabase) {
                super.onOpen(db)
                SyncTriggers.installAll(db)
            }
        }

        val ALL_MIGRATIONS: Array<Migration> = arrayOf(
            MIGRATION_1_2,
            MIGRATION_2_3,
            MIGRATION_3_4,
            MIGRATION_4_5,
            MIGRATION_5_6,
            MIGRATION_6_7,
            MIGRATION_7_8,
            MIGRATION_8_9,
            MIGRATION_9_10,
            MIGRATION_10_11,
            MIGRATION_11_12,
            MIGRATION_12_13,
            MIGRATION_13_14,
            MIGRATION_14_15,
            MIGRATION_15_16,
            MIGRATION_16_17,
            MIGRATION_17_18,
            MIGRATION_18_19,
            MIGRATION_19_20,
            MIGRATION_20_21,
            MIGRATION_21_22,
            MIGRATION_22_23,
            MIGRATION_23_24,
            MIGRATION_24_25,
            MIGRATION_25_26,
            MIGRATION_26_27,
            MIGRATION_27_28,
            MIGRATION_28_29,
            MIGRATION_29_30,
            MIGRATION_30_31
        )

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "matgari_store_database.db"
                )
                .addMigrations(*ALL_MIGRATIONS)
                .addCallback(SYNC_TRIGGERS_CALLBACK)
                .build()
                INSTANCE = instance
                instance
            }
        }
    }
}

