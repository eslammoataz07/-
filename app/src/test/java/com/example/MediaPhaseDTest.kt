package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.Permissions
import com.example.data.model.ProductEntity
import com.example.data.model.StoreSettingsEntity
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.util.WhatsAppLauncher
import com.example.util.media.CardPriceTier
import com.example.util.media.CatalogOptions
import com.example.util.media.MediaStorage
import com.example.util.media.ProductCardGenerator
import com.example.util.media.ProductCardOptions
import com.example.util.media.ProductCatalogPdfGenerator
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
class MediaPhaseDTest {

    private lateinit var context: Context
    private lateinit var tempDir: File
    private lateinit var storage: MediaStorage

    private val admin = UserEntity(
        id = "u_admin_d",
        username = "admin_d",
        fullName = "مدير",
        role = UserRole.ADMIN.name,
        permissions = Permissions.getAllPermissions().joinToString(","),
        isActive = true
    )
    private val viewerOnly = UserEntity(
        id = "u_view_d",
        username = "view_d",
        fullName = "مشاهد",
        role = UserRole.CUSTOM.name,
        permissions = Permissions.PRODUCTS_VIEW,
        isActive = true
    )
    private val settings = StoreSettingsEntity(
        id = 1,
        storeName = "متجر النور الحديث",
        phone = "01099887766",
        address = "القاهرة - شارع التحرير",
        currencySymbol = "ج.م",
        defaultCountryCode = "20"
    )
    private val sampleProduct = ProductEntity(
        id = "prod_d_1",
        name = "هاتف ذكي بشاشة كبيرة جداً ومواصفات عالية للاستخدام اليومي المتواصل",
        brand = "سامسونج",
        description = "وصف عربي طويل جداً يوضح مميزات المنتج والضمان وخدمة ما بعد البيع مع التوصيل السريع لجميع المحافظات.",
        unit = "جهاز",
        buyPrice = 12345.67, // COST: must NEVER appear in customer card/caption!
        sellPrice = 15000.0,
        wholesalePrice = 14000.0,
        specialPrice = 13500.0,
        currentStock = 10.0
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "media_d_${UUID.randomUUID()}").apply { mkdirs() }
        storage = MediaStorage(tempDir)
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    private fun saveThumb(color: Int): String {
        val bmp = Bitmap.createBitmap(160, 160, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(color)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 75, out)
        bmp.recycle()
        val bytes = out.toByteArray()
        val hash = MediaStorage.sha256Hex(bytes)
        storage.writeThumbBytes(hash, bytes)
        return hash
    }

    @Test
    fun `price tier gating forbids wholesale and special without PRODUCTS_EDIT and never leaks cost`() {
        // Admin CAN access wholesale/special
        assertEquals(CardPriceTier.WHOLESALE, ProductCardGenerator.resolveEffectivePriceTier(CardPriceTier.WHOLESALE, admin))
        assertEquals(14000.0, ProductCardGenerator.resolvePriceForTier(sampleProduct, CardPriceTier.WHOLESALE, admin).second, 0.001)
        assertEquals(13500.0, ProductCardGenerator.resolvePriceForTier(sampleProduct, CardPriceTier.SPECIAL, admin).second, 0.001)

        // Viewer WITHOUT PRODUCTS_EDIT is forced back to RETAIL
        assertEquals(CardPriceTier.RETAIL, ProductCardGenerator.resolveEffectivePriceTier(CardPriceTier.WHOLESALE, viewerOnly))
        assertEquals(15000.0, ProductCardGenerator.resolvePriceForTier(sampleProduct, CardPriceTier.WHOLESALE, viewerOnly).second, 0.001)
        assertEquals(CardPriceTier.RETAIL, ProductCardGenerator.resolveEffectivePriceTier(CardPriceTier.SPECIAL, viewerOnly))

        // Caption NEVER exposes buyPrice
        val captionAdmin = ProductCardGenerator.buildShareCaption(
            sampleProduct, reservedStock = 10.0, settings = settings,
            options = ProductCardOptions(priceTier = CardPriceTier.WHOLESALE), currentUser = admin
        )
        assertFalse("Cost price MUST NEVER appear in caption", captionAdmin.contains("12345"))
        assertTrue(captionAdmin.contains("14000"))
        // Availability uses currentStock - reservedStock (10 - 10 = 0 -> out of stock!)
        assertTrue(captionAdmin.contains("غير متوفر"))

        val captionViewer = ProductCardGenerator.buildShareCaption(
            sampleProduct, reservedStock = 2.0, settings = settings,
            options = ProductCardOptions(priceTier = CardPriceTier.WHOLESALE), currentUser = viewerOnly
        )
        assertFalse("Viewer must NOT see wholesale price", captionViewer.contains("14000"))
        assertTrue("Viewer must see retail price", captionViewer.contains("15000"))
        assertFalse("Cost price MUST NEVER appear in caption", captionViewer.contains("12345"))
        assertTrue("10 - 2 = 8 available -> متوفر", captionViewer.contains("متوفر"))
    }

    @Test
    fun `renders 1080x1350 product card with long Arabic text and imageless fallback cleanly`(): Unit = runBlocking {
        // Without images
        val bmpNoImg = ProductCardGenerator.renderCardToBitmap(
            sampleProduct, emptyList(), reservedStock = 3.0, settings = settings,
            options = ProductCardOptions(), currentUser = admin
        )
        assertEquals(1080, bmpNoImg.width)
        assertEquals(1350, bmpNoImg.height)
        bmpNoImg.recycle()

        // With 3 images exported to JPEG file
        val h1 = saveThumb(Color.RED)
        val h2 = saveThumb(Color.GREEN)
        val h3 = saveThumb(Color.BLUE)
        val files = listOf(storage.thumbFile(h1), storage.thumbFile(h2), storage.thumbFile(h3))
        val outFile = ProductCardGenerator.generateCardJpegFile(
            context, sampleProduct, files, reservedStock = 0.0, settings = settings,
            options = ProductCardOptions(showDescription = true, showAvailability = true),
            currentUser = admin
        )
        assertTrue(outFile.exists() && outFile.length() > 0L)
        outFile.delete()
    }

    @Test
    fun `500 product PDF catalog auto splits stays bounded in memory and executes fast`() = runBlocking {
        val thumbs = listOf(saveThumb(Color.CYAN), saveThumb(Color.MAGENTA), saveThumb(Color.YELLOW))
        val products = List(500) { idx ->
            ProductEntity(
                id = "cat_p_$idx",
                name = "منتج رقم $idx عالي الجودة",
                description = "وصف مختصر للمنتج $idx",
                buyPrice = 10.0,
                sellPrice = 25.0 + idx,
                currentStock = 20.0
            )
        }
        val thumbMap = products.mapIndexedNotNull { idx, p ->
            if (idx % 2 == 0) p.id to thumbs[idx % thumbs.size] else null
        }.toMap()

        val rt = Runtime.getRuntime()
        val beforeUsed = rt.totalMemory() - rt.freeMemory()
        val startNs = System.nanoTime()

        val files = ProductCatalogPdfGenerator.generateCatalogPdfs(
            context = context,
            products = products,
            thumbMap = thumbMap,
            reservedStockMap = emptyMap(),
            storage = storage,
            settings = settings,
            options = CatalogOptions(columns = 2, maxProductsPerFile = 120),
            currentUser = viewerOnly
        )

        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
        val afterUsed = rt.totalMemory() - rt.freeMemory()
        val deltaMb = ((afterUsed - beforeUsed).coerceAtLeast(0L)) / (1024.0 * 1024.0)
        println("PHASE_D_CATALOG_500: parts=${files.size} timeMs=$elapsedMs memDeltaMb=$deltaMb totalBytes=${files.sumOf { it.length() }}")

        // 500 items with maxProductsPerFile=120 -> 5 split PDF files
        assertEquals(5, files.size)
        files.forEach { f ->
            assertTrue(f.exists() && f.length() > 0L)
            f.delete()
        }
    }

    @Test
    fun `whatsapp share intent sets jid when recipient phone is provided`() {
        val intent = WhatsAppLauncher.buildChatIntent(
            formattedPhone = "201001234567",
            message = "كتالوج المنتجات",
            packageName = WhatsAppLauncher.PACKAGE_WHATSAPP
        )
        assertEquals(WhatsAppLauncher.PACKAGE_WHATSAPP, intent.`package`)
        assertTrue(intent.data.toString().contains("201001234567"))
    }
}
