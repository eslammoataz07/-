package com.example.util

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import androidx.core.content.FileProvider
import com.example.data.model.ReturnEntity
import com.example.data.model.SaleEntity
import com.example.data.model.SaleItemEntity
import com.example.data.model.StoreSettingsEntity
import java.io.File
import java.net.URLEncoder

object ShareHelper {

    const val NOKOPRINT_PACKAGE = "com.nokoprint"

    fun formatPhoneNumberForWhatsApp(phone: String, defaultCountryCode: String): String {
        return PhoneNumberFormatter.formatForWhatsApp(phone, defaultCountryCode).orEmpty()
    }

    fun buildInvoiceWhatsAppMessage(
        sale: SaleEntity,
        items: List<SaleItemEntity>,
        settings: StoreSettingsEntity,
        paymentLines: List<SalePaymentBreakdownItem> = emptyList(),
        returnLines: List<ReturnEntity> = emptyList()
    ): String {
        val itemsSummary = items.joinToString("\n") {
            "- ${it.productName} × ${it.quantity} = ${it.subtotal} ${settings.currencySymbol}"
        }
        val showBreakdown = paymentLines.size > 1 ||
            (paymentLines.isNotEmpty() && sale.paymentMethod == SplitPaymentCalculator.MIXED_PAYMENT_LABEL)
        val paymentBreakdownSection = if (showBreakdown) {
            val linesText = SplitPaymentCalculator.formatPaymentBreakdownForWhatsApp(
                lines = paymentLines,
                remainingAmount = sale.remainingAmount,
                currency = settings.currencySymbol
            )
            "\nتفاصيل الدفع (${sale.paymentMethod}):\n$linesText"
        } else {
            ""
        }
        val returnsSection = if (returnLines.isNotEmpty()) {
            val rLines = returnLines.joinToString("\n") { ret ->
                val reasonText = ret.reason.trim().ifBlank { "غير محدد" }
                "- مرتجع #${InvoiceNumbering.format(ret.returnNumber)}: ${ret.totalAmount} ${settings.currencySymbol} (السبب: $reasonText)"
            }
            "\nالمرتجعات:\n$rLines"
        } else {
            ""
        }

        return """
مرحباً بك من ${settings.storeName}!
تفاصيل فاتورة الشراء رقم: #${InvoiceNumbering.format(sale.invoiceNumber)}
-------------------------
$itemsSummary
-------------------------
المجموع: ${sale.totalAmount} ${settings.currencySymbol}
الخصم: ${sale.discountAmount} ${settings.currencySymbol}
الإجمالي الصافي: ${sale.finalAmount} ${settings.currencySymbol}
المدفوع: ${sale.paidAmount} ${settings.currencySymbol}
المتبقي: ${sale.remainingAmount} ${settings.currencySymbol}$paymentBreakdownSection$returnsSection
-------------------------
${settings.invoiceFooterNotes}
        """.trimIndent()
    }

    fun shareInvoiceViaWhatsApp(
        context: Context,
        sale: SaleEntity,
        items: List<SaleItemEntity>,
        customerPhone: String?,
        settings: StoreSettingsEntity,
        paymentLines: List<SalePaymentBreakdownItem> = emptyList(),
        returnLines: List<ReturnEntity> = emptyList()
    ) {
        val message = buildInvoiceWhatsAppMessage(
            sale = sale,
            items = items,
            settings = settings,
            paymentLines = paymentLines,
            returnLines = returnLines
        )

        WhatsAppLauncher.openChat(
            context = context,
            rawPhone = customerPhone.orEmpty(),
            message = message,
            defaultCountryCode = settings.defaultCountryCode,
            allowEmptyPhone = true
        )
    }

    fun shareText(context: Context, text: String, title: String = "مشاركة") {
        try {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, title)
                putExtra(Intent.EXTRA_TEXT, text)
            }
            val chooser = Intent.createChooser(intent, title).apply {
                if (context !is android.app.Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(chooser)
        } catch (e: Exception) {
            Toast.makeText(context, "تعذر فتح نافذة المشاركة على هذا الجهاز", Toast.LENGTH_SHORT).show()
        }
    }

    fun sharePdfFile(context: Context, file: File, title: String = "مشاركة الفاتورة") {
        shareFile(context, file, "application/pdf", title)
    }

    fun shareImageFile(context: Context, file: File, title: String = "مشاركة صورة الفاتورة") {
        shareFile(context, file, "image/png", title)
    }

    fun shareXlsxFile(context: Context, file: File, title: String = "مشاركة ملف Excel") {
        shareFile(context, file, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", title)
    }

    fun sharePdfToWhatsApp(
        context: Context,
        file: File,
        title: String = "مشاركة الفاتورة",
        recipientPhone: String? = null,
        defaultCountryCode: String = PhoneNumberFormatter.DEFAULT_COUNTRY_CODE
    ) {
        WhatsAppLauncher.shareFile(
            context = context,
            file = file,
            mimeType = "application/pdf",
            title = title,
            recipientPhone = recipientPhone,
            defaultCountryCode = defaultCountryCode
        )
    }

    fun shareImageToWhatsApp(
        context: Context,
        file: File,
        title: String = "مشاركة صورة الفاتورة",
        recipientPhone: String? = null,
        defaultCountryCode: String = PhoneNumberFormatter.DEFAULT_COUNTRY_CODE
    ) {
        WhatsAppLauncher.shareFile(
            context = context,
            file = file,
            mimeType = "image/png",
            title = title,
            recipientPhone = recipientPhone,
            defaultCountryCode = defaultCountryCode
        )
    }

    fun shareXlsxToWhatsApp(
        context: Context,
        file: File,
        title: String = "مشاركة ملف Excel",
        recipientPhone: String? = null,
        defaultCountryCode: String = PhoneNumberFormatter.DEFAULT_COUNTRY_CODE
    ) {
        WhatsAppLauncher.shareFile(
            context = context,
            file = file,
            mimeType = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            title = title,
            recipientPhone = recipientPhone,
            defaultCountryCode = defaultCountryCode
        )
    }

    fun shareFile(context: Context, file: File, mimeType: String, title: String = "مشاركة الملف") {
        try {
            val uri: Uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, title)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(intent, title).apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (context !is android.app.Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(chooser)
        } catch (e: Exception) {
            Toast.makeText(context, "حدث خطأ أثناء مشاركة الملف", Toast.LENGTH_SHORT).show()
        }
    }

    fun isPackageInstalled(context: Context, packageName: String): Boolean {
        if (packageName.isBlank()) return false
        return try {
            context.packageManager.getPackageInfo(packageName.trim(), 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    fun buildPrintAppIntent(
        context: Context,
        file: File,
        mime: String,
        packageName: String? = null,
        title: String = "طباعة الفاتورة"
    ): Intent {
        val uri: Uri = try {
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
        } catch (_: Exception) {
            Uri.fromFile(file)
        }
        return Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, title)
            clipData = ClipData.newRawUri(title, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (!packageName.isNullOrBlank()) {
                setPackage(packageName.trim())
            }
            if (context !is android.app.Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    /**
     * Sends a rendered invoice file (PDF for A-series or PNG for thermal) to an external print app.
     * - When [packageName] is specified (e.g., "com.nokoprint"), verifies that the package is installed
     *   and sends directly with setPackage(packageName). Returns false if not installed.
     * - When [packageName] is null, opens the system chooser with FLAG_GRANT_READ_URI_PERMISSION.
     */
    fun sendToPrintApp(
        context: Context,
        file: File,
        mime: String,
        packageName: String? = null
    ): Boolean {
        return try {
            val cleanPkg = packageName?.trim()?.takeIf { it.isNotEmpty() }
            if (cleanPkg != null && !isPackageInstalled(context, cleanPkg)) {
                return false
            }
            val baseIntent = buildPrintAppIntent(
                context = context,
                file = file,
                mime = mime,
                packageName = cleanPkg,
                title = "طباعة الفاتورة"
            )
            if (cleanPkg != null) {
                context.startActivity(baseIntent)
            } else {
                val chooser = Intent.createChooser(baseIntent, "طباعة عبر تطبيق خارجي").apply {
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    if (context !is android.app.Activity) {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                }
                context.startActivity(chooser)
            }
            true
        } catch (_: android.content.ActivityNotFoundException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    fun openNokoPrintInPlayStore(context: Context): Boolean {
        return try {
            val marketIntent = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("market://details?id=$NOKOPRINT_PACKAGE")
            ).apply {
                if (context !is android.app.Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(marketIntent)
            true
        } catch (_: Exception) {
            try {
                val webIntent = Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://play.google.com/store/apps/details?id=$NOKOPRINT_PACKAGE")
                ).apply {
                    if (context !is android.app.Activity) {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                }
                context.startActivity(webIntent)
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    fun sendToPackage(
        context: Context,
        file: File,
        mimeType: String = "application/octet-stream",
        packageName: String = "com.google.android.apps.docs",
        title: String = "حفظ في Google Drive"
    ): Boolean {
        return try {
            if (!isPackageInstalled(context, packageName)) {
                return false
            }
            val intent = buildPrintAppIntent(
                context = context,
                file = file,
                mime = mimeType,
                packageName = packageName,
                title = title
            )
            context.startActivity(intent)
            true
        } catch (e: android.content.ActivityNotFoundException) {
            false
        } catch (e: Exception) {
            false
        }
    }

    fun shareWaybillPdf(
        context: Context,
        document: com.example.util.invoice.WaybillDocument,
        paper: com.example.util.invoice.PaperSpec = com.example.util.invoice.PaperSpec.A6
    ): File? {
        val pdfFile = com.example.util.invoice.WaybillRenderer.renderToPdfFile(context, document, paper)
        if (pdfFile != null) {
            sharePdfFile(context, pdfFile, "بوليصة شحن #${InvoiceNumbering.format(document.orderNumber)}")
        }
        return pdfFile
    }

    fun shareWaybillImage(
        context: Context,
        document: com.example.util.invoice.WaybillDocument,
        paper: com.example.util.invoice.PaperSpec = com.example.util.invoice.PaperSpec.A6
    ): File? {
        val pngFile = com.example.util.invoice.WaybillRenderer.renderToPngFile(context, document, paper)
        if (pngFile != null) {
            shareImageFile(context, pngFile, "بوليصة شحن #${InvoiceNumbering.format(document.orderNumber)}")
        }
        return pngFile
    }

    fun openWhatsAppChat(
        context: Context,
        phone: String,
        message: String,
        defaultCountryCode: String = PhoneNumberFormatter.DEFAULT_COUNTRY_CODE
    ) {
        WhatsAppLauncher.openChat(
            context = context,
            rawPhone = phone,
            message = message,
            defaultCountryCode = defaultCountryCode,
            allowEmptyPhone = phone.isBlank()
        )
    }
}


