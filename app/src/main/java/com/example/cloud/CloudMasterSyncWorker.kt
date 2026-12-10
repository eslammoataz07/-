package com.example.cloud

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.MatgariApp
import java.util.concurrent.TimeUnit

/**
 * عامل WorkManager دوري لمزامنة Google Drive المشفّرة بالخلفية كل 15 دقيقة.
 * يلتزم بقيود:
 * - تفعيل قفل التطبيق (App Lock).
 * - تفعيل المزامنة التلقائية والربط النشط.
 * - عدم وجود حالة تعليق بعد استعادة نسخة احتياطية أو مسح بيانات.
 * - إذا احتاج تفويض Google Drive لتدخل المستخدم، يتوقف بأمان ويُرسل إشعار «أعد ربط حساب جوجل».
 * - تفضيل Wi-Fi فقط (UNMETERED) أو أي اتصال (CONNECTED) مع تراجع أسي عند الفشل (403/429/5xx).
 */
class CloudMasterSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? MatgariApp ?: return Result.success()
        val manager = app.cloudSyncManager

        if (!manager.isCloudLinkActive()) return Result.success()
        if (!manager.prefs.autoSyncEnabled ||
            manager.prefs.requiresExplicitSyncConfirmation ||
            manager.prefs.cloudDataDeletedOnDrive
        ) {
            return Result.success()
        }

        return try {
            val syncRes = manager.syncNow(manual = false, allowInteractiveAuth = false)
            if (syncRes.isSuccess) {
                Result.success()
            } else {
                val err = syncRes.exceptionOrNull()
                if (err != null) {
                    com.example.util.LocalCrashLogger.recordWorkerError(
                        context = applicationContext,
                        workerName = "CloudMasterSyncWorker",
                        throwable = err
                    )
                }
                val msg = err?.message.orEmpty().uppercase()
                val nonRetryable = msg.contains("REAUTH_REQUIRED") ||
                    msg.contains("DRIVE_AUTH_REQUIRED") ||
                    msg.contains("CLOUD_DATA_DELETED") ||
                    msg.contains("LEGACY_PROTOCOL_STORE") ||
                    msg.contains("UNSUPPORTED_PROTOCOL_VERSION") ||
                    msg.contains("SYNC_PASSWORD_INVALID") ||
                    msg.contains("SYNC_KEY_ROTATED") ||
                    msg.contains("GOOGLE_SIGNIN_NOT_CONFIGURED") ||
                    msg.contains("SYNC_CONFIRMATION_REQUIRED") ||
                    msg.contains("SYNC_PAUSED_FOR_RESTORE")
                if (nonRetryable || runAttemptCount >= MAX_RETRY_ATTEMPTS) {
                    Result.failure()
                } else {
                    Result.retry()
                }
            }
        } catch (t: Throwable) {
            com.example.util.LocalCrashLogger.recordWorkerError(
                context = applicationContext,
                workerName = "CloudMasterSyncWorker",
                throwable = t
            )
            if (runAttemptCount >= MAX_RETRY_ATTEMPTS) Result.failure() else Result.retry()
        }
    }

    companion object {
        const val WORK_NAME = "matgari_cloud_drive_sync_periodic"
        private const val MAX_RETRY_ATTEMPTS = 4

        fun scheduleOrCancel(
            context: Context,
            enabled: Boolean,
            wifiOnly: Boolean
        ) {
            runCatching {
                val wm = WorkManager.getInstance(context.applicationContext)
                if (!enabled) {
                    wm.cancelUniqueWork(WORK_NAME)
                    return
                }
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                    .build()

                val request = PeriodicWorkRequestBuilder<CloudMasterSyncWorker>(
                    15,
                    TimeUnit.MINUTES
                )
                    .setConstraints(constraints)
                    .setBackoffCriteria(
                        BackoffPolicy.EXPONENTIAL,
                        30,
                        TimeUnit.SECONDS
                    )
                    .build()

                wm.enqueueUniquePeriodicWork(
                    WORK_NAME,
                    ExistingPeriodicWorkPolicy.UPDATE,
                    request
                )
            }
        }
    }
}
