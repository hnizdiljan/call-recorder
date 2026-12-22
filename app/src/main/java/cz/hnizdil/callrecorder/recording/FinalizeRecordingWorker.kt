package cz.hnizdil.callrecorder.recording

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import cz.hnizdil.callrecorder.CallRecorderApp
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.local.foreground
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** WorkManager uchovává jedinečnou úlohu pro každý hovor i po restartu procesu.
 * Převod zvuku běží v procesu vždy jen jeden, čekání na retry neblokuje další hovory. */
class FinalizeRecordingWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        // Dlouhé zpracování i čekání na předchozí hovor běží na popředí; když to systém nedovolí, pokračuje na pozadí.
        runCatching { setForeground(applicationContext.foreground(NOTIFICATION_ID, tr("Zpracovává se nahrávka hovoru"), processing = true)) }
        serially { processRecording() }
    }

    private suspend fun processRecording(): Result {
        val callId = inputData.getLong(KEY_CALL_ID, -1)
        if (callId < 0) return Result.success()
        val container = (applicationContext as CallRecorderApp).container
        val finalizer = container.finalizer
        return try {
            finalizer.finalize(callId, again = runAttemptCount > 0)
            container.transcription.startAfterRecording(callId)
            container.backup.startAfter(callId)
            runCatching { container.cleaner.clean() }
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (runAttemptCount < 3) {
                Result.retry()
            } else {
                runCatching { finalizer.markFailed(callId, tr("Zpracování nahrávky se nepovedlo ({0})", e.javaClass.simpleName)) }
                Result.failure()
            }
        }
    }

    companion object {
        const val KEY_CALL_ID = "callId"
        private const val NOTIFICATION_ID = 7_004
        private val mutex = Mutex()

        internal suspend fun <T> serially(block: suspend () -> T): T = mutex.withLock { block() }

        fun enqueue(context: Context, callId: Long) {
            val request = OneTimeWorkRequestBuilder<FinalizeRecordingWorker>()
                .setInputData(workDataOf(KEY_CALL_ID to callId))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("finalize-$callId", ExistingWorkPolicy.KEEP, request)
        }
    }
}
