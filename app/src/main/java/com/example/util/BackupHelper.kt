package com.example.util

import android.content.Context
import android.util.Log
import androidx.room.withTransaction
import com.example.core.security.AuthManager
import com.example.data.local.AppDatabase
import com.example.data.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

class BackupPasswordRequiredException(
    message: String = "النسخة الاحتياطية مشفرة؛ يرجى إدخال كلمة مرور النسخة الاحتياطية"
) : IllegalStateException(message)

data class RestoreOutcome(
    val success: Boolean,
    val message: String,
    val safetyBackupPath: String? = null,
    val requiresBackupPassword: Boolean = false,
    val warnings: List<String> = emptyList()
)

object BackupHelper {

    val backupMutex = Mutex()

    fun gzipCompress(input: ByteArray): ByteArray {
        val bos = ByteArrayOutputStream()
        GZIPOutputStream(bos).use { it.write(input) }
        return bos.toByteArray()
    }

    fun gzipDecompress(compressed: ByteArray): ByteArray {
        GZIPInputStream(ByteArrayInputStream(compressed)).use { gis ->
            return gis.readBytes()
        }
    }

    fun isGzipBytes(data: ByteArray): Boolean {
        return data.size >= 2 && data[0] == 0x1f.toByte() && data[1] == 0x8b.toByte()
    }

    fun sha256Hex(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun isBackupPayloadEncrypted(rawBytes: ByteArray): Boolean {
        if (SecurityUtils.isEncryptedBackupBytes(rawBytes)) return true
        if (isGzipBytes(rawBytes)) {
            return try {
                val unzipped = gzipDecompress(rawBytes)
                SecurityUtils.isEncryptedBackupBytes(unzipped) ||
                        SecurityUtils.isEncryptedBackupText(String(unzipped, Charsets.UTF_8))
            } catch (_: Exception) {
                false
            }
        }
        val text = try {
            String(rawBytes, Charsets.UTF_8)
        } catch (_: Exception) {
            return false
        }
        return SecurityUtils.isEncryptedBackupText(text)
    }

    fun isBackupTextEncrypted(text: String): Boolean {
        return SecurityUtils.isEncryptedBackupText(text)
    }

    fun decodeBackupPayloadToJson(
        rawBytes: ByteArray,
        backupPassword: String? = null,
        derivedKey: ByteArray? = null
    ): String {
        var workingBytes = if (isGzipBytes(rawBytes)) {
            gzipDecompress(rawBytes)
        } else {
            rawBytes
        }

        if (SecurityUtils.isEncryptedBackupBytes(workingBytes)) {
            workingBytes = when {
                derivedKey != null -> SecurityUtils.decryptBackupBytesWithDerivedKey(workingBytes, derivedKey)
                !backupPassword.isNullOrBlank() -> SecurityUtils.decryptBackupBytes(workingBytes, backupPassword)
                else -> throw BackupPasswordRequiredException()
            }
            if (isGzipBytes(workingBytes)) {
                workingBytes = gzipDecompress(workingBytes)
            }
            return String(workingBytes, Charsets.UTF_8).trimStart('\uFEFF').trim()
        }

        val text = String(workingBytes, Charsets.UTF_8).trimStart('\uFEFF').trim()
        if (SecurityUtils.isEncryptedBackupText(text)) {
            if (backupPassword.isNullOrBlank()) {
                throw BackupPasswordRequiredException()
            }
            return SecurityUtils.decryptBackupText(text, backupPassword).trimStart('\uFEFF').trim()
        }

        return text.trimStart('\uFEFF').trim()
    }

    suspend fun createFullBackupJson(
        db: AppDatabase,
        backupPassword: String? = null
    ): String = withContext(Dispatchers.IO) {
        val plainJson = db.withTransaction {
            val root = JSONObject()
            root.put("version", 2)
            root.put("exportedAt", System.currentTimeMillis())
            root.put("appName", "متجري")

        // 1. Products / Services / Materials
        val products = db.productDao().getAllProducts().first()
        val prodArray = JSONArray()
        products.forEach { p -> prodArray.put(EntityJsonCodec.encodeProduct(p)) }
        root.put("products", prodArray)

        // 2. Categories
        val categories = db.categoryDao().getAllCategories().first()
        val catArray = JSONArray()
        categories.forEach { c -> catArray.put(EntityJsonCodec.encodeCategory(c)) }
        root.put("categories", catArray)

        // 3. Customers
        val customers = db.customerDao().getAllCustomers().first()
        val custArray = JSONArray()
        customers.forEach { c -> custArray.put(EntityJsonCodec.encodeCustomer(c)) }
        root.put("customers", custArray)

        // 4. Suppliers
        val suppliers = db.supplierDao().getAllSuppliers().first()
        val suppArray = JSONArray()
        suppliers.forEach { s -> suppArray.put(EntityJsonCodec.encodeSupplier(s)) }
        root.put("suppliers", suppArray)

        // 5. Accounts
        val accounts = db.accountDao().getAllAccounts().first()
        val accArray = JSONArray()
        accounts.forEach { a -> accArray.put(EntityJsonCodec.encodeAccount(a)) }
        root.put("accounts", accArray)

        // 6. Sales
        val sales = db.saleDao().getAllSales().first()
        val salesArray = JSONArray()
        sales.forEach { s ->
            val obj = JSONObject().apply {
                put("id", s.id)
                put("invoiceNumber", s.invoiceNumber)
                put("customerId", s.customerId ?: JSONObject.NULL)
                put("customerName", s.customerName)
                put("totalAmount", s.totalAmount)
                put("discountAmount", s.discountAmount)
                put("taxAmount", s.taxAmount)
                put("finalAmount", s.finalAmount)
                put("paidAmount", s.paidAmount)
                put("remainingAmount", s.remainingAmount)
                put("paidAtSale", s.paidAtSale)
                put("creditAtSale", s.creditAtSale)
                put("returnedAmount", s.returnedAmount)
                put("refundedCash", s.refundedCash)
                put("debtOffsetAmount", s.debtOffsetAmount)
                put("creditIssued", s.creditIssued)
                put("paymentMethod", s.paymentMethod)
                put("accountId", s.accountId ?: JSONObject.NULL)
                put("status", s.status)
                put("notes", s.notes)
                put("userId", s.userId)
                put("userName", s.userName)
                put("createdAt", s.createdAt)
                put("dueDate", s.dueDate ?: JSONObject.NULL)
            }
            salesArray.put(obj)
        }
        root.put("sales", salesArray)

        // 7. Sale Items
        val allSaleItems = db.saleDao().getAllSaleItems().first()
        val saleItemsArray = JSONArray()
        allSaleItems.forEach { si ->
            val obj = JSONObject().apply {
                put("id", si.id)
                put("saleId", si.saleId)
                put("productId", si.productId)
                put("productName", si.productName)
                put("sku", si.sku)
                put("unitPrice", si.unitPrice)
                put("buyCost", si.buyCost)
                put("quantity", si.quantity)
                put("discount", si.discount)
                put("subtotal", si.subtotal)
                put("itemType", si.itemType)
                put("notes", si.notes)
            }
            saleItemsArray.put(obj)
        }
        root.put("sale_items", saleItemsArray)

        // 8. Purchases
        val purchases = db.purchaseDao().getAllPurchases().first()
        val purchArray = JSONArray()
        purchases.forEach { p ->
            val obj = JSONObject().apply {
                put("id", p.id)
                put("invoiceNumber", p.invoiceNumber)
                put("supplierId", p.supplierId ?: JSONObject.NULL)
                put("supplierName", p.supplierName)
                put("totalAmount", p.totalAmount)
                put("discountAmount", p.discountAmount)
                put("taxAmount", p.taxAmount)
                put("shippingCost", p.shippingCost)
                put("finalAmount", p.finalAmount)
                put("paidAmount", p.paidAmount)
                put("remainingAmount", p.remainingAmount)
                put("paidAtPurchase", p.paidAtPurchase)
                put("creditAtPurchase", p.creditAtPurchase)
                put("paymentMethod", p.paymentMethod)
                put("accountId", p.accountId ?: JSONObject.NULL)
                put("status", p.status)
                put("notes", p.notes)
                put("userId", p.userId)
                put("userName", p.userName)
                put("createdAt", p.createdAt)
            }
            purchArray.put(obj)
        }
        root.put("purchases", purchArray)

        // 9. Purchase Items
        val purchaseItems = db.purchaseDao().getAllPurchaseItems().first()
        val purchItemsArray = JSONArray()
        purchaseItems.forEach { pi ->
            val obj = JSONObject().apply {
                put("id", pi.id)
                put("purchaseId", pi.purchaseId)
                put("productId", pi.productId)
                put("productName", pi.productName)
                put("unitBuyPrice", pi.unitBuyPrice)
                put("quantity", pi.quantity)
                put("subtotal", pi.subtotal)
            }
            purchItemsArray.put(obj)
        }
        root.put("purchase_items", purchItemsArray)

        // 10. Expenses
        val expenses = db.expenseDao().getAllExpenses().first()
        val expArray = JSONArray()
        expenses.forEach { e ->
            val obj = JSONObject().apply {
                put("id", e.id)
                put("category", e.category)
                put("amount", e.amount)
                put("accountId", e.accountId)
                put("accountName", e.accountName)
                put("notes", e.notes)
                put("receiptUri", e.receiptUri ?: JSONObject.NULL)
                put("userId", e.userId)
                put("date", e.date)
            }
            expArray.put(obj)
        }
        root.put("expenses", expArray)

        // 11. Incomes
        val incomes = db.incomeDao().getAllIncomes().first()
        val incArray = JSONArray()
        incomes.forEach { i ->
            val obj = JSONObject().apply {
                put("id", i.id)
                put("source", i.source)
                put("amount", i.amount)
                put("accountId", i.accountId)
                put("accountName", i.accountName)
                put("notes", i.notes)
                put("userId", i.userId)
                put("date", i.date)
            }
            incArray.put(obj)
        }
        root.put("incomes", incArray)

        // 12. Returns
        val returns = db.returnDao().getAllReturns().first()
        val retArray = JSONArray()
        returns.forEach { r ->
            val obj = JSONObject().apply {
                put("id", r.id)
                put("returnNumber", r.returnNumber)
                put("type", r.type)
                put("originalInvoiceId", r.originalInvoiceId ?: JSONObject.NULL)
                put("originalInvoiceNumber", r.originalInvoiceNumber)
                put("entityId", r.entityId ?: JSONObject.NULL)
                put("entityName", r.entityName)
                put("totalAmount", r.totalAmount)
                put("cashRefunded", r.cashRefunded)
                put("debtOffset", r.debtOffset)
                put("creditIssued", r.creditIssued)
                put("refundMethod", r.refundMethod)
                put("accountId", r.accountId ?: JSONObject.NULL)
                put("reason", r.reason)
                put("userId", r.userId)
                put("userName", r.userName)
                put("createdAt", r.createdAt)
            }
            retArray.put(obj)
        }
        root.put("returns", retArray)

        // 13. Return Items
        val returnItems = db.returnDao().getAllReturnItems().first()
        val retItemsArray = JSONArray()
        returnItems.forEach { ri ->
            val obj = JSONObject().apply {
                put("id", ri.id)
                put("returnId", ri.returnId)
                put("productId", ri.productId)
                put("productName", ri.productName)
                put("quantity", ri.quantity)
                put("unitPrice", ri.unitPrice)
                put("subtotal", ri.subtotal)
                put("saleItemId", ri.saleItemId)
                put("itemType", ri.itemType)
                put("unitCost", ri.unitCost)
                put("netUnitPrice", ri.netUnitPrice)
                put("taxPortion", ri.taxPortion)
            }
            retItemsArray.put(obj)
        }
        root.put("return_items", retItemsArray)

        // 14. Financial Transactions
        val transactions = db.accountDao().getAllTransactions().first()
        val txArray = JSONArray()
        transactions.forEach { t ->
            val obj = JSONObject().apply {
                put("id", t.id)
                put("accountId", t.accountId)
                put("targetAccountId", t.targetAccountId ?: JSONObject.NULL)
                put("type", t.type)
                put("amount", t.amount)
                put("referenceId", t.referenceId ?: JSONObject.NULL)
                put("referenceNumber", t.referenceNumber)
                put("category", t.category)
                put("paymentMethod", t.paymentMethod)
                put("notes", t.notes)
                put("userId", t.userId)
                put("date", t.date)
            }
            txArray.put(obj)
        }
        root.put("financial_transactions", txArray)

        // 15. Stock Movements
        val movements = db.stockMovementDao().getAllMovements().first()
        val movArray = JSONArray()
        movements.forEach { m ->
            val obj = JSONObject().apply {
                put("id", m.id)
                put("productId", m.productId)
                put("productName", m.productName)
                put("type", m.type)
                put("quantityChange", m.quantityChange)
                put("remainingStockAfter", m.remainingStockAfter)
                put("referenceId", m.referenceId ?: JSONObject.NULL)
                put("referenceNumber", m.referenceNumber)
                put("notes", m.notes)
                put("userId", m.userId)
                put("date", m.date)
            }
            movArray.put(obj)
        }
        root.put("stock_movements", movArray)

        // 16. Store Settings
        val settings = db.storeSettingsDao().getSettings()
        if (settings != null) {
            root.put("store_settings", EntityJsonCodec.encodeStoreSettings(settings))
        }

        // 17. Orders
        val orders = db.orderDao().getAllOrders().first()
        val ordArray = JSONArray()
        orders.forEach { o ->
            val obj = JSONObject().apply {
                put("id", o.id)
                put("orderNumber", o.orderNumber)
                put("customerId", o.customerId ?: JSONObject.NULL)
                put("customerName", o.customerName)
                put("customerPhone", o.customerPhone)
                put("address", o.address)
                put("source", o.source)
                put("status", o.status)
                put("itemsTotal", o.itemsTotal)
                put("shippingCost", o.shippingCost)
                put("discount", o.discount)
                put("finalAmount", o.finalAmount)
                put("paymentMethod", o.paymentMethod)
                put("paymentStatus", o.paymentStatus)
                put("notes", o.notes)
                put("saleId", o.saleId ?: JSONObject.NULL)
                put("createdAt", o.createdAt)
                put("deliveredAt", o.deliveredAt ?: JSONObject.NULL)
                put("updatedAt", o.updatedAt)
            }
            ordArray.put(obj)
        }
        root.put("orders", ordArray)

        // 18. Order Items
        val orderItems = db.orderDao().getAllOrderItemsSync()
        val oiArray = JSONArray()
        orderItems.forEach { oi ->
            val obj = JSONObject().apply {
                put("id", oi.id)
                put("orderId", oi.orderId)
                put("productId", oi.productId)
                put("productName", oi.productName)
                put("unitPrice", oi.unitPrice)
                put("buyCost", oi.buyCost ?: JSONObject.NULL)
                put("quantity", oi.quantity)
                put("discount", oi.discount)
                put("subtotal", oi.subtotal)
                put("itemType", oi.itemType)
                put("notes", oi.notes)
            }
            oiArray.put(obj)
        }
        root.put("order_items", oiArray)

        // 18b. Order Shipments
        val shipments = db.shipmentDao().getAllShipmentsSync()
        val shipArray = JSONArray()
        shipments.forEach { sh ->
            val obj = JSONObject().apply {
                put("id", sh.id)
                put("orderId", sh.orderId)
                put("shippingCompany", sh.shippingCompany)
                put("trackingNumber", sh.trackingNumber)
                put("trackingUrl", sh.trackingUrl)
                put("receiverPhone2", sh.receiverPhone2)
                put("governorate", sh.governorate)
                put("city", sh.city)
                put("parcelCount", sh.parcelCount)
                put("weightKg", sh.weightKg ?: JSONObject.NULL)
                put("codAmount", sh.codAmount)
                put("allowOpenPackage", sh.allowOpenPackage)
                put("isFragile", sh.isFragile)
                put("deliveryNotes", sh.deliveryNotes)
                put("showItemsOnLabel", sh.showItemsOnLabel)
                put("createdAt", sh.createdAt)
                put("updatedAt", sh.updatedAt)
                put("printedCount", sh.printedCount)
                put("lastPrintedAt", sh.lastPrintedAt ?: JSONObject.NULL)
            }
            shipArray.put(obj)
        }
        root.put("order_shipments", shipArray)

        // 18c. Order Item Materials
        val orderItemMaterials = db.orderItemMaterialDao().getAllMaterialsSync()
        val oimArray = JSONArray()
        orderItemMaterials.forEach { oim ->
            val obj = JSONObject().apply {
                put("id", oim.id)
                put("orderId", oim.orderId)
                put("orderItemId", oim.orderItemId)
                put("materialId", oim.materialId)
                put("materialName", oim.materialName)
                put("quantity", oim.quantity)
                put("unitCost", oim.unitCost)
                put("totalCost", oim.totalCost)
                put("unit", oim.unit)
            }
            oimArray.put(obj)
        }
        root.put("order_item_materials", oimArray)

        // 18d. Notes
        val notes = db.noteDao().getAllNotesSync()
        val notesArray = JSONArray()
        notes.forEach { n -> notesArray.put(EntityJsonCodec.encodeNote(n)) }
        root.put("notes", notesArray)

        // 19. Users (Credentials omitted for security)
        val users = db.userDao().getAllUsersList()
        val usersArray = JSONArray()
        users.forEach { u -> usersArray.put(EntityJsonCodec.encodeUser(u, includeCredentials = false)) }
        root.put("users", usersArray)

        // 20. Service Recipe Items
        val serviceRecipes = db.serviceRecipeItemDao().getAllRecipeItems().first()
        val recipesArray = JSONArray()
        serviceRecipes.forEach { sr -> recipesArray.put(EntityJsonCodec.encodeServiceRecipeItem(sr)) }
        root.put("service_recipe_items", recipesArray)

        // 21. Sale Item Materials
        val saleMaterials = db.saleItemMaterialDao().getAllConsumedMaterials().first()
        val materialsArray = JSONArray()
        saleMaterials.forEach { sm ->
            val obj = JSONObject().apply {
                put("id", sm.id)
                put("saleId", sm.saleId)
                put("saleItemId", sm.saleItemId)
                put("materialId", sm.materialId)
                put("materialName", sm.materialName)
                put("quantityConsumed", sm.quantityConsumed)
                put("unitCost", sm.unitCost)
                put("totalCost", sm.totalCost)
                put("unit", sm.unit)
            }
            materialsArray.put(obj)
        }
        root.put("sale_item_materials", materialsArray)

        // 22. Customer Ledger
        val customerLedger = db.customerLedgerDao().getAllEntries().first()
        val clArray = JSONArray()
        customerLedger.forEach { cl ->
            val obj = JSONObject().apply {
                put("id", cl.id)
                put("customerId", cl.customerId)
                put("date", cl.date)
                put("type", cl.type)
                put("refId", cl.refId ?: JSONObject.NULL)
                put("refNumber", cl.refNumber)
                put("debit", cl.debit)
                put("credit", cl.credit)
                put("runningBalance", cl.runningBalance)
                put("userId", cl.userId)
                put("notes", cl.notes)
            }
            clArray.put(obj)
        }
        root.put("customer_ledger", clArray)

        // 23. Supplier Ledger
        val supplierLedger = db.supplierLedgerDao().getAllEntries().first()
        val slArray = JSONArray()
        supplierLedger.forEach { sl ->
            val obj = JSONObject().apply {
                put("id", sl.id)
                put("supplierId", sl.supplierId)
                put("date", sl.date)
                put("type", sl.type)
                put("refId", sl.refId ?: JSONObject.NULL)
                put("refNumber", sl.refNumber)
                put("debit", sl.debit)
                put("credit", sl.credit)
                put("runningBalance", sl.runningBalance)
                put("userId", sl.userId)
                put("notes", sl.notes)
            }
            slArray.put(obj)
        }
        root.put("supplier_ledger", slArray)

        // 24. Audit Logs
        val auditLogs = db.auditLogDao().getAllAuditLogsList().first()
        val alArray = JSONArray()
        auditLogs.forEach { al ->
            val obj = JSONObject().apply {
                put("id", al.id)
                put("action", al.action)
                put("details", al.details)
                put("userId", al.userId)
                put("userName", al.userName)
                put("timestamp", al.timestamp)
            }
            alArray.put(obj)
        }
        root.put("audit_logs", alArray)

        // 25. Inventory Counts
        val inventoryCounts = db.inventoryCountDao().getAllCounts().first()
        val icArray = JSONArray()
        inventoryCounts.forEach { ic ->
            val obj = JSONObject().apply {
                put("id", ic.id)
                put("title", ic.title)
                put("categoryId", ic.categoryId ?: JSONObject.NULL)
                put("totalSystemQty", ic.totalSystemQty)
                put("totalActualQty", ic.totalActualQty)
                put("totalVarianceQty", ic.totalVarianceQty)
                put("status", ic.status)
                put("notes", ic.notes)
                put("userId", ic.userId)
                put("date", ic.date)
            }
            icArray.put(obj)
        }
        root.put("inventory_counts", icArray)

        // 26. Inventory Count Items
        val inventoryCountItems = db.inventoryCountDao().getAllCountItems().first()
        val iciArray = JSONArray()
        inventoryCountItems.forEach { ici ->
            val obj = JSONObject().apply {
                put("id", ici.id)
                put("countId", ici.countId)
                put("productId", ici.productId)
                put("productName", ici.productName)
                put("systemQty", ici.systemQty)
                put("actualQty", ici.actualQty)
                put("varianceQty", ici.varianceQty)
                put("unitCost", ici.unitCost)
            }
            iciArray.put(obj)
        }
        root.put("inventory_count_items", iciArray)

        root.toString(2)
        }
        if (!backupPassword.isNullOrBlank()) {
            require(SecurityUtils.isValidBackupPassword(backupPassword)) {
                "كلمة مرور النسخة الاحتياطية يجب ألا تقل عن ${SecurityUtils.MIN_BACKUP_PASSWORD_LENGTH} أحرف"
            }
            SecurityUtils.encryptBackupText(plainJson, backupPassword)
        } else {
            plainJson
        }
    }

    /**
     * Creates a backup string (plain JSON if backupPassword is null/blank, or AES-256-GCM encrypted text if provided).
     */
    suspend fun createBackupPayload(
        db: AppDatabase,
        backupPassword: String? = null
    ): String = withContext(Dispatchers.IO) {
        val json = createFullBackupJson(db)
        if (!backupPassword.isNullOrBlank()) {
            require(SecurityUtils.isValidBackupPassword(backupPassword)) {
                "كلمة مرور النسخة الاحتياطية يجب ألا تقل عن ${SecurityUtils.MIN_BACKUP_PASSWORD_LENGTH} أحرف"
            }
            SecurityUtils.encryptBackupText(json, backupPassword)
        } else {
            json
        }
    }

    /**
     * Backward-compatible simple restore entry point.
     */
    suspend fun restoreBackupJson(
        db: AppDatabase,
        jsonString: String,
        backupPassword: String? = null
    ): Boolean = withContext(Dispatchers.IO) {
        restoreBackupJsonWithDetails(db, jsonString, null, backupPassword).success
    }

    /**
     * Fully atomic, validated restore process.
     * 1. Auto-detects encrypted or gzipped payloads; decrypts with backupPassword if encrypted.
     * 2. Validates JSON syntax and file structure version.
     * 3. Automatically triggers a safety checkpoint backup if context is provided.
     * 4. Executes within a single database transaction (db.withTransaction) under backupMutex to ensure complete atomicity:
     *    all operational data is cleared and replaced; any error rolls back everything.
     * 5. Preserves current device user credentials to prevent lockout while importing new non-existent users safely.
     */
    suspend fun restoreBackupJsonWithDetails(
        db: AppDatabase,
        jsonString: String,
        context: Context? = null,
        backupPassword: String? = null
    ): RestoreOutcome = withContext(Dispatchers.IO) {
        backupMutex.withLock {
            val decodedJson = try {
                decodeBackupPayloadToJson(
                    rawBytes = jsonString.toByteArray(Charsets.UTF_8),
                    backupPassword = backupPassword
                )
            } catch (e: BackupPasswordRequiredException) {
                return@withLock RestoreOutcome(
                    success = false,
                    message = e.message ?: "النسخة الاحتياطية مشفرة؛ يرجى إدخال كلمة مرور النسخة الاحتياطية.",
                    requiresBackupPassword = true
                )
            } catch (e: IllegalArgumentException) {
                return@withLock RestoreOutcome(
                    success = false,
                    message = e.message ?: "كلمة مرور النسخة الاحتياطية غير صحيحة أو الملف تالف."
                )
            } catch (e: Exception) {
                return@withLock RestoreOutcome(
                    success = false,
                    message = "ملف النسخة الاحتياطية غير صالح أو تالف."
                )
            }

            // Step 1: Pre-validation of JSON syntax and version
            val root = try {
                JSONObject(decodedJson)
            } catch (e: Exception) {
                return@withLock RestoreOutcome(
                    success = false,
                    message = "ملف النسخة الاحتياطية غير صالح (تنسيق JSON تالف)."
                )
            }

            val version = root.optInt("version", -1)
            if (version !in 1..2) {
                return@withLock RestoreOutcome(
                    success = false,
                    message = "إصدار ملف النسخة الاحتياطية ($version) غير متوافق مع هذا الإصدار من التطبيق (الإصدار المدعوم 1 إلى 2)."
                )
            }

            // Step 2: Automatic verified safety backup before modifying database
            var safetyBackupPath: String? = null
            if (context != null) {
                try {
                    val backupFile = DatabaseBackupUtils.backupDatabaseFile(context, "safety_pre_restore", db)
                    safetyBackupPath = backupFile?.absolutePath
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }

            // Step 3: Single atomic transaction for complete replacement
            val restoreWarnings = mutableListOf<String>()
            try {
                db.withTransaction {
                    // Suppress SQLite change-tracking triggers & tombstones while restoring snapshot
                    db.syncDao().setApplyingRemote(true)
                    try {
                    // A. Clean slate: purge all operational tables completely
                    db.saleDao().deleteAllSaleItems()
                    db.saleDao().deleteAllSales()
                    db.purchaseDao().deleteAllPurchaseItems()
                    db.purchaseDao().deleteAllPurchases()
                    db.returnDao().deleteAllReturnItems()
                    db.returnDao().deleteAllReturns()
                    db.shipmentDao().deleteAllShipments()
                    db.orderItemMaterialDao().deleteAll()
                    db.noteDao().deleteAll()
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

                    // B. Restore Categories
                    if (root.has("categories")) {
                        val catArray = root.getJSONArray("categories")
                        for (i in 0 until catArray.length()) {
                            val obj = catArray.getJSONObject(i)
                            db.categoryDao().insertCategory(EntityJsonCodec.decodeCategory(obj))
                        }
                    }

                    // C. Restore Products
                    if (root.has("products")) {
                        val prodArray = root.getJSONArray("products")
                        for (i in 0 until prodArray.length()) {
                            val obj = prodArray.getJSONObject(i)
                            db.productDao().insertProduct(EntityJsonCodec.decodeProduct(obj))
                        }
                    }

                    // D. Restore Service Recipe Items
                    if (root.has("service_recipe_items")) {
                        val srArray = root.getJSONArray("service_recipe_items")
                        val recipes = mutableListOf<ServiceRecipeItemEntity>()
                        for (i in 0 until srArray.length()) {
                            recipes.add(EntityJsonCodec.decodeServiceRecipeItem(srArray.getJSONObject(i)))
                        }
                        if (recipes.isNotEmpty()) {
                            db.serviceRecipeItemDao().insertRecipeItems(recipes)
                        }
                    }

                    // E. Restore Customers (recompute local derived phoneNormalized using restored defaultCountryCode)
                    if (root.has("customers")) {
                        val rawCc = root.optJSONObject("store_settings")
                            ?.optString("defaultCountryCode", PhoneNumberFormatter.DEFAULT_COUNTRY_CODE)
                            .orEmpty()
                        val ccValidation = PhoneNumberFormatter.validateCountryCode(rawCc)
                        val restoredDefaultCountryCode = if (ccValidation.isValid) {
                            ccValidation.normalizedWithPlus
                        } else {
                            PhoneNumberFormatter.DEFAULT_COUNTRY_CODE
                        }
                        val custArray = root.getJSONArray("customers")
                        for (i in 0 until custArray.length()) {
                            val obj = custArray.getJSONObject(i)
                            val decoded = EntityJsonCodec.decodeCustomer(obj)
                            val norm = PhoneNumberFormatter.normalizeForMatching(
                                rawPhone = decoded.phone,
                                rawWhatsapp = decoded.whatsapp,
                                defaultCountryCode = restoredDefaultCountryCode
                            )
                            db.customerDao().insertCustomer(decoded.copy(phoneNormalized = norm))
                        }
                    }

                // F. Restore Customer Ledger
                if (root.has("customer_ledger")) {
                    val clArray = root.getJSONArray("customer_ledger")
                    val entries = mutableListOf<CustomerLedgerEntryEntity>()
                    for (i in 0 until clArray.length()) {
                        val obj = clArray.getJSONObject(i)
                        entries.add(
                            CustomerLedgerEntryEntity(
                                id = obj.getString("id"),
                                customerId = obj.getString("customerId"),
                                date = obj.optLong("date", System.currentTimeMillis()),
                                type = obj.getString("type"),
                                refId = if (obj.has("refId") && !obj.isNull("refId")) obj.getString("refId") else null,
                                refNumber = obj.optString("refNumber", ""),
                                debit = obj.optDouble("debit", 0.0),
                                credit = obj.optDouble("credit", 0.0),
                                runningBalance = obj.optDouble("runningBalance", 0.0),
                                userId = obj.optString("userId", ""),
                                notes = obj.optString("notes", "")
                            )
                        )
                    }
                    if (entries.isNotEmpty()) {
                        db.customerLedgerDao().insertEntries(entries)
                    }
                }

                // G. Restore Suppliers
                if (root.has("suppliers")) {
                    val suppArray = root.getJSONArray("suppliers")
                    for (i in 0 until suppArray.length()) {
                        val obj = suppArray.getJSONObject(i)
                        db.supplierDao().insertSupplier(EntityJsonCodec.decodeSupplier(obj))
                    }
                }

                // H. Restore Supplier Ledger
                if (root.has("supplier_ledger")) {
                    val slArray = root.getJSONArray("supplier_ledger")
                    val entries = mutableListOf<SupplierLedgerEntryEntity>()
                    for (i in 0 until slArray.length()) {
                        val obj = slArray.getJSONObject(i)
                        entries.add(
                            SupplierLedgerEntryEntity(
                                id = obj.getString("id"),
                                supplierId = obj.getString("supplierId"),
                                date = obj.optLong("date", System.currentTimeMillis()),
                                type = obj.getString("type"),
                                refId = if (obj.has("refId") && !obj.isNull("refId")) obj.getString("refId") else null,
                                refNumber = obj.optString("refNumber", ""),
                                debit = obj.optDouble("debit", 0.0),
                                credit = obj.optDouble("credit", 0.0),
                                runningBalance = obj.optDouble("runningBalance", 0.0),
                                userId = obj.optString("userId", ""),
                                notes = obj.optString("notes", "")
                            )
                        )
                    }
                    if (entries.isNotEmpty()) {
                        db.supplierLedgerDao().insertEntries(entries)
                    }
                }

                // I. Restore Accounts
                if (root.has("accounts")) {
                    val accArray = root.getJSONArray("accounts")
                    for (i in 0 until accArray.length()) {
                        val obj = accArray.getJSONObject(i)
                        db.accountDao().insertAccount(EntityJsonCodec.decodeAccount(obj))
                    }
                }

                // J. Restore Sales
                if (root.has("sales")) {
                    val salesArray = root.getJSONArray("sales")
                    for (i in 0 until salesArray.length()) {
                        val obj = salesArray.getJSONObject(i)
                        val sale = SaleEntity(
                            id = obj.getString("id"),
                            invoiceNumber = obj.optLong("invoiceNumber", 0),
                            customerId = if (obj.has("customerId") && !obj.isNull("customerId")) obj.getString("customerId") else null,
                            customerName = obj.optString("customerName", "عميل نقدي"),
                            totalAmount = obj.optDouble("totalAmount", 0.0),
                            discountAmount = obj.optDouble("discountAmount", 0.0),
                            taxAmount = obj.optDouble("taxAmount", 0.0),
                            finalAmount = obj.optDouble("finalAmount", 0.0),
                            paidAmount = obj.optDouble("paidAmount", 0.0),
                            remainingAmount = obj.optDouble("remainingAmount", 0.0),
                            paidAtSale = obj.optDouble("paidAtSale", obj.optDouble("paidAmount", 0.0)),
                            creditAtSale = obj.optDouble("creditAtSale", obj.optDouble("remainingAmount", 0.0)),
                            returnedAmount = obj.optDouble("returnedAmount", 0.0),
                            refundedCash = obj.optDouble("refundedCash", 0.0),
                            debtOffsetAmount = obj.optDouble("debtOffsetAmount", 0.0),
                            creditIssued = obj.optDouble("creditIssued", 0.0),
                            paymentMethod = obj.optString("paymentMethod", "نقدي"),
                            accountId = if (obj.has("accountId") && !obj.isNull("accountId")) obj.getString("accountId") else null,
                            status = obj.optString("status", SaleStatus.COMPLETED.name),
                            notes = obj.optString("notes", ""),
                            userId = obj.optString("userId", ""),
                            userName = obj.optString("userName", ""),
                            createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
                            dueDate = if (obj.has("dueDate") && !obj.isNull("dueDate")) obj.optLong("dueDate") else null
                        )
                        db.saleDao().insertSaleIgnore(sale)
                    }
                }

                // K. Restore Sale Items
                if (root.has("sale_items")) {
                    val saleItemsArray = root.getJSONArray("sale_items")
                    val itemsList = mutableListOf<SaleItemEntity>()
                    for (i in 0 until saleItemsArray.length()) {
                        val obj = saleItemsArray.getJSONObject(i)
                        itemsList.add(
                            SaleItemEntity(
                                id = obj.getString("id"),
                                saleId = obj.getString("saleId"),
                                productId = obj.getString("productId"),
                                productName = obj.getString("productName"),
                                sku = obj.optString("sku", ""),
                                unitPrice = obj.optDouble("unitPrice", 0.0),
                                buyCost = obj.optDouble("buyCost", 0.0),
                                quantity = obj.optDouble("quantity", 1.0),
                                discount = obj.optDouble("discount", 0.0),
                                subtotal = obj.optDouble("subtotal", 0.0),
                                itemType = obj.optString("itemType", ItemType.PRODUCT.name),
                                notes = obj.optString("notes", "")
                            )
                        )
                    }
                    if (itemsList.isNotEmpty()) {
                        db.saleDao().insertSaleItems(itemsList)
                    }
                }

                // L. Restore Sale Item Materials
                if (root.has("sale_item_materials")) {
                    val smArray = root.getJSONArray("sale_item_materials")
                    val materials = mutableListOf<SaleItemMaterialEntity>()
                    for (i in 0 until smArray.length()) {
                        val obj = smArray.getJSONObject(i)
                        materials.add(
                            SaleItemMaterialEntity(
                                id = obj.getString("id"),
                                saleId = obj.getString("saleId"),
                                saleItemId = obj.getString("saleItemId"),
                                materialId = obj.getString("materialId"),
                                materialName = obj.optString("materialName", ""),
                                quantityConsumed = obj.optDouble("quantityConsumed", 0.0),
                                unitCost = obj.optDouble("unitCost", 0.0),
                                totalCost = obj.optDouble("totalCost", 0.0),
                                unit = obj.optString("unit", "")
                            )
                        )
                    }
                    if (materials.isNotEmpty()) {
                        db.saleItemMaterialDao().insertMaterials(materials)
                    }
                }

                // M. Restore Purchases
                if (root.has("purchases")) {
                    val purchArray = root.getJSONArray("purchases")
                    for (i in 0 until purchArray.length()) {
                        val obj = purchArray.getJSONObject(i)
                        val purch = PurchaseEntity(
                            id = obj.getString("id"),
                            invoiceNumber = obj.optLong("invoiceNumber", 0),
                            supplierId = if (obj.has("supplierId") && !obj.isNull("supplierId")) obj.getString("supplierId") else null,
                            supplierName = obj.optString("supplierName", "مورد عام"),
                            totalAmount = obj.optDouble("totalAmount", 0.0),
                            discountAmount = obj.optDouble("discountAmount", 0.0),
                            taxAmount = obj.optDouble("taxAmount", 0.0),
                            shippingCost = obj.optDouble("shippingCost", 0.0),
                            finalAmount = obj.optDouble("finalAmount", 0.0),
                            paidAmount = obj.optDouble("paidAmount", 0.0),
                            remainingAmount = obj.optDouble("remainingAmount", 0.0),
                            paidAtPurchase = obj.optDouble("paidAtPurchase", obj.optDouble("paidAmount", 0.0)),
                            creditAtPurchase = obj.optDouble("creditAtPurchase", obj.optDouble("remainingAmount", 0.0)),
                            paymentMethod = obj.optString("paymentMethod", "نقدي"),
                            accountId = if (obj.has("accountId") && !obj.isNull("accountId")) obj.getString("accountId") else null,
                            status = obj.optString("status", "COMPLETED"),
                            notes = obj.optString("notes", ""),
                            userId = obj.optString("userId", ""),
                            userName = obj.optString("userName", ""),
                            createdAt = obj.optLong("createdAt", System.currentTimeMillis())
                        )
                        db.purchaseDao().insertPurchase(purch)
                    }
                }

                // N. Restore Purchase Items
                if (root.has("purchase_items")) {
                    val piArray = root.getJSONArray("purchase_items")
                    val items = mutableListOf<PurchaseItemEntity>()
                    for (i in 0 until piArray.length()) {
                        val obj = piArray.getJSONObject(i)
                        items.add(
                            PurchaseItemEntity(
                                id = obj.getString("id"),
                                purchaseId = obj.getString("purchaseId"),
                                productId = obj.getString("productId"),
                                productName = obj.getString("productName"),
                                unitBuyPrice = obj.optDouble("unitBuyPrice", 0.0),
                                quantity = obj.optDouble("quantity", 1.0),
                                subtotal = obj.optDouble("subtotal", 0.0)
                            )
                        )
                    }
                    if (items.isNotEmpty()) {
                        db.purchaseDao().insertPurchaseItems(items)
                    }
                }

                // O. Restore Returns
                if (root.has("returns")) {
                    val retArray = root.getJSONArray("returns")
                    for (i in 0 until retArray.length()) {
                        val obj = retArray.getJSONObject(i)
                        val ret = ReturnEntity(
                            id = obj.getString("id"),
                            returnNumber = obj.optLong("returnNumber", 0),
                            type = obj.optString("type", ReturnType.SALE_RETURN.name),
                            originalInvoiceId = if (obj.has("originalInvoiceId") && !obj.isNull("originalInvoiceId")) obj.getString("originalInvoiceId") else null,
                            originalInvoiceNumber = obj.optLong("originalInvoiceNumber", 0),
                            entityId = if (obj.has("entityId") && !obj.isNull("entityId")) obj.getString("entityId") else null,
                            entityName = obj.optString("entityName", ""),
                            totalAmount = obj.optDouble("totalAmount", 0.0),
                            cashRefunded = obj.optDouble("cashRefunded", 0.0),
                            debtOffset = obj.optDouble("debtOffset", 0.0),
                            creditIssued = obj.optDouble("creditIssued", 0.0),
                            refundMethod = obj.optString("refundMethod", "نقدي"),
                            accountId = if (obj.has("accountId") && !obj.isNull("accountId")) obj.getString("accountId") else null,
                            reason = obj.optString("reason", ""),
                            userId = obj.optString("userId", ""),
                            userName = obj.optString("userName", ""),
                            createdAt = obj.optLong("createdAt", System.currentTimeMillis())
                        )
                        db.returnDao().insertReturnIgnore(ret)
                    }
                }

                // P. Restore Return Items
                if (root.has("return_items")) {
                    val riArray = root.getJSONArray("return_items")
                    val items = mutableListOf<ReturnItemEntity>()
                    for (i in 0 until riArray.length()) {
                        val obj = riArray.getJSONObject(i)
                        items.add(
                            ReturnItemEntity(
                                id = obj.getString("id"),
                                returnId = obj.getString("returnId"),
                                productId = obj.getString("productId"),
                                productName = obj.getString("productName"),
                                quantity = obj.optDouble("quantity", 1.0),
                                unitPrice = obj.optDouble("unitPrice", 0.0),
                                subtotal = obj.optDouble("subtotal", 0.0),
                                saleItemId = obj.optString("saleItemId", ""),
                                itemType = obj.optString("itemType", ItemType.PRODUCT.name),
                                unitCost = obj.optDouble("unitCost", 0.0),
                                netUnitPrice = obj.optDouble("netUnitPrice", 0.0),
                                taxPortion = obj.optDouble("taxPortion", 0.0)
                            )
                        )
                    }
                    if (items.isNotEmpty()) {
                        db.returnDao().insertReturnItems(items)
                    }
                }

                // Q. Restore Expenses
                if (root.has("expenses")) {
                    val expArray = root.getJSONArray("expenses")
                    for (i in 0 until expArray.length()) {
                        val obj = expArray.getJSONObject(i)
                        val exp = ExpenseEntity(
                            id = obj.getString("id"),
                            category = obj.getString("category"),
                            amount = obj.optDouble("amount", 0.0),
                            accountId = obj.optString("accountId", ""),
                            accountName = obj.optString("accountName", ""),
                            notes = obj.optString("notes", ""),
                            receiptUri = if (obj.has("receiptUri") && !obj.isNull("receiptUri")) obj.getString("receiptUri") else null,
                            userId = obj.optString("userId", ""),
                            date = obj.optLong("date", System.currentTimeMillis())
                        )
                        db.expenseDao().insertExpense(exp)
                    }
                }

                // R. Restore Incomes
                if (root.has("incomes")) {
                    val incArray = root.getJSONArray("incomes")
                    for (i in 0 until incArray.length()) {
                        val obj = incArray.getJSONObject(i)
                        val inc = IncomeEntity(
                            id = obj.getString("id"),
                            source = obj.getString("source"),
                            amount = obj.optDouble("amount", 0.0),
                            accountId = obj.optString("accountId", ""),
                            accountName = obj.optString("accountName", ""),
                            notes = obj.optString("notes", ""),
                            userId = obj.optString("userId", ""),
                            date = obj.optLong("date", System.currentTimeMillis())
                        )
                        db.incomeDao().insertIncome(inc)
                    }
                }

                // S. Restore Financial Transactions
                if (root.has("financial_transactions")) {
                    val txArray = root.getJSONArray("financial_transactions")
                    for (i in 0 until txArray.length()) {
                        val obj = txArray.getJSONObject(i)
                        val txType = obj.getString("type")
                        val txNotes = obj.optString("notes", "")
                        val refId = if (obj.has("referenceId") && !obj.isNull("referenceId")) obj.getString("referenceId") else null
                        val rawMethod = obj.optString("paymentMethod", "").trim()
                        val resolvedMethod = rawMethod.ifEmpty {
                            val explicit = SplitPaymentCalculator.extractExplicitMethodFromNote(txNotes)
                            when {
                                explicit.isNotEmpty() -> explicit
                                txType == TransactionType.SALE_PAYMENT.name -> {
                                    val saleMethod = refId?.let { db.saleDao().getSaleById(it)?.paymentMethod }.orEmpty()
                                    SplitPaymentCalculator.cleanSingleMethodLabel(saleMethod, "نقدي")
                                }
                                txType == TransactionType.PURCHASE_PAYMENT.name -> {
                                    val poMethod = refId?.let { db.purchaseDao().getPurchaseById(it)?.paymentMethod }.orEmpty()
                                    SplitPaymentCalculator.cleanSingleMethodLabel(poMethod, "نقدي")
                                }
                                else -> ""
                            }
                        }
                        val tx = FinancialTransactionEntity(
                            id = obj.getString("id"),
                            accountId = obj.getString("accountId"),
                            targetAccountId = if (obj.has("targetAccountId") && !obj.isNull("targetAccountId")) obj.getString("targetAccountId") else null,
                            type = txType,
                            amount = obj.optDouble("amount", 0.0),
                            referenceId = refId,
                            referenceNumber = obj.optString("referenceNumber", ""),
                            category = obj.optString("category", ""),
                            paymentMethod = resolvedMethod,
                            notes = txNotes,
                            userId = obj.optString("userId", ""),
                            date = obj.optLong("date", System.currentTimeMillis())
                        )
                        db.accountDao().insertTransaction(tx)
                    }
                }

                // T. Restore Stock Movements
                if (root.has("stock_movements")) {
                    val movArray = root.getJSONArray("stock_movements")
                    for (i in 0 until movArray.length()) {
                        val obj = movArray.getJSONObject(i)
                        val mov = StockMovementEntity(
                            id = obj.getString("id"),
                            productId = obj.getString("productId"),
                            productName = obj.getString("productName"),
                            type = obj.getString("type"),
                            quantityChange = obj.optDouble("quantityChange", 0.0),
                            remainingStockAfter = obj.optDouble("remainingStockAfter", 0.0),
                            referenceId = if (obj.has("referenceId") && !obj.isNull("referenceId")) obj.getString("referenceId") else null,
                            referenceNumber = obj.optString("referenceNumber", ""),
                            notes = obj.optString("notes", ""),
                            userId = obj.optString("userId", ""),
                            date = obj.optLong("date", System.currentTimeMillis())
                        )
                        db.stockMovementDao().insertMovement(mov)
                    }
                }

                // U. Restore Store Settings (clamp out-of-range values safely instead of failing restore)
                if (root.has("store_settings")) {
                    val setObj = root.getJSONObject("store_settings")
                    val current = db.storeSettingsDao().getSettings() ?: StoreSettingsEntity()
                    val decoded = EntityJsonCodec.decodeStoreSettings(setObj, existing = current)
                    val sanitizedRes = StoreSettingsValidator.sanitizeForRestoreOrSync(decoded)
                    if (sanitizedRes.adjustments.isNotEmpty()) {
                        val warnMsg = "تم تصحيح قيم إعدادات متجاوزة للنطاق أثناء الاستعادة: ${sanitizedRes.adjustments.joinToString(" | ")}"
                        restoreWarnings += warnMsg
                        Log.w("BackupHelper", warnMsg)
                    }
                    db.storeSettingsDao().updateSettings(sanitizedRes.sanitized)
                }

                // V. Restore Orders & Items
                if (root.has("orders")) {
                    val ordArray = root.getJSONArray("orders")
                    for (i in 0 until ordArray.length()) {
                        val obj = ordArray.getJSONObject(i)
                        val ord = OrderEntity(
                            id = obj.getString("id"),
                            orderNumber = obj.optLong("orderNumber", 2000L),
                            customerId = if (obj.has("customerId") && !obj.isNull("customerId")) obj.getString("customerId") else null,
                            customerName = obj.optString("customerName", ""),
                            customerPhone = obj.optString("customerPhone", ""),
                            address = obj.optString("address", ""),
                            source = obj.optString("source", "WhatsApp"),
                            status = obj.optString("status", OrderStatus.NEW.name),
                            itemsTotal = obj.optDouble("itemsTotal", 0.0),
                            shippingCost = obj.optDouble("shippingCost", 0.0),
                            discount = obj.optDouble("discount", 0.0),
                            finalAmount = obj.optDouble("finalAmount", 0.0),
                            paymentMethod = obj.optString("paymentMethod", "عند الاستلام"),
                            paymentStatus = obj.optString("paymentStatus", "UNPAID"),
                            notes = obj.optString("notes", ""),
                            saleId = if (obj.has("saleId") && !obj.isNull("saleId")) obj.getString("saleId") else null,
                            createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
                            deliveredAt = if (obj.has("deliveredAt") && !obj.isNull("deliveredAt")) obj.getLong("deliveredAt") else null,
                            updatedAt = obj.optLong("updatedAt", obj.optLong("createdAt", System.currentTimeMillis()))
                        )
                        db.orderDao().insertOrder(ord)
                    }
                }

                if (root.has("order_items")) {
                    val oiArray = root.getJSONArray("order_items")
                    val itemsList = mutableListOf<OrderItemEntity>()
                    for (i in 0 until oiArray.length()) {
                        val obj = oiArray.getJSONObject(i)
                        itemsList.add(
                            OrderItemEntity(
                                id = obj.getString("id"),
                                orderId = obj.optString("orderId", ""),
                                productId = obj.optString("productId", ""),
                                productName = obj.optString("productName", ""),
                                unitPrice = obj.optDouble("unitPrice", 0.0),
                                buyCost = if (obj.has("buyCost") && !obj.isNull("buyCost")) obj.getDouble("buyCost") else null,
                                quantity = obj.optDouble("quantity", 1.0),
                                discount = obj.optDouble("discount", 0.0),
                                subtotal = obj.optDouble("subtotal", 0.0),
                                itemType = obj.optString("itemType", ItemType.PRODUCT.name),
                                notes = obj.optString("notes", "")
                            )
                        )
                    }
                    if (itemsList.isNotEmpty()) {
                        db.orderDao().insertOrderItems(itemsList)
                    }
                }

                if (root.has("order_shipments")) {
                    val shArray = root.getJSONArray("order_shipments")
                    val shipmentsList = mutableListOf<ShipmentEntity>()
                    for (i in 0 until shArray.length()) {
                        val obj = shArray.getJSONObject(i)
                        shipmentsList.add(
                            ShipmentEntity(
                                id = obj.optString("id", java.util.UUID.randomUUID().toString()),
                                orderId = obj.optString("orderId", ""),
                                shippingCompany = obj.optString("shippingCompany", ""),
                                trackingNumber = obj.optString("trackingNumber", ""),
                                trackingUrl = obj.optString("trackingUrl", ""),
                                receiverPhone2 = obj.optString("receiverPhone2", ""),
                                governorate = obj.optString("governorate", ""),
                                city = obj.optString("city", ""),
                                parcelCount = obj.optInt("parcelCount", 1).coerceAtLeast(1),
                                weightKg = if (obj.has("weightKg") && !obj.isNull("weightKg")) obj.getDouble("weightKg") else null,
                                codAmount = obj.optDouble("codAmount", 0.0),
                                allowOpenPackage = obj.optBoolean("allowOpenPackage", false),
                                isFragile = obj.optBoolean("isFragile", false),
                                deliveryNotes = obj.optString("deliveryNotes", ""),
                                showItemsOnLabel = obj.optBoolean("showItemsOnLabel", true),
                                createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
                                updatedAt = obj.optLong("updatedAt", System.currentTimeMillis()),
                                printedCount = obj.optInt("printedCount", 0),
                                lastPrintedAt = if (obj.has("lastPrintedAt") && !obj.isNull("lastPrintedAt")) obj.getLong("lastPrintedAt") else null
                            )
                        )
                    }
                    if (shipmentsList.isNotEmpty()) {
                        for (ship in shipmentsList) {
                            db.shipmentDao().insertShipmentIgnore(ship)
                        }
                    }
                }

                val oimArray = root.optJSONArray("order_item_materials")
                if (oimArray != null) {
                    val oimList = mutableListOf<OrderItemMaterialEntity>()
                    for (i in 0 until oimArray.length()) {
                        val obj = oimArray.getJSONObject(i)
                        val qty = obj.optDouble("quantity", 0.0)
                        val uCost = obj.optDouble("unitCost", 0.0)
                        oimList.add(
                            OrderItemMaterialEntity(
                                id = obj.optString("id", java.util.UUID.randomUUID().toString()),
                                orderId = obj.optString("orderId", ""),
                                orderItemId = obj.optString("orderItemId", ""),
                                materialId = obj.optString("materialId", ""),
                                materialName = obj.optString("materialName", ""),
                                quantity = qty,
                                unitCost = uCost,
                                totalCost = obj.optDouble("totalCost", qty * uCost),
                                unit = obj.optString("unit", "")
                            )
                        )
                    }
                    if (oimList.isNotEmpty()) {
                        db.orderItemMaterialDao().insertMaterials(oimList)
                    }
                }

                val notesArray = root.optJSONArray("notes")
                if (notesArray != null) {
                    val notesList = mutableListOf<NoteEntity>()
                    for (i in 0 until notesArray.length()) {
                        val obj = notesArray.optJSONObject(i) ?: continue
                        notesList.add(EntityJsonCodec.decodeNote(obj))
                    }
                    if (notesList.isNotEmpty()) {
                        db.noteDao().insertNotes(notesList)
                    }
                }

                // W. Restore Audit Logs
                if (root.has("audit_logs")) {
                    val alArray = root.getJSONArray("audit_logs")
                    val logs = mutableListOf<AuditLogEntity>()
                    for (i in 0 until alArray.length()) {
                        val obj = alArray.getJSONObject(i)
                        logs.add(
                            AuditLogEntity(
                                id = obj.getString("id"),
                                action = obj.getString("action"),
                                details = obj.optString("details", ""),
                                userId = obj.optString("userId", ""),
                                userName = obj.optString("userName", ""),
                                timestamp = obj.optLong("timestamp", System.currentTimeMillis())
                            )
                        )
                    }
                    if (logs.isNotEmpty()) {
                        db.auditLogDao().insertLogs(logs)
                    }
                }

                // W2. Restore Inventory Counts & Items
                if (root.has("inventory_counts")) {
                    val icArray = root.getJSONArray("inventory_counts")
                    for (i in 0 until icArray.length()) {
                        val obj = icArray.getJSONObject(i)
                        val count = InventoryCountEntity(
                            id = obj.getString("id"),
                            title = obj.optString("title", ""),
                            categoryId = if (obj.has("categoryId") && !obj.isNull("categoryId")) obj.getString("categoryId") else null,
                            totalSystemQty = obj.optDouble("totalSystemQty", 0.0),
                            totalActualQty = obj.optDouble("totalActualQty", 0.0),
                            totalVarianceQty = obj.optDouble("totalVarianceQty", 0.0),
                            status = obj.optString("status", "APPROVED"),
                            notes = obj.optString("notes", ""),
                            userId = obj.optString("userId", ""),
                            date = obj.optLong("date", System.currentTimeMillis())
                        )
                        db.inventoryCountDao().insertCount(count)
                    }
                }

                if (root.has("inventory_count_items")) {
                    val iciArray = root.getJSONArray("inventory_count_items")
                    val countItems = mutableListOf<InventoryCountItemEntity>()
                    for (i in 0 until iciArray.length()) {
                        val obj = iciArray.getJSONObject(i)
                        countItems.add(
                            InventoryCountItemEntity(
                                id = obj.getString("id"),
                                countId = obj.getString("countId"),
                                productId = obj.getString("productId"),
                                productName = obj.getString("productName"),
                                systemQty = obj.optDouble("systemQty", 0.0),
                                actualQty = obj.optDouble("actualQty", 0.0),
                                varianceQty = obj.optDouble("varianceQty", 0.0),
                                unitCost = obj.optDouble("unitCost", 0.0)
                            )
                        )
                    }
                    if (countItems.isNotEmpty()) {
                        db.inventoryCountDao().insertCountItems(countItems)
                    }
                }

                // X. Restore Users (Safety decision: preserve local credentials; deduplicate usernames; add new users if missing)
                if (root.has("users")) {
                    val usersArray = root.getJSONArray("users")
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
                        while ("${baseNorm}_$idx" in usedNormalizedUsernames) {
                            idx++
                        }
                        val resolved = "${baseNorm}_$idx"
                        usedNormalizedUsernames.add(resolved)
                        restoreWarnings += "تم تعديل اسم المستخدم المكرر أثناء الاستعادة من '$rawUsername' إلى '$resolved'"
                        return resolved
                    }

                    for (i in 0 until usersArray.length()) {
                        val obj = usersArray.getJSONObject(i)
                        val userId = obj.getString("id")
                        val existing = existingUsers[userId]
                        if (existing == null) {
                            // Non-existent user in current device: import with mandatory PIN change requirement
                            val salt = SecurityUtils.generateSalt()
                            val hash = SecurityUtils.hashPin("1234", salt)
                            val decoded = EntityJsonCodec.decodeUserForSync(
                                obj = obj,
                                excludedFields = credExcluded
                            )
                            val finalUsername = deduplicateUsername(decoded.username, null)
                            val newUser = decoded.copy(
                                username = finalUsername,
                                pinSalt = salt,
                                pinHash = hash,
                                mustChangePin = true
                            )
                            db.userDao().insertUser(newUser)
                        } else {
                            // Update non-credential metadata while preserving local PIN hash/salt
                            val decoded = EntityJsonCodec.decodeUserForSync(
                                obj = obj,
                                existing = existing,
                                excludedFields = credExcluded,
                                overrideDeviceId = if (obj.has("deviceId")) null else existing.deviceId
                            )
                            val finalUsername = deduplicateUsername(decoded.username, existing.username)
                            val updatedUser = decoded.copy(username = finalUsername)
                            db.userDao().updateUser(updatedUser)
                        }
                    }
                }

                // Ensure an active admin user and default cash drawer always exist
                if (db.userDao().getUserCount() == 0) {
                    val salt = SecurityUtils.generateSalt()
                    val hash = SecurityUtils.hashPin("1234", salt)
                    val adminUser = UserEntity(
                        id = "admin_user",
                        username = "admin",
                        pinHash = hash,
                        pinSalt = salt,
                        mustChangePin = true,
                        fullName = "مدير المتجر",
                        role = UserRole.ADMIN.name,
                        permissions = Permissions.getAllPermissions().joinToString(",")
                    )
                    db.userDao().insertUser(adminUser)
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
                        val fallbackAdmin = UserEntity(
                            id = "admin_user",
                            username = adminUsername,
                            pinHash = hash,
                            pinSalt = salt,
                            mustChangePin = true,
                            fullName = "مدير المتجر",
                            role = UserRole.ADMIN.name,
                            permissions = Permissions.getAllPermissions().joinToString(",")
                        )
                        db.userDao().insertUser(fallbackAdmin)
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
                    } finally {
                        db.syncDao().setApplyingRemote(false)
                    }
            }

            RestoreOutcome(
                success = true,
                message = "تمت استعادة النسخة الاحتياطية بنجاح واستبدال البيانات السابقة بنظافة.",
                safetyBackupPath = safetyBackupPath,
                warnings = restoreWarnings
            )
        } catch (e: Exception) {
            e.printStackTrace()
            RestoreOutcome(
                success = false,
                message = "فشلت عملية الاستعادة: ${e.message ?: "خطأ أثناء إدراج البيانات"}. تم التراجع عن جميع التغييرات تلقائيًا.",
                safetyBackupPath = safetyBackupPath
            )
        }
        }
    }

    suspend fun restoreBackupBytesWithDetails(
        db: AppDatabase,
        rawBytes: ByteArray,
        context: Context? = null,
        backupPassword: String? = null
    ): RestoreOutcome = withContext(Dispatchers.IO) {
        val decodedJson = try {
            decodeBackupPayloadToJson(rawBytes = rawBytes, backupPassword = backupPassword)
        } catch (e: BackupPasswordRequiredException) {
            return@withContext RestoreOutcome(
                success = false,
                message = e.message ?: "النسخة الاحتياطية مشفرة؛ يرجى إدخال كلمة مرور النسخة الاحتياطية.",
                requiresBackupPassword = true
            )
        } catch (e: IllegalArgumentException) {
            return@withContext RestoreOutcome(
                success = false,
                message = e.message ?: "كلمة مرور النسخة الاحتياطية غير صحيحة أو الملف تالف."
            )
        } catch (e: Exception) {
            return@withContext RestoreOutcome(
                success = false,
                message = "ملف النسخة الاحتياطية غير صالح أو تالف."
            )
        }
        restoreBackupJsonWithDetails(
            db = db,
            jsonString = decodedJson,
            context = context,
            backupPassword = null
        )
    }

    // CSV Exports
    suspend fun exportProductsCsv(context: Context, db: AppDatabase): File = withContext(Dispatchers.IO) {
        val products = db.productDao().getAllProducts().first()
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, "products_export.csv")
        val sb = StringBuilder()
        sb.append("\uFEFF") // UTF-8 Byte Order Mark for Microsoft Excel compatibility
        sb.append("م,اسم المنتج,كود SKU,الباركود,النوع,سعر الشراء,سعر البيع,الكمية الحالية,الوحدة\n")
        products.forEachIndexed { index, p ->
            val safeName = p.name.replace("\"", "\"\"")
            val safeSku = p.sku.replace("\"", "\"\"")
            val safeBarcode = p.barcode.replace("\"", "\"\"")
            val safeUnit = p.unit.replace("\"", "\"\"")
            sb.append("${index + 1},\"$safeName\",\"$safeSku\",\"$safeBarcode\",\"${p.itemType}\",${p.buyPrice},${p.sellPrice},${p.currentStock},\"$safeUnit\"\n")
        }
        FileOutputStream(file).use { it.write(sb.toString().toByteArray(Charsets.UTF_8)) }
        file
    }

    suspend fun exportSalesCsv(context: Context, db: AppDatabase): File = withContext(Dispatchers.IO) {
        val sales = db.saleDao().getAllSales().first()
        val allItems = db.saleDao().getAllSaleItems().first()
        val itemsBySale = allItems.groupBy { it.saleId }
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, "sales_export.csv")
        val sb = StringBuilder()
        val df = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        sb.append("\uFEFF") // UTF-8 Byte Order Mark for Microsoft Excel compatibility
        sb.append("رقم الفاتورة,التاريخ,العميل,الأصناف المبيعة,الإجمالي,الخصم,الصافي,المدفوع,المتبقي,طريقة الدفع\n")
        sales.forEach { s ->
            val dateStr = df.format(Date(s.createdAt))
            val itemsSummary = itemsBySale[s.id]?.joinToString(" ; ") { "${it.productName} × ${it.quantity.toInt()}" } ?: "-"
            val safeCust = s.customerName.replace("\"", "\"\"")
            val safeItems = itemsSummary.replace("\"", "\"\"")
            val formattedNumber = InvoiceNumbering.format(s.invoiceNumber)
            sb.append("$formattedNumber,\"$dateStr\",\"$safeCust\",\"$safeItems\",${s.totalAmount},${s.discountAmount},${s.finalAmount},${s.paidAmount},${s.remainingAmount},\"${s.paymentMethod}\"\n")
        }
        FileOutputStream(file).use { it.write(sb.toString().toByteArray(Charsets.UTF_8)) }
        file
    }
}
