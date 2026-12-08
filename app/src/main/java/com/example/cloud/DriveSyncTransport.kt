package com.example.cloud

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * بيانات وصفية لملف واحد داخل `appDataFolder` على Google Drive.
 */
data class DriveSyncFile(
    val id: String,
    val name: String,
    val size: Long = 0L,
    val modifiedTime: Long = System.currentTimeMillis(),
    val appProperties: Map<String, String> = emptyMap()
)

data class DriveSyncFileListPage(
    val files: List<DriveSyncFile>,
    val nextPageToken: String? = null
)

data class DriveSyncChange(
    val fileId: String,
    val removed: Boolean,
    val file: DriveSyncFile?
)

data class DriveSyncChangesPage(
    val changes: List<DriveSyncChange>,
    val nextPageToken: String? = null,
    val newStartPageToken: String? = null
)

class DriveApiException(
    val httpCode: Int,
    message: String,
    val isRetryable: Boolean = httpCode == 403 || httpCode == 429 || httpCode in 500..599
) : IOException("HTTP $httpCode: $message")

/**
 * واجهة النقل عبر Google Drive (`appDataFolder` فقط).
 * قابلة للحقن: [HttpDriveSyncTransport] للإنتاج و [InMemoryDriveSyncTransport] للاختبارات متعددة الأجهزة.
 */
interface DriveSyncTransport {
    suspend fun listFiles(
        accessToken: String,
        namePrefix: String? = null,
        pageToken: String? = null
    ): DriveSyncFileListPage

    suspend fun getStartPageToken(accessToken: String): String

    suspend fun listChanges(
        accessToken: String,
        pageToken: String
    ): DriveSyncChangesPage

    suspend fun uploadFile(
        accessToken: String,
        name: String,
        mimeType: String,
        bytes: ByteArray,
        existingFileId: String? = null,
        appProperties: Map<String, String> = emptyMap()
    ): DriveSyncFile

    suspend fun downloadFile(
        accessToken: String,
        fileId: String
    ): ByteArray

    suspend fun deleteFile(
        accessToken: String,
        fileId: String
    )
}

/**
 * تنفيذ فعلي لواجهة [DriveSyncTransport] ضد Google Drive REST API v3 باستخدام `appDataFolder` فقط.
 */
class HttpDriveSyncTransport(
    private val connectTimeoutMs: Int = 20_000,
    private val readTimeoutMs: Int = 30_000
) : DriveSyncTransport {

    override suspend fun listFiles(
        accessToken: String,
        namePrefix: String?,
        pageToken: String?
    ): DriveSyncFileListPage = withContext(Dispatchers.IO) {
        val qParts = mutableListOf("'appDataFolder' in parents", "trashed = false")
        if (!namePrefix.isNullOrBlank()) {
            val safe = namePrefix.replace("'", "\\'")
            qParts.add("name contains '$safe'")
        }
        val query = URLEncoder.encode(qParts.joinToString(" and "), "UTF-8")
        val fields = URLEncoder.encode("nextPageToken,files(id,name,size,modifiedTime,appProperties)", "UTF-8")
        val sb = StringBuilder("$DRIVE_V3_BASE/files?spaces=appDataFolder&pageSize=1000&q=$query&fields=$fields")
        if (!pageToken.isNullOrBlank()) {
            sb.append("&pageToken=").append(URLEncoder.encode(pageToken, "UTF-8"))
        }

        val conn = openConnection(sb.toString(), "GET", accessToken)
        try {
            val code = conn.responseCode
            val body = readResponseBody(conn, code)
            if (code !in 200..299) {
                throw DriveApiException(code, body)
            }
            val json = JSONObject(body)
            val arr = json.optJSONArray("files") ?: JSONArray()
            val files = ArrayList<DriveSyncFile>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val name = obj.optString("name", "")
                if (namePrefix.isNullOrBlank() || name.startsWith(namePrefix)) {
                    files.add(parseDriveFile(obj))
                }
            }
            val next = json.optString("nextPageToken", "").takeIf { it.isNotBlank() }
            DriveSyncFileListPage(files = files, nextPageToken = next)
        } finally {
            conn.disconnect()
        }
    }

    override suspend fun getStartPageToken(accessToken: String): String = withContext(Dispatchers.IO) {
        val conn = openConnection("$DRIVE_V3_BASE/changes/startPageToken", "GET", accessToken)
        try {
            val code = conn.responseCode
            val body = readResponseBody(conn, code)
            if (code !in 200..299) throw DriveApiException(code, body)
            JSONObject(body).getString("startPageToken")
        } finally {
            conn.disconnect()
        }
    }

    override suspend fun listChanges(
        accessToken: String,
        pageToken: String
    ): DriveSyncChangesPage = withContext(Dispatchers.IO) {
        val fields = URLEncoder.encode(
            "nextPageToken,newStartPageToken,changes(fileId,removed,file(id,name,size,modifiedTime,appProperties))",
            "UTF-8"
        )
        val url = "$DRIVE_V3_BASE/changes?spaces=appDataFolder&pageSize=1000&includeRemoved=true&pageToken=" +
            URLEncoder.encode(pageToken, "UTF-8") + "&fields=$fields"
        val conn = openConnection(url, "GET", accessToken)
        try {
            val code = conn.responseCode
            val body = readResponseBody(conn, code)
            if (code !in 200..299) throw DriveApiException(code, body)
            val json = JSONObject(body)
            val arr = json.optJSONArray("changes") ?: JSONArray()
            val list = ArrayList<DriveSyncChange>(arr.length())
            for (i in 0 until arr.length()) {
                val ch = arr.getJSONObject(i)
                val fileObj = ch.optJSONObject("file")
                list.add(
                    DriveSyncChange(
                        fileId = ch.optString("fileId", ""),
                        removed = ch.optBoolean("removed", false),
                        file = fileObj?.let { parseDriveFile(it) }
                    )
                )
            }
            DriveSyncChangesPage(
                changes = list,
                nextPageToken = json.optString("nextPageToken", "").takeIf { it.isNotBlank() },
                newStartPageToken = json.optString("newStartPageToken", "").takeIf { it.isNotBlank() }
            )
        } finally {
            conn.disconnect()
        }
    }

    override suspend fun uploadFile(
        accessToken: String,
        name: String,
        mimeType: String,
        bytes: ByteArray,
        existingFileId: String?,
        appProperties: Map<String, String>
    ): DriveSyncFile = withContext(Dispatchers.IO) {
        val boundary = "matgari_sync_boundary_${UUID.randomUUID().toString().replace("-", "")}"
        val isUpdate = !existingFileId.isNullOrBlank()
        val url = if (isUpdate) {
            "$DRIVE_UPLOAD_V3_BASE/files/$existingFileId?uploadType=multipart&fields=id,name,size,modifiedTime,appProperties"
        } else {
            "$DRIVE_UPLOAD_V3_BASE/files?uploadType=multipart&fields=id,name,size,modifiedTime,appProperties"
        }
        val method = if (isUpdate) "PATCH" else "POST"

        val metaJson = JSONObject().apply {
            put("name", name)
            put("mimeType", mimeType)
            if (!isUpdate) {
                put("parents", JSONArray().put("appDataFolder"))
            }
            if (appProperties.isNotEmpty()) {
                val props = JSONObject()
                appProperties.forEach { (k, v) -> props.put(k, v) }
                put("appProperties", props)
            }
        }

        val payload = ByteArrayOutputStream().apply {
            write("--$boundary\r\n".toByteArray(Charsets.UTF_8))
            write("Content-Type: application/json; charset=UTF-8\r\n\r\n".toByteArray(Charsets.UTF_8))
            write(metaJson.toString().toByteArray(Charsets.UTF_8))
            write("\r\n--$boundary\r\n".toByteArray(Charsets.UTF_8))
            write("Content-Type: $mimeType\r\n\r\n".toByteArray(Charsets.UTF_8))
            write(bytes)
            write("\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8))
        }.toByteArray()

        val conn = openConnection(url, method, accessToken)
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "multipart/related; boundary=$boundary")
        conn.setFixedLengthStreamingMode(payload.size)
        try {
            conn.outputStream.use { it.write(payload) }
            val code = conn.responseCode
            val body = readResponseBody(conn, code)
            if (code !in 200..299) throw DriveApiException(code, body)
            parseDriveFile(JSONObject(body))
        } finally {
            conn.disconnect()
        }
    }

    override suspend fun downloadFile(
        accessToken: String,
        fileId: String
    ): ByteArray = withContext(Dispatchers.IO) {
        val conn = openConnection("$DRIVE_V3_BASE/files/$fileId?alt=media", "GET", accessToken)
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                val body = readResponseBody(conn, code)
                throw DriveApiException(code, body)
            }
            conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    override suspend fun deleteFile(
        accessToken: String,
        fileId: String
    ): Unit = withContext(Dispatchers.IO) {
        val conn = openConnection("$DRIVE_V3_BASE/files/$fileId", "DELETE", accessToken)
        try {
            val code = conn.responseCode
            if (code !in 200..299 && code != 404) {
                val body = readResponseBody(conn, code)
                throw DriveApiException(code, body)
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun openConnection(url: String, method: String, accessToken: String): HttpURLConnection {
        return (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            setRequestProperty("Authorization", "Bearer $accessToken")
            setRequestProperty("Accept", "application/json")
        }
    }

    private fun readResponseBody(conn: HttpURLConnection, code: Int): String {
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        return stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
    }

    private fun parseDriveFile(obj: JSONObject): DriveSyncFile {
        val propsObj = obj.optJSONObject("appProperties")
        val props = mutableMapOf<String, String>()
        if (propsObj != null) {
            val keys = propsObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                props[k] = propsObj.optString(k, "")
            }
        }
        return DriveSyncFile(
            id = obj.getString("id"),
            name = obj.optString("name", ""),
            size = obj.optLong("size", 0L),
            modifiedTime = System.currentTimeMillis(),
            appProperties = props
        )
    }

    companion object {
        private const val DRIVE_V3_BASE = "https://www.googleapis.com/drive/v3"
        private const val DRIVE_UPLOAD_V3_BASE = "https://www.googleapis.com/upload/drive/v3"
    }
}

/**
 * محاكي Google Drive (`appDataFolder`) بالكامل في الذاكرة للاختبارات الحتمية متعددة الأجهزة.
 * يدعم:
 * - حقن أخطاء Drive الحقيقية (401/403/429/500/503) لعدد محدد من الطلبات.
 * - محاكاة التأخير (latency) وتأخر الظهور (eventual consistency).
 * - حقن ملفات تالفة / ناقصة عند التنزيل لاختبار تجاهلها وإعادة المحاولة.
 * - فحص كل البايتات المرفوعة للتحقق من عدم تسرب أي بيانات نصية غير مشفرة.
 */
class InMemoryDriveSyncTransport(
    private val nowProvider: () -> Long = { System.currentTimeMillis() }
) : DriveSyncTransport {

    data class StoredEntry(
        val meta: DriveSyncFile,
        val bytes: ByteArray,
        val visibleAfterCall: Int = 0
    )

    private val files = ConcurrentHashMap<String, StoredEntry>()
    private val changeLog = mutableListOf<Pair<Long, DriveSyncChange>>()
    private val nextChangeId = AtomicLong(1L)
    private val fileIdSeq = AtomicLong(1L)
    private val totalCalls = AtomicInteger(0)

    /** عدد الطلبات الفعلية المسجّلة لقياس الاستهلاك مقابل حصص Drive. */
    val requestCounter = AtomicInteger(0)
    val uploadCounter = AtomicInteger(0)
    val downloadCounter = AtomicInteger(0)
    val listCounter = AtomicInteger(0)

    /** حقن أخطاء HTTP متسلسلة (مثلاً قائمة [429, 503]). */
    val queuedHttpErrors = ArrayDeque<Int>()

    /** تأخير اصطناعي بالمللي ثانية لكل طلب. */
    @Volatile
    var simulatedLatencyMs: Long = 0L

    /** تأخير ظهور الملفات المرفوعة لعدد N من استدعاءات `listFiles` (محاكاة eventual consistency). */
    @Volatile
    var delayedVisibilityCalls: Int = 0

    /** أسماء ملفات تُعاد تالفة (مبتورة) في أول محاولة تنزيل ثم سليمة لاحقاً. */
    val corruptOnceFileNames = mutableSetOf<String>()

    /** إيقاف قسري بعد N عملية رفع (لمحاكاة انقطاع الشبكة أثناء المزامنة). */
    @Volatile
    var failAfterUploads: Int? = null

    /** إيقاف قسري بعد N عملية تنزيل (لمحاكاة انقطاع الشبكة أثناء السحب). */
    @Volatile
    var failAfterDownloads: Int? = null

    private suspend fun beforeCall(isUpload: Boolean = false, isDownload: Boolean = false) {
        requestCounter.incrementAndGet()
        totalCalls.incrementAndGet()
        if (simulatedLatencyMs > 0L) {
            delay(simulatedLatencyMs)
        }
        synchronized(queuedHttpErrors) {
            if (queuedHttpErrors.isNotEmpty()) {
                val code = queuedHttpErrors.removeFirst()
                throw DriveApiException(code, "Simulated Drive HTTP $code error")
            }
        }
        if (isUpload) {
            val count = uploadCounter.incrementAndGet()
            val limit = failAfterUploads
            if (limit != null && count > limit) {
                throw DriveApiException(503, "Simulated network interruption during upload")
            }
        }
        if (isDownload) {
            val count = downloadCounter.incrementAndGet()
            val limit = failAfterDownloads
            if (limit != null && count > limit) {
                throw DriveApiException(503, "Simulated network interruption during download")
            }
        }
    }

    override suspend fun listFiles(
        accessToken: String,
        namePrefix: String?,
        pageToken: String?
    ): DriveSyncFileListPage {
        listCounter.incrementAndGet()
        beforeCall()
        val callNum = totalCalls.get()
        val matching = files.values
            .filter { it.visibleAfterCall <= callNum }
            .filter { namePrefix.isNullOrBlank() || it.meta.name.startsWith(namePrefix) }
            .map { it.meta }
            .sortedBy { it.name }
        return DriveSyncFileListPage(files = matching, nextPageToken = null)
    }

    override suspend fun getStartPageToken(accessToken: String): String {
        beforeCall()
        return nextChangeId.get().toString()
    }

    override suspend fun listChanges(
        accessToken: String,
        pageToken: String
    ): DriveSyncChangesPage {
        listCounter.incrementAndGet()
        beforeCall()
        val sinceId = pageToken.toLongOrNull() ?: 1L
        val snapshot = synchronized(changeLog) {
            changeLog.filter { it.first >= sinceId }.map { it.second }
        }
        return DriveSyncChangesPage(
            changes = snapshot,
            nextPageToken = null,
            newStartPageToken = nextChangeId.get().toString()
        )
    }

    override suspend fun uploadFile(
        accessToken: String,
        name: String,
        mimeType: String,
        bytes: ByteArray,
        existingFileId: String?,
        appProperties: Map<String, String>
    ): DriveSyncFile {
        beforeCall(isUpload = true)
        val id = existingFileId?.takeIf { it.isNotBlank() && files.containsKey(it) }
            ?: "drive_file_${fileIdSeq.getAndIncrement()}"
        val meta = DriveSyncFile(
            id = id,
            name = name,
            size = bytes.size.toLong(),
            modifiedTime = nowProvider(),
            appProperties = appProperties
        )
        val visibleAt = totalCalls.get() + delayedVisibilityCalls
        files[id] = StoredEntry(meta = meta, bytes = bytes.copyOf(), visibleAfterCall = visibleAt)
        synchronized(changeLog) {
            val cid = nextChangeId.getAndIncrement()
            changeLog.add(cid to DriveSyncChange(fileId = id, removed = false, file = meta))
        }
        return meta
    }

    override suspend fun downloadFile(
        accessToken: String,
        fileId: String
    ): ByteArray {
        beforeCall(isDownload = true)
        val entry = files[fileId]
            ?: throw DriveApiException(404, "File not found: $fileId", isRetryable = false)
        synchronized(corruptOnceFileNames) {
            if (corruptOnceFileNames.remove(entry.meta.name)) {
                // إرجاع ملف ناقص/تالف عمداً في المرة الأولى
                return entry.bytes.copyOf(maxOf(1, entry.bytes.size / 3))
            }
        }
        return entry.bytes.copyOf()
    }

    override suspend fun deleteFile(
        accessToken: String,
        fileId: String
    ) {
        beforeCall()
        val removed = files.remove(fileId)
        if (removed != null) {
            synchronized(changeLog) {
                val cid = nextChangeId.getAndIncrement()
                changeLog.add(cid to DriveSyncChange(fileId = fileId, removed = true, file = null))
            }
        }
    }

    /** أدوات فحص للاختبارات (للتأكد من تشفير كل الملفات وفحص الملفات الموجودة). */
    fun inspectAllRawFiles(): Map<String, ByteArray> =
        files.values.associate { it.meta.name to it.bytes.copyOf() }

    fun getFileNames(): Set<String> = files.values.map { it.meta.name }.toSet()

    fun clearAll() {
        files.clear()
        synchronized(changeLog) { changeLog.clear() }
        requestCounter.set(0)
        uploadCounter.set(0)
        downloadCounter.set(0)
        listCounter.set(0)
        failAfterUploads = null
        failAfterDownloads = null
        corruptOnceFileNames.clear()
        queuedHttpErrors.clear()
    }
}
