package com.example.util

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import java.net.URLEncoder

/**
 * Unified WhatsApp launcher for chats and direct file sharing across the entire app.
 *
 * - Supports choosing between standard WhatsApp (`com.whatsapp`) and WhatsApp Business
 *   (`com.whatsapp.w4b`) via a device-local preference (`SharedPreferences`, NOT synced/backed up).
 * - Formats and validates all phone numbers through [PhoneNumberFormatter].
 * - Gracefully handles missing preferred app (fallback to the other installed app with notice),
 *   neither app installed (browser fallback / system share fallback), and chooser dialog with
 *   "remember my choice" when both apps are installed and preference is [WhatsAppPreference.ASK_EVERY_TIME].
 */
object WhatsAppLauncher {

    const val PACKAGE_WHATSAPP = "com.whatsapp"
    const val PACKAGE_WHATSAPP_BUSINESS = "com.whatsapp.w4b"

    private const val PREFS_NAME = "matgari_whatsapp_prefs"
    private const val KEY_PREFERRED_APP = "preferred_whatsapp_app"

    const val NOTICE_FALLBACK_TO_WHATSAPP = "واتساب للأعمال غير مثبت، تم الفتح عبر واتساب"
    const val NOTICE_FALLBACK_TO_BUSINESS = "واتساب غير مثبت، تم الفتح عبر واتساب للأعمال"
    const val NOTICE_NEITHER_INSTALLED_BROWSER = "تطبيق واتساب غير مثبت على الجهاز، سيتم الفتح عبر المتصفح"
    const val NOTICE_NEITHER_INSTALLED_SHARE = "تطبيق واتساب غير مثبت على الجهاز، سيتم فتح نافذة المشاركة"
    const val DUAL_APPS_NOTE_AR =
        "ملاحظة: النسخ المكررة من التطبيقات (مثل Dual Apps أو Second Space أو ملف العمل) قد لا يمكن استهدافها مباشرة بالاسم؛ وفي هذه الحالة يعود التطبيق لنافذة الاختيار العادية في النظام."

    enum class WhatsAppPreference(val key: String, val labelAr: String) {
        ASK_EVERY_TIME("ask", "اسأل كل مرة"),
        WHATSAPP("whatsapp", "واتساب"),
        WHATSAPP_BUSINESS("whatsapp_business", "واتساب للأعمال (Business)");

        companion object {
            fun fromKey(key: String?): WhatsAppPreference =
                entries.firstOrNull { it.key == key } ?: ASK_EVERY_TIME
        }
    }

    data class InstalledWhatsAppApps(
        val hasWhatsApp: Boolean,
        val hasBusiness: Boolean
    ) {
        val hasAny: Boolean get() = hasWhatsApp || hasBusiness
        val hasBoth: Boolean get() = hasWhatsApp && hasBusiness
    }

    sealed class LaunchDecision {
        data class LaunchPackage(
            val packageName: String,
            val fallbackNoticeAr: String? = null
        ) : LaunchDecision()

        data object AskUser : LaunchDecision()

        data class FallbackUnavailable(
            val noticeAr: String = NOTICE_NEITHER_INSTALLED_BROWSER
        ) : LaunchDecision()
    }

    /**
     * Pure, deterministic decision matrix for choosing which WhatsApp app to launch.
     */
    fun resolveLaunchDecision(
        preference: WhatsAppPreference,
        installed: InstalledWhatsAppApps
    ): LaunchDecision {
        if (!installed.hasAny) {
            return LaunchDecision.FallbackUnavailable(NOTICE_NEITHER_INSTALLED_BROWSER)
        }

        return when (preference) {
            WhatsAppPreference.WHATSAPP -> {
                if (installed.hasWhatsApp) {
                    LaunchDecision.LaunchPackage(PACKAGE_WHATSAPP)
                } else {
                    LaunchDecision.LaunchPackage(
                        packageName = PACKAGE_WHATSAPP_BUSINESS,
                        fallbackNoticeAr = NOTICE_FALLBACK_TO_BUSINESS
                    )
                }
            }
            WhatsAppPreference.WHATSAPP_BUSINESS -> {
                if (installed.hasBusiness) {
                    LaunchDecision.LaunchPackage(PACKAGE_WHATSAPP_BUSINESS)
                } else {
                    LaunchDecision.LaunchPackage(
                        packageName = PACKAGE_WHATSAPP,
                        fallbackNoticeAr = NOTICE_FALLBACK_TO_WHATSAPP
                    )
                }
            }
            WhatsAppPreference.ASK_EVERY_TIME -> {
                when {
                    installed.hasBoth -> LaunchDecision.AskUser
                    installed.hasWhatsApp -> LaunchDecision.LaunchPackage(PACKAGE_WHATSAPP)
                    else -> LaunchDecision.LaunchPackage(PACKAGE_WHATSAPP_BUSINESS)
                }
            }
        }
    }

    fun getPreference(context: Context): WhatsAppPreference {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return WhatsAppPreference.fromKey(prefs.getString(KEY_PREFERRED_APP, WhatsAppPreference.ASK_EVERY_TIME.key))
    }

    fun setPreference(context: Context, preference: WhatsAppPreference) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_PREFERRED_APP, preference.key).apply()
    }

    fun isPackageInstalled(context: Context, packageName: String): Boolean {
        return try {
            val pm = context.packageManager
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, 0)
            }
            info.applicationInfo?.enabled != false
        } catch (_: PackageManager.NameNotFoundException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    fun getInstalledApps(context: Context): InstalledWhatsAppApps {
        return InstalledWhatsAppApps(
            hasWhatsApp = isPackageInstalled(context, PACKAGE_WHATSAPP),
            hasBusiness = isPackageInstalled(context, PACKAGE_WHATSAPP_BUSINESS)
        )
    }

    fun buildChatUrl(formattedPhone: String?, message: String = ""): String {
        val params = mutableListOf<String>()
        if (!formattedPhone.isNullOrBlank()) {
            params += "phone=$formattedPhone"
        }
        if (message.isNotBlank()) {
            params += "text=${URLEncoder.encode(message, "UTF-8")}"
        }
        return if (params.isEmpty()) {
            "https://api.whatsapp.com/send"
        } else {
            "https://api.whatsapp.com/send?${params.joinToString("&")}"
        }
    }

    fun buildChatIntent(
        formattedPhone: String?,
        message: String = "",
        packageName: String? = null
    ): Intent {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(buildChatUrl(formattedPhone, message)))
        if (!packageName.isNullOrBlank()) {
            intent.setPackage(packageName)
        }
        return intent
    }

    /**
     * Builds an ACTION_SEND intent targeting a specific WhatsApp package for file sharing.
     *
     * When [formattedPhone] is valid, attaches the best-effort `jid` extra
     * (`<digits>@s.whatsapp.net`) so WhatsApp attempts to open the customer's chat directly.
     * Note: `jid` is an undocumented WhatsApp extra and is treated strictly as best-effort;
     * callers always fall back to the standard Android share chooser if launching fails.
     */
    fun buildFileShareIntent(
        context: Context,
        file: File,
        mimeType: String,
        title: String,
        formattedPhone: String? = null,
        packageName: String? = null
    ): Intent {
        val uri: Uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        return Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, title)
            putExtra(Intent.EXTRA_TEXT, title)
            clipData = ClipData.newRawUri(title, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (!packageName.isNullOrBlank()) {
                setPackage(packageName)
            }
            if (!formattedPhone.isNullOrBlank()) {
                putExtra("jid", "$formattedPhone@s.whatsapp.net")
            }
        }
    }

    /**
     * Opens a WhatsApp chat (optionally pre-filled with [message]) using the unified
     * [PhoneNumberFormatter] and the user's preferred WhatsApp application.
     *
     * @param allowEmptyPhone If true (e.g. sharing an invoice for a walk-in cash customer),
     *   blank phone numbers open WhatsApp with only the text message so the user can pick a contact.
     *   If false (e.g. Customers/Suppliers/Orders direct chat), blank phones show an error.
     * @return true if a launch or chooser dialog was initiated, false if aborted due to invalid phone.
     */
    fun openChat(
        context: Context,
        rawPhone: String,
        message: String = "",
        defaultCountryCode: String = PhoneNumberFormatter.DEFAULT_COUNTRY_CODE,
        allowEmptyPhone: Boolean = false,
        onError: ((String) -> Unit)? = null
    ): Boolean {
        val trimmedPhone = rawPhone.trim()
        val formattedPhone: String? = if (trimmedPhone.isEmpty()) {
            if (!allowEmptyPhone) {
                val msg = "لا يوجد رقم هاتف مسجل"
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                onError?.invoke(msg)
                return false
            }
            null
        } else {
            val formatted = PhoneNumberFormatter.formatForWhatsApp(trimmedPhone, defaultCountryCode)
            if (formatted == null) {
                val msg = PhoneNumberFormatter.INVALID_PHONE_MESSAGE_AR
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                onError?.invoke(msg)
                return false
            }
            formatted
        }

        val installed = getInstalledApps(context)
        val preference = getPreference(context)
        val decision = resolveLaunchDecision(preference, installed)

        when (decision) {
            is LaunchDecision.LaunchPackage -> {
                decision.fallbackNoticeAr?.let {
                    Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
                }
                launchChatIntentSafely(context, formattedPhone, message, decision.packageName, onError)
            }
            is LaunchDecision.AskUser -> {
                showAppChooserDialog(
                    context = context,
                    onChosen = { chosenPackage ->
                        launchChatIntentSafely(context, formattedPhone, message, chosenPackage, onError)
                    },
                    onNoActivityFallback = {
                        // Non-Activity context fallback: let system handle the HTTPS URL
                        launchChatIntentSafely(context, formattedPhone, message, null, onError)
                    }
                )
            }
            is LaunchDecision.FallbackUnavailable -> {
                Toast.makeText(context, decision.noticeAr, Toast.LENGTH_SHORT).show()
                onError?.invoke(decision.noticeAr)
                launchChatIntentSafely(context, formattedPhone, message, null, onError)
            }
        }
        return true
    }

    /**
     * Shares a file (PDF, image, Excel, etc.) directly to the chosen WhatsApp app,
     * optionally attaching the best-effort `jid` extra when [recipientPhone] is valid.
     * Falls back to [ShareHelper.shareFile] if WhatsApp is not installed or direct launch fails.
     */
    fun shareFile(
        context: Context,
        file: File,
        mimeType: String,
        title: String,
        recipientPhone: String? = null,
        defaultCountryCode: String = PhoneNumberFormatter.DEFAULT_COUNTRY_CODE,
        onMessage: ((String) -> Unit)? = null
    ) {
        val formattedPhone = recipientPhone
            ?.takeIf { it.isNotBlank() }
            ?.let { PhoneNumberFormatter.formatForWhatsApp(it, defaultCountryCode) }

        val installed = getInstalledApps(context)
        val preference = getPreference(context)
        val decision = resolveLaunchDecision(preference, installed)

        when (decision) {
            is LaunchDecision.LaunchPackage -> {
                decision.fallbackNoticeAr?.let {
                    Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
                }
                launchFileShareIntentSafely(context, file, mimeType, title, formattedPhone, decision.packageName)
            }
            is LaunchDecision.AskUser -> {
                showAppChooserDialog(
                    context = context,
                    onChosen = { chosenPackage ->
                        launchFileShareIntentSafely(context, file, mimeType, title, formattedPhone, chosenPackage)
                    },
                    onNoActivityFallback = {
                        ShareHelper.shareFile(context, file, mimeType, title)
                    }
                )
            }
            is LaunchDecision.FallbackUnavailable -> {
                Toast.makeText(context, NOTICE_NEITHER_INSTALLED_SHARE, Toast.LENGTH_SHORT).show()
                onMessage?.invoke(NOTICE_NEITHER_INSTALLED_SHARE)
                ShareHelper.shareFile(context, file, mimeType, title)
            }
        }
    }

    private fun launchChatIntentSafely(
        context: Context,
        formattedPhone: String?,
        message: String,
        packageName: String?,
        onError: ((String) -> Unit)?
    ) {
        try {
            val intent = buildChatIntent(formattedPhone, message, packageName)
            startActivitySafely(context, intent)
        } catch (_: Exception) {
            if (!packageName.isNullOrBlank()) {
                // Retry without setPackage (browser / system chooser)
                try {
                    val browserIntent = buildChatIntent(formattedPhone, message, null)
                    startActivitySafely(context, browserIntent)
                    return
                } catch (_: Exception) {
                    // Fall through to text share
                }
            }
            if (message.isNotBlank()) {
                ShareHelper.shareText(context, message, "مشاركة عبر واتساب")
            } else {
                val msg = "تعذر فتح واتساب على هذا الجهاز"
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                onError?.invoke(msg)
            }
        }
    }

    private fun launchFileShareIntentSafely(
        context: Context,
        file: File,
        mimeType: String,
        title: String,
        formattedPhone: String?,
        packageName: String
    ) {
        try {
            val intent = buildFileShareIntent(
                context = context,
                file = file,
                mimeType = mimeType,
                title = title,
                formattedPhone = formattedPhone,
                packageName = packageName
            )
            startActivitySafely(context, intent)
        } catch (_: Exception) {
            // Best-effort jid or targeted share failed -> retry without jid, then system chooser
            if (!formattedPhone.isNullOrBlank()) {
                try {
                    val retryNoJid = buildFileShareIntent(
                        context = context,
                        file = file,
                        mimeType = mimeType,
                        title = title,
                        formattedPhone = null,
                        packageName = packageName
                    )
                    startActivitySafely(context, retryNoJid)
                    return
                } catch (_: Exception) {
                    // Fall through to standard system share chooser
                }
            }
            ShareHelper.shareFile(context, file, mimeType, title)
        }
    }

    private fun startActivitySafely(context: Context, intent: Intent) {
        if (context !is Activity) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    private fun showAppChooserDialog(
        context: Context,
        onChosen: (String) -> Unit,
        onNoActivityFallback: () -> Unit
    ) {
        val activity = context.findActivityOrNull()
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            onNoActivityFallback()
            return
        }

        val density = activity.resources.displayMetrics.density
        val padH = (20 * density).toInt()
        val padV = (10 * density).toInt()

        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padH, padV, padH, padV)
        }

        val subtitle = TextView(activity).apply {
            text = "اختر تطبيق واتساب الذي تريد الفتح به:"
            setPadding(0, 0, 0, padV)
        }
        val rememberCheckBox = CheckBox(activity).apply {
            text = "تذكّر اختياري"
            isChecked = false
        }
        container.addView(subtitle)
        container.addView(rememberCheckBox)

        AlertDialog.Builder(activity)
            .setTitle("اختيار تطبيق واتساب")
            .setView(container)
            .setPositiveButton(WhatsAppPreference.WHATSAPP.labelAr) { _, _ ->
                if (rememberCheckBox.isChecked) {
                    setPreference(activity, WhatsAppPreference.WHATSAPP)
                }
                onChosen(PACKAGE_WHATSAPP)
            }
            .setNeutralButton(WhatsAppPreference.WHATSAPP_BUSINESS.labelAr) { _, _ ->
                if (rememberCheckBox.isChecked) {
                    setPreference(activity, WhatsAppPreference.WHATSAPP_BUSINESS)
                }
                onChosen(PACKAGE_WHATSAPP_BUSINESS)
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private tailrec fun Context.findActivityOrNull(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivityOrNull()
        else -> null
    }
}
