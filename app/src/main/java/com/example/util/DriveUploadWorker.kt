package com.example.util

import android.content.Context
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

class DriveUploadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    companion object {
        const val UNIQUE_WORK_NAME = "matgari_drive_upload"
        const val WORK_NAME = UNIQUE_WORK_NAME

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

        val latestPair = autoBackupManager.readLatestBackupFilePair()
        if (latestPair == null) {
            driveManager.setLastError("لا توجد نسخة تلقائية محلية لرفعها، شغّل نسخة تلقائية أولاً")
            return@withContext Result.failure()
        }

        if (driveManager.getAccessToken() == null) {
            driveManager.setLastError("يحتاج الربط مع Google إلى إعادة تسجيل الدخول")
            return@withContext Result.failure()
        }

        val uploadResult = driveManager.uploadBackupBytes(
            bytes = latestPair.second,
            isEncrypted = BackupHelper.isBackupPayloadEncrypted(latestPair.second),
            customFileName = latestPair.first
        )

        if (uploadResult.isSuccess) {
            Result.success()
        } else {
            driveManager.setLastError(
                uploadResult.exceptionOrNull()?.localizedMessage ?: "فشل الرفع التلقائي لـ Google Drive"
            )
            if (runAttemptCount >= 4) Result.failure() else Result.retry()
        }
    }
}
