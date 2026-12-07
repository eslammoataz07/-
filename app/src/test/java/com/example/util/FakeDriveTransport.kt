package com.example.util

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

class FakeDriveTransport : DriveTransport {
    data class FakeFile(
        val id: String,
        val name: String,
        val mimeType: String,
        val parentId: String?,
        val bytes: ByteArray,
        val createdTime: Long,
        val appProperties: Map<String, String> = emptyMap(),
        val md5Checksum: String = GoogleDriveManager.md5Hex(bytes)
    )

    private data class PendingResumableSession(
        val sessionId: String,
        val name: String,
        val parentId: String,
        val mimeType: String,
        val appProperties: Map<String, String>
    )

    val files = mutableMapOf<String, FakeFile>()
    private val resumableSessions = mutableMapOf<String, PendingResumableSession>()

    var shouldFailNext: Boolean = false
    var failCountRemaining: Int = 0
    var failureMessage: String? = null
    var overrideFailureCode: Int? = null
    var lastUploadType: String? = null
    var lastUploadParents: List<String> = emptyList()
    var lastListUrl: String? = null
    val receivedTokens = mutableListOf<String>()

    // Fault injection for post-upload verification tests
    var corruptReturnedSize: Boolean = false
    var corruptReturnedMd5: Boolean = false
    var corruptReturnedSha256: Boolean = false

    fun seedForeignFile(
        id: String = "foreign_${UUID.randomUUID().toString().take(8)}",
        name: String = "other_app_config.json",
        bytes: ByteArray = "foreign".toByteArray(Charsets.UTF_8),
        createdTime: Long = 1_000L
    ): FakeFile {
        val file = FakeFile(
            id = id,
            name = name,
            mimeType = "application/json",
            parentId = GoogleDriveManager.APP_DATA_FOLDER,
            bytes = bytes,
            createdTime = createdTime,
            appProperties = mapOf("app" to "some_other_app")
        )
        files[id] = file
        return file
    }

    private fun recordToken(headers: Map<String, String>) {
        headers["Authorization"]?.removePrefix("Bearer ")?.trim()?.let {
            receivedTokens.add(it)
        }
    }

    private fun checkInterceptResponse(): HttpResponse? {
        if (shouldFailNext || failCountRemaining > 0) {
            if (failCountRemaining > 0) {
                failCountRemaining--
                if (failCountRemaining == 0) {
                    shouldFailNext = false
                }
            } else {
                shouldFailNext = false
            }
            val code = overrideFailureCode
            if (failCountRemaining == 0) {
                overrideFailureCode = null
            }
            if (code != null) {
                val body = failureMessage ?: "{\"error\": {\"code\": $code, \"message\": \"HTTP $code\"}}"
                return HttpResponse(statusCode = code, body = body)
            } else {
                val msg = failureMessage ?: "Network connection failed"
                throw IOException(msg)
            }
        }
        return null
    }

    private fun parseAppProperties(meta: JSONObject): Map<String, String> {
        val obj = meta.optJSONObject("appProperties") ?: return emptyMap()
        val map = mutableMapOf<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            map[k] = obj.optString(k, "")
        }
        return map
    }

    private fun buildFileJson(f: FakeFile, applyCorruption: Boolean = false): JSONObject {
        val reportedSize = if (applyCorruption && corruptReturnedSize) f.bytes.size + 13 else f.bytes.size
        val reportedMd5 = if (applyCorruption && corruptReturnedMd5) "00000000000000000000000000000000" else f.md5Checksum
        val propsJson = JSONObject()
        f.appProperties.forEach { (k, v) ->
            if (applyCorruption && corruptReturnedSha256 && k == GoogleDriveManager.APP_PROPERTY_SHA256_KEY) {
                propsJson.put(k, "deadbeef")
            } else {
                propsJson.put(k, v)
            }
        }
        return JSONObject().apply {
            put("id", f.id)
            put("name", f.name)
            put("size", reportedSize.toString())
            put("md5Checksum", reportedMd5)
            put("createdTime", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).format(Date(f.createdTime)))
            if (propsJson.length() > 0) {
                put("appProperties", propsJson)
            }
        }
    }

    override suspend fun get(url: String, headers: Map<String, String>): HttpResponse {
        recordToken(headers)
        checkInterceptResponse()?.let { return it }

        if (url.contains("spaces=appDataFolder")) {
            lastListUrl = url
            val appDataFiles = files.values
                .filter { it.parentId == GoogleDriveManager.APP_DATA_FOLDER }
                .sortedByDescending { it.createdTime }

            val listJson = JSONObject().apply {
                val array = JSONArray()
                appDataFiles.forEach { f -> array.put(buildFileJson(f)) }
                put("files", array)
            }
            return HttpResponse(200, listJson.toString())
        }

        // Single file metadata GET: /drive/v3/files/{fileId}?fields=...
        if (url.contains("/drive/v3/files/")) {
            val id = url.substringAfter("/drive/v3/files/").substringBefore("?")
            val file = files[id] ?: return HttpResponse(404, "{\"error\": \"Not found\"}")
            return HttpResponse(200, buildFileJson(file, applyCorruption = true).toString())
        }

        return HttpResponse(404, "{\"error\": \"Not found\"}")
    }

    override suspend fun postJson(url: String, jsonBody: String, headers: Map<String, String>): HttpResponse {
        recordToken(headers)
        checkInterceptResponse()?.let { return it }

        if (url.contains("uploadType=resumable")) {
            val meta = JSONObject(jsonBody)
            val name = meta.optString("name", "backup.db.crypt")
            val parents = meta.optJSONArray("parents")
            val parentList = mutableListOf<String>()
            if (parents != null) {
                for (i in 0 until parents.length()) parentList.add(parents.getString(i))
            }
            lastUploadParents = parentList
            val parentId = parentList.firstOrNull() ?: GoogleDriveManager.APP_DATA_FOLDER
            val appProps = parseAppProperties(meta)
            val sessionId = "resumable_" + UUID.randomUUID().toString().take(8)
            val sessionUri = "https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable&upload_id=$sessionId"
            resumableSessions[sessionUri] = PendingResumableSession(
                sessionId = sessionId,
                name = name,
                parentId = parentId,
                mimeType = headers["X-Upload-Content-Type"] ?: "application/octet-stream",
                appProperties = appProps
            )
            lastUploadType = "resumable"
            return HttpResponse(
                statusCode = 200,
                body = "",
                headers = mapOf("Location" to listOf(sessionUri))
            )
        }

        val json = JSONObject(jsonBody)
        val name = json.optString("name", "untitled")
        val mimeType = json.optString("mimeType", "application/octet-stream")
        val id = "fake_" + UUID.randomUUID().toString().take(8)
        val file = FakeFile(id, name, mimeType, GoogleDriveManager.APP_DATA_FOLDER, ByteArray(0), System.currentTimeMillis())
        files[id] = file
        return HttpResponse(200, buildFileJson(file).toString())
    }

    override suspend fun postMultipart(
        url: String,
        metadataJson: String,
        fileBytes: ByteArray,
        mimeType: String,
        headers: Map<String, String>
    ): HttpResponse {
        recordToken(headers)
        checkInterceptResponse()?.let { return it }

        lastUploadType = "multipart"
        val meta = JSONObject(metadataJson)
        val name = meta.optString("name", "backup.db.crypt")
        val parents = meta.optJSONArray("parents")
        val parentList = mutableListOf<String>()
        if (parents != null) {
            for (i in 0 until parents.length()) parentList.add(parents.getString(i))
        }
        lastUploadParents = parentList
        val parentId = parentList.firstOrNull() ?: GoogleDriveManager.APP_DATA_FOLDER
        val appProps = parseAppProperties(meta)
        val id = "file_" + UUID.randomUUID().toString().take(8)
        val maxExisting = files.values.maxOfOrNull { it.createdTime } ?: 0L
        val now = maxOf(System.currentTimeMillis(), maxExisting + 1000L)
        val file = FakeFile(
            id = id,
            name = name,
            mimeType = mimeType,
            parentId = parentId,
            bytes = fileBytes,
            createdTime = now,
            appProperties = appProps
        )
        files[id] = file

        return HttpResponse(200, buildFileJson(file, applyCorruption = true).toString())
    }

    override suspend fun putBytes(
        url: String,
        fileBytes: ByteArray,
        mimeType: String,
        headers: Map<String, String>
    ): HttpResponse {
        recordToken(headers)
        checkInterceptResponse()?.let { return it }

        lastUploadType = "resumable"
        val session = resumableSessions.remove(url)
        val name = session?.name ?: "resumable_backup.db.crypt"
        val parentId = session?.parentId ?: GoogleDriveManager.APP_DATA_FOLDER
        val appProps = session?.appProperties ?: emptyMap()
        val id = "file_" + UUID.randomUUID().toString().take(8)
        val maxExisting = files.values.maxOfOrNull { it.createdTime } ?: 0L
        val now = maxOf(System.currentTimeMillis(), maxExisting + 1000L)
        val file = FakeFile(
            id = id,
            name = name,
            mimeType = mimeType,
            parentId = parentId,
            bytes = fileBytes,
            createdTime = now,
            appProperties = appProps
        )
        files[id] = file

        return HttpResponse(200, buildFileJson(file, applyCorruption = true).toString())
    }

    override suspend fun delete(url: String, headers: Map<String, String>): HttpResponse {
        recordToken(headers)
        checkInterceptResponse()?.let { return it }

        val id = url.substringAfterLast("/").substringBefore("?")
        files.remove(id)
        return HttpResponse(204, "")
    }

    override suspend fun download(url: String, headers: Map<String, String>): HttpResponse {
        recordToken(headers)
        checkInterceptResponse()?.let { return it }

        val id = url.substringAfter("/files/").substringBefore("?")
        val file = files[id] ?: return HttpResponse(404, "File not found")
        return HttpResponse(200, "", rawBytes = file.bytes)
    }
}
