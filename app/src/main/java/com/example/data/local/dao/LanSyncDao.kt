package com.example.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.example.data.model.LanPeerEntity
import com.example.data.model.LanRejectedOperationEntity
import com.example.data.model.LanSyncLogEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface LanSyncDao {

    // --- LAN Sync Log (Append-Only Journal) ---

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertLogIgnore(entry: LanSyncLogEntity): Long

    @Query("SELECT EXISTS(SELECT 1 FROM lan_sync_log WHERE eventKey = :eventKey)")
    suspend fun hasEventKey(eventKey: String): Boolean

    @Query("SELECT COALESCE(MAX(lanSeq), 0) FROM lan_sync_log")
    suspend fun getMaxLanSeq(): Long

    @Query(
        """
        SELECT * FROM lan_sync_log
        WHERE lanSeq > :sinceHubSeq AND originDeviceId != :excludeDeviceId
        ORDER BY lanSeq ASC
        LIMIT :limit
        """
    )
    suspend fun getEntriesForPeer(
        sinceHubSeq: Long,
        excludeDeviceId: String,
        limit: Int
    ): List<LanSyncLogEntity>

    @Query(
        """
        SELECT * FROM lan_sync_log
        WHERE originDeviceId = :originDeviceId AND lanSeq > :sinceSeq
        ORDER BY lanSeq ASC
        LIMIT :limit
        """
    )
    suspend fun getLocalEntriesToPush(
        originDeviceId: String,
        sinceSeq: Long,
        limit: Int
    ): List<LanSyncLogEntity>

    @Query(
        """
        SELECT COUNT(*) FROM lan_sync_log
        WHERE originDeviceId = :originDeviceId AND lanSeq > :sinceSeq
        """
    )
    fun observeLocalPendingPushCount(
        originDeviceId: String,
        sinceSeq: Long
    ): Flow<Int>

    @Query(
        """
        SELECT * FROM lan_sync_log
        WHERE driveRelayed = 0 AND originDeviceId != :hubDeviceId
        ORDER BY lanSeq ASC
        LIMIT :limit
        """
    )
    suspend fun getPendingDriveRelayEntries(
        hubDeviceId: String,
        limit: Int
    ): List<LanSyncLogEntity>

    @Query("UPDATE lan_sync_log SET driveRelayed = 1 WHERE lanSeq <= :maxLanSeq AND driveRelayed = 0")
    suspend fun markDriveRelayedUpTo(maxLanSeq: Long)

    @Query("SELECT COUNT(*) FROM lan_sync_log WHERE driveRelayed = 0 AND originDeviceId != :hubDeviceId")
    suspend fun countPendingDriveRelay(hubDeviceId: String): Int

    @Query("SELECT COUNT(*) FROM lan_sync_log")
    suspend fun countAllLogEntries(): Int

    @Query("DELETE FROM lan_sync_log")
    suspend fun deleteAllLogs()

    @Query("SELECT * FROM sync_outbox WHERE seq > :sinceSeq ORDER BY seq ASC LIMIT :limit")
    suspend fun getOutboxSinceSeq(
        sinceSeq: Long,
        limit: Int
    ): List<com.example.data.model.SyncOutboxEntity>

    @Query("UPDATE lan_sync_log SET driveRelayed = 1 WHERE originDeviceId = :originDeviceId AND originSeq <= :maxOriginSeq AND driveRelayed = 0")
    suspend fun markDriveRelayedForOriginUpTo(originDeviceId: String, maxOriginSeq: Long)

    // --- LAN Peers (Per-Device Cursors & Auth Tokens) ---

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPeer(peer: LanPeerEntity)

    @Query("SELECT * FROM lan_peers WHERE deviceId = :deviceId LIMIT 1")
    suspend fun getPeerById(deviceId: String): LanPeerEntity?

    @Query("SELECT * FROM lan_peers ORDER BY deviceIndex ASC, pairedAt ASC")
    fun observeAllPeers(): Flow<List<LanPeerEntity>>

    @Query("SELECT * FROM lan_peers ORDER BY deviceIndex ASC, pairedAt ASC")
    suspend fun getAllPeers(): List<LanPeerEntity>

    @Query("SELECT COUNT(*) FROM lan_peers WHERE revoked = 0")
    suspend fun countActivePeers(): Int

    @Query(
        """
        UPDATE lan_peers
        SET lastReceivedPeerSeq = CASE WHEN :peerSeq > lastReceivedPeerSeq THEN :peerSeq ELSE lastReceivedPeerSeq END,
            lastSeenAt = :seenAt
        WHERE deviceId = :deviceId
        """
    )
    suspend fun advancePeerReceivedSeq(deviceId: String, peerSeq: Long, seenAt: Long)

    @Query(
        """
        UPDATE lan_peers
        SET lastAckedHubSeq = CASE WHEN :ackedHubSeq > lastAckedHubSeq THEN :ackedHubSeq ELSE lastAckedHubSeq END,
            lastSeenAt = :seenAt
        WHERE deviceId = :deviceId
        """
    )
    suspend fun advancePeerAckedHubSeq(deviceId: String, ackedHubSeq: Long, seenAt: Long)

    @Query("UPDATE lan_peers SET lastSeenAt = :seenAt WHERE deviceId = :deviceId")
    suspend fun touchPeerLastSeen(deviceId: String, seenAt: Long)

    @Query("UPDATE lan_peers SET revoked = 1 WHERE deviceId = :deviceId")
    suspend fun revokePeer(deviceId: String)

    @Query("UPDATE lan_peers SET deviceRole = :deviceRole WHERE deviceId = :deviceId")
    suspend fun updatePeerRole(deviceId: String, deviceRole: String)

    @Query("DELETE FROM lan_peers WHERE deviceId = :deviceId")
    suspend fun deletePeer(deviceId: String)

    @Query("DELETE FROM lan_peers")
    suspend fun deleteAllPeers()

    // --- Rejected Operations (Hub-side Authorization Audit Log) ---

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertRejectedOperationIgnore(entry: LanRejectedOperationEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRejectedOperation(entry: LanRejectedOperationEntity): Long

    @Query("SELECT * FROM lan_rejected_operations WHERE id = :id LIMIT 1")
    suspend fun getRejectedOperationById(id: Long): LanRejectedOperationEntity?

    @Query("SELECT * FROM lan_rejected_operations WHERE eventKey = :eventKey LIMIT 1")
    suspend fun getRejectedOperationByEventKey(eventKey: String): LanRejectedOperationEntity?

    @Query("SELECT * FROM lan_rejected_operations ORDER BY createdAt DESC, id DESC LIMIT :limit")
    fun observeRejectedOperations(limit: Int = 200): Flow<List<LanRejectedOperationEntity>>

    @Query("SELECT * FROM lan_rejected_operations ORDER BY createdAt DESC, id DESC LIMIT :limit")
    suspend fun getRejectedOperations(limit: Int = 200): List<LanRejectedOperationEntity>

    @Query("SELECT COUNT(*) FROM lan_rejected_operations WHERE acknowledged = 0")
    fun observeUnacknowledgedRejectedCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM lan_rejected_operations WHERE acknowledged = 0")
    suspend fun countUnacknowledgedRejected(): Int

    @Query("UPDATE lan_rejected_operations SET acknowledged = 1 WHERE id = :id")
    suspend fun acknowledgeRejectedOperation(id: Long)

    @Query("UPDATE lan_rejected_operations SET acknowledged = 1 WHERE acknowledged = 0")
    suspend fun acknowledgeAllRejectedOperations()

    @Query("UPDATE lan_rejected_operations SET status = :status, acknowledged = :acknowledged WHERE id = :id")
    suspend fun updateRejectedOperationStatus(id: Long, status: String, acknowledged: Boolean)

    @Query("UPDATE lan_rejected_operations SET status = :status, reasonAr = :reasonAr, requiredPermission = :requiredPermission, userId = :userId WHERE id = :id")
    suspend fun updateRejectedOperationRetryResult(
        id: Long,
        status: String,
        reasonAr: String,
        requiredPermission: String,
        userId: String?
    )

    @Query("DELETE FROM lan_rejected_operations")
    suspend fun deleteAllRejectedOperations()
}
