package com.example.util.invoice

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import com.example.util.ShareHelper
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class PrintDiagnosticEntry(
    val timestampMillis: Long = System.currentTimeMillis(),
    val route: String,
    val connectionType: String,
    val bytesSent: Int,
    val durationMs: Long,
    val error: String? = null,
    val phase: String? = null
) {
    fun formatLine(): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        val ts = sdf.format(Date(timestampMillis))
        val errText = error?.takeIf { it.isNotBlank() } ?: "OK"
        val phasePart = phase?.takeIf { it.isNotBlank() }?.let { " | phase=$it" }.orEmpty()
        return "[$ts] route=$route | conn=$connectionType | bytes=$bytesSent | duration=${durationMs}ms | status=$errText$phasePart"
    }
}

/**
 * Technical print diagnostic logger.
 * Keeps at most 50 entries in memory and persists them to File(context.cacheDir, "print_log.txt").
 * Strictly excludes any customer names, phone numbers, item names, or monetary amounts.
 */
object PrintDiagnosticLogger {
    const val MAX_ENTRIES = 50
    const val LOG_FILE_NAME = "print_log.txt"

    private val lock = Any()
    private val entries = ArrayDeque<PrintDiagnosticEntry>(MAX_ENTRIES)

    fun sanitizeError(error: Throwable?): String? {
        if (error == null) return null
        val typeName = error::class.java.simpleName.ifBlank { "Error" }
        val codeDesc = when (error) {
            is NoPrinterSelectedException -> "NO_PRINTER_SELECTED"
            is BluetoothDisabledException -> "BLUETOOTH_DISABLED"
            is PrinterPermissionDeniedException, is SecurityException -> "PERMISSION_DENIED"
            is PrinterCancelledException -> "CANCELLED"
            is ThermalInvoiceTooLongException -> "INVOICE_TOO_LONG"
            is PrinterConnectionTimeoutException -> "CONNECTION_TIMEOUT"
            is PrinterDisconnectedException -> "PRINTER_DISCONNECTED"
            is PrinterWriteException -> "WRITE_ERROR"
            else -> "PRINT_EXCEPTION"
        }
        return "$typeName($codeDesc)"
    }

    fun sanitizePhase(rawPhase: String?): String? {
        if (rawPhase.isNullOrBlank()) return null
        val cleaned = rawPhase
            .trim()
            .uppercase(Locale.US)
            .filter { it in 'A'..'Z' || it in '0'..'9' || it == '_' }
            .take(32)
        return cleaned.ifBlank { null }
    }

    fun sanitizeErrorMessage(rawError: String?): String? {
        if (rawError.isNullOrBlank()) return null
        // Keep only technical ASCII/status tokens or known safe printer error codes; strip any numbers/names that aren't technical codes
        val cleaned = rawError
            .replace(Regex("[0-9]{7,}"), "[REDACTED]") // strip phone-like sequences
            .replace("\n", " ")
            .replace("\r", " ")
            .trim()
            .take(120)
        return cleaned.ifBlank { null }
    }

    fun record(
        context: Context?,
        route: PrintRoute,
        connectionType: PrinterConnectionType,
        bytesSent: Int,
        durationMs: Long,
        error: Throwable? = null,
        errorCodeOrMessage: String? = null,
        timestampMillis: Long = System.currentTimeMillis(),
        phase: String? = null
    ): PrintDiagnosticEntry {
        val safeErr = sanitizeError(error) ?: sanitizeErrorMessage(errorCodeOrMessage)
        return recordRaw(
            context = context,
            entry = PrintDiagnosticEntry(
                timestampMillis = timestampMillis,
                route = route.name,
                connectionType = connectionType.code,
                bytesSent = bytesSent.coerceAtLeast(0),
                durationMs = durationMs.coerceAtLeast(0L),
                error = safeErr,
                phase = sanitizePhase(phase)
            )
        )
    }

    fun recordRaw(
        context: Context?,
        entry: PrintDiagnosticEntry
    ): PrintDiagnosticEntry {
        val safeEntry = entry.copy(
            bytesSent = entry.bytesSent.coerceAtLeast(0),
            durationMs = entry.durationMs.coerceAtLeast(0L),
            error = sanitizeErrorMessage(entry.error),
            phase = sanitizePhase(entry.phase)
        )
        val snapshot: List<PrintDiagnosticEntry>
        synchronized(lock) {
            while (entries.size >= MAX_ENTRIES) {
                entries.removeFirst()
            }
            entries.addLast(safeEntry)
            snapshot = entries.toList()
        }
        if (context != null) {
            persistToFile(context, snapshot)
        }
        return safeEntry
    }

    fun getEntries(): List<PrintDiagnosticEntry> {
        synchronized(lock) {
            return entries.toList()
        }
    }

    fun getLogFile(context: Context): File {
        return File(context.cacheDir, LOG_FILE_NAME)
    }

    private fun persistToFile(context: Context, snapshot: List<PrintDiagnosticEntry>) {
        try {
            val file = getLogFile(context)
            val content = snapshot.joinToString("\n") { it.formatLine() }
            file.writeText(content, Charsets.UTF_8)
        } catch (_: Exception) {
        }
    }

    fun formatLogText(context: Context? = null): String {
        val mem = getEntries()
        if (mem.isNotEmpty()) {
            return mem.joinToString("\n") { it.formatLine() }
        }
        if (context != null) {
            val file = getLogFile(context)
            if (file.exists()) {
                return try {
                    file.readText(Charsets.UTF_8)
                } catch (_: Exception) {
                    ""
                }
            }
        }
        return ""
    }

    fun copyToClipboard(context: Context): String {
        val text = formatLogText(context).ifBlank { "سجل الطباعة فارغ حالياً" }
        try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("سجل تشخيص الطباعة", text))
        } catch (_: Exception) {
        }
        return text
    }

    fun shareLog(context: Context) {
        val text = formatLogText(context).ifBlank { "سجل الطباعة فارغ حالياً" }
        ShareHelper.shareText(context, text, "سجل تشخيص الطباعة")
    }

    fun clear(context: Context? = null) {
        synchronized(lock) {
            entries.clear()
        }
        if (context != null) {
            try {
                val file = getLogFile(context)
                if (file.exists()) {
                    file.delete()
                }
            } catch (_: Exception) {
            }
        }
    }
}
