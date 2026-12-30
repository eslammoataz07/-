package com.example.data.model

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * سجل محلي للكيانات المحذوفة (Tombstones) للبيانات الأساسية.
 * محلي للجهاز فقط ولا يدخل ضمن النسخ الاحتياطي.
 */
@Entity(
    tableName = "sync_tombstones",
    primaryKeys = ["entityType", "entityId"],
    indices = [
        Index(value = ["deletedAt"])
    ]
)
data class SyncTombstoneEntity(
    val entityType: String,
    val entityId: String,
    val deletedAt: Long = System.currentTimeMillis(),
    val deviceId: String? = null
)

/**
 * جدول حالة محلية لمشغّلات تتبّع التغييرات (SQLite triggers) ومزامنة Google Drive.
 * المفاتيح القياسية:
 * - "deviceId": معرّف الجهاز الحالي من DeviceIdentity
 * - "applyingRemote": "0" في الوضع العادي، و"1" أثناء تطبيق بيانات قادمة أو استعادة نسخة احتياطية
 * - "sync_triggers_version": إصدار المشغّلات المثبّتة لإعادة بنائها تلقائياً عند الترقية
 */
@Entity(tableName = "sync_state")
data class SyncStateEntity(
    @PrimaryKey val key: String,
    val value: String
) {
    companion object {
        const val KEY_DEVICE_ID = "deviceId"
        const val KEY_APPLYING_REMOTE = "applyingRemote"
        const val KEY_TRIGGERS_VERSION = "sync_triggers_version"
        const val KEY_HLC_LAST = "hlc_last"
        const val KEY_DRIVE_START_PAGE_TOKEN = "drive_start_page_token"
        const val KEY_LOCAL_OUTBOX_UPLOADED_SEQ = "local_outbox_uploaded_seq"
        const val KEY_LOCAL_SEGMENT_SEQ = "local_segment_seq"
        const val KEY_ACTIVE_USER_ID = "activeUserId"
        const val KEY_PENDING_UPLOAD_SEGMENT = "pending_upload_segment"
        const val KEY_LAST_RECONNECT_BASE_SEQ = "last_reconnect_base_seq"
        const val KEY_LAST_PARITY_HASH = "last_parity_summary_hash"
    }
}

/**
 * طابور محلي متزايد الرتابة للتغييرات المحلية (Outbox) تُغذّيه مشغّلات SQLite تلقائياً
 * لكل الجداول الأساسية والتشغيلية وأحداث الحالة، لتجميعها ورفعها في ملفات `log_<deviceId>_<seq>.msync`.
 * محلي للجهاز فقط ولا يدخل ضمن النسخ الاحتياطي.
 */
@Entity(
    tableName = "sync_outbox",
    indices = [
        Index(value = ["uploaded", "seq"]),
        Index(value = ["tableName", "entityId"])
    ]
)
data class SyncOutboxEntity(
    @PrimaryKey(autoGenerate = true) val seq: Long = 0L,
    val tableName: String,
    val entityId: String,
    val opType: String, // "UPSERT", "DELETE", "EVENT"
    val createdAt: Long = System.currentTimeMillis(),
    val uploaded: Boolean = false,
    val actorUserId: String? = null
)

/**
 * أحداث تغيير الحالة غير القابلة للتعديل (Append-Only Events) للحقول المتغيرة
 * مثل إلغاء فاتورة بيع (SALE_VOID)، إلغاء شراء (PURCHASE_VOID)، وتغيير حالة طلب (ORDER_STATUS).
 * محلي وتزامني فقط (لا يدخل ضمن BackupHelper JSON للنسخ الاحتياطي التقليدي).
 */
@Entity(
    tableName = "sync_events",
    indices = [
        Index(value = ["targetId", "eventType"]),
        Index(value = ["createdAt"])
    ]
)
data class SyncEventEntity(
    @PrimaryKey val id: String,
    val eventType: String, // "SALE_VOID", "PURCHASE_VOID", "ORDER_STATUS"
    val targetId: String,
    val payloadJson: String = "{}",
    val hlc: String = "",
    val deviceId: String? = null,
    val createdAt: Long = System.currentTimeMillis()
) {
    companion object {
        const val TYPE_SALE_VOID = "SALE_VOID"
        const val TYPE_PURCHASE_VOID = "PURCHASE_VOID"
        const val TYPE_ORDER_STATUS = "ORDER_STATUS"
        const val TYPE_CUSTOMER_MERGE = "CUSTOMER_MERGE"
        const val TYPE_ORDER_EDIT = "ORDER_EDIT"
        const val TYPE_PURCHASE_RETURN_VOID = "PURCHASE_RETURN_VOID"
    }
}

/**
 * سجل تنبيهات وتعارضات المزامنة المرئية للمدير (مثل مخزون سالب بعد الدمج، تجاوز حد الائتمان،
 * بيع صنف محذوف على جهاز آخر، تعارض مرتجع مع إلغاء فاتورة، أو انحراف ساعة الجهاز).
 * لا يُحذف أي سجل تجاري بصمت — بل يُسجّل التعارض هنا ليراجعه المدير ويضغط «تم».
 */
@Entity(
    tableName = "sync_conflicts",
    indices = [
        Index(value = ["resolved", "createdAt"])
    ]
)
data class SyncConflictEntity(
    @PrimaryKey val id: String,
    val type: String, // "NEGATIVE_STOCK", "CREDIT_LIMIT_EXCEEDED", "DELETED_PRODUCT_SOLD", "SALE_VOID_RETURN_CONFLICT", "CLOCK_SKEW"
    val entityType: String,
    val entityId: String,
    val titleAr: String,
    val detailsAr: String,
    val createdAt: Long = System.currentTimeMillis(),
    val resolved: Boolean = false
) {
    companion object {
        const val TYPE_NEGATIVE_STOCK = "NEGATIVE_STOCK"
        const val TYPE_CREDIT_LIMIT_EXCEEDED = "CREDIT_LIMIT_EXCEEDED"
        const val TYPE_DELETED_PRODUCT_SOLD = "DELETED_PRODUCT_SOLD"
        const val TYPE_SALE_VOID_RETURN_CONFLICT = "SALE_VOID_RETURN_CONFLICT"
        const val TYPE_CLOCK_SKEW = "CLOCK_SKEW"
        const val TYPE_UNIQUE_NUMBER_CONFLICT = "UNIQUE_NUMBER_CONFLICT"
        const val TYPE_SHIPMENT_CONFLICT = "SHIPMENT_CONFLICT"
        const val TYPE_DELETE_UPDATE_CONFLICT = "DELETE_UPDATE_CONFLICT"
        const val TYPE_ORDER_EDIT_STATUS_CONFLICT = "ORDER_EDIT_STATUS_CONFLICT"
        const val TYPE_ORDER_CONCURRENT_EDIT = "ORDER_CONCURRENT_EDIT"
        const val TYPE_ORDER_DUPLICATE_DELIVERY = "ORDER_DUPLICATE_DELIVERY"
        const val TYPE_ORDER_CANCEL_DELIVER_CONFLICT = "ORDER_CANCEL_DELIVER_CONFLICT"
        const val TYPE_RESERVED_STOCK_CONFLICT = "RESERVED_STOCK_CONFLICT"
        const val TYPE_DUPLICATE_USERNAME_CONFLICT = "DUPLICATE_USERNAME_CONFLICT"
        const val TYPE_LAST_ADMIN_PROTECTION_CONFLICT = "LAST_ADMIN_PROTECTION_CONFLICT"
        const val TYPE_PURCHASE_VOID_RETURN_CONFLICT = "PURCHASE_VOID_RETURN_CONFLICT"
        const val TYPE_PURCHASE_OVER_RETURN_CONFLICT = "PURCHASE_OVER_RETURN_CONFLICT"
        const val TYPE_SALE_OVER_RETURN_CONFLICT = "SALE_OVER_RETURN_CONFLICT"
        const val TYPE_MEDIA_LIMIT_CONFLICT = "MEDIA_LIMIT_CONFLICT"
        const val TYPE_DAMAGED_STOCK_OVERDRAW = "DAMAGED_STOCK_OVERDRAW"
        const val TYPE_DUPLICATE_VOID_RECORDS = "DUPLICATE_VOID_RECORDS"
        const val TYPE_CORRUPT_SYNC_SEGMENT = "CORRUPT_SYNC_SEGMENT"
        const val TYPE_ORDER_DOUBLE_DEPOSIT_REFUND = "ORDER_DOUBLE_DEPOSIT_REFUND"
        const val TYPE_FALSE_DUP_DELIVERY_REVERSAL = "FALSE_DUP_DELIVERY_REVERSAL"
        const val TYPE_MISSING_SYNC_SEGMENT = "MISSING_SYNC_SEGMENT"
        const val TYPE_SEGMENT_SEQ_COLLISION = "SEGMENT_SEQ_COLLISION"
        const val TYPE_DEVICE_SYNC_STALE = "DEVICE_SYNC_STALE"
        const val TYPE_DEVICE_PENDING_OUTBOX_STALE = "DEVICE_PENDING_OUTBOX_STALE"
    }
}
