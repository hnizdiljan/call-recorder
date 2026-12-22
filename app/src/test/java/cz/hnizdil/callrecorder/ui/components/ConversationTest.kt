package cz.hnizdil.callrecorder.ui.components

import cz.hnizdil.callrecorder.data.SpeechSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationTest {
    @Test
    fun peaksKeepTimingAndIncludeLastSample() {
        assertEquals(listOf(-20, -5), peaks(listOf(-90, -20, -51, -42, -5), 2))
        assertEquals(listOf(-30, -30, -60, -60), peaks(listOf(-30, -60), 4))
        assertTrue(peaks(emptyList(), 25).isEmpty())
    }

    private fun segment(from: Long, length: Long, me: Boolean) = SpeechSegment(from, length, me)

    @Test
    fun speakersHaveOwnLanes() {
        val c = conversation(listOf(segment(0, 2500, true), segment(5000, 5000, false)), 10_000)!!
        assertEquals(listOf(Band(0f, 0.25f)), c.mine)
        assertEquals(listOf(Band(0.5f, 1f)), c.theirs)
    }

    @Test
    fun closeSentencesMerge() {
        val c = conversation(listOf(segment(0, 1000, true), segment(1050, 950, true), segment(6000, 1000, true)), 10_000)!!
        assertEquals(listOf(Band(0f, 0.2f), Band(0.6f, 0.7f)), c.mine)
    }

    /** Krátké „ano“ v hodinovém hovoru by jinak nebylo vidět. */
    @Test
    fun shortWordStaysVisibleInsideTheStrip() {
        val c = conversation(listOf(segment(1_800_000, 300, false), segment(3_599_900, 500, true)), 3_600_000)!!
        val word = c.theirs.single()
        assertTrue(word.to - word.from >= 0.005f)
        assertEquals(1f, c.mine.single().to)
    }

    @Test
    fun nothingToDrawWithoutSpeechOrLength() {
        assertEquals(null, conversation(emptyList(), 1000))
        assertEquals(null, conversation(listOf(segment(0, 10, true)), 0))
    }

    @Test
    fun overlappingSentencesOfOneSpeakerMerge() {
        val c = conversation(listOf(segment(0, 5000, true), segment(1000, 1000, true)), 10_000)!!
        assertEquals(listOf(Band(0f, 0.5f)), c.mine)
    }

    @Test
    fun seekStateReadsLiveFractionAndLabel() {
        var current = 0.25f
        var seeked = -1f
        val state = SeekState(fraction = { current }, label = { "${(current * 100).toInt()} %" }, onSeek = { seeked = it })
        assertEquals(0.25f, state.fraction())
        assertEquals("25 %", state.label())
        current = 0.75f
        assertEquals(0.75f, state.fraction())
        assertEquals("75 %", state.label())
        state.onSeek(0.5f)
        assertEquals(0.5f, seeked)
    }
}
