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
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.local.AiCall
import cz.hnizdil.callrecorder.local.foreground
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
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
    suspend fun enqueue(callId: Long, restart: Boolean)
}

/** Čeká na připojení a výpadky zkouší s prodlužující se prodlevou (celkem asi hodinu). */
abstract class CallStepWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    protected abstract fun step(container: AppContainer): CallStep

    /** Příprava před krokem, třeba přechod na popředí. */
    protected open suspend fun beforeStep() {}

    /** Kroky mluvící se službou se v jednom procesu omezují; null = hlídá si to krok sám. */
    protected open val limit: Semaphore? get() = CLOUD_LIMIT

    /** Kolikrát smí být úloha spuštěná (i přerušená systémem) a kolikrát smí krok říct o další pokus. */
    protected open val maxRuns = MAX_ATTEMPTS
    protected open val maxRetries = MAX_ATTEMPTS

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) { limit?.withPermit { work() } ?: work() }

    private suspend fun work(): Result {
        val callId = inputData.getLong(KEY_CALL_ID, -1)
        val step = step((applicationContext as CallRecorderApp).container)
        // Počítají se i pokusy, které systém zastavil (výpadek sítě, limit 10 minut na jeden běh).
        if (runAttemptCount >= maxRuns) {
            step.giveUp(callId)
            return Result.failure()
        }
        beforeStep()
        return when (withContext(AiCall(callId)) { step.run(callId) }) {
            Outcome.DONE -> Result.success().also { RETRIES.remove(id) }
            Outcome.FAILED -> Result.failure().also { RETRIES.remove(id) }
            // Běhy zastavené systémem (odpojená nabíječka) krok sám nezavinil.
            Outcome.RETRY -> if (runAttemptCount + 1 < maxRuns && RETRIES.merge(id, 1, Int::plus)!! < maxRetries) {
                Result.retry()
            } else {
                RETRIES.remove(id)
                step.giveUp(callId)
                Result.failure()
            }
        }
    }

    companion object {
        const val KEY_CALL_ID = "callId"
        private const val MAX_ATTEMPTS = 8
        /** Kolikrát si úloha řekla o další pokus. Po konci procesu se počítá znovu, úplnou mez drží [maxRuns]. */
        private val RETRIES = ConcurrentHashMap<UUID, Int>()
        private val CLOUD_LIMIT = Semaphore(3)

        /** Krok z fronty [name] pro hovor ještě neskončil. */
        suspend fun isWaiting(context: Context, name: String, callId: Long, worker: Class<out CallStepWorker>? = null): Boolean =
            WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow("$name-$callId").first()
                .any { !it.state.isFinished && (worker == null || worker.name in it.tags) }

        /**
         * [needsNetwork] false = krok běží v telefonu; pak jen nesmí vybít téměř prázdnou baterii, a s [charging]
         * počká na nabíječku.
         */
        inline fun <reified W : CallStepWorker> scheduler(
            context: Context, name: String, needsNetwork: Boolean = true, charging: Boolean = false,
        ) = StepScheduler { callId, restart ->
            val request = OneTimeWorkRequestBuilder<W>()
                .setInputData(workDataOf(KEY_CALL_ID to callId))
                .setConstraints(
                    if (needsNetwork) Constraints(requiredNetworkType = NetworkType.CONNECTED)
                    else Constraints(requiresBatteryNotLow = true, requiresCharging = charging),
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

/** Práce modelu v telefonu: bez sítě, na popředí, ať ji systém u dlouhého hovoru nezastaví. */
abstract class LocalCallStepWorker(ctx: Context, params: WorkerParameters, private val notification: Int, private val title: String) :
    CallStepWorker(ctx, params) {
    /** Že běží jen jeden, hlídá fronta v telefonu; čekající úloha by držela telefon vzhůru. */
    override val limit: Semaphore? get() = null

    /** Odpojení nabíječky úlohu zastaví, hotové úseky ale zůstanou a příště se naváže. */
    override val maxRuns = 40
    override val maxRetries = 12

    override suspend fun beforeStep() {
        runCatching { setForeground(applicationContext.foreground(notification, title, processing = true)) }
    }
}

/** Přepis v telefonu. Služba podle nastavení. */
open class LocalTranscribeWorker(ctx: Context, params: WorkerParameters) :
    LocalCallStepWorker(ctx, params, 7_002, tr("Přepisuje se hovor v telefonu")) {
    override fun step(container: AppContainer): CallStep = container.transcription
}

/** Ruční pokus o přepis v telefonu, i když se jinak přepisuje jinde. */
class TrialTranscribeWorker(ctx: Context, params: WorkerParameters) : LocalTranscribeWorker(ctx, params) {
    override fun step(container: AppContainer): CallStep = container.transcription.inPhone
}

class SummarizeWorker(ctx: Context, params: WorkerParameters) : CallStepWorker(ctx, params) {
    override fun step(container: AppContainer) = container.summaries
}

/** Shrnutí v telefonu. Služba podle nastavení. */
open class LocalSummarizeWorker(ctx: Context, params: WorkerParameters) :
    LocalCallStepWorker(ctx, params, 7_003, tr("Shrnuje se hovor v telefonu")) {
    override fun step(container: AppContainer): CallStep = container.summaries
}

/** Ruční shrnutí v telefonu, i když se jinak shrnuje jinde. */
class TrialSummarizeWorker(ctx: Context, params: WorkerParameters) : LocalSummarizeWorker(ctx, params) {
    override fun step(container: AppContainer): CallStep = container.summaries.inPhone
}
