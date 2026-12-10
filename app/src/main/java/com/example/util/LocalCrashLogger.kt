package com.example.util

import android.content.Context
import android.os.Build
import com.example.BuildConfig
import com.example.data.model.Permissions
import com.example.data.model.UserEntity
import com.example.data.model.UserRole
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Local crash / worker error record persisted strictly on-device without any financial or personal data.
 */
data class CrashLogEntry(
    val id: String,
    val timestampMillis: Long,
    val exceptionType: String,
    val message: String,
    val stackTrace: String,
    val appVersionName: String,
    val appVersionCode: Int,
    val threadName: String = "",
    val androidSdk: Int = Build.VERSION.SDK_INT,
    val androidRelease: String = Build.VERSION.RELEASE ?: "",
    val screenName: String = "",
    val source: String = SOURCE_UNCAUGHT
) {
    companion object {
        const val SOURCE_UNCAUGHT = "UNCAUGHT"
        const val SOURCE_WORKER = "WORKER"
    }
}

/**
 * Captures uncaught exceptions via [Thread.setDefaultUncaughtExceptionHandler] (chaining to the
 * original handler) as well as important background Worker failures (sync & backup), persists the
 * last [MAX_ENTRIES] (50) entries locally in private storage, and scrubs all PII, credentials,
 * tokens, invoice references, and financial amounts before saving or exporting.
 */
object LocalCrashLogger {

    const val MAX_ENTRIES = 50
    private const val MAX_MESSAGE_LEN = 400
    private const val MAX_STACK_TRACE_LINES = 25
    private const val MAX_STACK_TRACE_LEN = 3_500
    private const val CRASH_DIR_NAME = "crash_logs"
    private const val CRASH_FILE_NAME = "crashes.json"
    private const val SHARE_DIR_NAME = "shared_logs"

    private val lock = Any()

    @Volatile
    private var installedHandler: Thread.UncaughtExceptionHandler? = null

    @Volatile
    private var previousDefaultHandler: Thread.UncaughtExceptionHandler? = null

    @Volatile
    private var currentScreenName: String = ""

    // Privacy-scrubbing patterns: never persist emails, phones, tokens, secrets, financial values, invoice numbers, or SQL literals
    private val emailRegex = Regex("[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}")
    private val bearerOrTokenRegex = Regex(
        "(?i)(bearer\\s+[A-Za-z0-9._\\-+/=]+|ya29\\.[A-Za-z0-9._\\-]+|eyJ[A-Za-z0-9_\\-]+\\.[A-Za-z0-9_\\-]+\\.[A-Za-z0-9_\\-]+)"
    )
    private val secretKeyValueRegex = Regex(
        "(?i)(?:\\b(?:pin|pinCode|pinHash|pinSalt|password|passcode|token|accessToken|refreshToken|secret|apiKey|authorization|syncPassword)\\s*[:=]\\s*[^,;\\s)\\]}\"']+|(?:كلمة المرور|الرقم السري|رمز الدخول)\\s*[:=]\\s*[^,;\\s)\\]}\"']+)"
    )
    private val financialKeyValueRegex = Regex(
        "(?i)(?:\\b(?:amount|balance|total|totalAmount|finalAmount|paidAmount|remainingAmount|price|sellPrice|buyPrice|cost|subtotal|discount|salary|debt|credit|debit|revenue|profit|cash)\\s*[:=]\\s*[-+]?\\d+(?:[.,]\\d+)?|(?:الرصيد|الإجمالي|الاجمالي|المدفوع|المتبقي|المبلغ|السعر)\\s*[:=]\\s*[-+]?\\d+(?:[.,]\\d+)?)"
    )
    private val currencyAmountRegex = Regex(
        "(?i)(?:\\b(?:EGP|USD|SAR|AED|EUR|GBP|LE)\\s*[-+]?\\d+(?:[.,]\\d+)?|[-+]?\\d+(?:[.,]\\d+)?\\s*(?:ج\\.م|جنيه|ريال|درهم|دولار|EGP|USD|SAR|AED))"
    )
    private val invoiceRefRegex = Regex("(?i)\\b(?:INV|RET|ORD|PUR|RCPT)[\\-_#]?\\d{2,}\\b")
    private val phoneRegex = Regex("(?<!\\d)(?:\\+?\\d[\\d\\s\\-]{7,15}\\d)(?!\\d)")
    private val sqlValuesRegex = Regex("(?i)\\bVALUES\\s*\\([^)]*\\)")

    /**
     * Tracks the currently active UI screen name (no user data) for crash diagnostics.
     */
    fun setCurrentScreen(screenName: String?) {
        currentScreenName = sanitizeText(screenName.orEmpty()).take(64)
    }

    fun getCurrentScreen(): String = currentScreenName

    /**
     * Only ADMIN or users granted SETTINGS_EDIT (or single-user mode with null actor) may view/export/clear crash logs.
     */
    fun canAccessCrashLogs(user: UserEntity?): Boolean {
        if (user == null) return true
        return user.role == UserRole.ADMIN.name || user.hasPermission(Permissions.SETTINGS_EDIT)
    }

    /**
     * Verifies PIN re-authentication before allowing access to crash logs when app lock is active.
     * Checks the current authorized user's PBKDF2 PIN hash first, or falls back to any active ADMIN account.
     */
    fun verifyCrashLogReauthPin(
        enteredPin: String,
        currentUser: UserEntity?,
        allUsers: List<UserEntity>
    ): Boolean {
        val cleanPin = enteredPin.trim()
        if (cleanPin.isEmpty()) return false
        if (!canAccessCrashLogs(currentUser)) return false

        val candidates = buildList {
            if (currentUser != null && currentUser.isActive && currentUser.pinHash.isNotBlank()) {
                add(currentUser)
            }
            allUsers.filter {
                it.isActive && it.role == UserRole.ADMIN.name && it.pinHash.isNotBlank() && it.id != currentUser?.id
            }.forEach { add(it) }
        }
        if (candidates.isEmpty()) return false
        return candidates.any { candidate ->
            SecurityUtils.verifyPin(
                pin = cleanPin,
                saltBase64 = candidate.pinSalt,
                expectedHashBase64 = candidate.pinHash
            )
        }
    }

    /**
     * Installs the uncaught exception handler once (idempotent) while chaining to any existing handler.
     */
    fun install(
        context: Context,
        appVersionName: String = BuildConfig.VERSION_NAME,
        appVersionCode: Int = BuildConfig.VERSION_CODE
    ) {
        val appContext = context.applicationContext
        synchronized(lock) {
            val current = Thread.getDefaultUncaughtExceptionHandler()
            if (installedHandler != null && current === installedHandler) {
                return
            }
            val delegate = current
            previousDefaultHandler = delegate
            val handler = Thread.UncaughtExceptionHandler { thread, throwable ->
                try {
                    recordCrash(
                        context = appContext,
                        throwable = throwable,
                        threadName = thread.name,
                        appVersionName = appVersionName,
                        appVersionCode = appVersionCode,
                        screenName = currentScreenName,
                        source = CrashLogEntry.SOURCE_UNCAUGHT
                    )
                } catch (_: Throwable) {
                    // Never block OS crash reporting if local disk write fails
                } finally {
                    delegate?.uncaughtException(thread, throwable)
                }
            }
            installedHandler = handler
            Thread.setDefaultUncaughtExceptionHandler(handler)
        }
    }

    /**
     * Restores the previous default handler (primarily for isolated unit tests).
     */
    internal fun uninstallForTesting() {
        synchronized(lock) {
            if (installedHandler != null && Thread.getDefaultUncaughtExceptionHandler() === installedHandler) {
                Thread.setDefaultUncaughtExceptionHandler(previousDefaultHandler)
            }
            installedHandler = null
            previousDefaultHandler = null
            currentScreenName = ""
        }
    }

    /**
     * Captures a background Worker failure (Sync / AutoBackup / DriveUpload) in the same 50-entry rolling log.
     */
    fun recordWorkerError(
        context: Context,
        workerName: String,
        throwable: Throwable,
        timestampMillis: Long = System.currentTimeMillis(),
        appVersionName: String = BuildConfig.VERSION_NAME,
        appVersionCode: Int = BuildConfig.VERSION_CODE
    ): CrashLogEntry = recordCrash(
        context = context,
        throwable = throwable,
        threadName = "Worker:$workerName",
        timestampMillis = timestampMillis,
        appVersionName = appVersionName,
        appVersionCode = appVersionCode,
        screenName = "Worker:$workerName",
        source = CrashLogEntry.SOURCE_WORKER
    )

    /**
     * Records a crash entry synchronously, trims to [MAX_ENTRIES] newest entries, and writes atomically.
     */
    fun recordCrash(
        context: Context,
        throwable: Throwable,
        threadName: String = Thread.currentThread().name,
        timestampMillis: Long = System.currentTimeMillis(),
        appVersionName: String = BuildConfig.VERSION_NAME,
        appVersionCode: Int = BuildConfig.VERSION_CODE,
        screenName: String = currentScreenName,
        source: String = CrashLogEntry.SOURCE_UNCAUGHT
    ): CrashLogEntry {
        val rawStack = StringWriter().use { sw ->
            PrintWriter(sw).use { pw -> throwable.printStackTrace(pw) }
            sw.toString()
        }
        val compactStack = compactStackTrace(sanitizeText(rawStack))
        val entry = CrashLogEntry(
            id = UUID.randomUUID().toString(),
            timestampMillis = timestampMillis,
            exceptionType = throwable::class.java.name,
            message = sanitizeText(throwable.message.orEmpty()).take(MAX_MESSAGE_LEN),
            stackTrace = compactStack,
            appVersionName = appVersionName,
            appVersionCode = appVersionCode,
            threadName = sanitizeText(threadName).take(80),
            androidSdk = Build.VERSION.SDK_INT,
            androidRelease = Build.VERSION.RELEASE ?: "",
            screenName = sanitizeText(screenName).take(64),
            source = source
        )
        synchronized(lock) {
            val existing = readEntriesLocked(context)
            val updated = ArrayList<CrashLogEntry>(minOf(existing.size + 1, MAX_ENTRIES))
            updated.add(entry)
            for (item in existing) {
                if (updated.size >= MAX_ENTRIES) break
                updated.add(item)
            }
            writeEntriesLocked(context, updated)
        }
        return entry
    }

    /**
     * Returns persisted crash entries ordered newest first (up to [MAX_ENTRIES]).
     */
    fun getCrashes(context: Context): List<CrashLogEntry> = synchronized(lock) {
        readEntriesLocked(context)
    }

    fun getCrashCount(context: Context): Int = synchronized(lock) {
        readEntriesLocked(context).size
    }

    fun clearCrashes(context: Context) {
        synchronized(lock) {
            val file = crashFile(context)
            if (file.exists()) {
                file.delete()
            }
        }
    }

    private fun compactStackTrace(sanitized: String): String {
        val lines = sanitized.lineSequence().toList()
        val compacted = if (lines.size <= MAX_STACK_TRACE_LINES) {
            lines.joinToString("\n")
        } else {
            val head = lines.take(MAX_STACK_TRACE_LINES).joinToString("\n")
            val omitted = lines.size - MAX_STACK_TRACE_LINES
            "$head\n... ($omitted more lines)"
        }
        return compacted.take(MAX_STACK_TRACE_LEN)
    }

    /**
     * Sanitizes exception text/stack trace to strip emails, phones, auth tokens, PINs/secrets,
     * currency/financial amounts, invoice/order numbers, and SQL VALUES payloads.
     */
    fun sanitizeText(input: String): String {
        if (input.isBlank()) return ""
        var out = input
        out = bearerOrTokenRegex.replace(out, "[REDACTED_TOKEN]")
        out = emailRegex.replace(out, "[REDACTED_EMAIL]")
        out = secretKeyValueRegex.replace(out, "[REDACTED_SECRET]")
        out = financialKeyValueRegex.replace(out, "[REDACTED_AMOUNT]")
        out = currencyAmountRegex.replace(out, "[REDACTED_AMOUNT]")
        out = invoiceRefRegex.replace(out, "[REDACTED_REF]")
        out = sqlValuesRegex.replace(out, "VALUES ([REDACTED])")
        out = phoneRegex.replace(out, "[REDACTED_PHONE]")
        return out
    }

    /**
     * Formats all stored crash logs as a clean, shareable plain-text report without financial/PII data.
     */
    fun formatExportReport(context: Context, entries: List<CrashLogEntry> = getCrashes(context)): String {
        val df = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        return buildString {
            appendLine("=== Matgari Local Crash Log Report ===")
            appendLine("Generated At: ${df.format(Date())}")
            appendLine("App Version: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("Android: ${Build.VERSION.RELEASE ?: ""} (SDK ${Build.VERSION.SDK_INT})")
            appendLine("Entries: ${entries.size} (max $MAX_ENTRIES)")
            appendLine("Privacy: Financial & personal data excluded/redacted.")
            appendLine("======================================")
            if (entries.isEmpty()) {
                appendLine()
                appendLine("No uncaught crashes or worker errors recorded.")
            } else {
                entries.forEachIndexed { index, entry ->
                    appendLine()
                    appendLine("--- Log #${index + 1} [${entry.source}] ---")
                    appendLine("Time: ${df.format(Date(entry.timestampMillis))} (${entry.timestampMillis})")
                    appendLine("Type: ${entry.exceptionType}")
                    appendLine("App Version: ${entry.appVersionName} (${entry.appVersionCode}) | Android: ${entry.androidRelease} (SDK ${entry.androidSdk})")
                    if (entry.screenName.isNotBlank()) {
                        appendLine("Screen/Source: ${entry.screenName}")
                    }
                    if (entry.threadName.isNotBlank()) {
                        appendLine("Thread: ${entry.threadName}")
                    }
                    if (entry.message.isNotBlank()) {
                        appendLine("Message: ${entry.message}")
                    }
                    appendLine("Stack Trace:")
                    appendLine(entry.stackTrace)
                }
            }
        }.trimEnd()
    }

    /**
     * Writes the crash log report to a shareable text file inside cacheDir (covered by FileProvider).
     */
    fun exportReportToShareFile(context: Context): File {
        val dir = File(context.applicationContext.cacheDir, SHARE_DIR_NAME).apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val outFile = File(dir, "matgari_crash_log_$stamp.txt")
        outFile.writeText(formatExportReport(context), Charsets.UTF_8)
        return outFile
    }

    private fun crashFile(context: Context): File {
        val dir = File(context.applicationContext.filesDir, CRASH_DIR_NAME).apply { mkdirs() }
        return File(dir, CRASH_FILE_NAME)
    }

    private fun readEntriesLocked(context: Context): List<CrashLogEntry> {
        val file = crashFile(context)
        if (!file.exists()) return emptyList()
        return runCatching {
            val raw = file.readText(Charsets.UTF_8)
            if (raw.isBlank()) return emptyList()
            val arr = JSONArray(raw)
            val result = ArrayList<CrashLogEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                result.add(
                    CrashLogEntry(
                        id = obj.optString("id", UUID.randomUUID().toString()),
                        timestampMillis = obj.optLong("timestampMillis", 0L),
                        exceptionType = obj.optString("exceptionType", "UnknownException"),
                        message = obj.optString("message", ""),
                        stackTrace = obj.optString("stackTrace", ""),
                        appVersionName = obj.optString("appVersionName", ""),
                        appVersionCode = obj.optInt("appVersionCode", 0),
                        threadName = obj.optString("threadName", ""),
                        androidSdk = obj.optInt("androidSdk", Build.VERSION.SDK_INT),
                        androidRelease = obj.optString("androidRelease", ""),
                        screenName = obj.optString("screenName", ""),
                        source = obj.optString("source", CrashLogEntry.SOURCE_UNCAUGHT)
                    )
                )
            }
            result
        }.getOrElse { emptyList() }
    }

    private fun writeEntriesLocked(context: Context, entries: List<CrashLogEntry>) {
        val arr = JSONArray()
        for (entry in entries) {
            arr.put(
                JSONObject().apply {
                    put("id", entry.id)
                    put("timestampMillis", entry.timestampMillis)
                    put("exceptionType", entry.exceptionType)
                    put("message", entry.message)
                    put("stackTrace", entry.stackTrace)
                    put("appVersionName", entry.appVersionName)
                    put("appVersionCode", entry.appVersionCode)
                    put("threadName", entry.threadName)
                    put("androidSdk", entry.androidSdk)
                    put("androidRelease", entry.androidRelease)
                    put("screenName", entry.screenName)
                    put("source", entry.source)
                }
            )
        }
        val target = crashFile(context)
        val tmp = File(target.parentFile, "$CRASH_FILE_NAME.tmp")
        tmp.writeText(arr.toString(), Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(arr.toString(), Charsets.UTF_8)
            tmp.delete()
        }
    }
}
