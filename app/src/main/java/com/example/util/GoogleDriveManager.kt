package com.example.util

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import androidx.annotation.VisibleForTesting
import com.example.data.local.AppDatabase
import com.example.data.model.AuditLogEntity
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInClient
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class HttpResponse(
    val statusCode: Int,
    val body: String,
    val headers: Map<String, List<String>> = emptyMap(),
    val rawBytes: ByteArray? = null
) {
    val isSuccessful: Boolean get() = statusCode in 200..299
}

interface DriveTransport {
    suspend fun get(url: String, headers: Map<String, String>): HttpResponse
    suspend fun postJson(url: String, jsonBody: String, headers: Map<String, String>): HttpResponse
    suspend fun postMultipart(
        url: String,
        metadataJson: String,
        fileBytes: ByteArray,
        mimeType: String,
        headers: Map<String, String>
    ): HttpResponse
    suspend fun putBytes(
        url: String,
        fileBytes: ByteArray,
        mimeType: String,
        headers: Map<String, String>
    ): HttpResponse
    suspend fun delete(url: String, headers: Map<String, String>): HttpResponse
    suspend fun download(url: String, headers: Map<String, String>): HttpResponse
}

class HttpUrlConnectionDriveTransport(
    private val connectTimeoutMs: Int = 15000,
    private val readTimeoutMs: Int = 30000
) : DriveTransport {

    override suspend fun get(url: String, headers: Map<String, String>): HttpResponse = withContext(Dispatchers.IO) {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        readResponse(conn)
    }

    override suspend fun postJson(url: String, jsonBody: String, headers: Map<String, String>): HttpResponse = withContext(Dispatchers.IO) {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        conn.outputStream.use { os ->
            os.write(jsonBody.toByteArray(Charsets.UTF_8))
        }
        readResponse(conn)
    }

    override suspend fun postMultipart(
        url: String,
        metadataJson: String,
        fileBytes: ByteArray,
        mimeType: String,
        headers: Map<String, String>
    ): HttpResponse = withContext(Dispatchers.IO) {
        val boundary = "-------MatgariDriveBoundary" + System.currentTimeMillis()
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            doOutput = true
            setRequestProperty("Content-Type", "multipart/related; boundary=$boundary")
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }

        conn.outputStream.use { os ->
            val writer = PrintWriter(OutputStreamWriter(os, Charsets.UTF_8), true)
            // Part 1: Metadata
            writer.append("--$boundary\r\n")
            writer.append("Content-Type: application/json; charset=UTF-8\r\n\r\n")
            writer.append(metadataJson).append("\r\n")
            writer.flush()

            // Part 2: Media
            writer.append("--$boundary\r\n")
            writer.append("Content-Type: $mimeType\r\n\r\n")
            writer.flush()

            os.write(fileBytes)
            os.flush()

            writer.append("\r\n")
            writer.append("--$boundary--\r\n")
            writer.flush()
        }
        readResponse(conn)
    }

    override suspend fun putBytes(
        url: String,
        fileBytes: ByteArray,
        mimeType: String,
        headers: Map<String, String>
    ): HttpResponse = withContext(Dispatchers.IO) {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "PUT"
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            doOutput = true
            setFixedLengthStreamingMode(fileBytes.size)
            setRequestProperty("Content-Type", mimeType)
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        conn.outputStream.use { os ->
            os.write(fileBytes)
            os.flush()
        }
        readResponse(conn)
    }

    override suspend fun delete(url: String, headers: Map<String, String>): HttpResponse = withContext(Dispatchers.IO) {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "DELETE"
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        readResponse(conn)
    }

    override suspend fun download(url: String, headers: Map<String, String>): HttpResponse = withContext(Dispatchers.IO) {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        val code = conn.responseCode
        val headerMap = conn.headerFields ?: emptyMap()
        val stream: InputStream? = if (code in 200..299) conn.inputStream else conn.errorStream
        val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
        HttpResponse(
            statusCode = code,
            body = if (code in 200..299) "" else String(bytes, Charsets.UTF_8),
            headers = headerMap,
            rawBytes = bytes
        )
    }

    private fun readResponse(conn: HttpURLConnection): HttpResponse {
        val code = conn.responseCode
        val headerMap = conn.headerFields ?: emptyMap()
        val stream: InputStream? = if (code in 200..299) conn.inputStream else conn.errorStream
        val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
        return HttpResponse(statusCode = code, body = body, headers = headerMap)
    }
}

/**
 * Pure, testable function that classifies Drive HTTP & network errors into user-friendly Arabic messages.
 */
fun classifyDriveError(
    statusCode: Int? = null,
    responseBody: String? = null,
    throwable: Throwable? = null
): String {
    val body = responseBody.orEmpty()
    val exMsg = throwable?.message.orEmpty()
    val combined = "$body $exMsg"

    if (statusCode == 401 || combined.contains("HTTP 401")) {
        return "يحتاج الربط إلى إعادة تسجيل الدخول"
    }
    if (statusCode == 403 || combined.contains("HTTP 403")) {
        if (combined.contains("storageQuotaExceeded", ignoreCase = true) ||
            combined.contains("quotaExceeded", ignoreCase = true)
        ) {
            return "مساحة Google Drive ممتلئة"
        }
        return "غير مصرح بالوصول إلى Google Drive"
    }
    if ((statusCode != null && statusCode in 500..599) || Regex("HTTP 5\\d\\d").containsMatchIn(combined)) {
        return "خدمة Google غير متاحة مؤقتاً"
    }
    if (throwable is UnknownHostException || throwable is IOException) {
        return "لا يوجد اتصال بالإنترنت"
    }
    return when {
        statusCode != null -> "فشل الاتصال بـ Google Drive (رمز $statusCode)"
        !throwable?.localizedMessage.isNullOrBlank() -> throwable!!.localizedMessage!!
        else -> "حدث خطأ أثناء الاتصال بـ Google Drive"
    }
}

data class DriveBackupItem(
    val id: String,
    val name: String,
    val size: Long,
    val createdTime: Long,
    val isEncrypted: Boolean
) {
    val sizeBytes: Long get() = size
}

data class DriveState(
    val connectedAccount: String? = null,
    val isConnected: Boolean = false,
    val autoUploadEnabled: Boolean = false,
    val wifiOnly: Boolean = true,
    val needsReauth: Boolean = false,
    val retentionCount: Int = 10,
    val lastOffDeviceBackupAt: Long = 0L,
    val lastDriveUploadAt: Long = 0L,
    val lastDriveError: String? = null,
    val isUploading: Boolean = false,
    val lastUploadFileName: String? = null,
    val lastUploadSizeBytes: Long = 0L
) {
    val isAutoUploadEnabled: Boolean get() = autoUploadEnabled
    val lastUploadTime: Long get() = lastDriveUploadAt
    val lastError: String? get() = lastDriveError
}

class GoogleDriveManager(
    private val context: Context,
    private val db: AppDatabase? = null,
    private var transport: DriveTransport = HttpUrlConnectionDriveTransport()
) {

    companion object {
        const val DRIVE_FOLDER_NAME = "متجري - نسخ احتياطية"
        const val MIME_FOLDER = "application/vnd.google-apps.folder"
        const val MIME_OCTET = "application/octet-stream"
        const val SCOPE_DRIVE_FILE = "https://www.googleapis.com/auth/drive.file"
        const val PREFS_NAME = "matgari_drive_prefs"

        const val KEY_CONNECTED_ACCOUNT = "drive_connected_account"
        const val KEY_AUTO_UPLOAD = "drive_auto_upload_enabled"
        const val KEY_WIFI_ONLY = "drive_wifi_only"
        const val KEY_NEEDS_REAUTH = "drive_needs_reauth"
        const val KEY_RETENTION_COUNT = "drive_retention_count"
        const val KEY_LAST_OFF_DEVICE_BACKUP_AT = "lastOffDeviceBackupAt"
        const val KEY_LAST_DRIVE_UPLOAD_AT = "lastDriveUploadAt"
        const val KEY_LAST_DRIVE_ERROR = "lastDriveError"

        const val RESUMABLE_THRESHOLD_BYTES = 4 * 1024 * 1024 // 4 MB
        const val REAUTH_REQUIRED_MESSAGE = "يحتاج الربط إلى إعادة تسجيل الدخول"

        val RETENTION_OPTIONS = listOf(5, 10, 30)

        @Volatile
        private var lastInstance: GoogleDriveManager? = null

        fun peekInstance(): GoogleDriveManager? = lastInstance

        fun classifyError(
            statusCode: Int? = null,
            responseBody: String? = null,
            throwable: Throwable? = null
        ): String = com.example.util.classifyDriveError(statusCode, responseBody, throwable)

        fun classifyDriveError(
            statusCode: Int? = null,
            responseBody: String? = null,
            throwable: Throwable? = null
        ): String = com.example.util.classifyDriveError(statusCode, responseBody, throwable)
    }

    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @VisibleForTesting
    internal var mockTokenProvider: (() -> String?)? = null

    @VisibleForTesting
    internal var mockTokenClearer: ((String) -> Unit)? = null

    @VisibleForTesting
    internal val clearedTokensForTesting = mutableListOf<String>()

    private val _state = MutableStateFlow(readCurrentState())
    val state: StateFlow<DriveState> = _state.asStateFlow()

    init {
        lastInstance = this
    }

    fun isConnected(): Boolean = state.value.isConnected

    @VisibleForTesting
    internal fun setTransportForTesting(testTransport: DriveTransport) {
        this.transport = testTransport
    }

    private fun readCurrentState(): DriveState {
        val account = prefs.getString(KEY_CONNECTED_ACCOUNT, null)
        return DriveState(
            connectedAccount = account,
            isConnected = !account.isNullOrBlank(),
            autoUploadEnabled = prefs.getBoolean(KEY_AUTO_UPLOAD, false),
            wifiOnly = prefs.getBoolean(KEY_WIFI_ONLY, true),
            needsReauth = prefs.getBoolean(KEY_NEEDS_REAUTH, false),
            retentionCount = prefs.getInt(KEY_RETENTION_COUNT, 10),
            lastOffDeviceBackupAt = prefs.getLong(KEY_LAST_OFF_DEVICE_BACKUP_AT, 0L),
            lastDriveUploadAt = prefs.getLong(KEY_LAST_DRIVE_UPLOAD_AT, 0L),
            lastDriveError = prefs.getString(KEY_LAST_DRIVE_ERROR, null),
            isUploading = false,
            lastUploadFileName = prefs.getString("lastDriveUploadFileName", null),
            lastUploadSizeBytes = prefs.getLong("lastDriveUploadSizeBytes", 0L)
        )
    }

    private fun updateState(block: (DriveState) -> DriveState) {
        _state.value = block(_state.value)
    }

    fun getGoogleSignInClient(): GoogleSignInClient {
        val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestEmail()
            .requestScopes(Scope(SCOPE_DRIVE_FILE))
            .build()
        return GoogleSignIn.getClient(context, gso)
    }

    fun getSignInIntent(): Intent {
        return getGoogleSignInClient().signInIntent
    }

    fun handleSignInResult(data: Intent?): Result<String> {
        return try {
            val task = GoogleSignIn.getSignedInAccountFromIntent(data)
            val account = task.getResult(ApiException::class.java)
            val email = account?.email ?: account?.displayName ?: "Google Account"
            setConnectedAccount(email)
            Result.success(email)
        } catch (e: Exception) {
            val msg = e.localizedMessage ?: "فشل تسجيل الدخول بـ Google"
            setLastError(msg)
            Result.failure(e)
        }
    }

    fun setConnectedAccount(account: String?) {
        prefs.edit().apply {
            if (account != null) {
                putString(KEY_CONNECTED_ACCOUNT, account)
                putBoolean(KEY_NEEDS_REAUTH, false)
                remove(KEY_LAST_DRIVE_ERROR)
            } else {
                remove(KEY_CONNECTED_ACCOUNT)
                putBoolean(KEY_AUTO_UPLOAD, false)
                putBoolean(KEY_NEEDS_REAUTH, false)
            }
        }.apply()
        updateState {
            it.copy(
                connectedAccount = account,
                isConnected = !account.isNullOrBlank(),
                needsReauth = false,
                lastDriveError = if (account != null) null else it.lastDriveError
            )
        }
    }

    /**
     * Signs out from Google Drive and clears all Drive settings:
     * connected account, autoUploadEnabled, lastDriveError, wifiOnly (reset to default true), needsReauth.
     */
    fun signOut() {
        try {
            getGoogleSignInClient().signOut()
        } catch (_: Exception) {
        }
        prefs.edit()
            .remove(KEY_CONNECTED_ACCOUNT)
            .putBoolean(KEY_AUTO_UPLOAD, false)
            .remove(KEY_LAST_DRIVE_ERROR)
            .putBoolean(KEY_WIFI_ONLY, true)
            .putBoolean(KEY_NEEDS_REAUTH, false)
            .apply()
        updateState {
            it.copy(
                connectedAccount = null,
                isConnected = false,
                autoUploadEnabled = false,
                lastDriveError = null,
                wifiOnly = true,
                needsReauth = false
            )
        }
    }

    fun getConnectedAccount(): String? = state.value.connectedAccount

    fun isAutoUploadEnabled(): Boolean = prefs.getBoolean(KEY_AUTO_UPLOAD, false)

    fun setAutoUploadEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_UPLOAD, enabled).apply()
        updateState { it.copy(autoUploadEnabled = enabled) }
    }

    fun isWifiOnly(): Boolean = prefs.getBoolean(KEY_WIFI_ONLY, true)

    fun setWifiOnly(wifiOnly: Boolean) {
        prefs.edit().putBoolean(KEY_WIFI_ONLY, wifiOnly).apply()
        updateState { it.copy(wifiOnly = wifiOnly) }
        if ((ENABLE_DRIVE_API_LINKING || DriveUploadWorker.allowSchedulingInTests) && isConnected() && isAutoUploadEnabled()) {
            try {
                DriveUploadWorker.schedule(context, wifiOnly = wifiOnly)
            } catch (_: Exception) {
            }
        }
    }

    fun recordOffDeviceBackup(timestamp: Long = System.currentTimeMillis()) {
        prefs.edit().putLong(KEY_LAST_OFF_DEVICE_BACKUP_AT, timestamp).apply()
        updateState { it.copy(lastOffDeviceBackupAt = timestamp) }
    }

    fun getRetentionCount(): Int = prefs.getInt(KEY_RETENTION_COUNT, 10)

    fun setRetentionCount(count: Int) {
        val valid = if (count in RETENTION_OPTIONS) count else 10
        prefs.edit().putInt(KEY_RETENTION_COUNT, valid).apply()
        updateState { it.copy(retentionCount = valid) }
    }

    fun getLastError(): String? = state.value.lastDriveError

    fun setLastError(error: String?) {
        val isReauthErr = error?.contains("إعادة تسجيل الدخول") == true
        prefs.edit().apply {
            if (error != null) putString(KEY_LAST_DRIVE_ERROR, error) else remove(KEY_LAST_DRIVE_ERROR)
            if (isReauthErr) putBoolean(KEY_NEEDS_REAUTH, true)
        }.apply()
        updateState {
            it.copy(
                lastDriveError = error,
                needsReauth = if (isReauthErr) true else it.needsReauth
            )
        }
    }

    private fun markNeedsReauth(message: String = REAUTH_REQUIRED_MESSAGE) {
        prefs.edit()
            .putString(KEY_LAST_DRIVE_ERROR, message)
            .putBoolean(KEY_NEEDS_REAUTH, true)
            .apply()
        updateState {
            it.copy(
                lastDriveError = message,
                needsReauth = true
            )
        }
    }

    private fun clearNeedsReauth() {
        if (_state.value.needsReauth) {
            prefs.edit().putBoolean(KEY_NEEDS_REAUTH, false).apply()
            updateState { it.copy(needsReauth = false) }
        }
    }

    private fun recordUploadSuccess(fileName: String, sizeBytes: Long, now: Long) {
        prefs.edit()
            .putLong(KEY_LAST_DRIVE_UPLOAD_AT, now)
            .putLong(KEY_LAST_OFF_DEVICE_BACKUP_AT, now)
            .putString("lastDriveUploadFileName", fileName)
            .putLong("lastDriveUploadSizeBytes", sizeBytes)
            .remove(KEY_LAST_DRIVE_ERROR)
            .putBoolean(KEY_NEEDS_REAUTH, false)
            .apply()
        updateState {
            it.copy(
                lastDriveUploadAt = now,
                lastOffDeviceBackupAt = now,
                lastUploadFileName = fileName,
                lastUploadSizeBytes = sizeBytes,
                lastDriveError = null,
                needsReauth = false
            )
        }
    }

    suspend fun getAccessToken(): String? = withContext(Dispatchers.IO) {
        mockTokenProvider?.let { return@withContext it.invoke() }
        val account = GoogleSignIn.getLastSignedInAccount(context) ?: return@withContext null
        val androidAccount = account.account ?: return@withContext null
        return@withContext try {
            GoogleAuthUtil.getToken(context, androidAccount, "oauth2:$SCOPE_DRIVE_FILE")
        } catch (e: Exception) {
            setLastError(e.localizedMessage ?: "فشل الحصول على تصريح الوصول لـ Google Drive")
            null
        }
    }

    suspend fun clearAccessToken(token: String) = withContext(Dispatchers.IO) {
        clearedTokensForTesting.add(token)
        mockTokenClearer?.let {
            it.invoke(token)
            return@withContext
        }
        try {
            GoogleAuthUtil.clearToken(context, token)
        } catch (_: Exception) {
        }
    }

    /**
     * Executes an HTTP request with automatic 1-time token refresh on HTTP 401.
     */
    private suspend fun executeHttpWithAuthRetry(
        initialToken: String? = null,
        requestBlock: suspend (token: String) -> HttpResponse
    ): Result<Pair<String, HttpResponse>> {
        val token1 = initialToken ?: getAccessToken()
        if (token1 == null) {
            markNeedsReauth(REAUTH_REQUIRED_MESSAGE)
            return Result.failure(IllegalStateException(REAUTH_REQUIRED_MESSAGE))
        }

        val res1 = try {
            requestBlock(token1)
        } catch (e: Exception) {
            val classified = classifyDriveError(throwable = e)
            if (classified == REAUTH_REQUIRED_MESSAGE) {
                markNeedsReauth(classified)
            } else {
                setLastError(classified)
            }
            return Result.failure(IllegalStateException(classified, e))
        }

        if (res1.statusCode != 401) {
            if (res1.isSuccessful) {
                clearNeedsReauth()
            }
            return Result.success(token1 to res1)
        }

        // Received 401 -> clear cached token, request new token, and retry ONCE
        clearAccessToken(token1)
        val token2 = getAccessToken()
        if (token2 == null) {
            markNeedsReauth(REAUTH_REQUIRED_MESSAGE)
            return Result.failure(IllegalStateException(REAUTH_REQUIRED_MESSAGE))
        }

        val res2 = try {
            requestBlock(token2)
        } catch (e: Exception) {
            val classified = classifyDriveError(throwable = e)
            if (classified == REAUTH_REQUIRED_MESSAGE) {
                markNeedsReauth(classified)
            } else {
                setLastError(classified)
            }
            return Result.failure(IllegalStateException(classified, e))
        }

        if (res2.statusCode == 401) {
            markNeedsReauth(REAUTH_REQUIRED_MESSAGE)
            return Result.failure(IllegalStateException(REAUTH_REQUIRED_MESSAGE))
        }

        if (res2.isSuccessful) {
            clearNeedsReauth()
        }
        return Result.success(token2 to res2)
    }

    suspend fun findOrCreateAppFolder(token: String? = null): Result<Pair<String, String>> = withContext(Dispatchers.IO) {
        try {
            val query = URLEncoder.encode("name = '$DRIVE_FOLDER_NAME' and mimeType = '$MIME_FOLDER' and trashed = false", "UTF-8")
            val url = "https://www.googleapis.com/drive/v3/files?q=$query&fields=files(id,name)"
            val searchAttempt = executeHttpWithAuthRetry(token) { activeToken ->
                transport.get(url, mapOf("Authorization" to "Bearer $activeToken"))
            }
            if (searchAttempt.isFailure) {
                return@withContext Result.failure(searchAttempt.exceptionOrNull()!!)
            }

            val (activeToken, res) = searchAttempt.getOrThrow()
            if (res.isSuccessful) {
                val json = JSONObject(res.body)
                val files = json.optJSONArray("files")
                if (files != null && files.length() > 0) {
                    val folderId = files.getJSONObject(0).getString("id")
                    return@withContext Result.success(activeToken to folderId)
                }
            } else {
                val err = classifyDriveError(res.statusCode, res.body)
                setLastError(err)
                return@withContext Result.failure(IllegalStateException(err))
            }

            // Create folder
            val createUrl = "https://www.googleapis.com/drive/v3/files"
            val createBody = JSONObject().apply {
                put("name", DRIVE_FOLDER_NAME)
                put("mimeType", MIME_FOLDER)
            }.toString()
            val createAttempt = executeHttpWithAuthRetry(activeToken) { tkn ->
                transport.postJson(createUrl, createBody, mapOf("Authorization" to "Bearer $tkn"))
            }
            if (createAttempt.isFailure) {
                return@withContext Result.failure(createAttempt.exceptionOrNull()!!)
            }
            val (finalToken, createRes) = createAttempt.getOrThrow()
            if (createRes.isSuccessful) {
                val folderId = JSONObject(createRes.body).getString("id")
                return@withContext Result.success(finalToken to folderId)
            } else {
                val err = classifyDriveError(createRes.statusCode, createRes.body)
                setLastError(err)
                return@withContext Result.failure(IllegalStateException(err))
            }
        } catch (e: Exception) {
            val err = classifyDriveError(throwable = e)
            setLastError(err)
            Result.failure(IllegalStateException(err, e))
        }
    }

    suspend fun uploadBackupBytes(
        bytes: ByteArray,
        isEncrypted: Boolean,
        customFileName: String? = null
    ): Result<DriveBackupItem> = withContext(Dispatchers.IO) {
        updateState { it.copy(isUploading = true) }
        try {
            val folderRes = findOrCreateAppFolder()
            if (folderRes.isFailure) {
                return@withContext Result.failure(folderRes.exceptionOrNull()!!)
            }
            val (tokenAfterFolder, folderId) = folderRes.getOrThrow()

            val now = System.currentTimeMillis()
            val timeStr = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(now))
            val ext = if (isEncrypted) "db.crypt" else "db"
            val fileName = customFileName ?: "matgari_backup_$timeStr.$ext"

            val metadataJson = JSONObject().apply {
                put("name", fileName)
                put("parents", JSONArray().put(folderId))
            }.toString()

            val uploadAttempt: Result<Pair<String, HttpResponse>> = if (bytes.size > RESUMABLE_THRESHOLD_BYTES) {
                // Resumable upload (> 4 MB): Step 1 initiate session, Step 2 PUT bytes
                val initUrl = "https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable"
                val initAttempt = executeHttpWithAuthRetry(tokenAfterFolder) { tkn ->
                    transport.postJson(
                        url = initUrl,
                        jsonBody = metadataJson,
                        headers = mapOf(
                            "Authorization" to "Bearer $tkn",
                            "X-Upload-Content-Type" to MIME_OCTET,
                            "X-Upload-Content-Length" to bytes.size.toString()
                        )
                    )
                }
                if (initAttempt.isFailure) {
                    return@withContext Result.failure(initAttempt.exceptionOrNull()!!)
                }
                val (tokenAfterInit, initRes) = initAttempt.getOrThrow()
                if (!initRes.isSuccessful) {
                    val err = classifyDriveError(initRes.statusCode, initRes.body)
                    setLastError(err)
                    return@withContext Result.failure(IllegalStateException(err))
                }
                val sessionUri = initRes.headers.entries
                    .firstOrNull { it.key.equals("Location", ignoreCase = true) }
                    ?.value
                    ?.firstOrNull()
                    ?: run {
                        try {
                            JSONObject(initRes.body).optString("location", "").takeIf { it.isNotBlank() }
                        } catch (_: Exception) {
                            null
                        }
                    }
                    ?: "https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable&upload_id=session"

                executeHttpWithAuthRetry(tokenAfterInit) { tkn ->
                    transport.putBytes(
                        url = sessionUri,
                        fileBytes = bytes,
                        mimeType = MIME_OCTET,
                        headers = mapOf(
                            "Authorization" to "Bearer $tkn",
                            "Content-Length" to bytes.size.toString()
                        )
                    )
                }
            } else {
                // Multipart upload (<= 4 MB)
                val uploadUrl = "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart"
                executeHttpWithAuthRetry(tokenAfterFolder) { tkn ->
                    transport.postMultipart(
                        url = uploadUrl,
                        metadataJson = metadataJson,
                        fileBytes = bytes,
                        mimeType = MIME_OCTET,
                        headers = mapOf("Authorization" to "Bearer $tkn")
                    )
                }
            }

            if (uploadAttempt.isFailure) {
                return@withContext Result.failure(uploadAttempt.exceptionOrNull()!!)
            }

            val (finalToken, res) = uploadAttempt.getOrThrow()
            if (!res.isSuccessful) {
                val err = classifyDriveError(res.statusCode, res.body)
                setLastError(err)
                return@withContext Result.failure(IllegalStateException(err))
            }

            val resJson = JSONObject(res.body)
            val fileId = resJson.getString("id")
            val item = DriveBackupItem(
                id = fileId,
                name = fileName,
                size = bytes.size.toLong(),
                createdTime = now,
                isEncrypted = isEncrypted
            )

            recordUploadSuccess(fileName, bytes.size.toLong(), now)

            // Log to AuditLog if db available
            db?.auditLogDao()?.insertLog(
                AuditLogEntity(
                    userId = "system",
                    userName = "Google Drive",
                    action = "نسخ احتياطي سحابي",
                    details = "تم رفع نسخة احتياطية سحابية ($fileName - ${formatBytes(bytes.size.toLong())})"
                )
            )

            // Prune older backups
            pruneOldBackups(getRetentionCount(), finalToken, folderId)

            Result.success(item)
        } catch (e: Exception) {
            val msg = classifyDriveError(throwable = e)
            setLastError(msg)
            Result.failure(IllegalStateException(msg, e))
        } finally {
            updateState { it.copy(isUploading = false) }
        }
    }

    suspend fun uploadCurrentDatabase(
        targetDb: AppDatabase,
        backupPassword: String? = null
    ): Result<DriveBackupItem> = withContext(Dispatchers.IO) {
        try {
            val payloadString = BackupHelper.createBackupPayload(targetDb, backupPassword)
            val bytes = BackupHelper.gzipCompress(payloadString.toByteArray(Charsets.UTF_8))
            val isEncrypted = !backupPassword.isNullOrBlank()
            uploadBackupBytes(bytes, isEncrypted)
        } catch (e: Exception) {
            setLastError(e.localizedMessage ?: "فشل إنشاء النسخة الاحتياطية للرفع")
            Result.failure(e)
        }
    }

    suspend fun listBackups(): Result<List<DriveBackupItem>> = withContext(Dispatchers.IO) {
        try {
            val folderRes = findOrCreateAppFolder()
            if (folderRes.isFailure) {
                return@withContext Result.failure(folderRes.exceptionOrNull()!!)
            }
            val (tokenAfterFolder, folderId) = folderRes.getOrThrow()

            val query = URLEncoder.encode("'$folderId' in parents and trashed = false", "UTF-8")
            val url = "https://www.googleapis.com/drive/v3/files?q=$query&fields=files(id,name,size,createdTime)&orderBy=createdTime+desc"
            val listAttempt = executeHttpWithAuthRetry(tokenAfterFolder) { tkn ->
                transport.get(url, mapOf("Authorization" to "Bearer $tkn"))
            }
            if (listAttempt.isFailure) {
                return@withContext Result.failure(listAttempt.exceptionOrNull()!!)
            }

            val (_, res) = listAttempt.getOrThrow()
            if (!res.isSuccessful) {
                val err = classifyDriveError(res.statusCode, res.body)
                setLastError(err)
                return@withContext Result.failure(IllegalStateException(err))
            }

            val json = JSONObject(res.body)
            val filesArray = json.optJSONArray("files") ?: JSONArray()
            val list = mutableListOf<DriveBackupItem>()

            val isoFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
            for (i in 0 until filesArray.length()) {
                val f = filesArray.getJSONObject(i)
                val id = f.getString("id")
                val name = f.getString("name")
                val size = f.optLong("size", 0L)
                val dateStr = f.optString("createdTime", "")
                val time = try {
                    if (dateStr.isNotBlank()) isoFormat.parse(dateStr.take(19))?.time ?: System.currentTimeMillis() else System.currentTimeMillis()
                } catch (_: Exception) {
                    System.currentTimeMillis()
                }
                val isEnc = name.endsWith(".crypt") || name.endsWith(".mtgbkp") || name.contains(".enc.")
                list.add(DriveBackupItem(id = id, name = name, size = size, createdTime = time, isEncrypted = isEnc))
            }
            Result.success(list)
        } catch (e: Exception) {
            val err = classifyDriveError(throwable = e)
            setLastError(err)
            Result.failure(IllegalStateException(err, e))
        }
    }

    suspend fun downloadBackupBytes(fileId: String): Result<ByteArray> = withContext(Dispatchers.IO) {
        try {
            val url = "https://www.googleapis.com/drive/v3/files/$fileId?alt=media"
            val downloadAttempt = executeHttpWithAuthRetry { tkn ->
                transport.download(url, mapOf("Authorization" to "Bearer $tkn"))
            }
            if (downloadAttempt.isFailure) {
                return@withContext Result.failure(downloadAttempt.exceptionOrNull()!!)
            }
            val (_, res) = downloadAttempt.getOrThrow()
            if (!res.isSuccessful || res.rawBytes == null) {
                val err = classifyDriveError(res.statusCode, res.body)
                setLastError(err)
                return@withContext Result.failure(IllegalStateException(err))
            }
            Result.success(res.rawBytes)
        } catch (e: Exception) {
            val err = classifyDriveError(throwable = e)
            setLastError(err)
            Result.failure(IllegalStateException(err, e))
        }
    }

    suspend fun restoreFromDrive(
        fileId: String,
        targetDb: AppDatabase,
        backupPassword: String? = null
    ): RestoreOutcome = withContext(Dispatchers.IO) {
        val bytesResult = downloadBackupBytes(fileId)
        if (bytesResult.isFailure) {
            return@withContext RestoreOutcome(
                success = false,
                message = bytesResult.exceptionOrNull()?.localizedMessage ?: "فشل تنزيل ملف النسخة من Google Drive"
            )
        }
        val bytes = bytesResult.getOrThrow()
        BackupHelper.restoreBackupBytesWithDetails(
            db = targetDb,
            rawBytes = bytes,
            context = context,
            backupPassword = backupPassword
        )
    }

    suspend fun deleteBackup(fileId: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val url = "https://www.googleapis.com/drive/v3/files/$fileId"
            val deleteAttempt = executeHttpWithAuthRetry { tkn ->
                transport.delete(url, mapOf("Authorization" to "Bearer $tkn"))
            }
            if (deleteAttempt.isFailure) {
                return@withContext Result.failure(deleteAttempt.exceptionOrNull()!!)
            }
            val (_, res) = deleteAttempt.getOrThrow()
            if (!res.isSuccessful && res.statusCode != 404) {
                val err = classifyDriveError(res.statusCode, res.body)
                setLastError(err)
                return@withContext Result.failure(IllegalStateException(err))
            }
            Result.success(Unit)
        } catch (e: Exception) {
            val err = classifyDriveError(throwable = e)
            setLastError(err)
            Result.failure(IllegalStateException(err, e))
        }
    }

    suspend fun pruneOldBackups(
        retentionCount: Int,
        token: String? = null,
        folderId: String? = null
    ): Result<Int> = withContext(Dispatchers.IO) {
        try {
            val actualToken: String
            val actualFolderId: String
            if (token != null && folderId != null) {
                actualToken = token
                actualFolderId = folderId
            } else {
                val folderPair = findOrCreateAppFolder(token).getOrNull() ?: return@withContext Result.success(0)
                actualToken = folderPair.first
                actualFolderId = folder ?: folderPair.second
            }

            val query = URLEncoder.encode("'$actualFolderId' in parents and trashed = false", "UTF-8")
            val url = "https://www.googleapis.com/drive/v3/files?q=$query&fields=files(id,name,createdTime)&orderBy=createdTime+desc"
            val res = transport.get(url, mapOf("Authorization" to "Bearer $actualToken"))
            if (!res.isSuccessful) return@withContext Result.success(0)

            val json = JSONObject(res.body)
            val filesArray = json.optJSONArray("files") ?: return@withContext Result.success(0)
            var deletedCount = 0

            if (filesArray.length() > retentionCount) {
                for (i in retentionCount until filesArray.length()) {
                    val id = filesArray.getJSONObject(i).getString("id")
                    transport.delete("https://www.googleapis.com/drive/v3/files/$id", mapOf("Authorization" to "Bearer $actualToken"))
                    deletedCount++
                }
            }
            Result.success(deletedCount)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private val folder: String? get() = null

    private fun formatBytes(bytes: Long): String {
        return when {
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
            else -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
        }
    }
}
