package cz.hnizdil.callrecorder.recording

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import cz.hnizdil.callrecorder.CallRecorderApp

/** Jednorázová finalizace nahrávky po hovoru. Chyby se zapisují k hovoru, ne do opakování. */
class FinalizeRecordingWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val callId = inputData.getLong(KEY_CALL_ID, -1)
        if (callId < 0) return Result.failure()
        val container = (applicationContext as CallRecorderApp).container
        val finalizer = container.finalizer
        return try {
            finalizer.finalize(callId, again = runAttemptCount > 0)
            container.transcription.startAfterRecording(callId)
            container.backup.startAfter(callId)
            runCatching { container.cleaner.clean() }
            Result.success()
        } catch (e: Exception) {
            if (runAttemptCount < 3) {
                Result.retry()
            } else {
                runCatching { finalizer.markFailed(callId, "Zpracování nahrávky se nepovedlo (${e.javaClass.simpleName})") }
                Result.failure()
            }
        }
    }

    companion object {
        const val KEY_CALL_ID = "callId"
    }
}
