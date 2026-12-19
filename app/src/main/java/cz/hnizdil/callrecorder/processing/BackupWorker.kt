package cz.hnizdil.callrecorder.processing

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import cz.hnizdil.callrecorder.CallRecorderApp
import cz.hnizdil.callrecorder.backup.BackupStart
import java.util.concurrent.TimeUnit

/** Jediná úloha zálohy: projde celou frontu hovorů. */
class BackupWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val backup = (applicationContext as CallRecorderApp).container.backup
        if (backup.run() != Outcome.RETRY) return Result.success()
        if (runAttemptCount + 1 < MAX_ATTEMPTS) return Result.retry()
        // Neúspěch je zapsaný u hovorů. Úloha sama skončí dobře, jinak by shodila i ty zařazené za ní.
        backup.giveUp()
        return Result.success()
    }

    companion object {
        private const val MAX_ATTEMPTS = 8

        fun enqueue(context: Context, mode: BackupStart, wifiOnly: Boolean) {
            val request = OneTimeWorkRequestBuilder<BackupWorker>()
                .setConstraints(Constraints(requiredNetworkType = if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            val policy = when (mode) {
                BackupStart.APPEND -> ExistingWorkPolicy.APPEND_OR_REPLACE
                BackupStart.RESTART -> ExistingWorkPolicy.REPLACE
                BackupStart.KEEP -> ExistingWorkPolicy.KEEP
            }
            WorkManager.getInstance(context).enqueueUniqueWork("backup", policy, request)
        }
    }
}
