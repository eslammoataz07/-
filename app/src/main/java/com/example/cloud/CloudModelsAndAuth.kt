package com.example.cloud

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.example.data.model.Permissions
import com.example.data.model.UserEntity
import com.example.util.SecurityUtils
import java.security.MessageDigest

/**
 * دور الجهاز داخل المتجر السحابي الواحد: أساسي (PRIMARY) أو ثانوي (SECONDARY).
 */
enum class CloudDeviceRole(val labelAr: String) {
    PRIMARY("أساسي"),
    SECONDARY("ثانوي");

    companion object {
        fun fromString(value: String?): CloudDeviceRole? =
            entries.find { it.name.equals(value, ignoreCase = true) }
    }
}


/**
 * مستند stores/{uid}/meta/store
 */
data class CloudStoreMeta(
    val storeId: String,
    val name: String,
    val createdAt: Long,
    val schemaVersion: Int = 1,
    val primaryDeviceId: String,
    val primaryDeviceName: String,
    val requiresAppLock: Boolean = true,
    val bootstrapCompleted: Boolean = false
)

/**
 * مستند stores/{uid}/devices/{deviceId}
 */
data class CloudDevice(
    val deviceId: String,
    val name: String,
    val role: CloudDeviceRole,
    val active: Boolean,
    val appVersion: String,
    val createdAt: Long,
    val lastSeenAt: Long
)

enum class CloudRequirementType {
    APP_LOCK_ENABLED,
    NO_DEFAULT_OR_PENDING_PIN,
    CAN_EDIT_SETTINGS
}

data class CloudSyncRequirement(
    val type: CloudRequirementType,
    val titleAr: String,
    val descriptionAr: String,
    val satisfied: Boolean,
    val actionLabelAr: String? = null
)

data class CloudSyncEligibility(
    val isEligible: Boolean,
    val requirements: List<CloudSyncRequirement>
) {
    val missingRequirements: List<CloudSyncRequirement>
        get() = requirements.filter { !it.satisfied }
}

/**
 * دالة نقية لفحص شروط تفعيل الربط السحابي محلياً قبل أي اتصال بالسحابة:
 * 1) حماية التطبيق (قفل المستخدمين بـ PIN أو بصمة) مفعّلة.
 * 2) لا يوجد أي مستخدم نشط ما زال بكلمة المرور الافتراضية (1234) أو مطلوب منه تغيير PIN (mustChangePin).
 * 3) المستخدم الحالي يملك صلاحية تعديل الإعدادات (canEditSettings / SETTINGS_EDIT).
 */
fun canEnableCloudSync(
    appLockEnabled: Boolean,
    users: List<UserEntity>,
    currentUser: UserEntity?
): CloudSyncEligibility {
    val activeUsers = users.filter { it.isActive }
    val hasDefaultOrPendingPin = activeUsers.any { user ->
        user.mustChangePin ||
            user.pinCode == "1234" ||
            (user.pinHash.isNotBlank() && SecurityUtils.verifyPin("1234", user.pinSalt, user.pinHash)) ||
            (appLockEnabled && user.pinHash.isBlank() && user.pinCode.isBlank())
    }
    val hasEditSettingsPermission = currentUser?.hasPermission(Permissions.SETTINGS_EDIT) == true

    val requirements = listOf(
        CloudSyncRequirement(
            type = CloudRequirementType.APP_LOCK_ENABLED,
            titleAr = "تفعيل حماية التطبيق (قفل المستخدمين)",
            descriptionAr = "يجب تفعيل قفل التطبيق برمز PIN أو البصمة قبل ربط المتجر بالسحابة.",
            satisfied = appLockEnabled,
            actionLabelAr = if (appLockEnabled) null else "تفعيل حماية التطبيق"
        ),
        CloudSyncRequirement(
            type = CloudRequirementType.NO_DEFAULT_OR_PENDING_PIN,
            titleAr = "تغيير كلمات المرور الافتراضية",
            descriptionAr = "لا يجوز وجود مستخدم نشط برمز PIN افتراضي (1234) أو بحاجة لتغيير الرمز.",
            satisfied = !hasDefaultOrPendingPin,
            actionLabelAr = if (!hasDefaultOrPendingPin) null else "مراجعة المستخدمين"
        ),
        CloudSyncRequirement(
            type = CloudRequirementType.CAN_EDIT_SETTINGS,
            titleAr = "صلاحية تعديل إعدادات المتجر",
            descriptionAr = "يجب أن يكون المستخدم الحالي مديراً أو يملك صلاحية تعديل الإعدادات.",
            satisfied = hasEditSettingsPermission,
            actionLabelAr = null
        )
    )

    return CloudSyncEligibility(
        isEligible = requirements.all { it.satisfied },
        requirements = requirements
    )
}

data class CloudAuthErrorTranslation(
    val code: String,
    val messageAr: String
)

data class CloudDiagnosticsInfo(
    val packageName: String,
    val sha1: String,
    val sha256: String,
    val firebaseConfigured: Boolean,
    val webClientIdPresent: Boolean,
    val firestoreDatabaseId: String,
    val deviceId: String,
    val deviceName: String,
    val lastErrorCode: String?,
    val lastErrorArabic: String?
)

/**
 * دالة نقية لترجمة رموز ورسائل أخطاء تسجيل الدخول والربط السحابي إلى تفسير عربي واضح.
 */
fun translateAuthError(errorCodeOrMessage: String?): CloudAuthErrorTranslation {
    val raw = errorCodeOrMessage?.trim().orEmpty()
    val upper = raw.uppercase()

    return when {
        upper.contains("DEVELOPER_ERROR") ||
            upper == "10" ||
            (Regex("\\b10\\b").containsMatchIn(upper) && (upper.contains("STATUS") || upper.contains("CODE") || upper.contains("SIGN") || upper.contains("API"))) ||
            upper.contains("SHA-1") ||
            upper.contains("SHA1") -> CloudAuthErrorTranslation(
            code = "DEVELOPER_ERROR (10)",
            messageAr = "خطأ في إعداد البصمة أو معرف العميل (DEVELOPER_ERROR 10): تأكد من إضافة بصمتي SHA-1 و SHA-256 لنفس اسم الحزمة داخل Firebase ثم تنزيل ملف google-services.json المحدّث وإعادة بناء التطبيق."
        )

        upper.contains("CANCEL") ||
            upper.contains("CANCELED") ||
            upper.contains("CANCELLED") ||
            upper.contains("USER_CANCELED") ||
            upper == "16" -> CloudAuthErrorTranslation(
            code = "CANCELLED",
            messageAr = "تم إلغاء تسجيل الدخول من قِبل المستخدم."
        )

        upper.contains("NETWORK") ||
            upper.contains("UNAVAILABLE") ||
            upper.contains("UNKNOWNHOST") ||
            upper.contains("TIMEOUT") ||
            upper.contains("OFFLINE") ||
            upper == "7" -> CloudAuthErrorTranslation(
            code = "NETWORK_ERROR",
            messageAr = "تعذر الاتصال بالإنترنت. تحقق من اتصال الشبكة وحاول مرة أخرى."
        )

        upper.contains("NO_CREDENTIAL") ||
            upper.contains("NOCREDENTIAL") ||
            upper.contains("NO GOOGLE ACCOUNT") ||
            upper.contains("NO CREDENTIALS AVAILABLE") -> CloudAuthErrorTranslation(
            code = "NO_GOOGLE_ACCOUNT",
            messageAr = "لا يوجد حساب Google مسجّل على هذا الجهاز أو لم تتوفر بيانات اعتماد صالحة. أضف حساب Google مخصصاً للمتجر من إعدادات الجهاز ثم أعد المحاولة."
        )

        upper.contains("FIREBASE_NOT_CONFIGURED") ||
            upper.contains("MISSING_WEB_CLIENT_ID") ||
            upper.contains("DEFAULT_WEB_CLIENT_ID") -> CloudAuthErrorTranslation(
            code = "FIREBASE_NOT_CONFIGURED",
            messageAr = "لم يتم إعداد Firebase أو معرف العميل (default_web_client_id) بعد. تأكد من تفعيل تسجيل الدخول بحساب Google في Firebase ووضع ملف google-services.json في مجلد app/."
        )

        upper.contains("PERMISSION_DENIED") ||
            upper.contains("MISSING OR INSUFFICIENT PERMISSIONS") -> CloudAuthErrorTranslation(
            code = "PERMISSION_DENIED",
            messageAr = "صلاحيات غير كافية (PERMISSION_DENIED): تأكد من نشر ملف firestore.rules على قاعدة البيانات الصحيحة (matgari_firestore_database_id) وأن الحساب المسجّل هو مالك المتجر."
        )

        upper.contains("DEVICE_DISABLED") -> CloudAuthErrorTranslation(
            code = "DEVICE_DISABLED",
            messageAr = "تم تعطيل هذا الجهاز من قِبل الجهاز الأساسي. تم إيقاف الربط على هذا الجهاز."
        )

        upper.contains("RESOURCE_EXHAUSTED") ||
            upper.contains("QUOTA") -> CloudAuthErrorTranslation(
            code = "RESOURCE_EXHAUSTED",
            messageAr = "تم تجاوز الحصة المسموح بها في Firestore مؤقتاً (RESOURCE_EXHAUSTED). يرجى المحاولة لاحقاً."
        )

        upper.contains("APP_LOCK_REQUIRED") -> CloudAuthErrorTranslation(
            code = "APP_LOCK_REQUIRED",
            messageAr = "لا يمكن تشغيل المزامنة السحابية إلا بعد تفعيل قفل التطبيق (حماية المستخدمين برمز PIN)."
        )

        upper.contains("SYNC_CONFIRMATION_REQUIRED") -> CloudAuthErrorTranslation(
            code = "SYNC_CONFIRMATION_REQUIRED",
            messageAr = "تم إيقاف المزامنة مؤقتاً بعد استعادة نسخة احتياطية أو مسح البيانات. أكّد المتابعة يدوياً قبل استئناف الرفع السحابي."
        )

        upper.contains("SYNC_PAUSED_FOR_RESTORE") -> CloudAuthErrorTranslation(
            code = "SYNC_PAUSED_FOR_RESTORE",
            messageAr = "المزامنة متوقفة مؤقتاً أثناء استعادة النسخة الاحتياطية."
        )

        upper.contains("RATE_LIMIT_EXCEEDED") -> CloudAuthErrorTranslation(
            code = "RATE_LIMIT_EXCEEDED",
            messageAr = "تم تجاوز الحد المؤقت لعمليات المزامنة في الدقيقة لحماية حصة Firestore. حاول بعد قليل."
        )

        upper.contains("PAYLOAD_TOO_LARGE") -> CloudAuthErrorTranslation(
            code = "PAYLOAD_TOO_LARGE",
            messageAr = "حجم أحد السجلات يتجاوز الحد الأقصى المسموح به في Firestore (500 كيلوبايت)."
        )

        upper.contains("STORE_ALREADY_EXISTS") -> CloudAuthErrorTranslation(
            code = "STORE_ALREADY_EXISTS",
            messageAr = "يوجد متجر سحابي مرتبط بهذا الحساب بالفعل. يمكنك الانضمام إليه كجهاز ثانوي."
        )

        raw.isBlank() -> CloudAuthErrorTranslation(
            code = "UNKNOWN",
            messageAr = "حدث خطأ غير معروف أثناء الاتصال بالخدمة السحابية."
        )

        else -> CloudAuthErrorTranslation(
            code = raw.take(64),
            messageAr = "تعذر إتمام العملية السحابية: $raw"
        )
    }
}

fun translateAuthThrowable(throwable: Throwable?): CloudAuthErrorTranslation {
    if (throwable == null) return translateAuthError(null)
    val className = throwable::class.java.simpleName
    val message = throwable.message.orEmpty()
    val combined = listOf(className, message, throwable.cause?.message.orEmpty())
        .filter { it.isNotBlank() }
        .joinToString(" | ")
    return translateAuthError(combined)
}

object AppSignatureHelper {
    fun getSigningFingerprints(context: Context): Pair<String, String> {
        return try {
            val pm = context.packageManager
            val packageName = context.packageName
            val certBytes: ByteArray? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                val signingInfo = info.signingInfo
                val sigs = when {
                    signingInfo == null -> null
                    signingInfo.hasMultipleSigners() -> signingInfo.apkContentsSigners
                    else -> signingInfo.signingCertificateHistory
                }
                sigs?.firstOrNull()?.toByteArray()
            } else {
                @Suppress("DEPRECATION")
                val info = pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
                @Suppress("DEPRECATION")
                info.signatures?.firstOrNull()?.toByteArray()
            }

            if (certBytes == null || certBytes.isEmpty()) {
                "غير متاح" to "غير متاح"
            } else {
                digestHex(certBytes, "SHA-1") to digestHex(certBytes, "SHA-256")
            }
        } catch (_: Exception) {
            "غير متاح" to "غير متاح"
        }
    }

    internal fun digestHex(bytes: ByteArray, algorithm: String): String {
        val digest = MessageDigest.getInstance(algorithm).digest(bytes)
        return digest.joinToString(":") { b -> "%02X".format(b) }
    }
}

/**
 * واجهة عزل الخدمة السحابية لنموذج «متجر واحد = هوية واحدة (uid)» مع جهاز أساسي وأجهزة ثانوية.
 * طبقة الهوية معزولة داخل [identityProvider] ولا تعتمد عمليات المتجر والأجهزة إلا على uid فقط.
 * المرحلة 1 تقتصر حصراً على الهوية وتعريف المتجر والأجهزة (بلا أي بيانات تجارية).
 */
interface CloudBackend {
    val identityProvider: CloudIdentityProvider

    fun isConfigured(): Boolean = identityProvider.isConfigured()
    fun hasWebClientId(): Boolean = identityProvider.hasWebClientId()
    fun firestoreDatabaseId(): String
    fun currentUid(): String? = identityProvider.currentIdentity?.uid

    /** قراءة stores/{uid}/meta/store */
    suspend fun getStoreMeta(storeId: String): Result<CloudStoreMeta?>

    /** إنشاء stores/{uid}/meta/store وتسجيل الجهاز الحالي بدور PRIMARY */
    suspend fun createStoreAsPrimary(
        storeName: String,
        deviceId: String,
        deviceName: String,
        appVersion: String
    ): Result<CloudStoreMeta>

    /** الانضمام لمتجر موجود وتسجيل الجهاز الحالي بدور SECONDARY (دون تنزيل بيانات تجارية) */
    suspend fun joinStoreAsSecondary(
        storeId: String,
        deviceId: String,
        deviceName: String,
        appVersion: String
    ): Result<CloudDevice>

    /** قائمة أجهزة المتجر stores/{uid}/devices */
    suspend fun listDevices(storeId: String): Result<List<CloudDevice>>

    /** تحديث lastSeenAt لجهاز نشط (يعيد DEVICE_DISABLED إن كان معطّلاً) */
    suspend fun updateDeviceLastSeen(
        storeId: String,
        deviceId: String,
        nowMillis: Long = System.currentTimeMillis()
    ): Result<Unit>

    /** تعطيل أو تفعيل جهاز (active = false / true) */
    suspend fun setDeviceActive(
        storeId: String,
        deviceId: String,
        active: Boolean
    ): Result<Unit>

    /** نقل دور الجهاز الأساسي (من الأساسي أو طوارئ من الثانوي) */
    suspend fun transferPrimaryRole(
        storeId: String,
        newPrimaryDeviceId: String,
        newPrimaryDeviceName: String
    ): Result<CloudStoreMeta>
}
