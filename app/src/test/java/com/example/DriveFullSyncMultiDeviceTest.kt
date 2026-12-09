package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.*
import com.example.data.local.AppDatabase
import com.example.data.local.SyncTriggers
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.util.IntegrityChecker
import com.example.util.InvoiceNumbering
import com.example.util.SecurityUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

/**
 * الاختبارات الشاملة لنظام مزامنة Google Drive (`appDataFolder` فقط) بتشفير طرف-لطرف (E2EE)
 * لجميع جداول متجري الـ29 عبر عدة أجهزة (القسم 7 بالكامل).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DriveFullSyncMultiDeviceTest {

    private lateinit var app: MatgariApp
    private lateinit var transport: InMemoryDriveSyncTransport
    private val openDbs = mutableListOf<AppDatabase>()

    private val storeId = "store_full_drive_sync"
    private val syncPassword = "Matgari#E2EE!2026Strong"
    private val token = "drive_access_token_valid"
    private var nowMs = 1_760_000_000_000L

    private data class DeviceNode(
        val id: String,
        val name: String,
        var index: Int,
        val db: AppDatabase,
        val repo: StoreRepository,
        val keyStore: SyncKeyStore,
        val engine: SyncEngine
    )

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        transport = InMemoryDriveSyncTransport(nowProvider = { nowMs })
    }

    @After
    fun tearDown() {
        openDbs.forEach { runCatching { it.close() } }
        openDbs.clear()
    }

    private fun createNode(id: String, name: String, initialIndex: Int = 0): DeviceNode {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        openDbs.add(db)
        val ksPrefsName = "ks_full_${id}_${UUID.randomUUID()}"
        app.getSharedPreferences(ksPrefsName, Context.MODE_PRIVATE).edit().clear().commit()
        val ks = SyncKeyStore(app, ksPrefsName)
        var currentIndex = initialIndex
        val repo = StoreRepository(db = db, deviceIndexProvider = { currentIndex })
        val engine = SyncEngine(
            db = db,
            transport = transport,
            keyStore = ks,
            deviceIdProvider = { id },
            deviceNameProvider = { name },
            onDeviceIndexAssigned = { assigned -> currentIndex = assigned },
            clock = { nowMs },
            retryBaseDelayMs = 1L
        )
        runBlocking { db.syncDao().setDeviceId(id) }
        return DeviceNode(id, name, initialIndex, db, repo, ks, engine).also { node ->
            node.index = currentIndex
        }
    }

    private suspend fun createAdminUser(db: AppDatabase, id: String = "user_admin"): UserEntity {
        val salt = SecurityUtils.generateSalt()
        val hash = SecurityUtils.hashPin("7531", salt)
        val admin = UserEntity(
            id = id,
            username = "owner",
            fullName = "صاحب المتجر",
            role = UserRole.ADMIN.name,
            pinCode = "",
            pinHash = hash,
            pinSalt = salt,
            mustChangePin = false,
            isActive = true,
            permissions = Permissions.getAllPermissions().joinToString(",")
        )
        db.userDao().insertUser(admin)
        return admin
    }

    private suspend fun setupBaseStoreAndJoinTwoDevices(): Triple<DeviceNode, DeviceNode, UserEntity> {
        val devA = createNode("dev_primary_A", "الكاشير الأساسي", 0)
        val devB = createNode("dev_secondary_B", "كاشير الفرع", 0)
        val admin = createAdminUser(devA.db)

        devA.db.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1, storeName = "متجر النور"))
        devA.db.categoryDao().insertCategory(CategoryEntity(id = "cat_1", name = "موبايلات"))
        devA.db.accountDao().insertAccount(AccountEntity(id = "acc_cash", name = "الخزينة الرئيسية", type = "CASH", balance = 10_000.0, isDefault = true))
        devA.db.accountDao().insertAccount(AccountEntity(id = "acc_bank", name = "حساب البنك", type = "BANK", balance = 5_000.0, isDefault = false))
        devA.db.customerDao().insertCustomer(CustomerEntity(id = "cust_1", name = "محمد علي", phone = "01012345678", balance = 1_000.0, creditLimit = 5_000.0))
        devA.db.supplierDao().insertSupplier(SupplierEntity(id = "sup_1", name = "مورد الأمل", phone = "01199887766", balance = 2_000.0))
        devA.db.productDao().insertProduct(
            ProductEntity(
                id = "prod_1",
                name = "شاحن سريع 65W",
                categoryId = "cat_1",
                supplierId = "sup_1",
                buyPrice = 100.0,
                sellPrice = 150.0,
                currentStock = 10.0
            )
        )

        devA.engine.createStoreAsPrimary(token, storeId, "متجر النور", syncPassword, admin).getOrThrow()
        devB.engine.requestJoinAsSecondary(token, syncPassword).getOrThrow()
        val req = devA.engine.listPendingJoinRequests(token).getOrThrow().first { it.deviceId == devB.id }
        val approvedMeta = devA.engine.approveJoinRequest(token, req).getOrThrow()
        devB.index = approvedMeta.findDevice(devB.id)!!.deviceIndex
        devB.engine.completeJoinIfApproved(token).getOrThrow()

        assertEquals(0, IntegrityChecker(devA.db).checkAll().size)
        assertEquals(0, IntegrityChecker(devB.db).checkAll().size)
        return Triple(devA, devB, admin)
    }

    // -------------------------------------------------------------------------
    // 1. جهازان أوفلاين يبيعان من نفس الصنف (10 -> 3 و 4 -> النهائي 3) + تكرار المزامنة
    // -------------------------------------------------------------------------

    @Test
    fun scenario01_twoOfflineDevices_sellSameProduct_convergeToExactStock3_withZeroDuplicatesOnResync() = runBlocking {
        val (devA, devB, admin) = setupBaseStoreAndJoinTwoDevices()

        // الجهاز A يبيع 3 وحدات أوفلاين
        nowMs += 1_000L
        devA.repo.createSale(
            sale = SaleEntity(
                id = "sale_A_1",
                invoiceNumber = 1001L,
                totalAmount = 450.0,
                finalAmount = 450.0,
                paidAmount = 450.0,
                paidAtSale = 450.0,
                remainingAmount = 0.0,
                accountId = "acc_cash",
                paymentMethod = "نقدي",
                userId = admin.id,
                createdAt = nowMs
            ),
            items = listOf(
                SaleItemEntity(
                    id = "si_A_1",
                    saleId = "sale_A_1",
                    productId = "prod_1",
                    productName = "شاحن سريع 65W",
                    quantity = 3.0,
                    unitPrice = 150.0,
                    buyCost = 100.0,
                    subtotal = 450.0
                )
            ),
            currentUser = admin
        )

        // الجهاز B يبيع 4 وحدات أوفلاين من نفس الصنف
        nowMs += 1_000L
        val adminB = devB.db.userDao().getUserById(admin.id)!!
        devB.repo.createSale(
            sale = SaleEntity(
                id = "sale_B_1",
                invoiceNumber = 1_000_001L,
                totalAmount = 600.0,
                finalAmount = 600.0,
                paidAmount = 600.0,
                paidAtSale = 600.0,
                remainingAmount = 0.0,
                accountId = "acc_cash",
                paymentMethod = "نقدي",
                userId = adminB.id,
                createdAt = nowMs
            ),
            items = listOf(
                SaleItemEntity(
                    id = "si_B_1",
                    saleId = "sale_B_1",
                    productId = "prod_1",
                    productName = "شاحن سريع 65W",
                    quantity = 4.0,
                    unitPrice = 150.0,
                    buyCost = 100.0,
                    subtotal = 600.0
                )
            ),
            currentUser = adminB
        )

        // مزامنة الجهازين بالتبادل
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()

        // يجب أن يتطابق المخزون على 3.0 على الجهازين (10 - 3 - 4 = 3)
        assertEquals(3.0, devA.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)
        assertEquals(3.0, devB.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)
        // رصيد الخزينة = 10,000 + 450 + 600 = 11,050
        assertEquals(11_050.0, devA.db.accountDao().getAccountById("acc_cash")!!.balance, 0.001)
        assertEquals(11_050.0, devB.db.accountDao().getAccountById("acc_cash")!!.balance, 0.001)

        // إعادة المزامنة عدة مرات لا تُكرر الحركات ولا تُغيّر الأرقام
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()
        assertEquals(3.0, devA.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)
        assertEquals(3.0, devB.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)
        assertEquals(2, devA.db.saleDao().getAllSales().first().size)
        assertEquals(2, devB.db.saleDao().getAllSales().first().size)

        // فحص التطابق = صفر فروقات
        assertTrue(IntegrityChecker(devA.db).checkAll().isEmpty())
        assertTrue(IntegrityChecker(devB.db).checkAll().isEmpty())
    }

    // -------------------------------------------------------------------------
    // 2. جهازان أوفلاين يسجلان دفعات عملاء وفواتير آجلة -> تطابق الرصيد و runningBalance
    // -------------------------------------------------------------------------

    @Test
    fun scenario02_twoOfflineDevices_recordCustomerPaymentsAndCreditSales_convergeToExactBalanceAndRunningBalance() = runBlocking {
        val (devA, devB, admin) = setupBaseStoreAndJoinTwoDevices()
        val adminB = devB.db.userDao().getUserById(admin.id)!!

        // الجهاز A يسجّل بيع آجل بقيمة 600 على العميل (رصيد افتتاحي 1000 -> 1600)
        nowMs += 2_000L
        devA.repo.createSale(
            sale = SaleEntity(
                id = "sale_credit_A",
                invoiceNumber = 2001L,
                customerId = "cust_1",
                customerName = "محمد علي",
                totalAmount = 600.0,
                finalAmount = 600.0,
                paidAmount = 0.0,
                paidAtSale = 0.0,
                remainingAmount = 600.0,
                creditAtSale = 600.0,
                accountId = "acc_cash",
                paymentMethod = "آجل",
                userId = admin.id,
                createdAt = nowMs
            ),
            items = listOf(
                SaleItemEntity(
                    id = "si_credit_A",
                    saleId = "sale_credit_A",
                    productId = "prod_1",
                    productName = "شاحن سريع 65W",
                    quantity = 4.0,
                    unitPrice = 150.0,
                    buyCost = 100.0,
                    subtotal = 600.0
                )
            ),
            currentUser = admin
        )

        // الجهاز B يُحصّل دفعة 350 من نفس العميل أوفلاين
        nowMs += 2_000L
        devB.repo.recordCustomerPayment(
            customerId = "cust_1",
            amount = 350.0,
            accountId = "acc_cash",
            notes = "سداد جزئي",
            currentUser = adminB
        )

        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()

        // الرصيد النهائي = 1000 + 600 - 350 = 1250
        assertEquals(1_250.0, devA.db.customerDao().getCustomerById("cust_1")!!.balance, 0.001)
        assertEquals(1_250.0, devB.db.customerDao().getCustomerById("cust_1")!!.balance, 0.001)

        // التحقق من تطابق runningBalance لآخر حركة في كشف الحساب على الجهازين
        val ledgerA = devA.db.customerLedgerDao().getAllEntriesSync().filter { it.customerId == "cust_1" }.sortedWith(compareBy({ it.date }, { it.id }))
        val ledgerB = devB.db.customerLedgerDao().getAllEntriesSync().filter { it.customerId == "cust_1" }.sortedWith(compareBy({ it.date }, { it.id }))
        assertEquals(ledgerA.size, ledgerB.size)
        assertEquals(1_250.0, ledgerA.last().runningBalance, 0.001)
        assertEquals(1_250.0, ledgerB.last().runningBalance, 0.001)

        assertTrue(IntegrityChecker(devA.db).checkAll().isEmpty())
        assertTrue(IntegrityChecker(devB.db).checkAll().isEmpty())
    }

    // -------------------------------------------------------------------------
    // 3. جهازان أوفلاين يجريان تحويلات بين الخزائن ومصروفات -> تطابق أرصدة الخزائن
    // -------------------------------------------------------------------------

    @Test
    fun scenario03_twoOfflineDevices_accountTransfersAndExpenses_convergeToExactAccountBalances() = runBlocking {
        val (devA, devB, admin) = setupBaseStoreAndJoinTwoDevices()
        val adminB = devB.db.userDao().getUserById(admin.id)!!

        // A يحوّل 2000 من الخزينة إلى البنك
        nowMs += 1_000L
        devA.repo.transferBetweenAccounts("acc_cash", "acc_bank", 2_000.0, "إيداع بنكي", admin)

        // B يسجّل مصروف 500 من الخزينة ومصروف 300 من البنك
        nowMs += 1_000L
        devB.repo.addExpense(
            ExpenseEntity(id = "exp_B_1", category = "كهرباء", notes = "فاتورة الكهرباء", amount = 500.0, accountId = "acc_cash", date = nowMs, userId = adminB.id),
            adminB
        )
        devB.repo.addExpense(
            ExpenseEntity(id = "exp_B_2", category = "إنترنت", notes = "باقة الإنترنت", amount = 300.0, accountId = "acc_bank", date = nowMs + 10, userId = adminB.id),
            adminB
        )

        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()

        // الخزينة = 10,000 - 2,000 - 500 = 7,500
        // البنك   = 5,000 + 2,000 - 300 = 6,700
        assertEquals(7_500.0, devA.db.accountDao().getAccountById("acc_cash")!!.balance, 0.001)
        assertEquals(7_500.0, devB.db.accountDao().getAccountById("acc_cash")!!.balance, 0.001)
        assertEquals(6_700.0, devA.db.accountDao().getAccountById("acc_bank")!!.balance, 0.001)
        assertEquals(6_700.0, devB.db.accountDao().getAccountById("acc_bank")!!.balance, 0.001)

        assertTrue(IntegrityChecker(devA.db).checkAll().isEmpty())
        assertTrue(IntegrityChecker(devB.db).checkAll().isEmpty())
    }

    // -------------------------------------------------------------------------
    // 4. الجهاز A يعمل مرتجع لفاتورة بينما الجهاز B يلغي نفس الفاتورة أوفلاين
    // -------------------------------------------------------------------------

    @Test
    fun scenario04_deviceAReturnsInvoice_whileDeviceBVoidsSameInvoiceOffline_deterministicVoidedWithPreservedReturnAndConflict() = runBlocking {
        val (devA, devB, admin) = setupBaseStoreAndJoinTwoDevices()
        val adminB = devB.db.userDao().getUserById(admin.id)!!

        // فاتورة بيع مشتركة بين الجهازين
        nowMs += 1_000L
        devA.repo.createSale(
            sale = SaleEntity(
                id = "sale_shared_vr",
                invoiceNumber = 3001L,
                totalAmount = 300.0,
                finalAmount = 300.0,
                paidAmount = 300.0,
                paidAtSale = 300.0,
                remainingAmount = 0.0,
                accountId = "acc_cash",
                paymentMethod = "نقدي",
                userId = admin.id,
                createdAt = nowMs
            ),
            items = listOf(
                SaleItemEntity(
                    id = "si_vr_1",
                    saleId = "sale_shared_vr",
                    productId = "prod_1",
                    productName = "شاحن سريع 65W",
                    quantity = 2.0,
                    unitPrice = 150.0,
                    buyCost = 100.0,
                    subtotal = 300.0
                )
            ),
            currentUser = admin
        )
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()

        // الآن أوفلاين: A يعمل مرتجع وحدة واحدة، و B يلغي نفس الفاتورة بالكامل
        nowMs += 2_000L
        devA.repo.createSaleReturn(
            saleId = "sale_shared_vr",
            itemsToReturn = listOf(
                ReturnItemEntity(
                    id = "ri_vr_1",
                    returnId = "",
                    productId = "prod_1",
                    productName = "شاحن سريع 65W",
                    quantity = 1.0,
                    unitPrice = 150.0,
                    subtotal = 150.0
                )
            ),
            reason = "مرتجع قطعة واحدة",
            refundAccountId = "acc_cash",
            currentUser = admin,
            refundMode = "CASH"
        )

        nowMs += 1_000L
        devB.repo.voidSale("sale_shared_vr", "إلغاء الفاتورة بالكامل", adminB)

        // مزامنة الطرفين
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()

        // النتيجة الحتمية على الجهازين: الفاتورة VOIDED، وسجل المرتجع محفوظ، وتم تسجيل تعارض SALE_VOID_RETURN_CONFLICT
        assertEquals("VOIDED", devA.db.saleDao().getSaleById("sale_shared_vr")!!.status)
        assertEquals("VOIDED", devB.db.saleDao().getSaleById("sale_shared_vr")!!.status)
        assertEquals(1, devA.db.returnDao().getAllReturns().first().size)
        assertEquals(1, devB.db.returnDao().getAllReturns().first().size)

        val conflictsA = devA.db.syncDao().getUnresolvedConflicts()
        val conflictsB = devB.db.syncDao().getUnresolvedConflicts()
        assertTrue("يجب تسجيل تعارض SALE_VOID_RETURN_CONFLICT على A", conflictsA.any { it.type == SyncConflictEntity.TYPE_SALE_VOID_RETURN_CONFLICT })
        assertTrue("يجب تسجيل تعارض SALE_VOID_RETURN_CONFLICT على B", conflictsB.any { it.type == SyncConflictEntity.TYPE_SALE_VOID_RETURN_CONFLICT })

        assertTrue(IntegrityChecker(devA.db).checkAll().isEmpty())
        assertTrue(IntegrityChecker(devB.db).checkAll().isEmpty())
    }

    // -------------------------------------------------------------------------
    // 5. جهازان يبيعان آخر قطعة أوفلاين -> مخزون سالب -1 + تنبيه NEGATIVE_STOCK دون حذف أي فاتورة
    // -------------------------------------------------------------------------

    @Test
    fun scenario05_bothDevicesSellLastUnitOffline_allowsNegativeStockMinus1_logsNegativeStockConflict_preservesAllSales() = runBlocking {
        val (devA, devB, admin) = setupBaseStoreAndJoinTwoDevices()
        val adminB = devB.db.userDao().getUserById(admin.id)!!

        // إضافة صنف بمخزون قطعة واحدة فقط ومزامنته
        devA.db.productDao().insertProduct(
            ProductEntity(id = "prod_last", name = "آخر قطعة", categoryId = "cat_1", buyPrice = 50.0, sellPrice = 90.0, currentStock = 1.0)
        )
        devA.db.stockMovementDao().insertMovement(
            StockMovementEntity(
                id = "open_last",
                productId = "prod_last",
                productName = "آخر قطعة",
                type = "OPENING",
                quantityChange = 1.0,
                remainingStockAfter = 1.0,
                notes = "رصيد افتتاحي"
            )
        )
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()

        // كلا الجهازين يبيعان القطعة الوحيدة أوفلاين
        nowMs += 1_000L
        devA.repo.createSale(
            sale = SaleEntity(id = "sale_last_A", invoiceNumber = 4001L, totalAmount = 90.0, finalAmount = 90.0, paidAmount = 90.0, paidAtSale = 90.0, accountId = "acc_cash", userId = admin.id, createdAt = nowMs),
            items = listOf(SaleItemEntity(id = "si_last_A", saleId = "sale_last_A", productId = "prod_last", productName = "آخر قطعة", quantity = 1.0, unitPrice = 90.0, buyCost = 50.0, subtotal = 90.0)),
            currentUser = admin
        )
        devB.repo.createSale(
            sale = SaleEntity(id = "sale_last_B", invoiceNumber = 1_004_001L, totalAmount = 90.0, finalAmount = 90.0, paidAmount = 90.0, paidAtSale = 90.0, accountId = "acc_cash", userId = adminB.id, createdAt = nowMs + 500),
            items = listOf(SaleItemEntity(id = "si_last_B", saleId = "sale_last_B", productId = "prod_last", productName = "آخر قطعة", quantity = 1.0, unitPrice = 90.0, buyCost = 50.0, subtotal = 90.0)),
            currentUser = adminB
        )

        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()

        assertEquals(-1.0, devA.db.productDao().getProductById("prod_last")!!.currentStock, 0.001)
        assertEquals(-1.0, devB.db.productDao().getProductById("prod_last")!!.currentStock, 0.001)
        assertNotNull(devA.db.saleDao().getSaleById("sale_last_A"))
        assertNotNull(devA.db.saleDao().getSaleById("sale_last_B"))
        assertTrue(devA.db.syncDao().getUnresolvedConflicts().any { it.type == SyncConflictEntity.TYPE_NEGATIVE_STOCK && it.entityId == "prod_last" })
        assertTrue(devB.db.syncDao().getUnresolvedConflicts().any { it.type == SyncConflictEntity.TYPE_NEGATIVE_STOCK && it.entityId == "prod_last" })

        assertTrue(IntegrityChecker(devA.db).checkAll().isEmpty())
        assertTrue(IntegrityChecker(devB.db).checkAll().isEmpty())
    }

    // -------------------------------------------------------------------------
    // 6. ترقيم الفواتير على 3 أجهزة + نقل دور الأساسي -> صفر تضارب
    // -------------------------------------------------------------------------

    @Test
    fun scenario06_threeDevicesInvoiceNumbering_andPrimaryRoleTransfer_zeroCollisions() = runBlocking {
        val (devA, devB, _) = setupBaseStoreAndJoinTwoDevices()
        val devC = createNode("dev_secondary_C", "كاشير المخزن", 0)
        devC.engine.requestJoinAsSecondary(token, syncPassword).getOrThrow()
        val reqC = devA.engine.listPendingJoinRequests(token).getOrThrow().first { it.deviceId == devC.id }
        val metaWithC = devA.engine.approveJoinRequest(token, reqC).getOrThrow()
        devC.index = metaWithC.findDevice(devC.id)!!.deviceIndex

        assertEquals(0, metaWithC.findDevice(devA.id)!!.deviceIndex)
        assertEquals(1, metaWithC.findDevice(devB.id)!!.deviceIndex)
        assertEquals(2, metaWithC.findDevice(devC.id)!!.deviceIndex)

        // نقل الدور الأساسي من A إلى B -> تبقى deviceIndex ثابتة تماماً (0 و 1 و 2)
        val afterTransfer = devA.engine.transferPrimaryRole(token, devB.id).getOrThrow()
        assertEquals(devB.id, afterTransfer.primaryDeviceId)
        assertEquals(0, afterTransfer.findDevice(devA.id)!!.deviceIndex)
        assertEquals(1, afterTransfer.findDevice(devB.id)!!.deviceIndex)
        assertEquals(2, afterTransfer.findDevice(devC.id)!!.deviceIndex)

        // توليد 50 رقم فاتورة من كل جهاز -> صفر تضارب بين 150 فاتورة
        val allNumbers = mutableSetOf<Long>()
        var maxA: Long? = null
        var maxB: Long? = null
        var maxC: Long? = null
        for (seq in 1..50) {
            maxA = InvoiceNumbering.nextNumber(0, maxA, 1001L)
            maxB = InvoiceNumbering.nextNumber(1, maxB, 1001L)
            maxC = InvoiceNumbering.nextNumber(2, maxC, 1001L)
            assertTrue("تضارب ترقيم للجهاز A: $maxA", allNumbers.add(maxA))
            assertTrue("تضارب ترقيم للجهاز B: $maxB", allNumbers.add(maxB))
            assertTrue("تضارب ترقيم للجهاز C: $maxC", allNumbers.add(maxC))
        }
        assertEquals(150, allNumbers.size)
    }

    // -------------------------------------------------------------------------
    // 7. فشل منتصف الرفع والسحب، ملف تالف يُتجاهل ثم يُعاد، و backoff على 403/429
    // -------------------------------------------------------------------------

    @Test
    fun scenario07_midPushAndMidPullCrash_corruptSegmentSkipAndRetry_403And429Backoff() = runBlocking {
        val (devA, devB, _) = setupBaseStoreAndJoinTwoDevices()

        // 1. حقن 429 ثم 503 -> المحرك يُعيد المحاولة تلقائياً بـ Exponential Backoff وينجح
        devA.db.categoryDao().insertCategory(CategoryEntity(id = "cat_retry", name = "تصنيف إعادة المحاولة"))
        transport.queuedHttpErrors.addLast(429)
        transport.queuedHttpErrors.addLast(503)
        val retryRes = devA.engine.syncNow(token)
        assertTrue("يجب نجاح المزامنة بعد backoff لـ 429 و 503: ${retryRes.exceptionOrNull()}", retryRes.isSuccess)

        // 2. حقن ملف تالف (مبتور) عند أول تنزيل على الجهاز B -> يتجاهله بأمان ثم يسحبه في الدورة التالية
        val segmentName = transport.inspectAllRawFiles().keys.first { it.startsWith("log_${devA.id}_") }
        transport.corruptOnceFileNames.add(segmentName)

        val firstPull = devB.engine.syncNow(token).getOrThrow()
        assertTrue("يجب تسجيل تخطي الملف التالف", firstPull.corruptFilesSkipped >= 1)
        assertNull("لا يجوز تطبيق سجل من ملف تالف", devB.db.categoryDao().getAllCategories().first().firstOrNull { it.id == "cat_retry" })

        // في الدورة التالية يصبح الملف سليماً ويُسحب بنجاح
        val secondPull = devB.engine.syncNow(token).getOrThrow()
        assertEquals(0, secondPull.corruptFilesSkipped)
        assertNotNull("يجب سحب الصنف بعد توفر الملف السليم", devB.db.categoryDao().getAllCategories().first().firstOrNull { it.id == "cat_retry" })

        // 3. انقطاع أثناء الرفع (failAfterUploads) -> لا يُعلّم outbox كمرفوع ويكتمل في المحاولة التالية
        devB.db.categoryDao().insertCategory(CategoryEntity(id = "cat_crash_up", name = "تصنيف بعد انقطاع"))
        transport.failAfterUploads = transport.uploadCounter.get()
        val failedPush = devB.engine.syncNow(token)
        assertTrue(failedPush.isFailure)
        assertTrue("يجب بقاء السجل في sync_outbox بعد فشل الرفع", devB.db.syncDao().countPendingOutbox() > 0)

        transport.failAfterUploads = null
        assertTrue(devB.engine.syncNow(token).isSuccess)
        assertTrue(devA.engine.syncNow(token).isSuccess)
        assertNotNull(devA.db.categoryDao().getAllCategories().first().firstOrNull { it.id == "cat_crash_up" })
    }

    // -------------------------------------------------------------------------
    // 8. جهاز ثالث ينضم عبر Snapshot + منع الجهاز غير المعتمد
    // -------------------------------------------------------------------------

    @Test
    fun scenario08_thirdDeviceJoinsViaSnapshot_andUnapprovedDeviceBlockedFromPullAndPush() = runBlocking {
        val (devA, devB, admin) = setupBaseStoreAndJoinTwoDevices()

        // تنفيذ عملية بيع على A ومزامنتها
        nowMs += 1_000L
        devA.repo.createSale(
            sale = SaleEntity(id = "sale_snap_1", invoiceNumber = 5001L, totalAmount = 300.0, finalAmount = 300.0, paidAmount = 300.0, paidAtSale = 300.0, accountId = "acc_cash", userId = admin.id, createdAt = nowMs),
            items = listOf(SaleItemEntity(id = "si_snap_1", saleId = "sale_snap_1", productId = "prod_1", productName = "شاحن سريع 65W", quantity = 2.0, unitPrice = 150.0, buyCost = 100.0, subtotal = 300.0)),
            currentUser = admin
        )
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()

        // جهاز ثالث C يطلب الانضمام -> يُمنع من السحب أو الرفع قبل موافقة الأساسي
        val devC = createNode("dev_third_C", "تابلت الفرع الثالث", 0)
        devC.engine.requestJoinAsSecondary(token, syncPassword).getOrThrow()

        val blockedComplete = devC.engine.completeJoinIfApproved(token)
        assertTrue("الجهاز غير المعتمد يجب منعه من سحب البيانات", blockedComplete.isFailure)
        assertTrue(blockedComplete.exceptionOrNull()?.message?.contains("DEVICE_NOT_APPROVED") == true)

        val blockedSync = devC.engine.syncNow(token)
        assertTrue("الجهاز غير المعتمد يجب منعه من syncNow", blockedSync.isFailure)

        // موافقة الأساسي على الجهاز C ثم إتمام الانضمام عبر اللقطة + المقاطع اللاحقة
        val reqC = devA.engine.listPendingJoinRequests(token).getOrThrow().first { it.deviceId == devC.id }
        devA.engine.approveJoinRequest(token, reqC).getOrThrow()
        devC.engine.completeJoinIfApproved(token).getOrThrow()

        // الجهاز C يصل بالضبط لنفس المخزون (8.0) ونفس رصيد الخزينة (10,300.0)
        assertEquals(8.0, devC.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)
        assertEquals(10_300.0, devC.db.accountDao().getAccountById("acc_cash")!!.balance, 0.001)
        assertTrue(IntegrityChecker(devC.db).checkAll().isEmpty())
    }

    // -------------------------------------------------------------------------
    // 9. التشفير E2EE: كلمة مرور خاطئة، صفر نص مقروء على Drive، وتدوير المفتاح
    // -------------------------------------------------------------------------

    @Test
    fun scenario09_e2ee_wrongPasswordRejected_zeroPlaintextOnDrive_andPasswordRotationWorks() = runBlocking {
        val (devA, devB, admin) = setupBaseStoreAndJoinTwoDevices()

        // إضافة بيانات تجارية بأسماء مميزة ومزامنتها
        val secretProductName = "ساعة_ذهبية_سرية_XYZ987"
        val secretCustomerName = "عميل_سري_فريد_QWE654"
        val secretPhone = "01099887755"
        devA.db.productDao().insertProduct(ProductEntity(id = "prod_sec", name = secretProductName, categoryId = "cat_1", sellPrice = 4321.0))
        devA.db.customerDao().insertCustomer(CustomerEntity(id = "cust_sec", name = secretCustomerName, phone = secretPhone, balance = 0.0))
        devA.engine.syncNow(token).getOrThrow()

        // فحص كل بايت مرفوع على InMemoryDriveSyncTransport: ممنوع ظهور أي نص تجاري مقروء!
        val allRawFiles = transport.inspectAllRawFiles()
        assertTrue("يجب وجود ملفات مشفّرة على Drive", allRawFiles.isNotEmpty())
        val forbiddenPlaintextStrings = listOf(
            secretProductName,
            secretCustomerName,
            secretPhone,
            "شاحن سريع 65W",
            "محمد علي",
            "مورد الأمل",
            "4321",
            syncPassword,
            admin.pinHash,
            admin.pinSalt
        )
        for ((fileName, rawBytes) in allRawFiles) {
            if (fileName == DriveProtocolCodec.STORE_META_FILE_NAME || fileName.startsWith("join_request_")) {
                val text = String(rawBytes, Charsets.UTF_8)
                assertFalse("كلمة مرور المزامنة تسرّبت إلى $fileName", text.contains(syncPassword))
                assertFalse("بيانات تجارية تسرّبت إلى $fileName", text.contains(secretProductName))
                assertFalse("بيانات عميل تسرّبت إلى $fileName", text.contains(secretCustomerName))
                continue
            }
            val rawAsUtf8 = String(rawBytes, Charsets.ISO_8859_1)
            for (secret in forbiddenPlaintextStrings) {
                assertFalse(
                    "نص غير مشفّر ($secret) ظهر داخل الملف $fileName على Drive!",
                    rawAsUtf8.contains(secret)
                )
            }
        }

        // جهاز جديد بكلمة مرور خاطئة يُرفض دون تعديل قاعدته المحلية
        val devWrong = createNode("dev_wrong_pass", "جهاز بكلمة خاطئة", 0)
        devWrong.db.categoryDao().insertCategory(CategoryEntity(id = "local_keep", name = "بيانات محلية أصلية"))
        val wrongRes = devWrong.engine.requestJoinAsSecondary(token, "WrongPassword!999")
        assertTrue(wrongRes.isFailure)
        assertTrue(wrongRes.exceptionOrNull()?.message?.contains("SYNC_PASSWORD_INVALID") == true)
        assertNotNull("يجب عدم تعديل القاعدة المحلية عند كلمة مرور خاطئة", devWrong.db.categoryDao().getAllCategories().first().firstOrNull { it.id == "local_keep" })

        // تدوير كلمة مرور المزامنة على الأساسي (keyVersion 1 -> 2)
        val newPassword = "Rotated#StrongPass!2027"
        val rotatedMeta = devA.engine.changeSyncPassword(token, newPassword).getOrThrow()
        assertEquals(2, rotatedMeta.keyVersion)

        // الجهاز الثانوي يكتشف تدوير المفتاح ويتوقف برسالة SYNC_KEY_ROTATED
        val staleSync = devB.engine.syncNow(token)
        assertTrue(staleSync.isFailure)
        assertTrue(staleSync.exceptionOrNull()?.message?.contains("SYNC_KEY_ROTATED") == true)

        // بعد إدخال الكلمة الجديدة على الجهاز الثانوي تستأنف المزامنة بنجاح
        devB.engine.updateLocalSyncPasswordAfterRotation(token, newPassword).getOrThrow()
        assertTrue(devB.engine.syncNow(token).isSuccess)
        assertEquals(secretProductName, devB.db.productDao().getProductById("prod_sec")?.name)
    }

    // -------------------------------------------------------------------------
    // 10. تدقيق الحمولة الأمنية عبر الـ29 جدولاً
    // -------------------------------------------------------------------------

    @Test
    fun scenario10_securityPayloadAudit_all29Tables_neverEmitForbiddenColumns() {
        assertEquals(9, SyncTableRegistry.MASTER_TABLES.size)
        assertEquals(20, SyncTableRegistry.OPERATIONAL_TABLES.size)
        assertEquals(1, SyncTableRegistry.EVENT_TABLES.size)
        assertEquals(30, SyncTableRegistry.ALL_TABLES.size)

        // التحقق أن FullSyncCodec.assertNoSensitiveKeys يسمح بـ pinHash على users فقط ويرفضه في أي جدول آخر
        val userCredJson = org.json.JSONObject().apply {
            put("id", "u1")
            put("pinHash", "pbkdf2_hash")
            put("pinSalt", "pbkdf2_salt")
            put("mustChangePin", false)
        }
        FullSyncCodec.assertNoSensitiveKeys(userCredJson, SyncTableRegistry.TABLE_USERS)

        var caughtOnNonUser = false
        try {
            FullSyncCodec.assertNoSensitiveKeys(userCredJson, SyncTableRegistry.TABLE_PRODUCTS)
        } catch (_: SecurityException) {
            caughtOnNonUser = true
        }
        assertTrue("يجب رمي SecurityException عند وجود pinHash في جدول غير users", caughtOnNonUser)

        // pinCode النصي وبيانات البصمة والقفل والنقش محظورة دائماً حتى على جدول users
        for (forbiddenKey in listOf("pinCode", "failedAttempts", "lockedUntil", "biometricKey", "patternHash", "recoveryHash")) {
            val dirty = org.json.JSONObject().apply {
                put("id", "u1")
                put(forbiddenKey, "leaked")
            }
            var caughtForbidden = false
            try {
                FullSyncCodec.assertNoSensitiveKeys(dirty, SyncTableRegistry.TABLE_USERS)
            } catch (_: SecurityException) {
                caughtForbidden = true
            }
            assertTrue("يجب رمي SecurityException عند وجود $forbiddenKey حتى في جدول users", caughtForbidden)
        }

        // التحقق من encodeSale لا يُخرج الحقول المشتقة
        val sale = SaleEntity(
            id = "s_audit",
            invoiceNumber = 1L,
            totalAmount = 100.0,
            finalAmount = 100.0,
            paidAmount = 50.0,
            paidAtSale = 50.0,
            remainingAmount = 50.0,
            creditAtSale = 50.0,
            status = "PARTIALLY_RETURNED",
            returnedAmount = 20.0,
            refundedCash = 20.0
        )
        val encodedSale = FullSyncCodec.encodeSale(sale)
        for (col in SyncTableRegistry.SALE_EXCLUDED_MUTABLE_COLUMNS) {
            assertFalse("العمود المشتق $col لا يجوز رفعه في مبيعات المزامنة", encodedSale.has(col))
        }
    }

    // -------------------------------------------------------------------------
    // 11. حراسة الخلفية (ReauthRequired)
    // -------------------------------------------------------------------------

    @Test
    fun scenario11_backgroundSync_whenDriveAuthRequiresReauth_stopsCleanlyWithReauthRequired() = runBlocking {
        val devA = createNode("dev_bg_A", "الأساسي", 0)
        val fakeIdentity = FakeIdentityProvider(configured = true).apply {
            setIdentityForTest(CloudIdentity(storeId, "bg@gmail.com"))
        }
        val fakeDriveAuth = FakeDriveAuthProvider().apply {
            forceReauthRequired = true
            clearAccessToken()
        }
        val manager = CloudSyncManager(
            appContext = app,
            identityProvider = fakeIdentity,
            driveAuthProvider = fakeDriveAuth,
            deviceIdentity = DeviceIdentity(app),
            prefs = CloudSyncPrefs(app).apply {
                clear()
                wifiOnlySync = false
            },
            keyStore = devA.keyStore,
            syncEngine = devA.engine
        )
        val res = manager.syncNow(manual = false, allowInteractiveAuth = false)
        assertTrue(res.isFailure)
        assertEquals("REAUTH_REQUIRED", res.exceptionOrNull()?.message)
        assertTrue(manager.state.value.needsDriveAuthorization)
    }

    // -------------------------------------------------------------------------
    // 12. اختبار الأداء: سحب وتطبيق 20,000 عملية بدفعات بدون تجميد الواجهة
    // -------------------------------------------------------------------------

    @Test
    fun scenario12_performance_pullAndApply20000OperationsInChunks_succeedsQuickly() = runBlocking(Dispatchers.IO) {
        val devTarget = createNode("dev_perf_target", "جهاز الأداء", 1)
        val salt = SyncCrypto.generateSalt()
        val keyBytes = SyncCrypto.deriveKey(syncPassword, salt)

        // توليد 20,000 عملية وضغطها وتشفيرها وفكها وتطبيقها بدفعات 500 سجل/معاملة
        val totalOps = 20_000
        val lines = ArrayList<SyncLogLine>(totalOps)
        for (i in 1..totalOps) {
            val payload = org.json.JSONObject().apply {
                put("id", "perf_cat_$i")
                put("name", "تصنيف_$i")
                put("colorHex", "#2563EB")
                put("sortOrder", i)
                put("createdAt", nowMs + i)
                put("updatedAt", nowMs + i)
                put("deviceId", "dev_perf_src")
            }
            lines.add(
                SyncLogLine(
                    table = SyncTableRegistry.TABLE_CATEGORIES,
                    id = "perf_cat_$i",
                    op = "UPSERT",
                    hlc = String.format("%013d-%04d-dev_perf_src", nowMs + i, 0),
                    deviceId = "dev_perf_src",
                    updatedAt = nowMs + i,
                    payload = payload
                )
            )
        }

        val startMs = System.currentTimeMillis()
        val encodedJsonl = lines.joinToString("\n") { it.toJsonLine() }.toByteArray(Charsets.UTF_8)
        val encrypted = SyncCrypto.encryptEnvelope(
            keyBytes = keyBytes,
            plaintext = encodedJsonl,
            keyVersion = 1,
            deviceId = "dev_perf_src",
            seq = 1L,
            payloadType = "SEGMENT"
        )
        val decrypted = SyncCrypto.decryptEnvelope(keyBytes, encrypted, expectedKeyVersion = 1)
        val decodedLines = String(decrypted.plaintext, Charsets.UTF_8)
            .lineSequence()
            .mapNotNull { SyncLogLine.fromJsonLine(it) }
            .toList()
        val applyReport = devTarget.engine.applier.applyLinesChunked(
            lines = decodedLines,
            primaryDeviceId = "dev_perf_src",
            sourceFileName = DriveProtocolCodec.logSegmentFileName("dev_perf_src", 1L),
            chunkSize = 500
        )
        val elapsedMs = System.currentTimeMillis() - startMs

        assertEquals(totalOps, applyReport.appliedCount)
        assertEquals(totalOps, devTarget.db.categoryDao().getAllCategories().first().size)
        assertTrue("تطبيق 20,000 عملية يجب أن يكتمل بسلاسة بدفعات (الزمن الفعلي: ${elapsedMs}ms)", elapsedMs < 30_000L)
    }

    // -------------------------------------------------------------------------
    // 13. اختبار ترقية Room MIGRATION_17_18 مع الحفاظ على البيانات
    // -------------------------------------------------------------------------

    @Test
    fun scenario13_roomMigration17To18_preservesData_andCreatesOutboxEventsConflictsAndTriggersV2() = runBlocking {
        val dbName = "test_mig_17_18_${System.currentTimeMillis()}.db"
        val dbFile = app.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) dbFile.delete()

        val schema17File = listOf(
            File("schemas/com.example.data.local.AppDatabase/17.json"),
            File("app/schemas/com.example.data.local.AppDatabase/17.json")
        ).firstOrNull { it.exists() }
        val baseSchemaFile = schema17File ?: listOf(
            File("schemas/com.example.data.local.AppDatabase/14.json"),
            File("app/schemas/com.example.data.local.AppDatabase/14.json")
        ).firstOrNull { it.exists() }
        assertNotNull("يجب وجود ملف المخطط 14.json أو 17.json", baseSchemaFile)
        val needsUpgradeFrom14 = schema17File == null

        val baseSchema = org.json.JSONObject(baseSchemaFile!!.readText()).getJSONObject("database")
        val entities = baseSchema.getJSONArray("entities")
        val setupQueries = baseSchema.optJSONArray("setupQueries")

        val config = SupportSQLiteOpenHelper.Configuration.builder(app)
            .name(dbName)
            .callback(object : SupportSQLiteOpenHelper.Callback(17) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    for (i in 0 until entities.length()) {
                        val ent = entities.getJSONObject(i)
                        val tableName = ent.getString("tableName")
                        val createSql = ent.getString("createSql").replace("\${TABLE_NAME}", tableName)
                        db.execSQL(createSql)
                        val indices = ent.optJSONArray("indices")
                        if (indices != null) {
                            for (j in 0 until indices.length()) {
                                val idxSql = indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", tableName)
                                db.execSQL(idxSql)
                            }
                        }
                    }
                    if (setupQueries != null) {
                        for (i in 0 until setupQueries.length()) {
                            db.execSQL(setupQueries.getString(i))
                        }
                    }
                    if (needsUpgradeFrom14) {
                        AppDatabase.MIGRATION_14_15.migrate(db)
                        AppDatabase.MIGRATION_15_16.migrate(db)
                        AppDatabase.MIGRATION_16_17.migrate(db)
                    }
                    db.execSQL("INSERT INTO categories (id, name, description, parentId, iconName, createdAt, updatedAt, deviceId) VALUES ('c_v17', 'تصنيف قديم 17', '', NULL, 'category', 1000, 1000, NULL)")
                    db.execSQL("INSERT INTO accounts (id, name, type, balance, accountNumber, notes, isDefault, createdAt, updatedAt, deviceId) VALUES ('a_v17', 'خزينة 17', 'CASH', 2500.0, '', '', 1, 1000, 1000, NULL)")
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
            })
            .build()

        val rawHelper = FrameworkSQLiteOpenHelperFactory().create(config)
        rawHelper.writableDatabase.close()
        rawHelper.close()

        val upgradedDb = Room.databaseBuilder(app, AppDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .addMigrations(AppDatabase.MIGRATION_17_18)
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()

        try {
            assertEquals("تصنيف قديم 17", upgradedDb.categoryDao().getAllCategories().first().first { it.id == "c_v17" }.name)
            assertEquals(2500.0, upgradedDb.accountDao().getAccountById("a_v17")!!.balance, 0.001)
            assertEquals(SyncTriggers.TRIGGERS_VERSION, upgradedDb.syncDao().getStateValue(SyncStateEntity.KEY_TRIGGERS_VERSION))

            upgradedDb.categoryDao().insertCategory(CategoryEntity(id = "c_v18", name = "تصنيف 18"))
            assertTrue("يجب تسجيل الصف الجديد في sync_outbox بعد الترقية إلى 18", upgradedDb.syncDao().countPendingOutboxForTable("categories") >= 1)

            upgradedDb.syncDao().upsertConflict(
                SyncConflictEntity(id = "cf_1", type = SyncConflictEntity.TYPE_NEGATIVE_STOCK, entityType = "products", entityId = "p1", titleAr = "مخزون سالب", detailsAr = "تفاصيل")
            )
            assertEquals(1, upgradedDb.syncDao().getUnresolvedConflicts().size)
        } finally {
            upgradedDb.close()
            dbFile.delete()
        }
    }

    // -------------------------------------------------------------------------
    // 14. الربط بضغطة واحدة بحساب Gmail فقط (بدون كلمة مرور إضافية وبدون موافقة يدوية)
    // -------------------------------------------------------------------------

    @Test
    fun scenario14_gmailOnlyOneTapAutoLink_twoDevicesSyncBidirectionallyWithoutPasswordOrApproval() = runBlocking {
        val gmailStoreId = CloudIdentity.deriveStoreIdFromSub("google_sub_simple_shop_01")
        val devA = createNode("dev_gmail_A", "موبايل المالك", 0)
        val devB = createNode("dev_gmail_B", "كاشير المحل", 0)

        // تجهيز صنف وحساب خزينة ومستخدم على الجهاز الأول
        val admin = createAdminUser(devA.db, id = "admin_gmail_simple")
        devA.db.accountDao().insertAccount(AccountEntity(id = "acc_g1", name = "الخزينة", type = "CASH", balance = 1000.0, isDefault = true))
        devA.db.productDao().insertProduct(ProductEntity(id = "p_g1", name = "سماعة بلوتوث", sellPrice = 200.0, buyPrice = 120.0, currentStock = 10.0))

        // 1. الجهاز الأول يربط بحساب Gmail فقط -> ينشئ المتجر ويرفع اللقطة تلقائياً
        val resA = devA.engine.autoConnectWithGmail(
            accessToken = token,
            storeId = gmailStoreId,
            storeName = "متجر البساطة",
            actor = admin
        ).getOrThrow()
        assertEquals(1, resA.storeMeta?.approvedDevices?.size)
        assertEquals(0, resA.storeMeta?.findDevice(devA.id)?.deviceIndex)

        // 2. الجهاز الثاني يربط بنفس حساب Gmail فقط -> ينضم تلقائياً ويسحب كل البيانات بدون أي موافقة أو كلمة مرور
        val resB = devB.engine.autoConnectWithGmail(
            accessToken = token,
            storeId = gmailStoreId,
            storeName = "متجر البساطة"
        ).getOrThrow()
        assertEquals(2, resB.storeMeta?.approvedDevices?.size)
        assertEquals(1, resB.storeMeta?.findDevice(devB.id)?.deviceIndex)
        assertEquals(10.0, devB.db.productDao().getProductById("p_g1")!!.currentStock, 0.001)
        assertEquals(1000.0, devB.db.accountDao().getAccountById("acc_g1")!!.balance, 0.001)

        // 3. الجهاز الثاني يبيع 3 قطع نقداً ثم يتزامن، والجهاز الأول يتزامن -> تطابق تام
        nowMs += 1_000L
        devB.repo.createSale(
            sale = SaleEntity(
                id = "sale_gmail_B_1",
                invoiceNumber = 1000001L,
                totalAmount = 600.0,
                finalAmount = 600.0,
                paidAmount = 600.0,
                paidAtSale = 600.0,
                remainingAmount = 0.0,
                creditAtSale = 0.0,
                accountId = "acc_g1",
                paymentMethod = "CASH",
                notes = "بيع من الجهاز الثاني",
                createdAt = nowMs
            ),
            items = listOf(
                SaleItemEntity(
                    id = "si_g1",
                    saleId = "sale_gmail_B_1",
                    productId = "p_g1",
                    productName = "سماعة بلوتوث",
                    quantity = 3.0,
                    unitPrice = 200.0,
                    buyCost = 120.0,
                    subtotal = 600.0
                )
            ),
            currentUser = admin
        )

        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()

        assertEquals(7.0, devA.db.productDao().getProductById("p_g1")!!.currentStock, 0.001)
        assertEquals(7.0, devB.db.productDao().getProductById("p_g1")!!.currentStock, 0.001)
        assertEquals(1600.0, devA.db.accountDao().getAccountById("acc_g1")!!.balance, 0.001)
        assertEquals(1600.0, devB.db.accountDao().getAccountById("acc_g1")!!.balance, 0.001)
    }
}
