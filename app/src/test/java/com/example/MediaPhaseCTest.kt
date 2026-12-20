package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfDocument
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.cloud.InMemoryDriveSyncTransport
import com.example.cloud.MediaSyncCoordinator
import com.example.cloud.SyncEngine
import com.example.cloud.SyncKeyStore
import com.example.data.local.AppDatabase
import com.example.data.model.MediaOwnerType
import com.example.data.model.Permissions
import com.example.data.model.ProductEntity
import com.example.data.model.PurchaseEntity
import com.example.data.model.PurchaseItemEntity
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
class MediaPhaseCTest {

    private lateinit var context: Context
    private lateinit var dbA: AppDatabase
    private lateinit var dbB: AppDatabase
    private lateinit var storeRepo: StoreRepository
    private lateinit var dirA: File
    private lateinit var dirB: File
    private lateinit var storageA: MediaStorage
    private lateinit var storageB: MediaStorage
    private lateinit var prefsA: MediaPrefs
    private lateinit var prefsB: MediaPrefs
    private lateinit var mediaRepo: MediaRepository
    private lateinit var admin: UserEntity
    private lateinit var noPurchasePerm: UserEntity
    private lateinit var purchase: PurchaseEntity

    @Before
    fun setUp(): Unit = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        dirA = File(context.cacheDir, "media_c_a_${UUID.randomUUID()}").apply { mkdirs() }
        dirB = File(context.cacheDir, "media_c_b_${UUID.randomUUID()}").apply { mkdirs() }
        storageA = MediaStorage(dirA)
        storageB = MediaStorage(dirB)
        prefsA = MediaPrefs(context, "media_prefs_c_a_${UUID.randomUUID()}")
        prefsB = MediaPrefs(context, "media_prefs_c_b_${UUID.randomUUID()}")

        dbA = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        dbB = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(AppDatabase.SYNC_TRIGGERS_CALLBACK)
            .build()
        storeRepo = StoreRepository(dbA)
        mediaRepo = MediaRepository(dbA, storageA, prefsA, deviceIdProvider = { "dev_A" })

        admin = UserEntity(
            id = "u_admin_c",
            username = "admin_c",
            fullName = "مدير مشتريات",
            role = UserRole.ADMIN.name,
            permissions = Permissions.getAllPermissions().joinToString(","),
            isActive = true
        )
        noPurchasePerm = UserEntity(
            id = "u_sales_c",
            username = "sales_c",
            fullName = "بائع",
            role = UserRole.CUSTOM.name,
            permissions = Permissions.PRODUCTS_VIEW,
            isActive = true
        )
        dbA.userDao().insertUser(admin)
        dbA.userDao().insertUser(noPurchasePerm)
        dbA.storeSettingsDao().upsertSettings(StoreSettingsEntity(id = 1, mediaEnabled = true))

        val prod = ProductEntity(id = "prod_c_1", name = "صنف شراء", buyPrice = 10.0, sellPrice = 20.0, currentStock = 10.0)
        dbA.productDao().insertProduct(prod)
        dbA.accountDao().insertAccount(
            com.example.data.model.AccountEntity(
                id = "acc_cash_c",
                name = "الخزينة الرئيسية",
                type = com.example.data.model.AccountType.CASH_DRAWER.name,
                balance = 500.0,
                isDefault = true
            )
        )
        purchase = PurchaseEntity(
            id = "pur_c_1",
            invoiceNumber = 1001,
            supplierName = "مورد تجريبي",
            totalAmount = 100.0,
            finalAmount = 100.0,
            paidAmount = 100.0,
            accountId = "acc_cash_c",
            status = "COMPLETED"
        )
        dbA.purchaseDao().insertPurchase(purchase)
        dbA.purchaseDao().insertPurchaseItems(
            listOf(
                PurchaseItemEntity(
                    id = "pi_c_1",
                    purchaseId = purchase.id,
                    productId = prod.id,
                    productName = prod.name,
                    quantity = 10.0,
                    unitBuyPrice = 10.0,
                    subtotal = 100.0
                )
            )
        )
    }

    @After
    fun tearDown() {
        dbA.close()
        dbB.close()
        dirA.deleteRecursively()
        dirB.deleteRecursively()
    }

    private fun makeJpeg(color: Int, w: Int = 400, h: Int = 300): ByteArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(color)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
        bmp.recycle()
        return out.toByteArray()
    }

    private fun makeMinimalPdfBytes(): ByteArray {
        val raw = "%PDF-1.4\n1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj\n2 0 obj << /Type /Pages /Kids [3 0 R] /Count 1 >> endobj\n3 0 obj << /Type /Page /Parent 2 0 R /MediaBox [0 0 200 300] >> endobj\n%%EOF\n"
        return raw.toByteArray(Charsets.US_ASCII)
    }

    @Test
    fun `enforces PURCHASES_MANAGE permission max 10 docs and audit logs`() = runBlocking {
        // User without PURCHASES_MANAGE cannot add or view purchase docs
        try {
            mediaRepo.addPurchaseImageBytes(purchase.id, makeJpeg(Color.RED), "p1.jpg", noPurchasePerm)
            fail("Expected SecurityException for adding purchase doc without PURCHASES_MANAGE")
        } catch (_: SecurityException) {}

        try {
            mediaRepo.getPurchaseDocs(purchase.id, noPurchasePerm)
            fail("Expected SecurityException for viewing purchase docs without PURCHASES_MANAGE")
        } catch (_: SecurityException) {}

        // Add 10 documents -> allowed
        for (i in 1..10) {
            mediaRepo.addPurchaseImageBytes(purchase.id, makeJpeg(Color.rgb(i * 20, 50, 100)), "doc_$i.jpg", admin)
        }
        assertEquals(10, mediaRepo.getPurchaseDocs(purchase.id, admin).size)
        assertEquals(10, mediaRepo.getPurchaseDocCounts()[purchase.id])

        // 11th rejected inside repository
        try {
            mediaRepo.addPurchaseImageBytes(purchase.id, makeJpeg(Color.YELLOW), "doc_11.jpg", admin)
            fail("Expected IllegalStateException for 11th purchase doc")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("10"))
        }

        val logs = dbA.auditLogDao().getAllLogs().first()
        assertTrue(logs.any { it.action.contains("مستند شراء") })
    }

    @Test
    fun `validates PDF magic header and size cap safely`() = runBlocking {
        // Non-PDF rejected
        try {
            mediaRepo.addPurchasePdfBytes(context, purchase.id, "NOT A PDF FILE".toByteArray(), "bad.pdf", admin)
            fail("Expected rejection for non-PDF header")
        } catch (_: IllegalArgumentException) {}

        // Oversized (>15MB) rejected
        val hugePdf = ByteArray((MediaProcessor.MAX_PDF_BYTES + 10).toInt())
        hugePdf[0] = '%'.code.toByte(); hugePdf[1] = 'P'.code.toByte()
        hugePdf[2] = 'D'.code.toByte(); hugePdf[3] = 'F'.code.toByte(); hugePdf[4] = '-'.code.toByte()
        try {
            mediaRepo.addPurchasePdfBytes(context, purchase.id, hugePdf, "huge.pdf", admin)
            fail("Expected rejection for oversized PDF")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("الحد الأقصى"))
        }

        // Valid minimal PDF check (Robolectric may lack native libpdfium; assert header validation works)
        val validHeader = makeMinimalPdfBytes()
        assertTrue(MediaProcessor.hasPdfMagicHeader(validHeader))
    }

    @Test
    fun `voiding purchase preserves attached documents and documents sync across two devices`() = runBlocking {
        val doc = mediaRepo.addPurchaseImageBytes(purchase.id, makeJpeg(Color.BLUE), "supplier_inv.jpg", admin)

        // Void the purchase -> documents MUST remain intact (audit/reference requirement)
        storeRepo.voidPurchase(purchase.id, "خطأ إدخال", admin)
        val docsAfterVoid = mediaRepo.getPurchaseDocs(purchase.id, admin)
        assertEquals(1, docsAfterVoid.size)
        assertEquals(doc.id, docsAfterVoid.first().id)

        // Sync A -> B
        val transport = InMemoryDriveSyncTransport()
        val ksA = SyncKeyStore(context, "ks_c_a_${UUID.randomUUID()}")
        val ksB = SyncKeyStore(context, "ks_c_b_${UUID.randomUUID()}")
        val engineA = SyncEngine(dbA, transport, ksA, deviceIdProvider = { "dev_A" }, deviceNameProvider = { "A" })
        val engineB = SyncEngine(dbB, transport, ksB, deviceIdProvider = { "dev_B" }, deviceNameProvider = { "B" })
        val token = "tok_c"
        val pwd = "PurchaseMedia#2026"
        engineA.createNewStore(token, "st_c", "متجر المشتريات", pwd, admin).getOrThrow()
        engineB.connectToExistingStore(token, pwd).getOrThrow()

        assertTrue(engineA.syncNow(token).isSuccess)
        assertTrue(engineB.syncNow(token).isSuccess)
        assertEquals(1, dbB.mediaDao().getAssetsForOwner(MediaOwnerType.PURCHASE.name, purchase.id).size)

        MediaSyncCoordinator(dbA, storageA, prefsA, transport, ksA).syncMedia(token).getOrThrow()
        prefsB.autoDownloadFullImages = true
        MediaSyncCoordinator(dbB, storageB, prefsB, transport, ksB).syncMedia(token).getOrThrow()
        assertTrue(storageB.hasFull(doc.contentHash))
        assertTrue(storageB.hasThumb(doc.thumbHash))
    }
}
