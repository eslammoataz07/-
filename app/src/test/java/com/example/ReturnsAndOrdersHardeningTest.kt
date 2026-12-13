package com.example

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.ui.MainViewModel
import com.example.util.*
import com.example.util.invoice.InvoiceDocument
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ReturnsAndOrdersHardeningTest {

    private lateinit var db: AppDatabase
    private lateinit var repo: StoreRepository
    private lateinit var admin: UserEntity
    private lateinit var accMain: AccountEntity

    @Before
    fun setup() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = StoreRepository(db)

        admin = UserEntity(
            id = "u_admin_ret_ord",
            username = "admin_ret_ord",
            fullName = "مدير النظام",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            isActive = true
        )
        db.userDao().insertUser(admin)

        accMain = AccountEntity(
            id = "acc_main_ret_ord",
            name = "الخزينة الرئيسية",
            type = "CASH",
            balance = 5000.0,
            isDefault = true
        )
        repo.insertAccount(accMain, admin)
    }

    @After
    fun tearDown() {
        db.close()
    }

    // =========================================================================
    // ITEM 1: Sale Returns Hardening
    // =========================================================================

    @Test
    fun return_materialItem_restoresStock_andLogsSaleReturnMovement() = runBlocking {
        val material = ProductEntity(
            id = "mat_return_1",
            name = "خامة قماش قطن",
            itemType = ItemType.MATERIAL.name,
            buyPrice = 20.0,
            sellPrice = 40.0,
            currentStock = 50.0,
            unit = "متر"
        )
        db.productDao().insertProduct(material)

        val matSaleId = "sale_mat_ret_1"
        val sale = repo.createSale(
            sale = SaleEntity(
                id = matSaleId,
                customerName = "عميل نقدي",
                totalAmount = 500.0,
                discountAmount = 0.0,
                finalAmount = 500.0,
                paidAmount = 500.0,
                remainingAmount = 0.0,
                paymentMethod = "نقدي",
                accountId = accMain.id
            ),
            items = listOf(
                SaleItemEntity(
                    id = "si_mat_1",
                    saleId = matSaleId,
                    productId = material.id,
                    productName = material.name,
                    itemType = ItemType.MATERIAL.name,
                    unitPrice = 40.0,
                    buyCost = 20.0,
                    quantity = 12.5,
                    subtotal = 500.0
                )
            ),
            currentUser = admin
        )
        assertEquals(37.5, db.productDao().getProductById(material.id)!!.currentStock, 0.001)

        repo.createSaleReturn(
            saleId = sale.id,
            itemsToReturn = listOf(
                ReturnItemEntity(
                    returnId = "",
                    saleItemId = "si_mat_1",
                    productId = material.id,
                    productName = material.name,
                    quantity = 4.5,
                    unitPrice = 40.0,
                    subtotal = 180.0
                )
            ),
            reason = "مرتجع خامة",
            refundAccountId = accMain.id,
            currentUser = admin,
            refundMode = "CASH"
        )

        val matAfter = db.productDao().getProductById(material.id)!!
        assertEquals("MATERIAL stock must be restored on return", 42.0, matAfter.currentStock, 0.001)

        val movements = db.stockMovementDao().getAllMovements().first()
            .filter { it.productId == material.id && it.type == StockMovementType.SALE_RETURN.name }
        assertEquals(1, movements.size)
        assertEquals(4.5, movements.first().quantityChange, 0.001)
        assertEquals(42.0, movements.first().remainingStockAfter, 0.001)
    }

    @Test
    fun return_unknownItemType_isRejected_withZeroMutations() = runBlocking {
        val saleId = "sale_unknown_type_1"
        db.saleDao().insertSale(
            SaleEntity(
                id = saleId,
                invoiceNumber = 1099L,
                customerName = "عميل نقدي",
                totalAmount = 100.0,
                finalAmount = 100.0,
                paidAmount = 100.0,
                remainingAmount = 0.0,
                accountId = accMain.id,
                status = SaleStatus.COMPLETED.name
            )
        )
        db.saleDao().insertSaleItems(
            listOf(
                SaleItemEntity(
                    id = "si_unknown_1",
                    saleId = saleId,
                    productId = "p_unknown",
                    productName = "صنف غريب",
                    itemType = "UNKNOWN_TYPE",
                    unitPrice = 100.0,
                    buyCost = 50.0,
                    quantity = 1.0,
                    subtotal = 100.0
                )
            )
        )

        var thrown: Throwable? = null
        try {
            repo.createSaleReturn(
                saleId = saleId,
                itemsToReturn = listOf(
                    ReturnItemEntity(
                        returnId = "",
                        saleItemId = "si_unknown_1",
                        productId = "p_unknown",
                        productName = "صنف غريب",
                        quantity = 1.0,
                        unitPrice = 100.0,
                        subtotal = 100.0
                    )
                ),
                reason = "اختبار نوع غير معروف",
                refundAccountId = accMain.id,
                currentUser = admin
            )
        } catch (e: IllegalArgumentException) {
            thrown = e
        }

        assertNotNull("Unknown itemType must throw IllegalArgumentException", thrown)
        assertEquals(0, db.returnDao().getReturnsForInvoice(saleId).size)
        assertEquals(5000.0, db.accountDao().getAccountById(accMain.id)!!.balance, 0.0)
        assertEquals(SaleStatus.COMPLETED.name, db.saleDao().getSaleById(saleId)!!.status)
    }

    @Test
    fun return_threeConsecutivePartialReturns_plusFinalReturn_reconcilesExactFinalAmountAndTaxToPenny() = runBlocking {
        val prodA = ProductEntity(
            id = "p_frac_a",
            name = "صنف كسري أ",
            buyPrice = 15.0,
            sellPrice = 33.33,
            currentStock = 20.0
        )
        val prodB = ProductEntity(
            id = "p_frac_b",
            name = "صنف كسري ب",
            buyPrice = 8.0,
            sellPrice = 17.77,
            currentStock = 20.0
        )
        db.productDao().insertProduct(prodA)
        db.productDao().insertProduct(prodB)

        val settings = StoreSettingsEntity(id = 1, showTax = true, defaultTaxPercent = 14.0)
        val totals = SaleTotalsCalculator.calculate(
            lines = listOf(
                SaleLineInput(unitPrice = 33.33, quantity = 3.0), // 99.99
                SaleLineInput(unitPrice = 17.77, quantity = 1.0)  // 17.77
            ),
            invoiceDiscount = 7.13,
            posTaxEnabled = true,
            settings = settings
        )
        // gross = 117.76, netBeforeTax = 110.63, tax = 15.49, finalAmount = 126.12
        assertEquals(117.76, totals.grossAmount, 0.0)
        assertEquals(15.49, totals.taxAmount, 0.0)
        assertEquals(126.12, totals.finalAmount, 0.0)

        val fracSaleId = "sale_frac_ret_1"
        val sale = repo.createSale(
            sale = SaleEntity(
                id = fracSaleId,
                customerName = "عميل نقدي",
                totalAmount = totals.grossAmount,
                discountAmount = totals.totalDiscount,
                taxAmount = totals.taxAmount,
                finalAmount = totals.finalAmount,
                paidAmount = totals.finalAmount,
                remainingAmount = 0.0,
                paymentMethod = "نقدي",
                accountId = accMain.id
            ),
            items = listOf(
                SaleItemEntity(
                    id = "si_frac_a",
                    saleId = fracSaleId,
                    productId = prodA.id,
                    productName = prodA.name,
                    unitPrice = 33.33,
                    buyCost = 15.0,
                    quantity = 3.0,
                    subtotal = 99.99
                ),
                SaleItemEntity(
                    id = "si_frac_b",
                    saleId = fracSaleId,
                    productId = prodB.id,
                    productName = prodB.name,
                    unitPrice = 17.77,
                    buyCost = 8.0,
                    quantity = 1.0,
                    subtotal = 17.77
                )
            ),
            currentUser = admin
        )

        // 3 consecutive partial returns (1 unit of prodA each time)
        repeat(3) { step ->
            repo.createSaleReturn(
                saleId = sale.id,
                itemsToReturn = listOf(
                    ReturnItemEntity(
                        returnId = "",
                        saleItemId = "si_frac_a",
                        productId = prodA.id,
                        productName = prodA.name,
                        quantity = 1.0,
                        unitPrice = 33.33,
                        subtotal = 33.33
                    )
                ),
                reason = "مرتجع جزئي #${step + 1}",
                refundAccountId = accMain.id,
                currentUser = admin,
                refundMode = "CASH"
            )
            val midSale = db.saleDao().getSaleById(sale.id)!!
            assertEquals(SaleStatus.PARTIALLY_RETURNED.name, midSale.status)
            assertTrue(midSale.returnedAmount <= sale.finalAmount)
        }

        // 4th final return (remaining 1 unit of prodB)
        repo.createSaleReturn(
            saleId = sale.id,
            itemsToReturn = listOf(
                ReturnItemEntity(
                    returnId = "",
                    saleItemId = "si_frac_b",
                    productId = prodB.id,
                    productName = prodB.name,
                    quantity = 1.0,
                    unitPrice = 17.77,
                    subtotal = 17.77
                )
            ),
            reason = "مرتجع نهائي مكمل",
            refundAccountId = accMain.id,
            currentUser = admin,
            refundMode = "CASH"
        )

        val finalSale = db.saleDao().getSaleById(sale.id)!!
        val allReturns = db.returnDao().getReturnsForInvoice(sale.id)
        val allReturnItems = db.returnDao().getReturnedItemsForInvoice(sale.id)

        assertEquals(SaleStatus.RETURNED.name, finalSale.status)
        assertEquals(4, allReturns.size)
        // Exact penny reconciliation across all 4 returns
        assertEquals(sale.finalAmount, finalSale.returnedAmount, 0.0)
        assertEquals(sale.finalAmount, sumMoney(allReturns.map { it.totalAmount }), 0.0)
        assertEquals(sale.finalAmount, sumMoney(allReturnItems.map { it.subtotal }), 0.0)
        assertEquals(sale.taxAmount, sumMoney(allReturnItems.map { it.taxPortion }), 0.0)

        // Every individual return header equals sum of its return lines
        for (ret in allReturns) {
            val lines = allReturnItems.filter { it.returnId == ret.id }
            assertEquals(ret.totalAmount, sumMoney(lines.map { it.subtotal }), 0.0)
        }

        // ProfitCalculator reconciles netRevenue and taxLiability to exact 0.00
        val report = ProfitCalculator.calculate(
            periodSales = listOf(finalSale),
            periodSaleItems = db.saleDao().getItemsForSaleSync(sale.id),
            periodReturns = allReturns,
            periodReturnItems = allReturnItems,
            periodExpenses = emptyList(),
            periodIncomes = emptyList(),
            products = listOf(prodA, prodB)
        )
        assertEquals(0.0, report.netRevenue, 0.0)
        assertEquals(0.0, report.taxLiability, 0.0)
        assertEquals(0.0, report.netCogs, 0.0)
    }

    @Test
    fun return_exceedingMaxCap_isRejected_withoutMutations() = runBlocking {
        val prod = ProductEntity(id = "p_cap_1", name = "صنف حد أقصى", buyPrice = 40.0, sellPrice = 100.0, currentStock = 10.0)
        db.productDao().insertProduct(prod)

        val capSaleId = "sale_cap_ret_1"
        val sale = repo.createSale(
            sale = SaleEntity(
                id = capSaleId,
                customerName = "عميل نقدي",
                totalAmount = 200.0,
                finalAmount = 200.0,
                paidAmount = 200.0,
                remainingAmount = 0.0,
                paymentMethod = "نقدي",
                accountId = accMain.id
            ),
            items = listOf(
                SaleItemEntity(
                    id = "si_cap_1",
                    saleId = capSaleId,
                    productId = prod.id,
                    productName = prod.name,
                    unitPrice = 100.0,
                    buyCost = 40.0,
                    quantity = 2.0,
                    subtotal = 200.0
                )
            ),
            currentUser = admin
        )

        // Simulate invoice already having returnedAmount == finalAmount while still PARTIALLY_RETURNED
        db.saleDao().updateSale(sale.copy(returnedAmount = 200.0, status = SaleStatus.PARTIALLY_RETURNED.name))
        val balanceBefore = db.accountDao().getAccountById(accMain.id)!!.balance
        val stockBefore = db.productDao().getProductById(prod.id)!!.currentStock

        var thrown: Throwable? = null
        try {
            repo.createSaleReturn(
                saleId = sale.id,
                itemsToReturn = listOf(
                    ReturnItemEntity(
                        returnId = "",
                        saleItemId = "si_cap_1",
                        productId = prod.id,
                        productName = prod.name,
                        quantity = 1.0,
                        unitPrice = 100.0,
                        subtotal = 100.0
                    )
                ),
                reason = "محاولة تجاوز الحد الأقصى",
                refundAccountId = accMain.id,
                currentUser = admin
            )
        } catch (e: IllegalStateException) {
            thrown = e
        }

        assertNotNull("Exceeding max cap must throw IllegalStateException", thrown)
        assertEquals(0, db.returnDao().getReturnsForInvoice(sale.id).size)
        assertEquals(balanceBefore, db.accountDao().getAccountById(accMain.id)!!.balance, 0.0)
        assertEquals(stockBefore, db.productDao().getProductById(prod.id)!!.currentStock, 0.0)

        // Also test partial cap overflow: remaining refundable = 20.0 while returning 1 unit worth 100.0
        db.saleDao().updateSale(sale.copy(returnedAmount = 180.0, status = SaleStatus.PARTIALLY_RETURNED.name))
        var partialCapThrown: Throwable? = null
        try {
            repo.createSaleReturn(
                saleId = sale.id,
                itemsToReturn = listOf(
                    ReturnItemEntity(
                        returnId = "",
                        saleItemId = "si_cap_1",
                        productId = prod.id,
                        productName = prod.name,
                        quantity = 1.0,
                        unitPrice = 100.0,
                        subtotal = 100.0
                    )
                ),
                reason = "تجاوز المتبقي للاسترجاع",
                refundAccountId = accMain.id,
                currentUser = admin
            )
        } catch (e: IllegalStateException) {
            partialCapThrown = e
        }
        assertNotNull("Calculated refund exceeding remaining refundable must be rejected", partialCapThrown)
        assertEquals(0, db.returnDao().getReturnsForInvoice(sale.id).size)
    }

    @Test
    fun return_cashRefundWithInvalidOrMissingAccount_throwsIllegalStateException_andMakesZeroDbChanges() = runBlocking {
        val prod = ProductEntity(id = "p_acc_guard", name = "صنف فحص الخزينة", buyPrice = 30.0, sellPrice = 80.0, currentStock = 10.0)
        db.productDao().insertProduct(prod)

        val accSaleId = "sale_acc_guard_1"
        val sale = repo.createSale(
            sale = SaleEntity(
                id = accSaleId,
                customerName = "عميل نقدي",
                totalAmount = 80.0,
                finalAmount = 80.0,
                paidAmount = 80.0,
                remainingAmount = 0.0,
                paymentMethod = "نقدي",
                accountId = accMain.id
            ),
            items = listOf(
                SaleItemEntity(
                    id = "si_acc_guard",
                    saleId = accSaleId,
                    productId = prod.id,
                    productName = prod.name,
                    unitPrice = 80.0,
                    buyCost = 30.0,
                    quantity = 1.0,
                    subtotal = 80.0
                )
            ),
            currentUser = admin
        )
        val stockBefore = db.productDao().getProductById(prod.id)!!.currentStock
        val balBefore = db.accountDao().getAccountById(accMain.id)!!.balance
        val txCountBefore = db.accountDao().getAllTransactions().first().size

        // Case A: Non-existent explicit refundAccountId
        var thrownInvalid: Throwable? = null
        try {
            repo.createSaleReturn(
                saleId = sale.id,
                itemsToReturn = listOf(
                    ReturnItemEntity(
                        returnId = "",
                        saleItemId = "si_acc_guard",
                        productId = prod.id,
                        productName = prod.name,
                        quantity = 1.0,
                        unitPrice = 80.0,
                        subtotal = 80.0
                    )
                ),
                reason = "حساب غير موجود",
                refundAccountId = "acc_non_existent_999",
                currentUser = admin,
                refundMode = "CASH"
            )
        } catch (e: IllegalStateException) {
            thrownInvalid = e
        }
        assertNotNull("Invalid refundAccountId must throw IllegalStateException", thrownInvalid)
        assertEquals(0, db.returnDao().getReturnsForInvoice(sale.id).size)
        assertEquals(stockBefore, db.productDao().getProductById(prod.id)!!.currentStock, 0.0)
        assertEquals(balBefore, db.accountDao().getAccountById(accMain.id)!!.balance, 0.0)
        assertEquals(txCountBefore, db.accountDao().getAllTransactions().first().size)
        assertEquals(SaleStatus.COMPLETED.name, db.saleDao().getSaleById(sale.id)!!.status)

        // Case B: No accounts exist in DB at all and refundAccountId is null
        db.accountDao().deleteAllAccounts()
        var thrownNoAccount: Throwable? = null
        try {
            repo.createSaleReturn(
                saleId = sale.id,
                itemsToReturn = listOf(
                    ReturnItemEntity(
                        returnId = "",
                        saleItemId = "si_acc_guard",
                        productId = prod.id,
                        productName = prod.name,
                        quantity = 1.0,
                        unitPrice = 80.0,
                        subtotal = 80.0
                    )
                ),
                reason = "لا يوجد حسابات",
                refundAccountId = null,
                currentUser = admin,
                refundMode = "CASH"
            )
        } catch (e: IllegalStateException) {
            thrownNoAccount = e
        }
        assertNotNull("Missing cash refund account must throw IllegalStateException", thrownNoAccount)
        assertEquals(0, db.returnDao().getReturnsForInvoice(sale.id).size)
        assertEquals(stockBefore, db.productDao().getProductById(prod.id)!!.currentStock, 0.0)
        assertEquals(SaleStatus.COMPLETED.name, db.saleDao().getSaleById(sale.id)!!.status)
    }

    @Test
    fun return_orderWithShipping_fullReturnOnlyPolicy_vs_proportionalPolicy() = runBlocking {
        val prod1 = ProductEntity(id = "p_ship_1", name = "منتج شحن 1", buyPrice = 50.0, sellPrice = 100.0, currentStock = 20.0)
        val prod2 = ProductEntity(id = "p_ship_2", name = "منتج شحن 2", buyPrice = 50.0, sellPrice = 100.0, currentStock = 20.0)
        db.productDao().insertProduct(prod1)
        db.productDao().insertProduct(prod2)

        // --- Test 1: Default policy FULL_RETURN_ONLY ---
        val orderFullOnly = repo.createOrder(
            order = OrderEntity(
                id = "ord_ship_full_only",
                customerName = "عميل شحن 1",
                customerPhone = "01011112222",
                itemsTotal = 200.0,
                shippingCost = 30.0,
                discount = 0.0,
                finalAmount = 230.0,
                paymentMethod = "عند الاستلام",
                status = OrderStatus.NEW.name
            ),
            items = listOf(
                OrderItemEntity(id = "oi_s1", orderId = "ord_ship_full_only", productId = prod1.id, productName = prod1.name, unitPrice = 100.0, quantity = 1.0, subtotal = 100.0),
                OrderItemEntity(id = "oi_s2", orderId = "ord_ship_full_only", productId = prod2.id, productName = prod2.name, unitPrice = 100.0, quantity = 1.0, subtotal = 100.0)
            ),
            currentUser = admin
        )
        repo.updateOrderStatus(orderFullOnly.id, OrderStatus.DELIVERED, admin)
        val saleFullOnlyId = repo.getOrderById(orderFullOnly.id)!!.saleId!!

        // Partial return of item 1 under default FULL_RETURN_ONLY: shipping (30.0) MUST NOT be refunded
        repo.createSaleReturn(
            saleId = saleFullOnlyId,
            itemsToReturn = listOf(
                ReturnItemEntity(returnId = "", saleItemId = "oi_s1", productId = prod1.id, productName = prod1.name, quantity = 1.0, unitPrice = 100.0, subtotal = 100.0)
            ),
            reason = "مرتجع جزئي بدون شحن",
            refundAccountId = accMain.id,
            currentUser = admin,
            refundMode = "CASH"
        )
        val afterPartialFullOnly = db.saleDao().getSaleById(saleFullOnlyId)!!
        assertEquals(100.0, afterPartialFullOnly.returnedAmount, 0.0)
        assertEquals(SaleStatus.PARTIALLY_RETURNED.name, afterPartialFullOnly.status)

        // Final return of item 2 under FULL_RETURN_ONLY: shipping (30.0) IS refunded now -> total = 130.0, cumulative = 230.0
        repo.createSaleReturn(
            saleId = saleFullOnlyId,
            itemsToReturn = listOf(
                ReturnItemEntity(returnId = "", saleItemId = "oi_s2", productId = prod2.id, productName = prod2.name, quantity = 1.0, unitPrice = 100.0, subtotal = 100.0)
            ),
            reason = "إرجاع كامل الفاتورة مع الشحن",
            refundAccountId = accMain.id,
            currentUser = admin,
            refundMode = "CASH"
        )
        val afterCompleteFullOnly = db.saleDao().getSaleById(saleFullOnlyId)!!
        val returnsFullOnly = db.returnDao().getReturnsForInvoice(saleFullOnlyId).sortedBy { it.returnNumber }
        assertEquals(2, returnsFullOnly.size)
        assertEquals(100.0, returnsFullOnly[0].totalAmount, 0.0)
        assertEquals(130.0, returnsFullOnly[1].totalAmount, 0.0)
        assertEquals(230.0, afterCompleteFullOnly.returnedAmount, 0.0)
        assertEquals(SaleStatus.RETURNED.name, afterCompleteFullOnly.status)

        // --- Test 2: Legacy policy PROPORTIONAL ---
        val orderProp = repo.createOrder(
            order = OrderEntity(
                id = "ord_ship_prop",
                customerName = "عميل شحن 2",
                customerPhone = "01033334444",
                itemsTotal = 200.0,
                shippingCost = 30.0,
                discount = 0.0,
                finalAmount = 230.0,
                paymentMethod = "عند الاستلام",
                status = OrderStatus.NEW.name
            ),
            items = listOf(
                OrderItemEntity(id = "oi_p1", orderId = "ord_ship_prop", productId = prod1.id, productName = prod1.name, unitPrice = 100.0, quantity = 1.0, subtotal = 100.0),
                OrderItemEntity(id = "oi_p2", orderId = "ord_ship_prop", productId = prod2.id, productName = prod2.name, unitPrice = 100.0, quantity = 1.0, subtotal = 100.0)
            ),
            currentUser = admin
        )
        repo.updateOrderStatus(orderProp.id, OrderStatus.DELIVERED, admin)
        val salePropId = repo.getOrderById(orderProp.id)!!.saleId!!

        // Partial return of item 1 under PROPORTIONAL: refunds 115.0 (100 + 15 proportional shipping)
        repo.createSaleReturn(
            saleId = salePropId,
            itemsToReturn = listOf(
                ReturnItemEntity(returnId = "", saleItemId = "oi_p1", productId = prod1.id, productName = prod1.name, quantity = 1.0, unitPrice = 100.0, subtotal = 100.0)
            ),
            reason = "مرتجع جزئي نسبي",
            refundAccountId = accMain.id,
            currentUser = admin,
            refundMode = "CASH",
            shippingPolicy = ReturnShippingPolicy.PROPORTIONAL
        )
        val afterPartialProp = db.saleDao().getSaleById(salePropId)!!
        assertEquals(115.0, afterPartialProp.returnedAmount, 0.0)

        // Final return of item 2 under PROPORTIONAL: refunds remaining 115.0 -> cumulative = 230.0
        repo.createSaleReturn(
            saleId = salePropId,
            itemsToReturn = listOf(
                ReturnItemEntity(returnId = "", saleItemId = "oi_p2", productId = prod2.id, productName = prod2.name, quantity = 1.0, unitPrice = 100.0, subtotal = 100.0)
            ),
            reason = "مرتجع مكمل نسبي",
            refundAccountId = accMain.id,
            currentUser = admin,
            refundMode = "CASH",
            shippingPolicy = ReturnShippingPolicy.PROPORTIONAL
        )
        val afterCompleteProp = db.saleDao().getSaleById(salePropId)!!
        assertEquals(230.0, afterCompleteProp.returnedAmount, 0.0)
        assertEquals(SaleStatus.RETURNED.name, afterCompleteProp.status)
    }

    @Test
    fun return_concurrentViewModelCalls_areGuarded_createsSingleReturnOnly() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<MatgariApp>()
        val adminUser = UserEntity(
            id = "u_vm_ret_${UUID.randomUUID()}",
            username = "vm_ret_${UUID.randomUUID()}",
            fullName = "مدير المرتجعات",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            isActive = true
        )
        app.database.userDao().insertUser(adminUser)
        val acc = AccountEntity(
            id = "acc_vm_ret_${UUID.randomUUID()}",
            name = "خزينة اختبار المرتجع",
            type = "CASH",
            balance = 2000.0,
            isDefault = false
        )
        app.repository.insertAccount(acc, adminUser)

        val prod = ProductEntity(
            id = "p_ret_conc_${UUID.randomUUID()}",
            name = "منتج تزامن مرتجع",
            buyPrice = 20.0,
            sellPrice = 50.0,
            currentStock = 10.0
        )
        app.repository.insertProduct(prod, adminUser)

        val concSaleId = "sale_ret_conc_${UUID.randomUUID()}"
        val saleItemId = "si_ret_conc_${UUID.randomUUID()}"
        val sale = app.repository.createSale(
            sale = SaleEntity(
                id = concSaleId,
                customerName = "عميل نقدي",
                totalAmount = 100.0,
                finalAmount = 100.0,
                paidAmount = 100.0,
                remainingAmount = 0.0,
                paymentMethod = "نقدي",
                accountId = acc.id
            ),
            items = listOf(
                SaleItemEntity(
                    id = saleItemId,
                    saleId = concSaleId,
                    productId = prod.id,
                    productName = prod.name,
                    unitPrice = 50.0,
                    buyCost = 20.0,
                    quantity = 2.0,
                    subtotal = 100.0
                )
            ),
            currentUser = adminUser
        )
        val reqItems = listOf(
            ReturnItemEntity(
                returnId = "",
                saleItemId = saleItemId,
                productId = prod.id,
                productName = prod.name,
                quantity = 1.0,
                unitPrice = 50.0,
                subtotal = 50.0
            )
        )

        val vm = MainViewModel(app)
        vm.authManager.setCurrentUserForTesting(adminUser)

        var successCount = 0
        vm.returnSale(sale.id, reqItems, "ضغط مزدوج 1", acc.id, "CASH") { successCount++ }
        assertTrue("isReturnInProgress must be true immediately", vm.isReturnInProgress.value)
        vm.returnSale(sale.id, reqItems, "ضغط مزدوج 2", acc.id, "CASH") { successCount++ }

        val deadline = System.currentTimeMillis() + 5000L
        while ((vm.isReturnInProgress.value || successCount == 0) && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            kotlinx.coroutines.delay(20)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertFalse(vm.isReturnInProgress.value)
        assertEquals(1, successCount)
        assertEquals("Only one return must be persisted for concurrent taps", 1, app.database.returnDao().getReturnsForInvoice(sale.id).size)
        assertEquals(9.0, app.database.productDao().getProductById(prod.id)!!.currentStock, 0.001)
    }

    // =========================================================================
    // ITEM 2: Orders Hardening (Customer Linking, Validation, Idempotency, Totals)
    // =========================================================================

    @Test
    fun orderDelivery_customerLinking_neverMatchesByName_usesCustomerIdOrUniqueNormalizedPhone() = runBlocking {
        val prod = ProductEntity(id = "p_ord_link", name = "منتج ربط", buyPrice = 40.0, sellPrice = 100.0, currentStock = 30.0)
        db.productDao().insertProduct(prod)

        val custA = CustomerEntity(
            id = "cust_link_a",
            name = "محمد أحمد",
            phone = "01012345678",
            balance = 0.0
        )
        db.customerDao().insertCustomer(custA)

        // 1) Legacy unlinked credit order with same NAME, different phone, no customerId -> delivery MUST FAIL (never match by name!)
        val ordByName = OrderEntity(
            id = "ord_link_name_only",
            orderNumber = 2001L,
            customerId = null,
            customerName = "محمد أحمد",
            customerPhone = "01599998888",
            itemsTotal = 100.0,
            finalAmount = 100.0,
            paymentMethod = "آجل",
            paymentStatus = "UNPAID"
        )
        db.orderDao().insertOrder(ordByName)
        db.orderDao().insertOrderItems(
            listOf(OrderItemEntity(id = "oi_ln1", orderId = "ord_link_name_only", productId = prod.id, productName = prod.name, unitPrice = 100.0, quantity = 1.0, subtotal = 100.0))
        )
        var nameMatchErr: Throwable? = null
        try {
            repo.updateOrderStatus(ordByName.id, OrderStatus.DELIVERED, admin)
        } catch (e: IllegalStateException) {
            nameMatchErr = e
        }
        assertNotNull("Credit order with unmatched phone must NEVER match by name and must throw", nameMatchErr)
        assertEquals("Customer A balance must stay 0.0", 0.0, db.customerDao().getCustomerById(custA.id)!!.balance, 0.0)
        assertEquals("No duplicate customer should be created", 1, db.customerDao().getAllCustomers().first().size)

        // 2) Unique normalized phone match (+20 format + spaces/dashes + different name) -> links to custA!
        val ordByNormPhone = repo.createOrder(
            order = OrderEntity(
                id = "ord_link_norm_phone",
                customerId = null,
                customerName = "اسم مختلف للطلب",
                customerPhone = "+20 10-1234-5678",
                itemsTotal = 100.0,
                finalAmount = 100.0,
                paymentMethod = "آجل",
                paymentStatus = "UNPAID"
            ),
            items = listOf(
                OrderItemEntity(id = "oi_ln2", orderId = "ord_link_norm_phone", productId = prod.id, productName = prod.name, unitPrice = 100.0, quantity = 1.0, subtotal = 100.0)
            ),
            currentUser = admin
        )
        repo.updateOrderStatus(ordByNormPhone.id, OrderStatus.DELIVERED, admin)
        val deliveredNorm = repo.getOrderById(ordByNormPhone.id)!!
        val saleNorm = db.saleDao().getSaleById(deliveredNorm.saleId!!)!!
        assertEquals(custA.id, saleNorm.customerId)
        assertEquals(custA.id, deliveredNorm.customerId)
        assertEquals(100.0, db.customerDao().getCustomerById(custA.id)!!.balance, 0.0)
        assertEquals(1, db.customerDao().getAllCustomers().first().size)

        // 3) Arabic numerals normalized phone match ("٠١٠١٢٣٤٥٦٧٨") -> links to custA!
        val ordArabicPhone = repo.createOrder(
            order = OrderEntity(
                id = "ord_link_arabic_phone",
                customerId = null,
                customerName = "طلب بأرقام عربية",
                customerPhone = "٠١٠١٢٣٤٥٦٧٨",
                itemsTotal = 100.0,
                finalAmount = 100.0,
                paymentMethod = "آجل",
                paymentStatus = "UNPAID"
            ),
            items = listOf(
                OrderItemEntity(id = "oi_ln3", orderId = "ord_link_arabic_phone", productId = prod.id, productName = prod.name, unitPrice = 100.0, quantity = 1.0, subtotal = 100.0)
            ),
            currentUser = admin
        )
        repo.updateOrderStatus(ordArabicPhone.id, OrderStatus.DELIVERED, admin)
        assertEquals(200.0, db.customerDao().getCustomerById(custA.id)!!.balance, 0.0)

        // 4) Ambiguous phone (2 customers share same normalized phone) -> MUST THROW clear error!
        val custDup1 = CustomerEntity(id = "cust_dup_1", name = "عميل مكرر 1", phone = "01255556666")
        val custDup2 = CustomerEntity(id = "cust_dup_2", name = "عميل مكرر 2", phone = "+201255556666")
        db.customerDao().insertCustomer(custDup1)
        db.customerDao().insertCustomer(custDup2)

        // Legacy unlinked order with ambiguous phone (2 customers share same normalized phone) -> delivery MUST THROW clear error!
        val ordAmbiguous = OrderEntity(
            id = "ord_link_ambiguous",
            orderNumber = 2004L,
            customerId = null,
            customerName = "عميل مكرر 1",
            customerPhone = "00201255556666",
            itemsTotal = 100.0,
            finalAmount = 100.0,
            paymentMethod = "آجل",
            paymentStatus = "UNPAID"
        )
        db.orderDao().insertOrder(ordAmbiguous)
        db.orderDao().insertOrderItems(
            listOf(OrderItemEntity(id = "oi_ln4", orderId = "ord_link_ambiguous", productId = prod.id, productName = prod.name, unitPrice = 100.0, quantity = 1.0, subtotal = 100.0))
        )
        var ambiguousErr: Throwable? = null
        try {
            repo.updateOrderStatus(ordAmbiguous.id, OrderStatus.DELIVERED, admin)
        } catch (e: IllegalStateException) {
            ambiguousErr = e
        }
        assertNotNull("Multiple customers matching normalized phone must throw IllegalStateException", ambiguousErr)
        assertNull(repo.getOrderById(ordAmbiguous.id)!!.saleId)
        assertEquals(0.0, db.customerDao().getCustomerById(custDup1.id)!!.balance, 0.0)
        assertEquals(0.0, db.customerDao().getCustomerById(custDup2.id)!!.balance, 0.0)

        // 5) Direct order.customerId takes precedence even when phone is shared
        val ordWithExplicitId = repo.createOrder(
            order = OrderEntity(
                id = "ord_link_explicit_id",
                customerId = custDup2.id,
                customerName = custDup2.name,
                customerPhone = custDup2.phone,
                itemsTotal = 100.0,
                finalAmount = 100.0,
                paymentMethod = "آجل",
                paymentStatus = "UNPAID"
            ),
            items = listOf(
                OrderItemEntity(id = "oi_ln5", orderId = "ord_link_explicit_id", productId = prod.id, productName = prod.name, unitPrice = 100.0, quantity = 1.0, subtotal = 100.0)
            ),
            currentUser = admin
        )
        repo.updateOrderStatus(ordWithExplicitId.id, OrderStatus.DELIVERED, admin)
        assertEquals(100.0, db.customerDao().getCustomerById(custDup2.id)!!.balance, 0.0)
        assertEquals(0.0, db.customerDao().getCustomerById(custDup1.id)!!.balance, 0.0)
    }

    @Test
    fun createOrder_validations_andIdempotentOrderId_andConcurrentViewModelGuard() = runBlocking {
        val prod = ProductEntity(id = "p_val_ord", name = "منتج تحقق", buyPrice = 30.0, sellPrice = 100.0, currentStock = 20.0)
        db.productDao().insertProduct(prod)

        fun validItem(orderId: String) = OrderItemEntity(
            id = UUID.randomUUID().toString(),
            orderId = orderId,
            productId = prod.id,
            productName = prod.name,
            unitPrice = 100.0,
            quantity = 2.0,
            subtotal = 200.0
        )

        // 1) Empty items rejected
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                repo.createOrder(
                    OrderEntity(customerName = "عميل", itemsTotal = 0.0, finalAmount = 0.0),
                    emptyList(),
                    admin
                )
            }
        }

        // 2) Quantity <= 0 rejected
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                repo.createOrder(
                    OrderEntity(customerName = "عميل", itemsTotal = 0.0, finalAmount = 0.0),
                    listOf(validItem("o1").copy(quantity = 0.0, subtotal = 0.0)),
                    admin
                )
            }
        }

        // 3) Negative unitPrice rejected
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                repo.createOrder(
                    OrderEntity(customerName = "عميل", itemsTotal = 0.0, finalAmount = 0.0),
                    listOf(validItem("o2").copy(unitPrice = -10.0, subtotal = 0.0)),
                    admin
                )
            }
        }

        // 4) Negative shippingCost rejected
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                repo.createOrder(
                    OrderEntity(customerName = "عميل", itemsTotal = 200.0, shippingCost = -5.0, finalAmount = 195.0),
                    listOf(validItem("o3")),
                    admin
                )
            }
        }

        // 5) Final amount mismatch rejected
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                repo.createOrder(
                    OrderEntity(customerName = "عميل", itemsTotal = 200.0, shippingCost = 20.0, finalAmount = 999.0),
                    listOf(validItem("o4")),
                    admin
                )
            }
        }

        // 6) Unknown paymentMethod rejected
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                repo.createOrder(
                    OrderEntity(customerName = "عميل", itemsTotal = 200.0, finalAmount = 200.0, paymentMethod = "عملة غير معروفة"),
                    listOf(validItem("o5")),
                    admin
                )
            }
        }

        // 7) Duplicate order.id rejected via insertOrderIgnore
        val stableOrderId = "ord_idempotent_123"
        val firstOrder = repo.createOrder(
            OrderEntity(id = stableOrderId, customerName = "عميل متكرر", itemsTotal = 200.0, finalAmount = 200.0, paymentMethod = "عند الاستلام"),
            listOf(validItem(stableOrderId)),
            admin
        )
        assertNotNull(firstOrder)

        var dupErr: Throwable? = null
        try {
            repo.createOrder(
                OrderEntity(id = stableOrderId, customerName = "عميل متكرر", itemsTotal = 200.0, finalAmount = 200.0, paymentMethod = "عند الاستلام"),
                listOf(validItem(stableOrderId)),
                admin
            )
        } catch (e: IllegalStateException) {
            dupErr = e
        }
        assertNotNull("Duplicate orderId must be rejected by insertOrderIgnore", dupErr)
        assertEquals(1, db.orderDao().getAllOrders().first().count { it.id == stableOrderId })

        // 8) Concurrent MainViewModel.createOrder calls guarded by orderCreateMutex
        val app = ApplicationProvider.getApplicationContext<MatgariApp>()
        val adminUser = UserEntity(
            id = "u_vm_ord_${UUID.randomUUID()}",
            username = "vm_ord_${UUID.randomUUID()}",
            fullName = "مدير الطلبات",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            isActive = true
        )
        app.database.userDao().insertUser(adminUser)
        val vmProd = ProductEntity(
            id = "p_vm_ord_${UUID.randomUUID()}",
            name = "منتج طلب متزامن",
            buyPrice = 30.0,
            sellPrice = 100.0,
            currentStock = 20.0
        )
        app.repository.insertProduct(vmProd, adminUser)

        val vm = MainViewModel(app)
        vm.authManager.setCurrentUserForTesting(adminUser)

        val concOrderId = "ord_conc_guard_${UUID.randomUUID()}"
        val concOrder = OrderEntity(
            id = concOrderId,
            customerName = "عميل تزامن",
            itemsTotal = 200.0,
            finalAmount = 200.0,
            paymentMethod = "عند الاستلام"
        )
        val concItems = listOf(
            OrderItemEntity(
                id = UUID.randomUUID().toString(),
                orderId = concOrderId,
                productId = vmProd.id,
                productName = vmProd.name,
                unitPrice = 100.0,
                quantity = 2.0,
                subtotal = 200.0
            )
        )

        var vmSuccessCount = 0
        vm.createOrder(concOrder, concItems) { vmSuccessCount++ }
        assertTrue("isOrderSaving must be true immediately", vm.isOrderSaving.value)
        vm.createOrder(concOrder, concItems) { vmSuccessCount++ }

        val deadline = System.currentTimeMillis() + 5000L
        while ((vm.isOrderSaving.value || vmSuccessCount == 0) && System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            kotlinx.coroutines.delay(20)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertFalse(vm.isOrderSaving.value)
        assertEquals(1, vmSuccessCount)
        assertEquals(1, app.database.orderDao().getAllOrders().first().count { it.id == concOrderId })
    }

    @Test
    fun orderDelivery_toSale_unifiesTotalAmountAndDiscountWithPOS_preservesFinalAmount_andMatchesPrintAndProfitReports() = runBlocking {
        val prod1 = ProductEntity(id = "p_unify_1", name = "منتج توحيد 1", buyPrice = 60.0, sellPrice = 100.0, currentStock = 20.0)
        val prod2 = ProductEntity(id = "p_unify_2", name = "منتج توحيد 2", buyPrice = 25.0, sellPrice = 50.0, currentStock = 20.0)
        db.productDao().insertProduct(prod1)
        db.productDao().insertProduct(prod2)

        // Item 1: 100 * 2 = 200 gross, line discount = 20 -> subtotal = 180
        // Item 2: 50 * 1 = 50 gross, line discount = 5 -> subtotal = 45
        // itemsTotal = 225, order.discount = 10, shippingCost = 35 -> finalAmount = 250
        val order = repo.createOrder(
            order = OrderEntity(
                id = "ord_unify_totals_1",
                customerName = "عميل توحيد",
                customerPhone = "01077778888",
                itemsTotal = 225.0,
                discount = 10.0,
                shippingCost = 35.0,
                finalAmount = 250.0,
                paymentMethod = "عند الاستلام",
                status = OrderStatus.NEW.name
            ),
            items = listOf(
                OrderItemEntity(
                    id = "oi_u1",
                    orderId = "ord_unify_totals_1",
                    productId = prod1.id,
                    productName = prod1.name,
                    unitPrice = 100.0,
                    quantity = 2.0,
                    discount = 20.0,
                    subtotal = 180.0
                ),
                OrderItemEntity(
                    id = "oi_u2",
                    orderId = "ord_unify_totals_1",
                    productId = prod2.id,
                    productName = prod2.name,
                    unitPrice = 50.0,
                    quantity = 1.0,
                    discount = 5.0,
                    subtotal = 45.0
                )
            ),
            currentUser = admin
        )

        repo.updateOrderStatus(order.id, OrderStatus.DELIVERED, admin)

        val delivered = repo.getOrderById(order.id)!!
        val sale = db.saleDao().getSaleById(delivered.saleId!!)!!
        val saleItems = db.saleDao().getItemsForSaleSync(sale.id)

        // POS convention: totalAmount = gross before line discounts (200 + 50 = 250)
        // discountAmount = line discounts (20 + 5) + order discount (10) = 35
        // finalAmount = 250 (UNCHANGED!)
        assertEquals(250.0, sale.totalAmount, 0.0)
        assertEquals(35.0, sale.discountAmount, 0.0)
        assertEquals(250.0, sale.finalAmount, 0.0)
        assertEquals(250.0, sale.paidAmount, 0.0)
        assertEquals(0.0, sale.remainingAmount, 0.0)

        // Printing (InvoiceDocument) reconciles subtotal - discount + shipping == finalAmount
        val doc = InvoiceDocument.fromSale(sale, saleItems)
        assertEquals(250.0, doc.subtotal, 0.0)
        assertEquals(35.0, doc.discount, 0.0)
        assertEquals(35.0, doc.shippingCost, 0.0)
        assertEquals(250.0, doc.finalAmount, 0.0)
        assertEquals(doc.finalAmount, round2(doc.subtotal - doc.discount + doc.taxAmount + doc.shippingCost), 0.0)

        // ProfitCalculator remains 100% consistent
        val report = ProfitCalculator.calculate(
            periodSales = listOf(sale),
            periodSaleItems = saleItems,
            periodReturns = emptyList(),
            periodReturnItems = emptyList(),
            periodExpenses = emptyList(),
            periodIncomes = emptyList(),
            products = listOf(prod1, prod2)
        )
        assertEquals(250.0, report.grossSales, 0.0)
        assertEquals(250.0, report.netRevenue, 0.0)
        // COGS = 2 * 60 + 1 * 25 = 145
        assertEquals(145.0, report.netCogs, 0.0)
        assertEquals(105.0, report.grossProfit, 0.0)
    }
}
