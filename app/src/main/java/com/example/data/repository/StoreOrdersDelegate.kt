package com.example.data.repository

import androidx.room.withTransaction
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.util.InvoiceNumbering
import com.example.util.calcLineGross
import com.example.util.round2
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first

/**
 * Internal domain delegate for Orders and Order Shipments extracted from StoreRepository.
 * Preserves all transaction boundaries, permission checks, stock validation, and audit logs.
 */
internal class StoreOrdersDelegate(
    private val db: AppDatabase,
    private val repo: StoreRepository
) {
    companion object {
        val ALLOWED_ORDER_PAYMENT_METHODS: Set<String> = setOf(
            "عند الاستلام",
            "مدفوع مسبقاً",
            "آجل",
            "CASH",
            "CREDIT"
        )
    }

    suspend fun getOrderById(id: String) = db.orderDao().getOrderById(id)
    suspend fun getOrderBySaleId(saleId: String) = db.orderDao().getOrderBySaleId(saleId)
    suspend fun getOrderItems(orderId: String) = db.orderDao().getItemsForOrderSync(orderId)
    suspend fun getOrderItemMaterials(orderId: String): List<OrderItemMaterialEntity> =
        db.orderItemMaterialDao().getMaterialsForOrder(orderId)
    fun getOrderItemMaterialsFlow(orderId: String): Flow<List<OrderItemMaterialEntity>> =
        db.orderItemMaterialDao().getMaterialsForOrderFlow(orderId)

    suspend fun createOrder(
        order: OrderEntity,
        items: List<OrderItemEntity>,
        currentUser: UserEntity?,
        itemMaterials: Map<String, List<CustomJobMaterialInput>> = emptyMap()
    ): OrderEntity = db.withTransaction {
        val actor = repo.requireAuthorizedActor(currentUser, Permissions.ORDERS_MANAGE, "إنشاء طلب جديد")

        if (items.isEmpty()) {
            throw IllegalArgumentException("لا يمكن إنشاء طلب فارغ بدون أصناف")
        }
        if (order.paymentMethod.trim() !in ALLOWED_ORDER_PAYMENT_METHODS) {
            throw IllegalArgumentException("طريقة الدفع غير صالحة للطلب: ${order.paymentMethod}")
        }

        val roundedShipping = round2(order.shippingCost)
        val roundedDiscount = round2(order.discount)
        val roundedFinal = round2(order.finalAmount)
        if (roundedShipping < 0.0) {
            throw IllegalArgumentException("تكلفة الشحن لا يمكن أن تكون سالبة")
        }
        if (roundedDiscount < 0.0) {
            throw IllegalArgumentException("قيمة خصم الطلب لا يمكن أن تكون سالبة")
        }
        if (roundedFinal < 0.0) {
            throw IllegalArgumentException("إجمالي الطلب لا يمكن أن يكون سالباً")
        }

        for (item in items) {
            if (item.quantity <= 0.0) {
                throw IllegalArgumentException("الكمية يجب أن تكون أكبر من الصفر للصنف ${item.productName}")
            }
            if (item.unitPrice < 0.0) {
                throw IllegalArgumentException("سعر الصنف لا يمكن أن يكون سالباً للصنف ${item.productName}")
            }
            if (item.discount < 0.0) {
                throw IllegalArgumentException("خصم الصنف لا يمكن أن يكون سالباً للصنف ${item.productName}")
            }
            val lineGross = calcLineGross(item.unitPrice, item.quantity)
            val roundedItemDiscount = round2(item.discount)
            if (roundedItemDiscount > lineGross + 0.01) {
                throw IllegalArgumentException(
                    "خصم الصنف ($roundedItemDiscount) لا يمكن أن يتجاوز إجمالي البند ($lineGross) للصنف ${item.productName}"
                )
            }
            val expectedLineSub = round2((lineGross - roundedItemDiscount).coerceAtLeast(0.0))
            if (kotlin.math.abs(round2(item.subtotal) - expectedLineSub) > 0.01) {
                throw IllegalArgumentException(
                    "إجمالي السطر (${round2(item.subtotal)}) لا يطابق السعر × الكمية - الخصم ($expectedLineSub) للصنف ${item.productName}"
                )
            }
        }

        val computedItemsTotal = com.example.util.sumMoney(items.map { it.subtotal })
        val providedItemsTotal = round2(order.itemsTotal)
        if (providedItemsTotal != 0.0 && kotlin.math.abs(providedItemsTotal - computedItemsTotal) > 0.01) {
            throw IllegalArgumentException(
                "إجمالي الأصناف ($providedItemsTotal) لا يطابق مجموع بنود الطلب ($computedItemsTotal)"
            )
        }
        if (roundedDiscount > computedItemsTotal + 0.01) {
            throw IllegalArgumentException(
                "خصم الطلب ($roundedDiscount) لا يمكن أن يتجاوز مجموع بنود الطلب ($computedItemsTotal)"
            )
        }
        val expectedFinal = round2((computedItemsTotal - roundedDiscount + roundedShipping).coerceAtLeast(0.0))
        if (kotlin.math.abs(roundedFinal - expectedFinal) > 0.01) {
            throw IllegalArgumentException(
                "إجمالي الطلب ($roundedFinal) لا يطابق مجموع الأصناف ($computedItemsTotal) - الخصم ($roundedDiscount) + الشحن ($roundedShipping) = $expectedFinal"
            )
        }

        // Shared permission enforcement: POS_DISCOUNT + POS_BELOW_MIN_PRICE (same rule as POS createSale)
        repo.enforceDiscountAndMinPricePermissions(
            actor = actor,
            lines = items.map {
                StoreRepository.DiscountValidationLine(
                    productId = it.productId,
                    productName = it.productName,
                    unitPrice = it.unitPrice,
                    quantity = it.quantity,
                    lineDiscount = it.discount
                )
            },
            orderOrInvoiceLevelDiscount = roundedDiscount,
            discountActionLabel = "تطبيق خصم على الطلب"
        )

        val deviceIdx = repo.currentDeviceIndex()
        val maxOrderInRange = db.orderDao().getMaxOrderNumberInRange(
            InvoiceNumbering.rangeStart(deviceIdx),
            InvoiceNumbering.normalRangeEnd(deviceIdx)
        )
        val nextOrderNumber = InvoiceNumbering.nextNumber(deviceIdx, maxOrderInRange, 2000L)
        val finalOrder = order.copy(
            orderNumber = nextOrderNumber,
            itemsTotal = computedItemsTotal,
            shippingCost = roundedShipping,
            discount = roundedDiscount,
            finalAmount = roundedFinal,
            paymentMethod = order.paymentMethod.trim()
        )
        val insertedOrderRow = db.orderDao().insertOrderIgnore(finalOrder)
        if (insertedOrderRow == -1L) {
            val existingSameId = db.orderDao().getOrderById(finalOrder.id)
            if (existingSameId != null) {
                throw IllegalStateException("تم حفظ هذا الطلب مسبقاً برقم #${existingSameId.orderNumber}")
            }
            throw IllegalStateException("تعذر حفظ الطلب بسبب تضارب المعرّف، يرجى المحاولة مرة أخرى")
        }

        val orderMaterialsToInsert = mutableListOf<OrderItemMaterialEntity>()
        val itemsWithId = items.map { item ->
            val mats = itemMaterials[item.id].orEmpty()
            var resolvedBuyCost = item.buyCost?.let(::round2)
            if (mats.isNotEmpty()) {
                var totalMatCost = 0.0
                for (m in mats) {
                    val matProd = db.productDao().getProductById(m.materialId)
                    val unitCost = if (m.unitCost > 0.0) m.unitCost else (matProd?.buyPrice ?: 0.0)
                    val totalCost = calcLineGross(unitCost, m.quantity)
                    totalMatCost = round2(totalMatCost + totalCost)
                    orderMaterialsToInsert.add(
                        OrderItemMaterialEntity(
                            orderId = finalOrder.id,
                            orderItemId = item.id,
                            materialId = m.materialId,
                            materialName = m.materialName.ifBlank { matProd?.name ?: "" },
                            quantity = m.quantity,
                            unitCost = unitCost,
                            totalCost = totalCost,
                            unit = m.unit.ifBlank { matProd?.unit ?: "" }
                        )
                    )
                }
                if (resolvedBuyCost == null || resolvedBuyCost <= 0.0) {
                    resolvedBuyCost = if (item.quantity > 0.0) round2(totalMatCost / item.quantity) else round2(totalMatCost)
                }
            }
            item.copy(
                orderId = finalOrder.id,
                discount = round2(item.discount),
                subtotal = round2(item.subtotal),
                buyCost = resolvedBuyCost
            )
        }
        db.orderDao().insertOrderItems(itemsWithId)
        if (orderMaterialsToInsert.isNotEmpty()) {
            db.orderItemMaterialDao().insertMaterials(orderMaterialsToInsert)
        }
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "إنشاء طلب جديد",
                details = "طلب #${finalOrder.orderNumber} للعميل ${finalOrder.customerName} بقيمة ${finalOrder.finalAmount} ج.م"
            )
        )
        finalOrder
    }

    suspend fun updateOrderStatus(
        orderId: String,
        newStatus: OrderStatus,
        currentUser: UserEntity?
    ) = db.withTransaction {
        val order = db.orderDao().getOrderById(orderId) ?: return@withTransaction
        if (order.status == newStatus.name) return@withTransaction

        if ((order.status == OrderStatus.CANCELLED.name || order.status == OrderStatus.RETURNED.name) &&
            newStatus == OrderStatus.DELIVERED
        ) {
            throw IllegalStateException("لا يمكن تسليم طلب ملغي أو مرتجع. يرجى إنشاء طلب جديد إذا رغب العميل في الشراء.")
        }

        // Disallow cancelling, returning, or changing status of an already delivered order (with saleId).
        // Returns must be processed through ReturnsScreen to ensure consistent accounting and inventory return.
        if (order.saleId != null) {
            if (newStatus == OrderStatus.DELIVERED) {
                // Idempotency: already delivered and sale created, do not duplicate deduction or payment
                return@withTransaction
            }
            throw IllegalStateException("لا يمكن تغيير حالة طلب مسلَّم أو إلغاؤه بعد إصدار فاتورة البيع. الإرجاع يتم عبر شاشة المرتجعات فقط.")
        }

        repo.requireAuthorizedActor(currentUser, Permissions.ORDERS_MANAGE, "تحديث حالة الطلب")

        var linkedSaleId = order.saleId
        var orderPaymentStatus = order.paymentStatus
        var resolvedCustomerId: String? = order.customerId

        // When order is marked as DELIVERED, automatically convert to Sale if not already done
        if (newStatus == OrderStatus.DELIVERED && linkedSaleId == null) {
            val items = db.orderDao().getItemsForOrderSync(orderId)
            val orderMaterials = db.orderItemMaterialDao().getMaterialsForOrder(orderId)
            val materialsByOrderItemId: Map<String, List<CustomJobMaterialInput>> =
                orderMaterials.groupBy { it.orderItemId }.mapValues { (_, list) ->
                    list.map { m ->
                        CustomJobMaterialInput(
                            materialId = m.materialId,
                            materialName = m.materialName,
                            quantity = m.quantity,
                            unitCost = m.unitCost,
                            unit = m.unit
                        )
                    }
                }

            // Validate stock availability across all order items & materials before any writes
            repo.validateStockAvailabilityIfRequired(
                lines = items.map { item ->
                    val prod = db.productDao().getProductById(item.productId)
                    val resolvedType = if (item.itemType == ItemType.CUSTOM_JOB.name) {
                        ItemType.CUSTOM_JOB.name
                    } else {
                        prod?.itemType ?: item.itemType
                    }
                    StoreRepository.StockCheckLine(item.id, item.productId, resolvedType, item.quantity)
                },
                materialsPerItem = materialsByOrderItemId
            )

            val defaultAcc = db.accountDao().getAllAccounts().first().firstOrNull { it.isDefault }
                ?: db.accountDao().getAllAccounts().first().firstOrNull()

            // Order is considered paid (paidAmount = finalAmount and SALE_PAYMENT into default account)
            // if paymentStatus == "PAID" OR paymentMethod == "عند الاستلام" OR paymentMethod == "مدفوع مسبقاً".
            // ONLY "آجل" is recorded as customer debt.
            val isCredit = order.paymentMethod == "آجل" && order.paymentStatus != "PAID"
            val isPaid = !isCredit && (order.paymentStatus == "PAID" ||
                    order.paymentMethod == "عند الاستلام" ||
                    order.paymentMethod == "مدفوع مسبقاً" ||
                    order.paymentMethod != "آجل")

            val roundedOrderFinal = round2(order.finalAmount)
            val roundedOrderDiscount = round2(order.discount)
            val roundedOrderPaid = if (isPaid) roundedOrderFinal else 0.0
            val roundedOrderRemaining = if (isPaid) 0.0 else roundedOrderFinal
            val effectivePaymentMethod = if (isCredit) "آجل" else order.paymentMethod
            orderPaymentStatus = if (isPaid) "PAID" else "UNPAID"

            // Strict customer linking: NEVER match by name for debt.
            // 1) order.customerId first
            // 2) normalized phone (digits + country code) ONLY on a unique match
            val defaultCountryCode = db.storeSettingsDao().getSettings()?.defaultCountryCode ?: "20"
            val customersList = db.customerDao().getAllCustomers().first()
            var targetCustomerId: String? = null
            if (!order.customerId.isNullOrBlank()) {
                val matchedById = customersList.find { it.id == order.customerId }
                if (matchedById != null) {
                    targetCustomerId = matchedById.id
                } else if (isCredit) {
                    throw IllegalStateException("العميل المحدد في الطلب غير موجود. يرجى تحديد عميل مسجل قبل تسليم الطلب الآجل.")
                }
            } else {
                val normalizedOrderPhone = com.example.util.DuplicateGuard.normalizePhoneWithCountryCode(
                    order.customerPhone,
                    defaultCountryCode
                )
                if (normalizedOrderPhone.isNotEmpty()) {
                    val phoneMatches = customersList.filter {
                        com.example.util.DuplicateGuard.normalizePhoneWithCountryCode(it.phone, defaultCountryCode) == normalizedOrderPhone
                    }
                    when {
                        phoneMatches.size == 1 -> {
                            targetCustomerId = phoneMatches.first().id
                        }
                        phoneMatches.size > 1 -> {
                            throw IllegalStateException(
                                "يوجد أكثر من عميل مسجل بنفس رقم الهاتف (${order.customerPhone}). يرجى تحديد العميل الصحيح في الطلب قبل التسليم."
                            )
                        }
                        else -> {
                            // No customer matches normalized phone
                            if (isCredit) {
                                throw IllegalStateException(
                                    "لا يوجد عميل مسجل مطابق لرقم الهاتف (${order.customerPhone}) لهذا الطلب الآجل. يرجى تحديد عميل مسجل أولاً."
                                )
                            }
                        }
                    }
                } else if (isCredit) {
                    throw IllegalStateException(
                        "لا يمكن تسليم طلب آجل بدون تحديد عميل مسجل. يرجى تحديد العميل أولاً."
                    )
                }
            }
            resolvedCustomerId = targetCustomerId ?: order.customerId

            // Unify SaleEntity totalAmount & discountAmount with POS convention:
            // totalAmount = gross sum before line discounts; discountAmount = line discounts + order discount.
            // finalAmount, paidAmount, remainingAmount remain unchanged.
            val saleTotalGross = com.example.util.sumMoney(items.map { calcLineGross(it.unitPrice, it.quantity) })
            val itemsLineDiscountSum = com.example.util.sumMoney(
                items.map { item ->
                    val gross = calcLineGross(item.unitPrice, item.quantity)
                    round2(item.discount.coerceAtLeast(0.0)).coerceAtMost(gross)
                }
            )
            val saleTotalDiscount = round2(itemsLineDiscountSum + roundedOrderDiscount)

            val deviceIdx = repo.currentDeviceIndex()
            val nextInv = repo.allocateNextFreeSaleNumber(deviceIdx)
            val sale = SaleEntity(
                invoiceNumber = nextInv,
                customerId = targetCustomerId,
                customerName = order.customerName,
                totalAmount = saleTotalGross,
                discountAmount = saleTotalDiscount,
                finalAmount = roundedOrderFinal,
                paidAmount = roundedOrderPaid,
                remainingAmount = roundedOrderRemaining,
                paidAtSale = roundedOrderPaid,
                creditAtSale = roundedOrderRemaining,
                paymentMethod = effectivePaymentMethod,
                accountId = if (roundedOrderPaid > 0) defaultAcc?.id else null,
                notes = "تسليم طلب أونلاين #${order.orderNumber} (${order.source}) - طريقة الدفع: $effectivePaymentMethod",
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "مسؤول المبيعات"
            )
            val insertedOrderSaleRow = db.saleDao().insertSaleIgnore(sale)
            if (insertedOrderSaleRow == -1L) {
                throw IllegalStateException("تعذر حفظ فاتورة الطلب بسبب تضارب رقم الفاتورة، يرجى المحاولة مرة أخرى")
            }

            val materialsToInsert = mutableListOf<SaleItemMaterialEntity>()
            val saleItems = items.map { item ->
                val prod = db.productDao().getProductById(item.productId)
                val type = if (item.itemType == ItemType.CUSTOM_JOB.name) {
                    ItemType.CUSTOM_JOB.name
                } else {
                    prod?.itemType ?: item.itemType
                }
                var unitCost = item.buyCost ?: prod?.buyPrice ?: 0.0

                when (type) {
                    ItemType.SERVICE.name -> {
                        val recipe = db.serviceRecipeItemDao().getRecipeForServiceSync(item.productId)
                        var recipeCost = 0.0
                        for (r in recipe) {
                            val consumed = r.quantityPerUnit * item.quantity
                            db.productDao().adjustStock(r.materialId, -consumed)
                            val updatedMat = db.productDao().getProductById(r.materialId)
                            val remStock = updatedMat?.currentStock ?: 0.0
                            db.stockMovementDao().insertMovement(
                                StockMovementEntity(
                                    productId = r.materialId,
                                    productName = r.materialName,
                                    type = StockMovementType.SALE.name,
                                    quantityChange = -consumed,
                                    remainingStockAfter = remStock,
                                    referenceId = sale.id,
                                    referenceNumber = "ORD-${order.orderNumber}",
                                    notes = "استهلاك مواد تنفيذ لطلب #${order.orderNumber}",
                                    userId = currentUser?.id ?: ""
                                )
                            )
                            val matUnitCost = updatedMat?.buyPrice ?: 0.0
                            val c = calcLineGross(matUnitCost, consumed)
                            recipeCost = round2(recipeCost + c)
                            materialsToInsert.add(
                                SaleItemMaterialEntity(
                                    saleId = sale.id,
                                    saleItemId = item.id,
                                    materialId = r.materialId,
                                    materialName = r.materialName,
                                    quantityConsumed = consumed,
                                    unitCost = matUnitCost,
                                    totalCost = c,
                                    unit = r.unit
                                )
                            )
                        }
                        if (item.quantity > 0) unitCost = round2(recipeCost / item.quantity)
                    }
                    ItemType.PRODUCT.name -> {
                        db.productDao().adjustStock(item.productId, -item.quantity)
                        val updated = db.productDao().getProductById(item.productId)
                        db.stockMovementDao().insertMovement(
                            StockMovementEntity(
                                productId = item.productId,
                                productName = item.productName,
                                type = StockMovementType.SALE.name,
                                quantityChange = -item.quantity,
                                remainingStockAfter = updated?.currentStock ?: 0.0,
                                referenceId = sale.id,
                                referenceNumber = "ORD-${order.orderNumber}",
                                notes = "تسليم طلب #${order.orderNumber}",
                                userId = currentUser?.id ?: ""
                            )
                        )
                    }
                    ItemType.MATERIAL.name -> {
                        db.productDao().adjustStock(item.productId, -item.quantity)
                        val updated = db.productDao().getProductById(item.productId)
                        db.stockMovementDao().insertMovement(
                            StockMovementEntity(
                                productId = item.productId,
                                productName = item.productName,
                                type = StockMovementType.SALE.name,
                                quantityChange = -item.quantity,
                                remainingStockAfter = updated?.currentStock ?: 0.0,
                                referenceId = sale.id,
                                referenceNumber = "ORD-${order.orderNumber}",
                                notes = "تسليم طلب #${order.orderNumber}",
                                userId = currentUser?.id ?: ""
                            )
                        )
                        unitCost = updated?.buyPrice ?: item.buyCost ?: prod?.buyPrice ?: 0.0
                    }
                    ItemType.CUSTOM_JOB.name -> {
                        val specified = materialsByOrderItemId[item.id] ?: emptyList()
                        var totalMaterialCost = 0.0
                        for (mat in specified) {
                            val consumed = mat.quantity
                            db.productDao().adjustStock(mat.materialId, -consumed)
                            val updatedMat = db.productDao().getProductById(mat.materialId)
                            val remStock = updatedMat?.currentStock ?: 0.0
                            db.stockMovementDao().insertMovement(
                                StockMovementEntity(
                                    productId = mat.materialId,
                                    productName = mat.materialName,
                                    type = StockMovementType.SALE.name,
                                    quantityChange = -consumed,
                                    remainingStockAfter = remStock,
                                    referenceId = sale.id,
                                    referenceNumber = "ORD-${order.orderNumber}",
                                    notes = "استهلاك خامات لشغل مخصص: ${item.productName} (طلب #${order.orderNumber})",
                                    userId = currentUser?.id ?: ""
                                )
                            )
                            val matUnitCost = if (mat.unitCost > 0) mat.unitCost else (updatedMat?.buyPrice ?: 0.0)
                            val cost = calcLineGross(matUnitCost, consumed)
                            totalMaterialCost = round2(totalMaterialCost + cost)
                            materialsToInsert.add(
                                SaleItemMaterialEntity(
                                    saleId = sale.id,
                                    saleItemId = item.id,
                                    materialId = mat.materialId,
                                    materialName = mat.materialName,
                                    quantityConsumed = consumed,
                                    unitCost = matUnitCost,
                                    totalCost = cost,
                                    unit = mat.unit
                                )
                            )
                        }
                        val matUnitCostAvg = if (item.quantity > 0) round2(totalMaterialCost / item.quantity) else 0.0
                        unitCost = if (item.buyCost != null && item.buyCost > 0.0 && kotlin.math.abs(item.buyCost - matUnitCostAvg) > 0.01) {
                            round2(item.buyCost)
                        } else if (specified.isNotEmpty()) {
                            matUnitCostAvg
                        } else {
                            round2(item.buyCost ?: 0.0)
                        }
                    }
                    else -> {
                        throw IllegalStateException("نوع الصنف غير معروف ولا يمكن خصم مخزونه: $type")
                    }
                }

                SaleItemEntity(
                    id = item.id,
                    saleId = sale.id,
                    productId = item.productId,
                    productName = item.productName,
                    unitPrice = item.unitPrice,
                    buyCost = round2(unitCost),
                    quantity = item.quantity,
                    discount = round2(item.discount),
                    subtotal = round2(item.subtotal),
                    itemType = type,
                    notes = item.notes
                )
            }
            db.saleDao().insertSaleItems(saleItems)
            if (materialsToInsert.isNotEmpty()) {
                db.saleItemMaterialDao().insertMaterials(materialsToInsert)
            }

            if (roundedOrderPaid > 0 && defaultAcc != null) {
                db.accountDao().adjustAccountBalance(defaultAcc.id, roundedOrderPaid)
                db.accountDao().insertTransaction(
                    FinancialTransactionEntity(
                        accountId = defaultAcc.id,
                        type = TransactionType.SALE_PAYMENT.name,
                        amount = roundedOrderPaid,
                        referenceId = sale.id,
                        referenceNumber = "ORD-${order.orderNumber}",
                        category = "مبيعات أونلاين",
                        notes = "تحصيل طلب مسلم #${order.orderNumber} ($effectivePaymentMethod)",
                        userId = currentUser?.id ?: ""
                    )
                )
            }

            // If customer exists and remaining > 0, post Customer Debt into Customer Ledger
            if (targetCustomerId != null && roundedOrderRemaining > 0) {
                repo.postCustomerEntry(
                    customerId = targetCustomerId,
                    type = CustomerLedgerType.SALE.name,
                    debit = roundedOrderRemaining,
                    credit = 0.0,
                    refId = sale.id,
                    refNumber = "INV-$nextInv",
                    userId = currentUser?.id ?: "",
                    notes = "فاتورة بيع لطلب آجل #${order.orderNumber}"
                )
            }

            linkedSaleId = sale.id
        }

        val updatedOrder = order.copy(
            customerId = resolvedCustomerId,
            status = newStatus.name,
            paymentStatus = orderPaymentStatus,
            saleId = linkedSaleId,
            deliveredAt = if (newStatus == OrderStatus.DELIVERED) System.currentTimeMillis() else order.deliveredAt
        )
        db.orderDao().updateOrder(updatedOrder)
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "تحديث حالة طلب",
                details = "طلب #${order.orderNumber} أصبحت حالته: ${newStatus.name}"
            )
        )
    }

    suspend fun getShipmentForOrder(orderId: String): ShipmentEntity? =
        db.shipmentDao().getShipmentForOrder(orderId)

    fun getShipmentForOrderFlow(orderId: String): Flow<ShipmentEntity?> =
        db.shipmentDao().getShipmentForOrderFlow(orderId)

    suspend fun saveShipment(
        shipment: ShipmentEntity,
        currentUser: UserEntity?
    ): ShipmentEntity = db.withTransaction {
        repo.requireAuthorizedActor(currentUser, Permissions.ORDERS_MANAGE, "حفظ بوليصة شحن")
        require(shipment.orderId.isNotBlank()) { "رقم الطلب مطلوب لبوليصة الشحن" }
        val order = db.orderDao().getOrderById(shipment.orderId)
            ?: throw IllegalArgumentException("الطلب غير موجود")
        val existing = db.shipmentDao().getShipmentForOrder(shipment.orderId)
        val now = System.currentTimeMillis()
        val toSave = if (existing != null) {
            shipment.copy(
                id = existing.id,
                orderId = existing.orderId,
                parcelCount = shipment.parcelCount.coerceAtLeast(1),
                codAmount = round2(shipment.codAmount.coerceAtLeast(0.0)),
                createdAt = existing.createdAt,
                updatedAt = now,
                printedCount = existing.printedCount,
                lastPrintedAt = existing.lastPrintedAt
            )
        } else {
            shipment.copy(
                parcelCount = shipment.parcelCount.coerceAtLeast(1),
                codAmount = round2(shipment.codAmount.coerceAtLeast(0.0)),
                createdAt = if (shipment.createdAt > 0L) shipment.createdAt else now,
                updatedAt = now
            )
        }
        if (existing != null) {
            db.shipmentDao().updateShipment(toSave)
        } else {
            val insertedShip = db.shipmentDao().insertShipmentIgnore(toSave)
            if (insertedShip == -1L) {
                db.shipmentDao().updateShipment(toSave)
            }
        }
        val orderNumLabel = order.orderNumber.toString()
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = if (existing == null) "إنشاء بوليصة شحن" else "تعديل بوليصة شحن",
                details = "إنشاء/تعديل بوليصة شحن لطلب #$orderNumLabel"
            )
        )
        toSave
    }

    suspend fun deleteShipment(orderId: String, currentUser: UserEntity?) = db.withTransaction {
        repo.requireAuthorizedActor(currentUser, Permissions.ORDERS_MANAGE, "حذف بوليصة شحن")
        val order = db.orderDao().getOrderById(orderId)
        db.shipmentDao().deleteShipmentByOrderId(orderId)
        val orderNumLabel = order?.orderNumber?.toString() ?: orderId
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "حذف بوليصة شحن",
                details = "حذف بوليصة شحن لطلب #$orderNumLabel"
            )
        )
    }

    suspend fun markShipmentPrinted(orderId: String, currentUser: UserEntity? = null) = db.withTransaction {
        if (currentUser != null) {
            repo.requireAuthorizedActor(currentUser, Permissions.ORDERS_MANAGE, "طباعة بوليصة شحن")
        }
        val now = System.currentTimeMillis()
        db.shipmentDao().incrementPrintedCount(orderId, now)
    }
}
