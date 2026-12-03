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
        val createdTime: Long
    )

    private data class PendingResumableSession(
        val sessionId: String,
        val name: String,
        val parentId: String,
        val mimeType: String
    )

    val files = mutableMapOf<String, FakeFile>()
    private val resumableSessions = mutableMapOf<String, PendingResumableSession>()

    var shouldFailNext: Boolean = false
    var failCountRemaining: Int = 0
    var failureMessage: String? = null
    var overrideFailureCode: Int? = null
    var lastUploadType: String? = null
    val receivedTokens = mutableListOf<String>()

    init {
        val folderId = "fake_matgari_folder_id"
        files[folderId] = FakeFile(
            id = folderId,
            name = GoogleDriveManager.DRIVE_FOLDER_NAME,
            mimeType = GoogleDriveManager.MIME_FOLDER,
            parentId = "root",
            bytes = ByteArray(0),
            createdTime = System.currentTimeMillis() - 100000
        )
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

    override suspend fun get(url: String, headers: Map<String, String>): HttpResponse {
        recordToken(headers)
        checkInterceptResponse()?.let { return it }

        if (url.contains("files") && url.contains("parents")) {
            val folderId = files.values.find { it.name == GoogleDriveManager.DRIVE_FOLDER_NAME }?.id ?: "fake_matgari_folder_id"
            val folderFiles = files.values.filter { it.parentId == folderId && it.mimeType != GoogleDriveManager.MIME_FOLDER }
                .sortedByDescending { it.createdTime }

            val listJson = JSONObject().apply {
                val array = JSONArray()
                folderFiles.forEach { f ->
                    array.put(JSONObject().apply {
                        put("id", f.id)
                        put("name", f.name)
                        put("size", f.bytes.size.toString())
                        put("createdTime", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).format(Date(f.createdTime)))
                    })
                }
                put("files", array)
            }
            return HttpResponse(200, listJson.toString())
        }

        if (url.contains("files") && url.contains("name")) {
            val folder = files.values.find { it.name == GoogleDriveManager.DRIVE_FOLDER_NAME && it.mimeType == GoogleDriveManager.MIME_FOLDER }
            val listJson = JSONObject().apply {
                val array = JSONArray()
                if (folder != null) {
                    array.put(JSONObject().apply {
                        put("id", folder.id)
                        put("name", folder.name)
                        put("mimeType", folder.mimeType)
                    })
                }
                put("files", array)
            }
            return HttpResponse(200, listJson.toString())
        }

        return HttpResponse(404, "{\"error\": \"Not found\"}")
    }

    override suspend fun postJson(url: String, jsonBody: String, headers: Map<String, String>): HttpResponse {
        recordToken(headers)
        checkInterceptResponse()?.let { return it }

        if (url.contains("uploadType=resumable")) {
            val meta = JSONObject(jsonBody)
            val name = meta.optString("name", "backup.db")
            val parents = meta.optJSONArray("parents")
            val parentId = if (parents != null && parents.length() > 0) parents.getString(0) else "root"
            val sessionId = "resumable_" + UUID.randomUUID().toString().take(8)
            val sessionUri = "https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable&upload_id=$sessionId"
            resumableSessions[sessionUri] = PendingResumableSession(
                sessionId = sessionId,
                name = name,
                parentId = parentId,
                mimeType = headers["X-Upload-Content-Type"] ?: "application/octet-stream"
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
        val file = FakeFile(id, name, mimeType, "root", ByteArray(0), System.currentTimeMillis())
        files[id] = file
        return HttpResponse(200, JSONObject().apply {
            put("id", id)
            put("name", name)
            put("mimeType", mimeType)
        }.toString())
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
        val name = meta.optString("name", "backup.db")
        val parents = meta.optJSONArray("parents")
        val parentId = if (parents != null && parents.length() > 0) parents.getString(0) else "root"
        val id = "file_" + UUID.randomUUID().toString().take(8)
        val maxExisting = files.values.maxOfOrNull { it.createdTime } ?: 0L
        val now = maxOf(System.currentTimeMillis(), maxExisting + 1000L)
        val file = FakeFile(id, name, mimeType, parentId, fileBytes, now)
        files[id] = file

        return HttpResponse(200, JSONObject().apply {
            put("id", id)
            put("name", name)
            put("size", fileBytes.size.toString())
            put("createdTime", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).format(Date(now)))
        }.toString())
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
        val folderId = files.values.find { it.name == GoogleDriveManager.DRIVE_FOLDER_NAME }?.id ?: "fake_matgari_folder_id"
        val name = session?.name ?: "resumable_backup.db"
        val parentId = session?.parentId ?: folderId
        val id = "file_" + UUID.randomUUID().toString().take(8)
        val maxExisting = files.values.maxOfOrNull { it.createdTime } ?: 0L
        val now = maxOf(System.currentTimeMillis(), maxExisting + 1000L)
        val file = FakeFile(id, name, mimeType, parentId, fileBytes, now)
        files[id] = file

        return HttpResponse(200, JSONObject().apply {
            put("id", id)
            put("name", name)
            put("size", fileBytes.size.toString())
            put("createdTime", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).format(Date(now)))
        }.toString())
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
