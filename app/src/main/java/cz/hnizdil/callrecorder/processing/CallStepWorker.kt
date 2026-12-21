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
import androidx.work.workDataOf
import cz.hnizdil.callrecorder.AppContainer
import cz.hnizdil.callrecorder.CallRecorderApp
import cz.hnizdil.callrecorder.local.foreground
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

enum class Outcome { DONE, RETRY, FAILED }

/** Krok zpracování jednoho hovoru, který potřebuje síť. */
interface CallStep {
    suspend fun run(callId: Long): Outcome
    /** Pokusy došly; důvod posledního z nich je uložený u hovoru. */
    suspend fun giveUp(callId: Long)
}

fun interface StepScheduler {
    /** [restart] zruší případný čekající pokus a začne hned znovu. */
    fun enqueue(callId: Long, restart: Boolean)
}

/** Čeká na připojení a výpadky zkouší s prodlužující se prodlevou (celkem asi hodinu). */
abstract class CallStepWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    protected abstract fun step(container: AppContainer): CallStep

    /** Příprava před krokem, třeba přechod na popředí. */
    protected open suspend fun beforeStep() {}

    /** Omezí souběh v rámci procesu, aby hromadná fronta nezahltila síť ani paměť. */
    protected open val concurrency: Semaphore get() = CLOUD_LIMIT

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val callId = inputData.getLong(KEY_CALL_ID, -1)
        val step = step((applicationContext as CallRecorderApp).container)
        // Počítají se i pokusy, které systém zastavil (výpadek sítě, limit 10 minut na jeden běh).
        if (runAttemptCount >= MAX_ATTEMPTS) {
            step.giveUp(callId)
            return@withContext Result.failure()
        }
        concurrency.withPermit {
            beforeStep()
            when (step.run(callId)) {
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
    }

    companion object {
        const val KEY_CALL_ID = "callId"
        private const val MAX_ATTEMPTS = 8
        const val MAX_CONCURRENT_CLOUD = 3
        private val CLOUD_LIMIT = Semaphore(MAX_CONCURRENT_CLOUD)
        internal val LOCAL_LIMIT = Semaphore(1)

        /** [needsNetwork] false = krok běží v telefonu; pak jen nesmí vybít téměř prázdnou baterii. */
        inline fun <reified W : CallStepWorker> scheduler(context: Context, name: String, needsNetwork: Boolean = true) = StepScheduler { callId, restart ->
            val request = OneTimeWorkRequestBuilder<W>()
                .setInputData(workDataOf(KEY_CALL_ID to callId))
                .setConstraints(
                    if (needsNetwork) Constraints(requiredNetworkType = NetworkType.CONNECTED) else Constraints(requiresBatteryNotLow = true),
                )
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

/** Přepis v telefonu: bez sítě, na popředí a vždy jen jeden naráz, ať modely nezaplní paměť. */
class LocalTranscribeWorker(ctx: Context, params: WorkerParameters) : CallStepWorker(ctx, params) {
    override val concurrency: Semaphore get() = LOCAL_LIMIT
    override fun step(container: AppContainer) = container.transcription

    override suspend fun beforeStep() {
        runCatching { setForeground(applicationContext.foreground(7_002, "Přepisuje se hovor v telefonu", processing = true)) }
    }
}

class SummarizeWorker(ctx: Context, params: WorkerParameters) : CallStepWorker(ctx, params) {
    override fun step(container: AppContainer) = container.summaries
}
