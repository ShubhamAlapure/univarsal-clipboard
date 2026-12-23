package com.universalsync.app.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.universalsync.app.UniversalSyncApp

class SyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? UniversalSyncApp ?: return Result.failure()
        val manager = app.syncManager
        if (!manager.isAuthenticated.value || !manager.hasVaultKey.value || !manager.settings.value.autoSyncEnabled) {
            return Result.success()
        }
        manager.flushPendingQueue()
        return if (manager.pendingUploadCount.value == 0 || runAttemptCount >= 5) {
            Result.success()
        } else {
            Result.retry()
        }
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "universalsync_offline_flush"

        fun scheduleFlush(context: Context, requireUnmetered: Boolean = false) {
            val netType = if (requireUnmetered) NetworkType.UNMETERED else NetworkType.CONNECTED
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(netType)
                .build()

            val request = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                UNIQUE_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request,
            )
        }
    }
}
