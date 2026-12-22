package cz.hnizdil.callrecorder.recording

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Hovory smí nahrávat vždy jen jedna služba, obě totiž sdílejí soubory, pomocníka i oznámení. Nová převezme práci, až
 * předchozí dokončí zápis; ten doběhne i po jejím ukončení a hlavní vlákno na něj nečeká.
 */
class CallMonitor {
    private val owner = Mutex()

    /** Některá služba poslouchá, nebo ještě ukládá poslední nahrávku. */
    val isActive: Boolean get() = owner.isLocked

    suspend fun listen(states: ReceiveChannel<Int>, recover: suspend () -> Unit, transition: suspend (Int) -> Unit) = owner.withLock {
        try {
            runCatching { recover() }
            for (state in states) {
                currentCoroutineContext().ensureActive()
                // Zrušení mezi spuštěním zvuku a zápisem hovoru by nechalo běžet záznam, o kterém nikdo neví.
                withContext(NonCancellable) { runCatching { transition(state) } }
            }
        } finally {
            withContext(NonCancellable) { runCatching { transition(CallSessionController.STATE_IDLE) } }
        }
    }
}
