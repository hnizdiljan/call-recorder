package cz.hnizdil.callrecorder.local

import cz.hnizdil.callrecorder.processing.TranscribedPhrase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ParakeetTest {
    @get:Rule val tmp = TemporaryFolder()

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

    @Test fun checkpointsSurviveRestartButNeverCrossTracksOrModels() {
        val root = tmp.newFolder()
        val left = tmp.newFile()
        val right = tmp.newFile()
        fun progress(model: Model = Model.WHISPER, auto: Boolean = false) =
            SpeechCheckpoints(root, model, auto, left)
        val phrases = listOf(TranscribedPhrase(null, 220, 320, "Říhová"))
        progress().save(200, 520, phrases)
        assertEquals(phrases, progress().read(200, 520))
        assertNull(progress().read(200, 530))
        assertNull(progress(auto = true).read(200, 520))
        assertNull(progress(Model.CZECH).read(200, 520))
        assertNull(SpeechCheckpoints(root, Model.WHISPER, false, right).read(200, 520))
        left.writeText("new")
        assertNull(progress().read(200, 520))
    }
}
