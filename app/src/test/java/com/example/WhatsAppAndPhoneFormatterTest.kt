package com.example

import android.app.Activity
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.net.Uri
import android.widget.CheckBox
import android.widget.LinearLayout
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.SaleEntity
import com.example.data.model.SaleItemEntity
import com.example.data.model.StoreSettingsEntity
import com.example.util.DuplicateGuard
import com.example.util.PhoneNumberFormatter
import com.example.util.ShareHelper
import com.example.util.WhatsAppLauncher
import com.example.util.WhatsAppLauncher.InstalledWhatsAppApps
import com.example.util.WhatsAppLauncher.LaunchDecision
import com.example.util.WhatsAppLauncher.WhatsAppPreference
import com.example.util.invoice.InvoiceRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowToast
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WhatsAppAndPhoneFormatterTest {

    private lateinit var appContext: android.app.Application

    @Before
    fun setUp() {
        appContext = ApplicationProvider.getApplicationContext()
        WhatsAppLauncher.setPreference(appContext, WhatsAppPreference.ASK_EVERY_TIME)
        ShadowToast.reset()
        ShadowAlertDialog.reset()
        resetFileProviderCache()
    }

    private fun resetFileProviderCache() {
        try {
            val field = androidx.core.content.FileProvider::class.java.getDeclaredField("sCache")
            field.isAccessible = true
            (field.get(null) as? MutableMap<*, *>)?.clear()
        } catch (_: Exception) {
            // Ignore if AndroidX internals change
        }
    }

    private fun installPackage(packageName: String) {
        val pm = shadowOf(appContext.packageManager)
        val pkgInfo = PackageInfo().apply {
            this.packageName = packageName
            this.applicationInfo = ApplicationInfo().apply {
                this.packageName = packageName
                this.enabled = true
            }
        }
        pm.installPackage(pkgInfo)
    }

    private fun removePackage(packageName: String) {
        val pm = shadowOf(appContext.packageManager)
        pm.removePackage(packageName)
    }

    // ────────────────────────────────────────────────────────────────────────
    // 1. PhoneNumberFormatter unit tests
    // ────────────────────────────────────────────────────────────────────────

    @Test
    fun `formatForWhatsApp handles all Egyptian local, international, Arabic, Persian, and redundant-zero formats`() {
        val cases = listOf(
            "01012345678",
            "+20 10 1234 5678",
            "00201012345678",
            "201012345678",
            "١٠١٢٣٤٥٦٧٨",
            "٠١٠١٢٣٤٥٦٧٨",
            "۰۱۰۱۲۳۴۵۶۷۸",
            "20 010 1234 5678",
            "+20 010 1234 5678",
            "0020 010 1234 5678",
            "+20 (0)10-1234-5678",
            "  ٠١٠-١٢٣٤-٥٦٧٨  "
        )
        for (raw in cases) {
            assertEquals(
                "Failed for input: '$raw'",
                "201012345678",
                PhoneNumberFormatter.formatForWhatsApp(raw, "+20")
            )
        }
    }

    @Test
    fun `formatForWhatsApp supports country code with or without plus and Arabic digits`() {
        assertEquals("201012345678", PhoneNumberFormatter.formatForWhatsApp("01012345678", "+20"))
        assertEquals("201012345678", PhoneNumberFormatter.formatForWhatsApp("01012345678", "20"))
        assertEquals("201012345678", PhoneNumberFormatter.formatForWhatsApp("01012345678", "٢٠"))
        assertEquals("201012345678", PhoneNumberFormatter.formatForWhatsApp("01012345678", "+٢٠"))
    }

    @Test
    fun `formatForWhatsApp handles Saudi Arabia (+966) and US (+1) country codes`() {
        assertEquals("966512345678", PhoneNumberFormatter.formatForWhatsApp("0512345678", "+966"))
        assertEquals("966512345678", PhoneNumberFormatter.formatForWhatsApp("512345678", "+966"))
        assertEquals("966512345678", PhoneNumberFormatter.formatForWhatsApp("+966 051 234 5678", "+966"))
        assertEquals("966512345678", PhoneNumberFormatter.formatForWhatsApp("966512345678", "+966"))

        assertEquals("14155552671", PhoneNumberFormatter.formatForWhatsApp("4155552671", "+1"))
        assertEquals("14155552671", PhoneNumberFormatter.formatForWhatsApp("(415) 555-2671", "+1"))
        assertEquals("14155552671", PhoneNumberFormatter.formatForWhatsApp("14155552671", "+1"))
        assertEquals("14155552671", PhoneNumberFormatter.formatForWhatsApp("+1 415-555-2671", "+1"))
    }

    @Test
    fun `formatForWhatsApp rejects invalid inputs - blank, short, too long, letters, malformed`() {
        val invalidInputs = listOf(
            "",
            "   ",
            "12345",                  // 20 + 12345 = 7 digits (< 8)
            "+2012345",               // 7 digits (< 8)
            "+2012345678901234",      // 16 digits (> 15)
            "0123456789012345",       // 20 + 15 = 17 digits (> 15)
            "abc12345678",            // letters
            "01012345678x",           // trailing letter
            "tel: 01012345678",       // prefix text
            "010+12345678",           // misplaced plus
            "0000000000",             // all zeros
            "+01012345678"            // international code cannot start with 0
        )
        for (raw in invalidInputs) {
            assertNull(
                "Expected null for invalid input: '$raw'",
                PhoneNumberFormatter.formatForWhatsApp(raw, "+20")
            )
        }

        // Local number with empty/invalid country code must return null, while +international still works
        assertNull(PhoneNumberFormatter.formatForWhatsApp("01012345678", ""))
        assertEquals("201012345678", PhoneNumberFormatter.formatForWhatsApp("+201012345678", ""))
    }

    @Test
    fun `validateCountryCode validates 1 to 3 digits with optional plus and rejects invalid codes`() {
        assertTrue(PhoneNumberFormatter.validateCountryCode("+20").isValid)
        assertEquals("+20", PhoneNumberFormatter.validateCountryCode("20").normalizedWithPlus)
        assertEquals("+20", PhoneNumberFormatter.validateCountryCode("٢٠").normalizedWithPlus)
        assertEquals("+966", PhoneNumberFormatter.validateCountryCode(" +966 ").normalizedWithPlus)
        assertEquals("+1", PhoneNumberFormatter.validateCountryCode("1").normalizedWithPlus)

        assertFalse(PhoneNumberFormatter.validateCountryCode("").isValid)
        assertFalse(PhoneNumberFormatter.validateCountryCode("   ").isValid)
        assertFalse(PhoneNumberFormatter.validateCountryCode("0020").isValid)
        assertFalse(PhoneNumberFormatter.validateCountryCode("+020").isValid)
        assertFalse(PhoneNumberFormatter.validateCountryCode("+1234").isValid)
        assertFalse(PhoneNumberFormatter.validateCountryCode("+2a").isValid)
    }

    @Test
    fun `formatForDisplay produces readable grouped international preview`() {
        assertEquals("+20 10 1234 5678", PhoneNumberFormatter.formatForDisplay("01012345678", "+20"))
        assertEquals("+966 51 234 5678", PhoneNumberFormatter.formatForDisplay("0512345678", "+966"))
        assertEquals("+1 415 555 2671", PhoneNumberFormatter.formatForDisplay("4155552671", "+1"))
        assertNull(PhoneNumberFormatter.formatForDisplay("abc", "+20"))
    }

    @Test
    fun `ShareHelper, DuplicateGuard, and QR payload all share the unified formatter`() {
        val rawArabic = "٠١٠١٢٣٤٥٦٧٨"
        val rawRedundantZero = "+20 010 1234 5678"

        assertEquals("201012345678", ShareHelper.formatPhoneNumberForWhatsApp(rawArabic, "+20"))
        assertEquals("201012345678", ShareHelper.formatPhoneNumberForWhatsApp(rawRedundantZero, "+20"))
        assertEquals("201012345678", DuplicateGuard.normalizePhoneWithCountryCode(rawArabic, "+20"))
        assertEquals("201012345678", DuplicateGuard.normalizePhoneWithCountryCode(rawRedundantZero, "+20"))

        val settings = StoreSettingsEntity(
            whatsapp = rawArabic,
            defaultCountryCode = "+20",
            invoiceQrMode = "WHATSAPP"
        )
        assertEquals("https://wa.me/201012345678", InvoiceRenderer.buildQrPayload(settings, "1"))
    }

    // ────────────────────────────────────────────────────────────────────────
    // 2. WhatsAppLauncher decision matrix (all 12 combinations)
    // ────────────────────────────────────────────────────────────────────────

    @Test
    fun `resolveLaunchDecision covers full 4x3 installed x preference matrix`() {
        val both = InstalledWhatsAppApps(hasWhatsApp = true, hasBusiness = true)
        val waOnly = InstalledWhatsAppApps(hasWhatsApp = true, hasBusiness = false)
        val bizOnly = InstalledWhatsAppApps(hasWhatsApp = false, hasBusiness = true)
        val none = InstalledWhatsAppApps(hasWhatsApp = false, hasBusiness = false)

        // BOTH installed
        assertEquals(LaunchDecision.AskUser, WhatsAppLauncher.resolveLaunchDecision(WhatsAppPreference.ASK_EVERY_TIME, both))
        assertEquals(LaunchDecision.LaunchPackage(WhatsAppLauncher.PACKAGE_WHATSAPP), WhatsAppLauncher.resolveLaunchDecision(WhatsAppPreference.WHATSAPP, both))
        assertEquals(LaunchDecision.LaunchPackage(WhatsAppLauncher.PACKAGE_WHATSAPP_BUSINESS), WhatsAppLauncher.resolveLaunchDecision(WhatsAppPreference.WHATSAPP_BUSINESS, both))

        // WHATSAPP_ONLY installed
        assertEquals(LaunchDecision.LaunchPackage(WhatsAppLauncher.PACKAGE_WHATSAPP), WhatsAppLauncher.resolveLaunchDecision(WhatsAppPreference.ASK_EVERY_TIME, waOnly))
        assertEquals(LaunchDecision.LaunchPackage(WhatsAppLauncher.PACKAGE_WHATSAPP), WhatsAppLauncher.resolveLaunchDecision(WhatsAppPreference.WHATSAPP, waOnly))
        assertEquals(
            LaunchDecision.LaunchPackage(WhatsAppLauncher.PACKAGE_WHATSAPP, WhatsAppLauncher.NOTICE_FALLBACK_TO_WHATSAPP),
            WhatsAppLauncher.resolveLaunchDecision(WhatsAppPreference.WHATSAPP_BUSINESS, waOnly)
        )

        // BUSINESS_ONLY installed
        assertEquals(LaunchDecision.LaunchPackage(WhatsAppLauncher.PACKAGE_WHATSAPP_BUSINESS), WhatsAppLauncher.resolveLaunchDecision(WhatsAppPreference.ASK_EVERY_TIME, bizOnly))
        assertEquals(LaunchDecision.LaunchPackage(WhatsAppLauncher.PACKAGE_WHATSAPP_BUSINESS), WhatsAppLauncher.resolveLaunchDecision(WhatsAppPreference.WHATSAPP_BUSINESS, bizOnly))
        assertEquals(
            LaunchDecision.LaunchPackage(WhatsAppLauncher.PACKAGE_WHATSAPP_BUSINESS, WhatsAppLauncher.NOTICE_FALLBACK_TO_BUSINESS),
            WhatsAppLauncher.resolveLaunchDecision(WhatsAppPreference.WHATSAPP, bizOnly)
        )

        // NONE installed
        assertTrue(WhatsAppLauncher.resolveLaunchDecision(WhatsAppPreference.ASK_EVERY_TIME, none) is LaunchDecision.FallbackUnavailable)
        assertTrue(WhatsAppLauncher.resolveLaunchDecision(WhatsAppPreference.WHATSAPP, none) is LaunchDecision.FallbackUnavailable)
        assertTrue(WhatsAppLauncher.resolveLaunchDecision(WhatsAppPreference.WHATSAPP_BUSINESS, none) is LaunchDecision.FallbackUnavailable)
    }

    // ────────────────────────────────────────────────────────────────────────
    // 3. Robolectric Intent & Chooser verification across screens & flows
    // ────────────────────────────────────────────────────────────────────────

    @Test
    fun `openChat targets preferred WhatsApp or Business package with international phone and encoded text`() {
        installPackage(WhatsAppLauncher.PACKAGE_WHATSAPP)
        installPackage(WhatsAppLauncher.PACKAGE_WHATSAPP_BUSINESS)

        val activity = Robolectric.buildActivity(Activity::class.java).create().get()
        val shadowActivity = shadowOf(activity)

        // Customer flow -> WhatsApp Business preferred
        WhatsAppLauncher.setPreference(activity, WhatsAppPreference.WHATSAPP_BUSINESS)
        val okCustomer = WhatsAppLauncher.openChat(
            context = activity,
            rawPhone = "01012345678",
            defaultCountryCode = "+20"
        )
        assertTrue(okCustomer)
        val custIntent = shadowActivity.nextStartedActivity
        assertNotNull(custIntent)
        assertEquals(Intent.ACTION_VIEW, custIntent.action)
        assertEquals(WhatsAppLauncher.PACKAGE_WHATSAPP_BUSINESS, custIntent.`package`)
        assertEquals("https://api.whatsapp.com/send?phone=201012345678", custIntent.dataString)

        // Supplier flow (+966) -> standard WhatsApp preferred
        WhatsAppLauncher.setPreference(activity, WhatsAppPreference.WHATSAPP)
        val okSupplier = WhatsAppLauncher.openChat(
            context = activity,
            rawPhone = "0512345678",
            defaultCountryCode = "+966"
        )
        assertTrue(okSupplier)
        val suppIntent = shadowActivity.nextStartedActivity
        assertNotNull(suppIntent)
        assertEquals(WhatsAppLauncher.PACKAGE_WHATSAPP, suppIntent.`package`)
        assertEquals("https://api.whatsapp.com/send?phone=966512345678", suppIntent.dataString)

        // Order flow with Arabic message and Arabic digits
        ShareHelper.openWhatsAppChat(
            context = activity,
            phone = "٠١٠١٢٣٤٥٦٧٨",
            message = "مرحباً بك في متجري",
            defaultCountryCode = "+20"
        )
        val orderIntent = shadowActivity.nextStartedActivity
        assertNotNull(orderIntent)
        assertEquals(WhatsAppLauncher.PACKAGE_WHATSAPP, orderIntent.`package`)
        val orderUri = Uri.parse(orderIntent.dataString)
        assertEquals("201012345678", orderUri.getQueryParameter("phone"))
        assertEquals("مرحباً بك في متجري", orderUri.getQueryParameter("text"))

        // Invoice flow via ShareHelper.shareInvoiceViaWhatsApp
        val sale = SaleEntity(
            id = "s1",
            invoiceNumber = 42,
            totalAmount = 200.0,
            discountAmount = 20.0,
            finalAmount = 180.0,
            paidAmount = 180.0,
            remainingAmount = 0.0
        )
        val items = listOf(
            SaleItemEntity(
                saleId = "s1",
                productId = "p1",
                productName = "قميص",
                quantity = 2.0,
                unitPrice = 100.0,
                buyCost = 60.0,
                subtotal = 200.0
            )
        )
        val settings = StoreSettingsEntity(storeName = "متجر النور", defaultCountryCode = "+20", currencySymbol = "ج.م")
        ShareHelper.shareInvoiceViaWhatsApp(activity, sale, items, "01012345678", settings)
        val invIntent = shadowActivity.nextStartedActivity
        assertNotNull(invIntent)
        assertEquals(WhatsAppLauncher.PACKAGE_WHATSAPP, invIntent.`package`)
        val invUri = Uri.parse(invIntent.dataString)
        assertEquals("201012345678", invUri.getQueryParameter("phone"))
        val invText = invUri.getQueryParameter("text").orEmpty()
        assertTrue(invText.contains("متجر النور"))
        assertTrue(invText.contains("قميص"))
    }

    @Test
    fun `openChat falls back to other installed WhatsApp app with notice when preferred is missing`() {
        installPackage(WhatsAppLauncher.PACKAGE_WHATSAPP)
        removePackage(WhatsAppLauncher.PACKAGE_WHATSAPP_BUSINESS)

        val activity = Robolectric.buildActivity(Activity::class.java).create().get()
        val shadowActivity = shadowOf(activity)
        WhatsAppLauncher.setPreference(activity, WhatsAppPreference.WHATSAPP_BUSINESS)

        WhatsAppLauncher.openChat(activity, "01012345678", defaultCountryCode = "+20")

        val intent = shadowActivity.nextStartedActivity
        assertNotNull(intent)
        assertEquals(WhatsAppLauncher.PACKAGE_WHATSAPP, intent.`package`)
        assertEquals(WhatsAppLauncher.NOTICE_FALLBACK_TO_WHATSAPP, ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun `openChat shows chooser dialog with remember-choice persistence when both apps installed and ASK_EVERY_TIME`() {
        installPackage(WhatsAppLauncher.PACKAGE_WHATSAPP)
        installPackage(WhatsAppLauncher.PACKAGE_WHATSAPP_BUSINESS)

        val activity = Robolectric.buildActivity(Activity::class.java).create().get()
        val shadowActivity = shadowOf(activity)
        WhatsAppLauncher.setPreference(activity, WhatsAppPreference.ASK_EVERY_TIME)

        val started = WhatsAppLauncher.openChat(activity, "01012345678", message = "أهلاً", defaultCountryCode = "+20")
        assertTrue(started)
        // Not launched yet while chooser dialog is open
        assertNull(shadowActivity.nextStartedActivity)

        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        assertNotNull("Expected chooser AlertDialog when both apps are installed", dialog)
        val shadowDialog = shadowOf(dialog)
        val container = shadowDialog.view as LinearLayout
        val rememberBox = (0 until container.childCount)
            .map { container.getChildAt(it) }
            .filterIsInstance<CheckBox>()
            .first()
        rememberBox.isChecked = true

        // Choose WhatsApp Business (Neutral button)
        dialog.getButton(DialogInterface.BUTTON_NEUTRAL).performClick()
        org.robolectric.shadows.ShadowLooper.idleMainLooper()

        // Preference persisted AND Business package launched
        assertEquals(WhatsAppPreference.WHATSAPP_BUSINESS, WhatsAppLauncher.getPreference(activity))
        val launched = shadowActivity.nextStartedActivity
        assertNotNull(launched)
        assertEquals(WhatsAppLauncher.PACKAGE_WHATSAPP_BUSINESS, launched.`package`)
        assertEquals("201012345678", Uri.parse(launched.dataString).getQueryParameter("phone"))
    }

    @Test
    fun `openChat chooser does not persist preference when remember checkbox is unchecked`() {
        installPackage(WhatsAppLauncher.PACKAGE_WHATSAPP)
        installPackage(WhatsAppLauncher.PACKAGE_WHATSAPP_BUSINESS)

        val activity = Robolectric.buildActivity(Activity::class.java).create().get()
        val shadowActivity = shadowOf(activity)
        WhatsAppLauncher.setPreference(activity, WhatsAppPreference.ASK_EVERY_TIME)

        WhatsAppLauncher.openChat(activity, "01012345678", defaultCountryCode = "+20")

        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        assertNotNull(dialog)
        // Leave checkbox unchecked and pick standard WhatsApp (Positive button)
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        org.robolectric.shadows.ShadowLooper.idleMainLooper()

        assertEquals(WhatsAppPreference.ASK_EVERY_TIME, WhatsAppLauncher.getPreference(activity))
        val launched = shadowActivity.nextStartedActivity
        assertNotNull(launched)
        assertEquals(WhatsAppLauncher.PACKAGE_WHATSAPP, launched.`package`)
    }

    @Test
    fun `openChat falls back to browser without package when neither WhatsApp app is installed`() {
        removePackage(WhatsAppLauncher.PACKAGE_WHATSAPP)
        removePackage(WhatsAppLauncher.PACKAGE_WHATSAPP_BUSINESS)

        val activity = Robolectric.buildActivity(Activity::class.java).create().get()
        val shadowActivity = shadowOf(activity)

        WhatsAppLauncher.openChat(activity, "01012345678", defaultCountryCode = "+20")

        val intent = shadowActivity.nextStartedActivity
        assertNotNull(intent)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertNull(intent.`package`)
        assertEquals("https://api.whatsapp.com/send?phone=201012345678", intent.dataString)
        assertEquals(WhatsAppLauncher.NOTICE_NEITHER_INSTALLED_BROWSER, ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun `openChat aborts with Arabic error and does NOT launch WhatsApp when phone is invalid`() {
        installPackage(WhatsAppLauncher.PACKAGE_WHATSAPP)
        val activity = Robolectric.buildActivity(Activity::class.java).create().get()
        val shadowActivity = shadowOf(activity)
        var capturedError: String? = null

        val result = WhatsAppLauncher.openChat(
            context = activity,
            rawPhone = "12345",
            defaultCountryCode = "+20",
            onError = { capturedError = it }
        )

        assertFalse(result)
        assertEquals(PhoneNumberFormatter.INVALID_PHONE_MESSAGE_AR, capturedError)
        assertNull("Must not launch any intent for invalid phone", shadowActivity.nextStartedActivity)
    }

    @Test
    fun `shareFile targets chosen WhatsApp package with ACTION_SEND, FileProvider URI, and best-effort jid`() {
        installPackage(WhatsAppLauncher.PACKAGE_WHATSAPP_BUSINESS)
        val activity = Robolectric.buildActivity(Activity::class.java).create().get()
        val shadowActivity = shadowOf(activity)
        WhatsAppLauncher.setPreference(activity, WhatsAppPreference.WHATSAPP_BUSINESS)

        val invoicesDir = File(activity.cacheDir, "invoices").apply { mkdirs() }
        val dummyPdf = File(invoicesDir, "test_invoice.pdf").apply { writeText("PDF") }

        ShareHelper.sharePdfToWhatsApp(
            context = activity,
            file = dummyPdf,
            title = "فاتورة #0001",
            recipientPhone = "01012345678",
            defaultCountryCode = "+20"
        )

        val intent = shadowActivity.nextStartedActivity
        assertNotNull(intent)
        assertEquals(Intent.ACTION_SEND, intent.action)
        assertEquals("application/pdf", intent.type)
        assertEquals(WhatsAppLauncher.PACKAGE_WHATSAPP_BUSINESS, intent.`package`)
        assertEquals("201012345678@s.whatsapp.net", intent.getStringExtra("jid"))
        @Suppress("DEPRECATION")
        assertNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
        assertTrue((intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
    }
}
