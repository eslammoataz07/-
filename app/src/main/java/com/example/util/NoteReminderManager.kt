package com.example.util

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.MainActivity
import com.example.MatgariApp
import com.example.data.local.AppDatabase
import com.example.data.model.NoteChecklistItem
import com.example.data.model.NoteEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.math.abs

object NoteChecklistHelper {
    fun parseChecklist(json: String?): List<NoteChecklistItem> {
        if (json.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(json)
            val result = ArrayList<NoteChecklistItem>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                result.add(
                    NoteChecklistItem(
                        text = obj.optString("text", ""),
                        done = obj.optBoolean("done", false)
                    )
                )
            }
            result
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun serializeChecklist(items: List<NoteChecklistItem>): String {
        val arr = JSONArray()
        items.forEach { item ->
            arr.put(
                JSONObject().apply {
                    put("text", item.text)
                    put("done", item.done)
                }
            )
        }
        return arr.toString()
    }

    fun textToChecklist(content: String): List<NoteChecklistItem> {
        if (content.isBlank()) return emptyList()
        return content
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { line ->
                when {
                    line.startsWith("[x] ", ignoreCase = true) ->
                        NoteChecklistItem(text = line.drop(4).trim(), done = true)
                    line.startsWith("[ ] ") ->
                        NoteChecklistItem(text = line.drop(4).trim(), done = false)
                    line.startsWith("☑ ") ->
                        NoteChecklistItem(text = line.drop(2).trim(), done = true)
                    line.startsWith("☐ ") ->
                        NoteChecklistItem(text = line.drop(2).trim(), done = false)
                    line.startsWith("- ") || line.startsWith("• ") ->
                        NoteChecklistItem(text = line.drop(2).trim(), done = false)
                    else ->
                        NoteChecklistItem(text = line, done = false)
                }
            }
            .filter { it.text.isNotBlank() }
    }

    fun checklistToText(items: List<NoteChecklistItem>): String {
        return items
            .map { it.text.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
    }

    fun progressOf(items: List<NoteChecklistItem>): Pair<Int, Int> {
        val doneCount = items.count { it.done }
        return doneCount to items.size
    }

    fun previewText(note: NoteEntity): String {
        return if (note.isChecklist) {
            val items = parseChecklist(note.checklistJson)
            if (items.isEmpty()) {
                note.content
            } else {
                val (done, total) = progressOf(items)
                val snippet = items.take(2).joinToString(" • ") { it.text }
                "($done/$total) $snippet"
            }
        } else {
            note.content
        }
    }
}

object NoteReminderScheduler {
    const val EXTRA_OPEN_NOTE_ID = "extra_open_note_id"
    const val KEY_NOTE_ID = "note_id"
    const val KEY_NOTE_TITLE = "note_title"
    const val KEY_NOTE_PREVIEW = "note_preview"
    const val WORK_NAME_PREFIX = "note_reminder_"
    const val WORK_TAG = "matgari_note_reminder"

    fun uniqueWorkName(noteId: String): String = "$WORK_NAME_PREFIX$noteId"

    private fun getWorkManagerOrNull(context: Context): WorkManager? {
        return try {
            WorkManager.getInstance(context.applicationContext)
        } catch (_: Exception) {
            null
        }
    }

    fun scheduleReminder(
        context: Context,
        note: NoteEntity,
        nowMillis: Long = System.currentTimeMillis()
    ) {
        val reminderAt = note.reminderAt
        if (reminderAt == null || note.deletedAt != null || note.isArchived) {
            cancelReminder(context, note.id)
            return
        }
        val wm = getWorkManagerOrNull(context) ?: return
        val delayMillis = (reminderAt - nowMillis).coerceAtLeast(0L)
        val title = note.title.ifBlank { "تذكير ملاحظة" }
        val preview = NoteChecklistHelper.previewText(note).ifBlank { title }

        val request = OneTimeWorkRequestBuilder<NoteReminderWorker>()
            .setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
            .setInputData(
                workDataOf(
                    KEY_NOTE_ID to note.id,
                    KEY_NOTE_TITLE to title,
                    KEY_NOTE_PREVIEW to preview
                )
            )
            .addTag(WORK_TAG)
            .addTag(uniqueWorkName(note.id))
            .build()

        wm.enqueueUniqueWork(
            uniqueWorkName(note.id),
            ExistingWorkPolicy.REPLACE,
            request
        )
    }

    fun cancelReminder(context: Context, noteId: String) {
        getWorkManagerOrNull(context)?.cancelUniqueWork(uniqueWorkName(noteId))
    }

    fun cancelAllReminders(context: Context) {
        getWorkManagerOrNull(context)?.cancelAllWorkByTag(WORK_TAG)
    }
}

class NoteReminderWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    companion object {
        @Volatile
        var databaseProviderForTesting: ((Context) -> AppDatabase?)? = null
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val noteId = inputData.getString(NoteReminderScheduler.KEY_NOTE_ID)
            ?: return@withContext Result.success()

        val db = databaseProviderForTesting?.invoke(applicationContext)
            ?: (applicationContext as? MatgariApp)?.database
            ?: AppDatabase.getNullableInstance()

        val note = try {
            db?.noteDao()?.getNoteById(noteId)
        } catch (_: Exception) {
            null
        }

        if (db != null) {
            // Do not fire notification if note was deleted, archived, or reminder cleared
            if (note == null || note.deletedAt != null || note.isArchived || note.reminderAt == null) {
                return@withContext Result.success()
            }
        }

        val title = note?.title?.ifBlank { "تذكير ملاحظة" }
            ?: inputData.getString(NoteReminderScheduler.KEY_NOTE_TITLE)?.ifBlank { "تذكير ملاحظة" }
            ?: "تذكير ملاحظة"
        val body = note?.let { NoteChecklistHelper.previewText(it).ifBlank { title } }
            ?: inputData.getString(NoteReminderScheduler.KEY_NOTE_PREVIEW)?.ifBlank { title }
            ?: title

        sendReminderNotificationIfPermitted(noteId, title, body)
        Result.success()
    }

    private fun sendReminderNotificationIfPermitted(noteId: String, title: String, body: String) {
        try {
            val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return

            // Reuse existing notification channel from AutoBackupManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val existing = nm.getNotificationChannel(AutoBackupManager.NOTIFICATION_CHANNEL_ID)
                if (existing == null) {
                    val channel = NotificationChannel(
                        AutoBackupManager.NOTIFICATION_CHANNEL_ID,
                        "تنبيهات النسخ الاحتياطي",
                        NotificationManager.IMPORTANCE_DEFAULT
                    )
                    nm.createNotificationChannel(channel)
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val granted = ContextCompat.checkSelfPermission(
                    applicationContext,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
                if (!granted) {
                    return
                }
            }

            val openIntent = Intent(applicationContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(NoteReminderScheduler.EXTRA_OPEN_NOTE_ID, noteId)
            }
            val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
            val notifId = 5200 + (abs(noteId.hashCode()) % 10_000)
            val pendingIntent = PendingIntent.getActivity(
                applicationContext,
                notifId,
                openIntent,
                pendingFlags
            )

            val notification = NotificationCompat.Builder(
                applicationContext,
                AutoBackupManager.NOTIFICATION_CHANNEL_ID
            )
                .setSmallIcon(android.R.drawable.ic_popup_reminder)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setContentIntent(pendingIntent)
                .setAutoCancel(true)
                .build()

            nm.notify(notifId, notification)
        } catch (_: Exception) {
        }
    }
}
