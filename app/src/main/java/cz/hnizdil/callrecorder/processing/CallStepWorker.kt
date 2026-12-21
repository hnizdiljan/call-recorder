package cz.hnizdil.callrecorder.processing

import android.content.Context
import cz.hnizdil.callrecorder.local.AiCall
import cz.hnizdil.callrecorder.local.aiProgress
import kotlinx.coroutines.withContext
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import cz.hnizdil.callrecorder.AppContainer
import cz.hnizdil.callrecorder.CallRecorderApp
import java.util.concurrent.TimeUnit

enum class Outcome { DONE, RETRY, FAILED }

/** Krok zpracování jednoho hovoru. */
interface CallStep {
    suspend fun run(callId: Long, expected: String? = null): Outcome
    /** Pokusy došly; důvod posledního z nich je uložený u hovoru. */
    suspend fun giveUp(callId: Long)
}

fun interface StepScheduler {
    /** [restart] zruší případný čekající pokus a začne hned znovu. */
    suspend fun enqueue(callId: Long, restart: Boolean, route: String)
}

/** Čeká na připojení a výpadky zkouší s prodlužující se prodlevou (celkem asi hodinu). */
abstract class CallStepWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    protected abstract fun step(container: AppContainer): CallStep

    override suspend fun doWork(): Result {
        val callId = inputData.getLong(KEY_CALL_ID, -1)
        val container = (applicationContext as CallRecorderApp).container
        val step = step(container)
        val route = inputData.getString(KEY_ROUTE) ?: "unknown"
        val local = route.startsWith("local:") || route.startsWith("once:")
        if (local) {
            try {
                setForeground(cz.hnizdil.callrecorder.local.foreground(applicationContext, id, "Zpracování hovoru v telefonu"))
            } catch (_: IllegalStateException) {
                // Android může odmítnout povýšení úlohy spuštěné na pozadí.
            }
        }
        // Počítají se i pokusy, které systém zastavil (výpadek sítě, limit 10 minut na jeden běh).
        if (runAttemptCount >= MAX_ATTEMPTS) {
            step.giveUp(callId)
            return Result.failure()
        }
        val outcome = withContext(AiCall(callId)) { step.run(callId, route) }
        if (outcome != Outcome.RETRY || runAttemptCount + 1 >= MAX_ATTEMPTS) {
            applicationContext.aiProgress(callId).resolve((this is TranscribeWorker).toString()).deleteRecursively()
        }
        return when (outcome) {
            Outcome.DONE -> Result.success()
            Outcome.FAILED -> Result.failure()
            Outcome.RETRY -> if (runAttemptCount + 1 < MAX_ATTEMPTS) {
                Result.retry()
            } else {
                step.giveUp(callId)
                Result.failure()
            }
        }
    }

    companion object {
        const val KEY_ROUTE = "route"
        const val KEY_CALL_ID = "callId"
        private const val MAX_ATTEMPTS = 8

        inline fun <reified W : CallStepWorker> scheduler(context: Context, name: String) = StepScheduler { callId, restart, route ->
            val local = !route.startsWith("cloud:")
            val request = OneTimeWorkRequestBuilder<W>()
                .setInputData(workDataOf(KEY_CALL_ID to callId, KEY_ROUTE to route))
                .setConstraints(if (local) Constraints(requiresBatteryNotLow = true) else Constraints(requiredNetworkType = NetworkType.CONNECTED))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            val policy = if (restart) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
            WorkManager.getInstance(context).enqueueUniqueWork("$name-$callId", policy, request)
        }
    }
}

class TranscribeWorker(ctx: Context, params: WorkerParameters) : CallStepWorker(ctx, params) {
    override fun step(container: AppContainer) = container.transcription
}

class SummarizeWorker(ctx: Context, params: WorkerParameters) : CallStepWorker(ctx, params) {
    override fun step(container: AppContainer) = container.summaries
}
