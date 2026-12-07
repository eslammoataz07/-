package com.example.cloud

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * مخزن سحابي داخل الذاكرة يحاكي Cloud Firestore وقواعد `firestore.rules` للاختبارات الآلية:
 * - يرفض أي مجموعة خارج الجداول التسعة في [SyncTableRegistry.ALLOWED_COLLECTIONS].
 * - يفرض قيد `primaryDeviceId` على `t_users` عند تمرير [fakeBackend].
 * - يدعم حقن الأعطال المؤقتة (انقطاع الشبكة أثناء السحب/الدفع) وحساب عدد القراءات والكتابات.
 * - يدعم إدراج مستندات بطابع خادم صريح لاختبار نافذة التداخل 5 ثوانٍ.
 */
class InMemoryCloudStore(
    private val serverClock: () -> Long = { System.currentTimeMillis() },
    private val fakeBackend: FakeCloudBackend? = null,
    var available: Boolean = true
) : CloudStore {

    private data class ListenerEntry(
        val storeId: String,
        val collectionName: String,
        val afterServerUpdatedAt: Long,
        val onChanges: (List<SyncRemoteDoc>) -> Unit
    )

    // storeId -> collectionName -> docId -> SyncRemoteDoc
    private val storage = linkedMapOf<String, MutableMap<String, MutableMap<String, SyncRemoteDoc>>>()
    private val listeners = CopyOnWriteArrayList<ListenerEntry>()
    private var lastAssignedServerTs: Long = 0L

    val bootstrapCompletedStores = mutableSetOf<String>()
    val totalReadDocs = AtomicInteger(0)
    val totalWrittenDocs = AtomicInteger(0)

    var failPullOnCollection: String? = null
    var failPullRemainingCount: Int = 0
    var failPushOnCollection: String? = null
    var failPushRemainingCount: Int = 0
    var simulatedErrorMessage: String = "NETWORK_ERROR"

    @Synchronized
    private fun nextServerTimestamp(): Long {
        val now = serverClock().coerceAtLeast(1L)
        val next = if (now <= lastAssignedServerTs) lastAssignedServerTs + 1L else now
        lastAssignedServerTs = next
        return next
    }

    fun resetCounters() {
        totalReadDocs.set(0)
        totalWrittenDocs.set(0)
    }

    @Synchronized
    fun getAllDocs(storeId: String, collectionName: String): List<SyncRemoteDoc> {
        return storage[storeId]?.get(collectionName)?.values
            ?.sortedWith(compareBy<SyncRemoteDoc> { it.serverUpdatedAt }.thenBy { it.id })
            .orEmpty()
    }

    @Synchronized
    fun getCollectionNames(storeId: String): Set<String> {
        return storage[storeId]?.keys?.toSet().orEmpty()
    }

    @Synchronized
    fun putRawDocWithExplicitServerTimestamp(
        storeId: String,
        collectionName: String,
        doc: SyncRemoteDoc
    ) {
        require(collectionName in SyncTableRegistry.ALLOWED_COLLECTIONS) {
            "COLLECTION_NOT_ALLOWED: $collectionName"
        }
        val colMap = storage
            .getOrPut(storeId) { linkedMapOf() }
            .getOrPut(collectionName) { linkedMapOf() }
        colMap[doc.id] = doc
    }

    override fun isAvailable(): Boolean = available

    override suspend fun pushBatch(
        storeId: String,
        collectionName: String,
        docs: List<SyncRemoteDoc>
    ): Result<Long> {
        if (!available) return Result.failure(IllegalStateException("FIREBASE_NOT_CONFIGURED"))
        if (collectionName !in SyncTableRegistry.ALLOWED_COLLECTIONS) {
            return Result.failure(IllegalArgumentException("COLLECTION_NOT_ALLOWED: $collectionName"))
        }
        if (failPushOnCollection == collectionName && failPushRemainingCount > 0) {
            failPushRemainingCount--
            return Result.failure(IllegalStateException(simulatedErrorMessage))
        }
        if (docs.isEmpty()) return Result.success(serverClock())
        if (docs.size > CloudStore.MAX_BATCH_SIZE) {
            return Result.failure(IllegalArgumentException("BATCH_TOO_LARGE"))
        }

        // محاكاة قاعدة firestore.rules: الكتابة في t_users مقصورة على primaryDeviceId فقط
        if (collectionName == "t_users" && fakeBackend != null) {
            val primaryId = fakeBackend.storeMetaByUid[storeId]?.primaryDeviceId
            if (!primaryId.isNullOrBlank()) {
                val unauthorized = docs.any { it.deviceId != primaryId }
                if (unauthorized) {
                    return Result.failure(IllegalStateException("PERMISSION_DENIED"))
                }
            }
        }

        val writtenDocs = mutableListOf<SyncRemoteDoc>()
        val commitTs: Long
        synchronized(this) {
            val colMap = storage
                .getOrPut(storeId) { linkedMapOf() }
                .getOrPut(collectionName) { linkedMapOf() }

            var batchTs = nextServerTimestamp()
            for (doc in docs) {
                val payloadBytes = doc.payload.toByteArray(Charsets.UTF_8).size
                if (payloadBytes > CloudStore.MAX_PAYLOAD_BYTES) {
                    return Result.failure(IllegalArgumentException("PAYLOAD_TOO_LARGE"))
                }
                if (doc.updatedAt <= 0L || doc.deviceId.isBlank() || doc.deviceId.length > 128) {
                    return Result.failure(IllegalArgumentException("INVALID_DOC_FIELDS"))
                }
                val stamped = doc.copy(serverUpdatedAt = batchTs)
                colMap[doc.id] = stamped
                writtenDocs.add(stamped)
                totalWrittenDocs.incrementAndGet()
                batchTs = nextServerTimestamp()
            }
            commitTs = writtenDocs.maxOfOrNull { it.serverUpdatedAt } ?: serverClock()
        }

        // إشعار المستمعين النشطين
        for (listener in listeners) {
            if (listener.storeId == storeId && listener.collectionName == collectionName) {
                val relevant = writtenDocs.filter { it.serverUpdatedAt > listener.afterServerUpdatedAt }
                if (relevant.isNotEmpty()) {
                    listener.onChanges(relevant)
                }
            }
        }

        return Result.success(commitTs)
    }

    override suspend fun pullPage(
        storeId: String,
        collectionName: String,
        afterServerUpdatedAt: Long,
        limit: Int
    ): Result<List<SyncRemoteDoc>> {
        if (!available) return Result.failure(IllegalStateException("FIREBASE_NOT_CONFIGURED"))
        if (collectionName !in SyncTableRegistry.ALLOWED_COLLECTIONS) {
            return Result.failure(IllegalArgumentException("COLLECTION_NOT_ALLOWED: $collectionName"))
        }
        if (failPullOnCollection == collectionName && failPullRemainingCount > 0) {
            failPullRemainingCount--
            return Result.failure(IllegalStateException(simulatedErrorMessage))
        }

        val page = synchronized(this) {
            storage[storeId]?.get(collectionName)?.values
                ?.filter { it.serverUpdatedAt > afterServerUpdatedAt }
                ?.sortedWith(compareBy<SyncRemoteDoc> { it.serverUpdatedAt }.thenBy { it.id })
                ?.take(limit.coerceIn(1, 500))
                .orEmpty()
        }
        if (page.isNotEmpty()) {
            totalReadDocs.addAndGet(page.size)
        }
        return Result.success(page)
    }

    override suspend fun markBootstrapCompleted(storeId: String): Result<Unit> {
        if (!available) return Result.failure(IllegalStateException("FIREBASE_NOT_CONFIGURED"))
        synchronized(this) {
            bootstrapCompletedStores.add(storeId)
        }
        fakeBackend?.markBootstrapCompleted(storeId)
        return Result.success(Unit)
    }

    override suspend fun fetchServerTimeMillis(
        storeId: String,
        deviceId: String
    ): Result<Long> {
        if (!available) return Result.failure(IllegalStateException("FIREBASE_NOT_CONFIGURED"))
        return Result.success(serverClock())
    }

    override fun listenCollection(
        storeId: String,
        collectionName: String,
        afterServerUpdatedAt: Long,
        onChanges: (List<SyncRemoteDoc>) -> Unit,
        onError: (Throwable) -> Unit
    ): CloudListenerRegistration {
        if (!available || collectionName !in SyncTableRegistry.ALLOWED_COLLECTIONS) {
            return CloudListenerRegistration {}
        }
        val entry = ListenerEntry(storeId, collectionName, afterServerUpdatedAt, onChanges)
        listeners.add(entry)
        return CloudListenerRegistration { listeners.remove(entry) }
    }
}
