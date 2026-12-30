package com.example.data.repository

import androidx.room.withTransaction
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.util.InvoiceNumbering
import com.example.util.calcLineGross
import com.example.util.round2
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first

data class OrderSaveOutcome(
    val order: OrderEntity,
    val autoCreatedCustomer: CustomerEntity? = null,
    val linkedExistingCustomer: CustomerEntity? = null,
    val customerNotice: String? = null
)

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

    internal data class ResolvedOrderCustomer(
        val customerId: String?,
        val autoCreatedCustomer: CustomerEntity? = null,
        val linkedExistingCustomer: CustomerEntity? = null,
        val notice: String? = null
    )

    suspend fun getOrderById(id: String) = db.orderDao().getOrderById(id)
    suspend fun getOrderBySaleId(saleId: String) = db.orderDao().getOrderBySaleId(saleId)
    suspend fun getOrderItems(orderId: String) = db.orderDao().getItemsForOrderSync(orderId)
    suspend fun getOrderItemMaterials(orderId: String): List<OrderItemMaterialEntity> =
        db.orderItemMaterialDao().getMaterialsForOrder(orderId)
    fun getOrderItemMaterialsFlow(orderId: String): Flow<List<OrderItemMaterialEntity>> =
        db.orderItemMaterialDao().getMaterialsForOrderFlow(orderId)

    /**
     * Resolves or auto-creates a customer inside the active order Room transaction.
     * Rules:
     * 1) If order.customerId points to an existing customer, keep the link without modifying that customer.
     * 2) Otherwise normalize phone with unified PhoneNumberFormatter + store defaultCountryCode.
     *    - Blank/invalid phone: no customer created, order still saved with an informational notice.
     *    - 1 phone match: link to that existing customer without modifying their record.
     *    - >1 phone matches: pick the most recently active customer and return a warning notice.
     *    - 0 matches: create new CustomerEntity in the same transaction, link order.customerId, log in audit_logs.
     *    NEVER match by name alone.
     */
    private suspend fun healUnnormalizedCustomerPhones(defaultCountryCode: String) {
        val unnormalized = db.customerDao().findUnnormalizedCustomersWithPhone()
        if (unnormalized.isEmpty()) return
        for (c in unnormalized) {
            val norm = com.example.util.PhoneNumberFormatter.normalizeForMatching(
                rawPhone = c.phone,
                rawWhatsapp = c.whatsapp,
                defaultCountryCode = defaultCountryCode
            )
            if (norm.isNotEmpty()) {
                db.customerDao().updateCustomerPhoneNormalized(c.id, norm)
            }
        }
    }

    internal suspend fun resolveOrCreateCustomerForOrder(
        order: OrderEntity,
        orderNumber: Long,
        actor: UserEntity
    ): ResolvedOrderCustomer {
        val explicitCustomerId = order.customerId?.trim().takeIf { !it.isNullOrEmpty() }
        if (explicitCustomerId != null) {
            val existing = db.customerDao().getCustomerById(explicitCustomerId)
            if (existing != null) {
                return ResolvedOrderCustomer(
                    customerId = existing.id,
                    linkedExistingCustomer = existing
                )
            }
        }

        val defaultCountryCode = db.storeSettingsDao().getSettings()?.defaultCountryCode
            ?: com.example.util.PhoneNumberFormatter.DEFAULT_COUNTRY_CODE
        val formattedPhone = com.example.util.PhoneNumberFormatter.formatForWhatsApp(
            rawPhone = order.customerPhone,
            defaultCountryCode = defaultCountryCode
        )
        if (formattedPhone == null) {
            return ResolvedOrderCustomer(
                customerId = null,
                notice = "لم يُسجَّل العميل لأن رقم الهاتف غير مُدخل أو غير صالح"
            )
        }

        healUnnormalizedCustomerPhones(defaultCountryCode)
        val matches = db.customerDao().findCustomersByNormalizedPhone(formattedPhone)

        return when {
            matches.size == 1 -> {
                val existing = matches.first()
                ResolvedOrderCustomer(
                    customerId = existing.id,
                    linkedExistingCustomer = existing
                )
            }
            matches.size > 1 -> {
                val picked = matches.first()
                ResolvedOrderCustomer(
                    customerId = picked.id,
                    linkedExistingCustomer = picked,
                    notice = "وُجد أكثر من عميل بنفس الرقم؛ تم ربط الطلب بالأحدث نشاطاً (${picked.name})"
                )
            }
            else -> {
                val formattedOrderNum = InvoiceNumbering.format(orderNumber)
                val trimmedPhone = order.customerPhone.trim()
                val resolvedName = order.customerName.trim().ifBlank { trimmedPhone }
                val newCustomer = CustomerEntity(
                    name = resolvedName,
                    phone = trimmedPhone,
                    phoneNormalized = formattedPhone,
                    whatsapp = trimmedPhone,
                    address = order.address.trim(),
                    notes = "أُنشئ تلقائيًا من طلب أونلاين #$formattedOrderNum",
                    balance = 0.0,
                    isActive = true
                )
                db.customerDao().insertCustomer(newCustomer)
                db.auditLogDao().insertLog(
                    AuditLogEntity(
                        userId = actor.id,
                        userName = actor.fullName,
                        action = "تسجيل عميل تلقائي من طلب",
                        details = "تم تسجيل العميل «${newCustomer.name}» (${newCustomer.phone}) تلقائياً من الطلب #$formattedOrderNum"
                    )
                )
                ResolvedOrderCustomer(
                    customerId = newCustomer.id,
                    autoCreatedCustomer = newCustomer,
                    notice = "تم تسجيل العميل «${newCustomer.name}» تلقائيًا في قائمة العملاء"
                )
            }
        }
    }

    suspend fun createOrder(
        order: OrderEntity,
        items: List<OrderItemEntity>,
        currentUser: UserEntity?,
        itemMaterials: Map<String, List<CustomJobMaterialInput>> = emptyMap(),
        allowOverbookReserved: Boolean = false
    ): OrderEntity = createOrderWithOutcome(order, items, currentUser, itemMaterials, allowOverbookReserved).order

    suspend fun createOrderWithOutcome(
        order: OrderEntity,
        items: List<OrderItemEntity>,
        currentUser: UserEntity?,
        itemMaterials: Map<String, List<CustomJobMaterialInput>> = emptyMap(),
        allowOverbookReserved: Boolean = false
    ): OrderSaveOutcome = db.withTransaction {
        val actor = repo.requireAuthorizedActor(currentUser, Permissions.ORDERS_MANAGE, "إنشاء طلب جديد")
        if (allowOverbookReserved) {
            repo.requireAuthorizedActor(currentUser, Permissions.INVENTORY_ADJUST, "تجاوز المخزون المحجوز عند إنشاء طلب")
        }

        // Idempotency guard FIRST so retries / double-clicks with the same order.id never create duplicate customers
        val existingByOrderId = db.orderDao().getOrderById(order.id)
        if (existingByOrderId != null) {
            throw IllegalStateException("تم حفظ هذا الطلب مسبقاً برقم #${existingByOrderId.orderNumber}")
        }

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
        val roundedDeposit = round2(order.depositAmount)
        if (roundedDeposit < 0.0) {
            throw IllegalArgumentException("قيمة العربون لا يمكن أن تكون سالبة")
        }
        if (roundedDeposit > roundedFinal + 0.005) {
            throw IllegalArgumentException("قيمة العربون ($roundedDeposit) لا يمكن أن تتجاوز إجمالي الطلب ($roundedFinal)")
        }
        val depositAccount = if (roundedDeposit > 0.0) {
            val depAccId = order.depositAccountId?.trim().takeIf { !it.isNullOrEmpty() }
                ?: throw IllegalArgumentException("يرجى اختيار الحساب الذي استلم العربون")
            db.accountDao().getAccountById(depAccId)
                ?: throw IllegalArgumentException("الحساب المحدد لاستلام العربون غير موجود")
        } else null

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
        repo.enforcePriceTierPermission(
            actor = actor,
            customerId = order.customerId,
            lines = items.map {
                StoreRepository.PriceTierValidationLine(
                    id = it.id,
                    productId = it.productId,
                    productName = it.productName,
                    itemType = it.itemType,
                    unitPrice = it.unitPrice,
                    priceTier = it.priceTier
                )
            },
            actionLabel = "تغيير فئة السعر يدوياً في الطلب"
        )

        // Check competing open-order stock reservations before creating the order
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
            materialsPerItem = itemMaterials,
            excludeOrderId = "",
            actor = actor,
            allowOverrideReserved = allowOverbookReserved,
            checkPhysicalStock = false,
            contextLabel = "إنشاء طلب أونلاين"
        )

        val deviceIdx = repo.currentDeviceIndex()
        val maxOrderInRange = db.orderDao().getMaxOrderNumberInRange(
            InvoiceNumbering.rangeStart(deviceIdx),
            InvoiceNumbering.normalRangeEnd(deviceIdx)
        )
        val nextOrderNumber = InvoiceNumbering.nextNumber(deviceIdx, maxOrderInRange, 2000L)

        // Resolve existing customer or auto-register new customer atomically within this transaction
        val resolvedCustomer = resolveOrCreateCustomerForOrder(order, nextOrderNumber, actor)

        val depositTxId = if (roundedDeposit > 0.0 && depositAccount != null) {
            "tx_ord_dep_${order.id}"
        } else null
        val resolvedPaymentStatus = when {
            roundedDeposit >= roundedFinal - 0.005 && roundedFinal > 0.0 -> "PAID"
            roundedDeposit > 0.0 -> "PARTIAL"
            else -> order.paymentStatus
        }

        val finalOrder = order.copy(
            orderNumber = nextOrderNumber,
            customerId = resolvedCustomer.customerId,
            itemsTotal = computedItemsTotal,
            shippingCost = roundedShipping,
            discount = roundedDiscount,
            finalAmount = roundedFinal,
            paymentMethod = order.paymentMethod.trim(),
            paymentStatus = resolvedPaymentStatus,
            depositAmount = roundedDeposit,
            depositAccountId = depositAccount?.id,
            depositTxId = depositTxId,
            depositResolution = ""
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
        if (depositTxId != null && depositAccount != null && roundedDeposit > 0.0) {
            if (db.accountDao().getTransactionById(depositTxId) == null) {
                db.accountDao().adjustAccountBalance(depositAccount.id, roundedDeposit)
                db.accountDao().insertTransaction(
                    FinancialTransactionEntity(
                        id = depositTxId,
                        accountId = depositAccount.id,
                        type = TransactionType.SALE_PAYMENT.name,
                        amount = roundedDeposit,
                        referenceId = finalOrder.id,
                        referenceNumber = "ORD-${finalOrder.orderNumber}",
                        category = "عربون طلب أونلاين",
                        paymentMethod = "عربون طلب",
                        notes = "عربون / دفعة مقدمة لطلب #${finalOrder.orderNumber} (${finalOrder.customerName})",
                        userId = actor.id
                    )
                )
            }
        }
        val merchantDiscTag = if (finalOrder.notes.contains("خصم تاجر مقترح")) " • خصم تاجر مقترح" else ""
        val depositAuditTag = if (roundedDeposit > 0.0 && depositAccount != null) {
            " • عربون: $roundedDeposit ج.م (${depositAccount.name})"
        } else ""
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "إنشاء طلب جديد",
                details = "طلب #${finalOrder.orderNumber} للعميل ${finalOrder.customerName} بقيمة ${finalOrder.finalAmount} ج.م$depositAuditTag$merchantDiscTag"
            )
        )
        OrderSaveOutcome(
            order = finalOrder,
            autoCreatedCustomer = resolvedCustomer.autoCreatedCustomer,
            linkedExistingCustomer = resolvedCustomer.linkedExistingCustomer,
            customerNotice = resolvedCustomer.notice
        )
    }

    suspend fun updateOrder(
        orderId: String,
        updatedOrder: OrderEntity,
        items: List<OrderItemEntity>,
        currentUser: UserEntity?,
        itemMaterials: Map<String, List<CustomJobMaterialInput>> = emptyMap(),
        allowOverbookReserved: Boolean = false
    ): OrderEntity = updateOrderWithOutcome(orderId, updatedOrder, items, currentUser, itemMaterials, allowOverbookReserved).order

    suspend fun updateOrderWithOutcome(
        orderId: String,
        updatedOrder: OrderEntity,
        items: List<OrderItemEntity>,
        currentUser: UserEntity?,
        itemMaterials: Map<String, List<CustomJobMaterialInput>> = emptyMap(),
        allowOverbookReserved: Boolean = false
    ): OrderSaveOutcome = db.withTransaction {
        val actor = repo.requireAuthorizedActor(currentUser, Permissions.ORDERS_MANAGE, "تعديل طلب أونلاين")
        if (allowOverbookReserved) {
            repo.requireAuthorizedActor(currentUser, Permissions.INVENTORY_ADJUST, "تجاوز المخزون المحجوز عند تعديل طلب")
        }

        val existing = db.orderDao().getOrderById(orderId)
            ?: throw IllegalStateException("الطلب غير موجود")
        val existingItems = db.orderDao().getItemsForOrderSync(orderId)
        val existingMaterials = db.orderItemMaterialDao().getMaterialsForOrder(orderId)
        val existingShipment = db.shipmentDao().getShipmentForOrder(orderId)

        if (existing.status != OrderStatus.NEW.name) {
            throw IllegalStateException("تغيّرت حالة الطلب، لا يمكن تعديله")
        }
        if (existing.saleId != null) {
            throw IllegalStateException("تم تحويل الطلب إلى فاتورة بالفعل، لا يمكن تعديله")
        }
        if (existingShipment != null) {
            throw IllegalStateException("الطلب مرتبط ببوليصة شحن، لا يمكن تعديله")
        }

        if (items.isEmpty()) {
            throw IllegalArgumentException("لا يمكن حفظ طلب فارغ بدون أصناف")
        }
        val trimmedPaymentMethod = updatedOrder.paymentMethod.trim()
        if (trimmedPaymentMethod !in ALLOWED_ORDER_PAYMENT_METHODS) {
            throw IllegalArgumentException("طريقة الدفع غير صالحة للطلب: ${updatedOrder.paymentMethod}")
        }

        val roundedShipping = round2(updatedOrder.shippingCost)
        val roundedDiscount = round2(updatedOrder.discount)
        val roundedFinal = round2(updatedOrder.finalAmount)
        if (roundedShipping < 0.0) {
            throw IllegalArgumentException("تكلفة الشحن لا يمكن أن تكون سالبة")
        }
        if (roundedDiscount < 0.0) {
            throw IllegalArgumentException("قيمة خصم الطلب لا يمكن أن تكون سالبة")
        }
        if (roundedFinal < 0.0) {
            throw IllegalArgumentException("إجمالي الطلب لا يمكن أن يكون سالباً")
        }
        if (existing.depositAmount > 0.0 && roundedFinal < round2(existing.depositAmount) - 0.005) {
            throw IllegalArgumentException("لا يمكن تقليل إجمالي الطلب عن العربون المستلم مسبقاً (${round2(existing.depositAmount)} ج.م)")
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
        val providedItemsTotal = round2(updatedOrder.itemsTotal)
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

        // Enforce identical discount & min-price permissions as createOrder / POS createSale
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
            discountActionLabel = "تطبيق خصم عند تعديل الطلب"
        )
        repo.enforcePriceTierPermission(
            actor = actor,
            customerId = updatedOrder.customerId ?: existing.customerId,
            lines = items.map {
                StoreRepository.PriceTierValidationLine(
                    id = it.id,
                    productId = it.productId,
                    productName = it.productName,
                    itemType = it.itemType,
                    unitPrice = it.unitPrice,
                    priceTier = it.priceTier
                )
            },
            existingLinesById = existingItems.associate { prev ->
                prev.id to StoreRepository.PriceTierValidationLine(
                    id = prev.id,
                    productId = prev.productId,
                    productName = prev.productName,
                    itemType = prev.itemType,
                    unitPrice = prev.unitPrice,
                    priceTier = prev.priceTier
                )
            },
            actionLabel = "تغيير فئة السعر يدوياً عند تعديل الطلب"
        )

        // Check competing open-order stock reservations excluding this order's own previous rows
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
            materialsPerItem = itemMaterials,
            excludeOrderId = orderId,
            actor = actor,
            allowOverrideReserved = allowOverbookReserved,
            checkPhysicalStock = false,
            contextLabel = "تعديل طلب أونلاين #${InvoiceNumbering.format(existing.orderNumber)}"
        )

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
                            orderId = orderId,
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
                orderId = orderId,
                discount = round2(item.discount),
                subtotal = round2(item.subtotal),
                buyCost = resolvedBuyCost
            )
        }

        // No-op detection: if nothing changed at all, skip DB write, SyncEvent, and AuditLog
        val normalizedNewCustomerId = updatedOrder.customerId?.trim()?.takeIf { it.isNotEmpty() }
        val normalizedExistingCustomerId = existing.customerId?.trim()?.takeIf { it.isNotEmpty() }
        val headerUnchanged = normalizedNewCustomerId == normalizedExistingCustomerId &&
            updatedOrder.customerName.trim() == existing.customerName.trim() &&
            updatedOrder.customerPhone.trim() == existing.customerPhone.trim() &&
            updatedOrder.address.trim() == existing.address.trim() &&
            updatedOrder.source.trim() == existing.source.trim() &&
            trimmedPaymentMethod == existing.paymentMethod.trim() &&
            updatedOrder.paymentStatus == existing.paymentStatus &&
            kotlin.math.abs(roundedShipping - round2(existing.shippingCost)) <= 0.005 &&
            kotlin.math.abs(roundedDiscount - round2(existing.discount)) <= 0.005 &&
            kotlin.math.abs(computedItemsTotal - round2(existing.itemsTotal)) <= 0.005 &&
            kotlin.math.abs(roundedFinal - round2(existing.finalAmount)) <= 0.005 &&
            updatedOrder.notes.trim() == existing.notes.trim()

        fun normalizeItemKey(it: OrderItemEntity): String = listOf(
            it.id,
            it.productId.orEmpty(),
            it.productName.trim(),
            it.itemType,
            String.format(java.util.Locale.US, "%.4f", it.quantity),
            String.format(java.util.Locale.US, "%.2f", round2(it.unitPrice)),
            String.format(java.util.Locale.US, "%.2f", round2(it.discount)),
            String.format(java.util.Locale.US, "%.2f", round2(it.subtotal)),
            it.buyCost?.let { c -> String.format(java.util.Locale.US, "%.2f", round2(c)) }.orEmpty(),
            it.notes.trim()
        ).joinToString("|")

        fun normalizeMatKey(m: OrderItemMaterialEntity): String = listOf(
            m.orderItemId,
            m.materialId,
            m.materialName.trim(),
            String.format(java.util.Locale.US, "%.4f", m.quantity),
            String.format(java.util.Locale.US, "%.2f", round2(m.unitCost)),
            String.format(java.util.Locale.US, "%.2f", round2(m.totalCost)),
            m.unit.trim()
        ).joinToString("|")

        val itemsUnchanged = existingItems.map(::normalizeItemKey).sorted() ==
            itemsWithId.map(::normalizeItemKey).sorted()
        val materialsUnchanged = existingMaterials.map(::normalizeMatKey).sorted() ==
            orderMaterialsToInsert.map(::normalizeMatKey).sorted()

        if (headerUnchanged && itemsUnchanged && materialsUnchanged) {
            return@withTransaction OrderSaveOutcome(order = existing)
        }

        // Resolve existing customer or auto-register new customer (Part 1 rule) BEFORE suppressing triggers
        val resolvedCustomer = resolveOrCreateCustomerForOrder(
            order = updatedOrder.copy(orderNumber = existing.orderNumber),
            orderNumber = existing.orderNumber,
            actor = actor
        )

        val now = System.currentTimeMillis()
        val nextUpdatedAt = maxOf(now, existing.updatedAt + 1L)
        val preservedPaymentStatus = when {
            existing.depositAmount > 0.0 && !existing.depositTxId.isNullOrBlank() -> {
                if (round2(existing.depositAmount) >= roundedFinal - 0.005 && roundedFinal > 0.0) "PAID" else "PARTIAL"
            }
            else -> updatedOrder.paymentStatus
        }
        val finalOrder = existing.copy(
            customerId = resolvedCustomer.customerId,
            customerName = updatedOrder.customerName.trim(),
            customerPhone = updatedOrder.customerPhone.trim(),
            address = updatedOrder.address.trim(),
            source = updatedOrder.source.trim().ifBlank { existing.source },
            itemsTotal = computedItemsTotal,
            shippingCost = roundedShipping,
            discount = roundedDiscount,
            finalAmount = roundedFinal,
            paymentMethod = trimmedPaymentMethod,
            paymentStatus = preservedPaymentStatus,
            notes = updatedOrder.notes.trim(),
            updatedAt = nextUpdatedAt,
            depositAmount = existing.depositAmount,
            depositAccountId = existing.depositAccountId,
            depositTxId = existing.depositTxId,
            depositResolution = existing.depositResolution,
            actualShippingCost = existing.actualShippingCost,
            shippingExpenseId = existing.shippingExpenseId,
            deliveryAccountId = existing.deliveryAccountId
        )

        // Mutate order + items + materials while suppressing per-row outbox/status triggers;
        // the entire edit is synced atomically via a single TYPE_ORDER_EDIT SyncEventEntity below.
        db.syncDao().setApplyingRemote(true)
        try {
            db.orderDao().updateOrder(finalOrder)
            db.orderItemMaterialDao().deleteMaterialsForOrder(orderId)
            db.orderDao().deleteOrderItemsForOrder(orderId)
            db.orderDao().insertOrderItems(itemsWithId)
            if (orderMaterialsToInsert.isNotEmpty()) {
                db.orderItemMaterialDao().insertMaterials(orderMaterialsToInsert)
            }
        } finally {
            db.syncDao().setApplyingRemote(false)
        }

        // Emit atomic ORDER_EDIT sync event with both AFTER snapshot and BEFORE baseline (for deterministic conflict rollback)
        val deviceId = db.syncDao().getStateValue(SyncStateEntity.KEY_DEVICE_ID)
            ?.takeIf { it.isNotBlank() } ?: "local"
        val hlc = com.example.cloud.HybridLogicalClock(deviceId).also { clock ->
            clock.restore(db.syncDao().getStateValue(SyncStateEntity.KEY_HLC_LAST))
        }.tick().encode()
        db.syncDao().putState(SyncStateEntity(SyncStateEntity.KEY_HLC_LAST, hlc))

        val payloadJson = org.json.JSONObject().apply {
            put("order", com.example.cloud.FullSyncCodec.encodeOrder(finalOrder))
            put("items", org.json.JSONArray().apply {
                itemsWithId.forEach { put(com.example.cloud.FullSyncCodec.encodeOrderItem(it)) }
            })
            put("materials", org.json.JSONArray().apply {
                orderMaterialsToInsert.forEach { put(com.example.cloud.FullSyncCodec.encodeOrderItemMaterial(it)) }
            })
            put("baseOrder", com.example.cloud.FullSyncCodec.encodeOrder(existing))
            put("baseItems", org.json.JSONArray().apply {
                existingItems.forEach { put(com.example.cloud.FullSyncCodec.encodeOrderItem(it)) }
            })
            put("baseMaterials", org.json.JSONArray().apply {
                existingMaterials.forEach { put(com.example.cloud.FullSyncCodec.encodeOrderItemMaterial(it)) }
            })
        }.toString()

        db.syncDao().insertEventIgnore(
            SyncEventEntity(
                id = java.util.UUID.randomUUID().toString(),
                eventType = SyncEventEntity.TYPE_ORDER_EDIT,
                targetId = orderId,
                payloadJson = payloadJson,
                hlc = hlc,
                deviceId = deviceId,
                createdAt = now
            )
        )

        // Detailed audit log summarizing changes and before/after totals
        val changedParts = mutableListOf<String>()
        if (existing.customerName != finalOrder.customerName || existing.customerPhone != finalOrder.customerPhone) {
            changedParts.add("العميل: ${existing.customerName} ← ${finalOrder.customerName}")
        }
        if (existing.address != finalOrder.address) {
            changedParts.add("العنوان")
        }
        if (existing.paymentMethod != finalOrder.paymentMethod) {
            changedParts.add("الدفع: ${existing.paymentMethod} ← ${finalOrder.paymentMethod}")
        }
        if (kotlin.math.abs(existing.shippingCost - finalOrder.shippingCost) > 0.005) {
            changedParts.add("الشحن: ${round2(existing.shippingCost)} ← ${round2(finalOrder.shippingCost)}")
        }
        if (kotlin.math.abs(existing.discount - finalOrder.discount) > 0.005) {
            changedParts.add("الخصم: ${round2(existing.discount)} ← ${round2(finalOrder.discount)}")
        }
        if (!itemsUnchanged) {
            changedParts.add("الأصناف: ${existingItems.size} ← ${itemsWithId.size}")
        }
        if (existing.notes != finalOrder.notes) {
            changedParts.add("الملاحظات")
        }
        val merchantDiscEditTag = if (finalOrder.notes.contains("خصم تاجر مقترح")) " • خصم تاجر مقترح" else ""
        val summarySuffix = if (changedParts.isNotEmpty()) " | التعديلات: ${changedParts.joinToString("، ")}" else ""
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = actor.id,
                userName = actor.fullName,
                action = "تعديل طلب أونلاين",
                details = "طلب #${InvoiceNumbering.format(finalOrder.orderNumber)} • الإجمالي: ${round2(existing.finalAmount)} ← ${round2(finalOrder.finalAmount)} ج.م$summarySuffix$merchantDiscEditTag"
            )
        )

        OrderSaveOutcome(
            order = finalOrder,
            autoCreatedCustomer = resolvedCustomer.autoCreatedCustomer,
            linkedExistingCustomer = resolvedCustomer.linkedExistingCustomer,
            customerNotice = resolvedCustomer.notice
        )
    }

    suspend fun updateOrderStatus(
        orderId: String,
        newStatus: OrderStatus,
        currentUser: UserEntity?,
        deliveryAccountId: String? = null,
        actualShippingCost: Double? = null,
        shippingExpenseAccountId: String? = null,
        cancelDepositAction: OrderDepositCancelAction? = null,
        cancelRefundAccountId: String? = null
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

        if (newStatus == OrderStatus.RETURNED && order.status != OrderStatus.SHIPPED.name) {
            throw IllegalStateException("خيار «مرتجع من الشحن» متاح فقط للطلبات بحالة «تم الشحن» قبل إصدار الفاتورة.")
        }

        val actor = repo.requireAuthorizedActor(currentUser, Permissions.ORDERS_MANAGE, "تحديث حالة الطلب")

        var linkedSaleId = order.saleId
        var orderPaymentStatus = order.paymentStatus
        var resolvedCustomerId: String? = order.customerId
        var creditLimitOverrideDetails: String? = null
        var updatedDepositResolution = order.depositResolution
        var updatedActualShippingCost = order.actualShippingCost
        var updatedShippingExpenseId = order.shippingExpenseId
        var updatedDeliveryAccountId = order.deliveryAccountId

        // Handle unresolved deposit when cancelling or returning a pre-delivery order
        if ((newStatus == OrderStatus.CANCELLED || newStatus == OrderStatus.RETURNED) && linkedSaleId == null) {
            val statusWord = if (newStatus == OrderStatus.RETURNED) "مرتجع من الشحن" else "ملغي"
            val roundedDeposit = round2(order.depositAmount.coerceAtLeast(0.0))
            val hasActiveDeposit = roundedDeposit > 0.0 &&
                !order.depositTxId.isNullOrBlank() &&
                order.depositResolution.isBlank()
            if (hasActiveDeposit) {
                val action = cancelDepositAction
                    ?: throw IllegalStateException("هذا الطلب عليه عربون (${roundedDeposit} ج.م). يرجى اختيار رد العربون نقداً أو تحويله كرصيد للعميل قبل التسوية.")
                when (action) {
                    OrderDepositCancelAction.REFUND_CASH -> {
                        val targetRefundAccId = cancelRefundAccountId?.trim()?.takeIf { it.isNotEmpty() }
                            ?: order.depositAccountId?.trim()?.takeIf { it.isNotEmpty() }
                            ?: throw IllegalStateException("يرجى اختيار الحساب الذي سيتم رد العربون منه.")
                        val refundAcc = db.accountDao().getAccountById(targetRefundAccId)
                            ?: throw IllegalStateException("حساب رد العربون غير موجود.")
                        val refundTxId = "tx_ord_dep_ref_${order.id}"
                        if (db.accountDao().getTransactionById(refundTxId) == null) {
                            db.accountDao().adjustAccountBalance(refundAcc.id, -roundedDeposit)
                            db.accountDao().insertTransaction(
                                FinancialTransactionEntity(
                                    id = refundTxId,
                                    accountId = refundAcc.id,
                                    type = TransactionType.SALE_RETURN_REFUND.name,
                                    amount = roundedDeposit,
                                    referenceId = order.id,
                                    referenceNumber = "ORD-${order.orderNumber}",
                                    category = "رد عربون طلب $statusWord",
                                    paymentMethod = "رد عربون",
                                    notes = "رد عربون طلب $statusWord #${order.orderNumber} (${order.customerName})",
                                    userId = actor.id
                                )
                            )
                        }
                        updatedDepositResolution = "REFUNDED"
                        orderPaymentStatus = "REFUNDED"
                    }
                    OrderDepositCancelAction.CUSTOMER_CREDIT -> {
                        val custId = order.customerId?.trim()?.takeIf { it.isNotEmpty() }
                            ?: throw IllegalStateException("لا يمكن تحويل العربون كرصيد للعميل لأن الطلب غير مرتبط بعميل مسجل. اختر الرد النقدي أو اربط العميل أولاً.")
                        db.customerDao().getCustomerById(custId)
                            ?: throw IllegalStateException("العميل المرتبط بالطلب غير موجود لتحويل العربون لرصيده.")
                        val creditEntryId = "cl_ord_dep_cr_${order.id}"
                        val existingCredit = db.customerLedgerDao()
                            .getEntriesByRefNumber("ORD-${order.orderNumber}")
                            .any { it.id == creditEntryId }
                        if (!existingCredit) {
                            repo.postCustomerEntry(
                                customerId = custId,
                                type = CustomerLedgerType.RETURN_CREDIT.name,
                                debit = 0.0,
                                credit = roundedDeposit,
                                refId = order.id,
                                refNumber = "ORD-${order.orderNumber}",
                                userId = actor.id,
                                notes = "تحويل عربون طلب $statusWord #${order.orderNumber} إلى رصيد للعميل",
                                id = creditEntryId
                            )
                        }
                        updatedDepositResolution = "CREDITED"
                        orderPaymentStatus = "CREDITED"
                    }
                }
            }

            // Record optional shipping cost paid for a shipping return as a one-time Expense
            // with deterministic ID derived from order.id (kept separate from delivery exp_ord_ship_).
            if (newStatus == OrderStatus.RETURNED) {
                if (actualShippingCost != null && round2(actualShippingCost) < 0.0) {
                    throw IllegalArgumentException("تكلفة الشحن المدفوعة لا يمكن أن تكون سالبة")
                }
                val roundedReturnShipping = actualShippingCost?.let { round2(it) }?.takeIf { it > 0.0 }
                if (roundedReturnShipping != null) {
                    val allAccounts = db.accountDao().getAllAccounts().first()
                    val selectedShippingAcc = if (!shippingExpenseAccountId.isNullOrBlank()) {
                        allAccounts.firstOrNull { it.id == shippingExpenseAccountId.trim() }
                            ?: throw IllegalStateException("الحساب المحدد لدفع تكلفة الشحن غير موجود")
                    } else {
                        allAccounts.firstOrNull { it.isDefault }
                            ?: allAccounts.firstOrNull()
                            ?: throw IllegalStateException("لا يوجد حساب خزينة لتسجيل مصروف تكلفة الشحن.")
                    }
                    val retExpId = "exp_ord_ret_ship_${order.id}"
                    val retShipTxId = "tx_ord_ret_ship_${order.id}"
                    val retTime = System.currentTimeMillis()
                    if (db.expenseDao().getExpenseById(retExpId) == null) {
                        db.expenseDao().insertExpense(
                            ExpenseEntity(
                                id = retExpId,
                                category = "شحن طلبات مرتجعة",
                                amount = roundedReturnShipping,
                                accountId = selectedShippingAcc.id,
                                accountName = selectedShippingAcc.name,
                                notes = "تكلفة شحن طلب مرتجع #${order.orderNumber} (${order.customerName})",
                                userId = actor.id,
                                date = retTime,
                                orderId = order.id
                            )
                        )
                    }
                    if (db.accountDao().getTransactionById(retShipTxId) == null) {
                        db.accountDao().adjustAccountBalance(selectedShippingAcc.id, -roundedReturnShipping)
                        db.accountDao().insertTransaction(
                            FinancialTransactionEntity(
                                id = retShipTxId,
                                accountId = selectedShippingAcc.id,
                                type = TransactionType.EXPENSE.name,
                                amount = roundedReturnShipping,
                                referenceId = order.id,
                                referenceNumber = "ORD-${order.orderNumber}",
                                category = "شحن طلبات مرتجعة",
                                notes = "تكلفة شحن طلب مرتجع #${order.orderNumber}",
                                userId = actor.id,
                                date = retTime
                            )
                        )
                    }
                    updatedActualShippingCost = roundedReturnShipping
                    updatedShippingExpenseId = retExpId
                }
            }
        }

        // When order is marked as DELIVERED, automatically convert to Sale if not already done
        if (newStatus == OrderStatus.DELIVERED && linkedSaleId == null) {
            val deterministicSaleId = "sale_ord_${order.id}"
            val existingDetSale = db.saleDao().getSaleById(deterministicSaleId)
            if (existingDetSale != null) {
                db.orderDao().updateOrder(
                    order.copy(
                        status = OrderStatus.DELIVERED.name,
                        saleId = existingDetSale.id,
                        deliveredAt = order.deliveredAt ?: existingDetSale.createdAt,
                        deliveryAccountId = order.deliveryAccountId ?: existingDetSale.accountId
                    )
                )
                return@withTransaction
            }

            val items = db.orderDao().getItemsForOrderSync(orderId)
            val orderMaterials = db.orderItemMaterialDao().getMaterialsForOrder(orderId)
            val orderMaterialEntitiesByOrderItemId: Map<String, List<OrderItemMaterialEntity>> =
                orderMaterials.groupBy { it.orderItemId }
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
            // Exclude this order's own reservation since it is being converted into an actual sale deduction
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
                materialsPerItem = materialsByOrderItemId,
                excludeOrderId = orderId,
                actor = actor,
                checkPhysicalStock = true,
                contextLabel = "تسليم طلب #${InvoiceNumbering.format(order.orderNumber)}"
            )

            val allAccounts = db.accountDao().getAllAccounts().first()
            val selectedDeliveryAcc = if (!deliveryAccountId.isNullOrBlank()) {
                allAccounts.firstOrNull { it.id == deliveryAccountId.trim() }
                    ?: throw IllegalStateException("الحساب المحدد لاستلام مبلغ الطلب غير موجود")
            } else {
                allAccounts.firstOrNull { it.isDefault } ?: allAccounts.firstOrNull()
            }

            if (actualShippingCost != null && round2(actualShippingCost) < 0.0) {
                throw IllegalArgumentException("تكلفة الشحن الفعلية لا يمكن أن تكون سالبة")
            }
            val roundedActualShipping = actualShippingCost?.let { round2(it) }?.takeIf { it > 0.0 }
            val selectedShippingExpenseAcc = if (roundedActualShipping != null) {
                if (!shippingExpenseAccountId.isNullOrBlank()) {
                    allAccounts.firstOrNull { it.id == shippingExpenseAccountId.trim() }
                        ?: throw IllegalStateException("الحساب المحدد لدفع تكلفة الشحن الفعلية غير موجود")
                } else {
                    selectedDeliveryAcc
                        ?: allAccounts.firstOrNull { it.isDefault }
                        ?: allAccounts.firstOrNull()
                        ?: throw IllegalStateException("لا يوجد حساب خزينة لتسجيل مصروف تكلفة الشحن الفعلية.")
                }
            } else null

            // Order is considered paid if paymentStatus == "PAID" OR paymentMethod != credit.
            // Both "آجل" and "CREDIT" are recorded as customer debt when unpaid.
            // Any previously recorded deposit (depositTxId != null && depositResolution == "") is deducted
            // so treasury never records the same money twice.
            val normalizedPaymentMethod = order.paymentMethod.trim()
            val isCreditMethod = normalizedPaymentMethod == "آجل" ||
                normalizedPaymentMethod.equals("CREDIT", ignoreCase = true)
            val isCredit = isCreditMethod && order.paymentStatus != "PAID"

            val roundedOrderFinal = round2(order.finalAmount)
            val roundedOrderDiscount = round2(order.discount)
            val roundedDeposit = round2(order.depositAmount.coerceAtLeast(0.0)).coerceAtMost(roundedOrderFinal)
            val hasRecordedDeposit = roundedDeposit > 0.0 &&
                !order.depositTxId.isNullOrBlank() &&
                order.depositResolution.isBlank()
            val appliedDeposit = if (hasRecordedDeposit) roundedDeposit else 0.0
            val remainingAfterDeposit = round2((roundedOrderFinal - appliedDeposit).coerceAtLeast(0.0))

            val collectedAtDelivery = if (isCredit) 0.0 else remainingAfterDeposit
            if (collectedAtDelivery > 0.005 && selectedDeliveryAcc == null) {
                throw IllegalStateException("لا يوجد حساب خزينة لاستلام قيمة الطلب المدفوع. يرجى إنشاء حساب خزينة أولاً أو تحويل الطلب إلى آجل.")
            }
            val roundedOrderPaid = if (isCredit) appliedDeposit else roundedOrderFinal
            val roundedOrderRemaining = if (isCredit) remainingAfterDeposit else 0.0
            val effectivePaymentMethod = if (isCredit) "آجل" else order.paymentMethod
            orderPaymentStatus = when {
                roundedOrderRemaining <= 0.005 -> "PAID"
                roundedOrderPaid > 0.005 -> "PARTIAL"
                else -> "UNPAID"
            }

            // Strict customer linking: NEVER match by name for debt.
            // 1) order.customerId first
            // 2) normalized phone (digits + country code) ONLY on a unique match
            val defaultCountryCode = db.storeSettingsDao().getSettings()?.defaultCountryCode
                ?: com.example.util.PhoneNumberFormatter.DEFAULT_COUNTRY_CODE
            var targetCustomerId: String? = null
            if (!order.customerId.isNullOrBlank()) {
                val matchedById = db.customerDao().getCustomerById(order.customerId)
                if (matchedById != null) {
                    targetCustomerId = matchedById.id
                } else if (isCredit) {
                    throw IllegalStateException("العميل المحدد في الطلب غير موجود. يرجى تحديد عميل مسجل قبل تسليم الطلب الآجل.")
                }
            } else {
                val normalizedOrderPhone = com.example.util.PhoneNumberFormatter.normalizeForMatching(
                    rawPhone = order.customerPhone,
                    defaultCountryCode = defaultCountryCode
                )
                if (normalizedOrderPhone.isNotEmpty()) {
                    healUnnormalizedCustomerPhones(defaultCountryCode)
                    val phoneMatches = db.customerDao().findCustomersByNormalizedPhone(normalizedOrderPhone)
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
            val targetCustomerEntity = targetCustomerId?.let { id -> db.customerDao().getCustomerById(id) }

            // Enforce customer credit limit on deferred online order delivery (mirrors POS createSale)
            if (roundedOrderRemaining > 0.0 && targetCustomerEntity != null &&
                targetCustomerEntity.creditLimit > 0.0 &&
                round2(targetCustomerEntity.balance + roundedOrderRemaining) > round2(targetCustomerEntity.creditLimit)
            ) {
                val isUserAdmin = actor.role == UserRole.ADMIN.name
                if (!isUserAdmin) {
                    throw IllegalStateException("تجاوز الحد الائتماني للعميل (${targetCustomerEntity.creditLimit} ج.م)")
                } else {
                    val projectedBalance = round2(targetCustomerEntity.balance + roundedOrderRemaining)
                    creditLimitOverrideDetails =
                        "تجاوز المدير (${actor.fullName}) الحد الائتماني للعميل «${targetCustomerEntity.name}» عند تسليم الطلب #${order.orderNumber} - " +
                        "الحد الائتماني: ${round2(targetCustomerEntity.creditLimit)} ج.م، " +
                        "الرصيد السابق: ${round2(targetCustomerEntity.balance)} ج.م، " +
                        "مبلغ الآجل: $roundedOrderRemaining ج.م، " +
                        "الرصيد بعد الطلب: $projectedBalance ج.م"
                }
            }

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

            val saleCreatedAt = System.currentTimeMillis()
            val localDeviceId = db.syncDao().getStateValue(SyncStateEntity.KEY_DEVICE_ID)
                ?.takeIf { it.isNotBlank() } ?: "local"
            val deliveryHlc = com.example.cloud.HybridLogicalClock(localDeviceId).also { h ->
                h.restore(db.syncDao().getStateValue(SyncStateEntity.KEY_HLC_LAST))
            }.tick().encode()
            db.syncDao().putState(SyncStateEntity(SyncStateEntity.KEY_HLC_LAST, deliveryHlc))
            val computedDueDate = com.example.util.CustomerAccountUtils.computeDueDate(
                createdAt = saleCreatedAt,
                creditDays = targetCustomerEntity?.creditDays ?: 0,
                remainingAmount = roundedOrderRemaining
            )
            val deviceIdx = repo.currentDeviceIndex()
            val nextInv = repo.allocateNextFreeSaleNumber(deviceIdx)
            val sale = SaleEntity(
                id = deterministicSaleId,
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
                accountId = when {
                    collectedAtDelivery > 0.005 -> selectedDeliveryAcc?.id
                    hasRecordedDeposit -> order.depositAccountId
                    else -> null
                },
                createdAt = saleCreatedAt,
                dueDate = computedDueDate,
                notes = "تسليم طلب أونلاين #${order.orderNumber} (${order.source}) - طريقة الدفع: $effectivePaymentMethod" +
                    if (hasRecordedDeposit) " (يشمل عربون مسبق $appliedDeposit ج.م)" else "",
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "مسؤول المبيعات"
            )
            val insertedOrderSaleRow = db.saleDao().insertSaleIgnore(sale)
            if (insertedOrderSaleRow == -1L) {
                throw IllegalStateException("تعذر حفظ فاتورة الطلب بسبب تضارب رقم الفاتورة، يرجى المحاولة مرة أخرى")
            }
            db.syncDao().putState(
                SyncStateEntity(
                    key = "${com.example.cloud.SyncLocalApplier.ORIGIN_META_PREFIX}${com.example.cloud.SyncTableRegistry.TABLE_SALES}:$deterministicSaleId",
                    value = "$deliveryHlc|$localDeviceId"
                )
            )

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
                            val consumed = com.example.util.UnitPolicy.roundQty(r.quantityPerUnit * item.quantity)
                            db.productDao().adjustStock(r.materialId, -consumed)
                            val updatedMat = db.productDao().getProductById(r.materialId)
                            val remStock = com.example.util.UnitPolicy.roundQty(updatedMat?.currentStock ?: 0.0)
                            db.stockMovementDao().insertMovement(
                                StockMovementEntity(
                                    id = "sm_ord_${order.id}_${item.id}_${r.id}",
                                    productId = r.materialId,
                                    productName = r.materialName,
                                    type = StockMovementType.SALE.name,
                                    quantityChange = -consumed,
                                    remainingStockAfter = remStock,
                                    referenceId = sale.id,
                                    referenceNumber = "ORD-${order.orderNumber}",
                                    notes = "استهلاك مواد تنفيذ لطلب #${order.orderNumber}",
                                    userId = currentUser?.id ?: "",
                                    date = saleCreatedAt
                                )
                            )
                            val matUnitCost = updatedMat?.buyPrice ?: 0.0
                            val c = calcLineGross(matUnitCost, consumed)
                            recipeCost = round2(recipeCost + c)
                            materialsToInsert.add(
                                SaleItemMaterialEntity(
                                    id = "sim_ord_${order.id}_${item.id}_${r.id}",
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
                        val deductQty = com.example.util.UnitPolicy.roundQty(item.quantity)
                        db.productDao().adjustStock(item.productId, -deductQty)
                        val updated = db.productDao().getProductById(item.productId)
                        db.stockMovementDao().insertMovement(
                            StockMovementEntity(
                                id = "sm_ord_${order.id}_${item.id}",
                                productId = item.productId,
                                productName = item.productName,
                                type = StockMovementType.SALE.name,
                                quantityChange = -deductQty,
                                remainingStockAfter = com.example.util.UnitPolicy.roundQty(updated?.currentStock ?: 0.0),
                                referenceId = sale.id,
                                referenceNumber = "ORD-${order.orderNumber}",
                                notes = "تسليم طلب #${order.orderNumber}",
                                userId = currentUser?.id ?: "",
                                date = saleCreatedAt
                            )
                        )
                    }
                    ItemType.MATERIAL.name -> {
                        val deductQty = com.example.util.UnitPolicy.roundQty(item.quantity)
                        db.productDao().adjustStock(item.productId, -deductQty)
                        val updated = db.productDao().getProductById(item.productId)
                        db.stockMovementDao().insertMovement(
                            StockMovementEntity(
                                id = "sm_ord_${order.id}_${item.id}",
                                productId = item.productId,
                                productName = item.productName,
                                type = StockMovementType.SALE.name,
                                quantityChange = -deductQty,
                                remainingStockAfter = com.example.util.UnitPolicy.roundQty(updated?.currentStock ?: 0.0),
                                referenceId = sale.id,
                                referenceNumber = "ORD-${order.orderNumber}",
                                notes = "تسليم طلب #${order.orderNumber}",
                                userId = currentUser?.id ?: "",
                                date = saleCreatedAt
                            )
                        )
                        unitCost = updated?.buyPrice ?: item.buyCost ?: prod?.buyPrice ?: 0.0
                    }
                    ItemType.CUSTOM_JOB.name -> {
                        val specified = orderMaterialEntitiesByOrderItemId[item.id] ?: emptyList()
                        var totalMaterialCost = 0.0
                        for (mat in specified) {
                            val consumed = com.example.util.UnitPolicy.roundQty(mat.quantity)
                            db.productDao().adjustStock(mat.materialId, -consumed)
                            val updatedMat = db.productDao().getProductById(mat.materialId)
                            val remStock = com.example.util.UnitPolicy.roundQty(updatedMat?.currentStock ?: 0.0)
                            db.stockMovementDao().insertMovement(
                                StockMovementEntity(
                                    id = "sm_ord_${order.id}_${item.id}_${mat.id}",
                                    productId = mat.materialId,
                                    productName = mat.materialName,
                                    type = StockMovementType.SALE.name,
                                    quantityChange = -consumed,
                                    remainingStockAfter = remStock,
                                    referenceId = sale.id,
                                    referenceNumber = "ORD-${order.orderNumber}",
                                    notes = "استهلاك خامات لشغل مخصص: ${item.productName} (طلب #${order.orderNumber})",
                                    userId = currentUser?.id ?: "",
                                    date = saleCreatedAt
                                )
                            )
                            val matUnitCost = if (mat.unitCost > 0) mat.unitCost else (updatedMat?.buyPrice ?: 0.0)
                            val cost = calcLineGross(matUnitCost, consumed)
                            totalMaterialCost = round2(totalMaterialCost + cost)
                            materialsToInsert.add(
                                SaleItemMaterialEntity(
                                    id = "sim_ord_${order.id}_${item.id}_${mat.id}",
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
                    notes = item.notes,
                    priceTier = com.example.data.model.PriceTier.normalize(item.priceTier)
                )
            }
            db.saleDao().insertSaleItems(saleItems)
            if (materialsToInsert.isNotEmpty()) {
                db.saleItemMaterialDao().insertMaterials(materialsToInsert)
            }

            if (collectedAtDelivery > 0.005 && selectedDeliveryAcc != null) {
                val deliveryTxId = "tx_ord_del_${order.id}"
                if (db.accountDao().getTransactionById(deliveryTxId) == null) {
                    db.accountDao().adjustAccountBalance(selectedDeliveryAcc.id, collectedAtDelivery)
                    db.accountDao().insertTransaction(
                        FinancialTransactionEntity(
                            id = deliveryTxId,
                            accountId = selectedDeliveryAcc.id,
                            type = TransactionType.SALE_PAYMENT.name,
                            amount = collectedAtDelivery,
                            referenceId = sale.id,
                            referenceNumber = "ORD-${order.orderNumber}",
                            category = "مبيعات أونلاين",
                            paymentMethod = effectivePaymentMethod.trim().ifBlank { "نقدي" },
                            notes = if (hasRecordedDeposit) {
                                "تحصيل المتبقي بعد خصم عربون ($appliedDeposit ج.م) لطلب مسلم #${order.orderNumber} (${selectedDeliveryAcc.name})"
                            } else {
                                "تحصيل طلب مسلم #${order.orderNumber} ($effectivePaymentMethod - ${selectedDeliveryAcc.name})"
                            },
                            userId = currentUser?.id ?: "",
                            date = saleCreatedAt
                        )
                    )
                    db.syncDao().putState(
                        SyncStateEntity(
                            key = "${com.example.cloud.SyncLocalApplier.ORIGIN_META_PREFIX}${com.example.cloud.SyncTableRegistry.TABLE_FINANCIAL_TRANSACTIONS}:$deliveryTxId",
                            value = "$deliveryHlc|$localDeviceId"
                        )
                    )
                }
                updatedDeliveryAccountId = selectedDeliveryAcc.id
            }

            if (hasRecordedDeposit) {
                updatedDepositResolution = "APPLIED"
            }

            // Record optional actual shipping cost as an Expense linked directly to this order
            if (roundedActualShipping != null && roundedActualShipping > 0.0 &&
                selectedShippingExpenseAcc != null && order.shippingExpenseId.isNullOrBlank()
            ) {
                val expId = "exp_ord_ship_${order.id}"
                val shipTxId = "tx_ord_ship_${order.id}"
                if (db.expenseDao().getExpenseById(expId) == null) {
                    db.expenseDao().insertExpense(
                        ExpenseEntity(
                            id = expId,
                            category = "شحن طلبات",
                            amount = roundedActualShipping,
                            accountId = selectedShippingExpenseAcc.id,
                            accountName = selectedShippingExpenseAcc.name,
                            notes = "تكلفة شحن فعلية للطلب #${order.orderNumber} (${order.customerName})",
                            userId = actor.id,
                            date = saleCreatedAt,
                            orderId = order.id
                        )
                    )
                    db.syncDao().putState(
                        SyncStateEntity(
                            key = "${com.example.cloud.SyncLocalApplier.ORIGIN_META_PREFIX}${com.example.cloud.SyncTableRegistry.TABLE_EXPENSES}:$expId",
                            value = "$deliveryHlc|$localDeviceId"
                        )
                    )
                }
                if (db.accountDao().getTransactionById(shipTxId) == null) {
                    db.accountDao().adjustAccountBalance(selectedShippingExpenseAcc.id, -roundedActualShipping)
                    db.accountDao().insertTransaction(
                        FinancialTransactionEntity(
                            id = shipTxId,
                            accountId = selectedShippingExpenseAcc.id,
                            type = TransactionType.EXPENSE.name,
                            amount = roundedActualShipping,
                            referenceId = order.id,
                            referenceNumber = "ORD-${order.orderNumber}",
                            category = "شحن طلبات",
                            notes = "تكلفة شحن فعلية للطلب #${order.orderNumber}",
                            userId = actor.id,
                            date = saleCreatedAt
                        )
                    )
                    db.syncDao().putState(
                        SyncStateEntity(
                            key = "${com.example.cloud.SyncLocalApplier.ORIGIN_META_PREFIX}${com.example.cloud.SyncTableRegistry.TABLE_FINANCIAL_TRANSACTIONS}:$shipTxId",
                            value = "$deliveryHlc|$localDeviceId"
                        )
                    )
                }
                updatedActualShippingCost = roundedActualShipping
                updatedShippingExpenseId = expId
            }

            // If customer exists and remaining > 0, post Customer Debt into Customer Ledger
            if (targetCustomerId != null && roundedOrderRemaining > 0) {
                val clId = "cl_ord_del_${order.id}"
                val existingCl = db.customerLedgerDao().getLedgerForCustomerSync(targetCustomerId).any { it.id == clId }
                if (!existingCl) {
                    repo.postCustomerEntry(
                        customerId = targetCustomerId,
                        type = CustomerLedgerType.SALE.name,
                        debit = roundedOrderRemaining,
                        credit = 0.0,
                        refId = sale.id,
                        refNumber = "INV-$nextInv",
                        userId = currentUser?.id ?: "",
                        notes = if (hasRecordedDeposit) {
                            "فاتورة بيع لطلب آجل #${order.orderNumber} (بعد خصم عربون $appliedDeposit ج.م)"
                        } else {
                            "فاتورة بيع لطلب آجل #${order.orderNumber}"
                        },
                        date = saleCreatedAt,
                        id = clId
                    )
                    db.syncDao().putState(
                        SyncStateEntity(
                            key = "${com.example.cloud.SyncLocalApplier.ORIGIN_META_PREFIX}${com.example.cloud.SyncTableRegistry.TABLE_CUSTOMER_LEDGER}:$clId",
                            value = "$deliveryHlc|$localDeviceId"
                        )
                    )
                }
            }

            linkedSaleId = sale.id
        }

        val effectiveDeliveredAt = if (newStatus == OrderStatus.DELIVERED && linkedSaleId != null) {
            db.saleDao().getSaleById(linkedSaleId)?.createdAt ?: System.currentTimeMillis()
        } else {
            order.deliveredAt
        }

        val updatedOrder = order.copy(
            customerId = resolvedCustomerId,
            status = newStatus.name,
            paymentStatus = orderPaymentStatus,
            saleId = linkedSaleId,
            deliveredAt = effectiveDeliveredAt,
            updatedAt = if (newStatus == OrderStatus.RETURNED) {
                maxOf(order.updatedAt + 1L, System.currentTimeMillis())
            } else {
                order.updatedAt
            },
            depositResolution = updatedDepositResolution,
            actualShippingCost = updatedActualShippingCost,
            shippingExpenseId = updatedShippingExpenseId,
            deliveryAccountId = updatedDeliveryAccountId
        )
        db.orderDao().updateOrder(updatedOrder)
        val shipAuditNote = if ((newStatus == OrderStatus.DELIVERED || newStatus == OrderStatus.RETURNED) &&
            updatedActualShippingCost != null && updatedActualShippingCost > 0.0
        ) {
            if (newStatus == OrderStatus.RETURNED) " • مصروف شحن مرتجع: $updatedActualShippingCost ج.م"
            else " • مصروف شحن فعلي: $updatedActualShippingCost ج.م"
        } else ""
        val depAuditNote = when (updatedDepositResolution) {
            "APPLIED" -> if (order.depositResolution.isBlank()) " • تم خصم العربون (${round2(order.depositAmount)} ج.م)" else ""
            "REFUNDED" -> if (order.depositResolution.isBlank()) " • تم رد العربون نقداً (${round2(order.depositAmount)} ج.م)" else ""
            "CREDITED" -> if (order.depositResolution.isBlank()) " • تم تحويل العربون لرصيد العميل (${round2(order.depositAmount)} ج.م)" else ""
            else -> ""
        }
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = currentUser?.id ?: "",
                userName = currentUser?.fullName ?: "النظام",
                action = "تحديث حالة طلب",
                details = "طلب #${order.orderNumber} أصبحت حالته: ${newStatus.name}$depAuditNote$shipAuditNote"
            )
        )
        creditLimitOverrideDetails?.let { overrideMsg ->
            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = actor.id,
                    userName = actor.fullName,
                    action = "تجاوز الحد الائتماني",
                    details = overrideMsg
                )
            )
        }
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

    /**
     * يسجّل قيد تصحيح حتمي (موحّد المعرّف) لعكس رد العربون النقدي أو تحويله إلى رصيد عميل
     * عندما يفوز حدث التسليم (لوجود فاتورة فعلية) على حدث إلغاء متزامن من جهاز آخر.
     * متاح للمدير فقط ولا يحذف أي حركة أصلية.
     */
    suspend fun recordOrderCancelDeliverCorrection(
        orderId: String,
        currentUser: UserEntity?
    ): String = db.withTransaction {
        val actor = repo.requireAuthorizedActor(
            currentUser,
            Permissions.ORDERS_MANAGE,
            "تسجيل قيد تصحيح لتعارض إلغاء وتسليم طلب"
        )
        if (actor.role != UserRole.ADMIN.name) {
            throw SecurityException("تسجيل قيد التصحيح متاح للمدير فقط")
        }
        val order = db.orderDao().getOrderById(orderId)
            ?: throw IllegalStateException("الطلب غير موجود")
        val orderNumLabel = com.example.util.InvoiceNumbering.format(order.orderNumber)
        val refundTx = db.accountDao().getTransactionById("tx_ord_dep_ref_$orderId")
        val creditEntry = db.customerLedgerDao()
            .getEntriesByRefNumber("ORD-${order.orderNumber}")
            .firstOrNull { it.id == "cl_ord_dep_cr_$orderId" }
            ?: order.customerId?.takeIf { it.isNotBlank() }?.let { cid ->
                db.customerLedgerDao().getLedgerForCustomerSync(cid)
                    .firstOrNull { it.id == "cl_ord_dep_cr_$orderId" }
            }

        val actionsTaken = mutableListOf<String>()

        if (refundTx != null) {
            val corrTxId = "tx_ord_dep_ref_corr_$orderId"
            val corrAmount = round2(refundTx.amount)
            if (corrAmount > 0.0 && db.accountDao().getTransactionById(corrTxId) == null) {
                db.accountDao().adjustAccountBalance(refundTx.accountId, corrAmount)
                db.accountDao().insertTransaction(
                    FinancialTransactionEntity(
                        id = corrTxId,
                        accountId = refundTx.accountId,
                        type = TransactionType.ADJUSTMENT.name,
                        amount = corrAmount,
                        referenceId = order.id,
                        referenceNumber = "CORR-ORD-${order.orderNumber}",
                        category = "تصحيح تعارض إلغاء وتسليم",
                        paymentMethod = "تصحيح",
                        notes = "قيد تصحيح لعكس رد عربون طلب #$orderNumLabel بعد اعتماد التسليم",
                        userId = actor.id
                    )
                )
                val accName = db.accountDao().getAccountById(refundTx.accountId)?.name ?: refundTx.accountId
                actionsTaken.add("إعادة مبلغ ${com.example.util.IntegrityChecker.formatNum(corrAmount, false)} ج.م إلى حساب «$accName»")
            }
        }

        if (creditEntry != null) {
            val corrClId = "cl_ord_dep_cr_corr_$orderId"
            val corrAmount = round2(creditEntry.credit)
            val alreadyExists = db.customerLedgerDao()
                .getLedgerForCustomerSync(creditEntry.customerId)
                .any { it.id == corrClId }
            if (corrAmount > 0.0 && !alreadyExists) {
                repo.postCustomerEntry(
                    customerId = creditEntry.customerId,
                    type = CustomerLedgerType.ADJUSTMENT.name,
                    debit = corrAmount,
                    credit = 0.0,
                    refId = order.id,
                    refNumber = "CORR-ORD-${order.orderNumber}",
                    userId = actor.id,
                    notes = "قيد تصحيح لعكس تحويل عربون طلب #$orderNumLabel إلى رصيد بعد اعتماد التسليم",
                    id = corrClId
                )
                actionsTaken.add("عكس رصيد عميل بقيمة ${com.example.util.IntegrityChecker.formatNum(corrAmount, false)} ج.م")
            }
        }

        val conflictId = "${SyncConflictEntity.TYPE_ORDER_CANCEL_DELIVER_CONFLICT}:$orderId"
        db.syncDao().resolveConflict(conflictId)

        val summary = if (actionsTaken.isNotEmpty()) {
            "تم تسجيل قيد تصحيح للطلب #$orderNumLabel: ${actionsTaken.joinToString(" • ")}"
        } else {
            "تمت مراجعة تعارض الطلب #$orderNumLabel (لا يوجد قيد تصحيح جديد مطلوب)"
        }

        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = actor.id,
                userName = actor.fullName,
                action = "تصحيح تعارض إلغاء وتسليم طلب",
                details = summary
            )
        )
        summary
    }

    /**
     * يحسم تعارض رد العربون المزدوج (رد نقدي + تحويل رصيد عميل لنفس الطلب من جهازين مختلفين).
     * يختار المدير أيهما يبقى، ويُسجَّل قيد عكسي حتمي للثاني دون حذف أي حركة أصلية.
     */
    suspend fun resolveDoubleDepositRefundConflict(
        orderId: String,
        keepRefundCash: Boolean,
        currentUser: UserEntity?
    ): String = db.withTransaction {
        val actor = repo.requireAuthorizedActor(
            currentUser,
            Permissions.ORDERS_MANAGE,
            "تسوية تعارض رد عربون مزدوج"
        )
        if (actor.role != UserRole.ADMIN.name) {
            throw SecurityException("تسوية تعارض رد العربون المزدوج متاحة للمدير فقط")
        }
        val order = db.orderDao().getOrderById(orderId)
            ?: throw IllegalStateException("الطلب غير موجود")
        val orderNumLabel = com.example.util.InvoiceNumbering.format(order.orderNumber)
        val refundTx = db.accountDao().getTransactionById("tx_ord_dep_ref_$orderId")
            ?: throw IllegalStateException("لم يتم العثور على حركة الرد النقدي للعربون")
        val creditEntry = db.customerLedgerDao()
            .getEntriesByRefNumber("ORD-${order.orderNumber}")
            .firstOrNull { it.id == "cl_ord_dep_cr_$orderId" }
            ?: order.customerId?.takeIf { it.isNotBlank() }?.let { cid ->
                db.customerLedgerDao().getLedgerForCustomerSync(cid)
                    .firstOrNull { it.id == "cl_ord_dep_cr_$orderId" }
            }
            ?: throw IllegalStateException("لم يتم العثور على قيد تحويل العربون إلى رصيد عميل")

        val corrTxId = "tx_ord_dep_ref_corr_$orderId"
        val corrClId = "cl_ord_dep_cr_corr_$orderId"
        val existingTxCorr = db.accountDao().getTransactionById(corrTxId) != null
        val existingClCorr = db.customerLedgerDao()
            .getLedgerForCustomerSync(creditEntry.customerId)
            .any { it.id == corrClId }

        if (existingTxCorr || existingClCorr) {
            db.syncDao().resolveConflict("${SyncConflictEntity.TYPE_ORDER_DOUBLE_DEPOSIT_REFUND}:$orderId")
            return@withTransaction "تم تسجيل قيد تصحيح مسبقاً للطلب #$orderNumLabel"
        }

        val summary: String
        if (keepRefundCash) {
            val corrAmount = round2(creditEntry.credit)
            if (corrAmount > 0.0) {
                repo.postCustomerEntry(
                    customerId = creditEntry.customerId,
                    type = CustomerLedgerType.ADJUSTMENT.name,
                    debit = corrAmount,
                    credit = 0.0,
                    refId = order.id,
                    refNumber = "CORR-DEP-ORD-${order.orderNumber}",
                    userId = actor.id,
                    notes = "قيد عكسي لإلغاء تحويل عربون طلب #$orderNumLabel إلى رصيد (تم الإبقاء على الرد النقدي)",
                    id = corrClId
                )
            }
            if (order.status != OrderStatus.DELIVERED.name) {
                db.orderDao().updateOrder(
                    order.copy(
                        depositResolution = "REFUNDED",
                        paymentStatus = "REFUNDED",
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }
            val amtText = com.example.util.IntegrityChecker.formatNum(corrAmount, false)
            summary = "تم الإبقاء على الرد النقدي للطلب #$orderNumLabel وعكس رصيد العميل بقيمة $amtText ج.م"
        } else {
            val corrAmount = round2(refundTx.amount)
            if (corrAmount > 0.0) {
                db.accountDao().adjustAccountBalance(refundTx.accountId, corrAmount)
                db.accountDao().insertTransaction(
                    FinancialTransactionEntity(
                        id = corrTxId,
                        accountId = refundTx.accountId,
                        type = TransactionType.ADJUSTMENT.name,
                        amount = corrAmount,
                        referenceId = order.id,
                        referenceNumber = "CORR-DEP-ORD-${order.orderNumber}",
                        category = "تصحيح رد عربون مزدوج",
                        paymentMethod = "تصحيح",
                        notes = "قيد عكسي لإلغاء رد العربون النقدي للطلب #$orderNumLabel (تم الإبقاء على رصيد العميل)",
                        userId = actor.id
                    )
                )
            }
            if (order.status != OrderStatus.DELIVERED.name) {
                db.orderDao().updateOrder(
                    order.copy(
                        depositResolution = "CREDITED",
                        paymentStatus = "CREDITED",
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }
            val accName = db.accountDao().getAccountById(refundTx.accountId)?.name ?: refundTx.accountId
            val amtText = com.example.util.IntegrityChecker.formatNum(corrAmount, false)
            summary = "تم الإبقاء على رصيد العميل للطلب #$orderNumLabel وإعادة $amtText ج.م إلى حساب «$accName»"
        }

        db.syncDao().resolveConflict("${SyncConflictEntity.TYPE_ORDER_DOUBLE_DEPOSIT_REFUND}:$orderId")
        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = actor.id,
                userName = actor.fullName,
                action = "تسوية تعارض رد عربون مزدوج",
                details = summary
            )
        )
        summary
    }

    /**
     * تصحيح القيود العكسية الخاطئة (`_rev_`) التي نتجت عن الانضمام من لقطة قديمة بدون `originHlc`.
     * لا يحذف أي حركة أو قيد — يسجل قيود تصحيح حتمية (`_rev_corr_`) تعيد الأرصدة والمصروفات لوضعها الصحيح.
     */
    suspend fun correctFalseDuplicateDeliveryReversals(
        orderId: String,
        currentUser: UserEntity?
    ): String = db.withTransaction {
        val actor = repo.requireAuthorizedActor(
            currentUser,
            Permissions.ORDERS_MANAGE,
            "تصحيح قيود عكسية خاطئة لتسليم طلب"
        )
        if (actor.role != UserRole.ADMIN.name) {
            throw SecurityException("تصحيح القيود العكسية الخاطئة متاح للمدير فقط")
        }
        val order = db.orderDao().getOrderById(orderId)
        val orderNumLabel = order?.orderNumber?.let { com.example.util.InvoiceNumbering.format(it) } ?: orderId
        val refNum = order?.let { "CORR-REV-ORD-${it.orderNumber}" } ?: "CORR-REV-$orderId"

        val hasDupMeta = !db.syncDao().getStateValue("dup_ord_del_meta:$orderId").isNullOrBlank()
        val deliveredDevices = db.syncDao()
            .getEventsForTarget(orderId, SyncEventEntity.TYPE_ORDER_STATUS)
            .filter { ev ->
                runCatching { org.json.JSONObject(ev.payloadJson).optString("status") }.getOrNull() == OrderStatus.DELIVERED.name
            }
            .mapNotNull { it.deviceId?.takeIf { d -> d.isNotBlank() } }
            .toSet()
        if (hasDupMeta || deliveredDevices.size > 1) {
            throw IllegalStateException("يوجد دليل فعلي على تسليم مكرر للطلب #$orderNumLabel — لا يمكن إلغاء القيود العكسية تلقائياً")
        }

        val notes = mutableListOf<String>()

        // 1) Reverse false tx_ord_del_rev_ (which had -amt) with +amt
        val delTxRev = db.accountDao().getTransactionById("tx_ord_del_rev_$orderId")
        val delTxCorrId = "tx_ord_del_rev_corr_$orderId"
        if (delTxRev != null && db.accountDao().getTransactionById(delTxCorrId) == null) {
            val corrAmt = round2(-delTxRev.amount)
            if (kotlin.math.abs(corrAmt) > 0.0) {
                db.accountDao().adjustAccountBalance(delTxRev.accountId, corrAmt)
                db.accountDao().insertTransaction(
                    FinancialTransactionEntity(
                        id = delTxCorrId,
                        accountId = delTxRev.accountId,
                        type = TransactionType.ADJUSTMENT.name,
                        amount = corrAmt,
                        referenceId = delTxRev.referenceId ?: orderId,
                        referenceNumber = refNum,
                        category = "تصحيح قيد عكسي خاطئ",
                        paymentMethod = "تصحيح",
                        notes = "تصحيح عكس تحصيل خاطئ للطلب #$orderNumLabel (انضمام من لقطة بدون originHlc)",
                        userId = actor.id,
                        date = delTxRev.date
                    )
                )
                val accName = db.accountDao().getAccountById(delTxRev.accountId)?.name ?: delTxRev.accountId
                val amtText = com.example.util.IntegrityChecker.formatNum(kotlin.math.abs(corrAmt), false)
                notes.add("إعادة تحصيل $amtText ج.م إلى حساب «$accName»")
            }
        }

        // 2) Reverse false cl_ord_del_rev_ (which had credit = amt) with debit = amt
        val delClRev = db.customerLedgerDao().getAllEntriesSync().firstOrNull { it.id == "cl_ord_del_rev_$orderId" }
        val delClCorrId = "cl_ord_del_rev_corr_$orderId"
        if (delClRev != null && db.customerLedgerDao().getAllEntriesSync().none { it.id == delClCorrId }) {
            val corrAmt = round2(delClRev.credit - delClRev.debit)
            if (corrAmt > 0.0) {
                repo.postCustomerEntry(
                    customerId = delClRev.customerId,
                    type = CustomerLedgerType.ADJUSTMENT.name,
                    debit = corrAmt,
                    credit = 0.0,
                    refId = delClRev.refId ?: orderId,
                    refNumber = refNum,
                    userId = actor.id,
                    notes = "تصحيح عكس مديونية عميل خاطئ للطلب #$orderNumLabel (انضمام من لقطة بدون originHlc)",
                    date = delClRev.date,
                    id = delClCorrId
                )
                val amtText = com.example.util.IntegrityChecker.formatNum(corrAmt, false)
                notes.add("إعادة مديونية العميل $amtText ج.م")
            }
        }

        // 3) Reverse false tx_ord_ship_rev_ (which had +amt) with -amt
        val shipTxRev = db.accountDao().getTransactionById("tx_ord_ship_rev_$orderId")
        val shipTxCorrId = "tx_ord_ship_rev_corr_$orderId"
        if (shipTxRev != null && db.accountDao().getTransactionById(shipTxCorrId) == null) {
            val corrAmt = round2(-shipTxRev.amount)
            if (kotlin.math.abs(corrAmt) > 0.0) {
                db.accountDao().adjustAccountBalance(shipTxRev.accountId, corrAmt)
                db.accountDao().insertTransaction(
                    FinancialTransactionEntity(
                        id = shipTxCorrId,
                        accountId = shipTxRev.accountId,
                        type = TransactionType.ADJUSTMENT.name,
                        amount = corrAmt,
                        referenceId = orderId,
                        referenceNumber = refNum,
                        category = "تصحيح قيد عكسي خاطئ",
                        paymentMethod = "تصحيح",
                        notes = "تصحيح عكس مصروف شحن خاطئ للطلب #$orderNumLabel (انضمام من لقطة بدون originHlc)",
                        userId = actor.id,
                        date = shipTxRev.date
                    )
                )
                val accName = db.accountDao().getAccountById(shipTxRev.accountId)?.name ?: shipTxRev.accountId
                val amtText = com.example.util.IntegrityChecker.formatNum(kotlin.math.abs(corrAmt), false)
                notes.add("إعادة خصم مصروف شحن $amtText ج.م من حساب «$accName»")
            }
        }

        // 4) Reverse false exp_ord_ship_rev_ (which had -amt) with +amt
        val shipExpRev = db.expenseDao().getExpenseById("exp_ord_ship_rev_$orderId")
        val shipExpCorrId = "exp_ord_ship_rev_corr_$orderId"
        if (shipExpRev != null && db.expenseDao().getExpenseById(shipExpCorrId) == null) {
            val corrAmt = round2(-shipExpRev.amount)
            if (kotlin.math.abs(corrAmt) > 0.0) {
                db.expenseDao().insertExpense(
                    ExpenseEntity(
                        id = shipExpCorrId,
                        category = shipExpRev.category,
                        amount = corrAmt,
                        accountId = shipExpRev.accountId,
                        accountName = shipExpRev.accountName,
                        notes = "تصحيح سجل مصروف شحن عكسي خاطئ للطلب #$orderNumLabel (انضمام من لقطة بدون originHlc)",
                        userId = actor.id,
                        date = shipExpRev.date,
                        orderId = orderId
                    )
                )
                if (shipTxRev == null) {
                    val amtText = com.example.util.IntegrityChecker.formatNum(kotlin.math.abs(corrAmt), false)
                    notes.add("إعادة تسجيل مصروف شحن $amtText ج.م")
                }
            }
        }

        db.syncDao().resolveConflict("${SyncConflictEntity.TYPE_FALSE_DUP_DELIVERY_REVERSAL}:$orderId")
        db.syncDao().resolveConflict("${SyncConflictEntity.TYPE_ORDER_DUPLICATE_DELIVERY}:$orderId")

        val summary = if (notes.isNotEmpty()) {
            "تم تصحيح القيود العكسية الخاطئة للطلب #$orderNumLabel: ${notes.joinToString(" • ")}"
        } else {
            "القيود العكسية للطلب #$orderNumLabel مصححة مسبقاً"
        }

        db.auditLogDao().insertLog(
            AuditLogEntity(
                userId = actor.id,
                userName = actor.fullName,
                action = "تصحيح قيود عكسية خاطئة لتسليم طلب",
                details = summary
            )
        )
        summary
    }
}
