package com.example.cloud

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * سجل حدث واحد في سجل المزامنة المحلي (لا يحوي أي بيانات حساسة).
 */
data class SyncLogEntry(
    val timestamp: Long,
    val table: String,
    val operation: String,
    val result: String
)

/**
 * مخزن محلي لآخر 100 حدث مزامنة للتشخيص والدعم الفني.
 * يُنقّح النصوص تلقائياً لضمان عدم تسرب أي كلمة مرور أو رمز PIN أو توكن أو هاش إلى السجل.
 */
class SyncLogStore(
    private val prefs: SharedPreferences? = null,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    constructor(context: Context) : this(
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    )

    private val lock = Any()
    private val entries = ArrayDeque<SyncLogEntry>()

    init {
        loadFromPrefs()
    }

    fun append(table: String, operation: String, result: String) {
        val entry = SyncLogEntry(
            timestamp = clock(),
            table = sanitize(table).take(64),
            operation = sanitize(operation).take(64),
            result = sanitize(result).take(300)
        )
        synchronized(lock) {
            entries.addFirst(entry)
            while (entries.size > MAX_ENTRIES) {
                entries.removeLast()
            }
            saveToPrefsLocked()
        }
    }

    fun getEntries(): List<SyncLogEntry> = synchronized(lock) {
        entries.toList()
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
            prefs?.edit()?.remove(KEY_ENTRIES)?.apply()
        }
    }

    fun formatForShare(): String {
        val snapshot = getEntries()
        if (snapshot.isEmpty()) return "سجل مزامنة متجري: لا توجد أحداث مسجّلة."
        val df = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val sb = StringBuilder()
        sb.appendLine("سجل مزامنة متجري (آخر ${snapshot.size} حدث):")
        for (entry in snapshot) {
            sb.appendLine("[${df.format(Date(entry.timestamp))}] ${entry.table} | ${entry.operation} | ${entry.result}")
        }
        return sb.toString().trimEnd()
    }

    private fun loadFromPrefs() {
        val raw = prefs?.getString(KEY_ENTRIES, null) ?: return
        try {
            val arr = JSONArray(raw)
            synchronized(lock) {
                entries.clear()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    entries.addLast(
                        SyncLogEntry(
                            timestamp = obj.optLong("timestamp", 0L),
                            table = obj.optString("table", ""),
                            operation = obj.optString("operation", ""),
                            result = obj.optString("result", "")
                        )
                    )
                    if (entries.size >= MAX_ENTRIES) break
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun saveToPrefsLocked() {
        val target = prefs ?: return
        try {
            val arr = JSONArray()
            for (e in entries) {
                arr.put(
                    JSONObject().apply {
                        put("timestamp", e.timestamp)
                        put("table", e.table)
                        put("operation", e.operation)
                        put("result", e.result)
                    }
                )
            }
            target.edit().putString(KEY_ENTRIES, arr.toString()).apply()
        } catch (_: Throwable) {
        }
    }

    companion object {
        const val PREFS_NAME = "matgari_sync_log_prefs"
        private const val KEY_ENTRIES = "sync_log_entries_json"
        const val MAX_ENTRIES = 100

        private val SENSITIVE_KV_REGEX = Regex(
            pattern = """(?i)(pinHash|pinSalt|pinCode|password|passwd|secret|token|authorization|bearer|recoveryAnswer|recoveryHash|recoverySalt|recoveryQuestion|biometricKey|patternHash)\s*[:=]\s*[^\s,;}"']+"""
        )
        private val BEARER_REGEX = Regex("""(?i)Bearer\s+[A-Za-z0-9\-._~+/]+=*""")

        fun sanitize(text: String): String {
            var cleaned = text.replace("\n", " ").replace("\r", " ").trim()
            cleaned = BEARER_REGEX.replace(cleaned, "Bearer [REDACTED]")
            cleaned = SENSITIVE_KV_REGEX.replace(cleaned) { match ->
                val key = match.groupValues.getOrNull(1).orEmpty()
                "$key=[REDACTED]"
            }
            return cleaned
        }
    }
}
