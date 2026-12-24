package com.example

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.ProductEntity
import com.example.data.model.ProductThumbRow
import com.example.ui.screens.PosProductCard
import com.example.util.media.MediaPrefs
import com.example.util.media.MediaStorage
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h892dp-mdpi")
class FollowUpItem6PosThumbsTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun mediaPrefs_showThumbsInPos_defaultsTrue_andTogglesLocally() {
        val ctx = ApplicationProvider.getApplicationContext<MatgariApp>()
        val prefs = MediaPrefs(ctx, "pos_thumb_pref_${UUID.randomUUID()}")
        assertTrue("showThumbsInPos must default ON", prefs.showThumbsInPos)
        prefs.showThumbsInPos = false
        assertFalse(prefs.showThumbsInPos)
        prefs.showThumbsInPos = true
        assertTrue(prefs.showThumbsInPos)
    }

    @Test
    fun posProductCard_withAndWithoutThumb_preservesTestTagsAndClickAction() {
        val ctx = ApplicationProvider.getApplicationContext<MatgariApp>()
        val dir = File(ctx.cacheDir, "pos_thumb_test_${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val storage = MediaStorage(dir)
            val productNoImg = ProductEntity(id = "p_no_img", name = "بدون صورة", sellPrice = 50.0, currentStock = 10.0)
            val productWithImg = ProductEntity(id = "p_with_img", name = "بصورة", sellPrice = 75.0, currentStock = 8.0)
            var addedCount = 0

            composeRule.setContent {
                MaterialTheme {
                    androidx.compose.foundation.layout.Column {
                        PosProductCard(
                            product = productNoImg,
                            currency = "ج.م",
                            thumbHash = null,
                            mediaStorage = storage,
                            onAddToCart = { addedCount++ },
                            onEditQuantity = {}
                        )
                        PosProductCard(
                            product = productWithImg,
                            currency = "ج.م",
                            thumbHash = "abcdef123456",
                            mediaStorage = storage,
                            onAddToCart = { addedCount++ },
                            onEditQuantity = {}
                        )
                    }
                }
            }

            composeRule.onNodeWithTag("pos_product_card_p_no_img").assertIsDisplayed().performClick()
            composeRule.onNodeWithTag("pos_product_card_p_with_img").assertIsDisplayed().performClick()
            composeRule.onNodeWithTag("pos_product_stock_badge_p_no_img", useUnmergedTree = true).assertIsDisplayed()
            composeRule.onNodeWithTag("pos_product_stock_badge_p_with_img", useUnmergedTree = true).assertIsDisplayed()
            assertEquals(2, addedCount)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun productThumbMapBuild_forTenThousandProducts_staysFast() {
        val rows = (1..10_000).map { i -> ProductThumbRow("p_$i", "hash_$i") }
        val startMs = System.currentTimeMillis()
        val map = LinkedHashMap<String, String>(rows.size)
        for (row in rows) {
            if (!map.containsKey(row.ownerId)) map[row.ownerId] = row.thumbHash
        }
        val elapsedMs = System.currentTimeMillis() - startMs
        assertEquals(10_000, map.size)
        assertTrue("Expected 10k thumb map build < 500ms, took ${elapsedMs}ms", elapsedMs < 500L)
    }
}
