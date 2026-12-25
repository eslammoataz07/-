package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.security.AuthManager
import com.example.core.security.BiometricCapability
import com.example.core.security.BiometricSettingsManager
import com.example.data.model.StoreSettingsEntity
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import com.example.ui.MainViewModel
import com.example.util.CrashLogEntry
import com.example.util.DisplayRefreshRateHelper
import com.example.util.LocalCrashLogger
import com.example.util.PerfDiagnostics
import com.example.util.WhatsAppLauncher
import com.example.util.applyPreferredRefreshRate
import com.example.util.scan.PosPrefs
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsTopBar(
    settingsPage: SettingsPage,
    onBack: () -> Unit
) {
    TopAppBar(
        title = {
            val titleText = when (settingsPage) {
                SettingsPage.HUB -> "إعدادات المتجر والفواتير"
                SettingsPage.STORE -> "بيانات المتجر الأساسية"
                SettingsPage.PRINT -> "إعدادات الطباعة والفواتير"
                SettingsPage.SECURITY -> "الأمان والخصوصية"
                SettingsPage.DATA -> "إدارة البيانات والنسخ الاحتياطي"
                SettingsPage.CLOUD -> "الحساب والمزامنة"
                SettingsPage.PAIRED_DEVICES -> "الأجهزة المربوطة"
                SettingsPage.CONFLICTS -> "تعارضات المزامنة"
                SettingsPage.MEDIA -> "الوسائط والصور"
            }
            Text(titleText, fontWeight = FontWeight.Bold)
        },
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع")
            }
        }
    )
}

@Composable
internal fun SettingsBottomSaveBar(
    isSaveButtonEnabled: Boolean,
    onSave: () -> Unit
) {
    Surface(tonalElevation = 4.dp, modifier = Modifier.fillMaxWidth()) {
        Box(modifier = Modifier.padding(16.dp)) {
            Button(
                onClick = onSave,
                enabled = isSaveButtonEnabled,
                modifier = Modifier.fillMaxWidth().testTag("save_settings_button")
            ) {
                Icon(Icons.Default.Save, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("حفظ التغييرات")
            }
        }
    }
}

@Composable
internal fun SettingsBackRow(
    title: String,
    onBack: () -> Unit
) {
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
            text = title,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
        )
    }
}

@Composable
internal fun SettingsHubSection(
    hubCards: List<SettingsHubItem>,
    isWide: Boolean
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .testTag("settings_hub")
    ) {
        LazyColumn(
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .fillMaxSize()
                .testTag("settings_screen")
        ) {
            if (isWide) {
                items(hubCards.chunked(2)) { pair ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Box(modifier = Modifier.weight(1f)) {
                            SettingsHubCardView(pair[0])
                        }
                        if (pair.size > 1) {
                            Box(modifier = Modifier.weight(1f)) {
                                SettingsHubCardView(pair[1])
                            }
                        } else {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            } else {
                items(hubCards) { cardItem ->
                    SettingsHubCardView(cardItem)
                }
            }
        }
    }
}

@Composable
internal fun StoreSettingsPageContent(
    viewModel: MainViewModel,
    context: Context,
    form: SettingsFormState,
    permissions: SettingsPermissions,
    security: SettingsSecurityState,
    display: SettingsDisplayState,
    onBack: () -> Unit
) {
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxSize()
            .testTag("settings_screen")
    ) {
        item { SettingsBackRow("بيانات المتجر الأساسية", onBack) }

        if (form.phone.isBlank() || form.whatsapp.isBlank()) {
            item { StoreMissingContactBanner() }
        }
        if (form.concurrentChangedFields.isNotEmpty()) {
            item {
                StoreConcurrentChangesBanner(
                    changedFields = form.concurrentChangedFields,
                    onDismiss = { form.concurrentChangedFields = emptyList() }
                )
            }
        }
        form.settingsSaveError?.let { err ->
            item { StoreSaveErrorBanner(err) }
        }

        item {
            Text(
                "بيانات المتجر الأساسية",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
            )
        }
        item { StoreNameField(form) }
        item { StorePhoneAndWhatsAppRow(form) }
        item { StoreCountryCodeSection(viewModel, form) }
        item { StoreWhatsAppPreferenceCard(context) }
        item { StorePaymentReminderTemplateField(form) }
        item {
            OutlinedTextField(
                value = form.address,
                onValueChange = { form.address = it },
                label = { Text("عنوان المتجر والفرع") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
        }
        item {
            OutlinedTextField(
                value = form.taxNumber,
                onValueChange = { form.taxNumber = it },
                label = { Text("الرقم الضريبي أو السجل التجاري") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
        }

        item {
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            Text("العملة والضرائب", style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
        }
        item { StoreCurrencyAndTaxRow(form) }
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("تطبيق ضريبة القيمة المضافة تلقائياً على المبيعات:")
                Switch(
                    checked = form.showTax,
                    onCheckedChange = { form.showTax = it }
                )
            }
        }
        if (permissions.currentUser == null || permissions.currentUser.role == UserRole.ADMIN.name) {
            item { StoreReservedStockCard(form) }
        }

        item {
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            Text(
                text = "المظهر والأداء",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                modifier = Modifier.testTag("settings_appearance_section_header")
            )
        }
        item { StoreHighRefreshRateCard(context, display) }
        item { StorePerfDiagnosticsCard(viewModel, context, display) }

        if (LocalCrashLogger.canAccessCrashLogs(permissions.currentUser)) {
            item {
                StoreCrashLogCard(
                    viewModel = viewModel,
                    context = context,
                    currentUser = permissions.currentUser,
                    allUsers = security.allUsers,
                    appLockEnabled = security.appLockEnabled,
                    skipScreenReauthAfterUnlock = security.skipScreenReauthAfterUnlock
                )
            }
        }

        item { StorePosCashierCard(context) }
    }
}

@Composable
private fun StoreMissingContactBanner() {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().testTag("missing_contact_info_banner")
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Default.Info,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = "يرجى إدخال رقم الهاتف ورقم الواتساب الخاص بالمتجر ليظهرا للعملاء على الفواتير المطبوعة والمشاركة.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
private fun StoreConcurrentChangesBanner(
    changedFields: List<String>,
    onDismiss: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF7ED)),
        border = BorderStroke(1.dp, Color(0xFFF59E0B)),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("concurrent_settings_changed_banner")
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                Icons.Default.Sync,
                contentDescription = null,
                tint = Color(0xFFD97706)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "تم تحديث بعض الإعدادات من مصدر آخر أثناء التعديل",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    color = Color(0xFF92400E)
                )
                Text(
                    text = "تم الاحتفاظ بتعديلاتك غير المحفوظة. الحقول المحدّثة: ${changedFields.joinToString("، ")}",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF78350F)
                )
            }
            IconButton(onClick = onDismiss) {
                Icon(
                    Icons.Default.Close,
                    contentDescription = "إخفاء التنبيه",
                    tint = Color(0xFF92400E)
                )
            }
        }
    }
}

@Composable
private fun StoreSaveErrorBanner(errorText: String) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth().testTag("settings_save_error_banner")
    ) {
        Text(
            text = errorText,
            color = MaterialTheme.colorScheme.onErrorContainer,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(12.dp)
        )
    }
}

@Composable
private fun StoreNameField(form: SettingsFormState) {
    val validation = form.storeNameValidation
    OutlinedTextField(
        value = form.storeName,
        onValueChange = {
            form.storeName = it
            form.settingsSaveError = null
        },
        label = { Text("اسم المتجر أو المؤسسة *") },
        isError = !validation.isValid,
        supportingText = {
            if (!validation.isValid) {
                Text(
                    text = validation.errorMessage ?: "اسم المتجر غير صالح",
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("store_name_error")
                )
            }
        },
        modifier = Modifier.fillMaxWidth().testTag("store_name_input"),
        singleLine = true
    )
}

@Composable
private fun StorePhoneAndWhatsAppRow(form: SettingsFormState) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = form.phone,
            onValueChange = { form.phone = it },
            label = { Text("رقم الهاتف *") },
            placeholder = { Text("أدخل رقم هاتف المتجر") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
            modifier = Modifier.weight(1f).testTag("store_phone_input"),
            singleLine = true
        )
        OutlinedTextField(
            value = form.whatsapp,
            onValueChange = { form.whatsapp = it },
            label = { Text("رقم الواتساب *") },
            placeholder = { Text("أدخل رقم واتساب المتجر") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
            modifier = Modifier.weight(1f).testTag("store_whatsapp_input"),
            singleLine = true
        )
    }
}

@Composable
private fun StoreCountryCodeSection(
    viewModel: MainViewModel,
    form: SettingsFormState
) {
    val validation = form.countryCodeValidation
    OutlinedTextField(
        value = form.defaultCountryCode,
        onValueChange = { form.defaultCountryCode = it },
        label = { Text("كود الدولة الافتراضي لرقم الهاتف (واتساب) *") },
        placeholder = { Text("مثال: +20 لمصر، +966 للسعودية") },
        isError = !validation.isValid,
        supportingText = {
            if (!validation.isValid) {
                Text(
                    text = validation.errorMessage ?: "كود الدولة غير صالح (مثال: +20)",
                    color = MaterialTheme.colorScheme.error
                )
            } else {
                Text("يُستخدم تلقائياً عند فتح واتساب للعملاء والموردين والطلبات والفواتير (مثال: +20)")
            }
        },
        leadingIcon = { Icon(Icons.Default.Public, contentDescription = null) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
        modifier = Modifier.fillMaxWidth().testTag("default_country_code_input"),
        singleLine = true
    )
    val phoneRecomputeProgress by viewModel.customerPhoneRecomputeProgress.collectAsState()
    phoneRecomputeProgress?.let { (processed, total) ->
        Spacer(Modifier.height(8.dp))
        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f)
            ),
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth().testTag("phone_recompute_progress_card")
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = if (total > 0) {
                        "جاري تحديث فهرس أرقام هواتف العملاء ($processed / $total)..."
                    } else {
                        "جاري تحديث فهرس أرقام هواتف العملاء..."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
                if (total > 0) {
                    LinearProgressIndicator(
                        progress = { (processed.toFloat() / total.toFloat()).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun StoreWhatsAppPreferenceCard(context: Context) {
    var preferredWhatsApp by remember {
        mutableStateOf(WhatsAppLauncher.getPreference(context))
    }
    val installedWhatsApp = remember(context) {
        WhatsAppLauncher.getInstalledApps(context)
    }
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        ),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().testTag("whatsapp_preference_card")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    Icons.Default.Chat,
                    contentDescription = null,
                    tint = Color(0xFF1B5E20)
                )
                Column {
                    Text(
                        text = "تطبيق واتساب المفضّل",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "إعداد خاص بهذا الجهاز فقط (لا يُزامن مع الأجهزة الأخرى)",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (installedWhatsApp.hasWhatsApp) Color(0xFFE8F5E9) else Color(0xFFF5F5F5)
                ) {
                    Text(
                        text = if (installedWhatsApp.hasWhatsApp) "واتساب: مثبّت" else "واتساب: غير مثبّت",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (installedWhatsApp.hasWhatsApp) Color(0xFF1B5E20) else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (installedWhatsApp.hasBusiness) Color(0xFFE8F5E9) else Color(0xFFF5F5F5)
                ) {
                    Text(
                        text = if (installedWhatsApp.hasBusiness) "واتساب للأعمال: مثبّت" else "واتساب للأعمال: غير مثبّت",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (installedWhatsApp.hasBusiness) Color(0xFF1B5E20) else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            WhatsAppLauncher.WhatsAppPreference.entries.forEach { option ->
                val tag = when (option) {
                    WhatsAppLauncher.WhatsAppPreference.ASK_EVERY_TIME -> "whatsapp_pref_ask"
                    WhatsAppLauncher.WhatsAppPreference.WHATSAPP -> "whatsapp_pref_whatsapp"
                    WhatsAppLauncher.WhatsAppPreference.WHATSAPP_BUSINESS -> "whatsapp_pref_business"
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            preferredWhatsApp = option
                            WhatsAppLauncher.setPreference(context, option)
                        }
                        .padding(vertical = 2.dp)
                        .testTag(tag),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(
                        selected = preferredWhatsApp == option,
                        onClick = {
                            preferredWhatsApp = option
                            WhatsAppLauncher.setPreference(context, option)
                        }
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = option.labelAr,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }

            Text(
                text = WhatsAppLauncher.DUAL_APPS_NOTE_AR,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun StorePaymentReminderTemplateField(form: SettingsFormState) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedTextField(
            value = form.paymentReminderTemplate,
            onValueChange = { form.paymentReminderTemplate = it },
            label = { Text("قالب رسالة تذكير الدفع (واتساب)") },
            supportingText = {
                Text("المتغيرات المتاحة: {الاسم}، {المبلغ}، {العملة}، {المتجر}، {أقدم_فاتورة}")
            },
            minLines = 3,
            maxLines = 5,
            modifier = Modifier.fillMaxWidth().testTag("whatsapp_payment_reminder_template_input")
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(
                onClick = {
                    form.paymentReminderTemplate = StoreSettingsEntity.DEFAULT_WHATSAPP_PAYMENT_REMINDER_TEMPLATE
                },
                modifier = Modifier.testTag("reset_payment_reminder_template_btn")
            ) {
                Text("استعادة الافتراضي")
            }
        }
    }
}

@Composable
private fun StoreCurrencyAndTaxRow(form: SettingsFormState) {
    val currencyValidation = form.currencyValidation
    val taxPercentValidation = form.taxPercentValidation
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = form.currencySymbol,
            onValueChange = {
                form.currencySymbol = it
                form.settingsSaveError = null
            },
            label = { Text("رمز العملة الافتراضية *") },
            isError = !currencyValidation.isValid,
            supportingText = {
                if (!currencyValidation.isValid) {
                    Text(
                        text = currencyValidation.errorMessage ?: "رمز العملة غير صالح",
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("currency_symbol_error")
                    )
                }
            },
            modifier = Modifier.weight(1f).testTag("currency_symbol_input"),
            singleLine = true
        )
        OutlinedTextField(
            value = form.defaultTaxPercent,
            onValueChange = {
                form.defaultTaxPercent = it
                form.settingsSaveError = null
            },
            label = { Text("نسبة الضريبة % (0-100)") },
            isError = !taxPercentValidation.isValid,
            supportingText = {
                if (!taxPercentValidation.isValid) {
                    Text(
                        text = taxPercentValidation.errorMessage ?: "نسبة الضريبة غير صالحة",
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("tax_percent_error")
                    )
                }
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.weight(1f).testTag("tax_percent_input"),
            singleLine = true
        )
    }
}

@Composable
private fun StoreReservedStockCard(form: SettingsFormState) {
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text(
                    text = "السماح ببيع المخزون المحجوز للأوردرات",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "عند الإيقاف يُمنع بيع الكميات المحجوزة للأوردرات المفتوحة (جديد/قيد التجهيز/تم الشحن). عند التفعيل يُسمح بالبيع ويُسجّل في سجل التدقيق.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = form.allowSellingReservedStock,
                onCheckedChange = { form.allowSellingReservedStock = it },
                modifier = Modifier.testTag("setting_allow_selling_reserved_stock")
            )
        }
    }
}

@Composable
private fun StoreHighRefreshRateCard(
    context: Context,
    display: SettingsDisplayState
) {
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth().testTag("high_refresh_rate_card")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text(
                    text = "أعلى معدل تحديث للشاشة (أسلس، يستهلك بطارية أكثر)",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(4.dp))
                val currentRateText = (display.currentDisplayMode?.refreshRate?.roundToInt() ?: 60).toString()
                val subtitleText = if (display.isOnly60Hz) {
                    "الشاشة تدعم 60 هرتز فقط"
                } else {
                    val ratesStr = display.supportedRates.joinToString("، ") { "$it هرتز" }
                    "معدل الشاشة الحالي: $currentRateText هرتز — المدعوم: $ratesStr"
                }
                Text(
                    text = subtitleText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = if (display.isOnly60Hz) false else display.highRefreshRate,
                enabled = !display.isOnly60Hz,
                onCheckedChange = { isChecked ->
                    display.onHighRefreshRateChange(isChecked)
                    DisplayRefreshRateHelper.setHighRefreshRateEnabled(context, isChecked)
                    display.activity?.let { applyPreferredRefreshRate(it, isChecked) }
                },
                modifier = Modifier.testTag("high_refresh_rate_switch")
            )
        }
    }
}

@Composable
private fun StorePerfDiagnosticsCard(
    viewModel: MainViewModel,
    context: Context,
    display: SettingsDisplayState
) {
    val perfEnabled by PerfDiagnostics.enabledState.collectAsStateWithLifecycle()
    val perfStatsMap by PerfDiagnostics.statsFlow.collectAsStateWithLifecycle()
    var showPerfReportDialog by remember { mutableStateOf(false) }

    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth().testTag("perf_diagnostics_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = "تشخيص الأداء",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "قياس سلاسة الإطارات والجنك لكل شاشة محلياً (لا يجمع أي بيانات عملاء أو أسعار)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = perfEnabled,
                    onCheckedChange = { isChecked ->
                        PerfDiagnostics.setEnabled(context, isChecked)
                        display.activity?.let { PerfDiagnostics.attachToActivity(it) }
                    },
                    modifier = Modifier.testTag("perf_diagnostics_switch")
                )
            }

            OutlinedButton(
                onClick = { showPerfReportDialog = true },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("perf_diagnostics_report_button")
            ) {
                Icon(Icons.Default.Speed, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("عرض تقرير الأداء")
            }
        }
    }

    if (showPerfReportDialog) {
        StorePerfReportDialog(
            perfStatsMap = perfStatsMap,
            context = context,
            viewModel = viewModel,
            onDismiss = { showPerfReportDialog = false }
        )
    }
}

@Composable
private fun StorePerfReportDialog(
    perfStatsMap: Map<String, com.example.util.ScreenPerfStats>,
    context: Context,
    viewModel: MainViewModel,
    onDismiss: () -> Unit
) {
    val statsList = remember(perfStatsMap) {
        perfStatsMap.values.sortedByDescending { it.totalFrames }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("perf_diagnostics_report_dialog"),
        title = { Text("تقرير تشخيص الأداء", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "الإطارات البطيئة هي التي تستغرق أكثر من 1.5× من زمن الإطار المتوقع للشاشة.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (statsList.isEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "لا توجد قراءات مسجلة حتى الآن. فعّل تشخيص الأداء وتنقل بين الشاشات.",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(6.dp))
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("الشاشة", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold), modifier = Modifier.weight(1.4f))
                        Text("الإطارات", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold), modifier = Modifier.weight(0.9f))
                        Text("البطيئة", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold), modifier = Modifier.weight(1f))
                        Text("المتوسط", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold), modifier = Modifier.weight(0.9f))
                        Text("الأسوأ", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold), modifier = Modifier.weight(0.9f))
                    }
                    statsList.forEach { row ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(row.screenName, style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold), modifier = Modifier.weight(1.4f))
                            Text("${row.totalFrames}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(0.9f))
                            Text(
                                text = String.format(Locale.US, "%d (%.0f%%)", row.slowFrames, row.slowPercent),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (row.slowFrames > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                            Text(String.format(Locale.US, "%.1f ms", row.avgFrameMs), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(0.9f))
                            Text(String.format(Locale.US, "%.1f ms", row.worstFrameMs), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(0.9f))
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            val reportText = PerfDiagnostics.formatReportText()
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            clipboard?.setPrimaryClip(ClipData.newPlainText("تقرير الأداء", reportText))
                            viewModel.showMessage("تم نسخ تقرير الأداء")
                        },
                        modifier = Modifier.weight(1f).testTag("perf_report_copy_button")
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("نسخ التقرير")
                    }
                    Button(
                        onClick = {
                            val reportText = PerfDiagnostics.formatReportText()
                            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, "تقرير تشخيص الأداء — متجري")
                                putExtra(Intent.EXTRA_TEXT, reportText)
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            try {
                                context.startActivity(
                                    Intent.createChooser(sendIntent, "مشاركة تقرير الأداء")
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            } catch (_: Throwable) {
                            }
                        },
                        modifier = Modifier.weight(1f).testTag("perf_report_share_button")
                    ) {
                        Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("مشاركة")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("perf_report_close_button")
            ) { Text("إغلاق") }
        },
        dismissButton = {
            if (statsList.isNotEmpty()) {
                TextButton(
                    onClick = { PerfDiagnostics.resetStats() },
                    modifier = Modifier.testTag("perf_report_reset_button")
                ) { Text("تصفير") }
            }
        }
    )
}

@Composable
internal fun StoreCrashLogCard(
    viewModel: MainViewModel,
    context: Context,
    currentUser: UserEntity?,
    allUsers: List<UserEntity>,
    appLockEnabled: Boolean,
    skipScreenReauthAfterUnlock: Boolean = false
) {
    var crashEntries by remember { mutableStateOf(LocalCrashLogger.getCrashes(context)) }
    var showCrashLogDialog by remember { mutableStateOf(false) }
    var crashLogPinVerified by remember(currentUser?.id, appLockEnabled) {
        mutableStateOf(!appLockEnabled)
    }
    var pendingCrashAction by remember { mutableStateOf<(() -> Unit)?>(null) }

    fun runWithCrashLogAuth(action: () -> Unit) {
        val canSkip = !appLockEnabled ||
            crashLogPinVerified ||
            (skipScreenReauthAfterUnlock && viewModel.isScreenReauthenticated())
        if (canSkip) {
            action()
        } else {
            pendingCrashAction = action
        }
    }

    fun shareCrashLog() {
        try {
            val file = LocalCrashLogger.exportReportToShareFile(context)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "سجل أخطاء تطبيق متجري")
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_TEXT, LocalCrashLogger.formatExportReport(context, crashEntries))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(
                Intent.createChooser(sendIntent, "تصدير ومشاركة سجل الأخطاء")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Throwable) {
            val reportText = LocalCrashLogger.formatExportReport(context, crashEntries)
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            clipboard?.setPrimaryClip(ClipData.newPlainText("سجل أخطاء متجري", reportText))
            viewModel.showMessage("تم نسخ سجل الأخطاء إلى الحافظة")
        }
    }

    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth().testTag("local_crash_log_card")
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = "سجل أخطاء التطبيق المحلي",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "يحفظ آخر 50 خطأ غير معالج أو أخطاء المزامنة والنسخ محلياً فقط بدون أي بيانات مالية أو شخصية",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (crashEntries.isEmpty()) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.errorContainer
                ) {
                    Text(
                        text = "${crashEntries.size} / ${LocalCrashLogger.MAX_ENTRIES}",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = if (crashEntries.isEmpty()) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp).testTag("local_crash_log_count_badge")
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        runWithCrashLogAuth {
                            crashEntries = LocalCrashLogger.getCrashes(context)
                            showCrashLogDialog = true
                        }
                    },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("view_crash_log_button")
                ) {
                    Icon(Icons.Default.BugReport, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("عرض السجل")
                }
                Button(
                    onClick = {
                        runWithCrashLogAuth {
                            crashEntries = LocalCrashLogger.getCrashes(context)
                            shareCrashLog()
                        }
                    },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("export_crash_log_button")
                ) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("تصدير/مشاركة السجل")
                }
            }
        }
    }

    if (pendingCrashAction != null) {
        StoreCrashLogPinDialog(
            currentUser = currentUser,
            allUsers = allUsers,
            onDismiss = { pendingCrashAction = null },
            onVerified = {
                crashLogPinVerified = true
                val action = pendingCrashAction
                pendingCrashAction = null
                action?.invoke()
            }
        )
    }

    if (showCrashLogDialog) {
        StoreCrashLogDialog(
            crashEntries = crashEntries,
            onShare = { shareCrashLog() },
            onClear = {
                LocalCrashLogger.clearCrashes(context)
                crashEntries = emptyList()
                viewModel.showMessage("تم مسح سجل الأخطاء المحلي")
            },
            onDismiss = { showCrashLogDialog = false }
        )
    }
}

@Composable
private fun StoreCrashLogPinDialog(
    currentUser: UserEntity?,
    allUsers: List<UserEntity>,
    onDismiss: () -> Unit,
    onVerified: () -> Unit
) {
    var reauthPinInput by remember { mutableStateOf("") }
    var reauthPinError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("crash_log_pin_reverify_dialog"),
        title = { Text("تأكيد الهوية", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "أدخل الرقم السري (PIN) للمتابعة والوصول إلى سجل الأخطاء المحلي.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = reauthPinInput,
                    onValueChange = {
                        reauthPinInput = it.filter { ch -> ch.isDigit() }.take(12)
                        reauthPinError = null
                    },
                    label = { Text("الرقم السري (PIN)") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    singleLine = true,
                    isError = reauthPinError != null,
                    supportingText = reauthPinError?.let { err -> { Text(err) } },
                    modifier = Modifier.fillMaxWidth().testTag("crash_log_pin_input")
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val ok = LocalCrashLogger.verifyCrashLogReauthPin(
                        enteredPin = reauthPinInput,
                        currentUser = currentUser,
                        allUsers = allUsers
                    )
                    if (ok) onVerified() else reauthPinError = "الرقم السري غير صحيح"
                },
                modifier = Modifier.testTag("crash_log_pin_confirm_button")
            ) { Text("تأكيد") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("إلغاء") }
        }
    )
}

@Composable
private fun StoreCrashLogDialog(
    crashEntries: List<CrashLogEntry>,
    onShare: () -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit
) {
    val crashDateFormat = remember { SimpleDateFormat("yyyy/MM/dd hh:mm:ss a", Locale.US) }
    var expandedCrashId by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("local_crash_log_dialog"),
        title = {
            Text("سجل الأخطاء المحلي (${crashEntries.size})", fontWeight = FontWeight.Bold)
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "يعرض الوقت ونوع الخطأ والشاشة وإصدار التطبيق وتتبع المكدس بعد تنقيته من أي بيانات حساسة.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (crashEntries.isEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "لا توجد أخطاء مسجلة حتى الآن.",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(crashEntries, key = { it.id }) { entry ->
                            val isExpanded = expandedCrashId == entry.id
                            val sourceLabel = if (entry.source == CrashLogEntry.SOURCE_WORKER) "مهمة خلفية" else "خطأ غير معالج"
                            val screenLabel = entry.screenName.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty()
                            val androidLabel = buildString {
                                append("Android ")
                                if (entry.androidRelease.isNotBlank()) append("${entry.androidRelease} ")
                                append("(SDK ${entry.androidSdk})")
                            }
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { expandedCrashId = if (isExpanded) null else entry.id }
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = "${entry.exceptionType.substringAfterLast('.')} • $sourceLabel",
                                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                                        color = MaterialTheme.colorScheme.error
                                    )
                                    Text(
                                        text = "${crashDateFormat.format(Date(entry.timestampMillis))} • v${entry.appVersionName} (${entry.appVersionCode})$screenLabel • $androidLabel",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (entry.message.isNotBlank()) {
                                        Text(
                                            text = entry.message,
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = if (isExpanded) 10 else 2
                                        )
                                    }
                                    if (isExpanded) {
                                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                                        Text(
                                            text = entry.stackTrace,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    } else {
                                        Text(
                                            text = "اضغط لعرض تتبع الخطأ (Stack Trace)",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(
                    onClick = onShare,
                    modifier = Modifier.testTag("crash_log_dialog_export_button")
                ) { Text("تصدير/مشاركة السجل", fontWeight = FontWeight.Bold) }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("crash_log_dialog_close_button")
                ) { Text("إغلاق") }
            }
        },
        dismissButton = {
            if (crashEntries.isNotEmpty()) {
                TextButton(
                    onClick = onClear,
                    modifier = Modifier.testTag("crash_log_dialog_clear_button")
                ) { Text("مسح السجل", color = MaterialTheme.colorScheme.error) }
            }
        }
    )
}

@Composable
private fun StorePosCashierCard(context: Context) {
    val posPrefs by PosPrefs.state.collectAsStateWithLifecycle()
    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
    Text(
        text = "الكاشير",
        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
        modifier = Modifier.testTag("settings_pos_cashier_section_header")
    )
    Spacer(modifier = Modifier.height(8.dp))
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth().testTag("settings_pos_cashier_card")
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            PosSwitchRow(
                label = "تفعيل ماسح الباركود الخارجي (USB / بلوتوث)",
                checked = posPrefs.externalScannerEnabled,
                testTag = "pos_external_scanner_switch",
                onCheckedChange = { PosPrefs.setExternalScannerEnabled(context, it) }
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
            PosSwitchRow(
                label = "صوت التنبيه عند مسح الباركود",
                checked = posPrefs.scannerSoundEnabled,
                testTag = "pos_scanner_sound_switch",
                onCheckedChange = { PosPrefs.setScannerSoundEnabled(context, it) }
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
            PosSwitchRow(
                label = "اهتزاز الجهاز عند مسح الباركود",
                checked = posPrefs.scannerVibrationEnabled,
                testTag = "pos_scanner_vibration_switch",
                onCheckedChange = { PosPrefs.setScannerVibrationEnabled(context, it) }
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
            PosSwitchRow(
                label = "وضع الكاشير المبسّط (أزرار وأرقام كبيرة)",
                checked = posPrefs.cashierModeEnabled,
                testTag = "pos_cashier_mode_switch",
                onCheckedChange = { PosPrefs.setCashierModeEnabled(context, it) }
            )
            Text(
                text = "الماسح الخارجي يجب أن يعمل بوضع لوحة المفاتيح (HID) مع Enter في نهاية الكود",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("pos_external_scanner_hint")
            )
        }
    }
}

@Composable
private fun PosSwitchRow(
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
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface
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
internal fun SecuritySettingsPageContent(
    viewModel: MainViewModel,
    permissions: SettingsPermissions,
    security: SettingsSecurityState,
    dialogs: SettingsDialogState,
    onBack: () -> Unit
) {
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.fillMaxSize().testTag("settings_screen")
    ) {
        item { SettingsBackRow("الأمان والخصوصية", onBack) }
        item {
            Text(
                text = "إعدادات الأمان",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                modifier = Modifier.testTag("settings_security_section_header")
            )
        }
        if (security.appLockEnabled && permissions.currentUser?.role == UserRole.ADMIN.name && !security.hasRecoveryQuestions) {
            item { SecurityMissingRecoveryBanner(onClick = { dialogs.showUpdateRecoveryDialog = true }) }
        }
        item { SecurityAppLockCard(viewModel, permissions, security, dialogs) }
        item { SecurityBiometricCard(viewModel, permissions, security, dialogs) }
        item { SecurityQuickLoginCard(viewModel, permissions, security, dialogs) }
    }
}

@Composable
private fun SecurityMissingRecoveryBanner(onClick: () -> Unit) {
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFFFFFBEB)),
        border = BorderStroke(1.dp, Color(0xFFD97706)),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .testTag("settings_missing_recovery_banner")
    ) {
        Row(
            modifier = Modifier.padding(12.dp).fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                Icon(Icons.Default.WarningAmber, contentDescription = null, tint = Color(0xFFD97706))
                Spacer(modifier = Modifier.width(8.dp))
                Column {
                    Text(
                        text = "تنبيه: لم يتم ضبط أسئلة استرداد لحساب المدير",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                        color = Color(0xFF92400E)
                    )
                    Text(
                        text = "اضغط هنا لضبط أسئلة الاسترداد حتى تتمكن من استعادة حسابك إذا نسيت كلمة المرور.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFB45309)
                    )
                }
            }
            Icon(Icons.Default.ChevronLeft, contentDescription = null, tint = Color(0xFFD97706))
        }
    }
}

@Composable
internal fun SecurityAppLockCard(
    viewModel: MainViewModel,
    permissions: SettingsPermissions,
    security: SettingsSecurityState,
    dialogs: SettingsDialogState
) {
    val canEditSettings = permissions.canEditSettings
    val isAdmin = permissions.currentUser?.role == UserRole.ADMIN.name
    val appLockEnabled = security.appLockEnabled
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth().testTag("settings_security_card")
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (canEditSettings) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Icon(
                            imageVector = if (appLockEnabled) Icons.Default.Lock else Icons.Default.LockOpen,
                            contentDescription = null,
                            tint = if (appLockEnabled) MaterialTheme.colorScheme.primary else Color(0xFFD97706)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column {
                            Text("حماية التطبيق بكلمة مرور", fontWeight = FontWeight.Bold)
                            Text(
                                text = if (appLockEnabled) "مفعّلة — يُطلب الرقم السري عند فتح التطبيق أو قفله"
                                else "غير مفعّلة — يفتح التطبيق مباشرة بدون كلمة مرور",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    if (!appLockEnabled) {
                        Button(
                            onClick = { dialogs.showEnableAppLockDialog = true },
                            modifier = Modifier.testTag("settings_enable_app_lock_btn")
                        ) { Text("تفعيل كلمة المرور") }
                    } else {
                        OutlinedButton(
                            onClick = { dialogs.showDisableAppLockDialog = true },
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                            modifier = Modifier.testTag("settings_disable_app_lock_btn")
                        ) { Text("إيقاف كلمة المرور") }
                    }
                }
            }

            if (appLockEnabled || !canEditSettings) {
                if (canEditSettings && appLockEnabled) {
                    HorizontalDivider()
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { dialogs.showChangeOwnPinDialog = true },
                        enabled = appLockEnabled,
                        modifier = Modifier.weight(1f).testTag("settings_change_pin_btn")
                    ) {
                        Icon(Icons.Default.Password, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("تغيير كلمة المرور")
                    }
                    if (canEditSettings && permissions.currentUser?.role == UserRole.ADMIN.name) {
                        OutlinedButton(
                            onClick = { dialogs.showUpdateRecoveryDialog = true },
                            modifier = Modifier.weight(1f).testTag("settings_recovery_questions_btn")
                        ) {
                            Icon(Icons.Default.HelpOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("أسئلة الاسترداد")
                        }
                    }
                }

                if (canEditSettings && appLockEnabled) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.VerifiedUser, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("إعادة التحقق للشاشات الحساسة:", style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold))
                        }
                        Text(
                            text = if (security.skipScreenReauthAfterUnlock) "معطّل (الدخول المباشر مفعّل)"
                            else "مفعّل (مهلة ${AuthManager.REAUTH_WINDOW_MINUTES} دقائق)",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (security.skipScreenReauthAfterUnlock) MaterialTheme.colorScheme.onSurfaceVariant
                            else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.testTag("settings_reauth_info_text")
                        )
                    }
                }

                if (appLockEnabled) {
                    HorizontalDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_skip_screen_reauth_row"),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                text = "عدم طلب كلمة المرور أو البصمة مرة أخرى بعد فتح التطبيق",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "يكفي التحقق عند فتح التطبيق، ثم تدخل الشاشات الحساسة مباشرة",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = security.skipScreenReauthAfterUnlock,
                            enabled = isAdmin,
                            onCheckedChange = { wantEnabled ->
                                if (!isAdmin) return@Switch
                                if (wantEnabled) {
                                    dialogs.showEnableSkipScreenReauthDialog = true
                                } else {
                                    viewModel.disableSkipScreenReauth()
                                }
                            },
                            modifier = Modifier.testTag("settings_skip_screen_reauth_switch")
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SecurityBiometricCard(
    viewModel: MainViewModel,
    permissions: SettingsPermissions,
    security: SettingsSecurityState,
    dialogs: SettingsDialogState
) {
    val statusText = when (security.biometricCapability) {
        BiometricCapability.STRONG_AVAILABLE -> "بصمة"
        BiometricCapability.WEAK_ONLY -> "وجه"
        BiometricCapability.NONE_ENROLLED -> "غير متاح (لا توجد بصمة مسجلة)"
        BiometricCapability.UNAVAILABLE -> "غير متاح"
    }
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth().testTag("settings_biometric_card")
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Fingerprint, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("حالة المصادقة الحيوية على الجهاز:", fontWeight = FontWeight.Bold)
                }
                Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp).testTag("settings_biometric_status")
                    )
                }
            }

            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = BiometricSettingsManager.SHARED_BIOMETRIC_WARNING,
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(10.dp).testTag("settings_biometric_shared_warning")
                )
            }

            if (security.biometricCapability == BiometricCapability.WEAK_ONLY) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = BiometricSettingsManager.WEAK_BIOMETRIC_WARNING,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.padding(10.dp).testTag("settings_biometric_weak_warning")
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("تفعيل الدخول بالبصمة", fontWeight = FontWeight.Bold)
                    Text(
                        if (security.appLockEnabled) "إيقافه يعطّل الدخول بالبصمة لجميع المستخدمين ويحذف مفتاح البصمة"
                        else "يتطلب تفعيل كلمة المرور أولاً قبل تفعيل الدخول بالبصمة",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = security.globalBiometricEnabled && security.appLockEnabled,
                    enabled = security.appLockEnabled,
                    onCheckedChange = { enabled ->
                        if (security.appLockEnabled) {
                            viewModel.biometricSettings.setGlobalBiometricEnabled(enabled)
                        }
                    },
                    modifier = Modifier.testTag("settings_global_biometric_switch")
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("عرض البصمة تلقائيًا عند فتح التطبيق", fontWeight = FontWeight.Bold)
                    Text(
                        "طلب البصمة تلقائياً عند فتح شاشة القفل للمستخدم المفعّلة له البصمة",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = security.autoPromptBiometric && security.appLockEnabled,
                    enabled = security.globalBiometricEnabled && security.appLockEnabled,
                    onCheckedChange = { viewModel.biometricSettings.setAutoPromptOnLaunch(it) },
                    modifier = Modifier.testTag("settings_auto_prompt_biometric_switch")
                )
            }

            if (permissions.canEditSettings) {
                HorizontalDivider()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("السماح بالوجه للمدير والصلاحيات الحساسة", fontWeight = FontWeight.Bold)
                        Text(
                            BiometricSettingsManager.WEAK_PRIVILEGED_WARNING,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    Switch(
                        checked = security.allowWeakForPrivileged && security.appLockEnabled,
                        enabled = security.appLockEnabled && permissions.currentUser?.role == UserRole.ADMIN.name,
                        onCheckedChange = { wantEnabled ->
                            if (wantEnabled) {
                                dialogs.showAllowWeakPrivilegedDialog = true
                            } else {
                                viewModel.setAllowWeakAuthForPrivileged(false)
                            }
                        },
                        modifier = Modifier.testTag("settings_allow_weak_privileged_switch")
                    )
                }
            }
        }
    }
}

@Composable
private fun SecurityQuickLoginCard(
    viewModel: MainViewModel,
    permissions: SettingsPermissions,
    security: SettingsSecurityState,
    dialogs: SettingsDialogState
) {
    val activeUsersList = remember(security.allUsers, permissions.currentUser, permissions.canEditSettings) {
        if (!permissions.canEditSettings) {
            listOfNotNull(permissions.currentUser)
        } else {
            val list = security.allUsers.filter { it.isActive }
            if (list.isNotEmpty()) list else listOfNotNull(permissions.currentUser)
        }
    }
    val deviceBioMethodLabel = when (security.biometricCapability) {
        BiometricCapability.STRONG_AVAILABLE -> "بصمة قوية"
        BiometricCapability.WEAK_ONLY -> "الجهاز لا يحتوي بصمة، سيُستخدم الوجه"
        BiometricCapability.NONE_ENROLLED -> "غير مسجل على الجهاز"
        BiometricCapability.UNAVAILABLE -> "غير مدعوم على الجهاز"
    }

    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth().testTag("settings_quick_login_methods_card")
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.GridOn, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(modifier = Modifier.width(8.dp))
                Column {
                    Text("طرق الدخول السريع والنقش (بديل عن الـ PIN)", fontWeight = FontWeight.Bold)
                    Text(
                        text = deviceBioMethodLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.testTag("settings_device_biometric_method_label")
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("إظهار مسار الرسم", fontWeight = FontWeight.Bold)
                    Text(
                        "إظهار الخط المتصل والنقاط المختارة أثناء رسم النقش",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = security.showPatternPath,
                    onCheckedChange = { viewModel.biometricSettings.setShowPatternPath(it) },
                    modifier = Modifier.testTag("settings_show_pattern_path_switch")
                )
            }

            HorizontalDivider()
            Text(
                text = "النقش (بديل عن الـ PIN) وطرق الدخول لكل مستخدم:",
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold)
            )

            activeUsersList.forEach { u ->
                SecurityQuickLoginUserRow(
                    user = u,
                    viewModel = viewModel,
                    security = security,
                    onSetupPattern = { isChange ->
                        dialogs.patternSetupTargetUser = u
                        dialogs.patternSetupIsChange = isChange
                    },
                    onRemovePattern = { dialogs.patternRemoveTargetUser = u }
                )
            }
        }
    }
}

@Composable
private fun SecurityQuickLoginUserRow(
    user: UserEntity,
    viewModel: MainViewModel,
    security: SettingsSecurityState,
    onSetupPattern: (Boolean) -> Unit,
    onRemovePattern: () -> Unit
) {
    val hasPattern = security.patternEnabledUserIds.contains(user.id) &&
        viewModel.biometricSettings.hasPatternForUser(user.id)
    val hasBio = security.enabledBiometricUserIds.contains(user.id) &&
        viewModel.biometricSettings.canUserAuthenticateWithBiometric(user, security.biometricCapability)
    val bioStatusForUser = when {
        !security.appLockEnabled || !security.globalBiometricEnabled -> "معطّل"
        security.biometricCapability == BiometricCapability.WEAK_ONLY &&
            !viewModel.biometricSettings.isUserEligibleForWeakBiometric(user) ->
            "محجوب أمنياً (الوجه)"
        hasBio && security.biometricCapability == BiometricCapability.WEAK_ONLY ->
            "مفعّل (الوجه - الجهاز لا يحتوي بصمة، سيُستخدم الوجه)"
        hasBio -> "مفعّل (بصمة)"
        else -> "غير مفعّل"
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
        modifier = Modifier.fillMaxWidth().testTag("quick_login_user_row_${user.id}")
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${user.fullName} (${UserRole.getArabicNameFor(user.role)})",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold)
                )
                Text(
                    text = if (hasPattern) "النقش: مفعّل" else "النقش: غير مفعّل",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = if (hasPattern) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = "• رمز PIN: متاح دائماً  |  • البصمة/الوجه: $bioStatusForUser",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!hasPattern) {
                    OutlinedButton(
                        onClick = { onSetupPattern(false) },
                        enabled = security.appLockEnabled && !user.mustChangePin,
                        modifier = Modifier.testTag("pattern_enable_btn_${user.id}")
                    ) {
                        Icon(Icons.Default.GridOn, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("تفعيل النقش")
                    }
                } else {
                    OutlinedButton(
                        onClick = { onSetupPattern(true) },
                        enabled = security.appLockEnabled && !user.mustChangePin,
                        modifier = Modifier.testTag("pattern_change_btn_${user.id}")
                    ) {
                        Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("تغيير النقش")
                    }
                    OutlinedButton(
                        onClick = onRemovePattern,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.testTag("pattern_disable_btn_${user.id}")
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("إلغاء النقش")
                    }
                }
            }
        }
    }
}

@Composable
internal fun DataSettingsPageContent(
    permissions: SettingsPermissions,
    onBack: () -> Unit,
    onNavigateToBackup: () -> Unit,
    onRequestReset: () -> Unit
) {
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.fillMaxSize().testTag("settings_screen")
    ) {
        item { SettingsBackRow("إدارة البيانات والنسخ الاحتياطي", onBack) }
        item {
            Text(
                text = "إدارة البيانات والنسخ الاحتياطي",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.primary
            )
        }
        if (permissions.canBackup) {
            item {
                Card(
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth().testTag("settings_backup_section_card")
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Backup,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(24.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "النسخ الاحتياطي واستعادة البيانات",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Text(
                            text = "احفظ بياناتك في ملف أو استعد نسخة سابقة عند تغيير هاتفك لضمان عدم ضياع أي مبيعات أو فواتير أو أرصدة.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(
                            onClick = onNavigateToBackup,
                            modifier = Modifier.fillMaxWidth().testTag("go_to_backup_button")
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("فتح شاشة النسخ الاحتياطي", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
        if (permissions.canWipe) {
            item {
                Card(
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.25f)),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(24.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "تصفير بيانات البرنامج",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        Text(
                            text = "حذف كافة المنتجات، العملاء، الموردين، الفواتير، وحركات المخزون والبيانات التشغيلية للبدء بحساب نظيف تماماً، مع الحفاظ الكامل على حساب المدير وإعدادات التطبيق.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(
                            onClick = onRequestReset,
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                            modifier = Modifier.fillMaxWidth().testTag("reset_operational_data_button")
                        ) {
                            Icon(Icons.Default.DeleteSweep, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("تصفير بيانات البرنامج", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
            item {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(20.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "تحذير: تصفير البيانات يحذف العمليات وحركات المخزون نهائياً ولا يمكن التراجع عنه.",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun SettingsHubCardView(item: SettingsHubItem) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (item.secondaryTag != null) Modifier.testTag(item.secondaryTag) else Modifier)
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .testTag(item.testTag)
                .clickable { item.onClick() },
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
            ),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
        ) {
            Row(
                modifier = Modifier
                    .padding(horizontal = 10.dp, vertical = 7.dp)
                    .fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = item.tint.copy(alpha = 0.12f),
                        modifier = Modifier.size(34.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(item.icon, contentDescription = null, tint = item.tint, modifier = Modifier.size(18.dp))
                        }
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            item.title,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1
                        )
                        Text(
                            item.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                }
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = null,
                    modifier = Modifier.rotate(180f),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
