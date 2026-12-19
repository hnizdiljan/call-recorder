package cz.hnizdil.callrecorder.recording

import cz.hnizdil.callrecorder.data.PrivacyRule
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LiveCallerTest {
    private var unrecorded = true
    private val live = LiveCaller(
        ruleFor = { number, _ -> PrivacyRule.NO_RECORD.takeIf { number == "777" } },
        anyoneUnrecorded = { unrecorded }, nameFor = { "Jméno $it" },
    )

    @Test
    fun privateContactIsNotRecorded() = runTest {
        assertTrue(live.onBroadcast(idle = false, hasNumber = true, number = "777"))
        assertEquals(Caller("777", "Jméno 777"), live.identify())
        assertFalse(live.mayRecord())
        live.ended()
        live.onBroadcast(idle = false, hasNumber = true, number = "888")
        assertTrue(live.mayRecord())
    }

    /** U odchozího hovoru přijde číslo chvíli po jeho začátku. */
    @Test
    fun outgoingNumberMayComeLater() = runTest {
        val may = async { live.mayRecord() }
        delay(400)
        live.onBroadcast(idle = false, hasNumber = false, number = null)
        live.onBroadcast(idle = false, hasNumber = true, number = "777")
        assertFalse(may.await())
    }

    @Test
    fun unknownNumberIsRecordedAfterShortWait() = runTest {
        assertTrue(live.mayRecord())
        assertEquals(CallerSource.WAIT_MS, testScheduler.currentTime)
    }

    @Test
    fun withoutPrivateContactsNothingWaits() = runTest {
        unrecorded = false
        assertTrue(live.mayRecord())
        assertEquals(0L, testScheduler.currentTime)
    }

    /** Číslo minulého hovoru nesmí rozhodovat o příštím. */
    @Test
    fun endedCallIsForgotten() = runTest {
        live.onBroadcast(idle = false, hasNumber = true, number = "777")
        live.onBroadcast(idle = true, hasNumber = true, number = "777")
        assertNull(live.identify())
    }

    @Test
    fun repeatedBroadcastIsReportedOnce() {
        assertTrue(live.onBroadcast(idle = false, hasNumber = true, number = ""))
        assertEquals(Caller(null, null), live.newest())
        assertFalse(live.onBroadcast(idle = false, hasNumber = true, number = null))
    }

    /** Kdo zavolá během hovoru, nesmí změnit, s kým hovor je. */
    @Test
    fun waitingCallerDoesNotReplaceTheFirst() = runTest {
        live.onBroadcast(idle = false, hasNumber = true, number = "777")
        assertTrue(live.onBroadcast(idle = false, hasNumber = true, number = "888"))
        assertEquals("777", live.identify()!!.number)
        assertEquals("888", live.newest()!!.number)
        assertFalse(live.mayRecord())
    }

    @Test
    fun brokenContactsDoNotStopRecording() = runTest {
        val broken = LiveCaller({ _, _ -> null }, { true }, { error("kontakty") })
        broken.onBroadcast(idle = false, hasNumber = true, number = "777")
        assertEquals(Caller("777", null), broken.identify())
        assertTrue(broken.mayRecord())
    }
}
