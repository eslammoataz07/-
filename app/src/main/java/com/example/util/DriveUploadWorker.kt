package com.example.util

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.MatgariApp
import com.example.data.local.AppDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

class DriveUploadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    companion object {
        const val UNIQUE_WORK_NAME = "matgari_drive_upload"
        const val WORK_NAME = UNIQUE_WORK_NAME
        const val BACKOFF_DELAY_SECONDS = 30L

        @Volatile
        var driveManagerProviderForTesting: ((Context) -> GoogleDriveManager)? = null

        @Volatile
        var autoBackupManagerProviderForTesting: ((Context) -> AutoBackupManager)? = null

        @Volatile
        var allowSchedulingInTests: Boolean = false

        fun buildConstraints(wifiOnly: Boolean): Constraints {
            val networkType = if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
            return Constraints.Builder()
                .setRequiredNetworkType(networkType)
                .setRequiresBatteryNotLow(true)
                .build()
        }

        fun schedule(context: Context, wifiOnly: Boolean? = null) {
            if (!ENABLE_DRIVE_API_LINKING && !allowSchedulingInTests) {
                return
            }
            val resolvedWifiOnly = wifiOnly ?: run {
                val driveManager = driveManagerProviderForTesting?.invoke(context)
                    ?: (context.applicationContext as? MatgariApp)?.googleDriveManager
                    ?: GoogleDriveManager(context.applicationContext)
                driveManager.isWifiOnly()
            }

            val constraints = buildConstraints(resolvedWifiOnly)

            val request = OneTimeWorkRequestBuilder<DriveUploadWorker>()
                .setConstraints(constraints)
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    BACKOFF_DELAY_SECONDS,
                    TimeUnit.SECONDS
                )
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                UNIQUE_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (BackupHelper.backupMutex.isLocked) {
            return@withContext if (runAttemptCount >= 4) Result.failure() else Result.retry()
        }

        val db = AppDatabase.getInstance(applicationContext)
        val driveManager = driveManagerProviderForTesting?.invoke(applicationContext)
            ?: (applicationContext as? MatgariApp)?.googleDriveManager
            ?: GoogleDriveManager(applicationContext, db)

        if (!driveManager.isConnected() || !driveManager.isAutoUploadEnabled()) {
            return@withContext Result.success()
        }

        val autoBackupManager = autoBackupManagerProviderForTesting?.invoke(applicationContext)
            ?: (applicationContext as? MatgariApp)?.autoBackupManager
            ?: AutoBackupManager(applicationContext, db)

        val resolved = autoBackupManager.resolveLatestBackupFile()
        if (resolved == null) {
            val msg = "لا توجد نسخة تلقائية محلية لرفعها، شغّل نسخة تلقائية أولاً"
            driveManager.setLastError(msg)
            driveManager.sendDriveFailureNotificationIfPermitted("تعذر الرفع إلى Google Drive", msg)
            return@withContext Result.failure()
        }

        return@withContext try {
            // Encrypted-only enforcement: never upload unencrypted backups to Google Drive (header-only peek)
            if (!BackupHelper.isBackupPayloadEncrypted(resolved.file)) {
                val msg = "النسخة المحلية غير مشفرة؛ فعّل تشفير النسخ التلقائي بكلمة مرور قبل الرفع إلى Google Drive"
                driveManager.setLastError(msg)
                driveManager.sendDriveFailureNotificationIfPermitted("تشفير النسخة مطلوب للرفع السحابي", msg)
                return@withContext Result.failure()
            }

            if (driveManager.getAccessToken() == null) {
                driveManager.setLastError(GoogleDriveManager.REAUTH_REQUIRED_MESSAGE)
                driveManager.sendDriveFailureNotificationIfPermitted(
                    "أعد ربط Google Drive",
                    GoogleDriveManager.REAUTH_REQUIRED_MESSAGE
                )
                return@withContext Result.failure()
            }

            val uploadResult = driveManager.uploadBackupFile(
                file = resolved.file,
                isEncrypted = true,
                customFileName = resolved.meta.name
            )

            if (uploadResult.isSuccess) {
                Result.success()
            } else {
                val err = uploadResult.exceptionOrNull()
                LocalCrashLogger.recordWorkerError(
                    context = applicationContext,
                    workerName = "DriveUploadWorker",
                    throwable = err ?: IllegalStateException("DriveUploadWorker upload failed")
                )
                val errMsg = err?.localizedMessage ?: "فشل الرفع التلقائي لـ Google Drive"
                driveManager.setLastError(errMsg)
                if (driveManager.state.value.needsReauth) {
                    driveManager.sendDriveFailureNotificationIfPermitted("أعد ربط Google Drive", errMsg)
                    return@withContext Result.failure()
                }
                if (runAttemptCount >= 4) {
                    driveManager.sendDriveFailureNotificationIfPermitted("فشل الرفع التلقائي إلى Google Drive", errMsg)
                    Result.failure()
                } else {
                    Result.retry()
                }
            }
        } catch (t: Throwable) {
            LocalCrashLogger.recordWorkerError(
                context = applicationContext,
                workerName = "DriveUploadWorker",
                throwable = t
            )
            if (runAttemptCount >= 4) Result.failure() else Result.retry()
        } finally {
            if (resolved.deleteAfterUse) {
                try { resolved.file.delete() } catch (_: Exception) {}
            }
        }
    }
}
