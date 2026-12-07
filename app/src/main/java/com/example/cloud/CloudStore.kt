package com.example.cloud

/**
 * مستند مزامنة موحّد في Cloud Firestore تحت `stores/{storeId}/{collectionName}/{id}`.
 * يطابق المخطط المحمي في `firestore.rules`:
 * - payload: JSON نصي للحقول المسموح بمزامنتها فقط (أو فارغ عند deleted = true).
 * - updatedAt: طابع التعديل المحلي (> 0).
 * - deviceId: معرّف الجهاز الذي أجرى التعديل.
 * - deleted: حذف منطقي فقط (لا يُستخدم الحذف الفعلي أبداً في Firestore).
 * - serverUpdatedAt: طابع الخادم (FieldValue.serverTimestamp) للترتيب والسحب التزايدي.
 */
data class SyncRemoteDoc(
    val id: String,
    val payload: String,
    val updatedAt: Long,
    val deviceId: String,
    val deleted: Boolean = false,
    val serverUpdatedAt: Long = 0L
)

/**
 * مقبض إلغاء مستمع التحديثات اللحظية.
 */
fun interface CloudListenerRegistration {
    fun remove()
}

/**
 * واجهة عزل مخزن المزامنة السحابي (Firestore في الإنتاج و InMemoryCloudStore في الاختبارات).
 */
interface CloudStore {

    fun isAvailable(): Boolean

    /**
     * دفع دفعة مستندات (بحد أقصى [MAX_BATCH_SIZE]) مع ضبط serverUpdatedAt بتوقيت الخادم.
     * يعيد طابع الخادم بعد الالتزام.
     */
    suspend fun pushBatch(
        storeId: String,
        collectionName: String,
        docs: List<SyncRemoteDoc>
    ): Result<Long>

    /**
     * سحب صفحة مستندات مرتبة تصاعدياً حسب `serverUpdatedAt > afterServerUpdatedAt`.
     */
    suspend fun pullPage(
        storeId: String,
        collectionName: String,
        afterServerUpdatedAt: Long,
        limit: Int = DEFAULT_PAGE_LIMIT
    ): Result<List<SyncRemoteDoc>>

    /**
     * ضبط `bootstrapCompleted = true` في `stores/{storeId}/meta/store`.
     */
    suspend fun markBootstrapCompleted(storeId: String): Result<Unit>

    /**
     * قراءة وقت الخادم الفعلي عبر `stores/{storeId}/meta/clock` لفحص انحراف ساعة الجهاز.
     */
    suspend fun fetchServerTimeMillis(
        storeId: String,
        deviceId: String
    ): Result<Long>

    /**
     * الاشتراك اللحظي بمجموعة واحدة أثناء وجود التطبيق في الواجهة الأمامية فقط.
     */
    fun listenCollection(
        storeId: String,
        collectionName: String,
        afterServerUpdatedAt: Long,
        onChanges: (List<SyncRemoteDoc>) -> Unit,
        onError: (Throwable) -> Unit
    ): CloudListenerRegistration

    companion object {
        const val MAX_BATCH_SIZE = 400
        const val DEFAULT_PAGE_LIMIT = 200
        const val MAX_PAYLOAD_BYTES = 500_000
    }
}
