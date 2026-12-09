package com.example.cloud

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.example.data.model.Permissions
import com.example.data.model.UserEntity
import com.example.util.SecurityUtils
import java.security.MessageDigest

/**
 * دور الجهاز داخل المتجر السحابي الواحد على Google Drive: أساسي (PRIMARY) أو ثانوي (SECONDARY).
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
 * سجل جهاز معتمد داخل `store_meta.json` على Google Drive (يكتبه الجهاز الأساسي فقط).
 */
data class CloudDevice(
    val deviceId: String,
    val name: String,
    val role: CloudDeviceRole,
    val deviceIndex: Int = 0,
    val active: Boolean = true,
    val appVersion: String = "1.0",
    val createdAt: Long = System.currentTimeMillis(),
    val lastSeenAt: Long = System.currentTimeMillis()
)

/**
 * طلب انضمام جهاز جديد (`join_request_<deviceId>.json`) بانتظار موافقة مدير الجهاز الأساسي.
 */
data class JoinRequestEntry(
    val deviceId: String,
    val deviceName: String,
    val appVersion: String,
    val requestedAt: Long
)

/**
 * ملف `store_meta.json` على Google Drive (`appDataFolder`) — يكتبه الجهاز الأساسي فقط.
 * يحتوي على الملح ومُتحقق كلمة مرور المزامنة فقط (لا يحتوي أبداً على كلمة المرور أو المفتاح).
 */
data class CloudStoreMeta(
    val storeId: String,
    val name: String,
    val createdAt: Long,
    val schemaVersion: Int = CURRENT_SYNC_SCHEMA_VERSION,
    val primaryDeviceId: String,
    val primaryDeviceName: String,
    val requiresAppLock: Boolean = true,
    val bootstrapCompleted: Boolean = false,
    val approvedDevices: List<CloudDevice> = emptyList(),
    val encryptionSaltB64: String = "",
    val encryptionVerifierB64: String = "",
    val keyVersion: Int = 1,
    val latestSnapshotFileId: String? = null,
    val latestSnapshotTime: Long = 0L,
    val latestSnapshotHlc: String? = null
) {
    fun findDevice(deviceId: String): CloudDevice? =
        approvedDevices.firstOrNull { it.deviceId == deviceId }

    fun isDeviceApprovedAndActive(deviceId: String): Boolean {
        val dev = findDevice(deviceId) ?: return false
        return dev.active
    }

    /**
     * اختيار أصغر `deviceIndex` غير مستخدم ضمن النطاق 1..35 لجهاز ثانوي جديد (الأساسي = 0).
     */
    fun nextFreeDeviceIndex(): Int {
        val used = approvedDevices.map { it.deviceIndex }.toSet()
        for (idx in 1..35) {
            if (idx !in used) return idx
        }
        throw IllegalStateException("تم بلوغ الحد الأقصى لعدد الأجهزة في المتجر (35 جهازاً ثانوياً)")
    }

    companion object {
        const val CURRENT_SYNC_SCHEMA_VERSION = 2
    }
}

/**
 * حالة ملف الجهاز `device_<deviceId>.json` (مشفّر داخل Drive appDataFolder).
 */
data class RemoteDeviceState(
    val deviceId: String,
    val deviceName: String,
    val lastAppliedSeqByDevice: Map<String, Long> = emptyMap(),
    val lastUploadedSeq: Long = 0L,
    val lastSeenAt: Long = System.currentTimeMillis(),
    val keyVersion: Int = 1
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
 * دالة نقية لفحص شروط تفعيل الربط السحابي محلياً قبل أي اتصال بـ Google Drive:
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
    val hasDefaultOrPendingPin = activeUsers.isEmpty() || activeUsers.any { user ->
        user.mustChangePin ||
            user.pinCode == "1234" ||
            (user.pinHash.isNotBlank() && SecurityUtils.verifyPin("1234", user.pinSalt, user.pinHash)) ||
            (appLockEnabled && (user.pinHash.isBlank() || user.pinSalt.isBlank()))
    }
    val hasEditSettingsPermission = currentUser?.hasPermission(Permissions.SETTINGS_EDIT) == true

    val requirements = listOf(
        CloudSyncRequirement(
            type = CloudRequirementType.APP_LOCK_ENABLED,
            titleAr = "تفعيل حماية التطبيق (قفل المستخدمين)",
            descriptionAr = "يجب تفعيل قفل التطبيق برمز PIN أو البصمة قبل ربط المتجر بالمزامنة.",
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
    val googleSignInConfigured: Boolean,
    val webClientIdPresent: Boolean,
    val driveScope: String,
    val deviceId: String,
    val deviceName: String,
    val deviceIndex: Int,
    val lastErrorCode: String?,
    val lastErrorArabic: String?
)

/**
 * دالة نقية لترجمة رموز ورسائل أخطاء تسجيل الدخول و Google Drive والمزامنة إلى تفسير عربي واضح.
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
            messageAr = "خطأ في إعداد البصمة أو معرف عميل OAuth (DEVELOPER_ERROR 10): تأكد من إنشاء Android OAuth Client ID ببصمة SHA-1 لنفس اسم الحزمة و Web Client ID داخل Google Cloud Console."
        )

        upper.contains("CANCEL") ||
            upper.contains("CANCELED") ||
            upper.contains("CANCELLED") ||
            upper.contains("USER_CANCELED") ||
            upper == "16" -> CloudAuthErrorTranslation(
            code = "CANCELLED",
            messageAr = "تم إلغاء تسجيل الدخول من قِبل المستخدم."
        )

        upper.contains("REAUTH_REQUIRED") ||
            upper.contains("DRIVE_AUTH_REQUIRED") ||
            upper.contains("401") ||
            upper.contains("UNAUTHENTICATED") -> CloudAuthErrorTranslation(
            code = "REAUTH_REQUIRED",
            messageAr = "أعد ربط حساب جوجل — انتهت صلاحية تفويض Google Drive أو يلزم إعادة الموافقة."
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

        upper.contains("GOOGLE_SIGNIN_NOT_CONFIGURED") ||
            upper.contains("MISSING_WEB_CLIENT_ID") ||
            upper.contains("GOOGLE_WEB_CLIENT_ID") -> CloudAuthErrorTranslation(
            code = "GOOGLE_SIGNIN_NOT_CONFIGURED",
            messageAr = "لم يتم ضبط معرف عميل الويب (Web Client ID) بعد. أضفه في Secrets (GOOGLE_WEB_CLIENT_ID) أو في strings.xml بعد إعداد Google Cloud Console."
        )

        upper.contains("SYNC_PASSWORD_INVALID") ||
            upper.contains("WRONG_SYNC_PASSWORD") -> CloudAuthErrorTranslation(
            code = "SYNC_PASSWORD_INVALID",
            messageAr = "كلمة مرور المزامنة غير صحيحة. لم يتم تعديل أي بيانات محلية."
        )

        upper.contains("SYNC_KEY_ROTATED") -> CloudAuthErrorTranslation(
            code = "SYNC_KEY_ROTATED",
            messageAr = "تم تغيير كلمة مرور المزامنة على الجهاز الأساسي. أدخل كلمة مرور المزامنة الجديدة للمتابعة."
        )

        upper.contains("DEVICE_NOT_APPROVED") ||
            upper.contains("PENDING_APPROVAL") -> CloudAuthErrorTranslation(
            code = "DEVICE_NOT_APPROVED",
            messageAr = "هذا الجهاز بانتظار موافقة مدير الجهاز الأساسي قبل السماح بمزامنة بيانات المتجر."
        )

        upper.contains("DEVICE_DISABLED") -> CloudAuthErrorTranslation(
            code = "DEVICE_DISABLED",
            messageAr = "تم تعطيل هذا الجهاز من قِبل الجهاز الأساسي. تم إيقاف المزامنة على هذا الجهاز."
        )

        upper.contains("429") ||
            upper.contains("403") ||
            upper.contains("QUOTA") ||
            upper.contains("RATE_LIMIT") -> CloudAuthErrorTranslation(
            code = "DRIVE_RATE_LIMIT",
            messageAr = "تم تقييد طلبات Google Drive مؤقتاً (403/429). ستتم إعادة المحاولة تلقائياً بعد فترة انتظار متدرجة."
        )

        upper.contains("CORRUPT_SEGMENT") ||
            upper.contains("SHA256_MISMATCH") -> CloudAuthErrorTranslation(
            code = "CORRUPT_SEGMENT",
            messageAr = "تم تجاهل ملف مزامنة غير مكتمل أو تالف على Drive وستتم إعادة المحاولة في الدورة القادمة."
        )

        upper.contains("APP_LOCK_REQUIRED") -> CloudAuthErrorTranslation(
            code = "APP_LOCK_REQUIRED",
            messageAr = "لا يمكن تشغيل المزامنة السحابية إلا بعد تفعيل قفل التطبيق (حماية المستخدمين برمز PIN)."
        )

        upper.contains("SYNC_CONFIRMATION_REQUIRED") -> CloudAuthErrorTranslation(
            code = "SYNC_CONFIRMATION_REQUIRED",
            messageAr = "تم إيقاف المزامنة مؤقتاً بعد استعادة نسخة احتياطية أو مسح البيانات. أكّد المتابعة يدوياً قبل استئناف الرفع إلى Drive."
        )

        upper.contains("SYNC_PAUSED_FOR_RESTORE") -> CloudAuthErrorTranslation(
            code = "SYNC_PAUSED_FOR_RESTORE",
            messageAr = "المزامنة متوقفة مؤقتاً أثناء استعادة النسخة الاحتياطية."
        )

        upper.contains("USERS_PIN_REQUIRED") -> CloudAuthErrorTranslation(
            code = "USERS_PIN_REQUIRED",
            messageAr = "لا يمكن تفعيل المزامنة السحابية قبل تعيين رمز PIN قوي لكل مستخدم نشط في المتجر."
        )

        upper.contains("NO_USERS_IN_CLOUD_SNAPSHOT") -> CloudAuthErrorTranslation(
            code = "NO_USERS_IN_CLOUD_SNAPSHOT",
            messageAr = "تعذر العثور على مستخدمين نشطين في بيانات المتجر السحابية. لم يتم تعديل بياناتك المحلية — حاول مجدداً."
        )

        upper.contains("STORE_ALREADY_EXISTS") -> CloudAuthErrorTranslation(
            code = "STORE_ALREADY_EXISTS",
            messageAr = "يوجد متجر سحابي مرتبط بهذا الحساب على Google Drive بالفعل. يمكنك إرسال طلب انضمام كجهاز ثانوي."
        )

        raw.isBlank() -> CloudAuthErrorTranslation(
            code = "UNKNOWN",
            messageAr = "حدث خطأ غير معروف أثناء الاتصال بـ Google Drive."
        )

        else -> CloudAuthErrorTranslation(
            code = raw.take(64),
            messageAr = "تعذر إتمام عملية المزامنة عبر Google Drive: $raw"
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
