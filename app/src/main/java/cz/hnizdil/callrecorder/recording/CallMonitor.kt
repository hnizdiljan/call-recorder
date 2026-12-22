package cz.hnizdil.callrecorder.recording

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Obě služby sdílejí soubory i oznámení. Před předáním musí starý vlastník dokončit zápis. */
internal class CallMonitor {
    private val owner = Mutex()

    suspend fun listen(
        states: ReceiveChannel<Int>,
        recover: suspend () -> Unit,
        transition: suspend (Int) -> Unit,
    ) = owner.withLock {
        try {
            runCatching { recover() }
            for (state in states) {
                currentCoroutineContext().ensureActive()
                // Nezrušit rozpracované otevření WAV mezi startem zvuku a uložením ID hovoru.
                withContext(NonCancellable) { transition(state) }
            }
        } finally {
            withContext(NonCancellable) { transition(CallSessionController.STATE_IDLE) }
        }
    }
}
