package com.example.data.model

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * نوع/دور الجهاز الفرعي المربوط بالجهاز الرئيسي (LAN Hub).
 * تُطبَّق صلاحيته الفعلية على الجهاز الرئيسي بالتقاطع (المشترك) مع صلاحية المستخدم المنفّذ للعملية.
 */
enum class LanDeviceRole(val labelAr: String, val descriptionAr: String) {
    CASHIER(
        labelAr = "كاشير",
        descriptionAr = "المبيعات والمرتجعات والطلبات والعملاء وتحصيل الديون واستعراض الأصناف"
    ),
    WAREHOUSE(
        labelAr = "مخزن",
        descriptionAr = "الأصناف والتعديلات والجرد والمشتريات والموردين والهالك وتجهيز الطلبات"
    ),
    ADMIN(
        labelAr = "مدير",
        descriptionAr = "كل الصلاحيات (تبقى مقيّدة دائماً بصلاحية المستخدم المسجّل على الجهاز)"
    );

    companion object {
        fun fromString(raw: String?): LanDeviceRole =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: CASHIER
    }
}

/**
 * سجل تغييرات محلي دائم (Append-Only) خاص بالمزامنة المحلية عبر الواي فاي (LAN).
 * محلي للجهاز فقط — لا يدخل ضمن النسخ الاحتياطي أو مزامنة Google Drive المباشرة.
 * يُبقي التغييرات متاحة للأجهزة المحلية حتى بعد حذفها من `sync_outbox` بواسطة Drive.
 */
@Entity(
    tableName = "lan_sync_log",
    indices = [
        Index(value = ["eventKey"], unique = true),
        Index(value = ["driveRelayed", "lanSeq"]),
        Index(value = ["originDeviceId", "lanSeq"])
    ]
)
data class LanSyncLogEntity(
    @PrimaryKey(autoGenerate = true) val lanSeq: Long = 0L,
    val eventKey: String,
    val originDeviceId: String,
    val originSeq: Long,
    val lineJson: String,
    val driveRelayed: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)

/**
 * سجل الأجهزة الفرعية المربوطة بالجهاز الرئيسي (LAN Hub) مع نوع الجهاز ومؤشر استلام وتأكيد مستقل لكل جهاز.
 * محلي للجهاز الرئيسي فقط — لا يدخل ضمن النسخ الاحتياطي أو مزامنة Google Drive.
 */
@Entity(
    tableName = "lan_peers",
    indices = [
        Index(value = ["deviceIndex"])
    ]
)
data class LanPeerEntity(
    @PrimaryKey val deviceId: String,
    val deviceName: String,
    val deviceIndex: Int,
    val tokenHash: String,
    val lastReceivedPeerSeq: Long = 0L,
    val lastAckedHubSeq: Long = 0L,
    val pairedAt: Long = System.currentTimeMillis(),
    val lastSeenAt: Long = 0L,
    val revoked: Boolean = false,
    val deviceRole: String = LanDeviceRole.CASHIER.name
)

/**
 * سجل العمليات المرفوضة على الجهاز الرئيسي عند عدم كفاية صلاحية الجهاز أو المستخدم.
 * محلي للجهاز الرئيسي فقط — يضمن عدم ضياع أي عملية مرفوضة في صمت وعرضها للمدير.
 */
@Entity(
    tableName = "lan_rejected_operations",
    indices = [
        Index(value = ["eventKey"], unique = true),
        Index(value = ["acknowledged", "createdAt"]),
        Index(value = ["deviceId", "createdAt"])
    ]
)
data class LanRejectedOperationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val eventKey: String,
    val deviceId: String,
    val deviceName: String,
    val deviceRole: String,
    val userId: String? = null,
    val tableName: String,
    val entityId: String,
    val opType: String,
    val requiredPermission: String,
    val reasonAr: String,
    val createdAt: Long = System.currentTimeMillis(),
    val acknowledged: Boolean = false,
    val groupKey: String = "",
    val itemsJson: String = "[]",
    val itemCount: Int = 1,
    val status: String = STATUS_PENDING
) {
    companion object {
        const val STATUS_PENDING = "PENDING"
        const val STATUS_ACCEPTED = "ACCEPTED"
        const val STATUS_RETRIED_FAILED = "RETRIED_FAILED"
    }
}
