package cz.hnizdil.callrecorder.recording

import android.provider.CallLog
import cz.hnizdil.callrecorder.data.CallDirection
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallLogLookupTest {
    private val start = 1_000_000L
    private val end = 1_600_000L
    private fun entry(date: Long) = CallLogEntry("123", 1, date, 60)

    @Test
    fun closestToStartWins() {
        val near = entry(start + 10_000)
        val far = entry(start - 50_000)
        assertEquals(near, CallLogMatcher.match(listOf(far, near), start, end))
    }

    @Test
    fun outsideWindowIsIgnored() {
        assertNull(CallLogMatcher.match(listOf(entry(start - 120_000)), start, end))
    }

    @Test
    fun emptyListIsNull() {
        assertNull(CallLogMatcher.match(emptyList(), start, end))
    }

    @Test
    fun missedCallWaitingEntryIgnored() {
        val answered = CallLogEntry("111", 1, start - 8_000, 60)
        val missedWaiting = CallLogEntry("222", 3, start + 1_000, 0)
        assertEquals(answered, CallLogMatcher.match(listOf(answered, missedWaiting), start, end))
    }

    @Test
    fun rejectedBlockedVoicemailIgnored() {
        val entries = listOf(4, 5, 6).map { CallLogEntry("x", it, start, 0) }
        assertNull(CallLogMatcher.match(entries, start, end))
    }

    private fun dialed(date: Long, duration: Int) = CallLogEntry("123", 2, date, duration)
    private fun unanswered(entry: CallLogEntry, vararg others: CallLogEntry) =
        CallLogMatcher.isUnanswered(entry, listOf(entry, *others), start, start + 40_000)

    @Test
    fun outgoingCallWithoutTalkIsUnanswered() {
        assertTrue(unanswered(dialed(start - 1_000, 0)))
        assertFalse("přijatý", unanswered(dialed(start - 1_000, 1)))
        assertFalse("příchozí se nahrává až po přijetí", unanswered(CallLogEntry("123", 1, start - 1_000, 0)))
    }

    /** Záznam staršího pokusu nesmí smazat nahrávku nového hovoru. */
    @Test
    fun entryOfEarlierAttemptDoesNotCount() {
        assertFalse(unanswered(dialed(start - 4_000, 0)))
    }

    @Test
    fun otherCallTakenDuringRingingKeepsRecording() {
        val ringing = dialed(start - 1_000, 0)
        assertFalse(unanswered(ringing, CallLogEntry("9", 1, start + 5_000, 40)))
        assertTrue("předchozí hovor už skončil", unanswered(ringing, dialed(start - 50_000, 20)))
    }

    /** Telefon zapisuje výpis se zpožděním, proto se nepřijatý hovor ověří ještě jednou. */
    @Test
    fun unansweredIsConfirmedBySecondLook() = runTest {
        val end = start + 40_000
        val earlier = dialed(start - 2_000, 0)
        val answered = dialed(start - 500, 90)
        var looks = 0
        val found = CallLogMatcher.find(start, end) { if (looks++ == 0) listOf(earlier) else listOf(earlier, answered) }
        assertEquals(answered to false, found)

        assertEquals(earlier to true, CallLogMatcher.find(start, end) { listOf(earlier) })
    }

    @Test
    fun lateOrMissingEntry() = runTest {
        var looks = 0
        assertEquals(entry(start) to false, CallLogMatcher.find(start, end) { if (looks++ < 2) emptyList() else listOf(entry(start)) })
        assertNull(CallLogMatcher.find(start, end) { emptyList() })
    }

    @Test
    fun directionMapping() {
        assertEquals(CallDirection.INCOMING, CallLogMatcher.direction(1))
        assertEquals(CallDirection.OUTGOING, CallLogMatcher.direction(2))
        assertEquals(CallDirection.UNKNOWN, CallLogMatcher.direction(3))
        assertEquals(CallDirection.INCOMING, CallLogMatcher.direction(7))
    }

    /** Tak dlouho telefon nevyzvání; dlouhá nahrávka se nesmí smazat ani při nule ve výpisu. */
    @Test
    fun longRecordingIsNeverUnanswered() {
        val entry = dialed(start - 1_000, 0)
        assertFalse(CallLogMatcher.isUnanswered(entry, listOf(entry), start, start + 130_000))
    }

    /** Záznam hovoru těsně před nahrávkou nesmí rozhodnout o jejím smazání. */
    @Test
    fun onlyCallsDuringRecordingOverlap() {
        val during = CallLogEntry("1", CallLog.Calls.OUTGOING_TYPE, start, 30)
        assertTrue(CallLogMatcher.overlaps(during, start, start + 30_000))
        assertFalse("skončil dřív", CallLogMatcher.overlaps(during.copy(date = start - 40_000), start, start + 30_000))
        assertFalse("nikdo ho nepřijal", CallLogMatcher.overlaps(during.copy(durationSec = 0), start, start + 30_000))
        assertFalse("začal až potom", CallLogMatcher.overlaps(during.copy(date = start + 31_000), start, start + 30_000))
    }

    /** Při hovoru s čekajícím hovorem může být ve výpisu dřív ten druhý. */
    @Test
    fun knownNumberIsWaitedFor() = runTest {
        val waiting = CallLogEntry("+420222", CallLog.Calls.INCOMING_TYPE, start + 5_000, 10)
        val ours = CallLogEntry("+420777123456", CallLog.Calls.OUTGOING_TYPE, start, 30)
        var looks = 0
        assertEquals(ours to false, CallLogMatcher.find(start, start + 40_000, "777123456") { if (looks++ == 0) listOf(waiting) else listOf(waiting, ours) })
        assertEquals("náš ve výpisu nikdy nebude", waiting to false, CallLogMatcher.find(start, start + 40_000, "999") { listOf(waiting) })
    }

    /** Nahrávka po restartu služby začíná uprostřed dlouhého hovoru. */
    @Test
    fun callStartedLongBeforeRecordingIsFound() {
        val long = CallLogEntry("1", CallLog.Calls.OUTGOING_TYPE, start - 600_000, 900)
        val ended = CallLogEntry("2", CallLog.Calls.OUTGOING_TYPE, start - 30_000, 5)
        assertEquals(long, CallLogMatcher.match(listOf(long, ended), start, start + 60_000))
    }
}
