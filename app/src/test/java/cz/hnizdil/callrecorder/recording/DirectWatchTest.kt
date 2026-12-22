package cz.hnizdil.callrecorder.recording

import cz.hnizdil.callrecorder.direct.DirectState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectWatchTest {
    private val ready = DirectConditions(
        DirectState.Running, recordingEnabled = true, accessibility = false, phoneAllowed = true, isSetUp = true, startsAlone = false, starting = false,
    )
    private val off = ready.copy(helper = DirectState.Off)

    @Test
    fun recordsOnlyWhenEverythingIsReady() {
        assertEquals(DirectWatch.READY, ready.watch)
        assertEquals("nahrává služba usnadnění", DirectWatch.OFF, ready.copy(accessibility = true).watch)
        assertEquals(DirectWatch.OFF, ready.copy(recordingEnabled = false).watch)
        assertEquals(DirectWatch.OFF, ready.copy(phoneAllowed = false).watch)
        assertNull("stav se teprve zjišťuje", ready.copy(helper = DirectState.Unknown).watch)
        assertEquals(DirectWatch.OFF, ready.copy(helper = DirectState.Unknown, accessibility = true).watch)
    }

    /** Bez služby na popředí by Android po restartu telefonu aplikaci uspal dřív, než se pomocník spustí. */
    @Test
    fun staysAliveWhileTheHelperMayStillStart() {
        assertEquals(DirectWatch.WAITING, off.copy(startsAlone = true).watch)
        assertEquals(DirectWatch.WAITING, ready.copy(helper = DirectState.Starting).watch)
        val failed = ready.copy(helper = DirectState.Failed("nejde"), startsAlone = true)
        assertEquals("mezi pokusy", DirectWatch.WAITING, failed.copy(starting = true).watch)
        assertEquals("pokusy došly", DirectWatch.OFF, failed.watch)
        assertEquals("spustí ho jen uživatel", DirectWatch.OFF, off.watch)
        assertEquals(DirectWatch.WAITING, off.copy(helper = DirectState.Failed("Wi-Fi", needsWifi = true)).watch)
    }

    @Test
    fun startsAloneOnlyWhenNobodyElseDoes() {
        assertTrue(off.copy(startsAlone = true).canStartAlone)
        assertTrue(off.copy(startsAlone = true, helper = DirectState.Failed("Wi-Fi", needsWifi = true)).canStartAlone)
        assertFalse("už se spouští", off.copy(startsAlone = true, starting = true).canStartAlone)
        assertFalse("pokusy došly", off.copy(startsAlone = true, helper = DirectState.Failed("nejde")).canStartAlone)
        assertFalse("uživatel to nechce", off.canStartAlone)
        assertFalse(ready.copy(startsAlone = true).canStartAlone)
    }

    @Test
    fun staysAliveDuringFirstPairing() {
        val first = off.copy(isSetUp = false)
        assertEquals(DirectWatch.OFF, first.watch)
        assertEquals(DirectWatch.PAIRING, first.copy(helper = DirectState.WaitingForCode).watch)
        assertEquals(DirectWatch.PAIRING, first.copy(helper = DirectState.EnterCode).watch)
        assertEquals("číselnici ukazuje služba usnadnění", DirectWatch.OFF, first.copy(helper = DirectState.EnterCode, accessibility = true).watch)
    }

    @Test
    fun warnsOnlyWhenNothingRecords() {
        assertTrue(off.recordsNothing)
        assertTrue(off.copy(startsAlone = true).recordsNothing)
        assertFalse(ready.recordsNothing)
        assertFalse("nahrává mikrofon", off.copy(accessibility = true).recordsNothing)
        assertFalse("uživatel nahrávat nechce", off.copy(recordingEnabled = false).recordsNothing)
        assertFalse(off.copy(isSetUp = false).recordsNothing)
    }
}
