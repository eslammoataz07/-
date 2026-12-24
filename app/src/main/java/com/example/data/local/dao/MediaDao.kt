package com.example.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.example.data.model.MediaAssetEntity
import com.example.data.model.MediaLocalStateEntity
import com.example.data.model.OwnerMediaCountRow
import com.example.data.model.ProductContentHashRow
import com.example.data.model.ProductThumbRow
import kotlinx.coroutines.flow.Flow

@Dao
interface MediaDao {

    // -------------------------------------------------------------------------
    // Synced Metadata: media_assets
    // -------------------------------------------------------------------------

    @Query(
        """
        SELECT * FROM media_assets
        WHERE ownerType = :ownerType AND ownerId = :ownerId AND deleted = 0
        ORDER BY isPrimary DESC, sortOrder ASC, createdAt ASC, id ASC
        """
    )
    suspend fun getAssetsForOwner(ownerType: String, ownerId: String): List<MediaAssetEntity>

    @Query(
        """
        SELECT * FROM media_assets
        WHERE ownerType = :ownerType AND ownerId = :ownerId AND deleted = 0
        ORDER BY isPrimary DESC, sortOrder ASC, createdAt ASC, id ASC
        """
    )
    fun getAssetsForOwnerFlow(ownerType: String, ownerId: String): Flow<List<MediaAssetEntity>>

    @Query(
        """
        SELECT * FROM media_assets
        WHERE ownerType = :ownerType AND ownerId = :ownerId
        ORDER BY isPrimary DESC, sortOrder ASC, createdAt ASC, id ASC
        """
    )
    suspend fun getAssetsForOwnerIncludingDeleted(ownerType: String, ownerId: String): List<MediaAssetEntity>

    @Query("SELECT * FROM media_assets WHERE id = :id LIMIT 1")
    suspend fun getAssetById(id: String): MediaAssetEntity?

    @Query("SELECT * FROM media_assets")
    suspend fun getAllAssetsIncludingDeletedSync(): List<MediaAssetEntity>

    @Query("SELECT * FROM media_assets WHERE deleted = 0")
    suspend fun getAllLiveAssetsSync(): List<MediaAssetEntity>

    @Query("SELECT * FROM media_assets WHERE deleted = 0")
    fun getAllLiveAssetsFlow(): Flow<List<MediaAssetEntity>>

    @Query("SELECT * FROM media_assets WHERE ownerType = :ownerType AND deleted = 0")
    suspend fun getAllLiveAssetsForOwnerType(ownerType: String): List<MediaAssetEntity>

    @Query("SELECT DISTINCT ownerId FROM media_assets WHERE ownerType = 'PRODUCT' AND deleted = 0 AND thumbHash != ''")
    suspend fun getProductIdsWithMedia(): List<String>

    /**
     * استعلام واحد يُعيد خريطة (productId -> thumbHash) لكل المنتجات التي لها صور نشطة،
     * دون أي استعلام لكل صف (N+1) حتى مع 10 آلاف صنف.
     */
    @Query(
        """
        SELECT ownerId, thumbHash FROM media_assets
        WHERE ownerType = 'PRODUCT' AND deleted = 0 AND thumbHash != ''
        ORDER BY ownerId ASC, isPrimary DESC, sortOrder ASC, createdAt ASC, id ASC
        """
    )
    suspend fun getAllProductThumbRows(): List<ProductThumbRow>

    @Query(
        """
        SELECT ownerId, thumbHash FROM media_assets
        WHERE ownerType = 'PRODUCT' AND deleted = 0 AND thumbHash != ''
        ORDER BY ownerId ASC, isPrimary DESC, sortOrder ASC, createdAt ASC, id ASC
        """
    )
    fun getAllProductThumbRowsFlow(): Flow<List<ProductThumbRow>>

    @Query(
        """
        SELECT ownerId, contentHash FROM media_assets
        WHERE ownerType = 'PRODUCT' AND deleted = 0 AND contentHash != ''
        ORDER BY ownerId ASC, isPrimary DESC, sortOrder ASC, createdAt ASC, id ASC
        """
    )
    suspend fun getAllProductContentHashRows(): List<ProductContentHashRow>

    @Query(
        """
        SELECT ownerId, COUNT(*) AS docCount FROM media_assets
        WHERE ownerType = :ownerType AND deleted = 0
        GROUP BY ownerId
        """
    )
    suspend fun getOwnerMediaCounts(ownerType: String): List<OwnerMediaCountRow>

    @Query(
        """
        SELECT ownerId, COUNT(*) AS docCount FROM media_assets
        WHERE ownerType = :ownerType AND deleted = 0
        GROUP BY ownerId
        """
    )
    fun getOwnerMediaCountsFlow(ownerType: String): Flow<List<OwnerMediaCountRow>>

    @Query("SELECT COUNT(*) FROM media_assets WHERE ownerType = :ownerType AND ownerId = :ownerId AND deleted = 0")
    suspend fun countLiveAssetsForOwner(ownerType: String, ownerId: String): Int

    @Query("SELECT COUNT(*) FROM media_assets WHERE deleted = 0 AND (contentHash = :hash OR thumbHash = :hash)")
    suspend fun countLiveReferencesToHash(hash: String): Int

    @Query("SELECT MAX(updatedAt) FROM media_assets WHERE deleted = 1 AND (contentHash = :hash OR thumbHash = :hash)")
    suspend fun getLatestDeletedAtForHash(hash: String): Long?

    @Query(
        """
        SELECT DISTINCT contentHash FROM media_assets
        WHERE deleted = 1 AND contentHash != ''
        """
    )
    suspend fun getDeletedContentHashes(): List<String>

    @Query(
        """
        SELECT DISTINCT thumbHash FROM media_assets
        WHERE deleted = 1 AND thumbHash != ''
        """
    )
    suspend fun getDeletedThumbHashes(): List<String>

    @Query("SELECT DISTINCT contentHash FROM media_assets WHERE deleted = 0 AND contentHash != ''")
    suspend fun getLiveContentHashes(): List<String>

    @Query("SELECT DISTINCT thumbHash FROM media_assets WHERE deleted = 0 AND thumbHash != ''")
    suspend fun getLiveThumbHashes(): List<String>

    @Query("SELECT * FROM media_assets WHERE deleted = 0 AND contentHash = :hash")
    suspend fun getLiveAssetsByContentHash(hash: String): List<MediaAssetEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAsset(asset: MediaAssetEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAssets(assets: List<MediaAssetEntity>)

    @Update
    suspend fun updateAsset(asset: MediaAssetEntity)

    @Query("UPDATE media_assets SET deleted = 1, isPrimary = 0, updatedAt = :updatedAt, deviceId = :deviceId WHERE id = :id")
    suspend fun softDeleteAsset(id: String, updatedAt: Long, deviceId: String?)

    @Query("UPDATE media_assets SET deleted = 1, isPrimary = 0, updatedAt = :updatedAt, deviceId = :deviceId WHERE ownerType = :ownerType AND ownerId = :ownerId AND deleted = 0")
    suspend fun softDeleteAllForOwner(ownerType: String, ownerId: String, updatedAt: Long, deviceId: String?)

    @Query("DELETE FROM media_assets WHERE id = :id")
    suspend fun deleteAssetPermanently(id: String)

    @Query("DELETE FROM media_assets")
    suspend fun deleteAllAssets()

    // -------------------------------------------------------------------------
    // Local-Only State: media_local_state
    // -------------------------------------------------------------------------

    @Query("SELECT * FROM media_local_state WHERE hash = :hash LIMIT 1")
    suspend fun getLocalState(hash: String): MediaLocalStateEntity?

    @Query("SELECT * FROM media_local_state")
    suspend fun getAllLocalStates(): List<MediaLocalStateEntity>

    @Query("SELECT * FROM media_local_state WHERE hash IN (:hashes)")
    suspend fun getLocalStates(hashes: List<String>): List<MediaLocalStateEntity>

    @Query("SELECT * FROM media_local_state WHERE error IS NOT NULL AND error != ''")
    suspend fun getErroredStates(): List<MediaLocalStateEntity>

    @Query("SELECT * FROM media_local_state WHERE error IS NOT NULL AND error != ''")
    fun getErroredStatesFlow(): Flow<List<MediaLocalStateEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLocalState(state: MediaLocalStateEntity)

    @Query("UPDATE media_local_state SET hasFull = :hasFull, sizeBytes = CASE WHEN :sizeBytes > 0 THEN :sizeBytes ELSE sizeBytes END, lastAccess = :now WHERE hash = :hash")
    suspend fun updateHasFull(hash: String, hasFull: Boolean, sizeBytes: Long, now: Long)

    @Query("UPDATE media_local_state SET hasThumb = :hasThumb, lastAccess = :now WHERE hash = :hash")
    suspend fun updateHasThumb(hash: String, hasThumb: Boolean, now: Long)

    @Query("UPDATE media_local_state SET uploadedFull = :uploaded, error = CASE WHEN :uploaded = 1 THEN NULL ELSE error END, retryCount = CASE WHEN :uploaded = 1 THEN 0 ELSE retryCount END WHERE hash = :hash")
    suspend fun markUploadedFull(hash: String, uploaded: Boolean)

    @Query("UPDATE media_local_state SET uploadedThumb = :uploaded, error = CASE WHEN :uploaded = 1 THEN NULL ELSE error END, retryCount = CASE WHEN :uploaded = 1 THEN 0 ELSE retryCount END WHERE hash = :hash")
    suspend fun markUploadedThumb(hash: String, uploaded: Boolean)

    @Query("UPDATE media_local_state SET error = :error, retryCount = retryCount + 1, lastAttemptAt = :now WHERE hash = :hash")
    suspend fun markError(hash: String, error: String?, now: Long)

    @Query("UPDATE media_local_state SET error = NULL, retryCount = 0 WHERE hash = :hash")
    suspend fun clearError(hash: String)

    @Query("UPDATE media_local_state SET error = NULL, retryCount = 0 WHERE error IS NOT NULL")
    suspend fun clearAllErrors()

    @Query("UPDATE media_local_state SET lastAccess = :now WHERE hash = :hash")
    suspend fun touchLastAccess(hash: String, now: Long)

    @Query("SELECT * FROM media_local_state WHERE hasFull = 1 AND uploadedFull = 0")
    suspend fun getPendingUploadFullStates(): List<MediaLocalStateEntity>

    @Query("SELECT * FROM media_local_state WHERE hasThumb = 1 AND uploadedThumb = 0")
    suspend fun getPendingUploadThumbStates(): List<MediaLocalStateEntity>

    @Query("SELECT * FROM media_local_state WHERE hasFull = 1 ORDER BY lastAccess ASC")
    suspend fun getCachedFullStatesByLru(): List<MediaLocalStateEntity>

    @Query("SELECT COALESCE(SUM(sizeBytes), 0) FROM media_local_state WHERE hasFull = 1")
    suspend fun getTotalFullCacheBytes(): Long

    @Query("DELETE FROM media_local_state WHERE hash = :hash")
    suspend fun deleteLocalState(hash: String)

    @Query("DELETE FROM media_local_state")
    suspend fun deleteAllLocalStates()
}
