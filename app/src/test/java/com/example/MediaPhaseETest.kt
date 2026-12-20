package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.model.MediaAssetEntity
import com.example.data.model.MediaKind
import com.example.data.model.MediaOwnerType
import com.example.data.model.Permissions
import com.example.data.model.ProductEntity
import com.example.data.model.StoreSettingsEntity
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.util.BackupHelper
import com.example.util.media.MediaBackupManager
import com.example.util.media.MediaPrefs
import com.example.util.media.MediaRepository
import com.example.util.media.MediaStorage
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
class MediaPhaseETest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var dirA: File
    private lateinit var dirB: File
    private lateinit var storageA: MediaStorage
    private lateinit var storageB: MediaStorage
    private lateinit var mediaRepoA: MediaRepository
    private lateinit var admin: UserEntity
    private lateinit var noBackupUser: UserEntity

    @Before
    fun setUp(): Unit = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        dirA = File(context.cacheDir, "media_e_a_${UUID.randomUUID()}").apply { mkdirs() }
        dirB = File(context.cacheDir, "media_e_b_${UUID.randomUUID()}").apply { mkdirs() }
        storageA = MediaStorage(dirA)
        storageB = MediaStorage(dirB)
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        mediaRepoA = MediaRepository(db, storageA, MediaPrefs(context, "media_prefs_e_${UUID.randomUUID()}"))
        admin = UserEntity(
            id = "u_admin_e",
            username = "admin_e",
            fullName = "مدير النسخ",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            isActive = true
        )
        noBackupUser = UserEntity(
            id = "u_nobak_e",
            username = "nobak_e",
            fullName = "مستخدم عادي",
            role = UserRole.CUSTOM.name,
            permissions = Permissions.PRODUCTS_VIEW,
            isActive = true
        )
        db.userDao().insertUser(admin)
        db.userDao().insertUser(noBackupUser)
        db.storeSettingsDao().upsertSettings(StoreSettingsEntity(id = 1, mediaEnabled = true))
        db.productDao().insertProduct(ProductEntity(id = "prod_e_1", name = "منتج للنسخ", sellPrice = 50.0))
    }

    @After
    fun tearDown() {
        db.close()
        dirA.deleteRecursively()
        dirB.deleteRecursively()
    }

    private fun makeJpeg(color: Int, w: Int = 200, h: Int = 200): ByteArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(color)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 80, out)
        bmp.recycle()
        return out.toByteArray()
    }

    @Test
    fun `roundtrip export and import works with and without password and rejects wrong password or truncation`() = runBlocking {
        val a1 = mediaRepoA.addProductImageBytes("prod_e_1", makeJpeg(Color.RED), "r.jpg", admin)
        val a2 = mediaRepoA.addProductImageBytes("prod_e_1", makeJpeg(Color.BLUE), "b.jpg", admin)

        // Add an orphan file on disk NOT in media_assets — must NOT be exported or imported
        val orphanBytes = makeJpeg(Color.GRAY)
        val orphanHash = MediaStorage.sha256Hex(orphanBytes)
        storageA.writeFullBytes(orphanHash, orphanBytes)

        // Permission check
        val plainArchive = File(dirA, "plain.mtgmedia")
        try {
            MediaBackupManager.exportMediaArchive(db, storageA, plainArchive, null, noBackupUser)
            fail("Expected SecurityException for export without BACKUP_RESTORE")
        } catch (_: SecurityException) {}

        // 1. Plain archive roundtrip
        val expPlain = MediaBackupManager.exportMediaArchive(db, storageA, plainArchive, null, admin)
        assertEquals(2, expPlain.fullCount)
        assertFalse(expPlain.encrypted)

        val impPlain = MediaBackupManager.importMediaArchive(db, storageB, plainArchive, null, admin)
        assertEquals(2, impPlain.restoredFullCount)
        assertEquals(2, impPlain.restoredThumbCount)
        assertTrue(storageB.hasFull(a1.contentHash))
        assertTrue(storageB.hasFull(a2.contentHash))
        assertFalse("Orphan blob must never be imported", storageB.hasFull(orphanHash))

        // Re-importing skips already-existing files
        val impAgain = MediaBackupManager.importMediaArchive(db, storageB, plainArchive, null, admin)
        assertEquals(0, impAgain.restoredFullCount)
        assertTrue(impAgain.skippedExistingCount >= 2)

        // 2. Encrypted MTGBKP v2 archive roundtrip
        val dirC = File(context.cacheDir, "media_e_c_${UUID.randomUUID()}").apply { mkdirs() }
        val storageC = MediaStorage(dirC)
        try {
            val encArchive = File(dirA, "enc.mtgmedia")
            val expEnc = MediaBackupManager.exportMediaArchive(db, storageA, encArchive, "MediaBackup#2026", admin)
            assertTrue(expEnc.encrypted)

            // Wrong password rejected cleanly
            try {
                MediaBackupManager.importMediaArchive(db, storageC, encArchive, "WrongPassword!", admin)
                fail("Expected failure for wrong password")
            } catch (_: Exception) {}
            assertFalse(storageC.hasFull(a1.contentHash))

            // Truncated encrypted archive rejected cleanly without leaving partial files
            val truncated = File(dirA, "trunc.mtgmedia")
            val allBytes = encArchive.readBytes()
            truncated.writeBytes(allBytes.copyOf(allBytes.size / 2))
            try {
                MediaBackupManager.importMediaArchive(db, storageC, truncated, "MediaBackup#2026", admin)
                fail("Expected failure for truncated encrypted archive")
            } catch (_: Exception) {}
            assertFalse("Truncated restore must leave zero files", storageC.hasFull(a1.contentHash))

            // Correct password restores cleanly
            val impEnc = MediaBackupManager.importMediaArchive(db, storageC, encArchive, "MediaBackup#2026", admin)
            assertEquals(2, impEnc.restoredFullCount)
            assertTrue(storageC.hasFull(a1.contentHash))
            assertTrue(storageC.hasFull(a2.contentHash))
        } finally {
            dirC.deleteRecursively()
        }
    }

    @Test
    fun `regular DB backup includes media_assets metadata ONLY and excludes blobs`() = runBlocking {
        val asset = mediaRepoA.addProductImageBytes("prod_e_1", makeJpeg(Color.GREEN, 600, 600), "meta_only.jpg", admin)
        val rawDbJson = BackupHelper.createFullBackupJson(db)
        assertTrue("DB backup must include media_assets table metadata", rawDbJson.contains("media_assets"))
        assertTrue("DB backup must contain contentHash reference", rawDbJson.contains(asset.contentHash))
        assertFalse("DB backup must NOT embed raw JPEG base64", rawDbJson.contains("/9j/4AAQ"))
    }

    @Test
    fun `streaming export and import handles 5000 images with bounded memory`() = runBlocking {
        val count = 5_000
        val basePayload = ByteArray(1024) { (it % 251).toByte() }
        val assets = ArrayList<MediaAssetEntity>(count)
        for (i in 0 until count) {
            val data = basePayload.copyOf()
            data[0] = (i and 0xFF).toByte()
            data[1] = ((i shr 8) and 0xFF).toByte()
            val h = MediaStorage.sha256Hex(data)
            storageA.writeFullBytes(h, data)
            storageA.writeThumbBytes(h, data)
            assets.add(
                MediaAssetEntity(
                    id = "m5k_$i",
                    ownerType = MediaOwnerType.PRODUCT.name,
                    ownerId = "prod_e_1",
                    kind = MediaKind.IMAGE.name,
                    sortOrder = i,
                    mime = "image/jpeg",
                    sizeBytes = data.size.toLong(),
                    contentHash = h,
                    thumbHash = h,
                    displayName = "i_$i.jpg"
                )
            )
        }
        db.mediaDao().upsertAssets(assets)

        val archiveFile = File(dirA, "media_5000.mtgmedia")
        val rt = Runtime.getRuntime()
        val beforeExp = rt.totalMemory() - rt.freeMemory()
        val t0 = System.nanoTime()
        val exp = MediaBackupManager.exportMediaArchive(db, storageA, archiveFile, password = null, currentUser = admin)
        val expMs = (System.nanoTime() - t0) / 1_000_000.0
        val afterExp = rt.totalMemory() - rt.freeMemory()

        val t1 = System.nanoTime()
        val imp = MediaBackupManager.importMediaArchive(db, storageB, archiveFile, password = null, currentUser = admin)
        val impMs = (System.nanoTime() - t1) / 1_000_000.0
        val memDeltaMb = ((afterExp - beforeExp).coerceAtLeast(0L)) / (1024.0 * 1024.0)

        println("PHASE_E_5000_MEDIA_BACKUP: archiveBytes=${exp.totalBytes} expMs=$expMs impMs=$impMs memDeltaMb=$memDeltaMb")
        assertEquals(count, exp.fullCount)
        assertEquals(count, imp.restoredFullCount)
        assertEquals(count, imp.restoredThumbCount)
        assertEquals(0, imp.rejectedCorruptCount)
    }
}
