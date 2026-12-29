package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.*
import com.example.data.local.AppDatabase
import com.example.data.model.*
import com.example.data.repository.StoreRepository
import com.example.util.SecurityUtils
import com.example.util.UnitPolicy
import kotlinx.coroutines.runBlocking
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
class ReconnectSegmentSeqAndDecimalReturnTest {

    private lateinit var app: MatgariApp
    private lateinit var transport: InMemoryDriveSyncTransport
    private val openDbs = mutableListOf<AppDatabase>()

    private val storeId = "store_reconnect_seq"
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
        val ksPrefsName = "ks_reconn_${id}_${UUID.randomUUID()}"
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

    private suspend fun createAdminAndSeed(db: AppDatabase): UserEntity {
        val salt = SecurityUtils.generateSalt()
        val hash = SecurityUtils.hashPin("7531", salt)
        val admin = UserEntity(
            id = "user_admin_reconn",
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
        db.accountDao().insertAccount(
            AccountEntity(
                id = "acc_cash",
                name = "الخزينة",
                type = AccountType.CASH_DRAWER.name,
                balance = 1000.0,
                isDefault = true
            )
        )
        db.storeSettingsDao().upsertSettings(
            StoreSettingsEntity(id = 1, storeName = "متجر الاختبار", currencySymbol = "ج.م")
        )
        db.productDao().insertProduct(
            ProductEntity(
                id = "p_sugar",
                name = "سكر",
                unit = "كجم",
                allowDecimalQty = true,
                buyPrice = 20.0,
                sellPrice = 40.0,
                currentStock = 10.0
            )
        )
        return admin
    }

    @Test
    fun reconnectWithSameDeviceId_useCloud_preservesSegmentSeqAndPeerReceivesNewSale() = runBlocking {
        val devA = createNode("dev_A", "جهاز A")
        val devB = createNode("dev_B", "جهاز B")
        val admin = createAdminAndSeed(devA.db)

        // A creates store
        devA.engine.createNewStore(token, storeId, "متجر الاختبار", syncPassword, actor = admin).getOrThrow()

        // A makes sale 1 and uploads (seq = 1)
        nowMs += 1_000L
        devA.repo.createSale(
            sale = SaleEntity(
                id = "sale_a_1",
                invoiceNumber = 1001L,
                customerName = "عميل نقدي",
                totalAmount = 40.0,
                finalAmount = 40.0,
                paidAmount = 40.0,
                paidAtSale = 40.0,
                remainingAmount = 0.0,
                accountId = "acc_cash",
                paymentMethod = "نقدي",
                userId = admin.id,
                createdAt = nowMs
            ),
            items = listOf(
                SaleItemEntity(
                    id = "si_a_1",
                    saleId = "sale_a_1",
                    productId = "p_sugar",
                    productName = "سكر",
                    quantity = 1.0,
                    unitPrice = 40.0,
                    buyCost = 20.0,
                    subtotal = 40.0
                )
            ),
            currentUser = admin
        )
        devA.engine.syncNow(token).getOrThrow()
        val seqBeforeReconnect = devA.db.syncDao().getStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 0L)
        assertTrue("Expected seqBeforeReconnect >= 1, got $seqBeforeReconnect", seqBeforeReconnect >= 1L)

        // B joins and receives sale 1
        nowMs += 1_000L
        devB.engine.connectToExistingStore(
            accessToken = token,
            syncPassword = syncPassword,
            initialChoice = InitialSyncChoice.USE_CLOUD,
            actor = null
        ).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()
        assertNotNull(devB.db.saleDao().getSaleById("sale_a_1"))

        // A unlinks and reconnects with same deviceId (USE_CLOUD)
        nowMs += 1_000L
        devA.keyStore.clear()
        val res = devA.engine.connectToExistingStore(
            accessToken = token,
            syncPassword = syncPassword,
            initialChoice = InitialSyncChoice.USE_CLOUD,
            createSafetyBackup = { "fake_backup_path" },
            actor = admin
        ).getOrThrow()
        assertTrue(res is ConnectToStoreResult.Connected)

        val seqAfterReconnect = devA.db.syncDao().getStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 0L)
        assertTrue(
            "Segment seq MUST NOT reset to 0 on reconnect (before=$seqBeforeReconnect, after=$seqAfterReconnect)",
            seqAfterReconnect >= seqBeforeReconnect
        )

        // A creates sale 2 and uploads
        nowMs += 1_000L
        devA.repo.createSale(
            sale = SaleEntity(
                id = "sale_a_2",
                invoiceNumber = 1002L,
                customerName = "عميل نقدي",
                totalAmount = 80.0,
                finalAmount = 80.0,
                paidAmount = 80.0,
                paidAtSale = 80.0,
                remainingAmount = 0.0,
                accountId = "acc_cash",
                paymentMethod = "نقدي",
                userId = admin.id,
                createdAt = nowMs
            ),
            items = listOf(
                SaleItemEntity(
                    id = "si_a_2",
                    saleId = "sale_a_2",
                    productId = "p_sugar",
                    productName = "سكر",
                    quantity = 2.0,
                    unitPrice = 40.0,
                    buyCost = 20.0,
                    subtotal = 80.0
                )
            ),
            currentUser = admin
        )
        devA.engine.syncNow(token).getOrThrow()
        val seqAfterSale2 = devA.db.syncDao().getStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 0L)
        assertTrue(
            "Segment seq must strictly advance past $seqBeforeReconnect after sale 2 (got $seqAfterSale2)",
            seqAfterSale2 > seqBeforeReconnect
        )

        // B syncs and MUST receive sale 2
        nowMs += 1_000L
        devB.engine.syncNow(token).getOrThrow()
        assertNotNull(
            "Device B MUST receive sale_a_2 created by Device A after reconnect",
            devB.db.saleDao().getSaleById("sale_a_2")
        )
    }

    @Test
    fun reconnectWithSameDeviceId_uploadLocal_continuesPastPeerAppliedSeqAndPeerReceivesNewSale() = runBlocking {
        val devA = createNode("dev_A_up", "جهاز A")
        val devB = createNode("dev_B_up", "جهاز B")
        val admin = createAdminAndSeed(devA.db)

        devA.engine.createNewStore(token, storeId, "متجر الاختبار", syncPassword, actor = admin).getOrThrow()
        nowMs += 1_000L
        devA.repo.createSale(
            sale = SaleEntity(
                id = "sale_up_1",
                invoiceNumber = 2001L,
                customerName = "عميل نقدي",
                totalAmount = 40.0,
                finalAmount = 40.0,
                paidAmount = 40.0,
                paidAtSale = 40.0,
                remainingAmount = 0.0,
                accountId = "acc_cash",
                paymentMethod = "نقدي",
                userId = admin.id,
                createdAt = nowMs
            ),
            items = listOf(
                SaleItemEntity(
                    id = "si_up_1",
                    saleId = "sale_up_1",
                    productId = "p_sugar",
                    productName = "سكر",
                    quantity = 1.0,
                    unitPrice = 40.0,
                    buyCost = 20.0,
                    subtotal = 40.0
                )
            ),
            currentUser = admin
        )
        devA.engine.syncNow(token).getOrThrow()
        val seqBefore = devA.db.syncDao().getStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 0L)
        assertTrue(seqBefore >= 1L)

        // B joins and acknowledges A's seq
        nowMs += 1_000L
        devB.engine.connectToExistingStore(token, syncPassword, InitialSyncChoice.USE_CLOUD).getOrThrow()
        devB.engine.syncNow(token).getOrThrow()
        assertNotNull(devB.db.saleDao().getSaleById("sale_up_1"))

        // Simulate A having lost local seq counter (e.g. fresh local DB / backup) and reconnecting with UPLOAD_LOCAL
        nowMs += 1_000L
        devA.keyStore.clear()
        devA.db.syncDao().putStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 0L)
        devA.engine.connectToExistingStore(
            accessToken = token,
            syncPassword = syncPassword,
            initialChoice = InitialSyncChoice.UPLOAD_LOCAL,
            createSafetyBackup = { "fake_backup_path" },
            actor = admin
        ).getOrThrow()

        val seqAfter = devA.db.syncDao().getStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 0L)
        assertTrue(
            "UPLOAD_LOCAL reconnect must preserve max segment seq (before=$seqBefore, after=$seqAfter)",
            seqAfter >= seqBefore
        )

        nowMs += 1_000L
        devA.repo.createSale(
            sale = SaleEntity(
                id = "sale_up_2",
                invoiceNumber = 2002L,
                customerName = "عميل نقدي",
                totalAmount = 40.0,
                finalAmount = 40.0,
                paidAmount = 40.0,
                paidAtSale = 40.0,
                remainingAmount = 0.0,
                accountId = "acc_cash",
                paymentMethod = "نقدي",
                userId = admin.id,
                createdAt = nowMs
            ),
            items = listOf(
                SaleItemEntity(
                    id = "si_up_2",
                    saleId = "sale_up_2",
                    productId = "p_sugar",
                    productName = "سكر",
                    quantity = 1.0,
                    unitPrice = 40.0,
                    buyCost = 20.0,
                    subtotal = 40.0
                )
            ),
            currentUser = admin
        )
        devA.engine.syncNow(token).getOrThrow()

        nowMs += 1_000L
        devB.engine.syncNow(token).getOrThrow()
        assertNotNull(
            "Device B MUST receive sale_up_2 after A reconnected with UPLOAD_LOCAL",
            devB.db.saleDao().getSaleById("sale_up_2")
        )
    }

    @Test
    fun reconnectWithSameDeviceId_picksMaxOfRemoteStateAndPeerAppliedSeqEvenWhenSegmentsGone() = runBlocking {
        val devA = createNode("dev_A_max", "جهاز A")
        val devB = createNode("dev_B_max", "جهاز B")
        val admin = createAdminAndSeed(devA.db)

        devA.engine.createNewStore(token, storeId, "متجر الاختبار", syncPassword, actor = admin).getOrThrow()
        devB.engine.connectToExistingStore(token, syncPassword, InitialSyncChoice.USE_CLOUD).getOrThrow()

        // Read store meta + key so we can push a peer state claiming B already applied A up to seq 9,
        // while A's local seq is 0 and no segment files exist on Drive.
        val meta = devA.engine.fetchStoreMeta(token).getOrThrow()!!
        val keyBytes = devA.keyStore.loadKey()!!
        val bState = RemoteDeviceState(
            deviceId = devB.id,
            deviceName = devB.name,
            deviceIndex = devB.index,
            appVersion = "1.0",
            appVersionCode = 1,
            dbVersion = 31,
            protocolVersion = CloudStoreMeta.CURRENT_PROTOCOL_VERSION,
            registeredAt = devB.registeredAt,
            lastAppliedSeqByDevice = mapOf(devA.id to 9L),
            lastUploadedSeq = 0L,
            lastSeenAt = nowMs,
            keyVersion = meta.keyVersion
        )
        val bStateFile = transport.listFiles(token, DriveProtocolCodec.DEVICE_STATE_PREFIX)
            .files.first { it.name == DriveProtocolCodec.deviceStateFileName(devB.id) }
        val bStateEnc = SyncCrypto.encryptEnvelope(
            keyBytes = keyBytes,
            plaintext = DriveProtocolCodec.encodeRemoteDeviceState(bState),
            keyVersion = meta.keyVersion,
            deviceId = devB.id,
            seq = 0L,
            payloadType = "DEVICE_STATE"
        )
        transport.uploadFile(
            accessToken = token,
            name = bStateFile.name,
            mimeType = DriveProtocolCodec.MIME_MSYNC,
            bytes = bStateEnc,
            existingFileId = bStateFile.id
        )

        // Also reset A's local seq to 0 and reconnect
        devA.db.syncDao().putStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 0L)
        devA.keyStore.clear()
        devA.engine.connectToExistingStore(
            accessToken = token,
            syncPassword = syncPassword,
            initialChoice = InitialSyncChoice.USE_CLOUD,
            createSafetyBackup = { "fake_backup_path" },
            actor = admin
        ).getOrThrow()

        assertEquals(
            "Expected reconnect to resume from peer's lastAppliedSeqByDevice[A] = 9",
            9L,
            devA.db.syncDao().getStateLong(SyncStateEntity.KEY_LOCAL_SEGMENT_SEQ, 0L)
        )
    }

    @Test
    fun createSaleReturn_threeDecimalQty_fullReturn_succeeds() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        openDbs.add(db)
        val repo = StoreRepository(db)
        val admin = createAdminAndSeed(db)

        val sale = repo.createSale(
            sale = SaleEntity(
                id = "s_kg_full",
                customerName = "عميل نقدي",
                totalAmount = 50.16,
                finalAmount = 50.16,
                paidAmount = 50.16,
                remainingAmount = 0.0,
                paymentMethod = "نقدي",
                accountId = "acc_cash"
            ),
            items = listOf(
                SaleItemEntity(
                    id = "si_kg_full",
                    saleId = "s_kg_full",
                    productId = "p_sugar",
                    productName = "سكر",
                    itemType = ItemType.PRODUCT.name,
                    quantity = 1.254,
                    unitPrice = 40.0,
                    buyCost = 20.0,
                    subtotal = 50.16
                )
            ),
            currentUser = admin
        )
        assertEquals(8.746, UnitPolicy.roundQty(db.productDao().getProductById("p_sugar")!!.currentStock), 0.0001)

        val saleItem = db.saleDao().getItemsForSaleSync(sale.id).single()
        repo.createSaleReturn(
            saleId = sale.id,
            itemsToReturn = listOf(
                ReturnItemEntity(
                    returnId = "",
                    saleItemId = saleItem.id,
                    productId = saleItem.productId,
                    productName = saleItem.productName,
                    quantity = 1.254,
                    unitPrice = 40.0,
                    subtotal = 50.16
                )
            ),
            reason = "عيب في المنتج",
            refundAccountId = "acc_cash",
            currentUser = admin
        )

        assertEquals(10.0, UnitPolicy.roundQty(db.productDao().getProductById("p_sugar")!!.currentStock), 0.0001)
        assertEquals(SaleStatus.RETURNED.name, db.saleDao().getSaleById(sale.id)!!.status)
    }

    @Test
    fun createSaleReturn_threeDecimalQty_twoBatches_succeedsAndFormats3DecimalsOnError() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        openDbs.add(db)
        val repo = StoreRepository(db)
        val admin = createAdminAndSeed(db)

        val sale = repo.createSale(
            sale = SaleEntity(
                id = "s_kg_split",
                customerName = "عميل نقدي",
                totalAmount = 50.16,
                finalAmount = 50.16,
                paidAmount = 50.16,
                remainingAmount = 0.0,
                paymentMethod = "نقدي",
                accountId = "acc_cash"
            ),
            items = listOf(
                SaleItemEntity(
                    id = "si_kg_split",
                    saleId = "s_kg_split",
                    productId = "p_sugar",
                    productName = "سكر",
                    itemType = ItemType.PRODUCT.name,
                    quantity = 1.254,
                    unitPrice = 40.0,
                    buyCost = 20.0,
                    subtotal = 50.16
                )
            ),
            currentUser = admin
        )
        val saleItem = db.saleDao().getItemsForSaleSync(sale.id).single()

        // Batch 1: return 0.750 kg -> remaining 0.504 kg
        repo.createSaleReturn(
            saleId = sale.id,
            itemsToReturn = listOf(
                ReturnItemEntity(
                    returnId = "",
                    saleItemId = saleItem.id,
                    productId = saleItem.productId,
                    productName = saleItem.productName,
                    quantity = 0.750,
                    unitPrice = 40.0,
                    subtotal = 30.0
                )
            ),
            reason = "العميل غيّر رأيه",
            refundAccountId = "acc_cash",
            currentUser = admin
        )
        assertEquals(SaleStatus.PARTIALLY_RETURNED.name, db.saleDao().getSaleById(sale.id)!!.status)

        // Over-return 0.505 kg > 0.504 kg MUST fail with 3-decimal formatted message
        try {
            repo.createSaleReturn(
                saleId = sale.id,
                itemsToReturn = listOf(
                    ReturnItemEntity(
                        returnId = "",
                        saleItemId = saleItem.id,
                        productId = saleItem.productId,
                        productName = saleItem.productName,
                        quantity = 0.505,
                        unitPrice = 40.0,
                        subtotal = 20.20
                    )
                ),
                reason = "العميل غيّر رأيه",
                refundAccountId = "acc_cash",
                currentUser = admin
            )
            fail("Expected over-return of 0.505 when 0.504 remains to fail")
        } catch (e: IllegalStateException) {
            val msg = e.message.orEmpty()
            assertTrue("Expected message to show 0.505, got: $msg", msg.contains("0.505"))
            assertTrue("Expected message to show 0.504, got: $msg", msg.contains("0.504"))
        }

        // Batch 2: return exact remaining 0.504 kg -> RETURNED
        repo.createSaleReturn(
            saleId = sale.id,
            itemsToReturn = listOf(
                ReturnItemEntity(
                    returnId = "",
                    saleItemId = saleItem.id,
                    productId = saleItem.productId,
                    productName = saleItem.productName,
                    quantity = 0.504,
                    unitPrice = 40.0,
                    subtotal = 20.16
                )
            ),
            reason = "العميل غيّر رأيه",
            refundAccountId = "acc_cash",
            currentUser = admin
        )

        assertEquals(10.0, UnitPolicy.roundQty(db.productDao().getProductById("p_sugar")!!.currentStock), 0.0001)
        assertEquals(SaleStatus.RETURNED.name, db.saleDao().getSaleById(sale.id)!!.status)
    }
}
