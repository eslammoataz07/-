package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.ConnectToStoreResult
import com.example.cloud.InMemoryDriveSyncTransport
import com.example.cloud.InitialSyncChoice
import com.example.cloud.SyncEngine
import com.example.cloud.SyncKeyStore
import com.example.cloud.SyncLogLine
import com.example.cloud.SyncTableRegistry
import com.example.cloud.lan.LanDevicePermissionPolicy
import com.example.cloud.lan.LanDriveSyncBridge
import com.example.cloud.lan.LanRelayBatch
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.ui.MainViewModel
import com.example.util.ProfitCalculator
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SixTargetedFixesTest {

    private lateinit var app: MatgariApp
    private lateinit var db: AppDatabase
    private lateinit var repo: StoreRepository
    private lateinit var admin: UserEntity

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = StoreRepository(db)
        admin = UserEntity(
            id = "admin_fix",
            username = "admin_fix",
            fullName = "مدير الاختبار",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            isActive = true
        )
        runBlocking {
            db.userDao().insertUser(admin)
            db.storeSettingsDao().updateSettings(
                StoreSettingsEntity(id = 1, storeName = "متجري", activeUserId = admin.id)
            )
            db.accountDao().insertAccount(
                AccountEntity(id = "acc_cash", name = "الخزينة", type = AccountType.CASH_DRAWER.name, balance = 0.0, isDefault = true)
            )
        }
    }

    @After
    fun tearDown() {
        db.close()
    }

    // ------------------------------------------------------------------
    // 1) StoreFinanceLedgerDelegate: reconciliation relies on ledger,
    //    respects OPENING & ADJUSTMENT, never wipes debt w/o open invoice
    // ------------------------------------------------------------------
    @Test
    fun item1_reconciliation_respectsOpeningAndAdjustment_andNeverWipesDebt() = runBlocking {
        val custId = "cust_opening_only"
        db.customerDao().insertCustomer(CustomerEntity(id = custId, name = "عميل رصيد افتتاحي", balance = 0.0))
        // Opening balance 500 + manual adjustment +200 (no open invoices at all!)
        repo.postCustomerEntry(
            customerId = custId,
            type = CustomerLedgerType.OPENING.name,
            debit = 500.0,
            userId = admin.id,
            notes = "رصيد افتتاحي",
            date = 1000L
        )
        repo.postCustomerEntry(
            customerId = custId,
            type = CustomerLedgerType.ADJUSTMENT.name,
            debit = 200.0,
            userId = admin.id,
            notes = "تسوية يدوية",
            date = 2000L
        )
        assertEquals(700.0, db.customerDao().getCustomerById(custId)!!.balance, 0.001)

        // When cached balance matches ledger (700), opening/adjustment must NOT be flagged as discrepancy
        val cleanDiscrepancies = repo.getCustomerReconciliationDiscrepancies()
        assertTrue(
            "لا يجب اعتبار الرصيد الافتتاحي والتسوية اليدوية تعارضاً (found=${cleanDiscrepancies.map { it.customer.id to it.difference }})",
            cleanDiscrepancies.none { it.customer.id == custId }
        )

        // Even if reconcileCustomer is invoked explicitly, it must NEVER wipe the 700 debt to 0
        repo.reconcileCustomer(custId, "فحص", admin)
        assertEquals(
            "ممنوع أن تمسح التسوية دين الرصيد الافتتاحي والتسوية اليدوية",
            700.0,
            db.customerDao().getCustomerById(custId)!!.balance,
            0.001
        )

        // Now corrupt ONLY the cached customer balance to 100 while ledger remains 700
        db.customerDao().updateCustomer(db.customerDao().getCustomerById(custId)!!.copy(balance = 100.0))
        val badDiscrepancies = repo.getCustomerReconciliationDiscrepancies()
        val found = badDiscrepancies.firstOrNull { it.customer.id == custId }
        assertNotNull("يجب اكتشاف فرق الرصيد المخزن عن دفتر الأستاذ", found)
        assertEquals(-600.0, found!!.difference, 0.001)

        val ledgerCountBefore = db.customerLedgerDao().getLedgerForCustomerSync(custId).size
        repo.reconcileCustomer(custId, "تصحيح الكاش", admin)
        assertEquals(700.0, db.customerDao().getCustomerById(custId)!!.balance, 0.001)
        assertEquals(
            "تصحيح الكاش من الدفتر لا يجب أن يضيف قيد ADJUSTMENT يضاعف الدين",
            ledgerCountBefore,
            db.customerLedgerDao().getLedgerForCustomerSync(custId).size
        )
    }

    // ------------------------------------------------------------------
    // 2) MainViewModel.unifiedReportFor & ProfitCalculator.calculate
    //    must deduct damaged write-off losses
    // ------------------------------------------------------------------
    @Test
    fun item2_unifiedReportFor_deductsDamagedWriteOffLoss() = runBlocking {
        val now = System.currentTimeMillis()
        val sale = SaleEntity(
            id = "s_vm_loss",
            invoiceNumber = 1L,
            totalAmount = 200.0,
            finalAmount = 200.0,
            paidAmount = 200.0,
            remainingAmount = 0.0,
            paidAtSale = 200.0,
            creditAtSale = 0.0,
            createdAt = now,
            userId = admin.id,
            userName = admin.fullName
        )
        val item = SaleItemEntity(
            id = "si_vm_loss",
            saleId = sale.id,
            productId = "p_vm_loss",
            productName = "منتج",
            unitPrice = 200.0,
            buyCost = 100.0,
            quantity = 1.0,
            subtotal = 200.0
        )
        val prod = ProductEntity(id = "p_vm_loss", name = "منتج", buyPrice = 100.0, sellPrice = 200.0, currentStock = 10.0)

        val appDb = app.database
        appDb.userDao().insertUser(admin)
        appDb.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1, storeName = "متجري", activeUserId = admin.id))
        appDb.accountDao().insertAccount(
            AccountEntity(id = "acc_cash", name = "الخزينة", type = AccountType.CASH_DRAWER.name, balance = 0.0, isDefault = true)
        )
        appDb.productDao().insertProduct(prod)
        appDb.saleDao().insertSale(sale)
        appDb.saleDao().insertSaleItems(listOf(item))
        appDb.damagedStockDao().insertEntryIgnore(
            DamagedStockEntryEntity(
                id = "dmg_wo_1",
                productId = prod.id,
                productName = prod.name,
                kind = DamagedStockKind.WRITE_OFF.name,
                quantity = 1.0,
                unitCost = 30.0,
                createdAt = now
            )
        )

        val vm = MainViewModel(app)
        val unified = vm.unifiedReportFor(now - 60_000L, now + 60_000L).first()
        assertEquals("يجب تضمين خسائر الهالك في unifiedReportFor", 30.0, unified.damagedWriteOffLoss, 0.001)
        assertEquals("يجب تضمين عدد عمليات الهالك في unifiedReportFor", 1, unified.damagedWriteOffCount)
        assertEquals("يجب خصم خسائر الهالك (30) من صافي الربح (100 -> 70)", 70.0, unified.netProfit, 0.001)

        val directReport = ProfitCalculator.calculate(
            periodSales = listOf(sale),
            periodSaleItems = listOf(item),
            periodReturns = emptyList(),
            periodReturnItems = emptyList(),
            periodExpenses = emptyList(),
            periodIncomes = emptyList(),
            products = listOf(prod),
            damagedWriteOffLoss = 30.0,
            damagedWriteOffCount = 1
        )
        assertEquals(30.0, directReport.damagedWriteOffLoss, 0.001)
        assertEquals(1, directReport.damagedWriteOffCount)
        assertEquals(70.0, directReport.netProfit, 0.001)
    }

    // ------------------------------------------------------------------
    // 3) LanDevicePermissionPolicy uses SyncEventEntity constants,
    //    StockMovementType values, and checks returns before SALE/PURCHASE
    // ------------------------------------------------------------------
    @Test
    fun item3_lanPermissionPolicy_usesConstantsAndChecksReturnsFirst() {
        fun line(table: String, payload: JSONObject) = SyncLogLine(
            table = table, id = "x1", op = "UPSERT", hlc = "1:0:d", deviceId = "d", updatedAt = 1L, payload = payload
        )

        assertEquals(
            Permissions.SALES_VOID,
            LanDevicePermissionPolicy.requiredPermissionForLine(
                line(SyncTableRegistry.TABLE_SYNC_EVENTS, JSONObject().put("eventType", SyncEventEntity.TYPE_SALE_VOID))
            )
        )
        assertEquals(
            Permissions.PURCHASES_MANAGE,
            LanDevicePermissionPolicy.requiredPermissionForLine(
                line(SyncTableRegistry.TABLE_SYNC_EVENTS, JSONObject().put("eventType", SyncEventEntity.TYPE_PURCHASE_VOID))
            )
        )
        assertEquals(
            Permissions.PURCHASES_MANAGE,
            LanDevicePermissionPolicy.requiredPermissionForLine(
                line(SyncTableRegistry.TABLE_SYNC_EVENTS, JSONObject().put("eventType", SyncEventEntity.TYPE_PURCHASE_RETURN_VOID))
            )
        )
        assertEquals(
            Permissions.ORDERS_MANAGE,
            LanDevicePermissionPolicy.requiredPermissionForLine(
                line(SyncTableRegistry.TABLE_SYNC_EVENTS, JSONObject().put("eventType", SyncEventEntity.TYPE_ORDER_EDIT))
            )
        )
        assertEquals(
            Permissions.CUSTOMERS_MANAGE,
            LanDevicePermissionPolicy.requiredPermissionForLine(
                line(SyncTableRegistry.TABLE_SYNC_EVENTS, JSONObject().put("eventType", SyncEventEntity.TYPE_CUSTOMER_MERGE))
            )
        )

        for (mv in listOf(StockMovementType.DAMAGE, StockMovementType.DAMAGE_RESTORE, StockMovementType.LOSS)) {
            assertEquals(
                "Movement ${mv.name} must require INVENTORY_WRITE_OFF",
                Permissions.INVENTORY_WRITE_OFF,
                LanDevicePermissionPolicy.requiredPermissionForLine(
                    line(SyncTableRegistry.TABLE_STOCK_MOVEMENTS, JSONObject().put("type", mv.name))
                )
            )
        }
        assertEquals(
            Permissions.SALES_RETURN,
            LanDevicePermissionPolicy.requiredPermissionForLine(
                line(SyncTableRegistry.TABLE_STOCK_MOVEMENTS, JSONObject().put("type", StockMovementType.SALE_RETURN.name))
            )
        )
        assertEquals(
            Permissions.PURCHASES_MANAGE,
            LanDevicePermissionPolicy.requiredPermissionForLine(
                line(SyncTableRegistry.TABLE_STOCK_MOVEMENTS, JSONObject().put("type", StockMovementType.PURCHASE_RETURN.name))
            )
        )

        assertEquals(
            Permissions.SALES_RETURN,
            LanDevicePermissionPolicy.requiredPermissionForLine(
                line(
                    SyncTableRegistry.TABLE_FINANCIAL_TRANSACTIONS,
                    JSONObject().put("type", "SALE_RETURN_REFUND").put("referenceType", "SALE_RETURN")
                )
            )
        )
        assertEquals(
            Permissions.PURCHASES_MANAGE,
            LanDevicePermissionPolicy.requiredPermissionForLine(
                line(
                    SyncTableRegistry.TABLE_FINANCIAL_TRANSACTIONS,
                    JSONObject().put("type", "PURCHASE_RETURN_REFUND").put("referenceType", "PURCHASE_RETURN")
                )
            )
        )
    }

    // ------------------------------------------------------------------
    // 4) StoreOrdersDelegate.updateOrderStatus: treat "CREDIT" like "آجل"
    //    and do NOT record paid invoice when no receiving account exists
    // ------------------------------------------------------------------
    @Test
    fun item4_updateOrderStatus_treatsCreditLikeArabic_andRequiresAccountForPaid() = runBlocking {
        val cust = CustomerEntity(id = "cust_ord_credit", name = "عميل طلب آجل", balance = 0.0)
        db.customerDao().insertCustomer(cust)
        val prod = ProductEntity(id = "prod_ord", name = "صنف طلب", buyPrice = 40.0, sellPrice = 100.0, currentStock = 20.0)
        db.productDao().insertProduct(prod)

        val creditOrder = OrderEntity(
            id = "ord_credit_en",
            orderNumber = 101L,
            customerId = cust.id,
            customerName = cust.name,
            itemsTotal = 100.0,
            finalAmount = 100.0,
            paymentMethod = "CREDIT",
            paymentStatus = "UNPAID",
            status = OrderStatus.NEW.name
        )
        db.orderDao().insertOrder(creditOrder)
        db.orderDao().insertOrderItems(
            listOf(
                OrderItemEntity(
                    id = "oi_credit_en",
                    orderId = creditOrder.id,
                    productId = prod.id,
                    productName = prod.name,
                    unitPrice = 100.0,
                    buyCost = 40.0,
                    quantity = 1.0,
                    subtotal = 100.0
                )
            )
        )
        repo.updateOrderStatus(creditOrder.id, OrderStatus.DELIVERED, admin)
        val deliveredCredit = db.orderDao().getOrderById(creditOrder.id)!!
        val createdSale = db.saleDao().getSaleById(deliveredCredit.saleId!!)!!
        assertEquals("UNPAID", deliveredCredit.paymentStatus)
        assertEquals(0.0, createdSale.paidAmount, 0.001)
        assertEquals(100.0, createdSale.remainingAmount, 0.001)
        assertEquals(100.0, db.customerDao().getCustomerById(cust.id)!!.balance, 0.001)

        // Paid order when NO receiving account exists must throw instead of silently saving paid invoice with null account
        db.accountDao().deleteAllAccounts()
        val paidOrder = OrderEntity(
            id = "ord_paid_no_acc",
            orderNumber = 102L,
            customerId = cust.id,
            customerName = cust.name,
            itemsTotal = 100.0,
            finalAmount = 100.0,
            paymentMethod = "عند الاستلام",
            paymentStatus = "UNPAID",
            status = OrderStatus.NEW.name
        )
        db.orderDao().insertOrder(paidOrder)
        db.orderDao().insertOrderItems(
            listOf(
                OrderItemEntity(
                    id = "oi_paid_no_acc",
                    orderId = paidOrder.id,
                    productId = prod.id,
                    productName = prod.name,
                    unitPrice = 100.0,
                    buyCost = 40.0,
                    quantity = 1.0,
                    subtotal = 100.0
                )
            )
        )
        var failed = false
        try {
            repo.updateOrderStatus(paidOrder.id, OrderStatus.DELIVERED, admin)
        } catch (_: IllegalStateException) {
            failed = true
        }
        assertTrue("يجب رفض تسليم طلب مدفوع عند عدم وجود حساب استلام", failed)
        assertNull(db.orderDao().getOrderById(paidOrder.id)!!.saleId)
    }

    // ------------------------------------------------------------------
    // 5) Use SyncStateEntity.KEY_DEVICE_ID instead of "local_device_id"
    // ------------------------------------------------------------------
    @Test
    fun item5_damagedStockAndPurchaseReturnVoid_useKeyDeviceId() = runBlocking {
        db.syncDao().setDeviceId("dev_real_key_123")
        val prod = ProductEntity(id = "prod_dev", name = "صنف جهاز", buyPrice = 10.0, sellPrice = 20.0, currentStock = 10.0)
        db.productDao().insertProduct(prod)

        repo.markStockDamaged(
            productId = prod.id,
            quantity = 2.0,
            reason = DamagedStockReason.BROKEN.name,
            notes = "",
            currentUser = admin
        )
        val dmgEntry = db.damagedStockDao().getEntriesForProductSync(prod.id).single()
        assertEquals(
            "يجب قراءة deviceId من SyncStateEntity.KEY_DEVICE_ID",
            "dev_real_key_123",
            dmgEntry.deviceId
        )

        val sup = SupplierEntity(id = "sup_dev", name = "مورد", balance = 0.0)
        db.supplierDao().insertSupplier(sup)
        val purchId = "purch_dev_1"
        val purchase = PurchaseEntity(
            id = purchId,
            invoiceNumber = 1L,
            supplierId = sup.id,
            supplierName = sup.name,
            totalAmount = 100.0,
            finalAmount = 100.0,
            paidAmount = 100.0,
            remainingAmount = 0.0,
            accountId = "acc_cash"
        )
        val pItem = PurchaseItemEntity(
            id = "pi_dev_1",
            purchaseId = purchId,
            productId = prod.id,
            productName = prod.name,
            quantity = 10.0,
            unitBuyPrice = 10.0,
            subtotal = 100.0
        )
        db.purchaseDao().insertPurchase(purchase)
        db.purchaseDao().insertPurchaseItems(listOf(pItem))

        val ret = repo.createPurchaseReturn(
            purchaseId = purchId,
            itemsToReturn = listOf(
                ReturnItemEntity(
                    saleItemId = pItem.id,
                    productId = prod.id,
                    productName = prod.name,
                    quantity = 1.0,
                    unitPrice = 10.0,
                    unitCost = 10.0,
                    subtotal = 10.0
                )
            ),
            reason = "تالف",
            refundAccountId = "acc_cash",
            currentUser = admin,
            refundMode = "CASH"
        )
        repo.voidPurchaseReturn(ret.id, "تصحيح", admin)
        val ev = db.syncDao().getEventById("ev_prv_${ret.id}")
        assertNotNull(ev)
        assertEquals("dev_real_key_123", ev!!.deviceId)
    }

    // ------------------------------------------------------------------
    // 6) SyncEngine UPLOAD_LOCAL passes localLines to lanBridge (not old snapshotLines)
    // ------------------------------------------------------------------
    @Test
    fun item6_syncEngineUploadLocal_passesLocalLinesToLanBridge() = runBlocking {
        val transport = InMemoryDriveSyncTransport()
        val syncPassword = "StrongSyncPassword123!"
        val token = "tok_test"

        // Node A creates cloud store containing ONLY prod_old_cloud
        val dbA = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        val ksA = SyncKeyStore(app, "ks_a_${UUID.randomUUID()}")
        dbA.userDao().insertUser(admin.copy(id = "admin_a"))
        dbA.productDao().insertProduct(
            ProductEntity(id = "prod_old_cloud", name = "صنف سحابي قديم", sellPrice = 10.0, currentStock = 5.0)
        )
        dbA.syncDao().setDeviceId("dev_old_cloud")
        val engineA = SyncEngine(
            db = dbA,
            transport = transport,
            keyStore = ksA,
            deviceIdProvider = { "dev_old_cloud" },
            deviceNameProvider = { "جهاز قديم" },
            retryBaseDelayMs = 1L
        )
        assertTrue(engineA.createNewStore(token, "store_old_cloud", "متجر قديم", syncPassword).isSuccess)
        dbA.close()

        // Node B has prod_local_only and connects with UPLOAD_LOCAL
        db.productDao().insertProduct(
            ProductEntity(id = "prod_local_only", name = "صنف محلي جديد", sellPrice = 55.0, currentStock = 7.0)
        )
        db.syncDao().setDeviceId("dev_upload_local")
        val capturedLanLines = mutableListOf<SyncLogLine>()
        val recordingBridge = object : LanDriveSyncBridge {
            override suspend fun onLocalOutboxPushedToDrive(itemsWithLines: List<Pair<Long, SyncLogLine>>, maxOutboxSeq: Long) {}
            override suspend fun onRemoteLinesPulledFromDrive(remoteDeviceId: String, segmentSeq: Long, lines: List<SyncLogLine>) {
                capturedLanLines.addAll(lines)
            }
            override suspend fun getPendingLanRelayLines(limit: Int): LanRelayBatch = LanRelayBatch(0L, emptyList())
            override suspend fun markLanRelayLinesUploaded(maxLanSeq: Long) {}
        }
        val ksB = SyncKeyStore(app, "ks_b_${UUID.randomUUID()}")
        val engineB = SyncEngine(
            db = db,
            transport = transport,
            keyStore = ksB,
            deviceIdProvider = { "dev_upload_local" },
            deviceNameProvider = { "جهاز رافع" },
            retryBaseDelayMs = 1L,
            lanBridge = recordingBridge
        )
        val res = engineB.connectToExistingStore(
            accessToken = token,
            syncPassword = syncPassword,
            initialChoice = InitialSyncChoice.UPLOAD_LOCAL,
            createSafetyBackup = { "/cache/safety.db" },
            actor = admin
        ).getOrThrow()
        assertTrue("Expected Connected, got $res", res is ConnectToStoreResult.Connected)
        assertTrue(
            "يجب تمرير localLines (prod_local_only) لـ lanBridge",
            capturedLanLines.any { it.table == SyncTableRegistry.TABLE_PRODUCTS && it.id == "prod_local_only" }
        )
        assertFalse(
            "لا يجب تمرير snapshotLines السحابية القديمة (prod_old_cloud) لـ lanBridge",
            capturedLanLines.any { it.table == SyncTableRegistry.TABLE_PRODUCTS && it.id == "prod_old_cloud" }
        )
    }
}
