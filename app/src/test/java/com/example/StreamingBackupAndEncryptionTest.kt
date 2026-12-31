package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import com.example.data.local.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.CategoryEntity
import com.example.data.model.CustomerEntity
import com.example.data.model.Permissions
import com.example.data.model.ProductEntity
import com.example.data.model.SaleEntity
import com.example.data.model.SaleItemEntity
import com.example.data.model.StoreSettingsEntity
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.data.repository.StoreRepository
import com.example.util.AutoBackupManager
import com.example.util.BackupHelper
import com.example.util.BackupKeyWrapper
import com.example.util.BackupStreamingCodec
import com.example.util.DriveUploadWorker
import com.example.util.FakeDriveTransport
import com.example.util.GoogleDriveManager
import com.example.util.LocalDirDestination
import com.example.util.SecurityUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.Random
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * اختبارات شاملة للنسخ الاحتياطي والاستعادة بالبث وتشفير Chunked AEAD v2:
 * - تشفير وفك تشفير مقطعي AEAD v2 (MTGBKP v2) مع مصفوفة التلاعب الكاملة
 * - التوافق العكسي مع جميع الصيغ القديمة (JSON v1/v2، GZIP، MTGBKP v1، MTGBKP_ENC_V1:)
 * - التحقق بعد الكتابة بالبث وسلامة الإلغاء (حذف .tmp والحفاظ على النسخة السابقة)
 * - رفض الملفات المقطوعة والتالفة دون المساس بقاعدة البيانات
 * - حارس المخطط (24.json) مقابل BackupStreamingCodec
 * - تكامل المستهلكين (AutoBackupManager، GoogleDriveManager، DriveUploadWorker، StoreRepository)
 * - اختبار الضغط وقياس الذاكرة على قاعدة كبيرة (200 ألف منتج، 300 ألف فاتورة، مليون بند)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class StreamingBackupAndEncryptionTest {

    private lateinit var app: MatgariApp
    private lateinit var tempDir: File
    private val openDbs = mutableListOf<AppDatabase>()

    private val testPassword = "StrongBackupPass#2026"
    private val wrongPassword = "WrongBackupPass#9999"
    private val fastTestIterations = 10_000

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        tempDir = Files.createTempDirectory("matgari_streaming_bkp_test").toFile()
        app.getSharedPreferences(AutoBackupManager.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences(GoogleDriveManager.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        DriveUploadWorker.autoBackupManagerProviderForTesting = null
        DriveUploadWorker.driveManagerProviderForTesting = null
        openDbs.forEach { runCatching { it.close() } }
        openDbs.clear()
        runCatching { tempDir.deleteRecursively() }
    }

    private fun openInMemoryDb(): AppDatabase {
        return Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
            .also { openDbs.add(it) }
    }

    private fun openDiskDb(name: String): Pair<File, AppDatabase> {
        val dbFile = File(tempDir, name)
        val db = Room.databaseBuilder(app, AppDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .build()
            .also { openDbs.add(it) }
        return dbFile to db
    }

    private suspend fun seedSmallStoreData(db: AppDatabase) {
        val salt = SecurityUtils.generateSalt()
        val pinHash = SecurityUtils.hashPin("4321", salt)
        db.userDao().insertUser(
            UserEntity(
                id = "usr_admin",
                username = "admin",
                fullName = "مدير المتجر",
                role = UserRole.ADMIN.name,
                pinCode = "",
                pinHash = pinHash,
                pinSalt = salt,
                mustChangePin = false,
                isActive = true,
                permissions = Permissions.getAllPermissions().joinToString(",")
            )
        )
        db.accountDao().insertAccount(
            AccountEntity(id = "acc_cash", name = "الخزينة الرئيسية", type = "CASH", isDefault = true)
        )
        db.categoryDao().insertCategory(
            CategoryEntity(id = "cat_1", name = "مشروبات")
        )
        db.productDao().insertProduct(
            ProductEntity(
                id = "prod_1",
                name = "قهوة عربية",
                barcode = "6221234567890",
                categoryId = "cat_1",
                buyPrice = 15.0,
                sellPrice = 25.0,
                currentStock = 40.0,
                unit = "علبة"
            )
        )
        db.customerDao().insertCustomer(
            CustomerEntity(
                id = "cust_1",
                name = "أحمد محمود",
                phone = "01012345678",
                phoneNormalized = "+201012345678"
            )
        )
        db.storeSettingsDao().updateSettings(
            StoreSettingsEntity(
                id = 1,
                storeName = "متجري التجريبي",
                defaultCountryCode = "+20"
            )
        )
        db.saleDao().insertSale(
            SaleEntity(
                id = "sale_1",
                invoiceNumber = 1001,
                customerId = "cust_1",
                customerName = "أحمد محمود",
                accountId = "acc_cash",
                totalAmount = 50.0,
                discountAmount = 0.0,
                taxAmount = 0.0,
                finalAmount = 50.0,
                paidAmount = 50.0,
                remainingAmount = 0.0,
                paidAtSale = 50.0,
                creditAtSale = 0.0,
                paymentMethod = "CASH",
                createdAt = 1_750_000_000_000L
            )
        )
        db.saleDao().insertSaleItems(
            listOf(
                SaleItemEntity(
                    id = "sitem_1",
                    saleId = "sale_1",
                    productId = "prod_1",
                    productName = "قهوة عربية",
                    quantity = 2.0,
                    unitPrice = 25.0,
                    buyCost = 15.0,
                    subtotal = 50.0
                )
            )
        )
    }

    private fun parseV2Frames(encrypted: ByteArray): Pair<ByteArray, List<ByteArray>> {
        val header = encrypted.copyOfRange(0, SecurityUtils.BACKUP_HEADER_SIZE_V2)
        val frames = mutableListOf<ByteArray>()
        var offset = SecurityUtils.BACKUP_HEADER_SIZE_V2
        while (offset < encrypted.size) {
            val plainLen = ByteBuffer.wrap(encrypted, offset + 1, 4).int
            val frameLen = 5 + plainLen + 16
            frames.add(encrypted.copyOfRange(offset, offset + frameLen))
            offset += frameLen
        }
        assertEquals("Frames should partition encrypted bytes exactly", encrypted.size, offset)
        return header to frames
    }

    private fun assembleV2(header: ByteArray, frames: List<ByteArray>): ByteArray {
        val bos = ByteArrayOutputStream()
        bos.write(header)
        frames.forEach { bos.write(it) }
        return bos.toByteArray()
    }

    private fun measureHeapBytes(): Long {
        val rt = Runtime.getRuntime()
        return rt.totalMemory() - rt.freeMemory()
    }

    private fun forceGcAndMeasureHeap(): Long {
        System.gc()
        Thread.sleep(50)
        System.gc()
        Thread.sleep(50)
        return measureHeapBytes()
    }

    private inner class HeapSampler(private val intervalMs: Long = 5L) {
        private val running = AtomicBoolean(false)
        private val peakBytes = AtomicLong(0L)
        private var thread: Thread? = null

        fun start() {
            val initial = measureHeapBytes()
            peakBytes.set(initial)
            running.set(true)
            thread = Thread {
                while (running.get()) {
                    val cur = measureHeapBytes()
                    var prev = peakBytes.get()
                    while (cur > prev && !peakBytes.compareAndSet(prev, cur)) {
                        prev = peakBytes.get()
                    }
                    try {
                        Thread.sleep(intervalMs)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            }.apply {
                isDaemon = true
                name = "HeapSampler"
                start()
            }
        }

        fun stopAndGetPeakBytes(): Long {
            running.set(false)
            thread?.join(500)
            val finalReading = measureHeapBytes()
            return maxOf(peakBytes.get(), finalReading)
        }
    }

    private fun assertDecryptFails(data: ByteArray, password: String = testPassword, label: String) {
        try {
            val out = ByteArrayOutputStream()
            SecurityUtils.decryptBackupStream(ByteArrayInputStream(data), out, password)
            fail("Expected decryption failure for case: $label")
        } catch (_: Exception) {
            // Expected rejection
        }
    }

    // -------------------------------------------------------------------------
    // 1. Chunked AEAD v2 Round-Trip & Default PBKDF2 Parameters
    // -------------------------------------------------------------------------

    @Test
    fun chunkedAeadV2_roundTrip_multiChunk_exactMultiple_andEmptyPayload() {
        val rng = Random(42L)
        val cases = listOf(
            "empty" to ByteArray(0) to 4096,
            "exact_1_chunk" to ByteArray(4096).also { rng.nextBytes(it) } to 4096,
            "3_chunks_plus_1" to ByteArray(4096 * 3 + 1).also { rng.nextBytes(it) } to 4096,
            "default_1mb_multi_chunk" to ByteArray(3 * 1024 * 1024 + 137).also { rng.nextBytes(it) } to SecurityUtils.DEFAULT_BACKUP_CHUNK_SIZE
        )

        for ((meta, chunkSize) in cases) {
            val (label, plain) = meta
            val encOut = ByteArrayOutputStream()
            val salt = SecurityUtils.generateBackupSaltBytes()
            val key = SecurityUtils.deriveBackupKey(testPassword, salt, fastTestIterations)
            try {
                SecurityUtils.encryptBackupStreamWithDerivedKey(
                    input = ByteArrayInputStream(plain),
                    output = encOut,
                    derivedKeyBytes = key,
                    salt = salt,
                    iterations = fastTestIterations,
                    chunkSize = chunkSize
                )
            } finally {
                key.fill(0)
            }
            val encrypted = encOut.toByteArray()
            assertTrue("$label should be detected as v2", SecurityUtils.isEncryptedBackupV2Bytes(encrypted))
            assertTrue("$label should be detected as encrypted", SecurityUtils.isEncryptedBackupBytes(encrypted))
            assertFalse("$label should NOT be detected as v1", SecurityUtils.isEncryptedBackupV1Bytes(encrypted))
            assertEquals('M'.code.toByte(), encrypted[0])
            assertEquals(SecurityUtils.BACKUP_FORMAT_VERSION_V2, encrypted[6])

            val decOut = ByteArrayOutputStream()
            SecurityUtils.decryptBackupStream(ByteArrayInputStream(encrypted), decOut, testPassword)
            assertArrayEquals("Round-trip mismatch for $label", plain, decOut.toByteArray())
        }
    }

    @Test
    fun chunkedAeadV2_defaultPbkdf2Parameters_preserved() {
        val plain = "اختبار معاملات PBKDF2 الافتراضية".toByteArray(Charsets.UTF_8)
        val encOut = ByteArrayOutputStream()
        SecurityUtils.encryptBackupStream(ByteArrayInputStream(plain), encOut, testPassword)
        val encrypted = encOut.toByteArray()
        val storedIterations = ByteBuffer.wrap(encrypted, 7, 4).int
        assertEquals(SecurityUtils.BACKUP_PBKDF2_ITERATIONS, storedIterations)
        assertEquals(310_000, storedIterations)

        val decOut = ByteArrayOutputStream()
        SecurityUtils.decryptBackupStream(ByteArrayInputStream(encrypted), decOut, testPassword)
        assertArrayEquals(plain, decOut.toByteArray())
    }

    // -------------------------------------------------------------------------
    // 2. Chunked AEAD v2 Tampering Matrix
    // -------------------------------------------------------------------------

    @Test
    fun chunkedAeadV2_tamperingMatrix_allRejected() {
        val rng = Random(123L)
        val chunkSize = 4096
        val plain = ByteArray(chunkSize * 3 + 500).also { rng.nextBytes(it) }
        val encOut = ByteArrayOutputStream()
        val salt = SecurityUtils.generateBackupSaltBytes()
        val key = SecurityUtils.deriveBackupKey(testPassword, salt, fastTestIterations)
        try {
            SecurityUtils.encryptBackupStreamWithDerivedKey(
                input = ByteArrayInputStream(plain),
                output = encOut,
                derivedKeyBytes = key,
                salt = salt,
                iterations = fastTestIterations,
                chunkSize = chunkSize
            )
        } finally {
            key.fill(0)
        }
        val valid = encOut.toByteArray()
        val (header, frames) = parseV2Frames(valid)
        assertEquals("Expected 4 frames", 4, frames.size)

        // Wrong password
        assertDecryptFails(valid, wrongPassword, "wrong password")

        // Header bit flips (salt, noncePrefix, chunkSize, iterations)
        for (pos in listOf(7, 15, 29, 36)) {
            val flipped = valid.copyOf()
            flipped[pos] = (flipped[pos].toInt() xor 0x01).toByte()
            assertDecryptFails(flipped, label = "header bit flip at $pos")
        }

        // Ciphertext bit flip in middle chunk
        val badCipher = valid.copyOf()
        val midPos = SecurityUtils.BACKUP_HEADER_SIZE_V2 + frames[0].size + 10
        badCipher[midPos] = (badCipher[midPos].toInt() xor 0x40).toByte()
        assertDecryptFails(badCipher, label = "ciphertext bit flip")

        // Tag bit flip in final chunk
        val badTag = valid.copyOf()
        badTag[badTag.lastIndex] = (badTag[badTag.lastIndex].toInt() xor 0x80).toByte()
        assertDecryptFails(badTag, label = "final chunk GCM tag flip")

        // Deleted middle chunk
        assertDecryptFails(assembleV2(header, listOf(frames[0], frames[2], frames[3])), label = "deleted middle chunk")

        // Deleted first chunk
        assertDecryptFails(assembleV2(header, listOf(frames[1], frames[2], frames[3])), label = "deleted first chunk")

        // Duplicated chunk
        assertDecryptFails(assembleV2(header, listOf(frames[0], frames[1], frames[1], frames[2], frames[3])), label = "duplicated chunk")

        // Reordered chunks
        assertDecryptFails(assembleV2(header, listOf(frames[1], frames[0], frames[2], frames[3])), label = "reordered chunks")

        // Truncated (missing isFinal=1 frame)
        assertDecryptFails(assembleV2(header, listOf(frames[0], frames[1], frames[2])), label = "missing final frame")

        // Truncated mid-frame
        assertDecryptFails(valid.copyOfRange(0, valid.size - 10), label = "truncated mid-frame")

        // Extra trailing byte after isFinal=1
        val withTrailing = valid + byteArrayOf(0x00)
        assertDecryptFails(withTrailing, label = "trailing byte after isFinal")
    }

    // -------------------------------------------------------------------------
    // 3. Legacy Backward Compatibility & Local Credential Preservation
    // -------------------------------------------------------------------------

    @Test
    fun legacyFormats_allRestore_andPreserveLocalAdminCredentials() = runBlocking {
        val sourceDb = openInMemoryDb()
        seedSmallStoreData(sourceDb)
        val plainV2Json = BackupHelper.createFullBackupJson(sourceDb)
        val plainV2Bytes = plainV2Json.toByteArray(Charsets.UTF_8)
        val gzipV2Bytes = BackupHelper.gzipCompress(plainV2Bytes)

        // Legacy v1 binary MTGBKP\x01
        val v1EncryptedBytes = SecurityUtils.encryptBackupBytes(plainV2Bytes, testPassword, fastTestIterations)
        assertTrue(SecurityUtils.isEncryptedBackupV1Bytes(v1EncryptedBytes))

        // Legacy text MTGBKP_ENC_V1: (both raw and gzipped)
        val v1TextRaw = SecurityUtils.TEXT_ENCRYPTED_PREFIX +
            android.util.Base64.encodeToString(v1EncryptedBytes, android.util.Base64.NO_WRAP)
        val v1TextRawBytes = v1TextRaw.toByteArray(Charsets.UTF_8)
        val v1TextGzippedBytes = BackupHelper.gzipCompress(v1TextRawBytes)

        // Minimal legacy JSON v1
        val minimalV1Json = """
            {
              "version": 1,
              "exportedAt": 1700000000000,
              "products": [
                {"id": "old_p1", "name": "منتج قديم", "purchasePrice": 10.0, "sellingPrice": 20.0, "currentStock": 5.0}
              ],
              "customers": [
                {"id": "old_c1", "name": "عميل قديم", "phone": "01055555555"}
              ],
              "users": [
                {"id": "usr_admin", "username": "admin", "fullName": "مدير قديم", "role": "ADMIN", "isActive": true, "permissions": "BACKUP_RESTORE"}
              ]
            }
        """.trimIndent()

        data class FormatCase(val name: String, val bytes: ByteArray, val password: String?, val expectProductId: String)
        val formats = listOf(
            FormatCase("plain_v1", minimalV1Json.toByteArray(Charsets.UTF_8), null, "old_p1"),
            FormatCase("plain_v2", plainV2Bytes, null, "prod_1"),
            FormatCase("gzip_v2", gzipV2Bytes, null, "prod_1"),
            FormatCase("mtgbkp_v1_binary", v1EncryptedBytes, testPassword, "prod_1"),
            FormatCase("mtgbkp_enc_v1_text", v1TextRawBytes, testPassword, "prod_1"),
            FormatCase("mtgbkp_enc_v1_text_gzipped", v1TextGzippedBytes, testPassword, "prod_1")
        )

        for (fmt in formats) {
            val targetDb = openInMemoryDb()
            val localSalt = SecurityUtils.generateSalt()
            val localHash = SecurityUtils.hashPin("7890", localSalt)
            targetDb.userDao().insertUser(
                UserEntity(
                    id = "usr_admin",
                    username = "admin",
                    fullName = "المدير المحلي",
                    role = UserRole.ADMIN.name,
                    pinCode = "",
                    pinHash = localHash,
                    pinSalt = localSalt,
                    mustChangePin = false,
                    isActive = true,
                    permissions = Permissions.getAllPermissions().joinToString(",")
                )
            )
            val file = File(tempDir, "legacy_${fmt.name}.bak")
            file.writeBytes(fmt.bytes)

            val outcome = BackupHelper.restoreBackupFromFileWithDetails(
                db = targetDb,
                file = file,
                context = null,
                backupPassword = fmt.password
            )
            assertTrue("Format ${fmt.name} failed to restore: ${outcome.message}", outcome.success)
            assertNotNull("Expected product ${fmt.expectProductId} for ${fmt.name}", targetDb.productDao().getProductById(fmt.expectProductId))

            // Local credentials MUST be preserved verbatim
            val adminAfter = targetDb.userDao().getUserById("usr_admin")!!
            assertEquals("Local pinHash must survive restore (${fmt.name})", localHash, adminAfter.pinHash)
            assertEquals("Local pinSalt must survive restore (${fmt.name})", localSalt, adminAfter.pinSalt)
        }
    }

    // -------------------------------------------------------------------------
    // 4. Post-Write Verification, Cancellation Safety & Truncated Restore Guard
    // -------------------------------------------------------------------------

    @Test
    fun writeFullBackupToFile_cancellationCleansTmpAndPreservesPreviousGoodBackup() = runBlocking {
        val db = openInMemoryDb()
        seedSmallStoreData(db)

        val backupFile = File(tempDir, "backup_live.mtgbkp")
        val tmpFile = File(tempDir, "backup_live.mtgbkp.tmp")

        // First write a valid backup
        val salt1 = SecurityUtils.generateBackupSaltBytes()
        val key1 = SecurityUtils.deriveBackupKey(testPassword, salt1, fastTestIterations)
        val firstRes = try {
            BackupHelper.writeFullBackupToFile(
                db = db,
                outputFile = backupFile,
                derivedKey = key1,
                salt = salt1,
                iterations = fastTestIterations,
                gzipOutput = true
            )
        } finally {
            key1.fill(0)
        }
        assertTrue(backupFile.exists())
        assertFalse("Temp file must not remain after success", tmpFile.exists())
        assertEquals(1, firstRes.recordSummary.productsCount)
        assertTrue(firstRes.isEncrypted)

        val originalBytes = backupFile.readBytes()

        // Cancel mid-export/mid-encrypt
        val callCount = AtomicInteger(0)
        val salt2 = SecurityUtils.generateBackupSaltBytes()
        val key2 = SecurityUtils.deriveBackupKey(testPassword, salt2, fastTestIterations)
        var cancelled = false
        try {
            BackupHelper.writeFullBackupToFile(
                db = db,
                outputFile = backupFile,
                derivedKey = key2,
                salt = salt2,
                iterations = fastTestIterations,
                gzipOutput = true,
                checkCancelled = {
                    if (callCount.incrementAndGet() >= 5) {
                        throw CancellationException("Simulated cancellation")
                    }
                }
            )
        } catch (_: CancellationException) {
            cancelled = true
        } finally {
            key2.fill(0)
        }
        assertTrue("CancellationException should propagate", cancelled)
        assertFalse("Temp file MUST be deleted on cancellation", tmpFile.exists())
        assertArrayEquals("Previous valid backup must remain untouched", originalBytes, backupFile.readBytes())

        // Verify previous valid backup still restores cleanly
        val restoreDb = openInMemoryDb()
        val outcome = BackupHelper.restoreBackupFromFileWithDetails(restoreDb, backupFile, null, testPassword)
        assertTrue(outcome.success)
        assertEquals("قهوة عربية", restoreDb.productDao().getProductById("prod_1")?.name)
    }

    @Test
    fun restoreTruncatedOrCorruptFile_rejectedWithoutMutatingExistingDatabase() = runBlocking {
        val db = openInMemoryDb()
        seedSmallStoreData(db)

        val validFile = File(tempDir, "valid_snapshot.json.gz")
        BackupHelper.writeFullBackupToFile(db, validFile, gzipOutput = true)
        val allBytes = validFile.readBytes()

        // Create truncated version (cut off last 30%)
        val truncatedFile = File(tempDir, "truncated.json.gz")
        truncatedFile.writeBytes(allBytes.copyOfRange(0, (allBytes.size * 7) / 10))

        // Add sentinel product to verify DB stays untouched
        db.productDao().insertProduct(
            ProductEntity(id = "sentinel_keep", name = "يجب أن يبقى", buyPrice = 1.0, sellPrice = 2.0, currentStock = 9.0)
        )

        val truncatedOutcome = BackupHelper.restoreBackupFromFileWithDetails(db, truncatedFile, null, null)
        assertFalse("Truncated file must be rejected", truncatedOutcome.success)
        assertNotNull("Existing DB must remain untouched", db.productDao().getProductById("sentinel_keep"))
        assertNotNull("Existing DB must retain original products", db.productDao().getProductById("prod_1"))

        // Truncated plain JSON
        val badJson = File(tempDir, "truncated.json")
        badJson.writeText("""{"version":2,"products":[{"id":"x","name":"broken""", Charsets.UTF_8)
        val badJsonOutcome = BackupHelper.restoreBackupFromFileWithDetails(db, badJson, null, null)
        assertFalse(badJsonOutcome.success)
        assertNotNull(db.productDao().getProductById("sentinel_keep"))

        // Unsupported future version
        val futureJson = File(tempDir, "future.json")
        futureJson.writeText("""{"version":99,"products":[]}""", Charsets.UTF_8)
        val futureOutcome = BackupHelper.restoreBackupFromFileWithDetails(db, futureJson, null, null)
        assertFalse(futureOutcome.success)
        assertNotNull(db.productDao().getProductById("sentinel_keep"))
    }

    // -------------------------------------------------------------------------
    // 5. Schema Guard Against Room 31.json
    // -------------------------------------------------------------------------

    @Test
    fun schemaGuard_backupStreamingCodecCoversAllAppDatabaseV24TablesAndColumns() {
        val candidates = listOf(
            File("schemas/com.example.data.local.AppDatabase/31.json"),
            File("app/schemas/com.example.data.local.AppDatabase/31.json")
        )
        val schemaFile = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate Room schema 31.json from ${File(".").absolutePath}")

        val schemaJson = JSONObject(schemaFile.readText(Charsets.UTF_8))
        val entities = schemaJson.getJSONObject("database").getJSONArray("entities")
        val coverage = BackupStreamingCodec.getBackupSchemaCoverage()

        val intentionallyExcludedTables = setOf(
            "store_settings", // handled via EntityJsonCodec.encodeStoreSettings / decodeStoreSettings
            "inventory_count_drafts", // local in-progress UI drafts
            "inventory_count_draft_items",
            "sync_tombstones", // device-local sync metadata
            "sync_state",
            "sync_outbox",
            "sync_events",
            "sync_conflicts",
            "media_local_state", // device-local media upload/download tracking
            "lan_sync_log", // device-local LAN sync logs/peers/rejections
            "lan_peers",
            "lan_rejected_operations"
        )
        val userSensitiveFields = setOf("pinCode", "pinHash", "pinSalt", "mustChangePin")

        for (i in 0 until entities.length()) {
            val entity = entities.getJSONObject(i)
            val tableName = entity.getString("tableName")
            if (tableName in intentionallyExcludedTables) continue

            val coveredCols = coverage[tableName]
                ?: fail("Table '$tableName' in AppDatabase v31 is missing from BackupStreamingCodec").let { return }

            val fields = entity.getJSONArray("fields")
            val schemaCols = mutableSetOf<String>()
            for (j in 0 until fields.length()) {
                schemaCols.add(fields.getJSONObject(j).getString("columnName"))
            }

            val expectedCols = if (tableName == "users") schemaCols - userSensitiveFields else schemaCols
            val missingCols = expectedCols - coveredCols
            assertTrue("Table '$tableName' missing columns in BackupStreamingCodec: $missingCols", missingCols.isEmpty())

            val extraCols = coveredCols - schemaCols
            assertTrue("Table '$tableName' has unknown columns not in schema v31: $extraCols", extraCols.isEmpty())
        }
    }

    // -------------------------------------------------------------------------
    // 6. Consumer Integration Tests
    // -------------------------------------------------------------------------

    @Test
    fun consumers_autoBackup_drive_worker_andRepository_streamEndToEnd() = runBlocking {
        val db = openInMemoryDb()
        seedSmallStoreData(db)

        // 1) AutoBackupManager (encrypted local dir)
        val autoDir = File(tempDir, "auto_backups").apply { mkdirs() }
        val autoManager = AutoBackupManager(
            context = app,
            db = db,
            keyWrapper = object : BackupKeyWrapper {
                override fun wrapKey(rawKey: ByteArray): Pair<ByteArray, ByteArray> = rawKey.copyOf() to ByteArray(12)
                override fun unwrapKey(wrappedKey: ByteArray, iv: ByteArray): ByteArray = wrappedKey.copyOf()
                override fun clearKey() {}
            },
            customDestinationProvider = { LocalDirDestination(autoDir) }
        )
        autoManager.setAutoBackupEnabled(true)
        assertTrue(autoManager.enableBackupEncryption(testPassword).isSuccess)

        val runRes = autoManager.executeAutoBackupNow()
        assertTrue("AutoBackup failed: ${runRes.exceptionOrNull()?.message}", runRes.isSuccess)

        val resolved = autoManager.resolveLatestBackupFile()
        assertNotNull("resolveLatestBackupFile() must return the created backup", resolved)
        assertTrue("Auto-backup must be encrypted", BackupHelper.isBackupPayloadEncrypted(resolved!!.file))
        assertTrue("Auto-backup must use Chunked AEAD v2 header", SecurityUtils.isEncryptedBackupV2Bytes(resolved.file.readBytes()))

        // 2) DriveUploadWorker streams resolved file via GoogleDriveManager.uploadBackupFile
        val fakeTransport = FakeDriveTransport()
        val driveManager = GoogleDriveManager(app, db, transport = fakeTransport)
        driveManager.mockTokenProvider = { "valid_test_token" }
        driveManager.setConnectedAccount("merchant@example.com")
        driveManager.setAutoUploadEnabled(true)

        DriveUploadWorker.autoBackupManagerProviderForTesting = { autoManager }
        DriveUploadWorker.driveManagerProviderForTesting = { driveManager }
        val worker = TestListenableWorkerBuilder<DriveUploadWorker>(app).build()
        val workerResult = worker.doWork()
        assertEquals("DriveUploadWorker should succeed", ListenableWorker.Result.success(), workerResult)
        assertEquals(1, fakeTransport.files.size)

        // 3) GoogleDriveManager.uploadCurrentDatabase writes MTGBKP v2 + uploads + restores via streaming temp file
        val localCloudDir = File(tempDir, "cloud_local").apply { mkdirs() }
        val uploadRes = driveManager.uploadCurrentDatabase(db, testPassword, localDirOverride = localCloudDir)
        assertTrue("uploadCurrentDatabase failed: ${uploadRes.exceptionOrNull()?.message}", uploadRes.isSuccess)
        val uploadedItem = uploadRes.getOrThrow()
        val localCloudFile = File(localCloudDir, uploadedItem.name)
        assertTrue(localCloudFile.exists())
        assertTrue(SecurityUtils.isEncryptedBackupV2Bytes(localCloudFile.readBytes()))

        val restoredFromDriveDb = openInMemoryDb()
        val driveRestoreOutcome = driveManager.restoreFromDrive(uploadedItem.id, restoredFromDriveDb, testPassword)
        assertTrue("restoreFromDrive failed: ${driveRestoreOutcome.message}", driveRestoreOutcome.success)
        assertEquals("قهوة عربية", restoredFromDriveDb.productDao().getProductById("prod_1")?.name)

        // 4) StoreRepository.restoreBackup(..., sourceFile = ...)
        val repo = StoreRepository(openInMemoryDb())
        val adminActor = UserEntity(
            id = "usr_admin",
            username = "admin",
            fullName = "مدير",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(",")
        )
        val repoOutcome = repo.restoreBackup(
            jsonString = "",
            currentUser = adminActor,
            context = null,
            backupPassword = testPassword,
            sourceFile = resolved.file
        )
        assertTrue("StoreRepository streaming restore failed: ${repoOutcome.message}", repoOutcome.success)
    }

    // -------------------------------------------------------------------------
    // 7. Large DB Stress Test & Heap Benchmark (200k products, 300k sales, 1M items)
    // -------------------------------------------------------------------------

    @Test
    fun benchmark_beforeVsAfter_representativeDataset_andFullScale200k300k1M() = runBlocking {
        // Part A: Representative Before vs After comparison (5,000 products, 5,000 sales, 20,000 sale_items)
        val (_, smallDb) = openDiskDb("bench_small_src.db")
        populateLargeDatabase(smallDb, productsCount = 5_000, salesCount = 5_000, itemsCount = 20_000)

        val beforeStartHeap = forceGcAndMeasureHeap()
        val beforeSampler = HeapSampler().apply { start() }
        val tLegacyStart = System.currentTimeMillis()
        val legacyJson = BackupHelper.createFullBackupJson(smallDb)
        val legacyMs = System.currentTimeMillis() - tLegacyStart
        val beforePeakHeap = beforeSampler.stopAndGetPeakBytes()
        val beforeDeltaMb = (beforePeakHeap - beforeStartHeap).coerceAtLeast(0L) / (1024.0 * 1024.0)

        val smallOutGz = File(tempDir, "bench_small.json.gz")
        val afterSmallStartHeap = forceGcAndMeasureHeap()
        val afterSmallSampler = HeapSampler().apply { start() }
        val tStreamSmallStart = System.currentTimeMillis()
        BackupHelper.writeFullBackupToFile(smallDb, smallOutGz, gzipOutput = true, pageSize = 2000)
        val streamSmallMs = System.currentTimeMillis() - tStreamSmallStart
        val afterSmallPeakHeap = afterSmallSampler.stopAndGetPeakBytes()
        val afterSmallDeltaMb = (afterSmallPeakHeap - afterSmallStartHeap).coerceAtLeast(0L) / (1024.0 * 1024.0)

        println(
            "=== BENCHMARK A (5k products / 5k sales / 20k items) ===\n" +
                "Legacy String export: ${legacyJson.length} chars, ${legacyMs} ms, heap delta=${"%.2f".format(beforeDeltaMb)} MB\n" +
                "Streaming GZIP export: ${smallOutGz.length()} bytes, ${streamSmallMs} ms, heap delta=${"%.2f".format(afterSmallDeltaMb)} MB"
        )
        smallDb.close()

        // Part B: Full Scale — 200,000 products, 300,000 sales, 1,000,000 sale_items
        val expectedProducts = 200_000
        val expectedSales = 300_000
        val expectedItems = 1_000_000

        val (_, srcDb) = openDiskDb("bench_full_src.db")
        val tPopStart = System.currentTimeMillis()
        populateLargeDatabase(srcDb, expectedProducts, expectedSales, expectedItems)
        val popMs = System.currentTimeMillis() - tPopStart

        val srcStats = queryAggregateStats(srcDb)
        assertEquals(expectedProducts.toLong(), srcStats.productCount)
        assertEquals(expectedSales.toLong(), srcStats.saleCount)
        assertEquals(expectedItems.toLong(), srcStats.itemCount)

        // Streaming Export (.json.gz)
        val gzFile = File(tempDir, "full_scale_backup.json.gz")
        val expStartHeap = forceGcAndMeasureHeap()
        val expSampler = HeapSampler().apply { start() }
        val tExpStart = System.currentTimeMillis()
        val writeRes = BackupHelper.writeFullBackupToFile(
            db = srcDb,
            outputFile = gzFile,
            gzipOutput = true,
            pageSize = 2000
        )
        val expMs = System.currentTimeMillis() - tExpStart
        val expPeakHeap = expSampler.stopAndGetPeakBytes()
        val expDeltaMb = (expPeakHeap - expStartHeap).coerceAtLeast(0L) / (1024.0 * 1024.0)

        assertEquals(expectedProducts, writeRes.recordSummary.productsCount)
        assertEquals(expectedSales, writeRes.recordSummary.salesCount)
        assertEquals(expectedItems, writeRes.recordSummary.saleItemsCount)
        assertTrue(gzFile.exists() && gzFile.length() > 0L)

        // Streaming Restore into fresh disk DB
        val (_, dstDb) = openDiskDb("bench_full_dst.db")
        val resStartHeap = forceGcAndMeasureHeap()
        val resSampler = HeapSampler().apply { start() }
        val tResStart = System.currentTimeMillis()
        val restoreOutcome = BackupHelper.restoreBackupFromFileWithDetails(
            db = dstDb,
            file = gzFile,
            context = null,
            backupPassword = null
        )
        val resMs = System.currentTimeMillis() - tResStart
        val resPeakHeap = resSampler.stopAndGetPeakBytes()
        val resDeltaMb = (resPeakHeap - resStartHeap).coerceAtLeast(0L) / (1024.0 * 1024.0)

        assertTrue("Full-scale restore failed: ${restoreOutcome.message}", restoreOutcome.success)

        // Verify literal counts, SQL sums, and first/middle/last records
        val dstStats = queryAggregateStats(dstDb)
        assertEquals(srcStats.productCount, dstStats.productCount)
        assertEquals(srcStats.saleCount, dstStats.saleCount)
        assertEquals(srcStats.itemCount, dstStats.itemCount)
        assertEquals(srcStats.sumSellingPrice, dstStats.sumSellingPrice, 0.01)
        assertEquals(srcStats.sumSaleTotal, dstStats.sumSaleTotal, 0.01)
        assertEquals(srcStats.sumItemQty, dstStats.sumItemQty, 0.01)
        assertEquals(srcStats.sumItemTotal, dstStats.sumItemTotal, 0.01)

        // Sample boundary rows literally
        for (pid in listOf("p_000001", "p_100000", "p_200000")) {
            val sp = srcDb.productDao().getProductById(pid)!!
            val dp = dstDb.productDao().getProductById(pid)!!
            assertEquals(sp.name, dp.name)
            assertEquals(sp.sellPrice, dp.sellPrice, 0.0001)
            assertEquals(sp.currentStock, dp.currentStock, 0.0001)
        }
        for (sid in listOf("s_000001", "s_150000", "s_300000")) {
            val ss = srcDb.saleDao().getSaleById(sid)!!
            val ds = dstDb.saleDao().getSaleById(sid)!!
            assertEquals(ss.invoiceNumber, ds.invoiceNumber)
            assertEquals(ss.finalAmount, ds.finalAmount, 0.0001)
        }

        // Also benchmark Chunked AEAD v2 encrypted export on full scale (pre-derived key for I/O + AEAD benchmark)
        val encFile = File(tempDir, "full_scale_backup.mtgbkp")
        val salt = SecurityUtils.generateBackupSaltBytes()
        val derivedKey = SecurityUtils.deriveBackupKey(testPassword, salt, fastTestIterations)
        val encStartHeap = forceGcAndMeasureHeap()
        val encSampler = HeapSampler().apply { start() }
        val tEncStart = System.currentTimeMillis()
        val encWriteRes = try {
            BackupHelper.writeFullBackupToFile(
                db = srcDb,
                outputFile = encFile,
                derivedKey = derivedKey,
                salt = salt,
                iterations = fastTestIterations,
                gzipOutput = true,
                pageSize = 2000
            )
        } finally {
            derivedKey.fill(0)
        }
        val encMs = System.currentTimeMillis() - tEncStart
        val encPeakHeap = encSampler.stopAndGetPeakBytes()
        val encDeltaMb = (encPeakHeap - encStartHeap).coerceAtLeast(0L) / (1024.0 * 1024.0)
        assertEquals(expectedItems, encWriteRes.recordSummary.saleItemsCount)
        assertTrue(SecurityUtils.isEncryptedBackupFile(encFile))

        println(
            "=== BENCHMARK B (FULL SCALE: 200k products / 300k sales / 1,000,000 sale_items) ===\n" +
                "Populate: ${popMs} ms\n" +
                "Streaming GZIP Export+Verify: size=${"%.2f".format(gzFile.length() / (1024.0 * 1024.0))} MB, time=${expMs} ms, peakDelta=${"%.2f".format(expDeltaMb)} MB\n" +
                "Streaming GZIP Restore: time=${resMs} ms, peakDelta=${"%.2f".format(resDeltaMb)} MB\n" +
                "Streaming AEAD-v2+GZIP Export+Verify: size=${"%.2f".format(encFile.length() / (1024.0 * 1024.0))} MB, time=${encMs} ms, peakDelta=${"%.2f".format(encDeltaMb)} MB"
        )
    }

    private data class AggregateStats(
        val productCount: Long,
        val saleCount: Long,
        val itemCount: Long,
        val sumSellingPrice: Double,
        val sumSaleTotal: Double,
        val sumItemQty: Double,
        val sumItemTotal: Double
    )

    private fun queryAggregateStats(db: AppDatabase): AggregateStats {
        val sdb = db.openHelper.readableDatabase
        fun queryLong(sql: String): Long = sdb.query(sql).use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }
        fun queryDouble(sql: String): Double = sdb.query(sql).use { c -> if (c.moveToFirst()) c.getDouble(0) else 0.0 }
        return AggregateStats(
            productCount = queryLong("SELECT COUNT(*) FROM products"),
            saleCount = queryLong("SELECT COUNT(*) FROM sales"),
            itemCount = queryLong("SELECT COUNT(*) FROM sale_items"),
            sumSellingPrice = queryDouble("SELECT SUM(sellPrice) FROM products"),
            sumSaleTotal = queryDouble("SELECT SUM(finalAmount) FROM sales"),
            sumItemQty = queryDouble("SELECT SUM(quantity) FROM sale_items"),
            sumItemTotal = queryDouble("SELECT SUM(subtotal) FROM sale_items")
        )
    }

    private fun populateLargeDatabase(
        db: AppDatabase,
        productsCount: Int,
        salesCount: Int,
        itemsCount: Int
    ) {
        val sdb = db.openHelper.writableDatabase
        sdb.execSQL(
            "INSERT OR REPLACE INTO accounts (id, name, type, balance, accountNumber, notes, isDefault, createdAt, updatedAt, deviceId) " +
                "VALUES ('acc_cash','الخزينة','CASH',0.0,'','',1,1700000000000,1700000000000,NULL)"
        )
        sdb.execSQL(
            "INSERT OR REPLACE INTO users (id, username, pinCode, pinHash, pinSalt, mustChangePin, fullName, role, permissions, isActive, createdAt, updatedAt, deviceId) " +
                "VALUES ('usr_admin','admin','','','',0,'مدير','ADMIN','BACKUP_RESTORE',1,1700000000000,1700000000000,NULL)"
        )

        val batchSize = 10_000
        insertProductsRaw(sdb, productsCount, batchSize)
        insertSalesRaw(sdb, salesCount, batchSize)
        insertSaleItemsRaw(sdb, salesCount, itemsCount, batchSize)
    }

    private fun insertProductsRaw(sdb: androidx.sqlite.db.SupportSQLiteDatabase, count: Int, batchSize: Int) {
        val sql = """
            INSERT INTO products (
                id, name, sku, barcode, description, categoryId, brand, buyPrice, sellPrice,
                wholesalePrice, specialPrice, minAllowedPrice, minStock, maxStock, currentStock,
                unit, allowDecimalQty, supplierId, isActive, hasExpiry, expiryDate, batchNumber,
                imageUri, itemType, recipeNotes, createdAt, updatedAt, deviceId
            ) VALUES (?, ?, '', '', '', NULL, '', ?, ?, 0.0, 0.0, 0.0, 0.0, 0.0, ?, 'قطعة', 0, NULL, 1, 0, NULL, '', NULL, 'STANDARD', '', 1700000000000, 1700000000000, NULL)
        """.trimIndent()
        val stmt = sdb.compileStatement(sql)
        var i = 1
        while (i <= count) {
            sdb.beginTransaction()
            try {
                val end = minOf(i + batchSize - 1, count)
                while (i <= end) {
                    val id = "p_%06d".format(i)
                    stmt.clearBindings()
                    stmt.bindString(1, id)
                    stmt.bindString(2, "منتج رقم $i")
                    stmt.bindDouble(3, 10.0 + (i % 50))
                    stmt.bindDouble(4, 15.0 + (i % 50))
                    stmt.bindDouble(5, (i % 100).toDouble())
                    stmt.executeInsert()
                    i++
                }
                sdb.setTransactionSuccessful()
            } finally {
                sdb.endTransaction()
            }
        }
        stmt.close()
    }

    private fun insertSalesRaw(sdb: androidx.sqlite.db.SupportSQLiteDatabase, count: Int, batchSize: Int) {
        val sql = """
            INSERT INTO sales (
                id, invoiceNumber, customerId, customerName, totalAmount, discountAmount, taxAmount,
                finalAmount, paidAmount, remainingAmount, paidAtSale, creditAtSale, returnedAmount,
                refundedCash, debtOffsetAmount, creditIssued, paymentMethod, accountId, status,
                notes, userId, userName, createdAt, dueDate
            ) VALUES (?, ?, NULL, '', ?, 0.0, 0.0, ?, ?, 0.0, ?, 0.0, 0.0, 0.0, 0.0, 0.0, 'CASH', 'acc_cash', 'COMPLETED', '', 'usr_admin', 'مدير', ?, NULL)
        """.trimIndent()
        val stmt = sdb.compileStatement(sql)
        var i = 1
        val baseTs = 1_700_000_000_000L
        while (i <= count) {
            sdb.beginTransaction()
            try {
                val end = minOf(i + batchSize - 1, count)
                while (i <= end) {
                    val total = 20.0 + (i % 80)
                    stmt.clearBindings()
                    stmt.bindString(1, "s_%06d".format(i))
                    stmt.bindLong(2, i.toLong())
                    stmt.bindDouble(3, total)
                    stmt.bindDouble(4, total)
                    stmt.bindDouble(5, total)
                    stmt.bindDouble(6, total)
                    stmt.bindLong(7, baseTs + i * 1000L)
                    stmt.executeInsert()
                    i++
                }
                sdb.setTransactionSuccessful()
            } finally {
                sdb.endTransaction()
            }
        }
        stmt.close()
    }

    private fun insertSaleItemsRaw(
        sdb: androidx.sqlite.db.SupportSQLiteDatabase,
        salesCount: Int,
        itemsCount: Int,
        batchSize: Int
    ) {
        val sql = """
            INSERT INTO sale_items (
                id, saleId, productId, productName, sku, unitPrice, buyCost, quantity, discount, subtotal, itemType, notes
            ) VALUES (?, ?, ?, ?, '', ?, 10.0, ?, 0.0, ?, 'STANDARD', '')
        """.trimIndent()
        val stmt = sdb.compileStatement(sql)
        var i = 1
        while (i <= itemsCount) {
            sdb.beginTransaction()
            try {
                val end = minOf(i + batchSize - 1, itemsCount)
                while (i <= end) {
                    val saleIdx = ((i - 1) % salesCount) + 1
                    val prodIdx = ((i - 1) % 5000) + 1
                    val qty = ((i % 4) + 1).toDouble()
                    val price = 15.0 + (i % 10)
                    stmt.clearBindings()
                    stmt.bindString(1, "si_%07d".format(i))
                    stmt.bindString(2, "s_%06d".format(saleIdx))
                    stmt.bindString(3, "p_%06d".format(prodIdx))
                    stmt.bindString(4, "منتج $prodIdx")
                    stmt.bindDouble(5, price)
                    stmt.bindDouble(6, qty)
                    stmt.bindDouble(7, qty * price)
                    stmt.executeInsert()
                    i++
                }
                sdb.setTransactionSuccessful()
            } finally {
                sdb.endTransaction()
            }
        }
        stmt.close()
    }
}
