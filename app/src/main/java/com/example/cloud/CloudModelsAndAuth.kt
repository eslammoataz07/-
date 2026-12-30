package com.example.cloud

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.security.MessageDigest

/**
 * سجل جهاز مرتبط بالمتجر داخل `store_meta.json` على Google Drive.
 * جميع الأجهزة متساوية تماماً (Peer-to-Peer) بلا جهاز أساسي أو ثانوي.
 */
data class CloudDevice(
    val deviceId: String,
    val name: String,
    val deviceIndex: Int = 0,
    val appVersion: String = "1.0",
    val appVersionCode: Int = 0,
    val dbVersion: Int = 0,
    val protocolVersion: Int = CloudStoreMeta.CURRENT_PROTOCOL_VERSION,
    val registeredAt: Long = System.currentTimeMillis(),
    val lastSeenAt: Long = System.currentTimeMillis()
)

/**
 * ملخص مبسّط لحجم البيانات (محلياً أو على السحابة) لعرضه فقط عند وجود بيانات على الطرفين.
 */
data class StoreDataSummary(
    val productsCount: Int = 0,
    val salesCount: Int = 0,
    val customersCount: Int = 0,
    val purchasesCount: Int = 0,
    val totalRecords: Int = 0
)

/**
 * اختيار المستخدم الوحيد عند الربط الأول إذا وُجدت بيانات فعلية على هذا الجهاز وعلى السحابة معاً.
 */
enum class InitialSyncChoice {
    USE_CLOUD,
    UPLOAD_LOCAL,
    CANCEL
}

/**
 * تفاصيل تعارض البيانات الأولي عند الربط بين جهاز به بيانات وسحابة بها بيانات.
 */
data class InitialSyncConflict(
    val storeName: String,
    val localSummary: StoreDataSummary,
    val cloudSummary: StoreDataSummary
)

/**
 * نتيجة فحص مجلد المزامنة على Google Drive (`appDataFolder`).
 */
sealed class RemoteStoreInspection {
    data object NoStore : RemoteStoreInspection()
    data class LegacyStore(val meta: CloudStoreMeta) : RemoteStoreInspection()
    data class NewerProtocolStore(
        val meta: CloudStoreMeta,
        val remoteProtocolVersion: Int,
        val supportedProtocolVersion: Int = CloudStoreMeta.CURRENT_PROTOCOL_VERSION
    ) : RemoteStoreInspection()
    data class ActiveStore(val meta: CloudStoreMeta) : RemoteStoreInspection()
}

class UnsupportedProtocolVersionException(
    val remoteProtocolVersion: Int,
    val supportedProtocolVersion: Int
) : IllegalStateException(
    "UNSUPPORTED_PROTOCOL_VERSION:remote=$remoteProtocolVersion,supported=$supportedProtocolVersion"
)

/**
 * ملف `store_meta.json` على Google Drive (`appDataFolder`).
 * يحتوي على الملح ومُتحقق كلمة مرور المزامنة وقائمة الأجهزة المتساوية (لا يحتوي أبداً على كلمة المرور أو المفتاح).
 */
data class CloudStoreMeta(
    val storeId: String,
    val name: String,
    val createdAt: Long,
    val protocolVersion: Int = CURRENT_PROTOCOL_VERSION,
    val schemaVersion: Int = CURRENT_SYNC_SCHEMA_VERSION,
    val bootstrapCompleted: Boolean = true,
    val devices: List<CloudDevice> = emptyList(),
    val encryptionSaltB64: String = "",
    val encryptionVerifierB64: String = "",
    val keyVersion: Int = 1,
    val latestSnapshotFileId: String? = null,
    val latestSnapshotTime: Long = 0L,
    val latestSnapshotHlc: String? = null,
    val snapshotSeqByDevice: Map<String, Long> = emptyMap(),
    val removedDevices: Map<String, Long> = emptyMap(),
    val referenceEpoch: Long = 0L,
    val referenceDeviceId: String? = null,
    val referenceDeviceName: String? = null,
    val referenceAt: Long = 0L,
    val referenceSnapshotFileId: String? = null,
    val referenceSnapshotSeqByDevice: Map<String, Long> = emptyMap()
) {
    val isLegacyProtocol: Boolean
        get() = protocolVersion < MIN_SUPPORTED_PROTOCOL_VERSION

    fun findDevice(deviceId: String): CloudDevice? =
        devices.firstOrNull { it.deviceId == deviceId }

    /**
     * اختيار أصغر `deviceIndex` غير مستخدم ضمن النطاق 0..35 لجهاز جديد.
     */
    fun nextFreeDeviceIndex(extraOccupied: Set<Int> = emptySet()): Int {
        val used = devices.map { it.deviceIndex }.toSet() + extraOccupied
        for (idx in 0..35) {
            if (idx !in used) return idx
        }
        throw IllegalStateException("تم بلوغ الحد الأقصى لعدد الأجهزة في المتجر (36 جهازاً)")
    }

    companion object {
        const val MIN_SUPPORTED_PROTOCOL_VERSION = 3
        const val CURRENT_PROTOCOL_VERSION = 4
        const val CURRENT_SYNC_SCHEMA_VERSION = 3
    }
}

data class NamedQtyEntry(
    val id: String,
    val name: String,
    val qty: Double
)

data class NamedAmountEntry(
    val id: String,
    val name: String,
    val amount: Double
)

data class OrderItemParityEntry(
    val productId: String,
    val quantity: Double,
    val unitPrice: Double,
    val discount: Double,
    val subtotal: Double
)

data class OrderParityEntry(
    val id: String,
    val orderNumber: Long,
    val customerId: String? = null,
    val customerName: String = "",
    val status: String = "",
    val paymentStatus: String = "",
    val paymentMethod: String = "",
    val finalAmount: Double = 0.0,
    val depositAmount: Double = 0.0,
    val items: List<OrderItemParityEntry> = emptyList()
)

data class CustomerLedgerParityEntry(
    val id: String,
    val customerId: String,
    val type: String = "",
    val refId: String? = null,
    val refNumber: String = "",
    val debit: Double = 0.0,
    val credit: Double = 0.0,
    val date: Long = 0L
)

data class LocalOnlyRecordEntry(
    val table: String,
    val id: String,
    val labelAr: String,
    val summaryAr: String,
    val isPendingOutbox: Boolean,
    val rawJson: String
)

data class ReferenceAdoptionPreview(
    val referenceEpoch: Long,
    val referenceDeviceId: String,
    val referenceDeviceName: String,
    val referenceAt: Long,
    val referenceSnapshotFileId: String,
    val referenceSnapshotSeqByDevice: Map<String, Long>,
    val referenceSnapshotTime: Long,
    val orderDiffs: List<OrderParityDiff> = emptyList(),
    val ledgerDiffs: List<CustomerLedgerParityDiff> = emptyList(),
    val productDiffs: List<EntityBalanceDiff> = emptyList(),
    val customerDiffs: List<EntityBalanceDiff> = emptyList(),
    val accountDiffs: List<EntityBalanceDiff> = emptyList(),
    val localOnlyRecords: List<LocalOnlyRecordEntry> = emptyList(),
    val pendingOutboxCount: Int = 0
) {
    val uploadedLocalOnlyCount: Int
        get() = localOnlyRecords.count { !it.isPendingOutbox }
    val pendingLocalOnlyCount: Int
        get() = localOnlyRecords.count { it.isPendingOutbox }
    val totalDiffCount: Int
        get() = orderDiffs.size + ledgerDiffs.size + productDiffs.size + customerDiffs.size + accountDiffs.size
}

/**
 * ملخص تطابق الجهاز المنشور داخل `parity_<deviceId>.msync` المشفّر على Google Drive.
 */
data class DeviceParitySummary(
    val salesCount: Int = 0,
    val salesTotal: Double = 0.0,
    val returnsCount: Int = 0,
    val returnsTotal: Double = 0.0,
    val collectionsCount: Int = 0,
    val collectionsTotal: Double = 0.0,
    val productStocks: List<NamedQtyEntry> = emptyList(),
    val customerBalances: List<NamedAmountEntry> = emptyList(),
    val accountBalances: List<NamedAmountEntry> = emptyList(),
    val orders: List<OrderParityEntry> = emptyList(),
    val customerLedgerEntries: List<CustomerLedgerParityEntry> = emptyList(),
    val generatedAt: Long = 0L
)

data class SnapshotRequestInfo(
    val targetDeviceId: String,
    val missingAfterSeq: Long,
    val observedSeq: Long,
    val requestedAt: Long = 0L,
    val requestSeq: Long = 0L,
    val baseSnapshotFileId: String? = null
)

data class SyncRepairStatus(
    val hasMissingSegments: Boolean = false,
    val affectedDeviceIds: List<String> = emptyList(),
    val waitingForOwnerSnapshot: Boolean = false,
    val snapshotReadyToApply: Boolean = false,
    val statusTitleAr: String = "حالة تسلسل المزامنة سليمة",
    val statusDetailAr: String = "لا توجد ملفات مزامنة مفقودة حالياً."
)

data class DeviceHealthAlert(
    val deviceId: String,
    val deviceName: String,
    val type: String,
    val titleAr: String,
    val messageAr: String,
    val ageHours: Long
)

/**
 * حالة ملف الجهاز `device_<deviceId>.json` (مشفّر داخل Drive appDataFolder).
 * كل جهاز يكتب ملفه وحده فقط، ويتضمن `deviceIndex` و `registeredAt` لحسم أي تصادم فهرس حتمياً.
 */
data class RemoteDeviceState(
    val deviceId: String,
    val deviceName: String,
    val deviceIndex: Int = 0,
    val appVersion: String = "1.0",
    val appVersionCode: Int = 0,
    val dbVersion: Int = 0,
    val protocolVersion: Int = CloudStoreMeta.CURRENT_PROTOCOL_VERSION,
    val registeredAt: Long = 0L,
    val lastAppliedSeqByDevice: Map<String, Long> = emptyMap(),
    val lastUploadedSeq: Long = 0L,
    val lastSeenAt: Long = System.currentTimeMillis(),
    val keyVersion: Int = 1,
    val pendingOutboxCount: Int = 0,
    val reconnectBaseSeq: Long = 0L,
    val paritySummary: DeviceParitySummary? = null,
    val oldestPendingOutboxAt: Long = 0L,
    val snapshotRequests: Map<String, SnapshotRequestInfo> = emptyMap(),
    val adoptedReferenceEpoch: Long = 0L
)

class SafetyBackupFailedException(
    message: String = "SAFETY_BACKUP_FAILED",
    cause: Throwable? = null
) : IllegalStateException(message, cause)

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
            messageAr = "لا يوجد حساب Google مسجّل على هذا الجهاز أو لم تتوفر بيانات اعتماد صالحة. أضف حساب Google من إعدادات الجهاز ثم أعد المحاولة."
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
            messageAr = "تم تغيير كلمة مرور المزامنة من جهاز آخر. أدخل كلمة مرور المزامنة الجديدة للمتابعة."
        )

        upper.contains("CLOUD_DATA_DELETED") ||
            upper.contains("STORE_DELETED_FROM_DRIVE") -> CloudAuthErrorTranslation(
            code = "CLOUD_DATA_DELETED",
            messageAr = "تم حذف بيانات المزامنة من Google Drive"
        )

        upper.contains("LEGACY_PROTOCOL_STORE") -> CloudAuthErrorTranslation(
            code = "LEGACY_PROTOCOL_STORE",
            messageAr = "تم العثور على بيانات مزامنة قديمة على Google Drive غير متوافقة مع الإصدار الحالي. يمكنك حذف بيانات المزامنة القديمة والبدء من جديد."
        )

        upper.contains("UNSUPPORTED_PROTOCOL_VERSION") -> CloudAuthErrorTranslation(
            code = "UNSUPPORTED_PROTOCOL_VERSION",
            messageAr = "حدّث التطبيق — يوجد جهاز آخر يستخدم إصداراً أحدث من بروتوكول المزامنة. أُوقفت المزامنة على هذا الجهاز لحماية بياناتك."
        )

        upper.contains("DEVICE_REMOVED_REJOIN_REQUIRED") -> CloudAuthErrorTranslation(
            code = "DEVICE_REMOVED_REJOIN_REQUIRED",
            messageAr = "تمت إزالة هذا الجهاز من المتجر بواسطة المدير. للعودة للمزامنة يلزم الانضمام من جديد بكلمة مرور المزامنة."
        )

        upper.contains("SAFETY_BACKUP_FAILED") -> CloudAuthErrorTranslation(
            code = "SAFETY_BACKUP_FAILED",
            messageAr = "تعذر إنشاء نسخة أمان محلية قبل تطبيق التغييرات الكبيرة. تم إلغاء العملية تلقائياً لحماية بياناتك."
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

        upper.contains("SYNC_CONFIRMATION_REQUIRED") -> CloudAuthErrorTranslation(
            code = "SYNC_CONFIRMATION_REQUIRED",
            messageAr = "تم إيقاف المزامنة مؤقتاً بعد استعادة نسخة احتياطية أو مسح البيانات. أكّد المتابعة يدوياً قبل استئناف الرفع إلى Drive."
        )

        upper.contains("SYNC_PAUSED_FOR_RESTORE") -> CloudAuthErrorTranslation(
            code = "SYNC_PAUSED_FOR_RESTORE",
            messageAr = "المزامنة متوقفة مؤقتاً أثناء استعادة النسخة الاحتياطية."
        )

        upper.contains("NO_USERS_IN_CLOUD_SNAPSHOT") -> CloudAuthErrorTranslation(
            code = "NO_USERS_IN_CLOUD_SNAPSHOT",
            messageAr = "تعذر العثور على مستخدمين نشطين في بيانات المتجر السحابية. لم يتم تعديل بياناتك المحلية — حاول مجدداً."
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
