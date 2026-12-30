package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.DriveProtocolCodec
import com.example.cloud.InMemoryDriveSyncTransport
import com.example.cloud.InitialSyncChoice
import com.example.cloud.SyncEngine
import com.example.cloud.SyncKeyStore
import com.example.data.local.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.CustomerEntity
import com.example.data.model.OrderEntity
import com.example.data.model.OrderStatus
import com.example.data.model.ProductEntity
import com.example.data.model.StoreSettingsEntity
import com.example.data.model.SyncStateEntity
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.util.SecurityUtils
import kotlinx.coroutines.runBlocking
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
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ReferenceGcRetentionTest {

    private val token = "tok-ref-gc"
    private val storeId = "store_ref_gc_1"
    private val syncPassword = "RefGcPassword!2026"

    private lateinit var appContext: Context
    private lateinit var transport: InMemoryDriveSyncTransport
    private val openedDbs = mutableListOf<AppDatabase>()
    private val tempDirs = mutableListOf<File>()
    private var nowMs = 1_760_500_000_000L

    private class DeviceNode(
        val deviceId: String,
        val deviceName: String,
        val db: AppDatabase,
        val keyStore: SyncKeyStore,
        val engine: SyncEngine,
        var index: Int = 0,
        var registeredAt: Long = 0L,
        var activeUserId: String? = null
    )

    @Before
    fun setUp() {
        appContext = ApplicationProvider.getApplicationContext()
        nowMs = 1_760_500_000_000L
        transport = InMemoryDriveSyncTransport(nowProvider = { nowMs })
    }

    @After
    fun tearDown() {
        openedDbs.forEach { runCatching { it.close() } }
        openedDbs.clear()
        tempDirs.forEach { runCatching { it.deleteRecursively() } }
        tempDirs.clear()
    }

    private fun createTempDir(): File {
        val dir = File(appContext.cacheDir, "ref_gc_test_${UUID.randomUUID()}")
        dir.mkdirs()
        tempDirs.add(dir)
        return dir
    }

    private fun createNode(deviceId: String, deviceName: String): DeviceNode {
        val db = Room.inMemoryDatabaseBuilder(appContext, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        openedDbs.add(db)
        val ksPrefsName = "ks_ref_gc_${deviceId}_${UUID.randomUUID()}"
        appContext.getSharedPreferences(ksPrefsName, Context.MODE_PRIVATE).edit().clear().commit()
        val keyStore = SyncKeyStore(appContext, ksPrefsName)
        var currentIndex = 0
        var currentRegAt = 0L
        var nodeRef: DeviceNode? = null
        val engine = SyncEngine(
            db = db,
            transport = transport,
            keyStore = keyStore,
            deviceIdProvider = { deviceId },
            deviceNameProvider = { deviceName },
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
            currentUserIdProvider = { nodeRef?.activeUserId },
            clock = { nowMs }
        )
        val node = DeviceNode(deviceId, deviceName, db, keyStore, engine)
        nodeRef = node
        return node
    }

    private suspend fun seedStore(node: DeviceNode): UserEntity {
        node.db.syncDao().putState(SyncStateEntity(SyncStateEntity.KEY_DEVICE_ID, node.deviceId))
        val salt = SecurityUtils.generateSalt()
        val admin = UserEntity(
            id = "u_admin",
            username = "admin",
            fullName = "المدير",
            role = UserRole.ADMIN.name,
            pinHash = SecurityUtils.hashPin("9514", salt),
            pinSalt = salt,
            isActive = true
        )
        node.db.userDao().insertUser(admin)
        node.db.storeSettingsDao().upsertSettings(StoreSettingsEntity(id = 1, storeName = "متجري"))
        node.db.accountDao().insertAccount(AccountEntity(id = "acc_cash", name = "الخزينة", type = "CASH", isDefault = true))
        node.db.productDao().insertProduct(ProductEntity(id = "p_1", name = "صنف ١", sellPrice = 100.0, buyPrice = 50.0, currentStock = 50.0))
        node.db.customerDao().insertCustomer(CustomerEntity(id = "c_1", name = "عميل ١", phone = "01000000001"))
        node.activeUserId = admin.id
        return admin
    }

    private suspend fun listAllDriveFileIdsWithPrefix(prefix: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        var pageToken: String? = null
        do {
            val page = transport.listFiles(token, prefix, pageToken)
            page.files.forEach { result[it.id] = it.name }
            pageToken = page.nextPageToken
        } while (!pageToken.isNullOrBlank())
        return result
    }

    @Test
    fun referenceSnapshotAndPostReferenceSegmentsSurviveManySyncsUntilLaggingPeerAdopts() = runBlocking {
        val devA = createNode("dev_a", "جهاز أ")
        val devB = createNode("dev_b", "جهاز ب")
        val adminA = seedStore(devA)

        devA.engine.createNewStore(token, storeId, "متجري", syncPassword).getOrThrow()
        devB.engine.connectToExistingStore(
            accessToken = token,
            syncPassword = syncPassword,
            initialChoice = InitialSyncChoice.USE_CLOUD,
            createSafetyBackup = { "/tmp/join_b.zip" }
        ).getOrThrow()
        devB.activeUserId = adminA.id

        // Publish reference snapshot from A containing ord_ref_base
        nowMs += 1_000L
        devA.db.orderDao().insertOrder(
            OrderEntity(
                id = "ord_ref_base",
                orderNumber = 1L,
                customerId = "c_1",
                customerName = "عميل ١",
                status = OrderStatus.NEW.name,
                finalAmount = 150.0,
                createdAt = nowMs,
                updatedAt = nowMs
            )
        )
        val refMeta = devA.engine.publishReferenceSnapshot(token, adminA).getOrThrow()
        val refSnapId = refMeta.referenceSnapshotFileId!!
        val refEpoch = refMeta.referenceEpoch
        assertEquals(1L, refEpoch)
        val refCovA = refMeta.referenceSnapshotSeqByDevice[devA.deviceId] ?: 0L

        // Device B stays offline/lagging while Device A creates 5 more orders + 5 forced snapshots & GC cycles
        val postRefOrderIds = mutableListOf<String>()
        for (i in 1..5) {
            nowMs += 5_000L
            val orderId = "ord_post_ref_$i"
            postRefOrderIds.add(orderId)
            devA.db.orderDao().insertOrder(
                OrderEntity(
                    id = orderId,
                    orderNumber = (i + 1).toLong(),
                    customerId = "c_1",
                    customerName = "عميل ١",
                    status = OrderStatus.NEW.name,
                    finalAmount = 100.0 * i,
                    createdAt = nowMs,
                    updatedAt = nowMs
                )
            )
            devA.engine.syncNow(accessToken = token, forceSnapshotAndGc = true).getOrThrow()
        }

        // Verify the reference snapshot is STILL on Drive despite 5 newer snapshots (> MAX_RETAINED_SNAPSHOTS = 2)
        val snapshotsAfterManySyncs = listAllDriveFileIdsWithPrefix(DriveProtocolCodec.SNAPSHOT_PREFIX)
        assertTrue(
            "Reference snapshot must be retained while dev_b has not adopted it",
            snapshotsAfterManySyncs.containsKey(refSnapId)
        )
        assertTrue(snapshotsAfterManySyncs.size >= 3)

        // Verify ALL post-reference log segments from A are STILL on Drive
        val postRefLogsBeforeAdopt = listAllDriveFileIdsWithPrefix(DriveProtocolCodec.LOG_SEGMENT_PREFIX)
            .values
            .mapNotNull { DriveProtocolCodec.parseLogSegmentName(it) }
            .filter { it.deviceId == devA.deviceId && it.seq > refCovA }
        assertTrue("Post-reference segments from dev_a must be retained", postRefLogsBeforeAdopt.size >= 5)

        // Now lagging Device B comes online and adopts the reference snapshot successfully
        val preview = devB.engine.checkPendingReferenceSnapshot(token).getOrThrow()
        assertNotNull(preview)
        assertEquals(refEpoch, preview!!.referenceEpoch)

        val adoptRes = devB.engine.adoptReferenceSnapshot(
            accessToken = token,
            expectedEpoch = refEpoch,
            exportDir = createTempDir(),
            createSafetyBackup = { "/tmp/ref_adopt_backup.zip" }
        ).getOrThrow()
        assertEquals(refEpoch, adoptRes.referenceEpoch)

        // B MUST have the reference order AND every single post-reference order!
        assertNotNull(devB.db.orderDao().getOrderById("ord_ref_base"))
        for (oid in postRefOrderIds) {
            assertNotNull("Lagging peer must receive post-reference order $oid", devB.db.orderDao().getOrderById(oid))
        }

        // Sync B once so A sees B's adoptedReferenceEpoch + latest appliedSeq, then run GC on A
        devB.engine.syncNow(token).getOrThrow()
        nowMs += 5_000L
        devA.engine.syncNow(accessToken = token, forceSnapshotAndGc = true).getOrThrow()

        // Now that ALL active devices have adopted refEpoch, the old reference snapshot IS eligible to be pruned
        val snapshotsAfterAllAdopted = listAllDriveFileIdsWithPrefix(DriveProtocolCodec.SNAPSHOT_PREFIX)
        assertFalse(
            "Reference snapshot should be pruned once all active devices have adopted it",
            snapshotsAfterAllAdopted.containsKey(refSnapId)
        )
    }

    @Test
    fun referenceSnapshotCanBePrunedAfter14DaysEvenIfLaggingPeerNeverAdopts() = runBlocking {
        val devA = createNode("dev_a", "جهاز أ")
        val devB = createNode("dev_b", "جهاز ب")
        val adminA = seedStore(devA)

        devA.engine.createNewStore(token, storeId, "متجري", syncPassword).getOrThrow()
        devB.engine.connectToExistingStore(
            accessToken = token,
            syncPassword = syncPassword,
            initialChoice = InitialSyncChoice.USE_CLOUD,
            createSafetyBackup = { "/tmp/join_b.zip" }
        ).getOrThrow()

        nowMs += 1_000L
        val refMeta = devA.engine.publishReferenceSnapshot(token, adminA).getOrThrow()
        val refSnapId = refMeta.referenceSnapshotFileId!!

        // At day 13, reference MUST still be retained
        nowMs += 13L * 24L * 60L * 60L * 1000L
        for (i in 1..3) {
            nowMs += 1_000L
            devA.engine.syncNow(accessToken = token, forceSnapshotAndGc = true).getOrThrow()
        }
        val snapshotsAtDay13 = listAllDriveFileIdsWithPrefix(DriveProtocolCodec.SNAPSHOT_PREFIX)
        assertTrue("Reference snapshot must still be kept at day 13", snapshotsAtDay13.containsKey(refSnapId))

        // At day 15 (>= 14 days), reference retention expires and GC may prune it
        nowMs += 2L * 24L * 60L * 60L * 1000L
        devA.engine.syncNow(accessToken = token, forceSnapshotAndGc = true).getOrThrow()
        val snapshotsAtDay15 = listAllDriveFileIdsWithPrefix(DriveProtocolCodec.SNAPSHOT_PREFIX)
        assertFalse("Reference snapshot should be eligible for pruning after 14 days", snapshotsAtDay15.containsKey(refSnapId))
    }
}
