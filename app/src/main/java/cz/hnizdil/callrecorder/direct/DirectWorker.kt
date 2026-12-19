package cz.hnizdil.callrecorder.direct

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import cz.hnizdil.callrecorder.CallRecorderApp
import java.util.concurrent.TimeUnit

/** Dvakrát denně na Wi-Fi zkontroluje, že přímý záznam běží, a když ne, zkusí ho spustit. */
class DirectWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        runCatching { (applicationContext as CallRecorderApp).container.direct.checkUp() }
        return Result.success()
    }

    companion object {
        private const val NAME = "direct"

        fun schedule(context: Context, on: Boolean) {
            val work = WorkManager.getInstance(context)
            if (!on) { work.cancelUniqueWork(NAME); return }
            val request = PeriodicWorkRequestBuilder<DirectWorker>(12, TimeUnit.HOURS)
                .setConstraints(Constraints(requiredNetworkType = NetworkType.UNMETERED)).build()
            work.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
