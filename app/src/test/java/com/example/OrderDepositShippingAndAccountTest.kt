package com.example

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.FullSyncCodec
import com.example.cloud.LedgerRecomputer
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.ui.screens.CancelOrderWithDepositDialog
import com.example.ui.screens.OrderDeliverDialog
import com.example.util.IntegrityChecker
import com.example.util.ProfitCalculator
import com.example.util.invoice.defaultCodAmount
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OrderDepositShippingAndAccountTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var db: AppDatabase
    private lateinit var repo: StoreRepository
    private lateinit var admin: UserEntity
    private lateinit var accCash: AccountEntity
    private lateinit var accWallet: AccountEntity
    private lateinit var accBank: AccountEntity
    private lateinit var accShipping: AccountEntity
    private lateinit var product: ProductEntity
    private lateinit var customer: CustomerEntity

    @Before
    fun setup() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = StoreRepository(db)

        admin = UserEntity(
            id = "u_admin_ord_settle",
            username = "admin_ord_settle",
            fullName = "المدير",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            isActive = true
        )
        db.userDao().insertUser(admin)

        accCash = AccountEntity(
            id = "acc_cash",
            name = "الخزينة",
            type = AccountType.CASH_DRAWER.name,
            balance = 1000.0,
            isDefault = true
        )
        accWallet = AccountEntity(
            id = "acc_wallet",
            name = "محفظة فودافون كاش",
            type = AccountType.WALLET.name,
            balance = 500.0,
            isDefault = false
        )
        accBank = AccountEntity(
            id = "acc_bank",
            name = "حساب البنك",
            type = AccountType.BANK.name,
            balance = 2000.0,
            isDefault = false
        )
        accShipping = AccountEntity(
            id = "acc_shipping",
            name = "شركة أرامكس",
            type = AccountType.SHIPPING_COMPANY.name,
            balance = 0.0,
            isDefault = false
        )
        repo.insertAccount(accCash, admin)
        repo.insertAccount(accWallet, admin)
        repo.insertAccount(accBank, admin)
        repo.insertAccount(accShipping, admin)

        product = ProductEntity(
            id = "prod_ord_1",
            name = "منتج اختبار",
            itemType = ItemType.PRODUCT.name,
            buyPrice = 60.0,
            sellPrice = 100.0,
            currentStock = 20.0,
            unit = "قطعة",
            isActive = true
        )
        repo.insertProduct(product, admin)

        customer = CustomerEntity(
            id = "cust_ord_1",
            name = "أحمد عميل",
            phone = "01012345678",
            address = "القاهرة",
            balance = 0.0
        )
        db.customerDao().insertCustomer(customer)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun makeOrderItem(orderId: String, qty: Double = 2.0, price: Double = 100.0) =
        OrderItemEntity(
            id = "oi_${orderId}_1",
            orderId = orderId,
            productId = product.id,
            productName = product.name,
            itemType = ItemType.PRODUCT.name,
            unitPrice = price,
            buyCost = 60.0,
            quantity = qty,
            subtotal = price * qty
        )

    @Test
    fun migration30To31_preservesExistingData_andAddsNewColumns() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "mig_30_31_test.db"
        val dbFile = context.getDatabasePath(dbName)
        if (dbFile.exists()) dbFile.delete()
        File("${dbFile.absolutePath}-wal").delete()
        File("${dbFile.absolutePath}-shm").delete()

        val seedDb = Room.databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .build()
        seedDb.orderDao().insertOrder(
            OrderEntity(
                id = "ord_legacy_30",
                customerName = "عميل قديم",
                customerPhone = "01000000001",
                itemsTotal = 300.0,
                shippingCost = 40.0,
                finalAmount = 340.0,
                paymentMethod = "عند الاستلام",
                paymentStatus = "UNPAID"
            )
        )
        seedDb.expenseDao().insertExpense(
            ExpenseEntity(
                id = "exp_legacy_30",
                category = "إيجار",
                amount = 150.0,
                accountId = "acc_1",
                accountName = "الخزينة",
                notes = "إيجار قديم"
            )
        )
        seedDb.close()

        // Rebuild exact v30 shape for orders & expenses
        android.database.sqlite.SQLiteDatabase.openDatabase(
            dbFile.absolutePath,
            null,
            android.database.sqlite.SQLiteDatabase.OPEN_READWRITE
        ).use { sq ->
            sq.execSQL("DROP TABLE IF EXISTS `orders`")
            sq.execSQL(
                """
                CREATE TABLE `orders` (
                    `id` TEXT NOT NULL PRIMARY KEY,
                    `orderNumber` INTEGER NOT NULL,
                    `customerId` TEXT,
                    `customerName` TEXT NOT NULL,
                    `customerPhone` TEXT NOT NULL,
                    `address` TEXT NOT NULL,
                    `source` TEXT NOT NULL,
                    `status` TEXT NOT NULL,
                    `itemsTotal` REAL NOT NULL,
                    `shippingCost` REAL NOT NULL,
                    `discount` REAL NOT NULL,
                    `finalAmount` REAL NOT NULL,
                    `paymentMethod` TEXT NOT NULL,
                    `paymentStatus` TEXT NOT NULL,
                    `notes` TEXT NOT NULL,
                    `saleId` TEXT,
                    `createdAt` INTEGER NOT NULL,
                    `deliveredAt` INTEGER,
                    `updatedAt` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            sq.execSQL("CREATE INDEX IF NOT EXISTS `index_orders_status_createdAt` ON `orders` (`status`, `createdAt`)")
            sq.execSQL("CREATE INDEX IF NOT EXISTS `index_orders_status_saleId` ON `orders` (`status`, `saleId`)")
            sq.execSQL("CREATE INDEX IF NOT EXISTS `index_orders_createdAt` ON `orders` (`createdAt`)")
            sq.execSQL("CREATE INDEX IF NOT EXISTS `index_orders_orderNumber` ON `orders` (`orderNumber`)")
            sq.execSQL("CREATE INDEX IF NOT EXISTS `index_orders_customerId` ON `orders` (`customerId`)")
            sq.execSQL(
                """
                INSERT INTO `orders`
                (`id`, `orderNumber`, `customerId`, `customerName`, `customerPhone`, `address`, `source`, `status`, `itemsTotal`, `shippingCost`, `discount`, `finalAmount`, `paymentMethod`, `paymentStatus`, `notes`, `saleId`, `createdAt`, `deliveredAt`, `updatedAt`)
                VALUES ('ord_legacy_30', 7, NULL, 'عميل قديم', '01000000001', 'القاهرة', 'WhatsApp', 'NEW', 300.0, 40.0, 0.0, 340.0, 'عند الاستلام', 'UNPAID', '', NULL, 1000, NULL, 1000)
                """.trimIndent()
            )
            sq.execSQL("DROP TABLE IF EXISTS `expenses`")
            sq.execSQL(
                """
                CREATE TABLE `expenses` (
                    `id` TEXT NOT NULL PRIMARY KEY,
                    `category` TEXT NOT NULL,
                    `amount` REAL NOT NULL,
                    `accountId` TEXT NOT NULL,
                    `accountName` TEXT NOT NULL,
                    `notes` TEXT NOT NULL,
                    `receiptUri` TEXT,
                    `userId` TEXT NOT NULL,
                    `date` INTEGER NOT NULL
                )
                """.trimIndent()
            )
            sq.execSQL("CREATE INDEX IF NOT EXISTS `index_expenses_date` ON `expenses` (`date`)")
            sq.execSQL("CREATE INDEX IF NOT EXISTS `index_expenses_category_date` ON `expenses` (`category`, `date`)")
            sq.execSQL(
                """
                INSERT INTO `expenses` (`id`, `category`, `amount`, `accountId`, `accountName`, `notes`, `receiptUri`, `userId`, `date`)
                VALUES ('exp_legacy_30', 'إيجار', 150.0, 'acc_1', 'الخزينة', 'إيجار قديم', NULL, '', 1000)
                """.trimIndent()
            )
            sq.execSQL("PRAGMA user_version = 30")
        }

        val upgraded = Room.databaseBuilder(context, AppDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .addMigrations(AppDatabase.MIGRATION_30_31)
            .build()
        try {
            val ord = upgraded.orderDao().getOrderById("ord_legacy_30")
            assertNotNull(ord)
            assertEquals(340.0, ord!!.finalAmount, 0.001)
            assertEquals(0.0, ord.depositAmount, 0.001)
            assertNull(ord.depositAccountId)
            assertNull(ord.depositTxId)
            assertEquals("", ord.depositResolution)
            assertNull(ord.actualShippingCost)
            assertNull(ord.shippingExpenseId)
            assertNull(ord.deliveryAccountId)

            val exp = upgraded.expenseDao().getExpenseById("exp_legacy_30")
            assertNotNull(exp)
            assertEquals(150.0, exp!!.amount, 0.001)
            assertNull(exp.orderId)
        } finally {
            upgraded.close()
            dbFile.delete()
        }
    }

    @Test
    fun fullSyncCodec_roundTripsNewOrderAndExpenseFields_andHandlesLegacyJson() {
        val ord = OrderEntity(
            id = "ord_codec_1",
            customerId = customer.id,
            customerName = customer.name,
            customerPhone = customer.phone,
            itemsTotal = 200.0,
            shippingCost = 50.0,
            finalAmount = 250.0,
            paymentMethod = "عند الاستلام",
            paymentStatus = "PARTIAL",
            depositAmount = 80.0,
            depositAccountId = accWallet.id,
            depositTxId = "tx_ord_dep_ord_codec_1",
            depositResolution = "APPLIED",
            actualShippingCost = 35.0,
            shippingExpenseId = "exp_ord_ship_ord_codec_1",
            deliveryAccountId = accShipping.id
        )
        val decodedOrd = FullSyncCodec.decodeOrder(FullSyncCodec.encodeOrder(ord))
        assertEquals(80.0, decodedOrd.depositAmount, 0.001)
        assertEquals(accWallet.id, decodedOrd.depositAccountId)
        assertEquals("tx_ord_dep_ord_codec_1", decodedOrd.depositTxId)
        assertEquals("APPLIED", decodedOrd.depositResolution)
        assertEquals(35.0, decodedOrd.actualShippingCost!!, 0.001)
        assertEquals("exp_ord_ship_ord_codec_1", decodedOrd.shippingExpenseId)
        assertEquals(accShipping.id, decodedOrd.deliveryAccountId)

        val legacyOrderJson = FullSyncCodec.encodeOrder(ord).apply {
            remove("depositAmount")
            remove("depositAccountId")
            remove("depositTxId")
            remove("depositResolution")
            remove("actualShippingCost")
            remove("shippingExpenseId")
            remove("deliveryAccountId")
        }
        val decodedLegacy = FullSyncCodec.decodeOrder(legacyOrderJson)
        assertEquals(0.0, decodedLegacy.depositAmount, 0.001)
        assertNull(decodedLegacy.actualShippingCost)
        assertEquals("", decodedLegacy.depositResolution)

        val exp = ExpenseEntity(
            id = "exp_codec_1",
            category = "شحن طلبات",
            amount = 35.0,
            accountId = accShipping.id,
            accountName = accShipping.name,
            notes = "شحن طلب #1",
            orderId = ord.id
        )
        val decodedExp = FullSyncCodec.decodeExpense(FullSyncCodec.encodeExpense(exp))
        assertEquals(ord.id, decodedExp.orderId)
    }

    @Test
    fun depositAndDelivery_shippingCompanyAccount_actualShippingExpense_noDoubleCount_noTax() = runBlocking {
        val orderId = "ord_flow_1"
        val created = repo.createOrder(
            order = OrderEntity(
                id = orderId,
                customerId = customer.id,
                customerName = customer.name,
                customerPhone = customer.phone,
                itemsTotal = 200.0,
                shippingCost = 50.0,
                finalAmount = 250.0,
                paymentMethod = "عند الاستلام",
                paymentStatus = "PARTIAL",
                depositAmount = 80.0,
                depositAccountId = accWallet.id
            ),
            items = listOf(makeOrderItem(orderId, qty = 2.0, price = 100.0)),
            currentUser = admin
        )

        // Deposit recorded immediately in wallet
        assertEquals("tx_ord_dep_$orderId", created.depositTxId)
        assertEquals("PARTIAL", created.paymentStatus)
        assertEquals(580.0, db.accountDao().getAccountById(accWallet.id)!!.balance, 0.001)
        assertEquals(170.0, defaultCodAmount(created), 0.001)

        // Deliver into SHIPPING_COMPANY account with optional actual shipping cost 35.0
        repo.updateOrderStatus(
            orderId = orderId,
            newStatus = OrderStatus.DELIVERED,
            currentUser = admin,
            deliveryAccountId = accShipping.id,
            actualShippingCost = 35.0,
            shippingExpenseAccountId = accCash.id
        )

        // Calling DELIVERED a second time MUST be completely idempotent (no double sale/tx/expense)
        repo.updateOrderStatus(
            orderId = orderId,
            newStatus = OrderStatus.DELIVERED,
            currentUser = admin,
            deliveryAccountId = accShipping.id,
            actualShippingCost = 35.0,
            shippingExpenseAccountId = accCash.id
        )

        val delivered = db.orderDao().getOrderById(orderId)!!
        assertEquals("PAID", delivered.paymentStatus)
        assertEquals("APPLIED", delivered.depositResolution)
        assertEquals(accShipping.id, delivered.deliveryAccountId)
        assertEquals(35.0, delivered.actualShippingCost!!, 0.001)
        assertEquals("exp_ord_ship_$orderId", delivered.shippingExpenseId)

        // Wallet kept only 80 deposit; shipping company got ONLY remaining 170; cash paid 35 shipping expense
        assertEquals(580.0, db.accountDao().getAccountById(accWallet.id)!!.balance, 0.001)
        assertEquals(170.0, db.accountDao().getAccountById(accShipping.id)!!.balance, 0.001)
        assertEquals(965.0, db.accountDao().getAccountById(accCash.id)!!.balance, 0.001)

        // Sale has NO tax, full paidAmount = 250, remaining = 0
        val sale = db.saleDao().getSaleById(delivered.saleId!!)!!
        assertEquals(0.0, sale.taxAmount, 0.001)
        assertEquals(250.0, sale.finalAmount, 0.001)
        assertEquals(250.0, sale.paidAmount, 0.001)
        assertEquals(0.0, sale.remainingAmount, 0.001)

        // Linked shipping expense created once
        val shippingExpense = db.expenseDao().getExpenseById("exp_ord_ship_$orderId")!!
        assertEquals(orderId, shippingExpense.orderId)
        assertEquals(35.0, shippingExpense.amount, 0.001)
        assertEquals(1, db.expenseDao().getAllExpenses().first().size)

        // Profit subtracts shipping expense: Revenue 250 - COGS (2*60=120) = 130 gross - 35 shipping = 95 net
        val report = ProfitCalculator.calculate(
            periodSales = listOf(sale),
            periodSaleItems = db.saleDao().getItemsForSaleSync(sale.id),
            periodReturns = emptyList(),
            periodReturnItems = emptyList(),
            periodExpenses = listOf(shippingExpense),
            periodIncomes = emptyList()
        )
        assertEquals(250.0, report.netRevenue, 0.001)
        assertEquals(120.0, report.netCogs, 0.001)
        assertEquals(130.0, report.grossProfit, 0.001)
        assertEquals(35.0, report.operatingExpenses, 0.001)
        assertEquals(95.0, report.netProfit, 0.001)

        // Integrity check passes cleanly
        val issues = IntegrityChecker(db).checkAll()
        assertTrue("Unexpected integrity issues: $issues", issues.isEmpty())
    }

    @Test
    fun creditOrder_withDeposit_deductsDepositFromCustomerDebt() = runBlocking {
        val orderId = "ord_credit_dep"
        repo.createOrder(
            order = OrderEntity(
                id = orderId,
                customerId = customer.id,
                customerName = customer.name,
                customerPhone = customer.phone,
                itemsTotal = 200.0,
                shippingCost = 0.0,
                finalAmount = 200.0,
                paymentMethod = "آجل",
                paymentStatus = "PARTIAL",
                depositAmount = 60.0,
                depositAccountId = accBank.id
            ),
            items = listOf(makeOrderItem(orderId, qty = 2.0, price = 100.0)),
            currentUser = admin
        )
        assertEquals(2060.0, db.accountDao().getAccountById(accBank.id)!!.balance, 0.001)

        repo.updateOrderStatus(
            orderId = orderId,
            newStatus = OrderStatus.DELIVERED,
            currentUser = admin,
            deliveryAccountId = accCash.id
        )

        val delivered = db.orderDao().getOrderById(orderId)!!
        val sale = db.saleDao().getSaleById(delivered.saleId!!)!!
        assertEquals(60.0, sale.paidAmount, 0.001)
        assertEquals(140.0, sale.remainingAmount, 0.001)
        assertEquals(1000.0, db.accountDao().getAccountById(accCash.id)!!.balance, 0.001)
        assertEquals(140.0, db.customerDao().getCustomerById(customer.id)!!.balance, 0.001)
        assertTrue(IntegrityChecker(db).checkAll().isEmpty())
    }

    @Test
    fun cancelWithDeposit_requiresAction_andSupportsRefundCashAndCustomerCreditWithoutDoubling() = runBlocking {
        // Case 1: REFUND_CASH
        val orderRefund = "ord_cancel_ref"
        repo.createOrder(
            order = OrderEntity(
                id = orderRefund,
                customerId = customer.id,
                customerName = customer.name,
                customerPhone = customer.phone,
                itemsTotal = 200.0,
                finalAmount = 200.0,
                paymentMethod = "عند الاستلام",
                depositAmount = 50.0,
                depositAccountId = accWallet.id
            ),
            items = listOf(makeOrderItem(orderRefund)),
            currentUser = admin
        )
        assertEquals(550.0, db.accountDao().getAccountById(accWallet.id)!!.balance, 0.001)

        // Missing cancelDepositAction must fail
        var failed = false
        try {
            repo.updateOrderStatus(orderRefund, OrderStatus.CANCELLED, admin)
        } catch (_: IllegalStateException) {
            failed = true
        }
        assertTrue("Cancelling an order with unresolved deposit without action must fail", failed)

        repo.updateOrderStatus(
            orderId = orderRefund,
            newStatus = OrderStatus.CANCELLED,
            currentUser = admin,
            cancelDepositAction = OrderDepositCancelAction.REFUND_CASH,
            cancelRefundAccountId = accWallet.id
        )
        // Repeat cancel must NOT refund twice
        repo.updateOrderStatus(
            orderId = orderRefund,
            newStatus = OrderStatus.CANCELLED,
            currentUser = admin,
            cancelDepositAction = OrderDepositCancelAction.REFUND_CASH,
            cancelRefundAccountId = accWallet.id
        )
        assertEquals(500.0, db.accountDao().getAccountById(accWallet.id)!!.balance, 0.001)
        val refundedOrder = db.orderDao().getOrderById(orderRefund)!!
        assertEquals("REFUNDED", refundedOrder.depositResolution)
        assertEquals("REFUNDED", refundedOrder.paymentStatus)

        // Case 2: CUSTOMER_CREDIT
        val orderCredit = "ord_cancel_cr"
        repo.createOrder(
            order = OrderEntity(
                id = orderCredit,
                customerId = customer.id,
                customerName = customer.name,
                customerPhone = customer.phone,
                itemsTotal = 200.0,
                finalAmount = 200.0,
                paymentMethod = "عند الاستلام",
                depositAmount = 75.0,
                depositAccountId = accCash.id
            ),
            items = listOf(makeOrderItem(orderCredit)),
            currentUser = admin
        )
        assertEquals(1075.0, db.accountDao().getAccountById(accCash.id)!!.balance, 0.001)

        repo.updateOrderStatus(
            orderId = orderCredit,
            newStatus = OrderStatus.CANCELLED,
            currentUser = admin,
            cancelDepositAction = OrderDepositCancelAction.CUSTOMER_CREDIT
        )
        // Repeat cancel must NOT credit twice
        repo.updateOrderStatus(
            orderId = orderCredit,
            newStatus = OrderStatus.CANCELLED,
            currentUser = admin,
            cancelDepositAction = OrderDepositCancelAction.CUSTOMER_CREDIT
        )
        assertEquals(1075.0, db.accountDao().getAccountById(accCash.id)!!.balance, 0.001)
        assertEquals(-75.0, db.customerDao().getCustomerById(customer.id)!!.balance, 0.001)
        val creditedOrder = db.orderDao().getOrderById(orderCredit)!!
        assertEquals("CREDITED", creditedOrder.depositResolution)
        assertEquals("CREDITED", creditedOrder.paymentStatus)
        assertTrue(IntegrityChecker(db).checkAll().isEmpty())
    }

    @Test
    fun returnDeliveredOrderWithDepositAndDeliveryAccounts_autoDistributesRefundCorrectly() = runBlocking {
        val orderId = "ord_ret_split"
        repo.createOrder(
            order = OrderEntity(
                id = orderId,
                customerId = customer.id,
                customerName = customer.name,
                customerPhone = customer.phone,
                itemsTotal = 200.0,
                shippingCost = 0.0,
                finalAmount = 200.0,
                paymentMethod = "عند الاستلام",
                depositAmount = 80.0,
                depositAccountId = accWallet.id
            ),
            items = listOf(makeOrderItem(orderId, qty = 2.0, price = 100.0)),
            currentUser = admin
        )
        repo.updateOrderStatus(
            orderId = orderId,
            newStatus = OrderStatus.DELIVERED,
            currentUser = admin,
            deliveryAccountId = accCash.id
        )
        assertEquals(580.0, db.accountDao().getAccountById(accWallet.id)!!.balance, 0.001)
        assertEquals(1120.0, db.accountDao().getAccountById(accCash.id)!!.balance, 0.001)

        val saleId = db.orderDao().getOrderById(orderId)!!.saleId!!
        val saleItem = db.saleDao().getItemsForSaleSync(saleId).first()

        repo.createSaleReturn(
            saleId = saleId,
            itemsToReturn = listOf(
                ReturnItemEntity(
                    returnId = "",
                    saleItemId = saleItem.id,
                    productId = product.id,
                    productName = product.name,
                    quantity = 2.0,
                    unitPrice = 100.0,
                    unitCost = 60.0,
                    subtotal = 200.0
                )
            ),
            reason = "مرتجع كامل",
            refundAccountId = null,
            currentUser = admin,
            refundMode = "CASH",
            autoDistributeRefund = true
        )

        // Full refund returned 80 to wallet + 120 to cash — exact original balances restored!
        assertEquals(500.0, db.accountDao().getAccountById(accWallet.id)!!.balance, 0.001)
        assertEquals(1000.0, db.accountDao().getAccountById(accCash.id)!!.balance, 0.001)
        assertTrue(IntegrityChecker(db).checkAll().isEmpty())
    }

    @Test
    fun ledgerRecomputer_preservesOrderSettlementFieldsAcrossOrderStatusReplay() = runBlocking {
        val orderId = "ord_recomp_1"
        repo.createOrder(
            order = OrderEntity(
                id = orderId,
                customerId = customer.id,
                customerName = customer.name,
                customerPhone = customer.phone,
                itemsTotal = 200.0,
                shippingCost = 20.0,
                finalAmount = 220.0,
                paymentMethod = "عند الاستلام",
                depositAmount = 50.0,
                depositAccountId = accWallet.id
            ),
            items = listOf(makeOrderItem(orderId, qty = 2.0, price = 100.0)),
            currentUser = admin
        )
        repo.updateOrderStatus(
            orderId = orderId,
            newStatus = OrderStatus.DELIVERED,
            currentUser = admin,
            deliveryAccountId = accShipping.id,
            actualShippingCost = 30.0,
            shippingExpenseAccountId = accCash.id
        )

        LedgerRecomputer(db).recomputeAll()

        val after = db.orderDao().getOrderById(orderId)!!
        assertEquals(OrderStatus.DELIVERED.name, after.status)
        assertEquals("PAID", after.paymentStatus)
        assertEquals(50.0, after.depositAmount, 0.001)
        assertEquals(accWallet.id, after.depositAccountId)
        assertEquals("tx_ord_dep_$orderId", after.depositTxId)
        assertEquals("APPLIED", after.depositResolution)
        assertEquals(30.0, after.actualShippingCost!!, 0.001)
        assertEquals("exp_ord_ship_$orderId", after.shippingExpenseId)
        assertEquals(accShipping.id, after.deliveryAccountId)
    }

    @Test
    fun orderDeliverDialog_selectsAccount_parsesArabicShipping_andRejectsAmbiguousInput() {
        val order = OrderEntity(
            id = "ord_ui_del",
            orderNumber = 12,
            customerName = "أحمد",
            customerPhone = "01000000000",
            itemsTotal = 200.0,
            shippingCost = 50.0,
            finalAmount = 250.0,
            paymentMethod = "عند الاستلام",
            paymentStatus = "PARTIAL",
            depositAmount = 80.0,
            depositAccountId = accWallet.id,
            depositTxId = "tx_ord_dep_ord_ui_del"
        )
        var capturedDeliveryAcc: String? = null
        var capturedShipping: Double? = null
        var capturedShippingAcc: String? = null

        composeRule.setContent {
            MaterialTheme {
                OrderDeliverDialog(
                    order = order,
                    accounts = listOf(accCash, accShipping),
                    currency = "ج.م",
                    onDismiss = {},
                    onConfirm = { delAcc, shipCost, shipAcc ->
                        capturedDeliveryAcc = delAcc
                        capturedShipping = shipCost
                        capturedShippingAcc = shipAcc
                    }
                )
            }
        }

        composeRule.onNodeWithTag("order_deliver_remaining_amount").assertTextContains("170.00", substring = true)
        composeRule.onNodeWithTag("order_deliver_account_${accShipping.id}").performScrollTo().performClick()

        // Ambiguous comma thousands must disable confirm
        composeRule.onNodeWithTag("order_delivery_actual_shipping_input").performScrollTo().performTextInput("1,000")
        composeRule.onNodeWithTag("confirm_order_deliver_button").assertIsNotEnabled()

        // Replace with valid Arabic digits
        composeRule.onNodeWithTag("order_delivery_actual_shipping_input")
            .performScrollTo()
            .performTextClearance()
        composeRule.onNodeWithTag("order_delivery_actual_shipping_input")
            .performTextInput("٣٥")
        composeRule.onNodeWithTag("confirm_order_deliver_button").assertIsEnabled().performScrollTo().performClick()

        assertEquals(accShipping.id, capturedDeliveryAcc)
        assertEquals(35.0, capturedShipping!!, 0.001)
        assertEquals(accCash.id, capturedShippingAcc)
    }

    @Test
    fun cancelOrderWithDepositDialog_disablesCreditForWalkInCustomer() {
        val walkInOrder = OrderEntity(
            id = "ord_ui_cancel",
            orderNumber = 15,
            customerId = null,
            customerName = "عميل عابر",
            customerPhone = "01000000000",
            finalAmount = 200.0,
            depositAmount = 50.0,
            depositAccountId = accWallet.id,
            depositTxId = "tx_ord_dep_ord_ui_cancel"
        )
        var capturedAction: OrderDepositCancelAction? = null
        var capturedRefundAcc: String? = null

        composeRule.setContent {
            MaterialTheme {
                CancelOrderWithDepositDialog(
                    order = walkInOrder,
                    accounts = listOf(accCash, accWallet),
                    currency = "ج.م",
                    onDismiss = {},
                    onConfirm = { action, refundAcc ->
                        capturedAction = action
                        capturedRefundAcc = refundAcc
                    }
                )
            }
        }

        composeRule.onNodeWithTag("cancel_deposit_customer_credit_chip").assertIsNotEnabled()
        composeRule.onNodeWithTag("confirm_cancel_order_deposit_button").assertIsEnabled().performScrollTo().performClick()
        assertEquals(OrderDepositCancelAction.REFUND_CASH, capturedAction)
        assertEquals(accWallet.id, capturedRefundAcc)
    }
}
