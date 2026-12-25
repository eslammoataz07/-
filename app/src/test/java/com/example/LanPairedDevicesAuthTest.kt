package com.example.cloud.lan

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.MatgariApp
import com.example.cloud.HlcTimestamp
import com.example.cloud.InMemoryDriveSyncTransport
import com.example.cloud.SyncEngine
import com.example.cloud.SyncKeyStore
import com.example.cloud.SyncLogLine
import com.example.cloud.SyncTableRegistry
import com.example.data.local.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.CategoryEntity
import com.example.data.model.CustomerEntity
import com.example.data.model.LanDeviceRole
import com.example.data.model.Permissions
import com.example.data.model.ProductEntity
import com.example.data.model.SaleEntity
import com.example.data.model.SaleItemEntity
import com.example.data.model.StockMovementEntity
import com.example.data.model.StoreSettingsEntity
import com.example.data.model.SupplierEntity
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.data.repository.StoreRepository
import com.example.util.SecurityUtils
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * اختبارات شاشة «الأجهزة المربوطة» وإنفاذ الصلاحيات على الجهاز الرئيسي (Hub-side):
 * 1) التقاطع: جهاز كاشير + مستخدم مدير -> تعديل منتج أو إلغاء فاتورة مرفوض ومُسجّل.
 * 2) التقاطع: جهاز مدير + مستخدم مبيعات محدود -> تعديل منتج مرفوض ومُسجّل.
 * 3) جهاز مخزن + مستخدم مخزن -> تعديل منتج مسموح، إنشاء فاتورة بيع مرفوض ومُسجّل.
 * 4) دفعة مختلطة (بيع مسموح + تعديل منتج مرفوض) -> يُطبّق البيع ويُرفض التعديل دون ترحيله، وتكرار المحاولة لا يكرر سجل الرفض.
 * 5) تغيير نوع الجهاز على الرئيسي يسري فوراً على العملية التالية.
 * 6) إلغاء الجهاز يمنع اتصاله فوراً دون مسح البيانات المحلية ودون إيقاف مزامنة Drive.
 * 7) ترقية قاعدة البيانات من 28 إلى 29 تحافظ على الأجهزة المربوطة وتعيّن دور CASHIER افتراضياً وتنشئ جدول العمليات المرفوضة.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LanPairedDevicesAuthTest {

    private lateinit var app: MatgariApp
    private lateinit var driveTransport: InMemoryDriveSyncTransport
    private val openDbs = mutableListOf<AppDatabase>()
    private val tempFiles = mutableListOf<File>()

    private val storeId = "store_paired_auth_test"
    private val syncPassword = "Matgari#Auth!2026Strong"
    private val driveToken = "drive_access_token_auth"
    private var nowMs = System.currentTimeMillis() + 60_000L

    private class TestNode(
        val id: String,
        val name: String,
        var index: Int,
        var activeUserId: String,
        val db: AppDatabase,
        val repo: StoreRepository,
        val keyStore: SyncKeyStore,
        val prefs: LanSyncPrefs,
        val pairingManager: LanPairingManager,
        val coordinator: LanSyncCoordinator,
        val engine: SyncEngine
    )

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        driveTransport = InMemoryDriveSyncTransport(nowProvider = { nowMs })
    }

    @After
    fun tearDown() {
        openDbs.forEach { runCatching { it.close() } }
        openDbs.clear()
        tempFiles.forEach { runCatching { it.delete() } }
        tempFiles.clear()
    }

    private fun createNode(id: String, name: String, initialIndex: Int = 0): TestNode {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        openDbs.add(db)

        val ksName = "ks_auth_${id}_${UUID.randomUUID()}"
        val prefsName = "prefs_auth_${id}_${UUID.randomUUID()}"
        app.getSharedPreferences(ksName, Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().commit()

        val ks = SyncKeyStore(app, ksName)
        val lanPrefs = LanSyncPrefs(app, prefsName)
        val pairingManager = LanPairingManager(clock = { nowMs })

        var currentIndex = initialIndex
        var currentRegAt = 0L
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
            clock = { nowMs }
        )
        val engine = SyncEngine(
            db = db,
            transport = driveTransport,
            keyStore = ks,
            deviceIdProvider = { id },
            deviceNameProvider = { name },
            deviceIndexProvider = { currentIndex },
            onDeviceIndexAssigned = {
                currentIndex = it
                nodeRef?.index = it
            },
            registeredAtProvider = { currentRegAt },
            onRegisteredAtAssigned = { currentRegAt = it },
            clock = { nowMs },
            retryBaseDelayMs = 1L,
            lanBridge = coordinator
        )
        runBlocking { db.syncDao().setDeviceId(id) }
        return TestNode(
            id = id,
            name = name,
            index = currentIndex,
            activeUserId = "user_admin",
            db = db,
            repo = repo,
            keyStore = ks,
            prefs = lanPrefs,
            pairingManager = pairingManager,
            coordinator = coordinator,
            engine = engine
        ).also { nodeRef = it }
    }

    private suspend fun seedUsersAndBaseData(node: TestNode): Triple<UserEntity, UserEntity, UserEntity> {
        val salt = SecurityUtils.generateSalt()
        val hash = SecurityUtils.hashPin("7531", salt)

        val admin = UserEntity(
            id = "user_admin",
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
        val salesUser = UserEntity(
            id = "user_sales",
            username = "cashier1",
            fullName = "محمد كاشير",
            role = UserRole.SALES.name,
            pinCode = "",
            pinHash = hash,
            pinSalt = salt,
            mustChangePin = false,
            isActive = true,
            permissions = listOf(
                Permissions.POS_SELL,
                Permissions.PRODUCTS_VIEW,
                Permissions.CUSTOMERS_VIEW,
                Permissions.CUSTOMERS_COLLECT
            ).joinToString(",")
        )
        val warehouseUser = UserEntity(
            id = "user_warehouse",
            username = "keeper1",
            fullName = "أحمد أمين مخزن",
            role = UserRole.WAREHOUSE.name,
            pinCode = "",
            pinHash = hash,
            pinSalt = salt,
            mustChangePin = false,
            isActive = true,
            permissions = listOf(
                Permissions.PRODUCTS_VIEW,
                Permissions.PRODUCTS_EDIT,
                Permissions.INVENTORY_ADJUST,
                Permissions.INVENTORY_WRITE_OFF,
                Permissions.PURCHASES_MANAGE,
                Permissions.SUPPLIERS_MANAGE
            ).joinToString(",")
        )

        node.db.userDao().insertUser(admin)
        node.db.userDao().insertUser(salesUser)
        node.db.userDao().insertUser(warehouseUser)
        node.db.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1, storeName = "متجر الأمان"))
        node.db.categoryDao().insertCategory(CategoryEntity(id = "cat_1", name = "إكسسوارات"))
        node.db.accountDao().insertAccount(
            AccountEntity(id = "acc_cash", name = "الخزينة", type = "CASH", balance = 0.0, isDefault = true)
        )
        node.db.customerDao().insertCustomer(
            CustomerEntity(id = "cust_1", name = "عميل اختبار", phone = "01000000001", balance = 0.0)
        )
        node.db.supplierDao().insertSupplier(
            SupplierEntity(id = "sup_1", name = "مورد اختبار", phone = "01100000001", balance = 0.0)
        )
        node.db.productDao().insertProduct(
            ProductEntity(
                id = "prod_1",
                name = "كابل شحن",
                categoryId = "cat_1",
                supplierId = "sup_1",
                buyPrice = 40.0,
                sellPrice = 100.0,
                currentStock = 10.0,
                updatedAt = nowMs
            )
        )
        node.db.stockMovementDao().insertMovement(
            StockMovementEntity(
                id = "sm_init_1",
                productId = "prod_1",
                productName = "كابل شحن",
                type = "OPENING",
                quantityChange = 10.0,
                remainingStockAfter = 10.0,
                notes = "افتتاحي",
                date = nowMs
            )
        )
        return Triple(admin, salesUser, warehouseUser)
    }

    private fun loopback(hub: TestNode, fp: String): LanClientTransport = object : LanClientTransport {
        override suspend fun send(request: LanRequest): LanResponse {
            if (fp != "hub_fp_valid") throw IOException("TLS_PIN_MISMATCH")
            return hub.coordinator.handleHubRequest(request)
        }
    }

    private suspend fun pairPeer(hub: TestNode, peer: TestNode, role: LanDeviceRole) {
        val payload = hub.pairingManager.createSession(
            hubDeviceId = hub.id,
            hubDeviceName = hub.name,
            storeId = storeId,
            host = "127.0.0.1",
            port = 8443,
            certFingerprintSha256 = "hub_fp_valid",
            targetDeviceRole = role
        )
        val res = peer.coordinator.pairWithHub(payload, loopback(hub, "hub_fp_valid"))
        assertTrue("فشل الربط: ${res.messageAr}", res.ok)
        peer.prefs.needsInitialSnapshot = false
        assertEquals(role.name, hub.db.lanSyncDao().getPeerById(peer.id)?.deviceRole)
    }

    private fun wrapItem(deviceId: String, seq: Long, line: SyncLogLine): LanLogItem =
        LanLogItem(
            eventKey = "$deviceId:$seq:${line.table}:${line.id}:${line.op}",
            originDeviceId = deviceId,
            originSeq = seq,
            lineJson = line.toJsonLine()
        )

    private fun buildProductUpdateLine(deviceId: String, newName: String, hlcCounter: Long = 10L): SyncLogLine {
        val obj = JSONObject().apply {
            put("id", "prod_1")
            put("name", newName)
            put("categoryId", "cat_1")
            put("supplierId", "sup_1")
            put("buyPrice", 40.0)
            put("sellPrice", 150.0)
            put("currentStock", 10.0)
            put("updatedAt", nowMs + 1000L)
            put("deviceId", deviceId)
        }
        return SyncLogLine(
            table = SyncTableRegistry.TABLE_PRODUCTS,
            id = "prod_1",
            op = "UPSERT",
            hlc = HlcTimestamp(nowMs + 1000L, hlcCounter.toInt(), deviceId).encode(),
            deviceId = deviceId,
            updatedAt = nowMs + 1000L,
            payload = obj
        )
    }

    private fun buildVoidSaleEventLine(deviceId: String, saleId: String, userId: String, hlcCounter: Long = 20L): SyncLogLine {
        val obj = JSONObject().apply {
            put("id", "ev_void_$saleId")
            put("eventType", "VOID_SALE")
            put("targetId", saleId)
            put("userId", userId)
            put("reason", "اختبار رفض الإلغاء")
            put("createdAt", nowMs + 1000L)
            put("updatedAt", nowMs + 1000L)
            put("deviceId", deviceId)
        }
        return SyncLogLine(
            table = SyncTableRegistry.TABLE_SYNC_EVENTS,
            id = "ev_void_$saleId",
            op = "UPSERT",
            hlc = HlcTimestamp(nowMs + 1000L, hlcCounter.toInt(), deviceId).encode(),
            deviceId = deviceId,
            updatedAt = nowMs + 1000L,
            payload = obj
        )
    }

    @Test
    fun test_cashier_device_blocks_admin_user_for_product_edit_and_void_sale() = runBlocking {
        val hub = createNode("hub_1", "الرئيسي", initialIndex = 0)
        val cashierDev = createNode("dev_cashier", "كاشير الصالة", initialIndex = 1)
        val (admin, _, _) = seedUsersAndBaseData(hub)
        seedUsersAndBaseData(cashierDev)
        hub.db.syncDao().deleteAllOutbox()
        cashierDev.db.syncDao().deleteAllOutbox()

        pairPeer(hub, cashierDev, LanDeviceRole.CASHIER)
        val token = cashierDev.prefs.pairedPeerToken!!

        val items = listOf(
            wrapItem(cashierDev.id, 1L, buildProductUpdateLine(cashierDev.id, "اسم معدّل غير مصرح", 10L)),
            wrapItem(cashierDev.id, 2L, buildVoidSaleEventLine(cashierDev.id, "sale_xyz", admin.id, 11L))
        )

        // Even though acting user is ADMIN, device role is CASHIER -> both MUST be rejected & logged
        val pushResp = hub.coordinator.handleHubRequest(
            LanRequest(
                command = LanCommand.PUSH,
                deviceId = cashierDev.id,
                deviceName = cashierDev.name,
                authToken = token,
                actingUserId = admin.id,
                batchSeq = 2L,
                items = items
            )
        )
        assertTrue(pushResp.ok)
        assertEquals(2, pushResp.rejectedCount)
        assertFalse(pushResp.rejectedSummaryAr.isNullOrBlank())

        // Verify product was NOT modified on Hub
        assertEquals("كابل شحن", hub.db.productDao().getProductById("prod_1")!!.name)
        assertEquals(100.0, hub.db.productDao().getProductById("prod_1")!!.sellPrice, 0.001)

        // Verify both rejections are persisted and visible to admin
        val rejected = hub.coordinator.getRejectedOperations()
        assertEquals(2, rejected.size)
        assertEquals(2, hub.db.lanSyncDao().countUnacknowledgedRejected())
        assertTrue(rejected.any { it.requiredPermission == Permissions.PRODUCTS_EDIT })
        assertTrue(rejected.any { it.requiredPermission == Permissions.SALES_VOID })
        assertTrue(rejected.all { it.deviceRole == LanDeviceRole.CASHIER.name && !it.acknowledged })

        // Nothing rejected was relayed to Drive
        assertEquals(0, hub.coordinator.countPendingDriveRelay())

        // Re-sending the exact same rejected items does NOT duplicate entries in rejected log
        val retryResp = hub.coordinator.handleHubRequest(
            LanRequest(
                command = LanCommand.PUSH,
                deviceId = cashierDev.id,
                deviceName = cashierDev.name,
                authToken = token,
                actingUserId = admin.id,
                batchSeq = 2L,
                items = items
            )
        )
        assertTrue(retryResp.ok)
        assertEquals(2, retryResp.rejectedCount)
        assertEquals("يجب عدم تكرار سجل الرفض عند إعادة المحاولة", 2, hub.coordinator.getRejectedOperations().size)
    }

    @Test
    fun test_admin_device_blocks_limited_sales_user_for_product_edit() = runBlocking {
        val hub = createNode("hub_1", "الرئيسي", initialIndex = 0)
        val adminDev = createNode("dev_admin", "جهاز المدير الفرعي", initialIndex = 1)
        val (_, salesUser, _) = seedUsersAndBaseData(hub)
        seedUsersAndBaseData(adminDev)
        hub.db.syncDao().deleteAllOutbox()
        adminDev.db.syncDao().deleteAllOutbox()

        pairPeer(hub, adminDev, LanDeviceRole.ADMIN)
        val token = adminDev.prefs.pairedPeerToken!!

        val pushResp = hub.coordinator.handleHubRequest(
            LanRequest(
                command = LanCommand.PUSH,
                deviceId = adminDev.id,
                deviceName = adminDev.name,
                authToken = token,
                actingUserId = salesUser.id,
                batchSeq = 1L,
                items = listOf(
                    wrapItem(adminDev.id, 1L, buildProductUpdateLine(adminDev.id, "محاولة كاشير على جهاز مدير", 30L))
                )
            )
        )
        assertTrue(pushResp.ok)
        assertEquals(1, pushResp.rejectedCount)
        assertEquals("كابل شحن", hub.db.productDao().getProductById("prod_1")!!.name)

        val rejected = hub.coordinator.getRejectedOperations()
        assertEquals(1, rejected.size)
        assertEquals(salesUser.id, rejected[0].userId)
        assertEquals(LanDeviceRole.ADMIN.name, rejected[0].deviceRole)
        assertEquals(Permissions.PRODUCTS_EDIT, rejected[0].requiredPermission)
        assertTrue(rejected[0].reasonAr.contains("محمد كاشير"))
    }

    @Test
    fun test_warehouse_device_allows_product_edit_and_blocks_sale() = runBlocking {
        val hub = createNode("hub_1", "الرئيسي", initialIndex = 0)
        val warehouseDev = createNode("dev_wh", "مخزن الدور الأول", initialIndex = 1)
        val (_, salesUser, warehouseUser) = seedUsersAndBaseData(hub)
        seedUsersAndBaseData(warehouseDev)
        hub.db.syncDao().deleteAllOutbox()
        warehouseDev.db.syncDao().deleteAllOutbox()

        pairPeer(hub, warehouseDev, LanDeviceRole.WAREHOUSE)
        val token = warehouseDev.prefs.pairedPeerToken!!

        // Allowed: WAREHOUSE device + WAREHOUSE user editing product
        val okResp = hub.coordinator.handleHubRequest(
            LanRequest(
                command = LanCommand.PUSH,
                deviceId = warehouseDev.id,
                deviceName = warehouseDev.name,
                authToken = token,
                actingUserId = warehouseUser.id,
                batchSeq = 1L,
                items = listOf(
                    wrapItem(warehouseDev.id, 1L, buildProductUpdateLine(warehouseDev.id, "كابل شحن أصلي", 40L))
                )
            )
        )
        assertTrue(okResp.ok)
        assertEquals(0, okResp.rejectedCount)
        assertEquals("كابل شحن أصلي", hub.db.productDao().getProductById("prod_1")!!.name)

        // Denied: WAREHOUSE device + SALES user trying to push a sale
        val saleLine = SyncLogLine(
            table = SyncTableRegistry.TABLE_SALES,
            id = "sale_wh_denied",
            op = "UPSERT",
            hlc = HlcTimestamp(nowMs + 2000L, 41, warehouseDev.id).encode(),
            deviceId = warehouseDev.id,
            updatedAt = nowMs + 2000L,
            payload = JSONObject().apply {
                put("id", "sale_wh_denied")
                put("invoiceNumber", 10001L)
                put("userId", salesUser.id)
                put("totalAmount", 100.0)
                put("finalAmount", 100.0)
                put("paidAmount", 100.0)
                put("paidAtSale", 100.0)
                put("remainingAmount", 0.0)
                put("paymentMethod", "نقدي")
                put("accountId", "acc_cash")
                put("createdAt", nowMs + 2000L)
                put("updatedAt", nowMs + 2000L)
                put("deviceId", warehouseDev.id)
            }
        )
        val denyResp = hub.coordinator.handleHubRequest(
            LanRequest(
                command = LanCommand.PUSH,
                deviceId = warehouseDev.id,
                deviceName = warehouseDev.name,
                authToken = token,
                actingUserId = salesUser.id,
                batchSeq = 2L,
                items = listOf(wrapItem(warehouseDev.id, 2L, saleLine))
            )
        )
        assertTrue(denyResp.ok)
        assertEquals(1, denyResp.rejectedCount)
        assertNull(hub.db.saleDao().getSaleById("sale_wh_denied"))
        assertEquals(1, hub.coordinator.getRejectedOperations().size)
        assertEquals(Permissions.POS_SELL, hub.coordinator.getRejectedOperations()[0].requiredPermission)
    }

    @Test
    fun test_mixed_batch_applies_allowed_sale_and_rejects_product_edit() = runBlocking {
        val hub = createNode("hub_1", "الرئيسي", initialIndex = 0)
        val cashierDev = createNode("dev_cash_mix", "كاشير 2", initialIndex = 1)
        val (_, salesUser, _) = seedUsersAndBaseData(hub)
        seedUsersAndBaseData(cashierDev)
        hub.db.syncDao().deleteAllOutbox()
        cashierDev.db.syncDao().deleteAllOutbox()

        pairPeer(hub, cashierDev, LanDeviceRole.CASHIER)
        cashierDev.activeUserId = salesUser.id
        cashierDev.db.syncDao().setActiveUserId(salesUser.id)

        // Record a legitimate sale on the cashier device
        cashierDev.repo.createSale(
            sale = SaleEntity(
                id = "sale_mix_ok",
                invoiceNumber = 0L,
                customerId = "cust_1",
                accountId = "acc_cash",
                totalAmount = 100.0,
                finalAmount = 100.0,
                paidAmount = 100.0,
                paidAtSale = 100.0,
                remainingAmount = 0.0,
                paymentMethod = "نقدي",
                userId = salesUser.id,
                createdAt = nowMs
            ),
            items = listOf(
                SaleItemEntity(
                    id = "si_mix_1",
                    saleId = "sale_mix_ok",
                    productId = "prod_1",
                    productName = "كابل شحن",
                    quantity = 1.0,
                    unitPrice = 100.0,
                    buyCost = 40.0,
                    subtotal = 100.0
                )
            ),
            currentUser = salesUser
        )
        // Also edit product locally (forbidden for CASHIER device)
        val prod = cashierDev.db.productDao().getProductById("prod_1")!!
        cashierDev.db.productDao().updateProduct(prod.copy(name = "تعديل ممنوع من الكاشير", sellPrice = 999.0))

        val res = cashierDev.coordinator.syncWithHub(loopback(hub, "hub_fp_valid"))
        assertTrue(res.ok)
        assertEquals("يجب تسجيل رفض تعديل المنتج فقط", 1, res.rejectedCount)
        assertFalse(res.messageAr.isBlank())
        assertEquals(true, cashierDev.prefs.lastErrorAr?.contains("مرفوض"))

        // Sale applied cleanly on Hub, stock decreased 10 -> 9
        assertNotNull(hub.db.saleDao().getSaleById("sale_mix_ok"))
        assertEquals(9.0, hub.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)
        // Product edit was NOT applied on Hub
        assertEquals("كابل شحن", hub.db.productDao().getProductById("prod_1")!!.name)
        assertEquals(100.0, hub.db.productDao().getProductById("prod_1")!!.sellPrice, 0.001)

        // Rejected op logged for admin and can be acknowledged
        val rejList = hub.coordinator.getRejectedOperations()
        assertEquals(1, rejList.size)
        assertEquals(Permissions.PRODUCTS_EDIT, rejList[0].requiredPermission)
        hub.coordinator.acknowledgeRejectedOperation(rejList[0].id)
        assertEquals(0, hub.db.lanSyncDao().countUnacknowledgedRejected())
    }

    @Test
    fun test_role_change_takes_effect_immediately_and_revoke_preserves_data_and_drive() = runBlocking {
        val hub = createNode("hub_1", "الرئيسي", initialIndex = 0)
        val peer = createNode("dev_flex", "جهاز متعدد", initialIndex = 1)
        val (admin, _, _) = seedUsersAndBaseData(hub)
        seedUsersAndBaseData(peer)
        hub.db.syncDao().deleteAllOutbox()
        peer.db.syncDao().deleteAllOutbox()

        // Connect hub to Drive to confirm Drive remains unaffected after LAN revoke
        val createRes = hub.engine.createNewStore(
            accessToken = driveToken,
            storeId = storeId,
            storeName = "متجر الأمان",
            syncPassword = syncPassword
        )
        assertTrue(createRes.isSuccess)

        pairPeer(hub, peer, LanDeviceRole.CASHIER)
        val token = peer.prefs.pairedPeerToken!!

        // 1) As CASHIER device, product edit fails even for admin user
        val firstPush = hub.coordinator.handleHubRequest(
            LanRequest(
                command = LanCommand.PUSH,
                deviceId = peer.id,
                deviceName = peer.name,
                authToken = token,
                actingUserId = admin.id,
                batchSeq = 1L,
                items = listOf(wrapItem(peer.id, 1L, buildProductUpdateLine(peer.id, "تعديل بعد الترقية", 50L)))
            )
        )
        assertEquals(1, firstPush.rejectedCount)
        assertEquals("كابل شحن", hub.db.productDao().getProductById("prod_1")!!.name)

        // 2) Admin upgrades device role to WAREHOUSE -> next push succeeds immediately!
        hub.coordinator.updatePeerRole(peer.id, LanDeviceRole.WAREHOUSE)
        val secondPush = hub.coordinator.handleHubRequest(
            LanRequest(
                command = LanCommand.PUSH,
                deviceId = peer.id,
                deviceName = peer.name,
                authToken = token,
                actingUserId = admin.id,
                batchSeq = 2L,
                items = listOf(wrapItem(peer.id, 2L, buildProductUpdateLine(peer.id, "تعديل بعد الترقية", 51L)))
            )
        )
        assertTrue(secondPush.ok)
        assertEquals(0, secondPush.rejectedCount)
        assertEquals("تعديل بعد الترقية", hub.db.productDao().getProductById("prod_1")!!.name)

        // 3) Admin revokes the device -> immediately blocked on both PUSH and PULL
        hub.coordinator.revokePeer(peer.id)
        val pushAfterRevoke = hub.coordinator.handleHubRequest(
            LanRequest(
                command = LanCommand.PUSH,
                deviceId = peer.id,
                deviceName = peer.name,
                authToken = token,
                actingUserId = admin.id,
                batchSeq = 3L,
                items = listOf(wrapItem(peer.id, 3L, buildProductUpdateLine(peer.id, "محاولة بعد الإلغاء", 52L)))
            )
        )
        assertFalse(pushAfterRevoke.ok)
        assertEquals(LanResponse.ERR_REVOKED, pushAfterRevoke.errorCode)

        val pullAfterRevoke = hub.coordinator.handleHubRequest(
            LanRequest(
                command = LanCommand.PULL,
                deviceId = peer.id,
                deviceName = peer.name,
                authToken = token,
                sinceHubSeq = 0L
            )
        )
        assertFalse(pullAfterRevoke.ok)
        assertEquals(LanResponse.ERR_REVOKED, pullAfterRevoke.errorCode)

        // Data on both Hub and Peer remains completely intact
        assertNotNull(peer.db.productDao().getProductById("prod_1"))
        assertEquals("تعديل بعد الترقية", hub.db.productDao().getProductById("prod_1")!!.name)

        // Drive sync on Hub continues working normally
        val syncNow = hub.engine.syncNow(driveToken)
        assertTrue("يجب ألا تتوقف مزامنة Drive بعد إلغاء جهاز محلي", syncNow.isSuccess)
    }

    @Test
    fun test_migration_28_to_29_preserves_peers_with_default_cashier_role() = runBlocking {
        val dbFile = File(app.cacheDir, "test_mig_28_29_${UUID.randomUUID()}.db")
        tempFiles.add(dbFile)

        // Build current DB v29, seed base data, then downgrade header to v28 and remove deviceRole + lan_rejected_operations
        val seedDb = Room.databaseBuilder(app, AppDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .build()
        seedUsersAndBaseData(
            TestNode(
                id = "seed", name = "seed", index = 0, activeUserId = "user_admin",
                db = seedDb,
                repo = StoreRepository(seedDb),
                keyStore = SyncKeyStore(app, "ks_m28_${UUID.randomUUID()}"),
                prefs = LanSyncPrefs(app, "p_m28_${UUID.randomUUID()}"),
                pairingManager = LanPairingManager(),
                coordinator = LanSyncCoordinator(
                    seedDb, LanSyncPrefs(app, "p2_m28_${UUID.randomUUID()}"),
                    { "seed" }, { "seed" }, { 0 }, {}
                ),
                engine = SyncEngine(seedDb, driveTransport, SyncKeyStore(app, "ks2_m28_${UUID.randomUUID()}"), { "seed" })
            )
        )
        seedDb.close()

        // Recreate v28 lan_peers shape (without deviceRole) and drop lan_rejected_operations
        android.database.sqlite.SQLiteDatabase.openDatabase(
            dbFile.absolutePath,
            null,
            android.database.sqlite.SQLiteDatabase.OPEN_READWRITE
        ).use { sqldb ->
            sqldb.execSQL("DROP TABLE IF EXISTS `lan_rejected_operations`")
            sqldb.execSQL("DROP TABLE IF EXISTS `lan_peers`")
            sqldb.execSQL(
                """
                CREATE TABLE `lan_peers` (
                    `deviceId` TEXT NOT NULL,
                    `deviceName` TEXT NOT NULL,
                    `deviceIndex` INTEGER NOT NULL,
                    `tokenHash` TEXT NOT NULL,
                    `lastReceivedPeerSeq` INTEGER NOT NULL,
                    `lastAckedHubSeq` INTEGER NOT NULL,
                    `pairedAt` INTEGER NOT NULL,
                    `lastSeenAt` INTEGER NOT NULL,
                    `revoked` INTEGER NOT NULL,
                    PRIMARY KEY(`deviceId`)
                )
                """.trimIndent()
            )
            sqldb.execSQL("CREATE INDEX IF NOT EXISTS `index_lan_peers_deviceIndex` ON `lan_peers` (`deviceIndex`)")
            sqldb.execSQL(
                """
                INSERT INTO `lan_peers` (`deviceId`, `deviceName`, `deviceIndex`, `tokenHash`, `lastReceivedPeerSeq`, `lastAckedHubSeq`, `pairedAt`, `lastSeenAt`, `revoked`)
                VALUES ('peer_legacy_1', 'كاشير قديم', 2, 'hash_legacy_1', 12, 34, 1000, 2000, 0)
                """.trimIndent()
            )
            sqldb.execSQL("ALTER TABLE `sync_outbox` DROP COLUMN `actorUserId`")
            sqldb.execSQL("PRAGMA user_version = 28")
        }

        val migratedDb = Room.databaseBuilder(app, AppDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .addMigrations(AppDatabase.MIGRATION_28_29, AppDatabase.MIGRATION_29_30)
            .build()
        openDbs.add(migratedDb)

        val peer = migratedDb.lanSyncDao().getPeerById("peer_legacy_1")
        assertNotNull("يجب الحفاظ على الأجهزة المربوطة بعد الترقية 28->29", peer)
        assertEquals("كاشير قديم", peer!!.deviceName)
        assertEquals(2, peer.deviceIndex)
        assertEquals(LanDeviceRole.CASHIER.name, peer.deviceRole)
        assertEquals(0, migratedDb.lanSyncDao().countUnacknowledgedRejected())
    }
}
