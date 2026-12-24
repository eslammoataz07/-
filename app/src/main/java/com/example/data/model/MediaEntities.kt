package com.example.data.model

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.UUID

enum class MediaOwnerType {
    PRODUCT,
    PURCHASE,
    DAMAGE
}

enum class MediaKind {
    IMAGE,
    PDF
}

/**
 * بيانات الوسائط الوصفية القابلة للمزامنة (جدول MASTER بـ LWW وtombstones).
 * لا يحتوي على أي بايتات صور أو مسارات ملفات محلية؛ الملفات تُحفظ بـ hash في مجلد التطبيق الخاص.
 */
@Entity(
    tableName = "media_assets",
    indices = [
        Index(value = ["ownerType", "ownerId"]),
        Index(value = ["contentHash"])
    ]
)
data class MediaAssetEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val ownerType: String = MediaOwnerType.PRODUCT.name,
    val ownerId: String = "",
    val kind: String = MediaKind.IMAGE.name,
    val sortOrder: Int = 0,
    val isPrimary: Boolean = false,
    val mime: String = "image/jpeg",
    val sizeBytes: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val pageCount: Int = 1,
    val contentHash: String = "",
    val thumbHash: String = "",
    val displayName: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val createdBy: String = "",
    val updatedAt: Long = System.currentTimeMillis(),
    val deleted: Boolean = false,
    val deviceId: String? = null
)

/**
 * حالة تخزين ورفع/تنزيل الملفات محلياً على هذا الجهاز فقط.
 * مُستثنى موثّقاً من المزامنة والنسخ الاحتياطي.
 */
@Entity(tableName = "media_local_state")
data class MediaLocalStateEntity(
    @PrimaryKey val hash: String,
    val hasFull: Boolean = false,
    val hasThumb: Boolean = false,
    val uploadedFull: Boolean = false,
    val uploadedThumb: Boolean = false,
    val lastAccess: Long = System.currentTimeMillis(),
    val error: String? = null,
    val sizeBytes: Long = 0L,
    val retryCount: Int = 0,
    val lastAttemptAt: Long = 0L
)

data class ProductThumbRow(
    val ownerId: String,
    val thumbHash: String
)

data class ProductContentHashRow(
    val ownerId: String,
    val contentHash: String
)

data class OwnerMediaCountRow(
    val ownerId: String,
    val docCount: Int
)
