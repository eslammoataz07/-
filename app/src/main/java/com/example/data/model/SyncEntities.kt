package com.example.data.model

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * سجل محلي للكيانات المحذوفة (Tombstones) لاستخدامه في المزامنة المستقبلية.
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
 * جدول حالة محلية لمشغّلات تتبّع التغييرات (SQLite triggers) والمزامنة المستقبلية.
 * المفاتيح القياسية:
 * - "deviceId": معرّف الجهاز الحالي من DeviceIdentity
 * - "applyingRemote": "0" في الوضع العادي، و"1" أثناء تطبيق بيانات قادمة أو استعادة نسخة احتياطية
 */
@Entity(tableName = "sync_state")
data class SyncStateEntity(
    @PrimaryKey val key: String,
    val value: String
) {
    companion object {
        const val KEY_DEVICE_ID = "deviceId"
        const val KEY_APPLYING_REMOTE = "applyingRemote"
    }
}
