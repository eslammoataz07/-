package com.example.util

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.VisibleForTesting
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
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
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStreamWriter
import java.io.PrintWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import java.security.MessageDigest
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

    suspend fun postMultipartFile(
        url: String,
        metadataJson: String,
        file: File,
        mimeType: String,
        headers: Map<String, String>
    ): HttpResponse = postMultipart(
        url = url,
        metadataJson = metadataJson,
        fileBytes = file.readBytes(),
        mimeType = mimeType,
        headers = headers
    )

    suspend fun putFile(
        url: String,
        file: File,
        mimeType: String,
        headers: Map<String, String>
    ): HttpResponse = putBytes(
        url = url,
        fileBytes = file.readBytes(),
        mimeType = mimeType,
        headers = headers
    )

    suspend fun downloadToFile(
        url: String,
        headers: Map<String, String>,
        destFile: File
    ): HttpResponse {
        val res = download(url, headers)
        if (res.isSuccessful && res.rawBytes != null) {
            destFile.parentFile?.mkdirs()
            FileOutputStream(destFile).use { fos ->
                fos.write(res.rawBytes)
                fos.flush()
            }
        }
        return res.copy(rawBytes = null)
    }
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

    override suspend fun postMultipartFile(
        url: String,
        metadataJson: String,
        file: File,
        mimeType: String,
        headers: Map<String, String>
    ): HttpResponse = withContext(Dispatchers.IO) {
        val boundary = "-------MatgariDriveBoundary" + System.currentTimeMillis()
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            doOutput = true
            setChunkedStreamingMode(64 * 1024)
            setRequestProperty("Content-Type", "multipart/related; boundary=$boundary")
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }

        conn.outputStream.use { os ->
            val writer = PrintWriter(OutputStreamWriter(os, Charsets.UTF_8), true)
            writer.append("--$boundary\r\n")
            writer.append("Content-Type: application/json; charset=UTF-8\r\n\r\n")
            writer.append(metadataJson).append("\r\n")
            writer.flush()

            writer.append("--$boundary\r\n")
            writer.append("Content-Type: $mimeType\r\n\r\n")
            writer.flush()

            FileInputStream(file).use { fis ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val read = fis.read(buf)
                    if (read <= 0) break
                    os.write(buf, 0, read)
                }
            }
            os.flush()

            writer.append("\r\n")
            writer.append("--$boundary--\r\n")
            writer.flush()
        }
        readResponse(conn)
    }

    override suspend fun putFile(
        url: String,
        file: File,
        mimeType: String,
        headers: Map<String, String>
    ): HttpResponse = withContext(Dispatchers.IO) {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "PUT"
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            doOutput = true
            val len = file.length()
            if (len in 0..Int.MAX_VALUE.toLong()) {
                setFixedLengthStreamingMode(len)
            } else {
                setChunkedStreamingMode(64 * 1024)
            }
            setRequestProperty("Content-Type", mimeType)
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        conn.outputStream.use { os ->
            FileInputStream(file).use { fis ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val read = fis.read(buf)
                    if (read <= 0) break
                    os.write(buf, 0, read)
                }
            }
            os.flush()
        }
        readResponse(conn)
    }

    override suspend fun downloadToFile(
        url: String,
        headers: Map<String, String>,
        destFile: File
    ): HttpResponse = withContext(Dispatchers.IO) {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        val code = conn.responseCode
        val headerMap = conn.headerFields ?: emptyMap()
        if (code in 200..299) {
            destFile.parentFile?.mkdirs()
            conn.inputStream.use { input ->
                FileOutputStream(destFile).use { fos ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        fos.write(buf, 0, read)
                    }
                    fos.flush()
                }
            }
            HttpResponse(statusCode = code, body = "", headers = headerMap)
        } else {
            val body = conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            HttpResponse(statusCode = code, body = body, headers = headerMap)
        }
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
        return GoogleDriveManager.REAUTH_REQUIRED_MESSAGE
    }
    if (statusCode == 403 || combined.contains("HTTP 403")) {
        if (combined.contains("storageQuotaExceeded", ignoreCase = true) ||
            combined.contains("quotaExceeded", ignoreCase = true)
        ) {
            return "مساحة Google Drive ممتلئة"
        }
        return "غير مصرح بالوصول إلى Google Drive — أعد الربط"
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
    val isEncrypted: Boolean,
    val sha256: String? = null,
    val md5Checksum: String? = null
) {
    val sizeBytes: Long get() = size
}

data class DriveState(
    val connectedAccount: String? = null,
    val isConnected: Boolean = false,
    val autoUploadEnabled: Boolean = false,
    val wifiOnly: Boolean = true,
    val needsReauth: Boolean = false,
    val retentionCount: Int = GoogleDriveManager.DEFAULT_RETENTION_COUNT,
    val lastOffDeviceBackupAt: Long = 0L,
    val lastDriveUploadAt: Long = 0L,
    val lastDriveError: String? = null,
    val isUploading: Boolean = false,
    val lastUploadFileName: String? = null,
    val lastUploadSizeBytes: Long = 0L,
    val lastLocalBackupPath: String? = null,
    val hasAcceptedPrivacyNotice: Boolean = false
) {
    val isAutoUploadEnabled: Boolean get() = autoUploadEnabled
    val lastUploadTime: Long get() = lastDriveUploadAt
    val lastError: String? get() = lastDriveError
}

class GoogleDriveManager(
    private val context: Context,
    private val db: AppDatabase? = null,
    private var transport: DriveTransport = HttpUrlConnectionDriveTransport(),
    deferInitialPrefsLoad: Boolean = false
) {

    companion object {
        const val APP_DATA_FOLDER = "appDataFolder"
        const val MIME_OCTET = "application/octet-stream"
        const val SCOPE_DRIVE_APPDATA = "https://www.googleapis.com/auth/drive.appdata"
        const val PREFS_NAME = "matgari_drive_prefs"

        const val KEY_CONNECTED_ACCOUNT = "drive_connected_account"
        const val KEY_AUTO_UPLOAD = "drive_auto_upload_enabled"
        const val KEY_WIFI_ONLY = "drive_wifi_only"
        const val KEY_NEEDS_REAUTH = "drive_needs_reauth"
        const val KEY_RETENTION_COUNT = "drive_retention_count"
        const val KEY_LAST_OFF_DEVICE_BACKUP_AT = "lastOffDeviceBackupAt"
        const val KEY_LAST_DRIVE_UPLOAD_AT = "lastDriveUploadAt"
        const val KEY_LAST_DRIVE_ERROR = "lastDriveError"
        const val KEY_LAST_LOCAL_BACKUP_PATH = "lastDriveLocalBackupPath"
        const val KEY_PRIVACY_NOTICE_ACCEPTED = "drive_privacy_notice_accepted"

        const val DEFAULT_RETENTION_COUNT = 10
        const val RESUMABLE_THRESHOLD_BYTES = 4 * 1024 * 1024 // 4 MB
        const val REAUTH_REQUIRED_MESSAGE = "انتهت صلاحية الربط مع Google Drive — أعد الربط لإعادة تسجيل الدخول"
        const val UNENCRYPTED_UPLOAD_REJECTED_MESSAGE =
            "الرفع إلى Google Drive مسموح للنسخ المشفرة فقط (AES-256-GCM) لحماية بيانات المتجر"
        const val ENCRYPTION_PASSWORD_WARNING_AR =
            "إذا نسيت كلمة مرور النسخ فلن تستطيع استعادتها"
        const val PRIVACY_NOTICE_AR =
            "تُرفع النسخ الاحتياطية مشفّرة بالكامل (AES-256-GCM) داخل مجلد التطبيق المخفي (appDataFolder) في حساب Google Drive الخاص بك فقط. لا يستطيع متجري الوصول إلى أي ملفات أخرى في Drive."
        const val UPLOAD_VERIFICATION_FAILED_MESSAGE =
            "فشل التحقق من سلامة النسخة المرفوعة على Google Drive (عدم تطابق الحجم أو البصمة)؛ تم الاحتفاظ بالنسخة المحلية سليمة"

        const val NOTIFICATION_ID_DRIVE_FAILURE = 4902
        const val APP_PROPERTY_APP_KEY = "app"
        const val APP_PROPERTY_APP_VALUE = "matgari"
        const val APP_PROPERTY_ENCRYPTED_KEY = "encrypted"
        const val APP_PROPERTY_SHA256_KEY = "sha256"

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

        fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            return digest.joinToString("") { "%02x".format(it) }
        }

        fun md5Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("MD5").digest(bytes)
            return digest.joinToString("") { "%02x".format(it) }
        }

        fun sha256Hex(file: File): String = digestHex(file, "SHA-256")

        fun md5Hex(file: File): String = digestHex(file, "MD5")

        private fun digestHex(file: File, algorithm: String): String {
            val md = MessageDigest.getInstance(algorithm)
            FileInputStream(file).use { fis ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val read = fis.read(buf)
                    if (read <= 0) break
                    md.update(buf, 0, read)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        fun isMatgariBackupFile(name: String, appProperties: JSONObject? = null): Boolean {
            if (appProperties?.optString(APP_PROPERTY_APP_KEY) == APP_PROPERTY_APP_VALUE) {
                return true
            }
            return name.startsWith("matgari_backup_") || name.startsWith(AutoBackupManager.AUTO_BACKUP_PREFIX)
        }
    }

    private val prefs: SharedPreferences by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        (context.applicationContext ?: context).getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    @VisibleForTesting
    internal var mockTokenProvider: (() -> String?)? = null

    @VisibleForTesting
    internal var mockTokenClearer: ((String) -> Unit)? = null

    @VisibleForTesting
    internal val clearedTokensForTesting = mutableListOf<String>()

    private val _state = MutableStateFlow(
        if (deferInitialPrefsLoad) DriveState() else readCurrentState()
    )
    val state: StateFlow<DriveState> = _state.asStateFlow()

    init {
        lastInstance = this
    }

    fun reloadFromPrefs() {
        _state.value = readCurrentState().copy(isUploading = _state.value.isUploading)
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
            retentionCount = prefs.getInt(KEY_RETENTION_COUNT, DEFAULT_RETENTION_COUNT),
            lastOffDeviceBackupAt = prefs.getLong(KEY_LAST_OFF_DEVICE_BACKUP_AT, 0L),
            lastDriveUploadAt = prefs.getLong(KEY_LAST_DRIVE_UPLOAD_AT, 0L),
            lastDriveError = prefs.getString(KEY_LAST_DRIVE_ERROR, null),
            isUploading = false,
            lastUploadFileName = prefs.getString("lastDriveUploadFileName", null),
            lastUploadSizeBytes = prefs.getLong("lastDriveUploadSizeBytes", 0L),
            lastLocalBackupPath = prefs.getString(KEY_LAST_LOCAL_BACKUP_PATH, null),
            hasAcceptedPrivacyNotice = prefs.getBoolean(KEY_PRIVACY_NOTICE_ACCEPTED, false)
        )
    }

    private fun updateState(block: (DriveState) -> DriveState) {
        _state.value = block(_state.value)
    }

    fun hasAcceptedPrivacyNotice(): Boolean = prefs.getBoolean(KEY_PRIVACY_NOTICE_ACCEPTED, false)

    fun acceptPrivacyNotice() {
        prefs.edit().putBoolean(KEY_PRIVACY_NOTICE_ACCEPTED, true).apply()
        updateState { it.copy(hasAcceptedPrivacyNotice = true) }
    }

    fun getLocalCloudBackupDir(): File {
        val extDir = try {
            context.getExternalFilesDir("cloud_backups_local")
        } catch (_: Exception) {
            null
        }
        val dir = extDir ?: File(context.filesDir, "cloud_backups_local")
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    fun getGoogleSignInClient(): GoogleSignInClient {
        val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestEmail()
            .requestScopes(Scope(SCOPE_DRIVE_APPDATA))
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

    fun getRetentionCount(): Int = prefs.getInt(KEY_RETENTION_COUNT, DEFAULT_RETENTION_COUNT)

    fun setRetentionCount(count: Int) {
        val valid = if (count in RETENTION_OPTIONS) count else DEFAULT_RETENTION_COUNT
        prefs.edit().putInt(KEY_RETENTION_COUNT, valid).apply()
        updateState { it.copy(retentionCount = valid) }
    }

    fun getLastError(): String? = state.value.lastDriveError

    fun setLastError(error: String?) {
        val isReauthErr = error?.contains("إعادة تسجيل الدخول") == true || error?.contains("أعد الربط") == true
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

    fun sendDriveFailureNotificationIfPermitted(title: String, reason: String) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = android.app.NotificationChannel(
                    AutoBackupManager.NOTIFICATION_CHANNEL_ID,
                    AutoBackupManager.NOTIFICATION_CHANNEL_NAME_AR,
                    NotificationManager.IMPORTANCE_DEFAULT
                )
                nm.createNotificationChannel(channel)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
                if (!granted) return
            }
            val openBackupIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(AutoBackupManager.EXTRA_OPEN_SCREEN, AutoBackupManager.EXTRA_OPEN_SCREEN_BACKUP)
            }
            val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val contentPendingIntent = PendingIntent.getActivity(
                context,
                NOTIFICATION_ID_DRIVE_FAILURE,
                openBackupIntent,
                pendingFlags
            )
            val notification = NotificationCompat.Builder(context, AutoBackupManager.NOTIFICATION_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle(title)
                .setContentText(reason)
                .setStyle(NotificationCompat.BigTextStyle().bigText(reason))
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setContentIntent(contentPendingIntent)
                .setAutoCancel(true)
                .build()
            nm.notify(NOTIFICATION_ID_DRIVE_FAILURE, notification)
        } catch (_: Exception) {
        }
    }

    suspend fun getAccessToken(): String? = withContext(Dispatchers.IO) {
        mockTokenProvider?.let { return@withContext it.invoke() }
        val account = GoogleSignIn.getLastSignedInAccount(context) ?: return@withContext null
        val androidAccount = account.account ?: return@withContext null
        return@withContext try {
            GoogleAuthUtil.getToken(context, androidAccount, "oauth2:$SCOPE_DRIVE_APPDATA")
        } catch (e: Exception) {
            markNeedsReauth(REAUTH_REQUIRED_MESSAGE)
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

    /**
     * Uploads an encrypted backup payload exclusively to Google Drive's hidden `appDataFolder`,
     * verifies the uploaded file's size and cryptographic hash (MD5/SHA-256), and prunes oldest
     * Matgari backups beyond the configured retention count (default 10).
     */
    suspend fun uploadBackupBytes(
        bytes: ByteArray,
        isEncrypted: Boolean,
        customFileName: String? = null
    ): Result<DriveBackupItem> = withContext(Dispatchers.IO) {
        if (!isEncrypted || !BackupHelper.isBackupPayloadEncrypted(bytes)) {
            setLastError(UNENCRYPTED_UPLOAD_REJECTED_MESSAGE)
            return@withContext Result.failure(IllegalArgumentException(UNENCRYPTED_UPLOAD_REJECTED_MESSAGE))
        }

        updateState { it.copy(isUploading = true) }
        try {
            val now = System.currentTimeMillis()
            val timeStr = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(now))
            val fileName = customFileName?.takeIf { it.isNotBlank() } ?: "matgari_backup_$timeStr.db.crypt"

            val expectedSize = bytes.size.toLong()
            val expectedSha256 = sha256Hex(bytes)
            val expectedMd5 = md5Hex(bytes)

            val metadataJson = JSONObject().apply {
                put("name", fileName)
                put("parents", JSONArray().put(APP_DATA_FOLDER))
                put("appProperties", JSONObject().apply {
                    put(APP_PROPERTY_APP_KEY, APP_PROPERTY_APP_VALUE)
                    put(APP_PROPERTY_ENCRYPTED_KEY, "true")
                    put(APP_PROPERTY_SHA256_KEY, expectedSha256)
                })
            }.toString()

            val uploadFields = "id,name,size,createdTime,md5Checksum,appProperties"
            val uploadAttempt: Result<Pair<String, HttpResponse>> = if (bytes.size > RESUMABLE_THRESHOLD_BYTES) {
                val initUrl = "https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable&fields=$uploadFields"
                val initAttempt = executeHttpWithAuthRetry { tkn ->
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
                val uploadUrl = "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=$uploadFields"
                executeHttpWithAuthRetry { tkn ->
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

            // Post-upload verification of size and hash (MD5 + SHA-256 appProperty)
            val verificationJson = if (resJson.has("size") && (resJson.has("md5Checksum") || resJson.has("appProperties"))) {
                resJson
            } else {
                val verifyUrl = "https://www.googleapis.com/drive/v3/files/$fileId?fields=$uploadFields"
                val verifyAttempt = executeHttpWithAuthRetry(finalToken) { tkn ->
                    transport.get(verifyUrl, mapOf("Authorization" to "Bearer $tkn"))
                }
                if (verifyAttempt.isFailure || !verifyAttempt.getOrThrow().second.isSuccessful) {
                    safeCleanupRemoteFile(fileId, finalToken)
                    setLastError(UPLOAD_VERIFICATION_FAILED_MESSAGE)
                    return@withContext Result.failure(IllegalStateException(UPLOAD_VERIFICATION_FAILED_MESSAGE))
                }
                JSONObject(verifyAttempt.getOrThrow().second.body)
            }

            val remoteSize = verificationJson.optString("size", "-1").toLongOrNull() ?: -1L
            val remoteMd5 = verificationJson.optString("md5Checksum", "").trim()
            val remoteProps = verificationJson.optJSONObject("appProperties")
            val remoteSha256 = remoteProps?.optString(APP_PROPERTY_SHA256_KEY, "")?.trim().orEmpty()

            val sizeMatches = remoteSize == expectedSize
            val hasAtLeastOneHash = remoteMd5.isNotEmpty() || remoteSha256.isNotEmpty()
            val md5Matches = remoteMd5.isEmpty() || remoteMd5.equals(expectedMd5, ignoreCase = true)
            val shaMatches = remoteSha256.isEmpty() || remoteSha256.equals(expectedSha256, ignoreCase = true)

            if (!sizeMatches || !hasAtLeastOneHash || !md5Matches || !shaMatches) {
                safeCleanupRemoteFile(fileId, finalToken)
                setLastError(UPLOAD_VERIFICATION_FAILED_MESSAGE)
                return@withContext Result.failure(IllegalStateException(UPLOAD_VERIFICATION_FAILED_MESSAGE))
            }

            val item = DriveBackupItem(
                id = fileId,
                name = fileName,
                size = expectedSize,
                createdTime = now,
                isEncrypted = true,
                sha256 = expectedSha256,
                md5Checksum = remoteMd5.ifEmpty { expectedMd5 }
            )

            recordUploadSuccess(fileName, expectedSize, now)

            // Log to AuditLog if db available
            db?.auditLogDao()?.insertLog(
                AuditLogEntity(
                    userId = "system",
                    userName = "Google Drive",
                    action = "نسخ احتياطي سحابي",
                    details = "تم رفع نسخة احتياطية مشفّرة والتحقق من سلامتها ($fileName - ${formatBytes(expectedSize)})"
                )
            )

            // Prune older Matgari backups ONLY (never touch unrelated files)
            pruneOldBackups(getRetentionCount(), finalToken)

            Result.success(item)
        } catch (e: Exception) {
            val msg = classifyDriveError(throwable = e)
            setLastError(msg)
            Result.failure(IllegalStateException(msg, e))
        } finally {
            updateState { it.copy(isUploading = false) }
        }
    }

    /**
     * Streams an encrypted backup file from disk to Google Drive's hidden `appDataFolder`,
     * computing SHA-256/MD5 incrementally with constant memory and verifying remote size & hash.
     */
    suspend fun uploadBackupFile(
        file: File,
        isEncrypted: Boolean,
        customFileName: String? = null
    ): Result<DriveBackupItem> = withContext(Dispatchers.IO) {
        if (!file.exists() || file.length() == 0L) {
            val msg = "ملف النسخة الاحتياطية غير موجود أو فارغ"
            setLastError(msg)
            return@withContext Result.failure(IllegalArgumentException(msg))
        }
        if (!isEncrypted || !BackupHelper.isBackupPayloadEncrypted(file)) {
            setLastError(UNENCRYPTED_UPLOAD_REJECTED_MESSAGE)
            return@withContext Result.failure(IllegalArgumentException(UNENCRYPTED_UPLOAD_REJECTED_MESSAGE))
        }

        updateState { it.copy(isUploading = true) }
        try {
            val now = System.currentTimeMillis()
            val timeStr = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(now))
            val fileName = customFileName?.takeIf { it.isNotBlank() } ?: "matgari_backup_$timeStr.db.crypt"

            val expectedSize = file.length()
            val expectedSha256 = sha256Hex(file)
            val expectedMd5 = md5Hex(file)

            val metadataJson = JSONObject().apply {
                put("name", fileName)
                put("parents", JSONArray().put(APP_DATA_FOLDER))
                put("appProperties", JSONObject().apply {
                    put(APP_PROPERTY_APP_KEY, APP_PROPERTY_APP_VALUE)
                    put(APP_PROPERTY_ENCRYPTED_KEY, "true")
                    put(APP_PROPERTY_SHA256_KEY, expectedSha256)
                })
            }.toString()

            val uploadFields = "id,name,size,createdTime,md5Checksum,appProperties"
            val uploadAttempt: Result<Pair<String, HttpResponse>> = if (expectedSize > RESUMABLE_THRESHOLD_BYTES) {
                val initUrl = "https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable&fields=$uploadFields"
                val initAttempt = executeHttpWithAuthRetry { tkn ->
                    transport.postJson(
                        url = initUrl,
                        jsonBody = metadataJson,
                        headers = mapOf(
                            "Authorization" to "Bearer $tkn",
                            "X-Upload-Content-Type" to MIME_OCTET,
                            "X-Upload-Content-Length" to expectedSize.toString()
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
                    transport.putFile(
                        url = sessionUri,
                        file = file,
                        mimeType = MIME_OCTET,
                        headers = mapOf(
                            "Authorization" to "Bearer $tkn",
                            "Content-Length" to expectedSize.toString()
                        )
                    )
                }
            } else {
                val uploadUrl = "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=$uploadFields"
                executeHttpWithAuthRetry { tkn ->
                    transport.postMultipartFile(
                        url = uploadUrl,
                        metadataJson = metadataJson,
                        file = file,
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

            val verificationJson = if (resJson.has("size") && (resJson.has("md5Checksum") || resJson.has("appProperties"))) {
                resJson
            } else {
                val verifyUrl = "https://www.googleapis.com/drive/v3/files/$fileId?fields=$uploadFields"
                val verifyAttempt = executeHttpWithAuthRetry(finalToken) { tkn ->
                    transport.get(verifyUrl, mapOf("Authorization" to "Bearer $tkn"))
                }
                if (verifyAttempt.isFailure || !verifyAttempt.getOrThrow().second.isSuccessful) {
                    safeCleanupRemoteFile(fileId, finalToken)
                    setLastError(UPLOAD_VERIFICATION_FAILED_MESSAGE)
                    return@withContext Result.failure(IllegalStateException(UPLOAD_VERIFICATION_FAILED_MESSAGE))
                }
                JSONObject(verifyAttempt.getOrThrow().second.body)
            }

            val remoteSize = verificationJson.optString("size", "-1").toLongOrNull() ?: -1L
            val remoteMd5 = verificationJson.optString("md5Checksum", "").trim()
            val remoteProps = verificationJson.optJSONObject("appProperties")
            val remoteSha256 = remoteProps?.optString(APP_PROPERTY_SHA256_KEY, "")?.trim().orEmpty()

            val sizeMatches = remoteSize == expectedSize
            val hasAtLeastOneHash = remoteMd5.isNotEmpty() || remoteSha256.isNotEmpty()
            val md5Matches = remoteMd5.isEmpty() || remoteMd5.equals(expectedMd5, ignoreCase = true)
            val shaMatches = remoteSha256.isEmpty() || remoteSha256.equals(expectedSha256, ignoreCase = true)

            if (!sizeMatches || !hasAtLeastOneHash || !md5Matches || !shaMatches) {
                safeCleanupRemoteFile(fileId, finalToken)
                setLastError(UPLOAD_VERIFICATION_FAILED_MESSAGE)
                return@withContext Result.failure(IllegalStateException(UPLOAD_VERIFICATION_FAILED_MESSAGE))
            }

            val item = DriveBackupItem(
                id = fileId,
                name = fileName,
                size = expectedSize,
                createdTime = now,
                isEncrypted = true,
                sha256 = expectedSha256,
                md5Checksum = remoteMd5.ifEmpty { expectedMd5 }
            )

            recordUploadSuccess(fileName, expectedSize, now)

            db?.auditLogDao()?.insertLog(
                AuditLogEntity(
                    userId = "system",
                    userName = "Google Drive",
                    action = "نسخ احتياطي سحابي",
                    details = "تم رفع نسخة احتياطية مشفّرة والتحقق من سلامتها ($fileName - ${formatBytes(expectedSize)})"
                )
            )

            pruneOldBackups(getRetentionCount(), finalToken)

            Result.success(item)
        } catch (e: Exception) {
            val msg = classifyDriveError(throwable = e)
            setLastError(msg)
            Result.failure(IllegalStateException(msg, e))
        } finally {
            updateState { it.copy(isUploading = false) }
        }
    }

    private suspend fun safeCleanupRemoteFile(fileId: String, token: String) {
        try {
            transport.delete(
                "https://www.googleapis.com/drive/v3/files/$fileId",
                mapOf("Authorization" to "Bearer $token")
            )
        } catch (_: Exception) {
        }
    }

    /**
     * Creates an AES-256-GCM encrypted backup locally first, verifies it on disk, and ONLY THEN
     * uploads it to Google Drive `appDataFolder`. Upload failure NEVER deletes the local backup.
     */
    suspend fun uploadCurrentDatabase(
        targetDb: AppDatabase,
        backupPassword: String? = null,
        localDirOverride: File? = null
    ): Result<DriveBackupItem> = withContext(Dispatchers.IO) {
        if (backupPassword.isNullOrBlank() || !SecurityUtils.isValidBackupPassword(backupPassword)) {
            val msg = "يلزم إدخال كلمة مرور التشفير (${SecurityUtils.MIN_BACKUP_PASSWORD_LENGTH} أحرف على الأقل) قبل الرفع إلى Google Drive"
            setLastError(msg)
            return@withContext Result.failure(IllegalArgumentException(msg))
        }

        try {
            val now = System.currentTimeMillis()
            val timeStr = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(now))
            val fileName = "matgari_backup_$timeStr.db.crypt"

            // Step 1: Stream & verify local encrypted Chunked AEAD v2 backup FIRST
            val localDir = localDirOverride ?: getLocalCloudBackupDir()
            if (!localDir.exists()) localDir.mkdirs()
            val finalLocalFile = File(localDir, fileName)
            try {
                BackupHelper.writeFullBackupToFile(
                    db = targetDb,
                    outputFile = finalLocalFile,
                    backupPassword = backupPassword,
                    gzipOutput = true
                )
                if (!BackupHelper.isBackupPayloadEncrypted(finalLocalFile)) {
                    finalLocalFile.delete()
                    setLastError(UNENCRYPTED_UPLOAD_REJECTED_MESSAGE)
                    return@withContext Result.failure(IllegalStateException(UNENCRYPTED_UPLOAD_REJECTED_MESSAGE))
                }
            } catch (e: Exception) {
                val msg = "تعذر حفظ النسخة المحلية المشفّرة قبل الرفع: ${e.message}"
                setLastError(msg)
                return@withContext Result.failure(IOException(msg, e))
            }

            prefs.edit().putString(KEY_LAST_LOCAL_BACKUP_PATH, finalLocalFile.absolutePath).apply()
            updateState { it.copy(lastLocalBackupPath = finalLocalFile.absolutePath) }

            // Step 2: Stream upload to Drive appDataFolder (failure never deletes finalLocalFile)
            uploadBackupFile(file = finalLocalFile, isEncrypted = true, customFileName = fileName)
        } catch (e: Exception) {
            val msg = e.localizedMessage ?: "فشل إنشاء النسخة الاحتياطية للرفع"
            setLastError(msg)
            Result.failure(e)
        }
    }

    suspend fun listBackups(): Result<List<DriveBackupItem>> = withContext(Dispatchers.IO) {
        try {
            val query = URLEncoder.encode("trashed = false", "UTF-8")
            val fields = URLEncoder.encode("files(id,name,size,createdTime,md5Checksum,appProperties)", "UTF-8")
            val url = "https://www.googleapis.com/drive/v3/files?spaces=$APP_DATA_FOLDER&q=$query&fields=$fields&orderBy=createdTime+desc"
            val listAttempt = executeHttpWithAuthRetry { tkn ->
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
                val appProps = f.optJSONObject("appProperties")
                if (!isMatgariBackupFile(name, appProps)) continue

                val size = f.optString("size", "0").toLongOrNull() ?: f.optLong("size", 0L)
                val dateStr = f.optString("createdTime", "")
                val time = try {
                    if (dateStr.isNotBlank()) isoFormat.parse(dateStr.take(19))?.time ?: System.currentTimeMillis() else System.currentTimeMillis()
                } catch (_: Exception) {
                    System.currentTimeMillis()
                }
                val isEnc = appProps?.optString(APP_PROPERTY_ENCRYPTED_KEY) == "true" ||
                    name.endsWith(".crypt") || name.endsWith(".mtgbkp") || name.contains(".enc.")
                list.add(
                    DriveBackupItem(
                        id = id,
                        name = name,
                        size = size,
                        createdTime = time,
                        isEncrypted = isEnc,
                        sha256 = appProps?.optString(APP_PROPERTY_SHA256_KEY)?.takeIf { it.isNotBlank() },
                        md5Checksum = f.optString("md5Checksum").takeIf { it.isNotBlank() }
                    )
                )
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

    suspend fun downloadBackupToFile(fileId: String, destFile: File): Result<File> = withContext(Dispatchers.IO) {
        try {
            val url = "https://www.googleapis.com/drive/v3/files/$fileId?alt=media"
            val downloadAttempt = executeHttpWithAuthRetry { tkn ->
                transport.downloadToFile(url, mapOf("Authorization" to "Bearer $tkn"), destFile)
            }
            if (downloadAttempt.isFailure) {
                destFile.delete()
                return@withContext Result.failure(downloadAttempt.exceptionOrNull()!!)
            }
            val (_, res) = downloadAttempt.getOrThrow()
            if (!res.isSuccessful || !destFile.exists()) {
                destFile.delete()
                val err = classifyDriveError(res.statusCode, res.body)
                setLastError(err)
                return@withContext Result.failure(IllegalStateException(err))
            }
            Result.success(destFile)
        } catch (e: Exception) {
            destFile.delete()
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
        val stagingDir = File(context.cacheDir, "drive_restore_staging").apply { mkdirs() }
        val tempFile = File(stagingDir, "drive_${fileId.hashCode()}_${System.currentTimeMillis()}.tmp")
        try {
            val dlResult = downloadBackupToFile(fileId, tempFile)
            if (dlResult.isFailure) {
                return@withContext RestoreOutcome(
                    success = false,
                    message = dlResult.exceptionOrNull()?.localizedMessage ?: "فشل تنزيل ملف النسخة من Google Drive"
                )
            }
            BackupHelper.restoreBackupFromFileWithDetails(
                db = targetDb,
                file = tempFile,
                context = context,
                backupPassword = backupPassword
            )
        } finally {
            try { tempFile.delete() } catch (_: Exception) {}
        }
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

    /**
     * Retains only the newest [retentionCount] Matgari backups inside `appDataFolder`,
     * deleting the oldest Matgari backups first and NEVER touching foreign files.
     */
    suspend fun pruneOldBackups(
        retentionCount: Int,
        token: String? = null
    ): Result<Int> = withContext(Dispatchers.IO) {
        try {
            val query = URLEncoder.encode("trashed = false", "UTF-8")
            val fields = URLEncoder.encode("files(id,name,createdTime,appProperties)", "UTF-8")
            val url = "https://www.googleapis.com/drive/v3/files?spaces=$APP_DATA_FOLDER&q=$query&fields=$fields&orderBy=createdTime+desc"
            val listAttempt = executeHttpWithAuthRetry(token) { tkn ->
                transport.get(url, mapOf("Authorization" to "Bearer $tkn"))
            }
            if (listAttempt.isFailure) return@withContext Result.success(0)

            val (actualToken, res) = listAttempt.getOrThrow()
            if (!res.isSuccessful) return@withContext Result.success(0)

            val json = JSONObject(res.body)
            val filesArray = json.optJSONArray("files") ?: return@withContext Result.success(0)

            // Filter strictly to Matgari backup files so foreign files are NEVER touched
            val matgariIds = mutableListOf<String>()
            for (i in 0 until filesArray.length()) {
                val f = filesArray.getJSONObject(i)
                val id = f.optString("id", "")
                val name = f.optString("name", "")
                val props = f.optJSONObject("appProperties")
                if (id.isNotBlank() && isMatgariBackupFile(name, props)) {
                    matgariIds.add(id)
                }
            }

            var deletedCount = 0
            if (matgariIds.size > retentionCount) {
                // Delete oldest first
                matgariIds.drop(retentionCount).reversed().forEach { id ->
                    val delRes = transport.delete(
                        "https://www.googleapis.com/drive/v3/files/$id",
                        mapOf("Authorization" to "Bearer $actualToken")
                    )
                    if (delRes.isSuccessful || delRes.statusCode == 404) {
                        deletedCount++
                    }
                }
            }
            Result.success(deletedCount)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun formatBytes(bytes: Long): String {
        return when {
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
            else -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
        }
    }
}
