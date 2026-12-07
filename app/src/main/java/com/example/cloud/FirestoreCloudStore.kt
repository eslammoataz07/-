package com.example.cloud

import android.content.Context
import com.example.R
import com.google.android.gms.tasks.Task
import com.google.firebase.FirebaseApp
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.Date
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * التنفيذ الحقيقي لـ [CloudStore] عبر Cloud Firestore تحت `stores/{storeId}/t_*`.
 * يلتزم تماماً بمخطط وقواعد الأمان في `firestore.rules`:
 * - يقتصر حصرياً على المجموعات التسعة في [SyncTableRegistry.ALLOWED_COLLECTIONS].
 * - يضبط `serverUpdatedAt = FieldValue.serverTimestamp()` في كل عملية كتابة.
 * - لا ينفّذ أي حذف فعلي (الحذف منطقي فقط عبر `deleted = true`).
 * - يقرأ معرّف قاعدة البيانات من `R.string.matgari_firestore_database_id`.
 */
class FirestoreCloudStore(
    private val appContext: Context
) : CloudStore {

    override fun isAvailable(): Boolean {
        return try {
            FirebaseApp.getApps(appContext).isNotEmpty()
        } catch (_: Throwable) {
            false
        }
    }

    private fun firestoreDatabaseId(): String {
        return try {
            appContext.getString(R.string.matgari_firestore_database_id)
                .trim()
                .ifBlank { FirebaseCloudBackend.DEFAULT_DATABASE_ID }
        } catch (_: Throwable) {
            FirebaseCloudBackend.DEFAULT_DATABASE_ID
        }
    }

    private fun firestore(): FirebaseFirestore {
        val dbId = firestoreDatabaseId()
        return if (dbId == FirebaseCloudBackend.DEFAULT_DATABASE_ID) {
            FirebaseFirestore.getInstance()
        } else {
            FirebaseFirestore.getInstance(FirebaseApp.getInstance(), dbId)
        }
    }

    private fun collectionRef(db: FirebaseFirestore, storeId: String, collectionName: String) =
        db.collection("stores").document(storeId).collection(collectionName)

    override suspend fun pushBatch(
        storeId: String,
        collectionName: String,
        docs: List<SyncRemoteDoc>
    ): Result<Long> = withContext(Dispatchers.IO) {
        if (!isAvailable()) {
            return@withContext Result.failure(IllegalStateException("FIREBASE_NOT_CONFIGURED"))
        }
        if (collectionName !in SyncTableRegistry.ALLOWED_COLLECTIONS) {
            return@withContext Result.failure(IllegalArgumentException("COLLECTION_NOT_ALLOWED: $collectionName"))
        }
        if (docs.isEmpty()) return@withContext Result.success(System.currentTimeMillis())
        if (docs.size > CloudStore.MAX_BATCH_SIZE) {
            return@withContext Result.failure(IllegalArgumentException("BATCH_TOO_LARGE"))
        }

        try {
            val db = firestore()
            val col = collectionRef(db, storeId, collectionName)
            val batch = db.batch()
            for (doc in docs) {
                val payloadBytes = doc.payload.toByteArray(Charsets.UTF_8).size
                if (payloadBytes > CloudStore.MAX_PAYLOAD_BYTES) {
                    return@withContext Result.failure(
                        IllegalArgumentException("PAYLOAD_TOO_LARGE: ${doc.id} ($payloadBytes bytes)")
                    )
                }
                val cleanDeviceId = doc.deviceId.trim().take(128)
                require(cleanDeviceId.isNotEmpty()) { "INVALID_DEVICE_ID" }
                val safeUpdatedAt = doc.updatedAt.coerceAtLeast(1L)

                val data = mapOf<String, Any>(
                    "id" to doc.id,
                    "payload" to doc.payload,
                    "updatedAt" to safeUpdatedAt,
                    "deviceId" to cleanDeviceId,
                    "deleted" to doc.deleted,
                    "serverUpdatedAt" to FieldValue.serverTimestamp()
                )
                batch.set(col.document(doc.id), data)
            }
            batch.commit().awaitTask()

            // قراءة طابع الخادم لأحد مستندات الدفعة لضمان دقة مؤشر السحب
            val lastDocId = docs.last().id
            val serverTs = runCatching {
                val snap = col.document(lastDocId).get().awaitTask()
                snap.getTimestamp("serverUpdatedAt")?.toDate()?.time
            }.getOrNull() ?: System.currentTimeMillis()

            Result.success(serverTs)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun pullPage(
        storeId: String,
        collectionName: String,
        afterServerUpdatedAt: Long,
        limit: Int
    ): Result<List<SyncRemoteDoc>> = withContext(Dispatchers.IO) {
        if (!isAvailable()) {
            return@withContext Result.failure(IllegalStateException("FIREBASE_NOT_CONFIGURED"))
        }
        if (collectionName !in SyncTableRegistry.ALLOWED_COLLECTIONS) {
            return@withContext Result.failure(IllegalArgumentException("COLLECTION_NOT_ALLOWED: $collectionName"))
        }

        try {
            val col = collectionRef(firestore(), storeId, collectionName)
            var query: Query = col.orderBy("serverUpdatedAt", Query.Direction.ASCENDING)
            if (afterServerUpdatedAt > 0L) {
                query = query.whereGreaterThan("serverUpdatedAt", Timestamp(Date(afterServerUpdatedAt)))
            }
            val snap = query.limit(limit.coerceIn(1, 500).toLong()).get().awaitTask()
            val docs = snap.documents.mapNotNull { it.toSyncRemoteDoc() }
            Result.success(docs)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun markBootstrapCompleted(storeId: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            if (!isAvailable()) {
                return@withContext Result.failure(IllegalStateException("FIREBASE_NOT_CONFIGURED"))
            }
            try {
                firestore()
                    .collection("stores")
                    .document(storeId)
                    .collection("meta")
                    .document("store")
                    .update("bootstrapCompleted", true)
                    .awaitTask()
                Result.success(Unit)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    override suspend fun fetchServerTimeMillis(
        storeId: String,
        deviceId: String
    ): Result<Long> = withContext(Dispatchers.IO) {
        if (!isAvailable()) {
            return@withContext Result.failure(IllegalStateException("FIREBASE_NOT_CONFIGURED"))
        }
        try {
            val cleanDeviceId = deviceId.trim().ifBlank { "unknown" }.take(128)
            val clockRef = firestore()
                .collection("stores")
                .document(storeId)
                .collection("meta")
                .document("clock")
            clockRef.set(
                mapOf(
                    "ts" to FieldValue.serverTimestamp(),
                    "deviceId" to cleanDeviceId
                )
            ).awaitTask()
            val snap = clockRef.get().awaitTask()
            val serverMs = snap.getTimestamp("ts")?.toDate()?.time
                ?: System.currentTimeMillis()
            Result.success(serverMs)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override fun listenCollection(
        storeId: String,
        collectionName: String,
        afterServerUpdatedAt: Long,
        onChanges: (List<SyncRemoteDoc>) -> Unit,
        onError: (Throwable) -> Unit
    ): CloudListenerRegistration {
        if (!isAvailable() || collectionName !in SyncTableRegistry.ALLOWED_COLLECTIONS) {
            return CloudListenerRegistration {}
        }
        return try {
            val col = collectionRef(firestore(), storeId, collectionName)
            var query: Query = col.orderBy("serverUpdatedAt", Query.Direction.ASCENDING)
            if (afterServerUpdatedAt > 0L) {
                query = query.whereGreaterThan("serverUpdatedAt", Timestamp(Date(afterServerUpdatedAt)))
            }
            val reg = query.addSnapshotListener { snapshot, error ->
                if (error != null) {
                    onError(error)
                    return@addSnapshotListener
                }
                if (snapshot == null || snapshot.metadata.hasPendingWrites()) return@addSnapshotListener
                val docs = snapshot.documentChanges.mapNotNull { change ->
                    change.document.toSyncRemoteDoc()
                }
                if (docs.isNotEmpty()) {
                    onChanges(docs)
                }
            }
            CloudListenerRegistration { reg.remove() }
        } catch (e: Throwable) {
            onError(e)
            CloudListenerRegistration {}
        }
    }

    private fun DocumentSnapshot.toSyncRemoteDoc(): SyncRemoteDoc? {
        if (!exists()) return null
        val serverTs = getTimestamp("serverUpdatedAt")?.toDate()?.time
            ?: getLong("serverUpdatedAt")
            ?: 0L
        return SyncRemoteDoc(
            id = id,
            payload = getString("payload").orEmpty(),
            updatedAt = getLong("updatedAt") ?: 0L,
            deviceId = getString("deviceId").orEmpty(),
            deleted = getBoolean("deleted") ?: false,
            serverUpdatedAt = serverTs
        )
    }

    private suspend fun <T> Task<T>.awaitTask(): T = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { result ->
            if (cont.isActive) cont.resume(result)
        }
        addOnFailureListener { exception ->
            if (cont.isActive) cont.resumeWithException(exception)
        }
        addOnCanceledListener {
            if (cont.isActive) cont.resumeWithException(IllegalStateException("CANCELLED"))
        }
    }
}
