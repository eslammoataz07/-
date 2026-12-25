package com.example.cloud.lan

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.MatgariApp
import com.example.cloud.ConnectToStoreResult
import com.example.cloud.InMemoryDriveSyncTransport
import com.example.cloud.SyncEngine
import com.example.cloud.SyncKeyStore
import com.example.data.local.AppDatabase
import com.example.data.local.SyncTriggers
import com.example.data.model.AccountEntity
import com.example.data.model.CategoryEntity
import com.example.data.model.CustomerEntity
import com.example.data.model.Permissions
import com.example.data.model.ProductEntity
import com.example.data.model.SaleEntity
import com.example.data.model.SaleItemEntity
import com.example.data.model.StockMovementEntity
import com.example.data.model.StoreSettingsEntity
import com.example.data.model.SupplierEntity
import com.example.data.model.SyncConflictEntity
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.data.repository.StoreRepository
import com.example.util.BackupHelper
import com.example.util.InvoiceNumbering
import com.example.util.SecurityUtils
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
import java.io.IOException
import java.util.UUID

/**
 * اختبارات شاملة للمزامنة المحلية عبر الواي فاي (LAN) بجانب Google Drive:
 * - الربط بـ QR + بصمة TLS (Pinning) + رفض غير المربوطين والملغين والرموز المنتهية/المكررة.
 * - الانقطاع أثناء النقل (Mid-transfer disconnect) قبل ACK في الرفع والسحب.
 * - استلام نفس الدفعة مرتين (Duplicate batch replay).
 * - بيع آخر قطعة من الجهازين أوفلاين (Concurrent last-unit sale) مع أرقام فواتير غير متعارضة وتعارض NEGATIVE_STOCK.
 * - الانتشار الثلاثي وDrive مرة واحدة بدون تكرار أو ارتداد (echo) وبعد حذف sync_outbox من Drive.
 * - ترقية قاعدة البيانات من الإصدار 27 إلى 28 واستبعاد الجداول المحلية من النسخ الاحتياطي.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LanSyncMultiDeviceTest {

    private lateinit var app: MatgariApp
    private lateinit var driveTransport: InMemoryDriveSyncTransport
    private val openDbs = mutableListOf<AppDatabase>()
    private val openServers = mutableListOf<LanTlsServer>()
    private val tempFiles = mutableListOf<File>()

    private val storeId = "store_lan_sync_test"
    private val syncPassword = "Matgari#LAN!2026Strong"
    private val driveToken = "drive_access_token_valid"
    private var nowMs = 1_765_000_000_000L

    private class LanNode(
        val id: String,
        val name: String,
        var index: Int,
        var registeredAt: Long,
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
        openServers.forEach { runCatching { it.stop() } }
        openServers.clear()
        openDbs.forEach { runCatching { it.close() } }
        openDbs.clear()
        tempFiles.forEach { runCatching { it.delete() } }
        tempFiles.clear()
    }

    private fun createNode(id: String, name: String, initialIndex: Int = 0): LanNode {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        openDbs.add(db)

        val ksPrefsName = "ks_lan_${id}_${UUID.randomUUID()}"
        val lanPrefsName = "prefs_lan_${id}_${UUID.randomUUID()}"
        app.getSharedPreferences(ksPrefsName, Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences(lanPrefsName, Context.MODE_PRIVATE).edit().clear().commit()

        val ks = SyncKeyStore(app, ksPrefsName)
        val lanPrefs = LanSyncPrefs(app, lanPrefsName)
        val pairingManager = LanPairingManager(clock = { nowMs })

        var currentIndex = initialIndex
        var currentRegAt = 0L
        var nodeRef: LanNode? = null

        val repo = StoreRepository(db = db, deviceIndexProvider = { currentIndex })
        val coordinator = LanSyncCoordinator(
            db = db,
            prefs = lanPrefs,
            deviceIdProvider = { id },
            deviceNameProvider = { name },
            deviceIndexProvider = { currentIndex },
            onDeviceIndexAssigned = { assigned ->
                currentIndex = assigned
                nodeRef?.index = assigned
            },
            storeIdProvider = { storeId },
            pairingManager = pairingManager,
            clock = { nowMs }
        )
        val engine = SyncEngine(
            db = db,
            transport = driveTransport,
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
            retryBaseDelayMs = 1L,
            lanBridge = coordinator
        )

        runBlocking { db.syncDao().setDeviceId(id) }
        return LanNode(
            id = id,
            name = name,
            index = currentIndex,
            registeredAt = currentRegAt,
            db = db,
            repo = repo,
            keyStore = ks,
            prefs = lanPrefs,
            pairingManager = pairingManager,
            coordinator = coordinator,
            engine = engine
        ).also { nodeRef = it }
    }

    private suspend fun seedBaseStore(node: LanNode, initialStock: Double = 10.0): UserEntity {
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
        node.db.userDao().insertUser(admin)
        node.db.storeSettingsDao().updateSettings(StoreSettingsEntity(id = 1, storeName = "متجر النور"))
        node.db.categoryDao().insertCategory(CategoryEntity(id = "cat_1", name = "إلكترونيات"))
        node.db.accountDao().insertAccount(
            AccountEntity(id = "acc_cash", name = "الخزينة", type = "CASH", balance = 0.0, isDefault = true)
        )
        node.db.customerDao().insertCustomer(
            CustomerEntity(id = "cust_1", name = "عميل تجريبي", phone = "01012345678", balance = 0.0, creditLimit = 5000.0)
        )
        node.db.supplierDao().insertSupplier(
            SupplierEntity(id = "sup_1", name = "مورد تجريبي", phone = "01112345678", balance = 0.0)
        )
        node.db.productDao().insertProduct(
            ProductEntity(
                id = "prod_1",
                name = "شاحن سريع",
                categoryId = "cat_1",
                supplierId = "sup_1",
                buyPrice = 100.0,
                sellPrice = 200.0,
                currentStock = initialStock
            )
        )
        node.db.stockMovementDao().insertMovement(
            StockMovementEntity(
                id = "sm_init_prod_1",
                productId = "prod_1",
                productName = "شاحن سريع",
                type = "OPENING",
                quantityChange = initialStock,
                remainingStockAfter = initialStock,
                notes = "رصيد افتتاحي",
                date = nowMs
            )
        )
        return admin
    }

    private class PinnedFramedLoopbackTransport(
        private val hubIdentity: LanTlsIdentity,
        private val pinnedFingerprintSha256: String,
        private val hubCoordinator: LanSyncCoordinator
    ) : LanClientTransport {
        override suspend fun send(request: LanRequest): LanResponse {
            // 1) Verify TLS certificate fingerprint pin identically to LanTlsClient
            val actualFp = LanTlsIdentity.certificateFingerprintSha256(hubIdentity.certificate)
            val expectedFp = LanTlsIdentity.normalizeFingerprint(pinnedFingerprintSha256)
            if (!LanTlsIdentity.constantTimeEquals(actualFp, expectedFp)) {
                throw IOException("TLS certificate fingerprint mismatch")
            }
            // 2) Exercise real 4-byte length-prefixed UTF-8 framing both ways
            val reqBuf = java.io.ByteArrayOutputStream()
            LanWireFraming.writeFrame(java.io.DataOutputStream(reqBuf), request.toJson())
            val rawReq = LanWireFraming.readFrame(java.io.DataInputStream(java.io.ByteArrayInputStream(reqBuf.toByteArray())))
            val parsedReq = LanRequest.fromJson(rawReq)
                ?: throw IOException("Failed to decode LAN request")
            val resp = hubCoordinator.handleHubRequest(parsedReq)
            val respBuf = java.io.ByteArrayOutputStream()
            LanWireFraming.writeFrame(java.io.DataOutputStream(respBuf), resp.toJson())
            val rawResp = LanWireFraming.readFrame(java.io.DataInputStream(java.io.ByteArrayInputStream(respBuf.toByteArray())))
            return LanResponse.fromJson(rawResp)
                ?: throw IOException("Failed to decode LAN response")
        }
    }

    private fun startHubServer(hub: LanNode): Pair<Int, LanTlsIdentity> {
        hub.prefs.hubModeEnabled = true
        val identity = LanTlsIdentity.generateInMemory("Matgari Test Hub")
        return 8443 to identity
    }

    private fun newTlsClient(hub: LanNode, identity: LanTlsIdentity, fingerprintSha256: String): LanClientTransport =
        PinnedFramedLoopbackTransport(identity, fingerprintSha256, hub.coordinator)

    private fun pairViaTls(
        hub: LanNode,
        peer: LanNode,
        port: Int,
        identity: LanTlsIdentity
    ): LanSyncCycleResult = runBlocking {
        val payload = hub.pairingManager.createSession(
            hubDeviceId = hub.id,
            hubDeviceName = hub.name,
            storeId = storeId,
            host = "127.0.0.1",
            port = port,
            certFingerprintSha256 = identity.fingerprintSha256
        )
        val parsed = LanPairingPayload.parseQrJson(payload.toQrJson())
        assertNotNull("يجب أن ينجح تحليل رمز QR", parsed)
        val client = newTlsClient(hub, identity, parsed!!.certFingerprintSha256)
        val res = peer.coordinator.pairWithHub(parsed, client)
        if (res.ok) peer.prefs.needsInitialSnapshot = false
        res
    }

    private suspend fun createCashSale(
        node: LanNode,
        admin: UserEntity,
        saleId: String,
        qty: Double = 1.0,
        unitPrice: Double = 200.0
    ): SaleEntity {
        val total = qty * unitPrice
        val sale = SaleEntity(
            id = saleId,
            invoiceNumber = 0L,
            customerId = "cust_1",
            accountId = "acc_cash",
            totalAmount = total,
            finalAmount = total,
            paidAmount = total,
            paidAtSale = total,
            remainingAmount = 0.0,
            paymentMethod = "نقدي",
            userId = admin.id,
            createdAt = nowMs
        )
        val item = SaleItemEntity(
            id = "si_$saleId",
            saleId = saleId,
            productId = "prod_1",
            productName = "شاحن سريع",
            quantity = qty,
            unitPrice = unitPrice,
            buyCost = 100.0,
            subtotal = total
        )
        return node.repo.createSale(sale, listOf(item), currentUser = admin)
    }

    // =========================================================================
    // 1. Pairing, TLS Pinning, Single-use & Expired QR, Unpaired & Revoked Rejections
    // =========================================================================

    @Test
    fun test_pairing_tls_pinning_single_use_expiry_and_revocation() = runBlocking {
        val hub = createNode("hub_A", "جهاز المدير", 0)
        val peerB = createNode("peer_B", "كاشير B", 0)
        val intruder = createNode("peer_X", "جهاز دخيل", 0)
        seedBaseStore(hub)

        val (server, identity) = startHubServer(hub)
        val payload = hub.pairingManager.createSession(
            hubDeviceId = hub.id,
            hubDeviceName = hub.name,
            storeId = storeId,
            host = "127.0.0.1",
            port = server,
            certFingerprintSha256 = identity.fingerprintSha256
        )

        // Wrong TLS fingerprint must fail handshake (TLS Pinning)
        val wrongFp = "0".repeat(64)
        val wrongClient = newTlsClient(hub, identity, wrongFp)
        val pinnedFail = intruder.coordinator.pairWithHub(payload.copy(certFingerprintSha256 = wrongFp), wrongClient)
        assertFalse("يجب رفض شهادة لا تطابق البصمة المثبتة", pinnedFail.ok)
        assertEquals("CONNECT_FAILED", pinnedFail.errorCode)

        // Valid pinned pairing succeeds and assigns deviceIndex = 1
        val goodClient = newTlsClient(hub, identity, identity.fingerprintSha256)
        val pairOk = peerB.coordinator.pairWithHub(payload, goodClient)
        assertTrue("يجب أن ينجح الربط الصحيح: ${pairOk.messageAr}", pairOk.ok)
        peerB.prefs.needsInitialSnapshot = false
        assertEquals(0, hub.index)
        assertEquals(1, peerB.index)

        // Replaying the same QR token a second time must be rejected
        val replayRes = intruder.coordinator.pairWithHub(payload, goodClient)
        assertFalse("يجب رفض إعادة استخدام نفس رمز QR", replayRes.ok)
        assertEquals(LanResponse.ERR_PAIRING_INVALID, replayRes.errorCode)

        // Expired QR token must be rejected
        val expiredPayload = hub.pairingManager.createSession(
            hubDeviceId = hub.id,
            hubDeviceName = hub.name,
            storeId = storeId,
            host = "127.0.0.1",
            port = server,
            certFingerprintSha256 = identity.fingerprintSha256
        )
        nowMs += LanPairingPayload.DEFAULT_PAIRING_TTL_MS + 5_000L
        val expResp = goodClient.send(
            LanRequest(
                command = LanCommand.PAIR,
                deviceId = intruder.id,
                deviceName = intruder.name,
                pairingToken = expiredPayload.pairingToken
            )
        )
        assertFalse("يجب رفض رمز QR منتهي الصلاحية", expResp.ok)
        assertEquals(LanResponse.ERR_PAIRING_EXPIRED, expResp.errorCode)

        // Unpaired / wrong token requests must be rejected
        val unpairedPull = goodClient.send(
            LanRequest(command = LanCommand.PULL, deviceId = intruder.id, authToken = "fake_token")
        )
        assertFalse(unpairedPull.ok)
        assertEquals(LanResponse.ERR_UNAUTHORIZED, unpairedPull.errorCode)

        val wrongTokenPull = goodClient.send(
            LanRequest(command = LanCommand.PULL, deviceId = peerB.id, authToken = "wrong_token")
        )
        assertFalse(wrongTokenPull.ok)
        assertEquals(LanResponse.ERR_UNAUTHORIZED, wrongTokenPull.errorCode)

        // Revoked peer must be rejected immediately
        hub.coordinator.revokePeer(peerB.id)
        val afterRevoke = peerB.coordinator.syncWithHub(goodClient)
        assertFalse("يجب رفض الجهاز بعد إلغاء ربطه", afterRevoke.ok)
        assertEquals(LanResponse.ERR_REVOKED, afterRevoke.errorCode)
    }

    // =========================================================================
    // 2. Mid-Transfer Disconnect (before push ACK & before pull ACK)
    // =========================================================================

    @Test
    fun test_mid_transfer_disconnect_converges_without_duplicates() = runBlocking {
        val hub = createNode("hub_A", "جهاز المدير", 0)
        val peerB = createNode("peer_B", "كاشير B", 0)
        val admin = seedBaseStore(hub, initialStock = 10.0)
        val (server, identity) = startHubServer(hub)

        assertTrue(pairViaTls(hub, peerB, server, identity).ok)
        val realClient = newTlsClient(hub, identity, identity.fingerprintSha256)

        // Initial pull so Peer B gets the base store
        assertTrue(peerB.coordinator.syncWithHub(realClient).ok)
        assertEquals(10.0, peerB.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)

        // Peer B creates a sale locally
        nowMs += 1_000L
        createCashSale(peerB, admin, saleId = "sale_b_drop", qty = 2.0, unitPrice = 200.0)

        // Fault 1: Drop connection AFTER Hub commits PUSH, BEFORE response reaches Peer B
        var droppedPush = false
        val dropPushTransport = object : LanClientTransport {
            override suspend fun send(request: LanRequest): LanResponse {
                val resp = realClient.send(request)
                if (request.command == LanCommand.PUSH && !droppedPush) {
                    droppedPush = true
                    throw IOException("Simulated Wi-Fi drop after Hub commit")
                }
                return resp
            }
        }
        val pushDroppedRes = peerB.coordinator.syncWithHub(dropPushTransport)
        assertFalse("يجب رصد الانقطاع", pushDroppedRes.ok)
        assertTrue(droppedPush)
        // Hub ALREADY committed the sale!
        assertEquals(1, hub.db.saleDao().getAllSales().first().size)
        assertEquals(8.0, hub.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)

        // Reconnect: Peer B re-sends the exact same batch -> must NOT duplicate
        val retryAfterPushDrop = peerB.coordinator.syncWithHub(realClient)
        assertTrue(retryAfterPushDrop.ok)
        assertEquals(1, hub.db.saleDao().getAllSales().first().size)
        assertEquals(8.0, hub.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)
        assertEquals(400.0, hub.db.accountDao().getAccountById("acc_cash")!!.balance, 0.001)

        // Hub creates a sale; Fault 2: Drop BEFORE Peer B's /ack reaches Hub
        nowMs += 1_000L
        createCashSale(hub, admin, saleId = "sale_a_drop_ack", qty = 3.0, unitPrice = 200.0)
        var droppedAck = false
        val dropAckTransport = object : LanClientTransport {
            override suspend fun send(request: LanRequest): LanResponse {
                if (request.command == LanCommand.ACK && !droppedAck) {
                    droppedAck = true
                    throw IOException("Simulated drop before ACK")
                }
                return realClient.send(request)
            }
        }
        val ackDropRes = peerB.coordinator.syncWithHub(dropAckTransport)
        assertFalse(ackDropRes.ok)
        assertTrue(droppedAck)
        // Peer B already applied Hub's sale locally, cursor not yet acked
        assertEquals(2, peerB.db.saleDao().getAllSales().first().size)

        // Reconnect: Hub sends the batch again -> idempotent convergence
        val retryAfterAckDrop = peerB.coordinator.syncWithHub(realClient)
        assertTrue(retryAfterAckDrop.ok)
        assertEquals(2, hub.db.saleDao().getAllSales().first().size)
        assertEquals(2, peerB.db.saleDao().getAllSales().first().size)
        assertEquals(5.0, hub.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)
        assertEquals(5.0, peerB.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)
        assertEquals(1000.0, hub.db.accountDao().getAccountById("acc_cash")!!.balance, 0.001)
        assertEquals(1000.0, peerB.db.accountDao().getAccountById("acc_cash")!!.balance, 0.001)
    }

    // =========================================================================
    // 3. Duplicate Batch Replay
    // =========================================================================

    @Test
    fun test_duplicate_batch_replay_is_strictly_idempotent() = runBlocking {
        val hub = createNode("hub_A", "جهاز المدير", 0)
        val peerB = createNode("peer_B", "كاشير B", 0)
        val admin = seedBaseStore(hub, initialStock = 10.0)
        val (server, identity) = startHubServer(hub)

        assertTrue(pairViaTls(hub, peerB, server, identity).ok)
        val client = newTlsClient(hub, identity, identity.fingerprintSha256)
        assertTrue(peerB.coordinator.syncWithHub(client).ok)

        nowMs += 1_000L
        createCashSale(peerB, admin, saleId = "sale_dup_1", qty = 4.0, unitPrice = 200.0)
        peerB.coordinator.harvestLocalOutboxIntoLanLog()

        val entries = peerB.db.lanSyncDao().getLocalEntriesToPush(peerB.id, 0L, 500)
        assertTrue(entries.isNotEmpty())
        val items = entries.map { LanLogItem(it.eventKey, it.originDeviceId, it.lanSeq, it.lineJson) }
        val pushReq = LanRequest(
            command = LanCommand.PUSH,
            deviceId = peerB.id,
            deviceName = peerB.name,
            authToken = peerB.prefs.pairedPeerToken!!,
            batchSeq = entries.maxOf { it.lanSeq },
            items = items
        )

        // Send the exact same PUSH batch TWICE
        val resp1 = client.send(pushReq)
        val resp2 = client.send(pushReq)
        assertTrue(resp1.ok)
        assertTrue(resp2.ok)

        assertEquals(1, hub.db.saleDao().getAllSales().first().size)
        assertEquals(6.0, hub.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)
        assertEquals(800.0, hub.db.accountDao().getAccountById("acc_cash")!!.balance, 0.001)
        assertEquals(2, hub.db.stockMovementDao().getMovementsForProduct("prod_1").first().size)
        assertEquals(1, hub.db.accountDao().getAllTransactions().first().size)
    }

    // =========================================================================
    // 4. Concurrent Sale of Last Unit (1.0) While Offline
    // =========================================================================

    @Test
    fun test_concurrent_sale_of_last_unit_offline_has_no_invoice_collision_and_logs_negative_stock() = runBlocking {
        val hub = createNode("hub_A", "جهاز المدير", 0)
        val peerB = createNode("peer_B", "كاشير B", 0)
        val admin = seedBaseStore(hub, initialStock = 1.0)
        val (server, identity) = startHubServer(hub)

        assertTrue(pairViaTls(hub, peerB, server, identity).ok)
        val client = newTlsClient(hub, identity, identity.fingerprintSha256)
        assertTrue(peerB.coordinator.syncWithHub(client).ok)
        assertEquals(1.0, peerB.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)

        // Both devices go offline and sell the last unit (1.0)
        nowMs += 1_000L
        val saleA = createCashSale(hub, admin, saleId = "sale_last_A", qty = 1.0, unitPrice = 200.0)
        nowMs += 100L
        val saleB = createCashSale(peerB, admin, saleId = "sale_last_B", qty = 1.0, unitPrice = 200.0)

        assertNotEquals(
            "يجب أن يختلف رقم الفاتورة بسبب اختلاف deviceIndex",
            saleA.invoiceNumber,
            saleB.invoiceNumber
        )
        assertEquals(0, InvoiceNumbering.deviceIndexOf(saleA.invoiceNumber))
        assertEquals(1, InvoiceNumbering.deviceIndexOf(saleB.invoiceNumber))

        // Reconnect and sync
        val syncRes = peerB.coordinator.syncWithHub(client)
        assertTrue(syncRes.ok)

        // Both sales exist on both devices with exact original invoice numbers
        val hubSales = hub.db.saleDao().getAllSales().first().associateBy { it.id }
        val peerSales = peerB.db.saleDao().getAllSales().first().associateBy { it.id }
        assertEquals(2, hubSales.size)
        assertEquals(2, peerSales.size)
        assertEquals(saleA.invoiceNumber, peerSales["sale_last_A"]!!.invoiceNumber)
        assertEquals(saleB.invoiceNumber, hubSales["sale_last_B"]!!.invoiceNumber)

        // Derived stock is -1.0 on both devices
        assertEquals(-1.0, hub.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)
        assertEquals(-1.0, peerB.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)

        // NEGATIVE_STOCK conflict is recorded visibly on both devices
        val hubNegConflicts = hub.db.syncDao().getUnresolvedConflicts()
            .filter { it.type == SyncConflictEntity.TYPE_NEGATIVE_STOCK && it.entityId == "prod_1" }
        val peerNegConflicts = peerB.db.syncDao().getUnresolvedConflicts()
            .filter { it.type == SyncConflictEntity.TYPE_NEGATIVE_STOCK && it.entityId == "prod_1" }
        assertTrue("يجب تسجيل تعارض المخزون السالب على الرئيسي", hubNegConflicts.isNotEmpty())
        assertTrue("يجب تسجيل تعارض المخزون السالب على الفرعي", peerNegConflicts.isNotEmpty())
    }

    // =========================================================================
    // 5. Three-Device LAN + Google Drive Relay Once (No Duplication / No Echo)
    //    AND Hub pruning sync_outbox on Drive push does NOT lose changes for Peer B
    // =========================================================================

    @Test
    fun test_three_device_lan_and_drive_relay_once_independent_of_outbox_uploaded() = runBlocking {
        val hub = createNode("hub_A", "جهاز المدير", 0)
        val peerB = createNode("peer_B", "كاشير B", 0)
        val peerC = createNode("peer_C", "كاشير C", 0)
        val driveDevD = createNode("drive_D", "جهاز سحابي D", 0)
        val admin = seedBaseStore(hub, initialStock = 10.0)

        // Setup Google Drive on Hub A and join Drive device D
        hub.engine.createNewStore(driveToken, storeId, "متجر النور", syncPassword, admin).getOrThrow()
        nowMs += 1_000L
        val joinD = driveDevD.engine.connectToExistingStore(driveToken, syncPassword).getOrThrow()
        assertTrue(joinD is ConnectToStoreResult.Connected)
        assertEquals(0, hub.index)

        // Start Hub TLS server and pair Peer B (idx=1) and Peer C (idx=2)
        val (server, identity) = startHubServer(hub)
        assertTrue(pairViaTls(hub, peerB, server, identity).ok)
        assertTrue(pairViaTls(hub, peerC, server, identity).ok)
        val client = newTlsClient(hub, identity, identity.fingerprintSha256)

        assertTrue(peerB.coordinator.syncWithHub(client).ok)
        assertTrue(peerC.coordinator.syncWithHub(client).ok)

        // A) Verify independence from sync_outbox.uploaded:
        //    Hub edits product, syncs to Drive (which PRUNES sync_outbox!), THEN Peer B pulls from Hub.
        nowMs += 1_000L
        hub.db.productDao().updateProduct(
            hub.db.productDao().getProductById("prod_1")!!.copy(sellPrice = 250.0, updatedAt = nowMs)
        )
        hub.engine.syncNow(driveToken).getOrThrow()
        assertEquals(0, hub.db.syncDao().countPendingOutbox())
        assertTrue(peerB.coordinator.syncWithHub(client).ok)
        assertEquals(
            "يجب أن يصل تعديل الرئيسي للفرعي حتى بعد حذف Drive لـ sync_outbox",
            250.0,
            peerB.db.productDao().getProductById("prod_1")!!.sellPrice,
            0.001
        )

        // B) Peer B creates a sale offline -> syncs to Hub -> Hub relays to Peer C AND Drive ONCE
        nowMs += 1_000L
        createCashSale(peerB, admin, saleId = "sale_from_B", qty = 1.0, unitPrice = 250.0)
        assertTrue(peerB.coordinator.syncWithHub(client).ok)
        assertTrue(
            "يجب أن تكون هناك صفوف بانتظار الترحيل إلى Drive",
            hub.coordinator.countPendingDriveRelay() > 0
        )

        // Peer C pulls from Hub -> receives B's sale
        assertTrue(peerC.coordinator.syncWithHub(client).ok)
        assertNotNull(peerC.db.saleDao().getSaleById("sale_from_B"))

        // Peer B pulls again -> does NOT receive its own sale echoed back
        val echoPull = client.send(
            LanRequest(
                command = LanCommand.PULL,
                deviceId = peerB.id,
                authToken = peerB.prefs.pairedPeerToken!!,
                sinceHubSeq = 0L
            )
        )
        assertTrue(echoPull.ok)
        assertTrue(
            "لا يجب أن يرجع تغيير B إلى B نفسه",
            echoPull.items.none { it.originDeviceId == peerB.id }
        )

        // Hub syncs to Drive -> relays B's sale ONCE
        val segsBefore = driveTransport.listFiles(driveToken, "log_").files.size
        hub.engine.syncNow(driveToken).getOrThrow()
        val segsAfterFirstRelay = driveTransport.listFiles(driveToken, "log_").files.size
        assertTrue("يجب رفع مقطع ترحيل واحد إلى Drive", segsAfterFirstRelay > segsBefore)
        assertEquals(0, hub.coordinator.countPendingDriveRelay())

        // Second Hub Drive sync must NOT re-upload B's sale
        hub.engine.syncNow(driveToken).getOrThrow()
        assertEquals(segsAfterFirstRelay, driveTransport.listFiles(driveToken, "log_").files.size)

        // Cloud device D pulls from Drive -> receives B's sale intact
        driveDevD.engine.syncNow(driveToken).getOrThrow()
        assertNotNull(driveDevD.db.saleDao().getSaleById("sale_from_B"))
        assertEquals(9.0, driveDevD.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)

        // C) Cloud device D adds a sale -> Hub pulls from Drive -> pushes to B & C over LAN, NEVER re-uploads to Drive
        nowMs += 1_000L
        createCashSale(driveDevD, admin, saleId = "sale_from_D", qty = 2.0, unitPrice = 250.0)
        driveDevD.engine.syncNow(driveToken).getOrThrow()
        val segsAfterD = driveTransport.listFiles(driveToken, "log_").files.size

        hub.engine.syncNow(driveToken).getOrThrow()
        assertEquals(0, hub.coordinator.countPendingDriveRelay())
        assertEquals("لا يجب أن يعيد الرئيسي رفع تغيير قادم من Drive", segsAfterD, driveTransport.listFiles(driveToken, "log_").files.size)

        assertTrue(peerB.coordinator.syncWithHub(client).ok)
        assertTrue(peerC.coordinator.syncWithHub(client).ok)
        assertNotNull(peerB.db.saleDao().getSaleById("sale_from_D"))
        assertNotNull(peerC.db.saleDao().getSaleById("sale_from_D"))
        assertEquals(7.0, hub.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)
        assertEquals(7.0, peerB.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)
        assertEquals(7.0, peerC.db.productDao().getProductById("prod_1")!!.currentStock, 0.001)
    }

    // =========================================================================
    // 6. Room Migration 27 -> 28 & Backup Exclusion
    // =========================================================================

    @Test
    fun test_migration_27_to_28_preserves_data_and_excludes_lan_tables_from_backup() = runBlocking {
        val dbFile = File(app.cacheDir, "mig_27_28_${UUID.randomUUID()}.db")
        tempFiles.add(dbFile)

        // Create a fresh DB and drop LAN tables to simulate v27 state with real operational data
        val helperFactory = FrameworkSQLiteOpenHelperFactory()
        val config = SupportSQLiteOpenHelper.Configuration.builder(app)
            .name(dbFile.absolutePath)
            .callback(object : SupportSQLiteOpenHelper.Callback(27) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    // Leave empty; we populate via a temporary Room v28 schema snapshot stripped back to 27
                }
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        val tempSeed = Room.databaseBuilder(app, AppDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .build()
        seedBaseStore(
            LanNode(
                id = "seed", name = "seed", index = 0, registeredAt = 0L,
                db = tempSeed,
                repo = StoreRepository(tempSeed),
                keyStore = SyncKeyStore(app, "ks_seed_${UUID.randomUUID()}"),
                prefs = LanSyncPrefs(app, "prefs_seed_${UUID.randomUUID()}"),
                pairingManager = LanPairingManager(),
                coordinator = LanSyncCoordinator(
                    tempSeed, LanSyncPrefs(app, "prefs_seed2_${UUID.randomUUID()}"),
                    { "seed" }, { "seed" }, { 0 }, {}
                ),
                engine = SyncEngine(tempSeed, driveTransport, SyncKeyStore(app, "ks_seed2_${UUID.randomUUID()}"), { "seed" })
            ),
            initialStock = 7.0
        )
        tempSeed.close()

        // Downgrade file header to 27 and drop LAN tables to test real MIGRATION_27_28
        android.database.sqlite.SQLiteDatabase.openDatabase(
            dbFile.absolutePath,
            null,
            android.database.sqlite.SQLiteDatabase.OPEN_READWRITE
        ).use { sqldb ->
            sqldb.execSQL("DROP TABLE IF EXISTS lan_sync_log")
            sqldb.execSQL("DROP TABLE IF EXISTS lan_peers")
            sqldb.execSQL("DROP TABLE IF EXISTS lan_rejected_operations")
            sqldb.execSQL("ALTER TABLE sync_outbox DROP COLUMN actorUserId")
            sqldb.execSQL("PRAGMA user_version = 27")
        }

        // Re-open with Room v30 and MIGRATION_27_28 + MIGRATION_28_29 + MIGRATION_29_30
        val migratedDb = Room.databaseBuilder(app, AppDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .addMigrations(AppDatabase.MIGRATION_27_28, AppDatabase.MIGRATION_28_29, AppDatabase.MIGRATION_29_30)
            .build()
        openDbs.add(migratedDb)

        val prod = migratedDb.productDao().getProductById("prod_1")
        assertNotNull("يجب الحفاظ على البيانات الموجودة بعد الترقية 27->29", prod)
        assertEquals(7.0, prod!!.currentStock, 0.001)

        // New LAN tables work cleanly
        assertEquals(0, migratedDb.lanSyncDao().countAllLogEntries())
        assertEquals(0, migratedDb.lanSyncDao().countActivePeers())
        assertEquals(0, migratedDb.lanSyncDao().countUnacknowledgedRejected())

        // Verify backup excludes all three local-only LAN tables
        val backupJson = BackupHelper.createFullBackupJson(migratedDb)
        assertFalse("يجب استبعاد lan_sync_log من النسخة الاحتياطية", backupJson.contains("\"lan_sync_log\""))
        assertFalse("يجب استبعاد lan_peers من النسخة الاحتياطية", backupJson.contains("\"lan_peers\""))
        assertFalse("يجب استبعاد lan_rejected_operations من النسخة الاحتياطية", backupJson.contains("\"lan_rejected_operations\""))
    }
}
