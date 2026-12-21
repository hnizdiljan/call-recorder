package cz.hnizdil.callrecorder.processing

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import cz.hnizdil.callrecorder.CallRecorderApp
import cz.hnizdil.callrecorder.backup.BackupScheduler
import cz.hnizdil.callrecorder.backup.BackupStart
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Jediná úloha zálohy: projde celou frontu hovorů. */
class BackupWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val backup = (applicationContext as CallRecorderApp).container.backup
        driveWork(backup::run, backup::giveUp)
    }
}

/** Obnova hovorů z Disku; záloha na ni nečeká. */
class RestoreWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val restore = (applicationContext as CallRecorderApp).container.restore
        driveWork(restore::run, restore::giveUp)
    }
}

private const val MAX_ATTEMPTS = 8

private suspend fun CoroutineWorker.driveWork(run: suspend () -> Outcome, giveUp: suspend () -> Unit): ListenableWorker.Result {
    if (run() != Outcome.RETRY) return ListenableWorker.Result.success()
    if (runAttemptCount + 1 < MAX_ATTEMPTS) return ListenableWorker.Result.retry()
    // Neúspěch je zapsaný v aplikaci. Úloha sama skončí dobře, jinak by shodila i ty zařazené za ní.
    giveUp()
    return ListenableWorker.Result.success()
}

/** Plánuje úlohu, která pracuje s Diskem; pod jedním jménem [name] běží vždy jen jedna. */
inline fun <reified W : CoroutineWorker> driveScheduler(context: Context, name: String) = BackupScheduler { mode, wifiOnly ->
    val request = OneTimeWorkRequestBuilder<W>()
        .setConstraints(Constraints(requiredNetworkType = if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED))
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
        .build()
    val policy = when (mode) {
        BackupStart.APPEND -> ExistingWorkPolicy.APPEND_OR_REPLACE
        BackupStart.RESTART -> ExistingWorkPolicy.REPLACE
        BackupStart.KEEP -> ExistingWorkPolicy.KEEP
    }
    WorkManager.getInstance(context).enqueueUniqueWork(name, policy, request)
}
