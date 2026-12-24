package com.example.util.media

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.example.data.local.AppDatabase
import com.example.data.model.AuditLogEntity
import com.example.data.model.MediaAssetEntity
import com.example.data.model.MediaKind
import com.example.data.model.MediaLocalStateEntity
import com.example.data.model.MediaOwnerType
import com.example.data.model.Permissions
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

data class MediaCacheStats(
    val productImageCount: Int,
    val purchaseDocCount: Int,
    val purchaseImageCount: Int,
    val purchasePdfCount: Int,
    val fullDiskBytes: Long,
    val thumbDiskBytes: Long,
    val missingLocalFullCount: Int,
    val missingLocalThumbCount: Int,
    val pendingUploadCount: Int,
    val erroredCount: Int,
    val damageImageCount: Int = 0
)

/**
 * طبقة المستودع الموحدة للوسائط (صور المنتجات ومستندات فواتير المشتريات).
 * تفرض كل قواعد الصلاحيات والحدود وسجل التدقيق داخل الـ repository نفسها وليس الواجهة فقط.
 */
class MediaRepository(
    private val db: AppDatabase,
    val storage: MediaStorage,
    val prefs: MediaPrefs? = null,
    private val deviceIdProvider: () -> String? = { null },
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    constructor(context: Context, db: AppDatabase) : this(
        db = db,
        storage = MediaStorage(context),
        prefs = MediaPrefs(context)
    )

    private suspend fun requireAuthorized(
        currentUser: UserEntity?,
        permission: String,
        actionLabel: String
    ): UserEntity {
        val actor = currentUser
            ?: throw SecurityException("يجب تسجيل الدخول أولاً لتنفيذ ($actionLabel)")
        val dbUser = db.userDao().getUserById(actor.id)
            ?: throw SecurityException("المستخدم غير مسجل أو تم حذفه")
        if (!dbUser.isActive) {
            throw SecurityException("حساب المستخدم معطّل ولا يمكنه تنفيذ ($actionLabel)")
        }
        val allowed = dbUser.role == UserRole.ADMIN.name || dbUser.hasPermission(permission)
        if (!allowed) {
            throw SecurityException("ليست لديك صلاحية ($permission) لتنفيذ: $actionLabel")
        }
        return dbUser
    }

    // -------------------------------------------------------------------------
    // Product Images (PRODUCTS_VIEW / PRODUCTS_EDIT, max 3)
    // -------------------------------------------------------------------------

    fun observeProductImages(productId: String): Flow<List<MediaAssetEntity>> =
        db.mediaDao().getAssetsForOwnerFlow(MediaOwnerType.PRODUCT.name, productId)

    suspend fun getProductImages(productId: String, currentUser: UserEntity?): List<MediaAssetEntity> {
        requireAuthorized(currentUser, Permissions.PRODUCTS_VIEW, "عرض صور الصنف")
        return db.mediaDao().getAssetsForOwner(MediaOwnerType.PRODUCT.name, productId)
    }

    /**
     * استعلام واحد خفيف يُعيد خريطة `productId -> thumbHash` للقوائم الطويلة (10 آلاف صنف بدون N+1).
     */
    suspend fun getProductPrimaryThumbMap(): Map<String, String> {
        val rows = db.mediaDao().getAllProductThumbRows()
        val map = HashMap<String, String>(rows.size)
        for (row in rows) {
            if (!map.containsKey(row.ownerId)) {
                map[row.ownerId] = row.thumbHash
            }
        }
        return map
    }

    /**
     * استعلام واحد خفيف يُعيد خريطة `productId -> contentHash` لتحميل الصورة الأصلية أولاً في كتالوج PDF.
     */
    suspend fun getProductPrimaryContentHashMap(): Map<String, String> {
        val rows = db.mediaDao().getAllProductContentHashRows()
        val map = HashMap<String, String>(rows.size)
        for (row in rows) {
            if (!map.containsKey(row.ownerId)) {
                map[row.ownerId] = row.contentHash
            }
        }
        return map
    }

    fun observeProductPrimaryThumbMap(): Flow<Map<String, String>> =
        db.mediaDao().getAllProductThumbRowsFlow().map { rows ->
            val map = HashMap<String, String>(rows.size)
            for (row in rows) {
                if (!map.containsKey(row.ownerId)) {
                    map[row.ownerId] = row.thumbHash
                }
            }
            map
        }

    suspend fun addProductImageFromUri(
        context: Context,
        productId: String,
        uri: Uri,
        displayName: String = "",
        currentUser: UserEntity?
    ): MediaAssetEntity = withContext(Dispatchers.IO) {
        val actor = requireAuthorized(currentUser, Permissions.PRODUCTS_EDIT, "إضافة صورة للمنتج")
        ensureMediaEnabled()
        val existingCount = db.mediaDao().countLiveAssetsForOwner(MediaOwnerType.PRODUCT.name, productId)
        if (existingCount >= MediaPrefs.DEFAULT_MAX_PRODUCT_IMAGES) {
            throw IllegalStateException("الحد الأقصى لصور المنتج هو ${MediaPrefs.DEFAULT_MAX_PRODUCT_IMAGES} صور")
        }
        val processed = MediaProcessor.processImageFromUri(context, uri, MediaProcessor.PRODUCT_MAX_DIMENSION_PX)
        saveProcessedAsset(
            ownerType = MediaOwnerType.PRODUCT.name,
            ownerId = productId,
            processed = processed,
            displayName = displayName.ifBlank { "product_image.jpg" },
            actor = actor,
            maxAllowed = MediaPrefs.DEFAULT_MAX_PRODUCT_IMAGES,
            limitMessage = "الحد الأقصى لصور المنتج هو ${MediaPrefs.DEFAULT_MAX_PRODUCT_IMAGES} صور",
            auditAction = "إضافة صورة منتج"
        )
    }

    suspend fun addProductImageFromFile(
        productId: String,
        file: File,
        displayName: String = "",
        currentUser: UserEntity?
    ): MediaAssetEntity = withContext(Dispatchers.IO) {
        val actor = requireAuthorized(currentUser, Permissions.PRODUCTS_EDIT, "إضافة صورة للمنتج")
        ensureMediaEnabled()
        val existingCount = db.mediaDao().countLiveAssetsForOwner(MediaOwnerType.PRODUCT.name, productId)
        if (existingCount >= MediaPrefs.DEFAULT_MAX_PRODUCT_IMAGES) {
            throw IllegalStateException("الحد الأقصى لصور المنتج هو ${MediaPrefs.DEFAULT_MAX_PRODUCT_IMAGES} صور")
        }
        val processed = MediaProcessor.processImageFromFile(file, MediaProcessor.PRODUCT_MAX_DIMENSION_PX)
        saveProcessedAsset(
            ownerType = MediaOwnerType.PRODUCT.name,
            ownerId = productId,
            processed = processed,
            displayName = displayName.ifBlank { file.name },
            actor = actor,
            maxAllowed = MediaPrefs.DEFAULT_MAX_PRODUCT_IMAGES,
            limitMessage = "الحد الأقصى لصور المنتج هو ${MediaPrefs.DEFAULT_MAX_PRODUCT_IMAGES} صور",
            auditAction = "إضافة صورة منتج"
        )
    }

    suspend fun addProductImageBytes(
        productId: String,
        sourceBytes: ByteArray,
        displayName: String = "product_image.jpg",
        currentUser: UserEntity?
    ): MediaAssetEntity = withContext(Dispatchers.IO) {
        val actor = requireAuthorized(currentUser, Permissions.PRODUCTS_EDIT, "إضافة صورة للمنتج")
        ensureMediaEnabled()
        val existingCount = db.mediaDao().countLiveAssetsForOwner(MediaOwnerType.PRODUCT.name, productId)
        if (existingCount >= MediaPrefs.DEFAULT_MAX_PRODUCT_IMAGES) {
            throw IllegalStateException("الحد الأقصى لصور المنتج هو ${MediaPrefs.DEFAULT_MAX_PRODUCT_IMAGES} صور")
        }
        val processed = MediaProcessor.processImageBytes(sourceBytes, MediaProcessor.PRODUCT_MAX_DIMENSION_PX)
        saveProcessedAsset(
            ownerType = MediaOwnerType.PRODUCT.name,
            ownerId = productId,
            processed = processed,
            displayName = displayName,
            actor = actor,
            maxAllowed = MediaPrefs.DEFAULT_MAX_PRODUCT_IMAGES,
            limitMessage = "الحد الأقصى لصور المنتج هو ${MediaPrefs.DEFAULT_MAX_PRODUCT_IMAGES} صور",
            auditAction = "إضافة صورة منتج"
        )
    }

    suspend fun setPrimaryProductImage(
        productId: String,
        assetId: String,
        currentUser: UserEntity?
    ) {
        val actor = requireAuthorized(currentUser, Permissions.PRODUCTS_EDIT, "تعيين الصورة الرئيسية للمنتج")
        val now = clock()
        val devId = deviceIdProvider()
        db.withTransaction {
            val assets = db.mediaDao().getAssetsForOwner(MediaOwnerType.PRODUCT.name, productId)
            if (assets.none { it.id == assetId }) {
                throw IllegalArgumentException("الصورة غير موجودة لهذا المنتج")
            }
            assets.forEach { a ->
                val shouldBePrimary = a.id == assetId
                if (a.isPrimary != shouldBePrimary) {
                    db.mediaDao().updateAsset(
                        a.copy(isPrimary = shouldBePrimary, updatedAt = now, deviceId = devId)
                    )
                }
            }
            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = actor.id,
                    userName = actor.fullName,
                    action = "تعيين صورة رئيسية",
                    details = "منتج=$productId، وسيط=$assetId",
                    timestamp = now
                )
            )
        }
    }

    suspend fun reorderOwnerAssets(
        ownerType: String,
        ownerId: String,
        orderedAssetIds: List<String>,
        currentUser: UserEntity?
    ) {
        val requiredPerm = when (ownerType) {
            MediaOwnerType.PURCHASE.name -> Permissions.PURCHASES_MANAGE
            MediaOwnerType.DAMAGE.name -> Permissions.INVENTORY_ADJUST
            else -> Permissions.PRODUCTS_EDIT
        }
        requireAuthorized(currentUser, requiredPerm, "إعادة ترتيب الوسائط")
        val now = clock()
        val devId = deviceIdProvider()
        db.withTransaction {
            val current = db.mediaDao().getAssetsForOwner(ownerType, ownerId)
            val byId = current.associateBy { it.id }
            val ordered = mutableListOf<MediaAssetEntity>()
            orderedAssetIds.distinct().forEach { id -> byId[id]?.let { ordered.add(it) } }
            current.forEach { a -> if (ordered.none { it.id == a.id }) ordered.add(a) }
            ordered.forEachIndexed { idx, asset ->
                if (asset.sortOrder != idx) {
                    db.mediaDao().updateAsset(
                        asset.copy(sortOrder = idx, updatedAt = now, deviceId = devId)
                    )
                }
            }
        }
    }

    suspend fun deleteProductImage(
        assetId: String,
        currentUser: UserEntity?
    ) {
        val actor = requireAuthorized(currentUser, Permissions.PRODUCTS_EDIT, "حذف صورة المنتج")
        softDeleteAssetInternal(assetId, MediaOwnerType.PRODUCT.name, actor, "حذف صورة منتج")
    }

    suspend fun softDeleteAllMediaForProduct(
        productId: String,
        actor: UserEntity? = null
    ) {
        val now = clock()
        val devId = deviceIdProvider()
        val existing = db.mediaDao().getAssetsForOwner(MediaOwnerType.PRODUCT.name, productId)
        if (existing.isEmpty()) return
        db.mediaDao().softDeleteAllForOwner(MediaOwnerType.PRODUCT.name, productId, now, devId)
        if (actor != null) {
            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = actor.id,
                    userName = actor.fullName,
                    action = "تعطيل صور منتج",
                    details = "منتج=$productId، عدد=${existing.size}",
                    timestamp = now
                )
            )
        }
    }

    // -------------------------------------------------------------------------
    // Purchase Documents (PURCHASES_MANAGE, max 10 configurable)
    // -------------------------------------------------------------------------

    fun observePurchaseDocs(purchaseId: String): Flow<List<MediaAssetEntity>> =
        db.mediaDao().getAssetsForOwnerFlow(MediaOwnerType.PURCHASE.name, purchaseId)

    fun observePurchaseDocCounts(): Flow<Map<String, Int>> =
        db.mediaDao().getOwnerMediaCountsFlow(MediaOwnerType.PURCHASE.name)
            .map { rows -> rows.associate { it.ownerId to it.docCount } }

    suspend fun getPurchaseDocCounts(): Map<String, Int> =
        db.mediaDao().getOwnerMediaCounts(MediaOwnerType.PURCHASE.name)
            .associate { it.ownerId to it.docCount }

    suspend fun getPurchaseDocs(purchaseId: String, currentUser: UserEntity?): List<MediaAssetEntity> {
        requireAuthorized(currentUser, Permissions.PURCHASES_MANAGE, "عرض مستندات فاتورة الشراء")
        return db.mediaDao().getAssetsForOwner(MediaOwnerType.PURCHASE.name, purchaseId)
    }

    suspend fun addPurchaseImageFromUri(
        context: Context,
        purchaseId: String,
        uri: Uri,
        displayName: String = "",
        currentUser: UserEntity?
    ): MediaAssetEntity = withContext(Dispatchers.IO) {
        val actor = requireAuthorized(currentUser, Permissions.PURCHASES_MANAGE, "إضافة صورة مستند شراء")
        ensureMediaEnabled()
        val maxDocs = prefs?.maxPurchaseDocs ?: MediaPrefs.DEFAULT_MAX_PURCHASE_DOCS
        val existingCount = db.mediaDao().countLiveAssetsForOwner(MediaOwnerType.PURCHASE.name, purchaseId)
        if (existingCount >= maxDocs) {
            throw IllegalStateException("الحد الأقصى لمستندات الفاتورة هو $maxDocs ملفات")
        }
        val processed = MediaProcessor.processImageFromUri(context, uri, MediaProcessor.DOCUMENT_MAX_DIMENSION_PX)
        saveProcessedAsset(
            ownerType = MediaOwnerType.PURCHASE.name,
            ownerId = purchaseId,
            processed = processed,
            displayName = displayName.ifBlank { "invoice_page.jpg" },
            actor = actor,
            maxAllowed = maxDocs,
            limitMessage = "الحد الأقصى لمستندات الفاتورة هو $maxDocs ملفات",
            auditAction = "إضافة مستند شراء"
        )
    }

    suspend fun addPurchaseImageFromFile(
        purchaseId: String,
        file: File,
        displayName: String = "",
        currentUser: UserEntity?
    ): MediaAssetEntity = withContext(Dispatchers.IO) {
        val actor = requireAuthorized(currentUser, Permissions.PURCHASES_MANAGE, "إضافة صورة مستند شراء")
        ensureMediaEnabled()
        val maxDocs = prefs?.maxPurchaseDocs ?: MediaPrefs.DEFAULT_MAX_PURCHASE_DOCS
        val existingCount = db.mediaDao().countLiveAssetsForOwner(MediaOwnerType.PURCHASE.name, purchaseId)
        if (existingCount >= maxDocs) {
            throw IllegalStateException("الحد الأقصى لمستندات الفاتورة هو $maxDocs ملفات")
        }
        val processed = MediaProcessor.processImageFromFile(file, MediaProcessor.DOCUMENT_MAX_DIMENSION_PX)
        saveProcessedAsset(
            ownerType = MediaOwnerType.PURCHASE.name,
            ownerId = purchaseId,
            processed = processed,
            displayName = displayName.ifBlank { file.name },
            actor = actor,
            maxAllowed = maxDocs,
            limitMessage = "الحد الأقصى لمستندات الفاتورة هو $maxDocs ملفات",
            auditAction = "إضافة مستند شراء"
        )
    }

    suspend fun addPurchaseImageBytes(
        purchaseId: String,
        sourceBytes: ByteArray,
        displayName: String = "invoice_page.jpg",
        currentUser: UserEntity?
    ): MediaAssetEntity = withContext(Dispatchers.IO) {
        val actor = requireAuthorized(currentUser, Permissions.PURCHASES_MANAGE, "إضافة صورة مستند شراء")
        ensureMediaEnabled()
        val maxDocs = prefs?.maxPurchaseDocs ?: MediaPrefs.DEFAULT_MAX_PURCHASE_DOCS
        val existingCount = db.mediaDao().countLiveAssetsForOwner(MediaOwnerType.PURCHASE.name, purchaseId)
        if (existingCount >= maxDocs) {
            throw IllegalStateException("الحد الأقصى لمستندات الفاتورة هو $maxDocs ملفات")
        }
        val processed = MediaProcessor.processImageBytes(sourceBytes, MediaProcessor.DOCUMENT_MAX_DIMENSION_PX)
        saveProcessedAsset(
            ownerType = MediaOwnerType.PURCHASE.name,
            ownerId = purchaseId,
            processed = processed,
            displayName = displayName,
            actor = actor,
            maxAllowed = maxDocs,
            limitMessage = "الحد الأقصى لمستندات الفاتورة هو $maxDocs ملفات",
            auditAction = "إضافة مستند شراء"
        )
    }

    suspend fun addPurchasePdfFromUri(
        context: Context,
        purchaseId: String,
        uri: Uri,
        displayName: String = "",
        currentUser: UserEntity?
    ): MediaAssetEntity = withContext(Dispatchers.IO) {
        val actor = requireAuthorized(currentUser, Permissions.PURCHASES_MANAGE, "إضافة مستند PDF لفاتورة الشراء")
        ensureMediaEnabled()
        val maxDocs = prefs?.maxPurchaseDocs ?: MediaPrefs.DEFAULT_MAX_PURCHASE_DOCS
        val existingCount = db.mediaDao().countLiveAssetsForOwner(MediaOwnerType.PURCHASE.name, purchaseId)
        if (existingCount >= maxDocs) {
            throw IllegalStateException("الحد الأقصى لمستندات الفاتورة هو $maxDocs ملفات")
        }
        val processed = MediaProcessor.processPdfFromUri(context, uri, MediaProcessor.MAX_PDF_BYTES)
        saveProcessedAsset(
            ownerType = MediaOwnerType.PURCHASE.name,
            ownerId = purchaseId,
            processed = processed,
            displayName = displayName.ifBlank { "supplier_invoice.pdf" },
            actor = actor,
            maxAllowed = maxDocs,
            limitMessage = "الحد الأقصى لمستندات الفاتورة هو $maxDocs ملفات",
            auditAction = "إضافة PDF شراء"
        )
    }

    suspend fun addPurchasePdfBytes(
        context: Context,
        purchaseId: String,
        pdfBytes: ByteArray,
        displayName: String = "supplier_invoice.pdf",
        currentUser: UserEntity?
    ): MediaAssetEntity = withContext(Dispatchers.IO) {
        val actor = requireAuthorized(currentUser, Permissions.PURCHASES_MANAGE, "إضافة مستند PDF لفاتورة الشراء")
        ensureMediaEnabled()
        val maxDocs = prefs?.maxPurchaseDocs ?: MediaPrefs.DEFAULT_MAX_PURCHASE_DOCS
        val existingCount = db.mediaDao().countLiveAssetsForOwner(MediaOwnerType.PURCHASE.name, purchaseId)
        if (existingCount >= maxDocs) {
            throw IllegalStateException("الحد الأقصى لمستندات الفاتورة هو $maxDocs ملفات")
        }
        val processed = MediaProcessor.processPdfBytes(context, pdfBytes, MediaProcessor.MAX_PDF_BYTES)
        saveProcessedAsset(
            ownerType = MediaOwnerType.PURCHASE.name,
            ownerId = purchaseId,
            processed = processed,
            displayName = displayName,
            actor = actor,
            maxAllowed = maxDocs,
            limitMessage = "الحد الأقصى لمستندات الفاتورة هو $maxDocs ملفات",
            auditAction = "إضافة PDF شراء"
        )
    }

    suspend fun deletePurchaseDoc(
        assetId: String,
        currentUser: UserEntity?
    ) {
        val actor = requireAuthorized(currentUser, Permissions.PURCHASES_MANAGE, "حذف مستند فاتورة الشراء")
        softDeleteAssetInternal(assetId, MediaOwnerType.PURCHASE.name, actor, "حذف مستند شراء")
    }

    // -------------------------------------------------------------------------
    // Damaged Stock Event Images (INVENTORY_ADJUST, max 3 per event)
    // -------------------------------------------------------------------------

    fun observeDamageImages(damageEntryId: String): Flow<List<MediaAssetEntity>> =
        db.mediaDao().getAssetsForOwnerFlow(MediaOwnerType.DAMAGE.name, damageEntryId)

    fun observeDamageImageCounts(): Flow<Map<String, Int>> =
        db.mediaDao().getOwnerMediaCountsFlow(MediaOwnerType.DAMAGE.name)
            .map { rows -> rows.associate { it.ownerId to it.docCount } }

    suspend fun getDamageImageCounts(): Map<String, Int> =
        db.mediaDao().getOwnerMediaCounts(MediaOwnerType.DAMAGE.name)
            .associate { it.ownerId to it.docCount }

    suspend fun getDamageImages(damageEntryId: String, currentUser: UserEntity?): List<MediaAssetEntity> {
        requireAuthorized(currentUser, Permissions.INVENTORY_ADJUST, "عرض صور التالف")
        return db.mediaDao().getAssetsForOwner(MediaOwnerType.DAMAGE.name, damageEntryId)
    }

    suspend fun addDamageImageFromUri(
        context: Context,
        damageEntryId: String,
        uri: Uri,
        displayName: String = "",
        currentUser: UserEntity?
    ): MediaAssetEntity = withContext(Dispatchers.IO) {
        val actor = requireAuthorized(currentUser, Permissions.INVENTORY_ADJUST, "إضافة صورة لحدث تالف")
        ensureMediaEnabled()
        val existingCount = db.mediaDao().countLiveAssetsForOwner(MediaOwnerType.DAMAGE.name, damageEntryId)
        if (existingCount >= MediaPrefs.DEFAULT_MAX_PRODUCT_IMAGES) {
            throw IllegalStateException("الحد الأقصى لصور حدث التالف هو ${MediaPrefs.DEFAULT_MAX_PRODUCT_IMAGES} صور")
        }
        val processed = MediaProcessor.processImageFromUri(context, uri, MediaProcessor.PRODUCT_MAX_DIMENSION_PX)
        saveProcessedAsset(
            ownerType = MediaOwnerType.DAMAGE.name,
            ownerId = damageEntryId,
            processed = processed,
            displayName = displayName,
            actor = actor,
            maxAllowed = MediaPrefs.DEFAULT_MAX_PRODUCT_IMAGES,
            limitMessage = "الحد الأقصى لصور حدث التالف هو ${MediaPrefs.DEFAULT_MAX_PRODUCT_IMAGES} صور",
            auditAction = "إضافة صورة تالف"
        )
    }

    suspend fun addDamageImageFromBytes(
        damageEntryId: String,
        sourceBytes: ByteArray,
        displayName: String = "",
        currentUser: UserEntity?
    ): MediaAssetEntity = withContext(Dispatchers.IO) {
        val actor = requireAuthorized(currentUser, Permissions.INVENTORY_ADJUST, "إضافة صورة لحدث تالف")
        ensureMediaEnabled()
        val existingCount = db.mediaDao().countLiveAssetsForOwner(MediaOwnerType.DAMAGE.name, damageEntryId)
        if (existingCount >= MediaPrefs.DEFAULT_MAX_PRODUCT_IMAGES) {
            throw IllegalStateException("الحد الأقصى لصور حدث التالف هو ${MediaPrefs.DEFAULT_MAX_PRODUCT_IMAGES} صور")
        }
        val processed = MediaProcessor.processImageBytes(sourceBytes, MediaProcessor.PRODUCT_MAX_DIMENSION_PX)
        saveProcessedAsset(
            ownerType = MediaOwnerType.DAMAGE.name,
            ownerId = damageEntryId,
            processed = processed,
            displayName = displayName,
            actor = actor,
            maxAllowed = MediaPrefs.DEFAULT_MAX_PRODUCT_IMAGES,
            limitMessage = "الحد الأقصى لصور حدث التالف هو ${MediaPrefs.DEFAULT_MAX_PRODUCT_IMAGES} صور",
            auditAction = "إضافة صورة تالف"
        )
    }

    suspend fun deleteDamageImage(
        assetId: String,
        currentUser: UserEntity?
    ) {
        val actor = requireAuthorized(currentUser, Permissions.INVENTORY_ADJUST, "حذف صورة حدث تالف")
        softDeleteAssetInternal(assetId, MediaOwnerType.DAMAGE.name, actor, "حذف صورة تالف")
    }

    // -------------------------------------------------------------------------
    // Shared Internal Helpers
    // -------------------------------------------------------------------------

    private suspend fun ensureMediaEnabled() {
        val enabled = db.storeSettingsDao().getSettings()?.mediaEnabled == true
        if (!enabled) {
            throw IllegalStateException("ميزة الوسائط غير مفعّلة حالياً في إعدادات المتجر")
        }
    }

    private suspend fun saveProcessedAsset(
        ownerType: String,
        ownerId: String,
        processed: ProcessedMedia,
        displayName: String,
        actor: UserEntity,
        maxAllowed: Int,
        limitMessage: String,
        auditAction: String
    ): MediaAssetEntity {
        val now = clock()
        val devId = deviceIdProvider()

        // 1. Write content-addressed files atomically BEFORE DB commit (dedupe by hash)
        if (!storage.hasFull(processed.fullHash)) {
            storage.writeFullBytes(processed.fullHash, processed.fullBytes)
        }
        if (!storage.hasThumb(processed.thumbHash)) {
            storage.writeThumbBytes(processed.thumbHash, processed.thumbBytes)
        }

        // 2. Persist metadata & local state atomically inside Room transaction
        val created = db.withTransaction {
            val current = db.mediaDao().getAssetsForOwner(ownerType, ownerId)
            if (current.size >= maxAllowed) {
                throw IllegalStateException(limitMessage)
            }
            val nextSort = (current.maxOfOrNull { it.sortOrder } ?: -1) + 1
            val isPrimary = ownerType == MediaOwnerType.PRODUCT.name && current.none { it.isPrimary }
            val entity = MediaAssetEntity(
                id = UUID.randomUUID().toString(),
                ownerType = ownerType,
                ownerId = ownerId,
                kind = if (processed.mime == "application/pdf") MediaKind.PDF.name else MediaKind.IMAGE.name,
                sortOrder = nextSort,
                isPrimary = isPrimary,
                mime = processed.mime,
                sizeBytes = processed.sizeBytes,
                width = processed.width,
                height = processed.height,
                pageCount = processed.pageCount,
                contentHash = processed.fullHash,
                thumbHash = processed.thumbHash,
                displayName = displayName.take(120),
                createdAt = now,
                createdBy = actor.id,
                updatedAt = now,
                deleted = false,
                deviceId = devId
            )
            db.mediaDao().upsertAsset(entity)

            val prevFull = db.mediaDao().getLocalState(processed.fullHash)
            db.mediaDao().upsertLocalState(
                MediaLocalStateEntity(
                    hash = processed.fullHash,
                    hasFull = true,
                    hasThumb = prevFull?.hasThumb ?: false,
                    uploadedFull = prevFull?.uploadedFull ?: false,
                    uploadedThumb = prevFull?.uploadedThumb ?: false,
                    lastAccess = now,
                    error = null,
                    sizeBytes = processed.sizeBytes
                )
            )
            val prevThumb = db.mediaDao().getLocalState(processed.thumbHash)
            db.mediaDao().upsertLocalState(
                MediaLocalStateEntity(
                    hash = processed.thumbHash,
                    hasFull = prevThumb?.hasFull ?: false,
                    hasThumb = true,
                    uploadedFull = prevThumb?.uploadedFull ?: false,
                    uploadedThumb = prevThumb?.uploadedThumb ?: false,
                    lastAccess = now,
                    error = null,
                    sizeBytes = prevThumb?.sizeBytes ?: processed.thumbBytes.size.toLong()
                )
            )

            // Audit log stores metadata ONLY (never file bytes or base64!)
            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = actor.id,
                    userName = actor.fullName,
                    action = auditAction,
                    details = "المالك=$ownerType:$ownerId، النوع=${entity.kind}، الحجم=${entity.sizeBytes}B، صفحات=${entity.pageCount}، بصمة=${entity.contentHash.take(12)}",
                    timestamp = now
                )
            )
            entity
        }

        // Enforce LRU cache limit on full files (never removes thumbs)
        evictFullCacheIfNeeded()
        return created
    }

    private suspend fun softDeleteAssetInternal(
        assetId: String,
        expectedOwnerType: String,
        actor: UserEntity,
        auditAction: String
    ) {
        val now = clock()
        val devId = deviceIdProvider()
        db.withTransaction {
            val existing = db.mediaDao().getAssetById(assetId)
                ?: throw IllegalArgumentException("الوسيط غير موجود")
            if (existing.ownerType != expectedOwnerType) {
                throw IllegalArgumentException("نوع مالك الوسيط غير مطابق")
            }
            if (existing.deleted) return@withTransaction

            db.mediaDao().softDeleteAsset(existing.id, now, devId)

            // Promote next remaining image to primary automatically for products
            if (existing.ownerType == MediaOwnerType.PRODUCT.name && existing.isPrimary) {
                val remaining = db.mediaDao().getAssetsForOwner(existing.ownerType, existing.ownerId)
                val nextPrimary = remaining.firstOrNull()
                if (nextPrimary != null && !nextPrimary.isPrimary) {
                    db.mediaDao().updateAsset(
                        nextPrimary.copy(isPrimary = true, updatedAt = now, deviceId = devId)
                    )
                }
            }

            db.auditLogDao().insertLog(
                AuditLogEntity(
                    userId = actor.id,
                    userName = actor.fullName,
                    action = auditAction,
                    details = "المالك=${existing.ownerType}:${existing.ownerId}، وسيط=${existing.id}، بصمة=${existing.contentHash.take(12)}",
                    timestamp = now
                )
            )
        }
    }

    // -------------------------------------------------------------------------
    // Local Cache Management (LRU eviction of FULL files ONLY; thumbs preserved!)
    // -------------------------------------------------------------------------

    suspend fun evictFullCacheIfNeeded(maxBytesOverride: Long? = null): Long = withContext(Dispatchers.IO) {
        val maxBytes = maxBytesOverride ?: prefs?.maxFullCacheBytes ?: MediaPrefs.DEFAULT_MAX_FULL_CACHE_BYTES
        val states = db.mediaDao().getCachedFullStatesByLru()
        var currentTotal = storage.totalFullBytes()
        if (currentTotal <= maxBytes) return@withContext 0L

        var freed = 0L
        for (state in states) {
            if (currentTotal <= maxBytes) break
            // Never evict a file that has not yet been uploaded to Drive!
            if (!state.uploadedFull && prefs != null) continue
            val f = storage.fullFileOrNull(state.hash)
            val fLen = f?.length() ?: 0L
            if (f != null && f.delete()) {
                freed += fLen
                currentTotal -= fLen
                db.mediaDao().updateHasFull(state.hash, hasFull = false, sizeBytes = state.sizeBytes, now = clock())
            }
        }
        freed
    }

    /**
     * تنظيف الكاش المحلي للصور الكاملة المرفوعة (أو الكل عند طلب المستخدم مع إبقاء المصغّرات وغير المرفوعة لحماية البيانات).
     */
    suspend fun clearFullCache(includeNonUploaded: Boolean = false): Long = withContext(Dispatchers.IO) {
        val states = db.mediaDao().getAllLocalStates()
        var freed = 0L
        for (state in states) {
            if (!state.hasFull) continue
            if (!includeNonUploaded && !state.uploadedFull) continue
            val f = storage.fullFileOrNull(state.hash)
            if (f != null) {
                val len = f.length()
                if (f.delete()) {
                    freed += len
                    db.mediaDao().updateHasFull(state.hash, hasFull = false, sizeBytes = state.sizeBytes, now = clock())
                }
            } else {
                db.mediaDao().updateHasFull(state.hash, hasFull = false, sizeBytes = state.sizeBytes, now = clock())
            }
        }
        storage.cleanupTempFiles()
        freed
    }

    suspend fun getCacheStats(): MediaCacheStats = withContext(Dispatchers.IO) {
        val live = db.mediaDao().getAllLiveAssetsSync()
        val prodImgs = live.count { it.ownerType == MediaOwnerType.PRODUCT.name }
        val purchDocs = live.filter { it.ownerType == MediaOwnerType.PURCHASE.name }
        val damageImgs = live.count { it.ownerType == MediaOwnerType.DAMAGE.name }
        val purchImgs = purchDocs.count { it.kind == MediaKind.IMAGE.name }
        val purchPdfs = purchDocs.count { it.kind == MediaKind.PDF.name }

        val fullHashes = live.mapNotNull { it.contentHash.takeIf { h -> h.isNotBlank() } }.toSet()
        val thumbHashes = live.mapNotNull { it.thumbHash.takeIf { h -> h.isNotBlank() } }.toSet()
        val localMap = db.mediaDao().getAllLocalStates().associateBy { it.hash }

        val missingFull = fullHashes.count { h -> !storage.hasFull(h) }
        val missingThumb = thumbHashes.count { h -> !storage.hasThumb(h) }
        val pendingFull = fullHashes.count { h -> storage.hasFull(h) && localMap[h]?.uploadedFull != true }
        val pendingThumb = thumbHashes.count { h -> storage.hasThumb(h) && localMap[h]?.uploadedThumb != true }
        val errored = localMap.values.count { !it.error.isNullOrBlank() }

        MediaCacheStats(
            productImageCount = prodImgs,
            purchaseDocCount = purchDocs.size,
            purchaseImageCount = purchImgs,
            purchasePdfCount = purchPdfs,
            fullDiskBytes = storage.totalFullBytes(),
            thumbDiskBytes = storage.totalThumbBytes(),
            missingLocalFullCount = missingFull,
            missingLocalThumbCount = missingThumb,
            pendingUploadCount = pendingFull + pendingThumb,
            erroredCount = errored,
            damageImageCount = damageImgs
        )
    }
}
