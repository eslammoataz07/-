package com.example

import android.graphics.RectF
import com.example.util.media.MediaStorage
import com.example.util.media.ProductCatalogPdfGenerator
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ProductCatalogFitCenterTest {

    private lateinit var tempDir: File
    private lateinit var storage: MediaStorage

    @Before
    fun setup() {
        tempDir = Files.createTempDirectory("catalog_fit_center_${UUID.randomUUID()}").toFile()
        storage = MediaStorage(tempDir)
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun calculateFitCenterRect_preservesAspectRatioAndCenters_forLandscapePortraitSquare() {
        val imgRect = RectF(10f, 20f, 210f, 120f) // width=200, height=100

        // Landscape 4:1 (2000x500) -> fills width (200), height=50, centered vertically
        val landscape = ProductCatalogPdfGenerator.calculateFitCenterRect(imgRect, 2000, 500)
        assertEquals(200f, landscape.width(), 0.01f)
        assertEquals(50f, landscape.height(), 0.01f)
        assertEquals(10f, landscape.left, 0.01f)
        assertEquals(45f, landscape.top, 0.01f)
        assertEquals(210f, landscape.right, 0.01f)
        assertEquals(95f, landscape.bottom, 0.01f)

        // Portrait 1:4 (500x2000) -> fills height (100), width=25, centered horizontally
        val portrait = ProductCatalogPdfGenerator.calculateFitCenterRect(imgRect, 500, 2000)
        assertEquals(25f, portrait.width(), 0.01f)
        assertEquals(100f, portrait.height(), 0.01f)
        assertEquals(97.5f, portrait.left, 0.01f)
        assertEquals(20f, portrait.top, 0.01f)
        assertEquals(122.5f, portrait.right, 0.01f)
        assertEquals(120f, portrait.bottom, 0.01f)

        // Square 1:1 (1000x1000) -> fills height (100), width=100, centered horizontally
        val square = ProductCatalogPdfGenerator.calculateFitCenterRect(imgRect, 1000, 1000)
        assertEquals(100f, square.width(), 0.01f)
        assertEquals(100f, square.height(), 0.01f)
        assertEquals(60f, square.left, 0.01f)
        assertEquals(20f, square.top, 0.01f)
        assertEquals(160f, square.right, 0.01f)
        assertEquals(120f, square.bottom, 0.01f)
    }

    @Test
    fun calculateInSampleSize_downsamplesOversizedImagesByPowerOfTwo() {
        val largeSample = ProductCatalogPdfGenerator.calculateInSampleSize(4000, 3000, 400, 300)
        assertEquals(8, largeSample)
        assertTrue(largeSample > 1 && (largeSample and (largeSample - 1)) == 0)

        val smallSample = ProductCatalogPdfGenerator.calculateInSampleSize(100, 100, 400, 300)
        assertEquals(1, smallSample)

        val invalidSample = ProductCatalogPdfGenerator.calculateInSampleSize(0, 0, 400, 300)
        assertEquals(1, invalidSample)
    }

    @Test
    fun resolveCatalogImageFile_prefersOriginalFullThenFallsBackToThumb() {
        val fullBytes = byteArrayOf(1, 2, 3, 4)
        val thumbBytes = byteArrayOf(5, 6, 7)
        val fullHash = MediaStorage.sha256Hex(fullBytes)
        val thumbHash = MediaStorage.sha256Hex(thumbBytes)

        // Neither exists -> null
        assertNull(ProductCatalogPdfGenerator.resolveCatalogImageFile(storage, fullHash, thumbHash))

        // Only thumb exists -> returns thumb file
        val thumbFile = storage.writeThumbBytes(thumbHash, thumbBytes)
        val resolvedThumb = ProductCatalogPdfGenerator.resolveCatalogImageFile(storage, fullHash, thumbHash)
        assertNotNull(resolvedThumb)
        assertEquals(thumbFile.canonicalPath, resolvedThumb!!.canonicalPath)

        // Full exists as well -> prefers original full file over thumb
        val fullFile = storage.writeFullBytes(fullHash, fullBytes)
        val resolvedFull = ProductCatalogPdfGenerator.resolveCatalogImageFile(storage, fullHash, thumbHash)
        assertNotNull(resolvedFull)
        assertEquals(fullFile.canonicalPath, resolvedFull!!.canonicalPath)

        // Legacy fallback: fullHash missing, thumbHash exists in fullDir
        storage.deleteFull(fullHash)
        val thumbAsFull = storage.writeFullBytes(thumbHash, thumbBytes)
        val resolvedFallbackFull = ProductCatalogPdfGenerator.resolveCatalogImageFile(storage, fullHash, thumbHash)
        assertNotNull(resolvedFallbackFull)
        assertEquals(thumbAsFull.canonicalPath, resolvedFallbackFull!!.canonicalPath)
    }
}
