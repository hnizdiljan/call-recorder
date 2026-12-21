package cz.hnizdil.callrecorder.data

import cz.hnizdil.callrecorder.ui.components.conversationOverview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class StripTest {
    @Test
    fun emptyOrNonPositiveDurationProducesEmptyStrip() {
        assertEquals("", encodeOverviewStrip(emptyList(), 60_000L))
        assertEquals("", encodeOverviewStrip(listOf(SpeechSegment(0, 1_000, true)), 0L))
        assertEquals("", encodeOverviewStrip(listOf(SpeechSegment(0, 1_000, true)), -5_000L))
        assertNull(decodeStripBands(""))
    }

    @Test
    fun roundTripMatchesConversationOverview() {
        val segments = listOf(
            SpeechSegment(0, 5_000, isMe = true),
            SpeechSegment(5_500, 4_500, isMe = true), // mezera 0.005 <= 0.025 -> sloučí se
            SpeechSegment(30_000, 10_000, isMe = true),
            SpeechSegment(10_000, 15_000, isMe = false),
            SpeechSegment(59_500, 500, isMe = false), // krátká -> minBand 0.025
        )
        val durationMs = 60_000L
        val expected = conversationOverview(segments, durationMs)!!
        val encoded = encodeOverviewStrip(segments, durationMs)
        val decoded = decodeStripBands(encoded)
        assertNotNull(decoded)
        val (mine, theirs) = decoded!!
        assertEquals(expected.mine.size, mine.size)
        assertEquals(expected.theirs.size, theirs.size)
        expected.mine.zip(mine).forEach { (exp, act) ->
            assertTrue(abs(exp.from - act.first) <= 0.001f)
            assertTrue(abs(exp.to - act.second) <= 0.001f)
        }
        expected.theirs.zip(theirs).forEach { (exp, act) ->
            assertTrue(abs(exp.from - act.first) <= 0.001f)
            assertTrue(abs(exp.to - act.second) <= 0.001f)
        }
    }

    @Test
    fun oneSidedStripsEncodeAndDecodeCleanly() {
        val onlyMine = encodeOverviewStrip(listOf(SpeechSegment(0, 10_000, isMe = true)), 40_000L)
        assertEquals("0-250|", onlyMine)
        assertEquals(listOf(0f to 0.25f) to emptyList<Pair<Float, Float>>(), decodeStripBands(onlyMine))

        val onlyTheirs = encodeOverviewStrip(listOf(SpeechSegment(4_000, 12_000, isMe = false)), 40_000L)
        assertEquals("|100-400", onlyTheirs)
        assertEquals(emptyList<Pair<Float, Float>>() to listOf(0.1f to 0.4f), decodeStripBands(onlyTheirs))
    }

    @Test
    fun unsortedSegmentsAreNormalizedBeforeMerging() {
        val ordered = listOf(SpeechSegment(0, 10_000, true), SpeechSegment(10_500, 9_500, true))
        val unsorted = ordered.reversed()
        assertEquals(encodeOverviewStrip(ordered, 40_000L), encodeOverviewStrip(unsorted, 40_000L))
    }

    @Test
    fun malformedStripsReturnNull() {
        for (bad in listOf("|", "abc", "0-250", "250-100|", "0-1001|", "-10-50|", "0-100,bad|")) {
            assertNull(bad, decodeStripBands(bad))
        }
    }

    @Test
    fun encodePhrasesStripFallsBackToLastPhraseEndWhenDurationMissing() {
        val phrases = listOf(
            PhraseEntity(callId = 1, speaker = 0, isMe = true, startMs = 0, durationMs = 2_000, text = "Ahoj"),
            PhraseEntity(callId = 1, speaker = 1, isMe = false, startMs = 2_000, durationMs = 2_000, text = "Čau"),
        )
        assertEquals("0-500|500-1000", encodePhrasesStrip(phrases, durationSec = null))
        assertEquals("0-200|200-400", encodePhrasesStrip(phrases, durationSec = 10))
        assertEquals("", encodePhrasesStrip(emptyList(), durationSec = 10))
    }
}
