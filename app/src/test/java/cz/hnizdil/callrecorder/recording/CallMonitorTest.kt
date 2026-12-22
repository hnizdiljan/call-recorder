package cz.hnizdil.callrecorder.recording

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class CallMonitorTest {
    @Test
    fun replacementWaitsForInFlightStartAndFinalization() = runTest {
        val monitor = CallMonitor()
        val events = mutableListOf<String>()
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val first = Channel<Int>(1)
        first.trySend(CallSessionController.STATE_OFFHOOK)
        val old = launch {
            monitor.listen(first, { events += "recover" }) {
                if (it == CallSessionController.STATE_OFFHOOK) {
                    started.complete(Unit)
                    finish.await()
                    events += "started"
                } else events += "finalized"
            }
        }
        started.await()
        old.cancel()
        val next = Channel<Int>(1).apply { close() }
        val replacement = launch(start = CoroutineStart.UNDISPATCHED) {
            monitor.listen(next, { events += "next recovery" }) { events += "next idle" }
        }
        assertEquals(listOf("recover"), events)
        finish.complete(Unit)
        replacement.join()
        assertEquals(listOf("recover", "started", "finalized", "next recovery", "next idle"), events)
    }

    @Test
    fun failedRecoveryDoesNotPreventFutureCalls() = runTest {
        val states = Channel<Int>(1)
        states.trySend(CallSessionController.STATE_OFFHOOK)
        states.close()
        val seen = mutableListOf<Int>()
        CallMonitor().listen(states, { error("storage") }) { seen += it }
        assertEquals(listOf(CallSessionController.STATE_OFFHOOK, CallSessionController.STATE_IDLE), seen)
    }
}
