package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.InMemoryDriveSyncTransport
import com.example.cloud.MediaSyncCoordinator
import com.example.cloud.SyncEngine
import com.example.cloud.SyncKeyStore
import com.example.data.local.AppDatabase
import com.example.data.model.DamagedStockReason
import com.example.data.model.MediaOwnerType
import com.example.data.model.Permissions
import com.example.data.model.ProductEntity
import com.example.data.model.StockMovementType
import com.example.data.model.StoreSettingsEntity
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.data.repository.StoreRepository
import com.example.domain.model.DateRangeBounds
import com.example.domain.model.DateRangeType
import com.example.util.media.MediaPrefs
import com.example.util.media.MediaRepository
import com.example.util.media.MediaStorage
import com.example.util.reports.ReportDataLoader
import com.example.util.reports.ReportExportType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FollowUpItem3And4DamagedTest {

    private lateinit var context: Context
    private lateinit var dbA: AppDatabase
    private lateinit var dbB: AppDatabase
    private lateinit var dirA: File
    private lateinit var dirB: File
    private lateinit var storageA: MediaStorage
    private lateinit var storageB: MediaStorage
    private lateinit var prefsA: MediaPrefs
    private lateinit var prefsB: MediaPrefs
    private lateinit var repoA: StoreRepository
    private lateinit var mediaRepoA: MediaRepository
    private lateinit var mediaRepoB: MediaRepository
    private lateinit var admin: UserEntity
    private lateinit var warehouseAdjustOnly: UserEntity
    private lateinit var noPermsUser: UserEntity
    private lateinit var prod: ProductEntity

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        dirA = File(context.cacheDir, "dmg_a_${UUID.randomUUID()}").apply { mkdirs() }
        dirB = File(context.cacheDir, "dmg_b_${UUID.randomUUID()}").apply { mkdirs() }
        storageA = MediaStorage(dirA)
        storageB = MediaStorage(dirB)
        prefsA = MediaPrefs(context, "dmg_prefs_a_${UUID.randomUUID()}")
        prefsB = MediaPrefs(context, "dmg_prefs_b_${UUID.randomUUID()}")

        dbA = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        dbB = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()

        repoA = StoreRepository(dbA)
        mediaRepoA = MediaRepository(dbA, storageA, prefsA, deviceIdProvider = { "dev_A" })
        mediaRepoB = MediaRepository(dbB, storageB, prefsB, deviceIdProvider = { "dev_B" })

        admin = UserEntity(
            id = "u_admin_d34",
            username = "admin_d34",
            fullName = "مدير",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            isActive = true
        )
        warehouseAdjustOnly = UserEntity(
            id = "u_wh_d34",
            username = "wh_d34",
            fullName = "أمين مخزن",
            role = UserRole.WAREHOUSE.name,
            permissions = Permissions.getDefaultPermissionsForRole(UserRole.WAREHOUSE).joinToString(","),
            isActive = true
        )
        noPermsUser = UserEntity(
            id = "u_none_d34",
            username = "none_d34",
            fullName = "مستخدم محدود",
            role = UserRole.CUSTOM.name,
            permissions = Permissions.PRODUCTS_VIEW,
            isActive = true
        )
        dbA.userDao().insertUser(admin)
        dbA.userDao().insertUser(warehouseAdjustOnly)
        dbA.userDao().insertUser(noPermsUser)
        dbA.storeSettingsDao().upsertSettings(StoreSettingsEntity(id = 1, allowNegativeStock = false, mediaEnabled = true))

        prod = ProductEntity(id = "p_d34", name = "صنف تالف", buyPrice = 40.0, sellPrice = 70.0, currentStock = 0.0, isActive = true)
        dbA.productDao().insertProduct(prod)
        repoA.adjustProductStock(prod.id, 20.0, "افتتاحي", StockMovementType.ADJUSTMENT_INCREASE, admin)
    }

    @After
    fun tearDown() {
        dbA.close()
        dbB.close()
        dirA.deleteRecursively()
        dirB.deleteRecursively()
    }

    private fun makeJpeg(color: Int, w: Int = 200, h: Int = 150): ByteArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(color)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
        bmp.recycle()
        return out.toByteArray()
    }

    @Test
    fun writeOffPermission_warehouseCanDamageAndRestore_butCannotWriteOffOrWriteOffDirectly() = runBlocking {
        // Warehouse (has INVENTORY_ADJUST, NO INVENTORY_WRITE_OFF) CAN mark damaged and restore
        val dmg = repoA.markStockDamaged(prod.id, 5.0, DamagedStockReason.BROKEN.name, "كسر", warehouseAdjustOnly)
        assertEquals(15.0, dbA.productDao().getProductById(prod.id)!!.currentStock, 0.001)

        repoA.restoreDamagedStock(prod.id, 2.0, "سليم", currentUser = warehouseAdjustOnly)
        assertEquals(17.0, dbA.productDao().getProductById(prod.id)!!.currentStock, 0.001)

        // Warehouse CANNOT writeOffDamagedStock
        val woFail = runCatching {
            repoA.writeOffDamagedStock(prod.id, 1.0, DamagedStockReason.BROKEN.name, "محاولة إعدام", dmg.id, warehouseAdjustOnly)
        }
        assertTrue("Expected writeOffDamagedStock to require INVENTORY_WRITE_OFF", woFail.isFailure)

        // Warehouse CANNOT writeOffDirectly and stock must remain unchanged (no orphan DAMAGE row)
        val entriesBefore = dbA.damagedStockDao().getAllEntriesSync().size
        val directFail = runCatching {
            repoA.writeOffDirectly(prod.id, 1.0, DamagedStockReason.LOST.name, "محاولة مباشرة", warehouseAdjustOnly)
        }
        assertTrue("Expected writeOffDirectly to require INVENTORY_WRITE_OFF", directFail.isFailure)
        assertEquals(17.0, dbA.productDao().getProductById(prod.id)!!.currentStock, 0.001)
        assertEquals(entriesBefore, dbA.damagedStockDao().getAllEntriesSync().size)

        // Admin (has INVENTORY_WRITE_OFF) CAN writeOffDamagedStock and writeOffDirectly
        repoA.writeOffDamagedStock(prod.id, 1.0, DamagedStockReason.EXPIRED.name, "إعدام مصرح", dmg.id, admin)
        repoA.writeOffDirectly(prod.id, 2.0, DamagedStockReason.LOST.name, "إعدام مباشر مصرح", admin)
        assertEquals(15.0, dbA.productDao().getProductById(prod.id)!!.currentStock, 0.001)
    }

    @Test
    fun damageImages_max3Cap_permissions_mediaDisabled_andReportImageCount() = runBlocking {
        val dmg = repoA.markStockDamaged(prod.id, 3.0, DamagedStockReason.BROKEN.name, "صورة", admin)

        // User without INVENTORY_ADJUST rejected for add/view/delete
        assertTrue(runCatching { mediaRepoA.addDamageImageFromBytes(dmg.id, makeJpeg(Color.RED), currentUser = noPermsUser) }.isFailure)
        assertTrue(runCatching { mediaRepoA.getDamageImages(dmg.id, noPermsUser) }.isFailure)

        // Add 3 images (with INVENTORY_ADJUST)
        val a1 = mediaRepoA.addDamageImageFromBytes(dmg.id, makeJpeg(Color.RED), currentUser = warehouseAdjustOnly)
        val a2 = mediaRepoA.addDamageImageFromBytes(dmg.id, makeJpeg(Color.GREEN), currentUser = warehouseAdjustOnly)
        val a3 = mediaRepoA.addDamageImageFromBytes(dmg.id, makeJpeg(Color.BLUE), currentUser = warehouseAdjustOnly)
        assertEquals(MediaOwnerType.DAMAGE.name, a1.ownerType)
        assertEquals(3, mediaRepoA.getDamageImages(dmg.id, warehouseAdjustOnly).size)

        // 4th image rejected
        assertTrue(runCatching { mediaRepoA.addDamageImageFromBytes(dmg.id, makeJpeg(Color.YELLOW), currentUser = warehouseAdjustOnly) }.isFailure)

        // Unauthorized delete rejected; authorized delete works
        assertTrue(runCatching { mediaRepoA.deleteDamageImage(a3.id, noPermsUser) }.isFailure)
        mediaRepoA.deleteDamageImage(a3.id, warehouseAdjustOnly)
        assertEquals(2, mediaRepoA.getDamageImages(dmg.id, warehouseAdjustOnly).size)

        // Report DAMAGED_AND_WRITEOFF includes image count = 2
        val now = System.currentTimeMillis()
        val reportData = ReportDataLoader.load(
            db = dbA,
            repository = repoA,
            type = ReportExportType.DAMAGED_AND_WRITEOFF,
            bounds = DateRangeBounds(DateRangeType.CUSTOM, now - 86_400_000L, now + 86_400_000L, "اختبار"),
            actor = admin,
            nowMillis = now
        )
        assertEquals(2, reportData.damagedImageCounts[dmg.id])

        // mediaEnabled = false rejects new image uploads
        dbA.storeSettingsDao().upsertSettings(StoreSettingsEntity(id = 1, allowNegativeStock = false, mediaEnabled = false))
        assertTrue(runCatching { mediaRepoA.addDamageImageFromBytes(dmg.id, makeJpeg(Color.CYAN), currentUser = admin) }.isFailure)
    }

    @Test
    fun damageImages_syncBetweenTwoDevices_andSoftDeletePropagates() = runBlocking {
        val ksA = SyncKeyStore(context, "ks_d34_a_${UUID.randomUUID()}")
        val ksB = SyncKeyStore(context, "ks_d34_b_${UUID.randomUUID()}")
        val transport = InMemoryDriveSyncTransport()
        val engineA = SyncEngine(dbA, transport, ksA, deviceIdProvider = { "dev_A" }, deviceNameProvider = { "A" })
        val engineB = SyncEngine(dbB, transport, ksB, deviceIdProvider = { "dev_B" }, deviceNameProvider = { "B" })
        val token = "tok_d34"
        val pass = "Pass#Dmg34"

        engineA.createNewStore(token, "st_d34", "متجر", pass, admin).getOrThrow()
        engineB.connectToExistingStore(token, pass).getOrThrow()

        val dmg = repoA.markStockDamaged(prod.id, 2.0, DamagedStockReason.WATER_DAMAGE.name, "تالف شحن", admin)
        val asset = mediaRepoA.addDamageImageFromBytes(dmg.id, makeJpeg(Color.MAGENTA), currentUser = admin)

        // Push metadata + blobs from A, pull on B
        engineA.syncNow(token).getOrThrow()
        MediaSyncCoordinator(dbA, storageA, prefsA, transport, ksA).syncMedia(token).getOrThrow()
        engineB.syncNow(token).getOrThrow()
        MediaSyncCoordinator(dbB, storageB, prefsB, transport, ksB).syncMedia(token).getOrThrow()

        val onB = mediaRepoB.getDamageImages(dmg.id, admin)
        assertEquals(1, onB.size)
        assertEquals(asset.contentHash, onB.single().contentHash)
        assertTrue("Expected thumbnail downloaded on device B", storageB.hasThumb(asset.thumbHash))

        // Delete on A and sync deletion to B
        mediaRepoA.deleteDamageImage(asset.id, admin)
        engineA.syncNow(token).getOrThrow()
        engineB.syncNow(token).getOrThrow()
        assertEquals(0, mediaRepoB.getDamageImages(dmg.id, admin).size)
    }
}
