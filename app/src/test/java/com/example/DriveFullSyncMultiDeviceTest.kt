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
 * بين أجهزة متساوية تماماً لشخص واحد عبر جميع جداول متجري الـ30.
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
        var registeredAt: Long,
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
        var currentRegAt = 0L
        var nodeRef: DeviceNode? = null
        val repo = StoreRepository(db = db, deviceIndexProvider = { currentIndex })
        val engine = SyncEngine(
            db = db,
            transport = transport,
            keyStore = ks,
            deviceIdProvider = { id },
            deviceNameProvider = { name },
            deviceIndexProvider = { currentIndex },
            onDeviceIndexAssigned = { assigned ->
                currentIndex = assigned
                nodeRef?.index = assigned
            },
            registeredAtProvider = { currentRegAt },
            onRegisteredAtAssigned = { reg ->
                currentRegAt = reg
                nodeRef?.registeredAt = reg
            },
            clock = { nowMs },
            retryBaseDelayMs = 1L
        )
        runBlocking { db.syncDao().setDeviceId(id) }
        return DeviceNode(id, name, currentIndex, currentRegAt, db, repo, ks, engine).also {
            nodeRef = it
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

    private suspend fun setupBaseStoreAndJoinTwoEqualPeers(): Triple<DeviceNode, DeviceNode, UserEntity> {
        val devA = createNode("dev_peer_A", "جهاز A", 0)
        val devB = createNode("dev_peer_B", "جهاز B", 0)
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

        devA.engine.createNewStore(token, storeId, "متجر النور", syncPassword, admin).getOrThrow()
        nowMs += 1_000L
        val joinOutcome = devB.engine.connectToExistingStore(token, syncPassword).getOrThrow()
        assertTrue("جهاز فارغ جديد ينضم مباشرة دون سؤال", joinOutcome is ConnectToStoreResult.Connected)
        assertEquals(0, devA.index)
        assertEquals(1, devB.index)

        assertEquals(0, IntegrityChecker(devA.db).checkAll().size)
        assertEquals(0, IntegrityChecker(devB.db).checkAll().size)
        return Triple(devA, devB, admin)
    }

    // -------------------------------------------------------------------------
    // 1. جهازان أوفلاين يبيعان من نفس الصنف (10 -> 3 و 4 -> النهائي 3) + تكرار المزامنة
    // -------------------------------------------------------------------------

    @Test
    fun scenario01_twoOfflineDevices_sellSameProduct_convergeToExactStock3_withZeroDuplicatesOnResync() = runBlocking {
        val (devA, devB, admin) = setupBaseStoreAndJoinTwoEqualPeers()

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

        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()

        assertEquals(3.0, devA.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)
        assertEquals(3.0, devB.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)
        assertEquals(11_050.0, devA.db.accountDao().getAccountById("acc_cash")!!.balance, 0.001)
        assertEquals(11_050.0, devB.db.accountDao().getAccountById("acc_cash")!!.balance, 0.001)

        // Idempotency
        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()
        assertEquals(3.0, devA.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)
        assertEquals(3.0, devB.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)
        assertEquals(2, devA.db.saleDao().getAllSales().first().size)
        assertEquals(2, devB.db.saleDao().getAllSales().first().size)

        assertTrue(IntegrityChecker(devA.db).checkAll().isEmpty())
        assertTrue(IntegrityChecker(devB.db).checkAll().isEmpty())
    }

    // -------------------------------------------------------------------------
    // 2. جهازان أوفلاين يسجلان دفعات عملاء وفواتير آجلة -> تطابق الرصيد و runningBalance
    // -------------------------------------------------------------------------

    @Test
    fun scenario02_twoOfflineDevices_recordCustomerPaymentsAndCreditSales_convergeToExactBalanceAndRunningBalance() = runBlocking {
        val (devA, devB, admin) = setupBaseStoreAndJoinTwoEqualPeers()
        val adminB = devB.db.userDao().getUserById(admin.id)!!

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

        assertEquals(1_250.0, devA.db.customerDao().getCustomerById("cust_1")!!.balance, 0.001)
        assertEquals(1_250.0, devB.db.customerDao().getCustomerById("cust_1")!!.balance, 0.001)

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
        val (devA, devB, admin) = setupBaseStoreAndJoinTwoEqualPeers()
        val adminB = devB.db.userDao().getUserById(admin.id)!!

        nowMs += 1_000L
        devA.repo.transferBetweenAccounts("acc_cash", "acc_bank", 2_000.0, "إيداع بنكي", admin)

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
        val (devA, devB, admin) = setupBaseStoreAndJoinTwoEqualPeers()
        val adminB = devB.db.userDao().getUserById(admin.id)!!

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

        devA.engine.syncNow(token).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()
        devA.engine.syncNow(token).getOrThrow()

        assertEquals("VOIDED", devA.db.saleDao().getSaleById("sale_shared_vr")!!.status)
        assertEquals("VOIDED", devB.db.saleDao().getSaleById("sale_shared_vr")!!.status)
        assertEquals(1, devA.db.returnDao().getAllReturns().first().size)
        assertEquals(1, devB.db.returnDao().getAllReturns().first().size)

        assertTrue(devA.db.syncDao().getUnresolvedConflicts().any { it.type == SyncConflictEntity.TYPE_SALE_VOID_RETURN_CONFLICT })
        assertTrue(devB.db.syncDao().getUnresolvedConflicts().any { it.type == SyncConflictEntity.TYPE_SALE_VOID_RETURN_CONFLICT })

        assertTrue(IntegrityChecker(devA.db).checkAll().isEmpty())
        assertTrue(IntegrityChecker(devB.db).checkAll().isEmpty())
    }

    // -------------------------------------------------------------------------
    // 5. جهازان يبيعان آخر قطعة أوفلاين -> مخزون سالب -1 + تنبيه NEGATIVE_STOCK دون حذف أي فاتورة
    // -------------------------------------------------------------------------

    @Test
    fun scenario05_bothDevicesSellLastUnitOffline_allowsNegativeStockMinus1_logsNegativeStockConflict_preservesAllSales() = runBlocking {
        val (devA, devB, admin) = setupBaseStoreAndJoinTwoEqualPeers()
        val adminB = devB.db.userDao().getUserById(admin.id)!!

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
    // 6. ترقيم الفواتير على 3 أجهزة متساوية + كشف وتصحيح تصادم deviceIndex تلقائياً
    // -------------------------------------------------------------------------

    @Test
    fun scenario06_threeEqualPeersInvoiceNumbering_andAutomaticDeviceIndexCollisionResolution_zeroCollisions() = runBlocking {
        val (devA, devB, _) = setupBaseStoreAndJoinTwoEqualPeers()
        nowMs += 1_000L
        val devC = createNode("dev_peer_C", "تابلت المخزن", 0)
        val joinC = devC.engine.connectToExistingStore(token, syncPassword).getOrThrow()
        assertTrue(joinC is ConnectToStoreResult.Connected)

        assertEquals(0, devA.index)
        assertEquals(1, devB.index)
        assertEquals(2, devC.index)

        // اختبار حتمي لتصادم deviceIndex: جهازان أخذا نفس الرقم (1) بالصدفة أثناء انضمام متزامن ->
        // الأقدم بـ (registeredAt, deviceId) يحتفظ برقم 1 والأحدث يُعاد تعيينه تلقائياً إلى أقل رقم فارغ (2)
        val colliding = listOf(
            CloudDevice(deviceId = "d_first", name = "الأول", deviceIndex = 0, registeredAt = 1000L),
            CloudDevice(deviceId = "d_older", name = "الأقدم", deviceIndex = 1, registeredAt = 2000L),
            CloudDevice(deviceId = "d_newer", name = "الأحدث", deviceIndex = 1, registeredAt = 3000L)
        )
        val resolved = SyncEngine.resolveDeviceIndexCollisions(colliding)
        assertEquals(0, resolved.first { it.deviceId == "d_first" }.deviceIndex)
        assertEquals(1, resolved.first { it.deviceId == "d_older" }.deviceIndex)
        assertEquals(2, resolved.first { it.deviceId == "d_newer" }.deviceIndex)
        assertEquals(3, resolved.map { it.deviceIndex }.toSet().size)

        // اختبار end-to-end على Drive: حقن ملف device_<id>.json مشفّر لجهاز أحدث بنفس deviceIndex=1
        // عند مزامنة الجهاز الأحدث يكتشف التصادم ويعيد تعيين نفسه تلقائياً لرقم فريد!
        val devRace = createNode("dev_race_newer", "جهاز متصادم", 1)
        devRace.registeredAt = nowMs + 50_000L
        devRace.engine.connectToExistingStore(token, syncPassword).getOrThrow()
        val collidedState = RemoteDeviceState(
            deviceId = devRace.id,
            deviceName = devRace.name,
            deviceIndex = 1, // تصادم مقصود مع devB (index=1, registeredAt أقدم)
            registeredAt = nowMs + 50_000L,
            lastSeenAt = nowMs + 50_000L
        )
        val devRaceKey = devRace.keyStore.loadKey()!!
        val collidedEnc = SyncCrypto.encryptEnvelope(
            keyBytes = devRaceKey,
            plaintext = DriveProtocolCodec.encodeRemoteDeviceState(collidedState),
            keyVersion = 1,
            deviceId = devRace.id,
            seq = 0L,
            payloadType = "DEVICE_STATE"
        )
        val existingRaceState = transport.listFiles(token).files
            .firstOrNull { it.name == DriveProtocolCodec.deviceStateFileName(devRace.id) }
        transport.uploadFile(
            accessToken = token,
            name = DriveProtocolCodec.deviceStateFileName(devRace.id),
            mimeType = DriveProtocolCodec.MIME_MSYNC,
            bytes = collidedEnc,
            existingFileId = existingRaceState?.id
        )
        devRace.index = 1
        devRace.engine.syncNow(token).getOrThrow()
        assertNotEquals("الجهاز الأحدث يجب إعادة تعيينه بعيداً عن index=1 المحجوز للأقدم", 1, devRace.index)
        assertTrue(devRace.index in 3..35)

        // توليد 50 رقم فاتورة من كل جهاز (0, 1, 2) -> صفر تضارب بين 150 فاتورة
        val allNumbers = mutableSetOf<Long>()
        var maxA: Long? = null
        var maxB: Long? = null
        var maxC: Long? = null
        for (seq in 1..50) {
            maxA = InvoiceNumbering.nextNumber(devA.index, maxA, 1001L)
            maxB = InvoiceNumbering.nextNumber(devB.index, maxB, 1001L)
            maxC = InvoiceNumbering.nextNumber(devC.index, maxC, 1001L)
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
        val (devA, devB, _) = setupBaseStoreAndJoinTwoEqualPeers()

        devA.db.categoryDao().insertCategory(CategoryEntity(id = "cat_retry", name = "تصنيف إعادة المحاولة"))
        transport.queuedHttpErrors.addLast(429)
        transport.queuedHttpErrors.addLast(503)
        val retryRes = devA.engine.syncNow(token)
        assertTrue("يجب نجاح المزامنة بعد backoff لـ 429 و 503: ${retryRes.exceptionOrNull()}", retryRes.isSuccess)

        val segmentName = transport.inspectAllRawFiles().keys.first { it.startsWith("log_${devA.id}_") }
        transport.corruptOnceFileNames.add(segmentName)

        val firstPull = devB.engine.syncNow(token).getOrThrow()
        assertTrue("يجب تسجيل تخطي الملف التالف", firstPull.corruptFilesSkipped >= 1)
        assertNull(devB.db.categoryDao().getAllCategories().first().firstOrNull { it.id == "cat_retry" })

        val secondPull = devB.engine.syncNow(token).getOrThrow()
        assertEquals(0, secondPull.corruptFilesSkipped)
        assertNotNull(devB.db.categoryDao().getAllCategories().first().firstOrNull { it.id == "cat_retry" })

        devB.db.categoryDao().insertCategory(CategoryEntity(id = "cat_crash_up", name = "تصنيف بعد انقطاع"))
        transport.failAfterUploads = transport.uploadCounter.get()
        val failedPush = devB.engine.syncNow(token)
        assertTrue(failedPush.isFailure)
        assertTrue(devB.db.syncDao().countPendingOutbox() > 0)

        transport.failAfterUploads = null
        assertTrue(devB.engine.syncNow(token).isSuccess)
        assertTrue(devA.engine.syncNow(token).isSuccess)
        assertNotNull(devA.db.categoryDao().getAllCategories().first().firstOrNull { it.id == "cat_crash_up" })
    }

    // -------------------------------------------------------------------------
    // 8. الاختيار الأولي عند وجود بيانات محلية وسحابية مع نسخة احتياطية آمنة وإلغاء آمن
    // -------------------------------------------------------------------------

    @Test
    fun scenario08_initialSyncBothHaveData_triggersChoice_createsSafetyBackup_andCancelChangesNothing() = runBlocking {
        val (devA, _, _) = setupBaseStoreAndJoinTwoEqualPeers()

        // جهاز جديد C عليه بيانات محلية فعلية (منتج محلي) والسحابة عليها بيانات المتجر (prod_1)
        val devC = createNode("dev_both_C", "جهاز عليه بيانات", 0)
        devC.db.productDao().insertProduct(ProductEntity(id = "local_only_prod", name = "منتج محلي على C", sellPrice = 77.0))

        // 1) الربط بدون اختيار -> يرجع NeedsInitialChoice دون تعديل أي بيانات
        val promptRes = devC.engine.connectToExistingStore(token, syncPassword).getOrThrow()
        assertTrue("يجب إرجاع NeedsInitialChoice عند وجود بيانات على الطرفين", promptRes is ConnectToStoreResult.NeedsInitialChoice)
        val conflict = (promptRes as ConnectToStoreResult.NeedsInitialChoice).conflict
        assertTrue(conflict.localSummary.productsCount >= 1)
        assertTrue(conflict.cloudSummary.productsCount >= 1)

        // 2) اختيار CANCEL -> لا يغيّر شيئاً في الجهاز ولا السحابة
        val filesBeforeCancel = transport.inspectAllRawFiles().keys.toSet()
        val cancelRes = devC.engine.connectToExistingStore(
            accessToken = token,
            syncPassword = syncPassword,
            initialChoice = InitialSyncChoice.CANCEL
        ).getOrThrow()
        assertTrue(cancelRes is ConnectToStoreResult.Cancelled)
        assertNotNull(devC.db.productDao().getProductById("local_only_prod"))
        assertNull(devC.db.productDao().getProductById("prod_1"))
        assertEquals(filesBeforeCancel, transport.inspectAllRawFiles().keys.toSet())

        // 3) اختيار USE_CLOUD -> ينشئ نسخة احتياطية محلية تلقائياً أولاً ثم يستبدل بيانات C ببيانات السحابة
        var backupCalls = 0
        val useCloudRes = devC.engine.connectToExistingStore(
            accessToken = token,
            syncPassword = syncPassword,
            initialChoice = InitialSyncChoice.USE_CLOUD,
            createSafetyBackup = {
                backupCalls++
                "/storage/emulated/0/Matgari/safety_before_use_cloud.db"
            }
        ).getOrThrow()
        assertTrue(useCloudRes is ConnectToStoreResult.Connected)
        assertEquals(1, backupCalls)
        assertEquals("/storage/emulated/0/Matgari/safety_before_use_cloud.db", (useCloudRes as ConnectToStoreResult.Connected).safetyBackupPath)
        assertNull(devC.db.productDao().getProductById("local_only_prod"))
        assertNotNull(devC.db.productDao().getProductById("prod_1"))

        // 4) جهاز جديد D عليه بيانات محلية ويختار UPLOAD_LOCAL -> ينشئ نسخة احتياطية أولاً ثم يستبدل السحابة ببيانات D
        val devD = createNode("dev_upload_D", "جهاز رافع", 0)
        createAdminUser(devD.db, id = "admin_D")
        devD.db.productDao().insertProduct(ProductEntity(id = "prod_from_D", name = "منتج D المعتمد", sellPrice = 333.0))
        var uploadBackupCalls = 0
        val uploadLocalRes = devD.engine.connectToExistingStore(
            accessToken = token,
            syncPassword = syncPassword,
            initialChoice = InitialSyncChoice.UPLOAD_LOCAL,
            createSafetyBackup = {
                uploadBackupCalls++
                "/storage/emulated/0/Matgari/safety_before_upload_local.db"
            }
        ).getOrThrow()
        assertTrue(uploadLocalRes is ConnectToStoreResult.Connected)
        assertEquals(1, uploadBackupCalls)
        assertEquals("/storage/emulated/0/Matgari/safety_before_upload_local.db", (uploadLocalRes as ConnectToStoreResult.Connected).safetyBackupPath)

        // جهاز فارغ E ينضم بعد UPLOAD_LOCAL -> يستقبل بيانات D
        val devE = createNode("dev_verify_E", "جهاز التحقق E", 0)
        assertTrue(devE.engine.connectToExistingStore(token, syncPassword).getOrThrow() is ConnectToStoreResult.Connected)
        assertNotNull(devE.db.productDao().getProductById("prod_from_D"))
        assertNull(devE.db.productDao().getProductById("prod_1"))
    }

    // -------------------------------------------------------------------------
    // 9. التشفير E2EE: كلمة مرور خاطئة، صفر نص مقروء على Drive، وتدوير المفتاح من أي جهاز
    // -------------------------------------------------------------------------

    @Test
    fun scenario09_e2ee_wrongPasswordRejected_zeroPlaintextOnDrive_andPasswordRotationWorks() = runBlocking {
        val (devA, devB, admin) = setupBaseStoreAndJoinTwoEqualPeers()

        val secretProductName = "ساعة_ذهبية_سرية_XYZ987"
        val secretCustomerName = "عميل_سري_فريد_QWE654"
        val secretPhone = "01099887755"
        devA.db.productDao().insertProduct(ProductEntity(id = "prod_sec", name = secretProductName, categoryId = "cat_1", sellPrice = 4321.0))
        devA.db.customerDao().insertCustomer(CustomerEntity(id = "cust_sec", name = secretCustomerName, phone = secretPhone, balance = 0.0))
        devA.engine.syncNow(token).getOrThrow()

        val allRawFiles = transport.inspectAllRawFiles()
        assertTrue(allRawFiles.isNotEmpty())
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
            if (fileName == DriveProtocolCodec.STORE_META_FILE_NAME || fileName.startsWith("device_")) {
                val text = String(rawBytes, Charsets.UTF_8)
                assertFalse(text.contains(syncPassword))
                assertFalse(text.contains(secretProductName))
                assertFalse(text.contains(secretCustomerName))
                continue
            }
            val rawAsUtf8 = String(rawBytes, Charsets.ISO_8859_1)
            for (secret in forbiddenPlaintextStrings) {
                assertFalse("نص غير مشفّر ($secret) ظهر داخل الملف $fileName على Drive!", rawAsUtf8.contains(secret))
            }
        }

        // كلمة مرور خاطئة تُرفض دون تعديل القاعدة المحلية
        val devWrong = createNode("dev_wrong_pass", "جهاز بكلمة خاطئة", 0)
        devWrong.db.categoryDao().insertCategory(CategoryEntity(id = "local_keep", name = "بيانات محلية أصلية"))
        val wrongRes = devWrong.engine.connectToExistingStore(token, "WrongPassword!999")
        assertTrue(wrongRes.isFailure)
        assertTrue(wrongRes.exceptionOrNull()?.message?.contains("SYNC_PASSWORD_INVALID") == true)
        assertNotNull(devWrong.db.categoryDao().getAllCategories().first().firstOrNull { it.id == "local_keep" })

        // تدوير كلمة مرور المزامنة (keyVersion 1 -> 2)
        val newPassword = "Rotated#StrongPass!2027"
        val rotatedMeta = devA.engine.changeSyncPassword(token, newPassword).getOrThrow()
        assertEquals(2, rotatedMeta.keyVersion)

        val staleSync = devB.engine.syncNow(token)
        assertTrue(staleSync.isFailure)
        assertTrue(staleSync.exceptionOrNull()?.message?.contains("SYNC_KEY_ROTATED") == true)

        devB.engine.updateLocalSyncPasswordAfterRotation(token, newPassword).getOrThrow()
        assertTrue(devB.engine.syncNow(token).isSuccess)
        assertEquals(secretProductName, devB.db.productDao().getProductById("prod_sec")?.name)
    }

    // -------------------------------------------------------------------------
    // 10. تدقيق الحمولة الأمنية عبر الـ30 جدولاً
    // -------------------------------------------------------------------------

    @Test
    fun scenario10_securityPayloadAudit_all30Tables_neverEmitForbiddenColumns() {
        assertEquals(10, SyncTableRegistry.MASTER_TABLES.size)
        assertEquals(21, SyncTableRegistry.OPERATIONAL_TABLES.size)
        assertEquals(1, SyncTableRegistry.EVENT_TABLES.size)
        assertEquals(32, SyncTableRegistry.ALL_TABLES.size)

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
        assertTrue(caughtOnNonUser)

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
            assertTrue("يجب رمي SecurityException عند وجود $forbiddenKey", caughtForbidden)
        }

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
            assertFalse(encodedSale.has(col))
        }
    }

    // -------------------------------------------------------------------------
    // 11. حراسة الخلفية (ReauthRequired)
    // -------------------------------------------------------------------------

    @Test
    fun scenario11_backgroundSync_whenDriveAuthRequiresReauth_stopsCleanlyWithReauthRequired() = runBlocking {
        val devA = createNode("dev_bg_A", "جهاز A", 0)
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
    // 12. اختبار الأداء: سحب وتطبيق 20,000 عملية بدفعات
    // -------------------------------------------------------------------------

    @Test
    fun scenario12_performance_pullAndApply20000OperationsInChunks_succeedsQuickly() = runBlocking(Dispatchers.IO) {
        val devTarget = createNode("dev_perf_target", "جهاز الأداء", 1)
        val salt = SyncCrypto.generateSalt()
        val keyBytes = SyncCrypto.deriveKey(syncPassword, salt)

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
            isSnapshot = false,
            sourceFileName = DriveProtocolCodec.logSegmentFileName("dev_perf_src", 1L),
            chunkSize = 500
        )
        val elapsedMs = System.currentTimeMillis() - startMs

        assertEquals(totalOps, applyReport.appliedCount)
        assertEquals(totalOps, devTarget.db.categoryDao().getAllCategories().first().size)
        assertTrue("تطبيق 20,000 عملية يجب أن يكتمل بسلاسة (الزمن: ${elapsedMs}ms)", elapsedMs < 30_000L)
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
            .addMigrations(AppDatabase.MIGRATION_17_18, AppDatabase.MIGRATION_18_19, AppDatabase.MIGRATION_19_20, AppDatabase.MIGRATION_20_21, AppDatabase.MIGRATION_21_22, AppDatabase.MIGRATION_22_23, AppDatabase.MIGRATION_23_24, AppDatabase.MIGRATION_24_25, AppDatabase.MIGRATION_25_26, AppDatabase.MIGRATION_26_27, AppDatabase.MIGRATION_27_28, AppDatabase.MIGRATION_28_29, AppDatabase.MIGRATION_29_30)
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()

        try {
            assertEquals("تصنيف قديم 17", upgradedDb.categoryDao().getAllCategories().first().first { it.id == "c_v17" }.name)
            assertEquals(2500.0, upgradedDb.accountDao().getAccountById("a_v17")!!.balance, 0.001)
            assertEquals(SyncTriggers.TRIGGERS_VERSION, upgradedDb.syncDao().getStateValue(SyncStateEntity.KEY_TRIGGERS_VERSION))

            upgradedDb.categoryDao().insertCategory(CategoryEntity(id = "c_v18", name = "تصنيف 18"))
            assertTrue(upgradedDb.syncDao().countPendingOutboxForTable("categories") >= 1)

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
    // 14. فك الربط يحفظ البيانات المحلية + حذف السحابة يوقف باقي الأجهزة بأمان + ترقية البروتوكول القديم v2
    // -------------------------------------------------------------------------

    @Test
    fun scenario14_unlinkKeepsLocalData_deleteCloudStopsOtherPeersGracefully_andLegacyStoreResetCreatesBackup() = runBlocking {
        val devA = createNode("dev_lc_A", "جهاز A", 0)
        val devB = createNode("dev_lc_B", "جهاز B", 0)
        val admin = createAdminUser(devA.db, id = "admin_lc")
        devA.db.productDao().insertProduct(ProductEntity(id = "prod_keep", name = "منتج مهم", sellPrice = 250.0, currentStock = 5.0))

        val prefsA = CloudSyncPrefs(app).apply { clear() }
        val mgrA = CloudSyncManager(
            appContext = app,
            identityProvider = FakeIdentityProvider(configured = true).apply { setIdentityForTest(CloudIdentity(storeId, "owner@gmail.com")) },
            driveAuthProvider = FakeDriveAuthProvider(),
            deviceIdentity = DeviceIdentity(app),
            prefs = prefsA,
            keyStore = devA.keyStore,
            syncEngine = devA.engine
        )
        val mgrB = CloudSyncManager(
            appContext = app,
            identityProvider = FakeIdentityProvider(configured = true).apply { setIdentityForTest(CloudIdentity(storeId, "owner@gmail.com")) },
            driveAuthProvider = FakeDriveAuthProvider(),
            deviceIdentity = DeviceIdentity(app),
            prefs = CloudSyncPrefs(app).apply { clear() },
            keyStore = devB.keyStore,
            syncEngine = devB.engine
        )

        mgrA.createStoreWithPassword("متجر المالك", syncPassword, admin).getOrThrow()
        assertTrue(mgrB.joinStoreWithPassword(syncPassword).getOrThrow() is ConnectToStoreResult.Connected)
        assertNotNull(devB.db.productDao().getProductById("prod_keep"))

        // 1) فك الربط على A يبقي البيانات المحلية وملفات Drive كما هي
        mgrA.unlinkThisDevice().getOrThrow()
        assertFalse(mgrA.state.value.isLinkedActive)
        assertNotNull("فك الربط يجب ألا يحذف البيانات المحلية", devA.db.productDao().getProductById("prod_keep"))
        assertTrue("فك الربط لا يحذف ملفات السحابة", transport.inspectAllRawFiles().isNotEmpty())

        // إعادة ربط A ثم حذف بيانات المزامنة من Google Drive
        mgrA.identityProvider = FakeIdentityProvider(configured = true).apply { setIdentityForTest(CloudIdentity(storeId, "owner@gmail.com")) }
        mgrA.joinStoreWithPassword(syncPassword).getOrThrow()
        mgrA.resolveInitialSyncChoice(InitialSyncChoice.USE_CLOUD).getOrThrow()

        val deletedCount = mgrA.deleteCloudSyncDataAndUnlink().getOrThrow()
        assertTrue(deletedCount > 0)
        assertTrue("حذف السحابة يمسح ملفات Drive للمزامنة", transport.inspectAllRawFiles().isEmpty())
        assertNotNull("البيانات المحلية على A تبقى سليمة بعد حذف السحابة", devA.db.productDao().getProductById("prod_keep"))

        // 2) الجهاز B المرتبط يحاول المزامنة -> يتوقف بأمان بدون انهيار ويعرض «تم حذف بيانات المزامنة من Google Drive»
        val syncAfterDelete = mgrB.syncNow(manual = true)
        assertTrue(syncAfterDelete.isFailure)
        assertTrue(mgrB.state.value.isCloudDataDeleted)
        assertFalse(mgrB.state.value.autoSyncEnabled)
        assertEquals("تم حذف بيانات المزامنة من Google Drive", mgrB.state.value.errorMessageAr)
        assertNotNull("البيانات المحلية على B تبقى سليمة", devB.db.productDao().getProductById("prod_keep"))

        // يمكن لـ B إعادة الرفع بنجاح
        mgrB.reuploadAfterCloudDeleted("متجر المالك", syncPassword).getOrThrow()
        assertTrue(mgrB.state.value.isLinkedActive)
        assertFalse(mgrB.state.value.isCloudDataDeleted)

        // 3) محاكاة متجر قديم protocolVersion = 2 على Drive -> يُكتشف كـ LegacyStore ويُصفّر بعد أخذ نسخة احتياطية آمنة
        val legacyJson = """{"storeId":"legacy_id","name":"متجر قديم","protocolVersion":2,"keyVersion":1,"saltBase64":"AAAA","keyCheckCiphertextBase64":"BBBB","approvedDevices":[]}"""
        val existingMeta = transport.listFiles(token).files
            .firstOrNull { it.name == DriveProtocolCodec.STORE_META_FILE_NAME }
        transport.uploadFile(token, DriveProtocolCodec.STORE_META_FILE_NAME, DriveProtocolCodec.MIME_JSON, legacyJson.toByteArray(), existingMeta?.id)

        val inspection = devA.engine.inspectRemoteStore(token).getOrThrow()
        assertTrue("يجب اكتشاف البروتوكول القديم كـ LegacyStore", inspection is RemoteStoreInspection.LegacyStore)

        mgrA.identityProvider = FakeIdentityProvider(configured = true).apply { setIdentityForTest(CloudIdentity(storeId, "owner@gmail.com")) }
        var legacyBackupCalled = false
        mgrA.safetyBackupCreator = {
            legacyBackupCalled = true
            "/storage/emulated/0/Matgari/pre_legacy_reset.db"
        }
        val resetOutcome = mgrA.resetLegacyStoreAndStartFresh("متجر جديد", syncPassword).getOrThrow()
        assertTrue("يجب إنشاء نسخة احتياطية تلقائية قبل حذف بيانات المزامنة القديمة", legacyBackupCalled)
        assertEquals("/storage/emulated/0/Matgari/pre_legacy_reset.db", resetOutcome.safetyBackupPath)
        assertEquals(CloudStoreMeta.CURRENT_PROTOCOL_VERSION, resetOutcome.storeMeta.protocolVersion)
        assertTrue(mgrA.state.value.isLinkedActive)
    }

    @Test
    fun scenario15_deviceA_uploadsMultipleSegments_localWipe_thenNewSale_deviceBReceivesNewSaleAndSeqIncreases() = runBlocking {
        val (devA, devB, admin) = setupBaseStoreAndJoinTwoEqualPeers()

        // Device A uploads 3 separate segments and Device B receives them
        for (i in 1..3) {
            nowMs += 1_000L
            val saleId = "sale_pre_wipe_$i"
            devA.repo.createSale(
                sale = SaleEntity(
                    id = saleId,
                    invoiceNumber = 2000L + i,
                    totalAmount = 150.0,
                    finalAmount = 150.0,
                    paidAmount = 150.0,
                    paidAtSale = 150.0,
                    remainingAmount = 0.0,
                    accountId = "acc_cash",
                    paymentMethod = "نقدي",
                    userId = admin.id,
                    createdAt = nowMs
                ),
                items = listOf(
                    SaleItemEntity(
                        id = "si_pre_wipe_$i",
                        saleId = saleId,
                        productId = "prod_1",
                        productName = "شاحن سريع 65W",
                        quantity = 1.0,
                        unitPrice = 150.0,
                        buyCost = 100.0,
                        subtotal = 150.0
                    )
                ),
                currentUser = admin
            )
            devA.engine.syncNow(token).getOrThrow()
        }

        devB.engine.syncNow(token).getOrThrow()
        assertEquals(3, devB.db.saleDao().getAllSales().first().size)

        val seqBeforeWipe = devA.db.syncDao().getStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ)
        assertTrue("Expected at least 3 uploaded segments before wipe (got $seqBeforeWipe)", seqBeforeWipe >= 3L)

        // Device A performs local wipe -> segment sequence MUST NOT reset to 0
        nowMs += 1_000L
        devA.repo.clearOperationalData(admin)
        assertEquals(0, devA.db.saleDao().getAllSales().first().size)
        assertEquals(
            "KEY_LOCAL_SEGMENT_SEQ must never be reset on local wipe",
            seqBeforeWipe,
            devA.db.syncDao().getStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ)
        )

        // Device A creates a new sale after local wipe and syncs
        nowMs += 1_000L
        devA.db.productDao().insertProduct(
            ProductEntity(
                id = "prod_post_wipe",
                name = "منتج بعد المسح",
                buyPrice = 20.0,
                sellPrice = 50.0,
                currentStock = 5.0
            )
        )
        devA.repo.createSale(
            sale = SaleEntity(
                id = "sale_post_wipe_1",
                invoiceNumber = 3001L,
                totalAmount = 50.0,
                finalAmount = 50.0,
                paidAmount = 50.0,
                paidAtSale = 50.0,
                remainingAmount = 0.0,
                accountId = "acc_cash",
                paymentMethod = "نقدي",
                userId = admin.id,
                createdAt = nowMs
            ),
            items = listOf(
                SaleItemEntity(
                    id = "si_post_wipe_1",
                    saleId = "sale_post_wipe_1",
                    productId = "prod_post_wipe",
                    productName = "منتج بعد المسح",
                    quantity = 1.0,
                    unitPrice = 50.0,
                    buyCost = 20.0,
                    subtotal = 50.0
                )
            ),
            currentUser = admin
        )
        devA.engine.syncNow(token).getOrThrow()

        val seqAfterWipe = devA.db.syncDao().getStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ)
        assertTrue(
            "KEY_LOCAL_SEGMENT_SEQ must strictly increase after post-wipe upload (before=$seqBeforeWipe, after=$seqAfterWipe)",
            seqAfterWipe > seqBeforeWipe
        )

        // Device B MUST receive the new sale AND retain all 3 prior sales
        devB.engine.syncNow(token).getOrThrow()
        assertNotNull("Device B must receive post-wipe sale from Device A", devB.db.saleDao().getSaleById("sale_post_wipe_1"))
        assertNotNull("Device B must retain pre-wipe sale 1", devB.db.saleDao().getSaleById("sale_pre_wipe_1"))
        assertNotNull("Device B must retain pre-wipe sale 2", devB.db.saleDao().getSaleById("sale_pre_wipe_2"))
        assertNotNull("Device B must retain pre-wipe sale 3", devB.db.saleDao().getSaleById("sale_pre_wipe_3"))
        assertEquals(4, devB.db.saleDao().getAllSales().first().size)
    }
}
