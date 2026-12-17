package com.example.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.StoreSettingsEntity
import com.example.util.invoice.InvoiceDocument
import com.example.util.invoice.InvoiceRenderer
import com.example.util.invoice.PaperSpec
import com.example.util.invoice.ShippingCompanyConfig
import com.example.util.invoice.encodeShippingCompaniesJson
import com.example.util.invoice.parseShippingCompaniesJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

data class PrintSettingsDraft(
    val invoicePaperSize: String,
    val invoiceTitle: String,
    val invoicePrefix: String,
    val invoiceHeaderNotes: String,
    val invoiceFooterNotes: String,
    val invoiceTerms: String,
    val showInvoiceTerms: Boolean,
    val showLogo: Boolean,
    val invoiceLogoBase64: String,
    val logoThreshold: Int,
    val invoiceQrMode: String,
    val invoiceQrValue: String,
    val invoiceQrCaption: String,
    val invoiceAccentColor: String,
    val showCashierName: Boolean,
    val showPartyDetails: Boolean,
    val showItemCodes: Boolean,
    val showInvoiceBarcode: Boolean,
    val showReprintLabel: Boolean,
    val printFontScale: String,
    val showStoreAddress: Boolean,
    val showStorePhone: Boolean,
    val showTaxNumber: Boolean,
    val showCommercialReg: Boolean,
    val shippingCompaniesJson: String = StoreSettingsEntity.DEFAULT_SHIPPING_COMPANIES_JSON,
    val waybillPaperSize: String = "A6",
    val waybillShowLogo: Boolean = true,
    val waybillFooterNote: String = "",
    val whatsappShippingTemplate: String = StoreSettingsEntity.DEFAULT_WHATSAPP_SHIPPING_TEMPLATE
) {
    fun applyTo(base: StoreSettingsEntity): StoreSettingsEntity {
        return base.copy(
            invoicePaperSize = invoicePaperSize,
            invoiceTitle = invoiceTitle.trim().ifBlank { "فاتورة" },
            invoicePrefix = invoicePrefix.trim(),
            invoiceHeaderNotes = invoiceHeaderNotes.trim(),
            invoiceFooterNotes = invoiceFooterNotes.trim(),
            invoiceTerms = invoiceTerms.trim(),
            showInvoiceTerms = showInvoiceTerms,
            showLogo = showLogo,
            invoiceLogoBase64 = invoiceLogoBase64,
            logoThreshold = logoThreshold.coerceIn(20, 90),
            invoiceQrMode = invoiceQrMode,
            invoiceQrValue = invoiceQrValue.trim(),
            invoiceQrCaption = invoiceQrCaption.trim(),
            invoiceAccentColor = invoiceAccentColor.trim().ifBlank { "#0B2A5B" },
            showCashierName = showCashierName,
            showPartyDetails = showPartyDetails,
            showItemCodes = showItemCodes,
            showInvoiceBarcode = showInvoiceBarcode,
            showReprintLabel = showReprintLabel,
            printFontScale = printFontScale,
            showStoreAddress = showStoreAddress,
            showStorePhone = showStorePhone,
            showTaxNumber = showTaxNumber,
            showCommercialReg = showCommercialReg,
            shippingCompaniesJson = shippingCompaniesJson,
            waybillPaperSize = waybillPaperSize.ifBlank { "A6" },
            waybillShowLogo = waybillShowLogo,
            waybillFooterNote = waybillFooterNote.trim(),
            whatsappShippingTemplate = whatsappShippingTemplate.trim().ifBlank {
                StoreSettingsEntity.DEFAULT_WHATSAPP_SHIPPING_TEMPLATE
            }
        )
    }

    fun applyDraftValuesTo(base: StoreSettingsEntity): StoreSettingsEntity {
        return base.copy(
            invoicePaperSize = invoicePaperSize,
            invoiceTitle = com.example.util.StoreSettingsValidator.stripDirectionalAndControlChars(invoiceTitle).trim(),
            invoicePrefix = com.example.util.PhoneNumberFormatter.normalizeArabicDigits(
                com.example.util.StoreSettingsValidator.stripDirectionalAndControlChars(invoicePrefix)
            ).trim(),
            invoiceHeaderNotes = invoiceHeaderNotes.trim(),
            invoiceFooterNotes = invoiceFooterNotes.trim(),
            invoiceTerms = invoiceTerms.trim(),
            showInvoiceTerms = showInvoiceTerms,
            showLogo = showLogo,
            invoiceLogoBase64 = invoiceLogoBase64,
            logoThreshold = logoThreshold,
            invoiceQrMode = invoiceQrMode,
            invoiceQrValue = invoiceQrValue.trim(),
            invoiceQrCaption = invoiceQrCaption.trim(),
            invoiceAccentColor = invoiceAccentColor.trim().uppercase(java.util.Locale.ROOT),
            showCashierName = showCashierName,
            showPartyDetails = showPartyDetails,
            showItemCodes = showItemCodes,
            showInvoiceBarcode = showInvoiceBarcode,
            showReprintLabel = showReprintLabel,
            printFontScale = printFontScale,
            showStoreAddress = showStoreAddress,
            showStorePhone = showStorePhone,
            showTaxNumber = showTaxNumber,
            showCommercialReg = showCommercialReg,
            shippingCompaniesJson = shippingCompaniesJson,
            waybillPaperSize = waybillPaperSize,
            waybillShowLogo = waybillShowLogo,
            waybillFooterNote = waybillFooterNote.trim(),
            whatsappShippingTemplate = whatsappShippingTemplate.trim().ifBlank {
                StoreSettingsEntity.DEFAULT_WHATSAPP_SHIPPING_TEMPLATE
            }
        )
    }

    companion object {
        fun fromSettings(s: StoreSettingsEntity): PrintSettingsDraft {
            return PrintSettingsDraft(
                invoicePaperSize = s.invoicePaperSize,
                invoiceTitle = s.invoiceTitle,
                invoicePrefix = s.invoicePrefix,
                invoiceHeaderNotes = s.invoiceHeaderNotes,
                invoiceFooterNotes = s.invoiceFooterNotes,
                invoiceTerms = s.invoiceTerms,
                showInvoiceTerms = s.showInvoiceTerms,
                showLogo = s.showLogo,
                invoiceLogoBase64 = s.invoiceLogoBase64,
                logoThreshold = s.logoThreshold,
                invoiceQrMode = s.invoiceQrMode,
                invoiceQrValue = s.invoiceQrValue,
                invoiceQrCaption = s.invoiceQrCaption,
                invoiceAccentColor = s.invoiceAccentColor,
                showCashierName = s.showCashierName,
                showPartyDetails = s.showPartyDetails,
                showItemCodes = s.showItemCodes,
                showInvoiceBarcode = s.showInvoiceBarcode,
                showReprintLabel = s.showReprintLabel,
                printFontScale = s.printFontScale,
                showStoreAddress = s.showStoreAddress,
                showStorePhone = s.showStorePhone,
                showTaxNumber = s.showTaxNumber,
                showCommercialReg = s.showCommercialReg,
                shippingCompaniesJson = s.shippingCompaniesJson,
                waybillPaperSize = s.waybillPaperSize,
                waybillShowLogo = s.waybillShowLogo,
                waybillFooterNote = s.waybillFooterNote,
                whatsappShippingTemplate = s.whatsappShippingTemplate
            )
        }
    }
}

object LogoImageProcessor {
    private const val MAX_FILE_BYTES = 8L * 1024L * 1024L // 8 MB
    private const val MAX_LOGO_WIDTH = 384

    fun processLogoUri(context: Context, uri: Uri): Result<String> {
        return try {
            val contentResolver = context.contentResolver
            val fileLength = try {
                contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
            } catch (_: Exception) {
                -1L
            }
            if (fileLength > MAX_FILE_BYTES) {
                return Result.failure(IllegalArgumentException("حجم ملف الشعار يتجاوز الحد الأقصى المسموح (8 ميجابايت)"))
            }

            val bytes = contentResolver.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_FILE_BYTES) {
                        return Result.failure(IllegalArgumentException("حجم ملف الشعار يتجاوز الحد الأقصى المسموح (8 ميجابايت)"))
                    }
                    out.write(buffer, 0, read)
                }
                out.toByteArray()
            } ?: return Result.failure(IllegalArgumentException("تعذر قراءة ملف الصورة المختار"))

            encodeLogoBytes(bytes)
        } catch (e: Exception) {
            Result.failure(IllegalArgumentException("ملف الصورة تالف أو غير مدعوم"))
        }
    }

    fun encodeLogoBytes(bytes: ByteArray): Result<String> {
        if (bytes.size > MAX_FILE_BYTES) {
            return Result.failure(IllegalArgumentException("حجم ملف الشعار يتجاوز الحد الأقصى المسموح (8 ميجابايت)"))
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            ?: return Result.failure(IllegalArgumentException("ملف الصورة تالف أو غير صالح"))

        if (decoded.width <= 0 || decoded.height <= 0) {
            return Result.failure(IllegalArgumentException("أبعاد صورة الشعار غير صالحة"))
        }

        val scaled = if (decoded.width > MAX_LOGO_WIDTH) {
            val targetH = ((decoded.height.toFloat() / decoded.width.toFloat()) * MAX_LOGO_WIDTH)
                .roundToInt()
                .coerceAtLeast(1)
            Bitmap.createScaledBitmap(decoded, MAX_LOGO_WIDTH, targetH, true)
        } else {
            decoded
        }

        val pngOut = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.PNG, 100, pngOut)
        val base64 = Base64.encodeToString(pngOut.toByteArray(), Base64.NO_WRAP)
        return Result.success(base64)
    }
}

private val PRESET_ACCENT_COLORS = listOf(
    "#0B2A5B" to Color(0xFF0B2A5B),
    "#1565C0" to Color(0xFF1565C0),
    "#047857" to Color(0xFF047857),
    "#6D28D9" to Color(0xFF6D28D9),
    "#B91C1C" to Color(0xFFB91C1C),
    "#1F2937" to Color(0xFF1F2937)
)

const val SUGGESTED_INVOICE_TERMS =
    "• البضاعة المباعة ترد أو تستبدل خلال 14 يوماً من تاريخ الشراء بشرط وجود أصل الفاتورة وسلامة المنتج والعبوة.\n" +
    "• لا يرد ولا يستبدل ما تم فتحه أو استخدامه إلا في حالة وجود عيب صناعة."

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrintSettingsPageContent(
    baseSettings: StoreSettingsEntity,
    draft: PrintSettingsDraft,
    onDraftChange: (PrintSettingsDraft) -> Unit,
    isWide: Boolean,
    onBack: () -> Unit,
    onShowMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val previewSettings = remember(baseSettings, draft) {
        draft.applyTo(baseSettings)
    }
    var debouncedPreviewBitmap by remember {
        mutableStateOf<Bitmap?>(null)
    }

    LaunchedEffect(previewSettings) {
        val sampleDoc = InvoiceDocument.sampleForPreview(previewSettings)
        val bmp = if (InvoiceRenderer.isRobolectricRuntime()) {
            InvoiceRenderer.renderPreviewBitmap(context, sampleDoc, previewSettings)
        } else {
            if (debouncedPreviewBitmap != null) {
                delay(300)
            }
            withContext(Dispatchers.Default) {
                InvoiceRenderer.renderPreviewBitmap(context, sampleDoc, previewSettings)
            }
        }
        debouncedPreviewBitmap = bmp
    }

    val logoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    LogoImageProcessor.processLogoUri(context, uri)
                }
                res.onSuccess { b64 ->
                    onDraftChange(draft.copy(invoiceLogoBase64 = b64, showLogo = true))
                    onShowMessage("تم رفع الشعار وتجهيزه للطباعة")
                }.onFailure { err ->
                    onShowMessage(err.message ?: "تعذر قراءة الشعار")
                }
            }
        }
    }

    if (isWide) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp)
                .testTag("settings_screen"),
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Column(
                modifier = Modifier
                    .weight(0.58f)
                    .fillMaxHeight()
            ) {
                PrintSettingsFormList(
                    context = context,
                    baseSettings = baseSettings,
                    draft = draft,
                    previewSettings = previewSettings,
                    debouncedPreviewBitmap = null, // Rendered in side pane
                    showInlinePreview = false,
                    onDraftChange = onDraftChange,
                    onBack = onBack,
                    onShowMessage = onShowMessage,
                    onPickLogo = {
                        logoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    }
                )
            }
            Column(
                modifier = Modifier
                    .weight(0.42f)
                    .fillMaxHeight()
            ) {
                InvoiceLivePreviewCard(
                    paperSizeCode = draft.invoicePaperSize,
                    previewBitmap = debouncedPreviewBitmap,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    } else {
        PrintSettingsFormList(
            context = context,
            baseSettings = baseSettings,
            draft = draft,
            previewSettings = previewSettings,
            debouncedPreviewBitmap = debouncedPreviewBitmap,
            showInlinePreview = true,
            onDraftChange = onDraftChange,
            onBack = onBack,
            onShowMessage = onShowMessage,
            onPickLogo = {
                logoPickerLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                )
            },
            modifier = Modifier
                .fillMaxSize()
                .testTag("settings_screen")
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun PrintSettingsFormList(
    context: Context,
    baseSettings: StoreSettingsEntity,
    draft: PrintSettingsDraft,
    previewSettings: StoreSettingsEntity,
    debouncedPreviewBitmap: Bitmap?,
    showInlinePreview: Boolean,
    onDraftChange: (PrintSettingsDraft) -> Unit,
    onBack: () -> Unit,
    onShowMessage: (String) -> Unit,
    onPickLogo: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isThermal = PaperSpec.fromCode(draft.invoicePaperSize).isThermal

    Column(
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        // Back row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_back_row")
                .clickable { onBack() }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع للإعدادات")
            }
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = "إعدادات الطباعة والفواتير",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
            )
        }

        // ز) معاينة حية للفاتورة (في الأعلى في الموبايل)
        if (showInlinePreview) {
            InvoiceLivePreviewCard(
                paperSizeCode = draft.invoicePaperSize,
                previewBitmap = debouncedPreviewBitmap,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 220.dp, max = 340.dp)
            )
        }

        // أ) مقاس الفاتورة
        SectionCard(title = "مقاس الفاتورة", icon = Icons.Default.Description) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PaperSpec.invoiceEntries.forEach { spec ->
                    FilterChip(
                        selected = draft.invoicePaperSize.equals(spec.code, ignoreCase = true),
                        onClick = { onDraftChange(draft.copy(invoicePaperSize = spec.code)) },
                        label = { Text(spec.arabicLabel) },
                        modifier = Modifier.testTag("paper_size_chip_${spec.code}")
                    )
                }
            }
        }

        // أ-2) إعدادات الطابعة والاتصال المباشر (ESC/POS)
        ThermalPrinterSettingsCard(
            previewSettings = previewSettings,
            onShowMessage = onShowMessage
        )

        // ب) الشعار
        SectionCard(title = "شعار المتجر على الفاتورة", icon = Icons.Default.Image) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("إظهار الشعار على الفاتورة", fontWeight = FontWeight.Medium)
                    Switch(
                        checked = draft.showLogo,
                        onCheckedChange = { onDraftChange(draft.copy(showLogo = it)) },
                        modifier = Modifier.testTag("show_logo_switch")
                    )
                }

                val currentLogoBitmap = remember(draft.invoiceLogoBase64) {
                    InvoiceRenderer.decodeLogoBitmap(draft.invoiceLogoBase64)
                }

                if (currentLogoBitmap != null) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = Color.White,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(84.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(8.dp)) {
                            Image(
                                bitmap = currentLogoBitmap.asImageBitmap(),
                                contentDescription = "شعار المتجر",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxHeight()
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onPickLogo,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("upload_logo_button")
                    ) {
                        Icon(Icons.Default.Upload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("رفع الشعار")
                    }
                    if (draft.invoiceLogoBase64.isNotBlank()) {
                        OutlinedButton(
                            onClick = { onDraftChange(draft.copy(invoiceLogoBase64 = "")) },
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                            modifier = Modifier.testTag("remove_logo_button")
                        ) {
                            Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("إزالة")
                        }
                    }
                }

                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "حدة الشعار للطباعة الحرارية",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium)
                        )
                        Text(
                            text = "${draft.logoThreshold}%",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Slider(
                        value = draft.logoThreshold.toFloat(),
                        onValueChange = { onDraftChange(draft.copy(logoThreshold = it.roundToInt().coerceIn(20, 90))) },
                        valueRange = 20f..90f,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("logo_threshold_slider")
                    )
                }
            }

        // ج) بيانات المتجر على الفاتورة + تخصيص الفواتير والطباعة
        val invoiceTitleValidation = remember(draft.invoiceTitle) {
            com.example.util.StoreSettingsValidator.validateInvoiceTitle(draft.invoiceTitle)
        }
        val invoicePrefixValidation = remember(draft.invoicePrefix) {
            com.example.util.StoreSettingsValidator.validateInvoicePrefix(draft.invoicePrefix)
        }
        SectionCard(title = "بيانات المتجر على الفاتورة", icon = Icons.Default.Storefront) {
                OutlinedTextField(
                    value = draft.invoiceTitle,
                    onValueChange = { onDraftChange(draft.copy(invoiceTitle = it)) },
                    label = { Text("عنوان الفاتورة (مثال: فاتورة ضريبية مبسطة)") },
                    isError = !invoiceTitleValidation.isValid,
                    supportingText = {
                        if (!invoiceTitleValidation.isValid) {
                            Text(
                                text = invoiceTitleValidation.errorMessage ?: "عنوان الفاتورة غير صالح",
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.testTag("invoice_title_error")
                            )
                        }
                    },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("invoice_title_input")
                )

                OutlinedTextField(
                    value = draft.invoicePrefix,
                    onValueChange = { onDraftChange(draft.copy(invoicePrefix = it)) },
                    label = { Text("بادئة رقم الفاتورة (مثال: INV-)") },
                    isError = !invoicePrefixValidation.isValid,
                    supportingText = {
                        if (!invoicePrefixValidation.isValid) {
                            Text(
                                text = invoicePrefixValidation.errorMessage ?: "بادئة الفاتورة غير صالحة",
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.testTag("invoice_prefix_error")
                            )
                        }
                    },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("invoice_prefix_input")
                )

                OutlinedTextField(
                    value = draft.invoiceHeaderNotes,
                    onValueChange = { onDraftChange(draft.copy(invoiceHeaderNotes = it)) },
                    label = { Text("ملاحظات أعلى الفاتورة (تحت بيانات المتجر)") },
                    minLines = 2,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("invoice_header_notes_input")
                )

                OutlinedTextField(
                    value = draft.invoiceFooterNotes,
                    onValueChange = { onDraftChange(draft.copy(invoiceFooterNotes = it)) },
                    label = { Text("نص وتذييل الفاتورة (ملاحظات الاسترجاع والترحيب)") },
                    minLines = 2,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("invoice_footer_notes_input")
                )

                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                StoreFieldToggleRow(
                    label = "إظهار العنوان",
                    valuePreview = baseSettings.address.ifBlank { "غير محدد في بيانات المتجر" },
                    checked = draft.showStoreAddress,
                    testTag = "show_store_address_switch",
                    onCheckedChange = { onDraftChange(draft.copy(showStoreAddress = it)) }
                )
                StoreFieldToggleRow(
                    label = "إظهار رقم الهاتف",
                    valuePreview = baseSettings.phone.ifBlank { "غير محدد في بيانات المتجر" },
                    checked = draft.showStorePhone,
                    testTag = "show_store_phone_switch",
                    onCheckedChange = { onDraftChange(draft.copy(showStorePhone = it)) }
                )
                StoreFieldToggleRow(
                    label = "إظهار الرقم الضريبي",
                    valuePreview = baseSettings.taxNumber.ifBlank { "غير محدد في بيانات المتجر" },
                    checked = draft.showTaxNumber,
                    testTag = "show_tax_number_switch",
                    onCheckedChange = { onDraftChange(draft.copy(showTaxNumber = it)) }
                )
                StoreFieldToggleRow(
                    label = "إظهار السجل التجاري",
                    valuePreview = baseSettings.commercialRegistration.ifBlank { "غير محدد في بيانات المتجر" },
                    checked = draft.showCommercialReg,
                    testTag = "show_commercial_reg_switch",
                    onCheckedChange = { onDraftChange(draft.copy(showCommercialReg = it)) }
                )
            }

        // د) رمز الاستجابة السريعة (QR)
        SectionCard(title = "رمز الـ QR على الفاتورة", icon = Icons.Default.QrCode2) {
                val qrModes = listOf(
                    "NONE" to "بدون",
                    "WHATSAPP" to "واتساب المتجر",
                    "LINK" to "رابط",
                    "TEXT" to "نص حر",
                    "INVOICE" to "رقم الفاتورة"
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    qrModes.forEach { (modeKey, modeLabel) ->
                        FilterChip(
                            selected = draft.invoiceQrMode.equals(modeKey, ignoreCase = true),
                            onClick = { onDraftChange(draft.copy(invoiceQrMode = modeKey)) },
                            label = { Text(modeLabel) },
                            modifier = Modifier.testTag("qr_mode_chip_$modeKey")
                        )
                    }
                }

                if (draft.invoiceQrMode == "LINK" || draft.invoiceQrMode == "TEXT") {
                    OutlinedTextField(
                        value = draft.invoiceQrValue,
                        onValueChange = { onDraftChange(draft.copy(invoiceQrValue = it)) },
                        label = {
                            Text(if (draft.invoiceQrMode == "LINK") "الرابط (مثال: https://example.com)" else "النص المراد تضمينه في الـ QR")
                        },
                        singleLine = draft.invoiceQrMode == "LINK",
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("invoice_qr_value_input")
                    )
                }

                if (draft.invoiceQrMode != "NONE") {
                    OutlinedTextField(
                        value = draft.invoiceQrCaption,
                        onValueChange = { onDraftChange(draft.copy(invoiceQrCaption = it)) },
                        label = { Text("عنوان تحت رمز الـ QR") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("invoice_qr_caption_input")
                    )

                    val qrPreviewBitmap = remember(previewSettings) {
                        val sampleDoc = InvoiceDocument.sampleForPreview(previewSettings)
                        val payload = InvoiceRenderer.buildQrPayload(previewSettings, sampleDoc)
                        if (payload != null) {
                            InvoiceRenderer.generateQrBitmap(payload, 180)
                        } else null
                    }

                    if (qrPreviewBitmap != null) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("qr_instant_preview"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = Color.White,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                modifier = Modifier.size(88.dp)
                            ) {
                                Image(
                                    bitmap = qrPreviewBitmap.asImageBitmap(),
                                    contentDescription = "معاينة QR",
                                    modifier = Modifier.padding(6.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text("معاينة فورية للـ QR", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                val samplePayload = InvoiceRenderer.buildQrPayload(
                                    previewSettings,
                                    InvoiceDocument.sampleForPreview(previewSettings)
                                ) ?: ""
                                Text(
                                    text = samplePayload,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    } else if (draft.invoiceQrMode == "WHATSAPP" && baseSettings.whatsapp.isBlank() && baseSettings.phone.isBlank()) {
                        Text(
                            text = "يرجى إدخال رقم واتساب أو هاتف المتجر في بيانات المتجر الأساسية لتوليد رمز واتساب.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }

        // هـ) الشروط والأحكام
        SectionCard(title = "الشروط والأحكام", icon = Icons.Default.Gavel) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("إظهار الشروط والأحكام على الفاتورة", fontWeight = FontWeight.Medium)
                    Switch(
                        checked = draft.showInvoiceTerms,
                        onCheckedChange = { onDraftChange(draft.copy(showInvoiceTerms = it)) },
                        modifier = Modifier.testTag("show_invoice_terms_switch")
                    )
                }

                OutlinedTextField(
                    value = draft.invoiceTerms,
                    onValueChange = { onDraftChange(draft.copy(invoiceTerms = it)) },
                    label = { Text("نص الشروط والأحكام (سياسة الاستبدال والاسترجاع)") },
                    minLines = 3,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("invoice_terms_input")
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    OutlinedButton(
                        onClick = {
                            onDraftChange(
                                draft.copy(
                                    invoiceTerms = SUGGESTED_INVOICE_TERMS,
                                    showInvoiceTerms = true
                                )
                            )
                        },
                        modifier = Modifier.testTag("suggested_terms_button")
                    ) {
                        Icon(Icons.Default.AutoFixHigh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("نص مقترح")
                    }
                }
            }

        // و) خيارات العرض
        SectionCard(title = "خيارات العرض والمظهر", icon = Icons.Default.Tune) {
                SimpleToggleRow(
                    label = "إظهار اسم الكاشير / الموظف",
                    checked = draft.showCashierName,
                    testTag = "show_cashier_name_switch",
                    onCheckedChange = { onDraftChange(draft.copy(showCashierName = it)) }
                )
                SimpleToggleRow(
                    label = "إظهار بيانات العميل / المورد",
                    checked = draft.showPartyDetails,
                    testTag = "show_party_details_switch",
                    onCheckedChange = { onDraftChange(draft.copy(showPartyDetails = it)) }
                )
                SimpleToggleRow(
                    label = "إظهار أكواد الأصناف (SKU)",
                    checked = draft.showItemCodes,
                    testTag = "show_item_codes_switch",
                    onCheckedChange = { onDraftChange(draft.copy(showItemCodes = it)) }
                )
                SimpleToggleRow(
                    label = "إظهار باركود رقم الفاتورة (Code 128)",
                    checked = draft.showInvoiceBarcode,
                    testTag = "show_invoice_barcode_switch",
                    onCheckedChange = { onDraftChange(draft.copy(showInvoiceBarcode = it)) }
                )
                SimpleToggleRow(
                    label = "إظهار علامة «نسخة» عند إعادة الطباعة",
                    checked = draft.showReprintLabel,
                    testTag = "show_reprint_label_switch",
                    onCheckedChange = { onDraftChange(draft.copy(showReprintLabel = it)) }
                )

                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                Text("حجم الخط في الفاتورة:", fontWeight = FontWeight.Medium, fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val scales = listOf(
                        "SMALL" to "صغير",
                        "MEDIUM" to "متوسط",
                        "LARGE" to "كبير"
                    )
                    scales.forEach { (scaleCode, scaleLabel) ->
                        FilterChip(
                            selected = draft.printFontScale.equals(scaleCode, ignoreCase = true),
                            onClick = { onDraftChange(draft.copy(printFontScale = scaleCode)) },
                            label = { Text(scaleLabel) },
                            modifier = Modifier.testTag("print_font_scale_$scaleCode")
                        )
                    }
                }

                // لون الهوية يظهر فقط للمقاسات الورقية A
                if (!isThermal) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Text("لون الهوية (للمقاسات الورقية A4 / A5 / A6):", fontWeight = FontWeight.Medium, fontSize = 13.sp)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        PRESET_ACCENT_COLORS.forEach { (hex, colorObj) ->
                            val isSelected = draft.invoiceAccentColor.equals(hex, ignoreCase = true)
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(colorObj)
                                    .border(
                                        width = if (isSelected) 3.dp else 1.dp,
                                        color = if (isSelected) MaterialTheme.colorScheme.onSurface else Color.LightGray,
                                        shape = CircleShape
                                    )
                                    .clickable { onDraftChange(draft.copy(invoiceAccentColor = hex)) }
                                    .testTag("accent_color_preset_$hex"),
                                contentAlignment = Alignment.Center
                            ) {
                                if (isSelected) {
                                    Icon(
                                        Icons.Default.Check,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }

                    val accentValidation = remember(draft.invoiceAccentColor) {
                        com.example.util.StoreSettingsValidator.validateAccentColor(draft.invoiceAccentColor)
                    }
                    OutlinedTextField(
                        value = draft.invoiceAccentColor,
                        onValueChange = { onDraftChange(draft.copy(invoiceAccentColor = it)) },
                        label = { Text("كود اللون (HEX)") },
                        placeholder = { Text("#0B2A5B") },
                        isError = !accentValidation.isValid,
                        supportingText = {
                            if (!accentValidation.isValid) {
                                Text(
                                    text = accentValidation.errorMessage ?: "كود اللون غير صالح",
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.testTag("invoice_accent_color_error")
                                )
                            }
                        },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("invoice_accent_color_input")
                    )
                }
            }

        // ي) إعدادات البوليصة وشركات الشحن
        WaybillSettingsCard(
            draft = draft,
            onDraftChange = onDraftChange
        )
    }
}

@Composable
private fun WaybillSettingsCard(
    draft: PrintSettingsDraft,
    onDraftChange: (PrintSettingsDraft) -> Unit
) {
    var newCompanyName by remember { mutableStateOf("") }
    var newCompanyTemplate by remember { mutableStateOf("") }
    val companies = remember(draft.shippingCompaniesJson) {
        parseShippingCompaniesJson(draft.shippingCompaniesJson)
    }

    SectionCard(title = "إعدادات البوليصة", icon = Icons.Default.LocalShipping) {
        Text("مقاس البوليصة الافتراضي:", fontWeight = FontWeight.Medium, fontSize = 13.sp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PaperSpec.waybillEntries.forEach { spec ->
                FilterChip(
                    selected = draft.waybillPaperSize.equals(spec.code, ignoreCase = true),
                    onClick = { onDraftChange(draft.copy(waybillPaperSize = spec.code)) },
                    label = { Text(spec.arabicLabel) },
                    modifier = Modifier.testTag("waybill_paper_size_chip_${spec.code}")
                )
            }
        }

        SimpleToggleRow(
            label = "إظهار شعار المتجر على بوليصة الشحن",
            checked = draft.waybillShowLogo,
            testTag = "waybill_show_logo_switch",
            onCheckedChange = { onDraftChange(draft.copy(waybillShowLogo = it)) }
        )

        OutlinedTextField(
            value = draft.waybillFooterNote,
            onValueChange = { onDraftChange(draft.copy(waybillFooterNote = it)) },
            label = { Text("ملاحظة أسفل البوليصة (اختياري)") },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("waybill_footer_note_input")
        )

        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

        Text("شركات الشحن وقوالب روابط التتبع:", fontWeight = FontWeight.Bold, fontSize = 13.sp)
        Text(
            text = "يمكنك استخدام المتغير {tracking} داخل رابط التتبع ليتم استبداله برقم التتبع تلقائياً.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            companies.forEachIndexed { index, company ->
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(company.name, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            if (company.trackingUrlTemplate.isNotBlank()) {
                                Text(
                                    text = company.trackingUrlTemplate,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        if (companies.size > 1) {
                            IconButton(
                                onClick = {
                                    val updated = companies.toMutableList().apply { removeAt(index) }
                                    onDraftChange(
                                        draft.copy(shippingCompaniesJson = encodeShippingCompaniesJson(updated))
                                    )
                                },
                                modifier = Modifier.testTag("delete_shipping_company_${company.name}")
                            ) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = "حذف شركة الشحن",
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = newCompanyName,
                onValueChange = { newCompanyName = it },
                label = { Text("اسم شركة شحن جديدة") },
                singleLine = true,
                modifier = Modifier
                    .weight(1f)
                    .testTag("add_shipping_company_name_input")
            )
            OutlinedTextField(
                value = newCompanyTemplate,
                onValueChange = { newCompanyTemplate = it },
                label = { Text("قالب رابط التتبع ({tracking})") },
                singleLine = true,
                modifier = Modifier
                    .weight(1f)
                    .testTag("add_shipping_company_template_input")
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            OutlinedButton(
                onClick = {
                    val cleanName = newCompanyName.trim()
                    if (cleanName.isNotEmpty()) {
                        val updated = companies.toMutableList()
                        val existingIdx = updated.indexOfFirst { it.name.equals(cleanName, ignoreCase = true) }
                        if (existingIdx >= 0) {
                            updated[existingIdx] = ShippingCompanyConfig(cleanName, newCompanyTemplate.trim())
                        } else {
                            updated.add(ShippingCompanyConfig(cleanName, newCompanyTemplate.trim()))
                        }
                        onDraftChange(draft.copy(shippingCompaniesJson = encodeShippingCompaniesJson(updated)))
                        newCompanyName = ""
                        newCompanyTemplate = ""
                    }
                },
                enabled = newCompanyName.isNotBlank(),
                modifier = Modifier.testTag("add_shipping_company_button")
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("إضافة / تحديث شركة")
            }
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

        OutlinedTextField(
            value = draft.whatsappShippingTemplate,
            onValueChange = { onDraftChange(draft.copy(whatsappShippingTemplate = it)) },
            label = { Text("قالب رسالة واتساب للشحن") },
            minLines = 3,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("whatsapp_shipping_template_input")
        )
        Text(
            text = "المتغيرات المتاحة: {الاسم} ، {رقم_الطلب} ، {الشركة} ، {التتبع} ، {المبلغ} ، {رابط_التتبع} (يُحذف سطر الرابط تلقائياً إذا كان فارغاً).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun InvoiceLivePreviewCard(
    paperSizeCode: String,
    previewBitmap: Bitmap?,
    modifier: Modifier = Modifier
) {
    val spec = PaperSpec.fromCode(paperSizeCode)
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)),
        modifier = modifier.testTag("invoice_live_preview_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Visibility, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "معاينة حية للفاتورة (${spec.arabicLabel})",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                    )
                }
                Text(
                    text = if (spec.isThermal) "تمرير كامل" else "الصفحة الأولى",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .background(Color(0xFFE5E7EB), RoundedCornerShape(10.dp))
                    .padding(8.dp),
                contentAlignment = Alignment.TopCenter
            ) {
                if (previewBitmap == null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(180.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(28.dp))
                    }
                } else if (spec.isThermal) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 260.dp),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        Image(
                            bitmap = previewBitmap.asImageBitmap(),
                            contentDescription = "معاينة فاتورة حرارية",
                            contentScale = ContentScale.FillWidth,
                            modifier = Modifier
                                .widthIn(max = 280.dp)
                                .fillMaxWidth()
                                .testTag("invoice_preview_bitmap")
                        )
                    }
                } else {
                    Image(
                        bitmap = previewBitmap.asImageBitmap(),
                        contentDescription = "معاينة الصفحة الأولى من الفاتورة",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 180.dp, max = 460.dp)
                            .testTag("invoice_preview_bitmap")
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                )
            }
            content()
        }
    }
}

@Composable
private fun StoreFieldToggleRow(
    label: String,
    valuePreview: String,
    checked: Boolean,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium))
            Text(
                text = valuePreview,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag)
        )
    }
}

@Composable
private fun SimpleToggleRow(
    label: String,
    checked: Boolean,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f)
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag)
        )
    }
}
