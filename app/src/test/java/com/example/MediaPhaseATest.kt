package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.SyncTableRegistry
import com.example.data.local.AppDatabase
import com.example.data.local.SyncTriggers
import com.example.data.model.MediaOwnerType
import com.example.data.model.Permissions
import com.example.data.model.ProductEntity
import com.example.data.model.StoreSettingsEntity
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.data.repository.StoreRepository
import com.example.util.media.MediaPrefs
import com.example.util.media.MediaProcessor
import com.example.util.media.MediaRepository
import com.example.util.media.MediaStorage
import kotlinx.coroutines.flow.first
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
class MediaPhaseATest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var storeRepo: StoreRepository
    private lateinit var storage: MediaStorage
    private lateinit var prefs: MediaPrefs
    private lateinit var mediaRepo: MediaRepository
    private lateinit var tempDir: File

    private lateinit var admin: UserEntity
    private lateinit var viewerOnly: UserEntity
    private lateinit var noPermUser: UserEntity

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "media_a_${UUID.randomUUID()}").apply { mkdirs() }
        storage = MediaStorage(tempDir)
        prefs = MediaPrefs(context, "media_prefs_a_${UUID.randomUUID()}")
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        storeRepo = StoreRepository(db)
        mediaRepo = MediaRepository(db, storage, prefs, deviceIdProvider = { "dev_A" })

        admin = UserEntity(
            id = "u_admin_a",
            username = "admin_a",
            fullName = "مدير",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            isActive = true
        )
        viewerOnly = UserEntity(
            id = "u_view_a",
            username = "view_a",
            fullName = "مشاهد",
            role = UserRole.SALES.name,
            permissions = Permissions.PRODUCTS_VIEW,
            isActive = true
        )
        noPermUser = UserEntity(
            id = "u_none_a",
            username = "none_a",
            fullName = "بدون صلاحية",
            role = UserRole.CUSTOM.name,
            permissions = "",
            isActive = true
        )
        db.userDao().insertUser(admin)
        db.userDao().insertUser(viewerOnly)
        db.userDao().insertUser(noPermUser)
        db.storeSettingsDao().upsertSettings(StoreSettingsEntity(id = 1, mediaEnabled = true))
    }

    @After
    fun tearDown() {
        db.close()
        tempDir.deleteRecursively()
    }

    private fun makeJpeg(w: Int, h: Int, color: Int = Color.BLUE): ByteArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(color)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 90, out)
        bmp.recycle()
        return out.toByteArray()
    }

    /** Injects a minimal APP1 EXIF segment containing TIFF Orientation tag (0x0112). */
    private fun injectExifOrientation(jpeg: ByteArray, orientation: Int, littleEndian: Boolean): ByteArray {
        val tiff = ByteArray(26)
        if (littleEndian) {
            tiff[0] = 'I'.code.toByte(); tiff[1] = 'I'.code.toByte()
            tiff[2] = 0x2A; tiff[3] = 0x00
            tiff[4] = 8; tiff[5] = 0; tiff[6] = 0; tiff[7] = 0
            tiff[8] = 1; tiff[9] = 0 // 1 entry
            tiff[10] = 0x12; tiff[11] = 0x01 // tag 0x0112 Orientation
            tiff[12] = 3; tiff[13] = 0 // type SHORT
            tiff[14] = 1; tiff[15] = 0; tiff[16] = 0; tiff[17] = 0 // count 1
            tiff[18] = orientation.toByte(); tiff[19] = 0
        } else {
            tiff[0] = 'M'.code.toByte(); tiff[1] = 'M'.code.toByte()
            tiff[2] = 0x00; tiff[3] = 0x2A
            tiff[4] = 0; tiff[5] = 0; tiff[6] = 0; tiff[7] = 8
            tiff[8] = 0; tiff[9] = 1 // 1 entry
            tiff[10] = 0x01; tiff[11] = 0x12 // tag 0x0112 Orientation
            tiff[12] = 0; tiff[13] = 3 // type SHORT
            tiff[14] = 0; tiff[15] = 0; tiff[16] = 0; tiff[17] = 1 // count 1
            tiff[18] = 0; tiff[19] = orientation.toByte()
        }
        val payload = "Exif\u0000\u0000".toByteArray(Charsets.US_ASCII) + tiff
        val segLen = payload.size + 2
        val app1 = byteArrayOf(
            0xFF.toByte(), 0xE1.toByte(),
            ((segLen shr 8) and 0xFF).toByte(),
            (segLen and 0xFF).toByte()
        ) + payload
        return jpeg.copyOfRange(0, 2) + app1 + jpeg.copyOfRange(2, jpeg.size)
    }

    @Test
    fun `exif orientation parser handles LE BE and strips EXIF on re-encode`() {
        val raw = makeJpeg(1600, 900, Color.RED)
        val exif90LE = injectExifOrientation(raw, MediaProcessor.ORIENTATION_ROTATE_90, littleEndian = true)
        val exif270BE = injectExifOrientation(raw, MediaProcessor.ORIENTATION_ROTATE_270, littleEndian = false)
        val exif180LE = injectExifOrientation(raw, MediaProcessor.ORIENTATION_ROTATE_180, littleEndian = true)

        assertTrue(MediaProcessor.containsExifSegment(exif90LE))
        assertEquals(MediaProcessor.ORIENTATION_ROTATE_90, MediaProcessor.parseExifOrientation(exif90LE))
        assertEquals(MediaProcessor.ORIENTATION_ROTATE_270, MediaProcessor.parseExifOrientation(exif270BE))
        assertEquals(MediaProcessor.ORIENTATION_ROTATE_180, MediaProcessor.parseExifOrientation(exif180LE))
        assertEquals(MediaProcessor.ORIENTATION_NORMAL, MediaProcessor.parseExifOrientation(byteArrayOf(1, 2, 3)))

        val processed1 = MediaProcessor.processImageBytes(exif90LE, MediaProcessor.PRODUCT_MAX_DIMENSION_PX)
        val processed2 = MediaProcessor.processImageBytes(exif90LE, MediaProcessor.PRODUCT_MAX_DIMENSION_PX)
        // EXIF stripped completely
        assertFalse("Processed image must NOT contain EXIF segment", MediaProcessor.containsExifSegment(processed1.fullBytes))
        assertFalse("Processed thumb must NOT contain EXIF segment", MediaProcessor.containsExifSegment(processed1.thumbBytes))
        // Downscaled longest edge <= 1024px (and rotated if supported by renderer)
        assertTrue(maxOf(processed1.width, processed1.height) <= 1024)
        // Deterministic SHA-256 hash
        assertEquals(processed1.fullHash, processed2.fullHash)
        assertEquals(processed1.thumbHash, processed2.thumbHash)
        assertTrue(MediaStorage.isValidHash(processed1.fullHash))
        println("PHASE_A_METRICS: raw=${raw.size}B processedFull=${processed1.sizeBytes}B thumb=${processed1.thumbBytes.size}B")
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun `all 8 JPEG EXIF orientations apply exact transform and strip EXIF`() {
        // Asymmetric 60x40 image so rotation/flip changes are unambiguous:
        // Top-Left = RED, Top-Right = GREEN, Bottom-Left = BLUE, Bottom-Right = YELLOW
        val w = 60
        val h = 40
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val c = when {
                    y < h / 2 && x < w / 2 -> Color.RED
                    y < h / 2 && x >= w / 2 -> Color.GREEN
                    y >= h / 2 && x < w / 2 -> Color.BLUE
                    else -> Color.YELLOW
                }
                bmp.setPixel(x, y, c)
            }
        }
        val baseOut = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 95, baseOut)
        bmp.recycle()
        val baseJpeg = baseOut.toByteArray()

        // Expected dimensions for each EXIF orientation 1..8
        val expectedDims = mapOf(
            MediaProcessor.ORIENTATION_NORMAL to (w to h),
            MediaProcessor.ORIENTATION_FLIP_HORIZONTAL to (w to h),
            MediaProcessor.ORIENTATION_ROTATE_180 to (w to h),
            MediaProcessor.ORIENTATION_FLIP_VERTICAL to (w to h),
            MediaProcessor.ORIENTATION_TRANSPOSE to (h to w),
            MediaProcessor.ORIENTATION_ROTATE_90 to (h to w),
            MediaProcessor.ORIENTATION_TRANSVERSE to (h to w),
            MediaProcessor.ORIENTATION_ROTATE_270 to (h to w)
        )
        // Expected Top-Left corner color name after applying orientation
        val expectedTopLeft = mapOf(
            MediaProcessor.ORIENTATION_NORMAL to "RED",
            MediaProcessor.ORIENTATION_FLIP_HORIZONTAL to "GREEN",
            MediaProcessor.ORIENTATION_ROTATE_180 to "YELLOW",
            MediaProcessor.ORIENTATION_FLIP_VERTICAL to "BLUE",
            MediaProcessor.ORIENTATION_TRANSPOSE to "RED",
            MediaProcessor.ORIENTATION_ROTATE_90 to "BLUE",
            MediaProcessor.ORIENTATION_TRANSVERSE to "YELLOW",
            MediaProcessor.ORIENTATION_ROTATE_270 to "GREEN"
        )

        fun classifyColor(pixel: Int): String {
            val r = Color.red(pixel)
            val g = Color.green(pixel)
            val b = Color.blue(pixel)
            return when {
                r > 150 && g < 100 && b < 100 -> "RED"
                g > 150 && r < 100 && b < 100 -> "GREEN"
                b > 150 && r < 100 && g < 100 -> "BLUE"
                r > 150 && g > 150 && b < 100 -> "YELLOW"
                else -> "OTHER($r,$g,$b)"
            }
        }

        for (orientation in 1..8) {
            val jpegLE = injectExifOrientation(baseJpeg, orientation, littleEndian = true)
            val jpegBE = injectExifOrientation(baseJpeg, orientation, littleEndian = false)
            assertEquals("LE parse mismatch for $orientation", orientation, MediaProcessor.parseExifOrientation(jpegLE))
            assertEquals("BE parse mismatch for $orientation", orientation, MediaProcessor.parseExifOrientation(jpegBE))

            val processed = MediaProcessor.processImageBytes(jpegLE, MediaProcessor.PRODUCT_MAX_DIMENSION_PX)
            assertFalse("EXIF must be stripped for orientation=$orientation", MediaProcessor.containsExifSegment(processed.fullBytes))
            assertFalse("Thumb EXIF must be stripped for orientation=$orientation", MediaProcessor.containsExifSegment(processed.thumbBytes))
            assertEquals("image/jpeg", processed.mime)

            val (expW, expH) = expectedDims.getValue(orientation)
            assertEquals("Width mismatch for orientation=$orientation", expW, processed.width)
            assertEquals("Height mismatch for orientation=$orientation", expH, processed.height)

            val decoded = android.graphics.BitmapFactory.decodeByteArray(processed.fullBytes, 0, processed.fullBytes.size)
            assertNotNull(decoded)
            // Sample well inside the top-left quadrant away from JPEG block edges
            val tlColor = classifyColor(decoded!!.getPixel(4, 4))
            decoded.recycle()
            assertEquals("Top-left color mismatch for orientation=$orientation", expectedTopLeft.getValue(orientation), tlColor)
        }
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun `supports PNG WebP and detects HEIF brands while stripping metadata and rejecting MP4`() {
        // Synthetic PNG with transparent top-left quadrant & blue bottom-right
        val pngBmp = Bitmap.createBitmap(80, 60, Bitmap.Config.ARGB_8888)
        pngBmp.eraseColor(Color.TRANSPARENT)
        for (y in 30 until 60) {
            for (x in 40 until 80) {
                pngBmp.setPixel(x, y, Color.BLUE)
            }
        }
        val pngOut = ByteArrayOutputStream()
        pngBmp.compress(Bitmap.CompressFormat.PNG, 100, pngOut)
        val pngBytes = pngOut.toByteArray()
        assertEquals(MediaProcessor.ImageFormat.PNG, MediaProcessor.detectImageFormat(pngBytes))
        val pngProcessed = MediaProcessor.processImageBytes(pngBytes, MediaProcessor.PRODUCT_MAX_DIMENSION_PX)
        assertEquals("image/jpeg", pngProcessed.mime)
        assertEquals(80, pngProcessed.width)
        assertEquals(60, pngProcessed.height)
        assertFalse(MediaProcessor.containsExifSegment(pngProcessed.fullBytes))
        // Transparent top-left should be flattened onto white (not black)
        val pngDecoded = android.graphics.BitmapFactory.decodeByteArray(pngProcessed.fullBytes, 0, pngProcessed.fullBytes.size)
        val tl = pngDecoded.getPixel(5, 5)
        pngDecoded.recycle()
        assertTrue("Expected flattened white background, got r=${Color.red(tl)} g=${Color.green(tl)} b=${Color.blue(tl)}", Color.red(tl) > 220 && Color.green(tl) > 220 && Color.blue(tl) > 220)

        // Synthetic WebP (WEBP_LOSSY on API 30+, fallback WEBP)
        val webpOut = ByteArrayOutputStream()
        val webpFormat = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            @Suppress("DEPRECATION")
            Bitmap.CompressFormat.WEBP
        }
        pngBmp.eraseColor(Color.GREEN)
        pngBmp.compress(webpFormat, 85, webpOut)
        pngBmp.recycle()
        val webpBytes = webpOut.toByteArray()
        assertEquals(MediaProcessor.ImageFormat.WEBP, MediaProcessor.detectImageFormat(webpBytes))
        val webpProcessed = MediaProcessor.processImageBytes(webpBytes, MediaProcessor.PRODUCT_MAX_DIMENSION_PX)
        assertEquals("image/jpeg", webpProcessed.mime)
        assertEquals(80, webpProcessed.width)
        assertEquals(60, webpProcessed.height)
        assertFalse(MediaProcessor.containsExifSegment(webpProcessed.fullBytes))
        assertTrue(MediaStorage.isValidHash(webpProcessed.fullHash))

        // Header checks: HEIF/HEIC/AVIF accepted; MP4 video rejected
        val heicHeader = byteArrayOf(0, 0, 0, 24, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(), 'h'.code.toByte(), 'e'.code.toByte(), 'i'.code.toByte(), 'c'.code.toByte())
        val mif1Header = byteArrayOf(0, 0, 0, 24, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(), 'm'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), '1'.code.toByte())
        val avifHeader = byteArrayOf(0, 0, 0, 24, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(), 'a'.code.toByte(), 'v'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte())
        val mp4Header = byteArrayOf(0, 0, 0, 24, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(), 'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte())
        assertEquals(MediaProcessor.ImageFormat.HEIF, MediaProcessor.detectImageFormat(heicHeader))
        assertEquals(MediaProcessor.ImageFormat.HEIF, MediaProcessor.detectImageFormat(mif1Header))
        assertEquals(MediaProcessor.ImageFormat.HEIF, MediaProcessor.detectImageFormat(avifHeader))
        assertEquals(MediaProcessor.ImageFormat.UNKNOWN, MediaProcessor.detectImageFormat(mp4Header))
        assertFalse(MediaProcessor.hasSupportedImageHeader(mp4Header))
    }

    @Test
    fun `rejects empty corrupt and oversized images safely without OOM`() {
        try {
            MediaProcessor.processImageBytes(ByteArray(0))
            fail("Expected rejection for empty image")
        } catch (_: IllegalArgumentException) {}

        try {
            MediaProcessor.processImageBytes("not-an-image".toByteArray())
            fail("Expected rejection for corrupt image")
        } catch (_: IllegalArgumentException) {}

        val tooBig = ByteArray((MediaProcessor.MAX_SOURCE_IMAGE_BYTES + 1).toInt())
        try {
            MediaProcessor.processImageBytes(tooBig)
            fail("Expected rejection for oversized image")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("الحد الأقصى"))
        }
    }

    @Test
    fun `enforces max 3 product images permissions mediaEnabled gate primary promotion and audit logs`() = runBlocking {
        val prod = ProductEntity(id = "prod_media_1", name = "منتج بالصور", sellPrice = 50.0)
        db.productDao().insertProduct(prod)

        // Viewer without PRODUCTS_EDIT cannot add
        try {
            mediaRepo.addProductImageBytes(prod.id, makeJpeg(200, 200, Color.RED), "a.jpg", viewerOnly)
            fail("Expected SecurityException for viewer adding image")
        } catch (_: SecurityException) {}

        // No permission cannot view
        try {
            mediaRepo.getProductImages(prod.id, noPermUser)
            fail("Expected SecurityException for user without PRODUCTS_VIEW")
        } catch (_: SecurityException) {}

        val a1 = mediaRepo.addProductImageBytes(prod.id, makeJpeg(400, 300, Color.RED), "1.jpg", admin)
        val a2 = mediaRepo.addProductImageBytes(prod.id, makeJpeg(400, 300, Color.GREEN), "2.jpg", admin)
        val a3 = mediaRepo.addProductImageBytes(prod.id, makeJpeg(400, 300, Color.BLUE), "3.jpg", admin)
        assertTrue(a1.isPrimary)
        assertFalse(a2.isPrimary)

        // 4th image rejected inside repository
        try {
            mediaRepo.addProductImageBytes(prod.id, makeJpeg(400, 300, Color.YELLOW), "4.jpg", admin)
            fail("Expected IllegalStateException for 4th product image")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("3"))
        }

        // Viewer CAN view
        val viewed = mediaRepo.getProductImages(prod.id, viewerOnly)
        assertEquals(3, viewed.size)

        // Reorder & primary promotion on delete
        mediaRepo.reorderOwnerAssets(MediaOwnerType.PRODUCT.name, prod.id, listOf(a3.id, a2.id, a1.id), admin)
        mediaRepo.deleteProductImage(a1.id, admin)
        val afterDel = mediaRepo.getProductImages(prod.id, admin)
        assertEquals(2, afterDel.size)
        assertTrue("Next image must be promoted to primary", afterDel.any { it.isPrimary })

        // Verify audit logs contain NO raw image bytes/base64
        val logs = db.auditLogDao().getAllLogs().first()
        assertTrue(logs.any { it.action.contains("إضافة صورة") })
        assertTrue(logs.any { it.action.contains("حذف صورة") })
        logs.forEach { assertTrue(it.details.length < 250) }

        // mediaEnabled = false blocks new uploads without deleting existing rows
        db.storeSettingsDao().upsertSettings(StoreSettingsEntity(id = 1, mediaEnabled = false))
        try {
            mediaRepo.addProductImageBytes(prod.id, makeJpeg(200, 200, Color.CYAN), "5.jpg", admin)
            fail("Expected rejection when mediaEnabled is false")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("غير مفعّلة"))
        }
        assertEquals(2, mediaRepo.getProductImages(prod.id, admin).size)
    }

    @Test
    fun `deleting or deactivating product cascades media soft delete tombstones`() = runBlocking {
        val prod = ProductEntity(id = "prod_cascade", name = "منتج سيتم تعطيله", sellPrice = 25.0, isActive = true)
        db.productDao().insertProduct(prod)
        val img = mediaRepo.addProductImageBytes(prod.id, makeJpeg(200, 200), "c.jpg", admin)

        // Deactivate product -> soft deletes its media
        storeRepo.updateProduct(prod.copy(isActive = false), admin)
        val rowAfter = db.mediaDao().getAssetById(img.id)
        assertNotNull(rowAfter)
        assertTrue(rowAfter!!.deleted)
        assertTrue(db.mediaDao().getAssetsForOwner(MediaOwnerType.PRODUCT.name, prod.id).isEmpty())
    }

    @Test
    fun `single query product thumb map handles 10000 products quickly`() = runBlocking {
        val sdb = db.openHelper.writableDatabase
        sdb.beginTransaction()
        try {
            val insProd = sdb.compileStatement(
                "INSERT INTO products (id, name, sku, barcode, description, brand, buyPrice, sellPrice, wholesalePrice, specialPrice, minAllowedPrice, minStock, maxStock, currentStock, unit, allowDecimalQty, isActive, hasExpiry, batchNumber, itemType, recipeNotes, createdAt, updatedAt) VALUES (?, ?, '', '', '', '', 10, 20, 0, 0, 0, 5, 1000, 10, 'قطعة', 0, 1, 0, '', 'PRODUCT', '', 1000, 1000)"
            )
            val insMedia = sdb.compileStatement(
                "INSERT INTO media_assets (id, ownerType, ownerId, kind, sortOrder, isPrimary, mime, sizeBytes, width, height, pageCount, contentHash, thumbHash, displayName, createdAt, createdBy, updatedAt, deleted) VALUES (?, 'PRODUCT', ?, 'IMAGE', 0, 1, 'image/jpeg', 12345, 512, 512, 1, ?, ?, 'img.jpg', 1000, 'u', 1000, 0)"
            )
            val fakeHash = "a".repeat(64)
            for (i in 0 until 10_000) {
                val pid = "p_$i"
                insProd.clearBindings()
                insProd.bindString(1, pid)
                insProd.bindString(2, "صنف $i")
                insProd.executeInsert()

                if (i % 2 == 0) { // 5,000 products with photos
                    insMedia.clearBindings()
                    insMedia.bindString(1, "m_$i")
                    insMedia.bindString(2, pid)
                    insMedia.bindString(3, fakeHash)
                    insMedia.bindString(4, fakeHash)
                    insMedia.executeInsert()
                }
            }
            sdb.setTransactionSuccessful()
        } finally {
            sdb.endTransaction()
        }

        val startNs = System.nanoTime()
        val thumbMap = mediaRepo.getProductPrimaryThumbMap()
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
        println("PHASE_A_10K_THUMB_MAP_MS=$elapsedMs entries=${thumbMap.size}")
        assertEquals(5_000, thumbMap.size)
        assertTrue("10k thumb map query took too long: ${elapsedMs}ms", elapsedMs < 1_000.0)
    }

    @Test
    fun `migration 24 to 25 adds mediaEnabled media_assets media_local_state and triggers v8 cleanly`() {
        val dbName = "mig_24_25_${UUID.randomUUID()}.db"
        val factory = FrameworkSQLiteOpenHelperFactory()
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(object : SupportSQLiteOpenHelper.Callback(24) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE IF NOT EXISTS `store_settings` (`id` INTEGER NOT NULL PRIMARY KEY, `storeName` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, `deviceId` TEXT)")
                    db.execSQL("INSERT INTO `store_settings` (`id`, `storeName`, `updatedAt`) VALUES (1, 'متجر قديم', 1000)")
                    db.execSQL("CREATE TABLE IF NOT EXISTS `sync_state` (`key` TEXT NOT NULL PRIMARY KEY, `value` TEXT NOT NULL)")
                    db.execSQL("CREATE TABLE IF NOT EXISTS `sync_tombstones` (`entityType` TEXT NOT NULL, `entityId` TEXT NOT NULL, `deletedAt` INTEGER NOT NULL, `deviceId` TEXT, PRIMARY KEY(`entityType`, `entityId`))")
                    db.execSQL("CREATE TABLE IF NOT EXISTS `sync_outbox` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `tableName` TEXT NOT NULL, `entityId` TEXT NOT NULL, `opType` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `uploaded` INTEGER NOT NULL)")
                    db.execSQL("CREATE TABLE IF NOT EXISTS `sync_events` (`id` TEXT NOT NULL PRIMARY KEY, `eventType` TEXT NOT NULL, `targetId` TEXT NOT NULL, `payloadJson` TEXT NOT NULL, `hlc` TEXT NOT NULL, `deviceId` TEXT, `createdAt` INTEGER NOT NULL)")
                }
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
            })
            .build()
        val helper = factory.create(config)
        val rawDb = helper.writableDatabase
        AppDatabase.MIGRATION_24_25.migrate(rawDb)

        rawDb.query("SELECT `mediaEnabled` FROM `store_settings` WHERE `id` = 1").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(0, c.getInt(0))
        }
        rawDb.query("SELECT name FROM sqlite_master WHERE type='table' AND name IN ('media_assets', 'media_local_state')").use { c ->
            val tables = mutableSetOf<String>()
            while (c.moveToNext()) tables.add(c.getString(0))
            assertEquals(setOf("media_assets", "media_local_state"), tables)
        }
        // Triggers write sync_outbox.actorUserId (added in MIGRATION_29_30), so MIGRATION_24_25 must defer installation
        rawDb.query("SELECT value FROM `sync_state` WHERE `key` = 'sync_triggers_version'").use { c ->
            assertFalse("Triggers must not be installed before sync_outbox.actorUserId exists", c.moveToFirst())
        }
        // Once MIGRATION_29_30 adds actorUserId, installing triggers succeeds and records TRIGGERS_VERSION
        rawDb.execSQL("ALTER TABLE `sync_outbox` ADD COLUMN `actorUserId` TEXT")
        SyncTriggers.installAll(rawDb, forceReinstall = true)
        rawDb.query("SELECT value FROM `sync_state` WHERE `key` = 'sync_triggers_version'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(SyncTriggers.TRIGGERS_VERSION, c.getString(0))
        }
        assertTrue(SyncTableRegistry.TABLE_MEDIA_ASSETS in SyncTableRegistry.ALL_TABLE_NAMES)
        assertTrue("media_local_state" in SyncTableRegistry.DOCUMENTED_LOCAL_ONLY_TABLES)

        rawDb.close()
        helper.close()
        context.deleteDatabase(dbName)
    }
}
