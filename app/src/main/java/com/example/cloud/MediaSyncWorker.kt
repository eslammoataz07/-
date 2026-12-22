package com.example.cloud

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.MatgariApp
import java.util.concurrent.TimeUnit

/**
 * عامل WorkManager منفصل لمزامنة الوسائط المشفّرة (`media_*` / `thumb_*`) حتى لا يبطئ أو يعطّل مزامنة الأحداث.
 */
class MediaSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? MatgariApp ?: return Result.success()
        val manager = app.cloudSyncManager
        if (!manager.isCloudLinkActive()) return Result.success()
        if (manager.prefs.requiresExplicitSyncConfirmation || manager.prefs.cloudDataDeletedOnDrive) {
            return Result.success()
        }
        val mediaEnabled = app.database.storeSettingsDao().getSettings()?.mediaEnabled == true
        if (!mediaEnabled) return Result.success()

        val authRes = manager.driveAuthProvider.authorizeDriveAppData(allowInteractiveResolution = false)
        val token = (authRes as? DriveAuthResult.Authorized)?.accessToken
            ?: return if (runAttemptCount >= MAX_RETRIES) Result.failure() else Result.retry()

        val coordinator = MediaSyncCoordinator(
            db = app.database,
            storage = app.mediaStorage,
            prefs = app.mediaPrefs,
            transport = app.driveSyncTransport,
            keyStore = app.syncKeyStore,
            logStore = app.syncLogStore
        )

        return try {
            val res = coordinator.syncMedia(token)
            val summary = res.getOrNull()
            if (res.isSuccess && summary != null) {
                if (summary.failedCount > 0 && runAttemptCount < MAX_RETRIES) Result.retry() else Result.success()
            } else {
                if (runAttemptCount >= MAX_RETRIES) Result.failure() else Result.retry()
            }
        } catch (_: Throwable) {
            if (runAttemptCount >= MAX_RETRIES) Result.failure() else Result.retry()
        }
    }

    companion object {
        const val PERIODIC_WORK_NAME = "matgari_media_drive_sync_periodic"
        const val ONE_TIME_WORK_NAME = "matgari_media_drive_sync_once"
        private const val MAX_RETRIES = 4

        fun scheduleOrCancel(context: Context, enabled: Boolean, wifiOnly: Boolean) {
            runCatching {
                val wm = WorkManager.getInstance(context.applicationContext)
                if (!enabled) {
                    wm.cancelUniqueWork(PERIODIC_WORK_NAME)
                    return
                }
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                    .build()
                val req = PeriodicWorkRequestBuilder<MediaSyncWorker>(30, TimeUnit.MINUTES)
                    .setConstraints(constraints)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 60, TimeUnit.SECONDS)
                    .build()
                wm.enqueueUniquePeriodicWork(PERIODIC_WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, req)
            }
        }

        fun enqueueNow(context: Context, wifiOnly: Boolean) {
            runCatching {
                val wm = WorkManager.getInstance(context.applicationContext)
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                    .build()
                val req = OneTimeWorkRequestBuilder<MediaSyncWorker>()
                    .setConstraints(constraints)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                    .build()
                wm.enqueueUniqueWork(ONE_TIME_WORK_NAME, ExistingWorkPolicy.KEEP, req)
            }
        }
    }
}
