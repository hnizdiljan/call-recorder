package cz.hnizdil.callrecorder.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalTranscriberTest {
    @Test fun `tdt posouva snimky podle delky kroku a pamatuje si stav`() {
        // slovník: 0 = „a“, 1 = „b“, 2 = prázdný; délky kroků 0..2
        val script = ArrayDeque(
            listOf(
                floatArrayOf(5f, 0f, 0f, /* délky */ 9f, 0f, 0f), // „a“, zůstat na snímku
                floatArrayOf(0f, 5f, 0f, 0f, 0f, 9f), // „b“, skok o 2
                floatArrayOf(0f, 0f, 5f, 0f, 9f, 0f), // prázdný, skok o 1
            ),
        )
        val seen = mutableListOf<Triple<Int, Int, Boolean>>()
        val out = TdtDecoder.decode(frames = 3, blank = 2, vocabSize = 3) { t, last, state ->
            seen += Triple(t, last, state != null)
            TdtDecoder.Step(script.removeFirst(), TdtDecoder.State(floatArrayOf(t.toFloat()), floatArrayOf()))
        }
        assertEquals(listOf(0, 1), out)
        assertEquals(listOf(Triple(0, 2, false), Triple(0, 0, true), Triple(2, 1, true)), seen)
    }

    @Test fun `tdt nezustane na jednom snimku donekonecna`() {
        var steps = 0
        val out = TdtDecoder.decode(frames = 1, blank = 1, vocabSize = 2) { _, _, _ ->
            steps++
            TdtDecoder.Step(floatArrayOf(5f, 0f, 9f, 0f), TdtDecoder.State(floatArrayOf(), floatArrayOf()))
        }
        assertEquals(10, out.size)
        assertEquals(10, steps)
    }

    @Test fun `slovnik parakeetu sklada slova a najde prazdny token`() {
        val vocab = ParakeetVocab(listOf("<unk> 0", "▁Dob 1", "rý 2", "▁den 3", ". 4", "<blk> 5"))
        assertEquals(5, vocab.blank)
        assertEquals(6, vocab.size)
        assertEquals("Dobrý den.", vocab.text(listOf(1, 2, 3, 4)))
    }

    @Test fun `slovnik whisperu prevadi bajty utf8 i diakritiku`() {
        // „Ġ“ je mezera, „Ä“+„Ľ“ jsou bajty 0xC4 0x9B = „ě“
        val vocab = WhisperVocab("""{"Ġv":0,"ÄĽ":1,"c":2}""", """{"<|endoftext|>":3,"<|cs|>":4}""")
        assertEquals("věc", vocab.text(listOf(0, 1, 2, 3)))
        assertEquals(4L, vocab.id("<|cs|>"))
    }

    @Test fun `zacykleny whisper se pozna`() {
        assertEquals(2, WhisperVocab.repeating(listOf(9L, 1, 2, 1, 2, 1, 2, 1, 2)))
        assertEquals(1, WhisperVocab.repeating(listOf(7L, 7, 7, 7)))
        assertEquals(0, WhisperVocab.repeating(listOf(1L, 2, 1, 2, 1, 2)))
        assertEquals(0, WhisperVocab.repeating(listOf(1L, 2, 3)))
    }

    @Test fun `text useku se rozdeli na vety s odhadnutym casem`() {
        val out = Sentences.split("Ahoj. Jak se máš? Dobře", 1_000, 2_000)
        assertEquals(listOf("Ahoj.", "Jak se máš?", "Dobře"), out.map { it.text })
        assertEquals(1_000L, out[0].startMs)
        assertEquals(3_000L, out.last().startMs + out.last().durationMs)
        assertTrue(out.zipWithNext().all { (a, b) -> a.startMs + a.durationMs == b.startMs })
        assertTrue(Sentences.split("  ", 0, 100).isEmpty())
    }

}
