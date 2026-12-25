package com.example.cloud.lan

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.MatgariApp
import com.example.cloud.SyncEngine
import com.example.cloud.SyncKeyStore
import com.example.cloud.SyncLogLine
import com.example.cloud.SyncTableRegistry
import com.example.data.local.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.CategoryEntity
import com.example.data.model.CustomerEntity
import com.example.data.model.LanDeviceRole
import com.example.data.model.LanRejectedOperationEntity
import com.example.data.model.LanSyncLogEntity
import com.example.data.model.Permissions
import com.example.data.model.ProductEntity
import com.example.data.model.SaleEntity
import com.example.data.model.SaleItemEntity
import com.example.data.model.StockMovementEntity
import com.example.data.model.StoreSettingsEntity
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.data.repository.StoreRepository
import com.example.ui.MainViewModel
import com.example.util.SecurityUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * اختبارات موثوقية وتقوية المزامنة المحلية (LAN) وحماية البيانات:
 * 1) ربط جهاز جديد بمتجر فيه بيانات قديمة: نقل لقطة كاملة متسقة قبل التزايدية،
 *    وعدم مسح بيانات الجهاز الفرعي دون تأكيد صريح ونجاح نسخة احتياطية موثقة.
 * 2) تبديل المستخدم قبل المزامنة: يُقيَّم التغيير بالمستخدم الذي نفّذه وقت الحدوث (`actorUserId`)،
 *    لا المستخدم الحالي وقت المزامنة.
 * 3) رفض فاتورة بيع كاملة كوحدة واحدة: تبقى محفوظة على الجهازين، وتظهر للمدير
 *    بإجراءي «إعادة المحاولة» و«قبول».
 * 4) إعادة اكتشاف عنوان الجهاز الرئيسي تلقائياً عبر NSD عند تعذّر الوصول للـ IP القديم.
 * 5) منع مسح البيانات (`executeResetOperationalData` / `executeClearAllStoreData`)
 *    إذا فشلت نسخة `pre_clear` مع إظهار السبب الواضح.
 * 6) الترقية غير الهدّامة `MIGRATION_29_30`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LanReliabilityAndHardeningTest {

    private lateinit var app: MatgariApp
    private val openDbs = mutableListOf<AppDatabase>()
    private val tempFiles = mutableListOf<File>()
    private var nowMs = System.currentTimeMillis() + 120_000L

    private val storeId = "store_reliability_test"

    private class TestNode(
        val id: String,
        val name: String,
        var index: Int,
        var activeUserId: String,
        val db: AppDatabase,
        val repo: StoreRepository,
        val prefs: LanSyncPrefs,
        val pairingManager: LanPairingManager,
        val coordinator: LanSyncCoordinator
    )

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        openDbs.forEach { runCatching { it.close() } }
        openDbs.clear()
        tempFiles.forEach { runCatching { it.delete() } }
        tempFiles.clear()
    }

    private fun createNode(
        id: String,
        name: String,
        initialIndex: Int = 0,
        safetyBackupCreator: (String) -> Result<File> = { tag ->
            val f = File(app.cacheDir, "test_backup_${tag}_${UUID.randomUUID()}.db")
            f.writeBytes(byteArrayOf(1, 2, 3, 4))
            tempFiles.add(f)
            Result.success(f)
        }
    ): TestNode {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        openDbs.add(db)

        val prefsName = "prefs_rel_${id}_${UUID.randomUUID()}"
        app.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().commit()
        val lanPrefs = LanSyncPrefs(app, prefsName)
        val pairingManager = LanPairingManager(clock = { nowMs })

        var currentIndex = initialIndex
        var nodeRef: TestNode? = null
        val repo = StoreRepository(db = db, deviceIndexProvider = { currentIndex })
        val coordinator = LanSyncCoordinator(
            db = db,
            prefs = lanPrefs,
            deviceIdProvider = { id },
            deviceNameProvider = { name },
            deviceIndexProvider = { currentIndex },
            onDeviceIndexAssigned = {
                currentIndex = it
                nodeRef?.index = it
            },
            storeIdProvider = { storeId },
            pairingManager = pairingManager,
            currentUserIdProvider = { nodeRef?.activeUserId },
            safetyBackupCreator = safetyBackupCreator,
            clock = { nowMs }
        )

        return TestNode(
            id = id,
            name = name,
            index = initialIndex,
            activeUserId = "admin_user",
            db = db,
            repo = repo,
            prefs = lanPrefs,
            pairingManager = pairingManager,
            coordinator = coordinator
        ).also { nodeRef = it }
    }

    private fun inMemoryTransport(hub: TestNode): LanClientTransport = object : LanClientTransport {
        override suspend fun send(request: LanRequest): LanResponse {
            return hub.coordinator.handleHubRequest(request)
        }
    }

    private suspend fun seedStore(node: TestNode, productPrice: Double = 100.0, stock: Double = 20.0): Triple<UserEntity, UserEntity, ProductEntity> {
        val admin = UserEntity(
            id = "admin_user",
            username = "admin",
            fullName = "المدير العام",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            isActive = true
        )
        val limitedSales = UserEntity(
            id = "sales_limited",
            username = "cashier1",
            fullName = "بائع محدود",
            role = UserRole.SALES.name,
            permissions = listOf(Permissions.POS_SELL).joinToString(","),
            isActive = true
        )
        val cat = CategoryEntity(id = "cat_1", name = "عام")
        val acc = AccountEntity(id = "acc_cash", name = "الخزينة الرئيسية", type = "CASH", balance = 0.0, isDefault = true)
        val cust = CustomerEntity(id = "cust_1", name = "أحمد عميل", balance = 0.0)
        val prod = ProductEntity(
            id = "prod_1",
            name = "صنف رئيسي",
            categoryId = "cat_1",
            buyPrice = 60.0,
            sellPrice = productPrice,
            currentStock = stock
        )

        node.db.syncDao().setDeviceId(node.id)
        node.db.syncDao().setActiveUserId(admin.id)
        node.db.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1, storeName = "متجر الثقة"))
        node.db.userDao().insertUser(admin)
        node.db.userDao().insertUser(limitedSales)
        node.db.categoryDao().insertCategory(cat)
        node.db.accountDao().insertAccount(acc)
        node.db.customerDao().insertCustomer(cust)
        node.db.productDao().insertProduct(prod)
        node.db.stockMovementDao().insertMovement(
            StockMovementEntity(
                id = "sm_open_prod_1",
                productId = prod.id,
                productName = prod.name,
                type = "OPENING",
                quantityChange = stock,
                remainingStockAfter = stock,
                notes = "رصيد افتتاحي",
                date = nowMs - 1_000L
            )
        )
        return Triple(admin, limitedSales, prod)
    }

    private suspend fun pairPeer(hub: TestNode, peer: TestNode, role: LanDeviceRole) {
        val session = hub.pairingManager.createSession(
            hubDeviceId = hub.id,
            hubDeviceName = hub.name,
            storeId = storeId,
            host = "192.168.1.50",
            port = 9444,
            certFingerprintSha256 = "AA:BB:CC:DD",
            targetDeviceRole = role
        )
        val res = peer.coordinator.pairWithHub(session, inMemoryTransport(hub))
        assertTrue("فشل الربط: ${res.messageAr}", res.ok)
    }

    private fun buildSale(saleId: String, invNum: Long, userId: String, product: ProductEntity, qty: Double = 2.0): Pair<SaleEntity, List<SaleItemEntity>> {
        val total = product.sellPrice * qty
        val sale = SaleEntity(
            id = saleId,
            invoiceNumber = invNum,
            customerId = "cust_1",
            customerName = "أحمد عميل",
            totalAmount = total,
            finalAmount = total,
            paidAmount = total / 2.0,
            remainingAmount = total / 2.0,
            paidAtSale = total / 2.0,
            creditAtSale = total / 2.0,
            paymentMethod = "نقدي + آجل",
            accountId = "acc_cash",
            userId = userId,
            userName = "بائع",
            createdAt = nowMs
        )
        val item = SaleItemEntity(
            id = "si_$saleId",
            saleId = saleId,
            productId = product.id,
            productName = product.name,
            unitPrice = product.sellPrice,
            buyCost = product.buyPrice,
            quantity = qty,
            subtotal = total
        )
        return sale to listOf(item)
    }

    @Test
    fun newDevicePairing_transfersConsistentSnapshot_andProtectsExistingLocalData() = runBlocking {
        val hub = createNode("hub_snap", "جهاز المدير", initialIndex = 1)
        val (admin, _, prod) = seedStore(hub, productPrice = 150.0, stock = 18.0)

        // Create an existing historical sale on Hub BEFORE pairing the new device
        val (sale, items) = buildSale("sale_hist_1", 10001L, admin.id, prod, qty = 3.0)
        hub.repo.createSale(sale, items, emptyMap(), admin)
        val expectedHubStock = hub.db.productDao().getProductById("prod_1")!!.currentStock
        assertEquals(15.0, expectedHubStock, 0.001)

        // 1) Empty new Peer pairs and pulls full consistent snapshot
        val emptyPeer = createNode("peer_empty", "كاشير جديد")
        emptyPeer.db.syncDao().setDeviceId(emptyPeer.id)
        pairPeer(hub, emptyPeer, LanDeviceRole.CASHIER)
        assertTrue("يجب تحديد حاجة الجهاز الجديد للقطة كاملة", emptyPeer.prefs.needsInitialSnapshot)

        val blockedSync = emptyPeer.coordinator.syncWithHub(inMemoryTransport(hub))
        assertFalse("يجب منع المزامنة التزايدية قبل إتمام اللقطة الكاملة", blockedSync.ok)

        val snapRes = emptyPeer.coordinator.pullAndApplyInitialSnapshot(
            transport = inMemoryTransport(hub),
            userConfirmedOverwrite = false
        )
        assertTrue("فشل سحب اللقطة الكاملة: ${snapRes.messageAr}", snapRes.ok)
        assertFalse("يجب إزالة علامة الحاجة للقطة بعد اكتمالها", emptyPeer.prefs.needsInitialSnapshot)
        assertEquals("يجب انتقال المنتج القديم للقطة", "صنف رئيسي", emptyPeer.db.productDao().getProductById("prod_1")?.name)
        assertEquals("يجب تطابق المخزون بعد إعادة الحساب", expectedHubStock, emptyPeer.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)
        assertNotNull("يجب انتقال الفاتورة التاريخية كاملة", emptyPeer.db.saleDao().getSaleById("sale_hist_1"))
        assertEquals(1, emptyPeer.db.saleDao().getItemsForSaleSync("sale_hist_1").size)

        // Subsequent incremental sync should NOT re-pull already-snapshotted history
        val postSnapSync = emptyPeer.coordinator.syncWithHub(inMemoryTransport(hub))
        assertTrue(postSnapSync.ok)
        assertEquals(0, postSnapSync.pulledCount)

        // 2) Peer WITH existing local data must NOT wipe without confirmation AND verified backup
        var backupInvokedCount = 0
        var shouldBackupFail = true
        val busyPeer = createNode(
            id = "peer_busy",
            name = "جهاز عليه بيانات",
            safetyBackupCreator = { tag ->
                backupInvokedCount++
                if (shouldBackupFail) {
                    Result.failure(IOException("مساحة القرص غير كافية"))
                } else {
                    val f = File(app.cacheDir, "pre_pair_${tag}_${UUID.randomUUID()}.db")
                    f.writeBytes(byteArrayOf(7, 8, 9))
                    tempFiles.add(f)
                    Result.success(f)
                }
            }
        )
        busyPeer.db.syncDao().setDeviceId(busyPeer.id)
        busyPeer.db.productDao().insertProduct(
            ProductEntity(id = "local_prod_keep", name = "صنف محلي يجب حمايته", sellPrice = 42.0, currentStock = 9.0)
        )
        pairPeer(hub, busyPeer, LanDeviceRole.CASHIER)

        val unconfirmedRes = busyPeer.coordinator.pullAndApplyInitialSnapshot(
            transport = inMemoryTransport(hub),
            userConfirmedOverwrite = false
        )
        assertFalse(unconfirmedRes.ok)
        assertTrue("يجب طلب تأكيد قبل المسح", unconfirmedRes.needsConfirmation)
        assertEquals(0, backupInvokedCount)
        assertNotNull("ممنوع حذف البيانات المحلية قبل التأكيد", busyPeer.db.productDao().getProductById("local_prod_keep"))

        // Confirmed, but backup fails -> MUST abort without deleting
        val failedBackupRes = busyPeer.coordinator.pullAndApplyInitialSnapshot(
            transport = inMemoryTransport(hub),
            userConfirmedOverwrite = true
        )
        assertFalse(failedBackupRes.ok)
        assertEquals("BACKUP_FAILED", failedBackupRes.errorCode)
        assertEquals(1, backupInvokedCount)
        assertNotNull("ممنوع حذف البيانات المحلية إذا فشلت النسخة الاحتياطية", busyPeer.db.productDao().getProductById("local_prod_keep"))

        // Confirmed AND backup succeeds -> backup created + data atomically replaced
        shouldBackupFail = false
        val replacedRes = busyPeer.coordinator.pullAndApplyInitialSnapshot(
            transport = inMemoryTransport(hub),
            userConfirmedOverwrite = true
        )
        assertTrue("فشل الاستبدال بعد نجاح النسخة: ${replacedRes.messageAr}", replacedRes.ok)
        assertEquals(2, backupInvokedCount)
        assertNotNull("يجب إرجاع مسار النسخة الاحتياطية", replacedRes.backupPath)
        assertTrue(File(replacedRes.backupPath!!).exists())
        assertEquals(null, busyPeer.db.productDao().getProductById("local_prod_keep"))
        assertNotNull(busyPeer.db.productDao().getProductById("prod_1"))
        assertNotNull(busyPeer.db.saleDao().getSaleById("sale_hist_1"))
    }

    @Test
    fun switchingUserBeforeSync_usesChangeTimeActorNotCurrentSyncTimeUser() = runBlocking {
        val hub = createNode("hub_actor", "جهاز المدير", initialIndex = 1)
        val (admin, limitedSales, _) = seedStore(hub, productPrice = 100.0, stock = 10.0)

        val peer = createNode("peer_actor", "جهاز مشترك")
        peer.db.syncDao().setDeviceId(peer.id)
        pairPeer(hub, peer, LanDeviceRole.ADMIN) // High device role so decision depends on user permission!
        assertTrue(peer.coordinator.pullAndApplyInitialSnapshot(inMemoryTransport(hub), false).ok)

        // Step 1: limitedSales edits product price (does NOT have PRODUCTS_EDIT)
        peer.activeUserId = limitedSales.id
        peer.db.syncDao().setActiveUserId(limitedSales.id)
        val oldProd = peer.db.productDao().getProductById("prod_1")!!
        peer.db.productDao().updateProduct(oldProd.copy(sellPrice = 999.0, updatedAt = nowMs + 10))

        // Verify trigger captured limitedSales.id in sync_outbox
        val outboxRow = peer.db.lanSyncDao().getOutboxSinceSeq(0L, 100).last { it.tableName == SyncTableRegistry.TABLE_PRODUCTS && it.entityId == "prod_1" }
        assertEquals("يجب حفظ منفذ التغيير وقت الحدوث في sync_outbox", limitedSales.id, outboxRow.actorUserId)

        // Step 2: Switch active user to ADMIN BEFORE syncing!
        peer.activeUserId = admin.id
        peer.db.syncDao().setActiveUserId(admin.id)

        // Step 3: Push changes to Hub
        val syncRes = peer.coordinator.syncWithHub(inMemoryTransport(hub))
        assertTrue(syncRes.ok)
        assertTrue("يجب رفض تعديل السعر لأن منفذه الأصلي لا يملك الصلاحية", syncRes.rejectedCount >= 1)

        // Hub must STILL have original price 100.0 (NOT 999.0)
        assertEquals(100.0, hub.db.productDao().getProductById("prod_1")!!.sellPrice, 0.001)

        // Rejected operation must attribute the change to limitedSales.id, NOT admin.id
        val hubRejected = hub.db.lanSyncDao().getRejectedOperations()
        assertEquals(1, hubRejected.size)
        assertEquals(limitedSales.id, hubRejected.first().userId)
    }

    @Test
    fun atomicSaleRejection_preservesWholeInvoiceOnBothDevices_andSupportsAdminRetryAndAccept() = runBlocking {
        val hub = createNode("hub_atomic", "جهاز المدير", initialIndex = 1)
        val (admin, _, prod) = seedStore(hub, productPrice = 50.0, stock = 20.0)

        val peer = createNode("peer_wh", "جهاز مخزن")
        peer.db.syncDao().setDeviceId(peer.id)
        pairPeer(hub, peer, LanDeviceRole.WAREHOUSE) // WAREHOUSE cannot create sales!
        assertTrue(peer.coordinator.pullAndApplyInitialSnapshot(inMemoryTransport(hub), false).ok)

        peer.activeUserId = admin.id
        peer.db.syncDao().setActiveUserId(admin.id)

        // Create Sale #1 (complete invoice with sale, item, stock movement, financial tx, customer ledger)
        val (sale1, items1) = buildSale("sale_atomic_1", 20001L, admin.id, prod, qty = 4.0)
        peer.repo.createSale(sale1, items1, emptyMap(), admin)
        assertEquals(16.0, peer.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)

        // Push to Hub -> MUST reject ENTIRE sale atomically!
        val pushRes1 = peer.coordinator.syncWithHub(inMemoryTransport(hub))
        assertTrue(pushRes1.ok)
        assertTrue("يجب رفض كل سجلات الفاتورة كوحدة واحدة", pushRes1.rejectedCount >= 4)

        // Hub must have ZERO rows of sale_atomic_1 and untouched stock/balance
        assertEquals(null, hub.db.saleDao().getSaleById("sale_atomic_1"))
        assertEquals(0, hub.db.saleDao().getItemsForSaleSync("sale_atomic_1").size)
        assertEquals(20.0, hub.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)
        assertEquals(0.0, hub.db.customerDao().getCustomerById("cust_1")!!.balance, 0.001)
        assertEquals(0.0, hub.db.accountDao().getAccountById("acc_cash")!!.balance, 0.001)

        // Rejected operation preserved on BOTH Hub AND Peer!
        val hubRejList = hub.db.lanSyncDao().getRejectedOperations()
        assertEquals("يجب حفظ الفاتورة المرفوضة كسجل وحدة واحدة على الرئيسي", 1, hubRejList.size)
        val hubRej1 = hubRejList.first()
        assertTrue("يجب أن يحتوي السجل على عدة جداول/سطور للفاتورة الكاملة", hubRej1.itemCount >= 4)
        assertEquals("sale:sale_atomic_1", hubRej1.groupKey)
        assertEquals(LanRejectedOperationEntity.STATUS_PENDING, hubRej1.status)

        val peerRejList = peer.db.lanSyncDao().getRejectedOperations()
        assertEquals("يجب حفظ الفاتورة المرفوضة أيضاً على الجهاز الفرعي", 1, peerRejList.size)
        assertNotNull("يجب بقاء الفاتورة الأصلية محفوظة محلياً على الجهاز الفرعي", peer.db.saleDao().getSaleById("sale_atomic_1"))

        // Admin retries while device is STILL WAREHOUSE -> must fail cleanly
        val retryFail = hub.coordinator.retryRejectedOperation(hubRej1.id)
        assertFalse(retryFail.ok)
        assertEquals(
            LanRejectedOperationEntity.STATUS_RETRIED_FAILED,
            hub.db.lanSyncDao().getRejectedOperationById(hubRej1.id)?.status
        )

        // Admin changes device role to CASHIER and retries -> ENTIRE invoice applies atomically!
        hub.coordinator.updatePeerRole(peer.id, LanDeviceRole.CASHIER)
        val retryOk = hub.coordinator.retryRejectedOperation(hubRej1.id)
        assertTrue("فشلت إعادة المحاولة بعد منح الصلاحية: ${retryOk.messageAr}", retryOk.ok)
        assertNotNull(hub.db.saleDao().getSaleById("sale_atomic_1"))
        assertEquals(1, hub.db.saleDao().getItemsForSaleSync("sale_atomic_1").size)
        assertEquals(16.0, hub.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)
        assertEquals(100.0, hub.db.customerDao().getCustomerById("cust_1")!!.balance, 0.001)
        assertEquals(100.0, hub.db.accountDao().getAccountById("acc_cash")!!.balance, 0.001)
        assertEquals(
            LanRejectedOperationEntity.STATUS_ACCEPTED,
            hub.db.lanSyncDao().getRejectedOperationById(hubRej1.id)?.status
        )

        // Now test Admin direct override "قبول" on a second rejected sale while device role is restricted back to WAREHOUSE
        hub.coordinator.updatePeerRole(peer.id, LanDeviceRole.WAREHOUSE)
        val (sale2, items2) = buildSale("sale_atomic_2", 20002L, admin.id, prod, qty = 2.0)
        peer.repo.createSale(sale2, items2, emptyMap(), admin)
        val pushRes2 = peer.coordinator.syncWithHub(inMemoryTransport(hub))
        assertTrue(pushRes2.ok)
        assertEquals(null, hub.db.saleDao().getSaleById("sale_atomic_2"))

        val hubRej2 = hub.db.lanSyncDao().getRejectedOperations().first { it.groupKey == "sale:sale_atomic_2" }
        val logCountBeforeAccept = hub.db.lanSyncDao().countAllLogEntries()
        val acceptRes = hub.coordinator.acceptRejectedOperation(hubRej2.id, admin)
        assertTrue("فشل قبول المدير للعملية: ${acceptRes.messageAr}", acceptRes.ok)
        assertNotNull(hub.db.saleDao().getSaleById("sale_atomic_2"))
        assertEquals(14.0, hub.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)
        assertTrue("يجب بث العملية المقبولة إلى lan_sync_log لبقية الأجهزة وDrive", hub.db.lanSyncDao().countAllLogEntries() > logCountBeforeAccept)
        assertEquals(
            LanRejectedOperationEntity.STATUS_ACCEPTED,
            hub.db.lanSyncDao().getRejectedOperationById(hubRej2.id)?.status
        )
        val audits = hub.db.auditLogDao().getAllLogs().first()
        assertTrue("يجب تسجيل قبول المدير في سجل التدقيق", audits.any { it.action.contains("قبول عملية") })
    }

    @Test
    fun autoSyncController_rediscoversHubIpViaNsd_whenSavedIpIsUnreachable() = runBlocking {
        val hub = createNode("hub_nsd", "جهاز المدير", initialIndex = 1)
        seedStore(hub)

        val peer = createNode("peer_nsd", "كاشير تلقائي")
        peer.db.syncDao().setDeviceId(peer.id)
        pairPeer(hub, peer, LanDeviceRole.CASHIER)
        assertTrue(peer.coordinator.pullAndApplyInitialSnapshot(inMemoryTransport(hub), false).ok)

        // Simulate stale IP saved in prefs
        peer.prefs.pairedHubHost = "192.168.1.10"
        peer.prefs.pairedHubPort = 9444
        val originalFp = peer.prefs.pairedHubFingerprint

        var rediscoverCalls = 0
        val controller = LanPeerAutoSyncController(
            appContext = app,
            prefs = peer.prefs,
            coordinator = peer.coordinator,
            scope = this,
            transportFactory = { host, port, fp ->
                assertEquals("يجب الحفاظ على نفس بصمة الشهادة المثبتة", originalFp, fp)
                if (host == "192.168.1.99" && port == 9555) {
                    inMemoryTransport(hub)
                } else {
                    object : LanClientTransport {
                        override suspend fun send(request: LanRequest): LanResponse {
                            throw IOException("stale ip unreachable")
                        }
                    }
                }
            },
            hubRediscoverer = { targetId ->
                assertEquals(hub.id, targetId)
                rediscoverCalls++
                DiscoveredLanHub(
                    serviceName = "Matgari-Hub",
                    host = "192.168.1.99",
                    port = 9555,
                    hubDeviceId = hub.id
                )
            }
        )

        val res = controller.triggerSyncOnce(rediscoverOnFailure = true)
        assertNotNull(res)
        assertTrue("يجب نجاح المزامنة بعد إعادة اكتشاف الـ IP عبر NSD", res!!.ok)
        assertEquals(1, rediscoverCalls)
        assertEquals("192.168.1.99", peer.prefs.pairedHubHost)
        assertEquals(9555, peer.prefs.pairedHubPort)
    }

    @Test
    fun dataWipe_abortsWithoutDeleting_whenPreClearBackupFails() = runBlocking {
        val db = app.database
        val vm = MainViewModel(app)
        val salt = SecurityUtils.generateSalt()
        val hash = SecurityUtils.hashPin("9514", salt)
        val admin = UserEntity(
            id = "admin_user",
            username = "admin",
            fullName = "مدير الاختبار",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            pinSalt = salt,
            pinHash = hash,
            isActive = true
        )
        db.userDao().insertUser(admin)
        db.productDao().insertProduct(
            ProductEntity(id = "prod_wipe_guard", name = "صنف محمي", sellPrice = 75.0, currentStock = 11.0)
        )
        app.authManager.setAppLockEnabled(true)
        assertTrue(app.authManager.login(admin.id, "9514").isSuccess)

        vm.preClearBackupRunnerForTesting = {
            Result.failure(IOException("المساحة ممتلئة — تعذرت كتابة ملف النسخة"))
        }
        try {
            val resetRes = vm.executeResetOperationalData("9514")
            assertTrue("يجب إيقاف التصفير عند فشل النسخة الاحتياطية", resetRes.isFailure)
            assertTrue(
                "يجب عرض سبب عربي واضح (actual=${vm.snackbarMessage.value}, err=${resetRes.exceptionOrNull()?.message})",
                vm.snackbarMessage.value?.contains("النسخة الاحتياطية الوقائية فشلت") == true
            )
            assertNotNull(
                "يجب بقاء الأصناف كما هي بعد إلغاء التصفير",
                db.productDao().getProductById("prod_wipe_guard")
            )

            val clearAllRes = vm.executeClearAllStoreData("9514")
            assertTrue("يجب إيقاف المسح الشامل عند فشل النسخة الاحتياطية", clearAllRes.isFailure)
            assertNotNull(
                "يجب بقاء الأصناف كما هي بعد إلغاء المسح الشامل",
                db.productDao().getProductById("prod_wipe_guard")
            )
        } finally {
            vm.preClearBackupRunnerForTesting = null
        }
    }

    @Test
    fun migration29To30_preservesExistingData_andAddsNewColumnsWithSafeDefaults() = runBlocking {
        val dbFile = File(app.cacheDir, "mig_29_30_${UUID.randomUUID()}.db")
        tempFiles.add(dbFile)

        // Create initial v30 schema and insert business rows
        val seedDb = Room.databaseBuilder(app, AppDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .build()
        seedDb.productDao().insertProduct(
            ProductEntity(id = "prod_m30", name = "صنف قبل الترقية", sellPrice = 80.0, currentStock = 5.0)
        )
        seedDb.close()

        // Downgrade schema shape to exact v29
        android.database.sqlite.SQLiteDatabase.openDatabase(
            dbFile.absolutePath,
            null,
            android.database.sqlite.SQLiteDatabase.OPEN_READWRITE
        ).use { sq ->
            sq.execSQL("ALTER TABLE `sync_outbox` DROP COLUMN `actorUserId`")
            sq.execSQL("DROP TABLE IF EXISTS `lan_rejected_operations`")
            sq.execSQL(
                """
                CREATE TABLE `lan_rejected_operations` (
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
            sq.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_lan_rejected_operations_eventKey` ON `lan_rejected_operations` (`eventKey`)")
            sq.execSQL("CREATE INDEX IF NOT EXISTS `index_lan_rejected_operations_acknowledged_createdAt` ON `lan_rejected_operations` (`acknowledged`, `createdAt`)")
            sq.execSQL("CREATE INDEX IF NOT EXISTS `index_lan_rejected_operations_deviceId_createdAt` ON `lan_rejected_operations` (`deviceId`, `createdAt`)")
            sq.execSQL(
                """
                INSERT INTO `lan_rejected_operations`
                (`eventKey`, `deviceId`, `deviceName`, `deviceRole`, `userId`, `tableName`, `entityId`, `opType`, `requiredPermission`, `reasonAr`, `createdAt`, `acknowledged`)
                VALUES ('ev_legacy_29', 'peer_1', 'كاشير 1', 'CASHIER', 'u1', 'products', 'prod_m30', 'U', 'PRODUCTS_EDIT', 'مرفوض قديم', 1000, 0)
                """.trimIndent()
            )
            sq.execSQL("PRAGMA user_version = 29")
        }

        val upgraded = Room.databaseBuilder(app, AppDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .addMigrations(AppDatabase.MIGRATION_29_30)
            .build()
        openDbs.add(upgraded)

        val prod = upgraded.productDao().getProductById("prod_m30")
        assertNotNull("يجب الحفاظ على الأصناف بعد الترقية 29->30", prod)
        assertEquals(5.0, prod!!.currentStock, 0.001)

        val rej = upgraded.lanSyncDao().getRejectedOperationByEventKey("ev_legacy_29")
        assertNotNull("يجب الحفاظ على سجل العمليات المرفوضة بعد الترقية", rej)
        assertEquals(LanRejectedOperationEntity.STATUS_PENDING, rej!!.status)
        assertEquals(1, rej.itemCount)
        assertEquals("[]", rej.itemsJson)
    }

    @Test
    fun pushBatching_keepsInvoiceIntactAcrossBatchBoundary_evenWhenExceeding250() = runBlocking {
        val hub = createNode("hub_batch", "جهاز المدير", initialIndex = 1)
        val (admin, _, prod) = seedStore(hub, productPrice = 50.0, stock = 100.0)

        val peer = createNode("peer_batch", "كاشير دفعات")
        peer.db.syncDao().setDeviceId(peer.id)
        pairPeer(hub, peer, LanDeviceRole.ADMIN)
        assertTrue(peer.coordinator.pullAndApplyInitialSnapshot(inMemoryTransport(hub), false).ok)

        peer.activeUserId = admin.id
        peer.db.syncDao().setActiveUserId(admin.id)

        // Seed 247 preceding single-row entries so the following multi-row sale starts right before 250
        // and crosses the 250-item batch boundary.
        for (i in 1..247) {
            peer.db.categoryDao().insertCategory(
                CategoryEntity(id = "cat_pad_$i", name = "تصنيف $i")
            )
        }

        // Create a complete invoice with 3 items (sale + 3 sale_items + 3 stock_movements + financial tx + customer ledger)
        val saleId = "sale_boundary_250"
        val unitTotal = 50.0 * 2.0
        val grandTotal = unitTotal * 3.0
        val sale = SaleEntity(
            id = saleId,
            invoiceNumber = 90001L,
            customerId = "cust_1",
            customerName = "أحمد عميل",
            totalAmount = grandTotal,
            finalAmount = grandTotal,
            paidAmount = grandTotal / 2.0,
            remainingAmount = grandTotal / 2.0,
            paidAtSale = grandTotal / 2.0,
            creditAtSale = grandTotal / 2.0,
            paymentMethod = "نقدي + آجل",
            accountId = "acc_cash",
            userId = admin.id,
            userName = "مدير",
            createdAt = nowMs
        )
        val items = (1..3).map { idx ->
            SaleItemEntity(
                id = "si_boundary_$idx",
                saleId = saleId,
                productId = prod.id,
                productName = prod.name,
                unitPrice = prod.sellPrice,
                buyCost = prod.buyPrice,
                quantity = 2.0,
                subtotal = unitTotal
            )
        }
        peer.repo.createSale(sale, items, emptyMap(), admin)

        // Add one more trailing entry after the sale so there are items past the invoice boundary
        peer.db.categoryDao().insertCategory(CategoryEntity(id = "cat_after_boundary", name = "تصنيف لاحق"))

        val recordedPushBatches = mutableListOf<List<LanLogItem>>()
        val recordingTransport = object : LanClientTransport {
            override suspend fun send(request: LanRequest): LanResponse {
                if (request.command == LanCommand.PUSH) {
                    recordedPushBatches.add(request.items)
                }
                return hub.coordinator.handleHubRequest(request)
            }
        }

        val syncRes = peer.coordinator.syncWithHub(recordingTransport)
        assertTrue("فشلت المزامنة: ${syncRes.messageAr}", syncRes.ok)
        assertTrue("يجب إرسال دفعة PUSH واحدة على الأقل", recordedPushBatches.isNotEmpty())

        // Locate all PUSH batches that contain ANY row belonging to sale_boundary_250
        val batchesContainingSale = recordedPushBatches.mapIndexedNotNull { idx, batchItems ->
            val saleRows = batchItems.mapNotNull { SyncLogLine.fromJsonLine(it.lineJson) }.filter { line ->
                (line.table == SyncTableRegistry.TABLE_SALES && line.id == saleId) ||
                    (line.table == SyncTableRegistry.TABLE_SALE_ITEMS && line.payload?.optString("saleId") == saleId) ||
                    (line.table == SyncTableRegistry.TABLE_STOCK_MOVEMENTS && line.payload?.optString("referenceId") == saleId) ||
                    (line.table == SyncTableRegistry.TABLE_FINANCIAL_TRANSACTIONS && line.payload?.optString("referenceId") == saleId) ||
                    (line.table == SyncTableRegistry.TABLE_CUSTOMER_LEDGER && line.payload?.optString("refId") == saleId)
            }
            if (saleRows.isNotEmpty()) idx to saleRows else null
        }

        assertEquals(
            "يجب ألا تُقسم الفاتورة وأصنافها وحركاتها على أكثر من دفعة PUSH واحدة",
            1,
            batchesContainingSale.size
        )
        val (saleBatchIdx, saleBatchRows) = batchesContainingSale.first()
        val saleBatchSize = recordedPushBatches[saleBatchIdx].size
        assertTrue(
            "يجب أن تتجاوز الدفعة الأولى 250 لإبقاء الفاتورة كاملة دون تقسيم (size=$saleBatchSize)",
            saleBatchSize > 250
        )
        assertTrue(
            "يجب أن تحتوي الدفعة على رأس الفاتورة وكل أصنافها وحركاتها (>= 9 سجل، فعلي=${saleBatchRows.size})",
            saleBatchRows.size >= 9
        )
        assertNotNull(hub.db.saleDao().getSaleById(saleId))
        assertEquals(3, hub.db.saleDao().getItemsForSaleSync(saleId).size)
        assertEquals(94.0, hub.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)
    }

    @Test
    fun autoSyncController_doesNotCancelInFlightSync_andRunsFollowUpCycleForChangesDuringSync() = runBlocking {
        val hub = createNode("hub_slow", "جهاز المدير", initialIndex = 1)
        val (admin, _, _) = seedStore(hub, productPrice = 100.0, stock = 10.0)

        val peer = createNode("peer_slow", "كاشير متتابع")
        peer.db.syncDao().setDeviceId(peer.id)
        pairPeer(hub, peer, LanDeviceRole.ADMIN)
        assertTrue(peer.coordinator.pullAndApplyInitialSnapshot(inMemoryTransport(hub), false).ok)

        peer.activeUserId = admin.id
        peer.db.syncDao().setActiveUserId(admin.id)

        // First local change before Cycle #1 starts
        peer.db.categoryDao().insertCategory(CategoryEntity(id = "cat_first_change", name = "تغيير أول"))

        val cycle1PushStarted = CompletableDeferred<Unit>()
        val releaseCycle1 = CompletableDeferred<Unit>()
        val cycle2PushDone = CompletableDeferred<Unit>()
        val pushCallCount = AtomicInteger(0)
        val cycle1WasCancelled = AtomicBoolean(false)

        val controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val controller = LanPeerAutoSyncController(
                appContext = app,
                prefs = peer.prefs,
                coordinator = peer.coordinator,
                scope = controllerScope,
                transportFactory = { _, _, _ ->
                    object : LanClientTransport {
                        override suspend fun send(request: LanRequest): LanResponse {
                            if (request.command == LanCommand.PUSH) {
                                val callNum = pushCallCount.incrementAndGet()
                                if (callNum == 1) {
                                    cycle1PushStarted.complete(Unit)
                                    try {
                                        releaseCycle1.await()
                                    } catch (ce: CancellationException) {
                                        cycle1WasCancelled.set(true)
                                        throw ce
                                    }
                                    return hub.coordinator.handleHubRequest(request)
                                }
                                val resp = hub.coordinator.handleHubRequest(request)
                                if (callNum >= 2) {
                                    cycle2PushDone.complete(Unit)
                                }
                                return resp
                            }
                            return hub.coordinator.handleHubRequest(request)
                        }
                    }
                },
                debounceDelayMs = 40L,
                periodicIntervalMs = 60_000L
            )

            // Trigger debounce -> Cycle #1 starts
            controller.onLocalTableChanged()
            withTimeout(5_000L) {
                cycle1PushStarted.await()
            }

            // Emit multiple consecutive local changes WHILE slow Cycle #1 is in-flight
            peer.db.categoryDao().insertCategory(CategoryEntity(id = "cat_during_sync_1", name = "أثناء المزامنة 1"))
            controller.onLocalTableChanged()
            delay(15L)
            peer.db.categoryDao().insertCategory(CategoryEntity(id = "cat_during_sync_2", name = "أثناء المزامنة 2"))
            controller.onLocalTableChanged()
            delay(15L)
            peer.db.categoryDao().insertCategory(CategoryEntity(id = "cat_during_sync_3", name = "أثناء المزامنة 3"))
            controller.onLocalTableChanged()

            // Wait longer than debounceDelayMs while Cycle #1 is still blocked
            delay(80L)
            assertFalse("ممنوع إلغاء دورة المزامنة الجارية بسبب debounce", cycle1WasCancelled.get())

            // Allow Cycle #1 to complete -> Cycle #2 MUST start automatically and deliver the new changes
            releaseCycle1.complete(Unit)
            withTimeout(5_000L) {
                cycle2PushDone.await()
            }
            // Give Cycle #2 a brief moment to finish applying/acknowledging
            delay(100L)

            assertFalse("يجب ألا تُلغى دورة المزامنة الأولى", cycle1WasCancelled.get())
            assertTrue("يجب تشغيل دورة مزامنة ثانية على الأقل", pushCallCount.get() >= 2)

            val hubCats = hub.db.categoryDao().getAllCategories().first().map { it.id }.toSet()
            assertTrue("يجب وصول التغيير الأول", "cat_first_change" in hubCats)
            assertTrue("يجب وصول التغيير أثناء المزامنة 1", "cat_during_sync_1" in hubCats)
            assertTrue("يجب وصول التغيير أثناء المزامنة 2", "cat_during_sync_2" in hubCats)
            assertTrue("يجب وصول التغيير أثناء المزامنة 3", "cat_during_sync_3" in hubCats)
        } finally {
            controllerScope.cancel()
        }
    }

    @Test
    fun pushBatching_keepsInterleavedOperationsIntactAcrossBoundary() = runBlocking {
        val hub = createNode("hub_interleave", "جهاز المدير", initialIndex = 1)
        val (admin, _, prod) = seedStore(hub, productPrice = 50.0, stock = 100.0)

        val peer = createNode("peer_interleave", "كاشير متداخل")
        peer.db.syncDao().setDeviceId(peer.id)
        pairPeer(hub, peer, LanDeviceRole.ADMIN)
        assertTrue(peer.coordinator.pullAndApplyInitialSnapshot(inMemoryTransport(hub), false).ok)

        peer.activeUserId = admin.id
        peer.db.syncDao().setActiveUserId(admin.id)

        // Seed 249 rows so S1 starts at row 250 (inside initial batch), then interleave S2 and S1 across 251..253
        val dao = peer.db.lanSyncDao()
        var seq = 1L
        suspend fun insertLog(table: String, id: String, payloadJson: String) {
            val line = SyncLogLine(
                table = table,
                id = id,
                op = "UPSERT",
                hlc = "${nowMs + seq}:0001:${peer.id}",
                deviceId = peer.id,
                updatedAt = nowMs + seq,
                payload = org.json.JSONObject(payloadJson),
                actorUserId = admin.id
            ).toJsonLine()
            dao.insertLogIgnore(
                LanSyncLogEntity(
                    eventKey = "ev_il_${peer.id}_$seq",
                    originDeviceId = peer.id,
                    originSeq = seq,
                    lineJson = line,
                    createdAt = nowMs + seq
                )
            )
            seq++
        }

        for (i in 1..249) {
            insertLog(
                SyncTableRegistry.TABLE_CATEGORIES,
                "cat_il_$i",
                """{"id":"cat_il_$i","name":"تصنيف $i"}"""
            )
        }
        // Row 250: S1 header (inside batch 1)
        insertLog(SyncTableRegistry.TABLE_SALES, "sale_il_1", """{"id":"sale_il_1","invoiceNumber":111,"finalAmount":50.0,"paidAmount":50.0,"remainingAmount":0.0,"totalAmount":50.0,"paidAtSale":50.0,"creditAtSale":0.0,"paymentMethod":"نقدي","accountId":"acc_cash","userId":"${admin.id}","userName":"مدير","createdAt":$nowMs}""")
        // Row 251: S2 header (inside peek)
        insertLog(SyncTableRegistry.TABLE_SALES, "sale_il_2", """{"id":"sale_il_2","invoiceNumber":222,"finalAmount":50.0,"paidAmount":50.0,"remainingAmount":0.0,"totalAmount":50.0,"paidAtSale":50.0,"creditAtSale":0.0,"paymentMethod":"نقدي","accountId":"acc_cash","userId":"${admin.id}","userName":"مدير","createdAt":$nowMs}""")
        // Row 252: S1 item (pulls S1 and S2 header into batch 1)
        insertLog(SyncTableRegistry.TABLE_SALE_ITEMS, "si_il_1", """{"id":"si_il_1","saleId":"sale_il_1","productId":"${prod.id}","productName":"${prod.name}","unitPrice":50.0,"buyCost":20.0,"quantity":1.0,"subtotal":50.0}""")
        // Row 253: S2 item (MUST also stay in batch 1 so S2 is not split!)
        insertLog(SyncTableRegistry.TABLE_SALE_ITEMS, "si_il_2", """{"id":"si_il_2","saleId":"sale_il_2","productId":"${prod.id}","productName":"${prod.name}","unitPrice":50.0,"buyCost":20.0,"quantity":1.0,"subtotal":50.0}""")
        // Row 254: trailing unrelated category
        insertLog(SyncTableRegistry.TABLE_CATEGORIES, "cat_il_after", """{"id":"cat_il_after","name":"بعد"}""")

        val recordedPushBatches = mutableListOf<List<LanLogItem>>()
        val recordingTransport = object : LanClientTransport {
            override suspend fun send(request: LanRequest): LanResponse {
                if (request.command == LanCommand.PUSH) {
                    recordedPushBatches.add(request.items)
                }
                return hub.coordinator.handleHubRequest(request)
            }
        }

        val syncRes = peer.coordinator.syncWithHub(recordingTransport)
        assertTrue("فشلت المزامنة: ${syncRes.messageAr}", syncRes.ok)

        fun batchIndexesForSale(targetSaleId: String): List<Int> =
            recordedPushBatches.mapIndexedNotNull { idx, items ->
                val hit = items.mapNotNull { SyncLogLine.fromJsonLine(it.lineJson) }.any { line ->
                    (line.table == SyncTableRegistry.TABLE_SALES && line.id == targetSaleId) ||
                        (line.table == SyncTableRegistry.TABLE_SALE_ITEMS && line.payload?.optString("saleId") == targetSaleId)
                }
                if (hit) idx else null
            }

        assertEquals("يجب ألا تُقسم الفاتورة المتداخلة الأولى", listOf(0), batchIndexesForSale("sale_il_1"))
        assertEquals("يجب ألا تُقسم الفاتورة المتداخلة الثانية", listOf(0), batchIndexesForSale("sale_il_2"))
        assertTrue("يجب أن تتجاوز الدفعة الأولى 250", recordedPushBatches[0].size >= 253)
        assertEquals(1, hub.db.saleDao().getItemsForSaleSync("sale_il_1").size)
        assertEquals(1, hub.db.saleDao().getItemsForSaleSync("sale_il_2").size)
    }
}
