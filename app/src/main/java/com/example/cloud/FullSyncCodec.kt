package com.example.cloud

import com.example.data.model.*
import com.example.util.EntityJsonCodec
import org.json.JSONObject

/**
 * محوّل JSON الكامل لجميع الجداول المشمولة بمزامنة Google Drive (9 أساسية + 20 تشغيلية + أحداث الحالة).
 * يضمن:
 * - عدم تصدير أي أرصدة مشتقة (`currentStock`, `balance`, `runningBalance`, `remainingStockAfter`)
 * - عدم تصدير الحقول المتغيرة على الفواتير (`status`, `returnedAmount`, `refundedCash`, `debtOffsetAmount`, `creditIssued`, `paidAmount`, `remainingAmount`)
 * - يُسمح بمزامنة `pinHash`, `pinSalt`, `mustChangePin` حصراً على جدول `users` داخل المظروف المشفّر AES-256-GCM، ويُمنع تماماً تصدير `pinCode` النصي أو عدّادات القفل أو البصمة أو النقش أو الاسترداد أو التوكنات أو أي بيانات حساسة على أي جدول آخر.
 * - تنقيح `audit_logs` من أي نص قد يحتوي على رموز سرية.
 */
object FullSyncCodec {

    private val ALWAYS_FORBIDDEN_KEYS = setOf(
        "pinCode",
        "failedAttempts", "lockedUntil", "lastLoginAt",
        "recoveryQuestion", "recoveryAnswer", "recoveryHash", "recoverySalt",
        "biometricEnabled", "biometricKey",
        "accessToken", "refreshToken", "patternHash", "syncPassword"
    )

    private val USERS_ONLY_CREDENTIAL_KEYS = setOf(
        "pinHash", "pinSalt", "mustChangePin"
    )

    private fun JSONObject.optNullableString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key).takeIf { it.isNotEmpty() }
    }

    private fun JSONObject.optNullableLong(key: String): Long? {
        if (!has(key) || isNull(key)) return null
        return optLong(key)
    }

    private fun JSONObject.optNullableDouble(key: String): Double? {
        if (!has(key) || isNull(key)) return null
        val v = optDouble(key)
        return if (v.isNaN() || v.isInfinite()) null else v
    }

    private fun JSONObject.optDoubleSafe(key: String, default: Double = 0.0): Double {
        if (!has(key) || isNull(key)) return default
        val v = optDouble(key, default)
        return if (v.isNaN() || v.isInfinite()) default else v
    }

    /**
     * التحقق الأمني من خلو أي حمولة JSON قبل الرفع من أي حقل سري محظور.
     * - الحقول `pinHash`, `pinSalt`, `mustChangePin` مسموح بها حصراً على جدول `users` داخل المظروف المشفّر AES-256-GCM.
     * - `pinCode` النصي، عدّادات القفل، البصمة، النقش، أسئلة الاسترداد، التوكنات، وكلمة مرور المزامنة محظورة في كل الجداول بلا استثناء.
     */
    fun assertNoSensitiveKeys(obj: JSONObject, tableName: String) {
        val isUsersTable = tableName == SyncTableRegistry.TABLE_USERS
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val forbiddenInAll = k in ALWAYS_FORBIDDEN_KEYS ||
                k.startsWith("recovery", ignoreCase = true) ||
                k.startsWith("biometric", ignoreCase = true)
            val forbiddenInThisTable = !isUsersTable && k in USERS_ONLY_CREDENTIAL_KEYS
            if (forbiddenInAll || forbiddenInThisTable) {
                throw SecurityException("Forbidden sensitive key '$k' detected in sync payload for table '$tableName'")
            }
        }
    }

    // -------------------------------------------------------------------------
    // Sales (immutable creation fields ONLY; mutable fields derived locally!)
    // -------------------------------------------------------------------------
    fun encodeSale(s: SaleEntity): JSONObject = JSONObject().apply {
        put("id", s.id)
        put("invoiceNumber", s.invoiceNumber)
        put("customerId", s.customerId ?: JSONObject.NULL)
        put("customerName", s.customerName)
        put("totalAmount", s.totalAmount)
        put("discountAmount", s.discountAmount)
        put("taxAmount", s.taxAmount)
        put("finalAmount", s.finalAmount)
        put("paidAtSale", s.paidAtSale)
        put("creditAtSale", s.creditAtSale)
        put("paymentMethod", s.paymentMethod)
        put("accountId", s.accountId ?: JSONObject.NULL)
        put("notes", s.notes)
        put("userId", s.userId)
        put("userName", s.userName)
        put("createdAt", s.createdAt)
        put("dueDate", s.dueDate ?: JSONObject.NULL)
    }

    fun decodeSale(obj: JSONObject): SaleEntity {
        val finalAmt = obj.optDoubleSafe("finalAmount")
        val paidAtSale = obj.optDoubleSafe("paidAtSale")
        val creditAtSale = obj.optDoubleSafe("creditAtSale")
        return SaleEntity(
            id = obj.getString("id"),
            invoiceNumber = obj.optLong("invoiceNumber", 0L),
            customerId = obj.optNullableString("customerId"),
            customerName = obj.optString("customerName", "عميل نقدي"),
            totalAmount = obj.optDoubleSafe("totalAmount"),
            discountAmount = obj.optDoubleSafe("discountAmount"),
            taxAmount = obj.optDoubleSafe("taxAmount"),
            finalAmount = finalAmt,
            // Initialize derived mutable fields from immutable creation snapshot; LedgerRecomputer will recompute exact values!
            paidAmount = paidAtSale,
            remainingAmount = creditAtSale,
            paidAtSale = paidAtSale,
            creditAtSale = creditAtSale,
            returnedAmount = 0.0,
            refundedCash = 0.0,
            debtOffsetAmount = 0.0,
            creditIssued = 0.0,
            paymentMethod = obj.optString("paymentMethod", "نقدي"),
            accountId = obj.optNullableString("accountId"),
            status = SaleStatus.COMPLETED.name,
            notes = obj.optString("notes", ""),
            userId = obj.optString("userId", ""),
            userName = obj.optString("userName", ""),
            createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
            dueDate = obj.optNullableLong("dueDate")
        )
    }

    // -------------------------------------------------------------------------
    // Sale Items
    // -------------------------------------------------------------------------
    fun encodeSaleItem(i: SaleItemEntity): JSONObject = JSONObject().apply {
        put("id", i.id)
        put("saleId", i.saleId)
        put("productId", i.productId)
        put("productName", i.productName)
        put("sku", i.sku)
        put("unitPrice", i.unitPrice)
        put("buyCost", i.buyCost)
        put("quantity", i.quantity)
        put("discount", i.discount)
        put("subtotal", i.subtotal)
        put("itemType", i.itemType)
        put("notes", i.notes)
        put("priceTier", i.priceTier)
    }

    fun decodeSaleItem(obj: JSONObject): SaleItemEntity = SaleItemEntity(
        id = obj.getString("id"),
        saleId = obj.getString("saleId"),
        productId = obj.getString("productId"),
        productName = obj.optString("productName", ""),
        sku = obj.optString("sku", ""),
        unitPrice = obj.optDoubleSafe("unitPrice"),
        buyCost = obj.optDoubleSafe("buyCost"),
        quantity = obj.optDoubleSafe("quantity"),
        discount = obj.optDoubleSafe("discount"),
        subtotal = obj.optDoubleSafe("subtotal"),
        itemType = obj.optString("itemType", ItemType.PRODUCT.name),
        notes = obj.optString("notes", ""),
        priceTier = PriceTier.normalize(obj.optString("priceTier", PriceTier.RETAIL.name))
    )

    // -------------------------------------------------------------------------
    // Sale Item Materials
    // -------------------------------------------------------------------------
    fun encodeSaleItemMaterial(m: SaleItemMaterialEntity): JSONObject = JSONObject().apply {
        put("id", m.id)
        put("saleId", m.saleId)
        put("saleItemId", m.saleItemId)
        put("materialId", m.materialId)
        put("materialName", m.materialName)
        put("quantityConsumed", m.quantityConsumed)
        put("unitCost", m.unitCost)
        put("totalCost", m.totalCost)
        put("unit", m.unit)
    }

    fun decodeSaleItemMaterial(obj: JSONObject): SaleItemMaterialEntity = SaleItemMaterialEntity(
        id = obj.getString("id"),
        saleId = obj.getString("saleId"),
        saleItemId = obj.getString("saleItemId"),
        materialId = obj.getString("materialId"),
        materialName = obj.optString("materialName", ""),
        quantityConsumed = obj.optDoubleSafe("quantityConsumed"),
        unitCost = obj.optDoubleSafe("unitCost"),
        totalCost = obj.optDoubleSafe("totalCost"),
        unit = obj.optString("unit", "")
    )

    // -------------------------------------------------------------------------
    // Purchases (immutable creation fields; status/paidAmount/remainingAmount derived locally)
    // -------------------------------------------------------------------------
    fun encodePurchase(p: PurchaseEntity): JSONObject = JSONObject().apply {
        put("id", p.id)
        put("invoiceNumber", p.invoiceNumber)
        put("supplierId", p.supplierId ?: JSONObject.NULL)
        put("supplierName", p.supplierName)
        put("totalAmount", p.totalAmount)
        put("discountAmount", p.discountAmount)
        put("taxAmount", p.taxAmount)
        put("shippingCost", p.shippingCost)
        put("finalAmount", p.finalAmount)
        put("paidAtPurchase", p.paidAtPurchase)
        put("creditAtPurchase", p.creditAtPurchase)
        put("paymentMethod", p.paymentMethod)
        put("accountId", p.accountId ?: JSONObject.NULL)
        put("notes", p.notes)
        put("userId", p.userId)
        put("userName", p.userName)
        put("createdAt", p.createdAt)
    }

    fun decodePurchase(obj: JSONObject): PurchaseEntity {
        val paidAtPurchase = if (obj.has("paidAtPurchase")) {
            obj.optDoubleSafe("paidAtPurchase")
        } else {
            obj.optDoubleSafe("paidAmount")
        }
        val creditAtPurchase = if (obj.has("creditAtPurchase")) {
            obj.optDoubleSafe("creditAtPurchase")
        } else {
            obj.optDoubleSafe("remainingAmount")
        }
        return PurchaseEntity(
            id = obj.getString("id"),
            invoiceNumber = obj.optLong("invoiceNumber", 0L),
            supplierId = obj.optNullableString("supplierId"),
            supplierName = obj.optString("supplierName", "مورد عام"),
            totalAmount = obj.optDoubleSafe("totalAmount"),
            discountAmount = obj.optDoubleSafe("discountAmount"),
            taxAmount = obj.optDoubleSafe("taxAmount"),
            shippingCost = obj.optDoubleSafe("shippingCost"),
            finalAmount = obj.optDoubleSafe("finalAmount"),
            paidAmount = paidAtPurchase,
            remainingAmount = creditAtPurchase,
            paidAtPurchase = paidAtPurchase,
            creditAtPurchase = creditAtPurchase,
            paymentMethod = obj.optString("paymentMethod", "نقدي"),
            accountId = obj.optNullableString("accountId"),
            status = "COMPLETED",
            notes = obj.optString("notes", ""),
            userId = obj.optString("userId", ""),
            userName = obj.optString("userName", ""),
            createdAt = obj.optLong("createdAt", System.currentTimeMillis())
        )
    }

    // -------------------------------------------------------------------------
    // Purchase Items
    // -------------------------------------------------------------------------
    fun encodePurchaseItem(i: PurchaseItemEntity): JSONObject = JSONObject().apply {
        put("id", i.id)
        put("purchaseId", i.purchaseId)
        put("productId", i.productId)
        put("productName", i.productName)
        put("unitBuyPrice", i.unitBuyPrice)
        put("quantity", i.quantity)
        put("subtotal", i.subtotal)
    }

    fun decodePurchaseItem(obj: JSONObject): PurchaseItemEntity = PurchaseItemEntity(
        id = obj.getString("id"),
        purchaseId = obj.getString("purchaseId"),
        productId = obj.getString("productId"),
        productName = obj.optString("productName", ""),
        unitBuyPrice = obj.optDoubleSafe("unitBuyPrice"),
        quantity = obj.optDoubleSafe("quantity"),
        subtotal = obj.optDoubleSafe("subtotal")
    )

    // -------------------------------------------------------------------------
    // Returns & Return Items
    // -------------------------------------------------------------------------
    fun encodeReturn(r: ReturnEntity): JSONObject = JSONObject().apply {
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

    fun decodeReturn(obj: JSONObject): ReturnEntity = ReturnEntity(
        id = obj.getString("id"),
        returnNumber = obj.optLong("returnNumber", 0L),
        type = obj.optString("type", ReturnType.SALE_RETURN.name),
        originalInvoiceId = obj.optNullableString("originalInvoiceId"),
        originalInvoiceNumber = obj.optLong("originalInvoiceNumber", 0L),
        entityId = obj.optNullableString("entityId"),
        entityName = obj.optString("entityName", ""),
        totalAmount = obj.optDoubleSafe("totalAmount"),
        cashRefunded = obj.optDoubleSafe("cashRefunded"),
        debtOffset = obj.optDoubleSafe("debtOffset"),
        creditIssued = obj.optDoubleSafe("creditIssued"),
        refundMethod = obj.optString("refundMethod", "نقدي"),
        accountId = obj.optNullableString("accountId"),
        reason = obj.optString("reason", ""),
        userId = obj.optString("userId", ""),
        userName = obj.optString("userName", ""),
        createdAt = obj.optLong("createdAt", System.currentTimeMillis())
    )

    fun encodeReturnItem(i: ReturnItemEntity): JSONObject = JSONObject().apply {
        put("id", i.id)
        put("returnId", i.returnId)
        put("productId", i.productId)
        put("productName", i.productName)
        put("quantity", i.quantity)
        put("unitPrice", i.unitPrice)
        put("subtotal", i.subtotal)
        put("saleItemId", i.saleItemId)
        put("itemType", i.itemType)
        put("unitCost", i.unitCost)
        put("netUnitPrice", i.netUnitPrice)
        put("taxPortion", i.taxPortion)
    }

    fun decodeReturnItem(obj: JSONObject): ReturnItemEntity = ReturnItemEntity(
        id = obj.getString("id"),
        returnId = obj.optString("returnId", ""),
        productId = obj.getString("productId"),
        productName = obj.optString("productName", ""),
        quantity = obj.optDoubleSafe("quantity"),
        unitPrice = obj.optDoubleSafe("unitPrice"),
        subtotal = obj.optDoubleSafe("subtotal"),
        saleItemId = obj.optString("saleItemId", ""),
        itemType = obj.optString("itemType", ItemType.PRODUCT.name),
        unitCost = obj.optDoubleSafe("unitCost"),
        netUnitPrice = obj.optDoubleSafe("netUnitPrice"),
        taxPortion = obj.optDoubleSafe("taxPortion")
    )

    // -------------------------------------------------------------------------
    // Stock Movements (remainingStockAfter excluded — recomputed locally!)
    // -------------------------------------------------------------------------
    fun encodeStockMovement(m: StockMovementEntity): JSONObject = JSONObject().apply {
        put("id", m.id)
        put("productId", m.productId)
        put("productName", m.productName)
        put("type", m.type)
        put("quantityChange", m.quantityChange)
        put("referenceId", m.referenceId ?: JSONObject.NULL)
        put("referenceNumber", m.referenceNumber)
        put("notes", m.notes)
        put("userId", m.userId)
        put("date", m.date)
    }

    fun decodeStockMovement(obj: JSONObject): StockMovementEntity = StockMovementEntity(
        id = obj.getString("id"),
        productId = obj.getString("productId"),
        productName = obj.optString("productName", ""),
        type = obj.optString("type", StockMovementType.ADJUSTMENT_INCREASE.name),
        quantityChange = obj.optDoubleSafe("quantityChange"),
        remainingStockAfter = 0.0, // Recomputed locally by LedgerRecomputer
        referenceId = obj.optNullableString("referenceId"),
        referenceNumber = obj.optString("referenceNumber", ""),
        notes = obj.optString("notes", ""),
        userId = obj.optString("userId", ""),
        date = obj.optLong("date", System.currentTimeMillis())
    )

    // -------------------------------------------------------------------------
    // Financial Transactions
    // -------------------------------------------------------------------------
    fun encodeFinancialTransaction(t: FinancialTransactionEntity): JSONObject = JSONObject().apply {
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

    fun decodeFinancialTransaction(obj: JSONObject): FinancialTransactionEntity {
        val txType = obj.getString("type")
        val notes = obj.optString("notes", "")
        val rawMethod = obj.optString("paymentMethod", "").trim()
        val resolvedMethod = rawMethod.ifEmpty {
            com.example.util.SplitPaymentCalculator.extractExplicitMethodFromNote(notes)
        }
        return FinancialTransactionEntity(
            id = obj.getString("id"),
            accountId = obj.getString("accountId"),
            targetAccountId = obj.optNullableString("targetAccountId"),
            type = txType,
            amount = obj.optDoubleSafe("amount"),
            referenceId = obj.optNullableString("referenceId"),
            referenceNumber = obj.optString("referenceNumber", ""),
            category = obj.optString("category", ""),
            paymentMethod = resolvedMethod,
            notes = notes,
            userId = obj.optString("userId", ""),
            date = obj.optLong("date", System.currentTimeMillis())
        )
    }

    // -------------------------------------------------------------------------
    // Customer Ledger & Supplier Ledger (runningBalance excluded — recomputed locally!)
    // -------------------------------------------------------------------------
    fun encodeCustomerLedger(e: CustomerLedgerEntryEntity): JSONObject = JSONObject().apply {
        put("id", e.id)
        put("customerId", e.customerId)
        put("date", e.date)
        put("type", e.type)
        put("refId", e.refId ?: JSONObject.NULL)
        put("refNumber", e.refNumber)
        put("debit", e.debit)
        put("credit", e.credit)
        put("userId", e.userId)
        put("notes", e.notes)
    }

    fun decodeCustomerLedger(obj: JSONObject): CustomerLedgerEntryEntity = CustomerLedgerEntryEntity(
        id = obj.getString("id"),
        customerId = obj.getString("customerId"),
        date = obj.optLong("date", System.currentTimeMillis()),
        type = obj.optString("type", CustomerLedgerType.ADJUSTMENT.name),
        refId = obj.optNullableString("refId"),
        refNumber = obj.optString("refNumber", ""),
        debit = obj.optDoubleSafe("debit"),
        credit = obj.optDoubleSafe("credit"),
        runningBalance = 0.0, // Recomputed locally
        userId = obj.optString("userId", ""),
        notes = obj.optString("notes", "")
    )

    fun encodeSupplierLedger(e: SupplierLedgerEntryEntity): JSONObject = JSONObject().apply {
        put("id", e.id)
        put("supplierId", e.supplierId)
        put("date", e.date)
        put("type", e.type)
        put("refId", e.refId ?: JSONObject.NULL)
        put("refNumber", e.refNumber)
        put("debit", e.debit)
        put("credit", e.credit)
        put("userId", e.userId)
        put("notes", e.notes)
    }

    fun decodeSupplierLedger(obj: JSONObject): SupplierLedgerEntryEntity = SupplierLedgerEntryEntity(
        id = obj.getString("id"),
        supplierId = obj.getString("supplierId"),
        date = obj.optLong("date", System.currentTimeMillis()),
        type = obj.optString("type", SupplierLedgerType.ADJUSTMENT.name),
        refId = obj.optNullableString("refId"),
        refNumber = obj.optString("refNumber", ""),
        debit = obj.optDoubleSafe("debit"),
        credit = obj.optDoubleSafe("credit"),
        runningBalance = 0.0, // Recomputed locally
        userId = obj.optString("userId", ""),
        notes = obj.optString("notes", "")
    )

    // -------------------------------------------------------------------------
    // Expenses (receiptUri excluded) & Incomes
    // -------------------------------------------------------------------------
    fun encodeExpense(e: ExpenseEntity): JSONObject = JSONObject().apply {
        put("id", e.id)
        put("category", e.category)
        put("amount", e.amount)
        put("accountId", e.accountId)
        put("accountName", e.accountName)
        put("notes", e.notes)
        put("userId", e.userId)
        put("date", e.date)
        put("orderId", e.orderId ?: JSONObject.NULL)
    }

    fun decodeExpense(obj: JSONObject): ExpenseEntity = ExpenseEntity(
        id = obj.getString("id"),
        category = obj.optString("category", ""),
        amount = obj.optDoubleSafe("amount"),
        accountId = obj.optString("accountId", ""),
        accountName = obj.optString("accountName", ""),
        notes = obj.optString("notes", ""),
        receiptUri = null,
        userId = obj.optString("userId", ""),
        date = obj.optLong("date", System.currentTimeMillis()),
        orderId = obj.optNullableString("orderId")
    )

    fun encodeIncome(i: IncomeEntity): JSONObject = JSONObject().apply {
        put("id", i.id)
        put("source", i.source)
        put("amount", i.amount)
        put("accountId", i.accountId)
        put("accountName", i.accountName)
        put("notes", i.notes)
        put("userId", i.userId)
        put("date", i.date)
    }

    fun decodeIncome(obj: JSONObject): IncomeEntity = IncomeEntity(
        id = obj.getString("id"),
        source = obj.optString("source", ""),
        amount = obj.optDoubleSafe("amount"),
        accountId = obj.optString("accountId", ""),
        accountName = obj.optString("accountName", ""),
        notes = obj.optString("notes", ""),
        userId = obj.optString("userId", ""),
        date = obj.optLong("date", System.currentTimeMillis())
    )

    // -------------------------------------------------------------------------
    // Orders, Order Items, Order Item Materials, Order Shipments
    // -------------------------------------------------------------------------
    fun encodeOrder(o: OrderEntity): JSONObject = JSONObject().apply {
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
        put("depositAmount", o.depositAmount)
        put("depositAccountId", o.depositAccountId ?: JSONObject.NULL)
        put("depositTxId", o.depositTxId ?: JSONObject.NULL)
        put("depositResolution", o.depositResolution)
        put("actualShippingCost", o.actualShippingCost ?: JSONObject.NULL)
        put("shippingExpenseId", o.shippingExpenseId ?: JSONObject.NULL)
        put("deliveryAccountId", o.deliveryAccountId ?: JSONObject.NULL)
    }

    fun decodeOrder(obj: JSONObject): OrderEntity {
        val createdAt = obj.optLong("createdAt", System.currentTimeMillis())
        return OrderEntity(
            id = obj.getString("id"),
            orderNumber = obj.optLong("orderNumber", 0L),
            customerId = obj.optNullableString("customerId"),
            customerName = obj.optString("customerName", ""),
            customerPhone = obj.optString("customerPhone", ""),
            address = obj.optString("address", ""),
            source = obj.optString("source", "WhatsApp"),
            status = obj.optString("status", OrderStatus.NEW.name),
            itemsTotal = obj.optDoubleSafe("itemsTotal"),
            shippingCost = obj.optDoubleSafe("shippingCost"),
            discount = obj.optDoubleSafe("discount"),
            finalAmount = obj.optDoubleSafe("finalAmount"),
            paymentMethod = obj.optString("paymentMethod", "عند الاستلام"),
            paymentStatus = obj.optString("paymentStatus", "UNPAID"),
            notes = obj.optString("notes", ""),
            saleId = obj.optNullableString("saleId"),
            createdAt = createdAt,
            deliveredAt = obj.optNullableLong("deliveredAt"),
            updatedAt = obj.optLong("updatedAt", createdAt),
            depositAmount = obj.optDoubleSafe("depositAmount"),
            depositAccountId = obj.optNullableString("depositAccountId"),
            depositTxId = obj.optNullableString("depositTxId"),
            depositResolution = obj.optString("depositResolution", ""),
            actualShippingCost = if (obj.has("actualShippingCost") && !obj.isNull("actualShippingCost")) {
                obj.optDouble("actualShippingCost").takeIf { !it.isNaN() && !it.isInfinite() }
            } else null,
            shippingExpenseId = obj.optNullableString("shippingExpenseId"),
            deliveryAccountId = obj.optNullableString("deliveryAccountId")
        )
    }

    fun encodeOrderItem(i: OrderItemEntity): JSONObject = JSONObject().apply {
        put("id", i.id)
        put("orderId", i.orderId)
        put("productId", i.productId)
        put("productName", i.productName)
        put("unitPrice", i.unitPrice)
        put("buyCost", i.buyCost ?: JSONObject.NULL)
        put("quantity", i.quantity)
        put("discount", i.discount)
        put("subtotal", i.subtotal)
        put("itemType", i.itemType)
        put("notes", i.notes)
        put("priceTier", i.priceTier)
    }

    fun decodeOrderItem(obj: JSONObject): OrderItemEntity = OrderItemEntity(
        id = obj.getString("id"),
        orderId = obj.optString("orderId", ""),
        productId = obj.optString("productId", ""),
        productName = obj.optString("productName", ""),
        unitPrice = obj.optDoubleSafe("unitPrice"),
        buyCost = obj.optNullableDouble("buyCost"),
        quantity = obj.optDoubleSafe("quantity", 1.0),
        discount = obj.optDoubleSafe("discount"),
        subtotal = obj.optDoubleSafe("subtotal"),
        itemType = obj.optString("itemType", ItemType.PRODUCT.name),
        notes = obj.optString("notes", ""),
        priceTier = PriceTier.normalize(obj.optString("priceTier", PriceTier.RETAIL.name))
    )

    fun encodeOrderItemMaterial(m: OrderItemMaterialEntity): JSONObject = JSONObject().apply {
        put("id", m.id)
        put("orderId", m.orderId)
        put("orderItemId", m.orderItemId)
        put("materialId", m.materialId)
        put("materialName", m.materialName)
        put("quantity", m.quantity)
        put("unitCost", m.unitCost)
        put("totalCost", m.totalCost)
        put("unit", m.unit)
    }

    fun decodeOrderItemMaterial(obj: JSONObject): OrderItemMaterialEntity = OrderItemMaterialEntity(
        id = obj.getString("id"),
        orderId = obj.optString("orderId", ""),
        orderItemId = obj.optString("orderItemId", ""),
        materialId = obj.optString("materialId", ""),
        materialName = obj.optString("materialName", ""),
        quantity = obj.optDoubleSafe("quantity"),
        unitCost = obj.optDoubleSafe("unitCost"),
        totalCost = obj.optDoubleSafe("totalCost"),
        unit = obj.optString("unit", "")
    )

    fun encodeShipment(s: ShipmentEntity): JSONObject = JSONObject().apply {
        put("id", s.id)
        put("orderId", s.orderId)
        put("shippingCompany", s.shippingCompany)
        put("trackingNumber", s.trackingNumber)
        put("trackingUrl", s.trackingUrl)
        put("receiverPhone2", s.receiverPhone2)
        put("governorate", s.governorate)
        put("city", s.city)
        put("parcelCount", s.parcelCount)
        put("weightKg", s.weightKg ?: JSONObject.NULL)
        put("codAmount", s.codAmount)
        put("allowOpenPackage", s.allowOpenPackage)
        put("isFragile", s.isFragile)
        put("deliveryNotes", s.deliveryNotes)
        put("showItemsOnLabel", s.showItemsOnLabel)
        put("createdAt", s.createdAt)
        put("updatedAt", s.updatedAt)
    }

    fun decodeShipment(obj: JSONObject, existing: ShipmentEntity? = null): ShipmentEntity = ShipmentEntity(
        id = obj.getString("id"),
        orderId = obj.optString("orderId", existing?.orderId ?: ""),
        shippingCompany = obj.optString("shippingCompany", existing?.shippingCompany ?: ""),
        trackingNumber = obj.optString("trackingNumber", existing?.trackingNumber ?: ""),
        trackingUrl = obj.optString("trackingUrl", existing?.trackingUrl ?: ""),
        receiverPhone2 = obj.optString("receiverPhone2", existing?.receiverPhone2 ?: ""),
        governorate = obj.optString("governorate", existing?.governorate ?: ""),
        city = obj.optString("city", existing?.city ?: ""),
        parcelCount = obj.optInt("parcelCount", existing?.parcelCount ?: 1),
        weightKg = obj.optNullableDouble("weightKg") ?: existing?.weightKg,
        codAmount = obj.optDoubleSafe("codAmount", existing?.codAmount ?: 0.0),
        allowOpenPackage = obj.optBoolean("allowOpenPackage", existing?.allowOpenPackage ?: false),
        isFragile = obj.optBoolean("isFragile", existing?.isFragile ?: false),
        deliveryNotes = obj.optString("deliveryNotes", existing?.deliveryNotes ?: ""),
        showItemsOnLabel = obj.optBoolean("showItemsOnLabel", existing?.showItemsOnLabel ?: true),
        createdAt = obj.optLong("createdAt", existing?.createdAt ?: System.currentTimeMillis()),
        updatedAt = obj.optLong("updatedAt", existing?.updatedAt ?: System.currentTimeMillis()),
        printedCount = existing?.printedCount ?: 0,
        lastPrintedAt = existing?.lastPrintedAt
    )

    // -------------------------------------------------------------------------
    // Inventory Counts & Items
    // -------------------------------------------------------------------------
    fun encodeInventoryCount(c: InventoryCountEntity): JSONObject = JSONObject().apply {
        put("id", c.id)
        put("title", c.title)
        put("categoryId", c.categoryId ?: JSONObject.NULL)
        put("totalSystemQty", c.totalSystemQty)
        put("totalActualQty", c.totalActualQty)
        put("totalVarianceQty", c.totalVarianceQty)
        put("status", c.status)
        put("notes", c.notes)
        put("userId", c.userId)
        put("date", c.date)
    }

    fun decodeInventoryCount(obj: JSONObject): InventoryCountEntity = InventoryCountEntity(
        id = obj.getString("id"),
        title = obj.optString("title", ""),
        categoryId = obj.optNullableString("categoryId"),
        totalSystemQty = obj.optDoubleSafe("totalSystemQty"),
        totalActualQty = obj.optDoubleSafe("totalActualQty"),
        totalVarianceQty = obj.optDoubleSafe("totalVarianceQty"),
        status = obj.optString("status", "APPROVED"),
        notes = obj.optString("notes", ""),
        userId = obj.optString("userId", ""),
        date = obj.optLong("date", System.currentTimeMillis())
    )

    fun encodeInventoryCountItem(i: InventoryCountItemEntity): JSONObject = JSONObject().apply {
        put("id", i.id)
        put("countId", i.countId)
        put("productId", i.productId)
        put("productName", i.productName)
        put("systemQty", i.systemQty)
        put("actualQty", i.actualQty)
        put("varianceQty", i.varianceQty)
        put("unitCost", i.unitCost)
    }

    fun decodeInventoryCountItem(obj: JSONObject): InventoryCountItemEntity = InventoryCountItemEntity(
        id = obj.getString("id"),
        countId = obj.getString("countId"),
        productId = obj.getString("productId"),
        productName = obj.optString("productName", ""),
        systemQty = obj.optDoubleSafe("systemQty"),
        actualQty = obj.optDoubleSafe("actualQty"),
        varianceQty = obj.optDoubleSafe("varianceQty"),
        unitCost = obj.optDoubleSafe("unitCost")
    )

    // -------------------------------------------------------------------------
    // Audit Logs (sanitized — never leak tokens, PINs, or recovery answers)
    // -------------------------------------------------------------------------
    fun encodeAuditLog(a: AuditLogEntity): JSONObject = JSONObject().apply {
        put("id", a.id)
        put("userId", a.userId)
        put("userName", a.userName)
        put("action", sanitizeText(a.action))
        put("details", sanitizeText(a.details))
        put("timestamp", a.timestamp)
    }

    fun decodeAuditLog(obj: JSONObject): AuditLogEntity = AuditLogEntity(
        id = obj.getString("id"),
        userId = obj.optString("userId", ""),
        userName = obj.optString("userName", ""),
        action = obj.optString("action", ""),
        details = obj.optString("details", ""),
        timestamp = obj.optLong("timestamp", System.currentTimeMillis())
    )

    private fun sanitizeText(input: String): String {
        return input
            .replace(Regex("(pinHash|pinSalt|pinCode|accessToken|refreshToken)\\s*[:=]\\s*\\S+", RegexOption.IGNORE_CASE), "$1=[REDACTED]")
    }

    // -------------------------------------------------------------------------
    // Damaged Stock Entries (Append-Only)
    // -------------------------------------------------------------------------
    fun encodeDamagedStockEntry(e: DamagedStockEntryEntity): JSONObject = JSONObject().apply {
        put("id", e.id)
        put("productId", e.productId)
        put("productName", e.productName)
        put("kind", e.kind)
        put("quantity", e.quantity)
        put("unitCost", e.unitCost)
        put("reason", e.reason)
        put("notes", e.notes)
        put("sourceEntryId", e.sourceEntryId ?: JSONObject.NULL)
        put("createdAt", e.createdAt)
        put("createdBy", e.createdBy)
        put("deviceId", e.deviceId)
    }

    fun decodeDamagedStockEntry(obj: JSONObject): DamagedStockEntryEntity = DamagedStockEntryEntity(
        id = obj.getString("id"),
        productId = obj.optString("productId", ""),
        productName = obj.optString("productName", ""),
        kind = DamagedStockKind.fromString(obj.optString("kind", DamagedStockKind.DAMAGE.name)).name,
        quantity = obj.optDoubleSafe("quantity"),
        unitCost = obj.optDoubleSafe("unitCost"),
        reason = DamagedStockReason.fromString(obj.optString("reason", DamagedStockReason.OTHER.name)).name,
        notes = obj.optString("notes", ""),
        sourceEntryId = obj.optNullableString("sourceEntryId"),
        createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
        createdBy = obj.optString("createdBy", ""),
        deviceId = obj.optString("deviceId", "")
    )

    // -------------------------------------------------------------------------
    // Sync Events (SALE_VOID, PURCHASE_VOID, ORDER_STATUS)
    // -------------------------------------------------------------------------
    fun encodeSyncEvent(e: SyncEventEntity): JSONObject = JSONObject().apply {
        put("id", e.id)
        put("eventType", e.eventType)
        put("targetId", e.targetId)
        put("payloadJson", e.payloadJson)
        put("hlc", e.hlc)
        put("deviceId", e.deviceId ?: JSONObject.NULL)
        put("createdAt", e.createdAt)
    }

    fun decodeSyncEvent(obj: JSONObject): SyncEventEntity = SyncEventEntity(
        id = obj.getString("id"),
        eventType = obj.getString("eventType"),
        targetId = obj.getString("targetId"),
        payloadJson = obj.optString("payloadJson", "{}"),
        hlc = obj.optString("hlc", ""),
        deviceId = obj.optNullableString("deviceId"),
        createdAt = obj.optLong("createdAt", System.currentTimeMillis())
    )

    /**
     * مساعد موحّد لترميز كيانات المستخدم للمزامنة المشفّرة (AES-256-GCM):
     * يضمّن كل حقول المستخدم + `pinHash`, `pinSalt`, `mustChangePin` (بدون `pinCode` النصي أو بيانات القفل/البصمة/النقش).
     */
    fun encodeUserForSync(user: UserEntity): JSONObject {
        val json = EntityJsonCodec.encodeUserForEncryptedSync(user)
        assertNoSensitiveKeys(json, SyncTableRegistry.TABLE_USERS)
        return json
    }
}
