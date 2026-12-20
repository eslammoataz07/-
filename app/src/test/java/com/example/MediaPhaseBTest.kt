package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.*
import com.example.data.local.AppDatabase
import com.example.data.model.MediaAssetEntity
import com.example.data.model.MediaKind
import com.example.data.model.MediaOwnerType
import com.example.data.model.Permissions
import com.example.data.model.ProductEntity
import com.example.data.model.StoreSettingsEntity
import com.example.data.model.SyncConflictEntity
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.util.media.MediaPrefs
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
import java.io.IOException
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MediaPhaseBTest {

    private lateinit var context: Context
    private lateinit var dbA: AppDatabase
    private lateinit var dbB: AppDatabase
    private lateinit var dirA: File
    private lateinit var dirB: File
    private lateinit var storageA: MediaStorage
    private lateinit var storageB: MediaStorage
    private lateinit var prefsA: MediaPrefs
    private lateinit var prefsB: MediaPrefs
    private lateinit var ksA: SyncKeyStore
    private lateinit var ksB: SyncKeyStore
    private lateinit var transport: InMemoryDriveSyncTransport
    private lateinit var engineA: SyncEngine
    private lateinit var engineB: SyncEngine
    private lateinit var repoA: MediaRepository
    private lateinit var adminA: UserEntity

    private val token = "fake_media_b_token"
    private val password = "MediaSyncPassword#2026"

    @Before
    fun setUp(): Unit = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        dirA = File(context.cacheDir, "media_b_a_${UUID.randomUUID()}").apply { mkdirs() }
        dirB = File(context.cacheDir, "media_b_b_${UUID.randomUUID()}").apply { mkdirs() }
        storageA = MediaStorage(dirA)
        storageB = MediaStorage(dirB)
        prefsA = MediaPrefs(context, "media_prefs_b_a_${UUID.randomUUID()}")
        prefsB = MediaPrefs(context, "media_prefs_b_b_${UUID.randomUUID()}")
        ksA = SyncKeyStore(context, "ks_media_b_a_${UUID.randomUUID()}")
        ksB = SyncKeyStore(context, "ks_media_b_b_${UUID.randomUUID()}")
        transport = InMemoryDriveSyncTransport()

        dbA = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        dbB = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()

        engineA = SyncEngine(dbA, transport, ksA, deviceIdProvider = { "dev_A" }, deviceNameProvider = { "جهاز A" })
        engineB = SyncEngine(dbB, transport, ksB, deviceIdProvider = { "dev_B" }, deviceNameProvider = { "جهاز B" })
        repoA = MediaRepository(dbA, storageA, prefsA, deviceIdProvider = { "dev_A" })

        adminA = UserEntity(
            id = "u_admin_b",
            username = "admin_b",
            fullName = "مدير B",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            isActive = true
        )
        dbA.userDao().insertUser(adminA)
        dbA.storeSettingsDao().upsertSettings(StoreSettingsEntity(id = 1, storeName = "متجر الوسائط", mediaEnabled = true))
        dbA.productDao().insertProduct(ProductEntity(id = "prod_b_1", name = "صنف متزامن", sellPrice = 100.0))

        engineA.createNewStore(token, "st_media_b", "متجر الوسائط", password, adminA).getOrThrow()
        engineB.connectToExistingStore(token, password).getOrThrow()
    }

    @After
    fun tearDown() {
        dbA.close()
        dbB.close()
        dirA.deleteRecursively()
        dirB.deleteRecursively()
    }

    private fun makeJpeg(color: Int, w: Int = 320, h: Int = 240): ByteArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(color)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
        bmp.recycle()
        return out.toByteArray()
    }

    @Test
    fun `chunked AEAD encrypts media hides plaintext and rejects tampering truncation and wrong key`() {
        val key = ByteArray(32) { (it + 1).toByte() }
        val wrongKey = ByteArray(32) { (it + 2).toByte() }
        // Multi-chunk payload > 256 KiB
        val plain = ByteArray(MediaBlobCrypto.CHUNK_SIZE * 2 + 1234) { (it % 251).toByte() }
        plain[0] = 0xFF.toByte(); plain[1] = 0xD8.toByte(); plain[2] = 0xFF.toByte()
        val hash = MediaStorage.sha256Hex(plain)

        val enc = MediaBlobCrypto.encryptBlob(key, keyVersion = 1, kind = MediaBlobCrypto.KIND_FULL, contentHash = hash, plaintext = plain)
        assertFalse("Ciphertext must start with MMED magic, not JPEG FF D8", enc[0] == 0xFF.toByte() && enc[1] == 0xD8.toByte())

        val dec = MediaBlobCrypto.decryptBlob(key, enc, expectedKeyVersion = 1, expectedHash = hash)
        assertArrayEquals(plain, dec.bytes)
        assertEquals(hash, dec.contentHash)

        // Wrong key rejected
        try {
            MediaBlobCrypto.decryptBlob(wrongKey, enc)
            fail("Expected DecryptionFailedException for wrong key")
        } catch (_: DecryptionFailedException) {}

        // Bit-flip tampering rejected
        val tampered = enc.copyOf()
        tampered[tampered.size - 10] = (tampered[tampered.size - 10].toInt() xor 0x55).toByte()
        try {
            MediaBlobCrypto.decryptBlob(key, tampered)
            fail("Expected DecryptionFailedException for tampered blob")
        } catch (_: DecryptionFailedException) {}

        // Truncated blob rejected
        val truncated = enc.copyOf(enc.size - 100)
        try {
            MediaBlobCrypto.decryptBlob(key, truncated)
            fail("Expected CorruptEnvelopeException for truncated blob")
        } catch (_: CorruptEnvelopeException) {}

        // Wrong keyVersion rejected
        try {
            MediaBlobCrypto.decryptBlob(key, enc, expectedKeyVersion = 2)
            fail("Expected WrongKeyVersionException")
        } catch (_: WrongKeyVersionException) {}
    }

    @Test
    fun `syncs 3 product images A to B encrypted deduplicated and verified with SHA256`() = runBlocking {
        // Add 3 images (first two identical bytes to verify dedupe!)
        val redJpeg = makeJpeg(Color.RED)
        val blueJpeg = makeJpeg(Color.BLUE)
        val a1 = repoA.addProductImageBytes("prod_b_1", redJpeg, "1.jpg", adminA)
        val a2 = repoA.addProductImageBytes("prod_b_1", redJpeg, "2_dup.jpg", adminA)
        val a3 = repoA.addProductImageBytes("prod_b_1", blueJpeg, "3.jpg", adminA)
        assertEquals("Duplicate image content must share contentHash", a1.contentHash, a2.contentHash)

        // Sync metadata A -> B
        assertTrue(engineA.syncNow(token).isSuccess)
        assertTrue(engineB.syncNow(token).isSuccess)
        assertEquals(3, dbB.mediaDao().getAssetsForOwner(MediaOwnerType.PRODUCT.name, "prod_b_1").size)

        // Upload encrypted blobs from A
        val mediaSyncA = MediaSyncCoordinator(dbA, storageA, prefsA, transport, ksA)
        val resA = mediaSyncA.syncMedia(token).getOrThrow()
        assertEquals(2, resA.uploadedThumbs) // deduped! Only 2 unique hashes instead of 3
        assertEquals(2, resA.uploadedFulls)

        // Verify Drive holds ONLY encrypted ciphertext blobs
        val mediaFiles = transport.listFiles(token, DriveProtocolCodec.MEDIA_FILE_PREFIX, null).files
        assertEquals(2, mediaFiles.size)
        mediaFiles.forEach { f ->
            val rawRemote = transport.downloadFile(token, f.id)
            assertEquals('M'.code.toByte(), rawRemote[0])
            assertEquals('M'.code.toByte(), rawRemote[1])
            assertEquals('E'.code.toByte(), rawRemote[2])
            assertEquals('D'.code.toByte(), rawRemote[3])
        }

        // B syncs thumbs lazily first (autoDownloadFullImages = false by default)
        prefsB.autoDownloadFullImages = false
        val mediaSyncB = MediaSyncCoordinator(dbB, storageB, prefsB, transport, ksB)
        val resB1 = mediaSyncB.syncMedia(token).getOrThrow()
        assertEquals(2, resB1.downloadedThumbs)
        assertEquals(0, resB1.downloadedFulls)
        assertTrue(storageB.hasThumb(a1.thumbHash))
        assertFalse(storageB.hasFull(a1.contentHash))

        // On-demand download of full image verifies SHA-256
        val fullFile = mediaSyncB.downloadFullOnDemand(token, a3.contentHash).getOrThrow()
        assertTrue(fullFile.exists())
        assertEquals(a3.contentHash, MediaStorage.sha256Hex(fullFile.readBytes()))
    }

    @Test
    fun `rejects corrupt remote blob retries after transient failure and disables when mediaEnabled false`() = runBlocking {
        val asset = repoA.addProductImageBytes("prod_b_1", makeJpeg(Color.GREEN), "g.jpg", adminA)

        // Flaky transport fails first upload attempt
        var failUploads = true
        val flakyTransport = object : DriveSyncTransport by transport {
            override suspend fun uploadFile(
                accessToken: String,
                name: String,
                mimeType: String,
                bytes: ByteArray,
                existingFileId: String?,
                appProperties: Map<String, String>
            ): DriveSyncFile {
                if (failUploads && name.startsWith(DriveProtocolCodec.MEDIA_FILE_PREFIX)) {
                    throw IOException("Network dropped mid-upload")
                }
                return transport.uploadFile(accessToken, name, mimeType, bytes, existingFileId, appProperties)
            }
        }

        val syncA = MediaSyncCoordinator(dbA, storageA, prefsA, flakyTransport, ksA, maxRetryAttempts = 2, retryBaseDelayMs = 5L)
        val firstRun = syncA.syncMedia(token).getOrThrow()
        assertEquals(1, firstRun.failedCount)
        assertEquals(0, firstRun.uploadedFulls)

        // Resume succeeds when network returns
        failUploads = false
        val secondRun = syncA.syncMedia(token).getOrThrow()
        assertEquals(0, secondRun.failedCount)
        assertEquals(1, secondRun.uploadedFulls)

        // Sync metadata to B, then corrupt the remote media file
        assertTrue(engineA.syncNow(token).isSuccess)
        assertTrue(engineB.syncNow(token).isSuccess)
        val remoteMedia = transport.listFiles(token, DriveProtocolCodec.mediaFileName(asset.contentHash), null).files.first()
        transport.uploadFile(
            accessToken = token,
            name = remoteMedia.name,
            mimeType = DriveProtocolCodec.MIME_MSYNC,
            bytes = "CORRUPT_GARBAGE_BYTES".toByteArray(),
            existingFileId = remoteMedia.id
        )

        prefsB.autoDownloadFullImages = true
        val syncB = MediaSyncCoordinator(dbB, storageB, prefsB, transport, ksB, maxRetryAttempts = 1, retryBaseDelayMs = 5L)
        val badRes = syncB.syncMedia(token).getOrThrow()
        assertTrue(badRes.failedCount >= 1)
        assertFalse("Corrupt blob must NEVER be saved locally", storageB.hasFull(asset.contentHash))

        // mediaEnabled = false skips all transfers
        dbA.storeSettingsDao().upsertSettings(StoreSettingsEntity(id = 1, mediaEnabled = false))
        val skipped = syncA.syncMedia(token).getOrThrow()
        assertTrue(skipped.skippedDisabled)
    }

    @Test
    fun `reconcileProductMediaLimit keeps 3 oldest hides excess deterministically without deletion and logs conflict`() = runBlocking {
        // Simulate 4 active images synced simultaneously from two devices
        val baseTs = 10_000L
        for (i in 1..4) {
            dbA.mediaDao().upsertAsset(
                MediaAssetEntity(
                    id = "m_conflict_$i",
                    ownerType = MediaOwnerType.PRODUCT.name,
                    ownerId = "prod_b_1",
                    kind = MediaKind.IMAGE.name,
                    sortOrder = i - 1,
                    isPrimary = (i == 1 || i == 4),
                    mime = "image/jpeg",
                    sizeBytes = 1000L,
                    width = 100,
                    height = 100,
                    contentHash = i.toString().repeat(64),
                    thumbHash = i.toString().repeat(64),
                    displayName = "img_$i.jpg",
                    createdAt = baseTs + i * 100L,
                    updatedAt = baseTs + i * 100L,
                    deleted = false
                )
            )
        }

        val applier = SyncLocalApplier(dbA, { "dev_A" })
        applier.reconcileProductMediaLimit("prod_b_1")

        // All 4 rows preserved (no delete / no tombstone fighting LWW)
        val all = dbA.mediaDao().getAssetsForOwnerIncludingDeleted("prod_b_1".let { MediaOwnerType.PRODUCT.name }, "prod_b_1")
        assertEquals(4, all.size)
        assertTrue(all.none { it.deleted })

        val hidden = all.filter { it.sortOrder >= 100 }
        assertEquals(1, hidden.size)
        assertEquals("m_conflict_4", hidden.first().id)
        assertFalse(hidden.first().isPrimary)

        val conflicts = dbA.syncDao().observeUnresolvedConflicts().first()
        assertTrue(conflicts.any { it.type == SyncConflictEntity.TYPE_MEDIA_LIMIT_CONFLICT })
    }

    @Test
    fun `orphan cleanup deletes unreferenced tombstoned blobs only after 30 days`() = runBlocking {
        var fakeNow = System.currentTimeMillis()
        val oldAsset = repoA.addProductImageBytes("prod_b_1", makeJpeg(Color.MAGENTA), "old.jpg", adminA)
        val syncA = MediaSyncCoordinator(dbA, storageA, prefsA, transport, ksA, clock = { fakeNow })
        syncA.syncMedia(token).getOrThrow()

        // Soft-delete old asset at fakeNow
        dbA.mediaDao().softDeleteAsset(oldAsset.id, updatedAt = fakeNow, deviceId = "dev_A")

        // Advance 10 days -> must NOT be deleted yet
        fakeNow += 10L * 24L * 60L * 60L * 1000L
        val res10d = syncA.syncMedia(token).getOrThrow()
        assertEquals(0, res10d.deletedOrphans)
        assertTrue(storageA.hasFull(oldAsset.contentHash))

        // Advance past 30 days -> must be deleted from Drive AND local disk
        fakeNow += 25L * 24L * 60L * 60L * 1000L
        val res35d = syncA.syncMedia(token).getOrThrow()
        assertTrue("Expected at least 1 orphan hash cleaned (full + thumb)", res35d.deletedOrphans >= 1)
        assertFalse(storageA.hasFull(oldAsset.contentHash))
        assertFalse(storageA.hasThumb(oldAsset.thumbHash))
        val remoteLeft = transport.listFiles(token, DriveProtocolCodec.mediaFileName(oldAsset.contentHash), null).files
        assertTrue(remoteLeft.isEmpty())
    }
}
