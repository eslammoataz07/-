package com.example.util

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import androidx.core.content.FileProvider
import com.example.data.model.SaleEntity
import com.example.data.model.SaleItemEntity
import com.example.data.model.StoreSettingsEntity
import java.io.File
import java.net.URLEncoder

object ShareHelper {

    const val NOKOPRINT_PACKAGE = "com.nokoprint"

    fun formatPhoneNumberForWhatsApp(phone: String, defaultCountryCode: String): String {
        val clean = phone.replace("[^0-9+]".toRegex(), "")
        if (clean.isBlank()) return ""
        if (clean.startsWith("+")) return clean.substring(1)
        if (clean.startsWith("00")) return clean.substring(2)

        val codeClean = defaultCountryCode.replace("[^0-9]".toRegex(), "")
        if (codeClean.isNotBlank()) {
            if (clean.startsWith(codeClean) && clean.length > codeClean.length + 6) {
                return clean
            }
            val withoutLeadingZero = if (clean.startsWith("0")) clean.substring(1) else clean
            return codeClean + withoutLeadingZero
        }
        return clean
    }

    fun shareInvoiceViaWhatsApp(
        context: Context,
        sale: SaleEntity,
        items: List<SaleItemEntity>,
        customerPhone: String?,
        settings: StoreSettingsEntity
    ) {
        val itemsSummary = items.joinToString("\n") {
            "- ${it.productName} × ${it.quantity} = ${it.subtotal} ${settings.currencySymbol}"
        }

        val message = """
مرحباً بك من ${settings.storeName}!
تفاصيل فاتورة الشراء رقم: #${InvoiceNumbering.format(sale.invoiceNumber)}
-------------------------
$itemsSummary
-------------------------
المجموع: ${sale.totalAmount} ${settings.currencySymbol}
الخصم: ${sale.discountAmount} ${settings.currencySymbol}
الإجمالي الصافي: ${sale.finalAmount} ${settings.currencySymbol}
المدفوع: ${sale.paidAmount} ${settings.currencySymbol}
المتبقي: ${sale.remainingAmount} ${settings.currencySymbol}
-------------------------
${settings.invoiceFooterNotes}
        """.trimIndent()

        try {
            val phoneFormatted = if (!customerPhone.isNullOrBlank()) {
                formatPhoneNumberForWhatsApp(customerPhone, settings.defaultCountryCode)
            } else ""

            val url = if (phoneFormatted.isNotBlank()) {
                "https://api.whatsapp.com/send?phone=$phoneFormatted&text=${URLEncoder.encode(message, "UTF-8")}"
            } else {
                "https://api.whatsapp.com/send?text=${URLEncoder.encode(message, "UTF-8")}"
            }
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            context.startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(context, "تعذر فتح واتساب، سيتم استخدام المشاركة العادية", Toast.LENGTH_SHORT).show()
            // Fallback to standard share
            shareText(context, message, "فاتورة رقم #${InvoiceNumbering.format(sale.invoiceNumber)}")
        }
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
        defaultCountryCode: String = "+20"
    ) {
        try {
            val phoneFormatted = if (phone.isNotBlank()) {
                formatPhoneNumberForWhatsApp(phone, defaultCountryCode)
            } else ""
            val url = if (phoneFormatted.isNotBlank()) {
                "https://api.whatsapp.com/send?phone=$phoneFormatted&text=${URLEncoder.encode(message, "UTF-8")}"
            } else {
                "https://api.whatsapp.com/send?text=${URLEncoder.encode(message, "UTF-8")}"
            }
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                if (context !is android.app.Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(context, "تعذر فتح واتساب، سيتم استخدام المشاركة العادية", Toast.LENGTH_SHORT).show()
            shareText(context, message, "رسالة شحن")
        }
    }
}


