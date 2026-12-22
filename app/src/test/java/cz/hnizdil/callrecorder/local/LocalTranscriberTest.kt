package cz.hnizdil.callrecorder.local

import cz.hnizdil.callrecorder.processing.ServiceException
import cz.hnizdil.callrecorder.processing.SpokenWord
import cz.hnizdil.callrecorder.processing.TranscribedPhrase
import cz.hnizdil.callrecorder.settings.AzureSettings
import cz.hnizdil.callrecorder.settings.TranscriptService
import cz.hnizdil.callrecorder.ui.detail.memoryLines
import cz.hnizdil.callrecorder.ui.settings.downloadLine
import cz.hnizdil.callrecorder.ui.settings.modelProblem
import cz.hnizdil.callrecorder.ui.settings.processingLine
import cz.hnizdil.callrecorder.ui.settings.settingsProblems
import cz.hnizdil.callrecorder.ui.settings.sizeLabel
import cz.hnizdil.callrecorder.backup.BackupSettings
import cz.hnizdil.callrecorder.settings.RecordingSettings
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalTranscriberTest {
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
        assertEquals(listOf(TdtDecoder.Token(0, frame = 0), TdtDecoder.Token(1, frame = 0)), out)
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

    @Test fun `slova parakeetu maji cas od zacatku nahravky`() {
        val vocab = ParakeetVocab(listOf("<unk> 0", "▁Dob 1", "rý 2", "▁den 3", ". 4", "▁Jo 5", "<blk> 6"))
        val tokens = listOf(1 to 5, 2 to 6, 3 to 10, 4 to 12, 5 to 30).map { (id, frame) -> TdtDecoder.Token(id, frame) }
        val words = vocab.words(tokens)
        assertEquals(listOf(SpokenWord(400, 560, "Dobrý"), SpokenWord(800, 1_040, "den."), SpokenWord(2_400, 2_480, "Jo")), words)
        // Úsek začíná v 10. sekundě, model před ním dostal 0,3 s ticha.
        val out = Sentences.split(Spoken("Dobrý den. Jo", words), 10_000, 5_000)
        assertEquals(listOf("Dobrý den." to 10_100L, "Jo" to 12_100L), out.map { it.text to it.startMs })
        assertEquals(640L, out[0].durationMs)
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

    private class FakeSource(private val audio: FloatArray) : SpeechSource {
        var closed = false
        override fun frameDb() = SpeechChunks.frameDb(audio)
        override fun read(chunk: Chunk) = audio.copyOfRange(chunk.start, chunk.end)
        override fun close() { closed = true }
    }

    private fun tone(seconds: Double, from: Double, to: Double) = FloatArray((seconds * 16_000).toInt()) { i ->
        val t = i / 16_000.0
        if (t in from..to) (0.3 * sin(2 * PI * 200 * t)).toFloat() else 0.0005f * ((i % 7) - 3)
    }

    private val model = LocalModels.transcripts.first()

    @Test fun `prepis rec najde a model dostane jen useky s reci`() = runBlocking {
        val source = FakeSource(tone(12.0, 3.0, 6.0))
        var engineClosed = false
        val lengths = mutableListOf<Int>()
        val transcriber = LocalTranscriber(
            tmp.newFolder("tmp"),
            engine = {
                object : SpeechEngine {
                    override fun transcribe(audio: FloatArray): Spoken { lengths += audio.size; return Spoken("Dobrý den. Tady Jan.") }
                    override fun close() { engineClosed = true }
                }
            },
            decode = { _, _ -> source },
            memory = { plenty },
        )
        val out = transcriber.transcribe(File("a.m4a"), model)
        assertEquals(listOf("Dobrý den.", "Tady Jan."), out.map(TranscribedPhrase::text))
        assertTrue(out.all { it.speaker == null })
        assertTrue("začátek ${out[0].startMs}", out[0].startMs in 2_600L..3_000L)
        assertEquals(1, lengths.size)
        assertTrue(engineClosed && source.closed)
    }

    @Test fun `ticho model ani nenacte`() = runBlocking {
        val transcriber = LocalTranscriber(tmp.root, engine = { error("model se nemá načíst") }, decode = { _, _ -> FakeSource(tone(5.0, 99.0, 99.0)) }, memory = { plenty })
        assertTrue(transcriber.transcribe(File("a.m4a"), model).isEmpty())
    }

    /** Přepis přerušený pádem aplikace nechal dočasný zvuk (asi 115 MB na hodinu); další přepis ho uklidí. */
    @Test fun `zbytek po spadlem prepisu se uklidi`() = runBlocking {
        val temp = tmp.newFolder("tmp")
        val leftover = File(temp, "prepis123.pcm").apply { writeText("x") }
        val other = File(temp, "jiny.txt").apply { writeText("x") }
        LocalTranscriber(temp, engine = { error("model se nemá načíst") }, decode = { _, _ -> FakeSource(tone(5.0, 99.0, 99.0)) }, memory = { plenty })
            .transcribe(File("a.m4a"), model)
        assertFalse(leftover.exists())
        assertTrue(other.exists())
    }

    /** Nahrávku se nepovedlo převést: rozpracovaný dočasný soubor nezůstane. */
    @Test fun `nepovedeny prevod nenecha docasny soubor`() = runBlocking {
        val temp = tmp.newFolder("tmp")
        val transcriber = LocalTranscriber(temp, engine = { error("model se nemá načíst") }, decode = { _, file -> file.writeText("půl"); throw java.io.IOException("vadná nahrávka") }, memory = { plenty })
        try {
            transcriber.transcribe(File("a.m4a"), model)
            fail()
        } catch (e: ServiceException.BadAudio) {
            // Podle této chyby se zkusí původní zvuk hovoru.
            assertEquals(emptyList<String>(), temp.list()!!.toList())
        }
    }

    private val plenty = PhoneMemory(free = 4_000_000_000, own = 200_000_000)

    /** Přepisovač nad tónem, který hlásí, co se dělo s modelem. */
    private fun transcriber(memory: () -> PhoneMemory, seconds: Double = 60.0, onOpen: () -> Unit = {}, onClose: () -> Unit = {}, onChunk: () -> Unit = {}, checkpoints: (File) -> SpeechCheckpoints? = { null }) =
        LocalTranscriber(
            tmp.newFolder(),
            engine = {
                onOpen()
                object : SpeechEngine {
                    override fun transcribe(audio: FloatArray): Spoken { onChunk(); return Spoken("Dobrý den.") }
                    override fun close() = onClose()
                }
            },
            decode = { _, _ -> FakeSource(tone(seconds, 1.0, seconds - 1)) },
            memory = memory, checkpoints = checkpoints,
        )

    @Test fun `s malo volnou pameti se model ani nenacte`() = runBlocking {
        val transcriber = transcriber({ PhoneMemory(free = 2_600_000_000, own = 0) }, onOpen = { error("model se nemá načíst") })
        try {
            transcriber.transcribe(File("a.m4a"), model)
            fail()
        } catch (e: ServiceException.Temporary) {
            assertEquals("Volné paměti je 2,6 GB, Parakeet Ultra začne od 2,7 GB", e.message)
        }
    }

    /** Průběh se zaokrouhluje na zobrazenou desetinu GB: obrazovka se nepřekresluje kvůli pár kilobajtům. */
    @Test fun `prubeh se meni jen po zobrazenych krocich`() = runBlocking {
        val transcriber = transcriber({ PhoneMemory(free = 4_012_345_678, own = 123_456_789) })
        transcriber.transcribe(File("a.m4a"), model)
        val run = transcriber.run.value!!
        assertEquals(4_000_000_000, run.free)
        assertEquals(4_000_000_000, run.lowestFree)
    }

    /** Odložený přepis nepřevádí nahrávku (115 MB na hodinu) pokaždé znovu jen proto, aby zjistil, že paměť nestačí. */
    @Test fun `s malo volnou pameti se nahravka ani neprevede`() = runBlocking {
        val transcriber = LocalTranscriber(
            tmp.newFolder("tmp"), engine = { error("model se nemá načíst") },
            decode = { _, _ -> error("nahrávka se nemá převádět") },
            memory = { PhoneMemory(free = 1_000_000_000, own = 0) },
        )
        try {
            transcriber.transcribe(File("a.m4a"), model)
            fail()
        } catch (e: ServiceException.Temporary) {
            assertTrue(e.message!!.startsWith("Volné paměti je 1,0 GB"))
        }
    }

    @Test fun `kdyz pamet dochazi, prepis skonci a model uvolni`() = runBlocking {
        val free = AtomicLong(4_000_000_000)
        var chunks = 0
        var closed = false
        val transcriber = transcriber(
            { PhoneMemory(free.get(), own = 0) }, seconds = 200.0, onClose = { closed = true },
            onChunk = { chunks++; free.set(1_100_000_000); Thread.sleep(700) },
        )
        try {
            transcriber.transcribe(File("a.m4a"), model)
            fail()
        } catch (e: ServiceException.Temporary) {
            assertEquals("V telefonu docházela paměť (zbývalo 1,1 GB), zpracování se zastavilo", e.message)
        }
        assertTrue("úseků $chunks", chunks < 3)
        assertTrue(closed)
        assertEquals(false, transcriber.run.value!!.running)
    }

    /** Přepis přerušený hovorem nebo systémem nezačíná znovu a cizí průběh nikdy nepoužije. */
    @Test fun `preruseny prepis navaze na hotove useky`() = runBlocking {
        val root = tmp.newFolder("progress")
        fun saved(speech: String = "cs", of: LocalModel = model) = { audio: File -> SpeechCheckpoints(root, of, speech, audio) }
        var chunks = 0
        val broken = transcriber({ plenty }, onChunk = { if (++chunks == 3) error("přerušeno") }, checkpoints = saved())
        assertEquals("přerušeno", runCatching { broken.transcribe(File("a.m4a"), model) }.exceptionOrNull()?.message)
        chunks = 0
        val whole = transcriber({ plenty }, onChunk = { chunks++ }, checkpoints = saved()).transcribe(File("a.m4a"), model)
        assertEquals("dopočítal se jen poslední úsek", 1, chunks)
        assertEquals(3, whole.size)
        assertEquals(whole, transcriber({ plenty }, onOpen = { error("model se nemá načíst") }, checkpoints = saved()).transcribe(File("a.m4a"), model))
        val chunk = Chunk(0, 10)
        saved()(File("a.m4a")).save(chunk, whole)
        assertEquals(whole, saved()(File("a.m4a")).read(chunk))
        assertNull(saved()(File("b.m4a")).read(chunk))
        assertNull(saved(speech = "auto")(File("a.m4a")).read(chunk))
        assertNull(saved(of = LocalModels.transcripts.last())(File("a.m4a")).read(chunk))
    }

    @Test fun `vety whisperu si nechaji svuj cas`() {
        val out = Sentences.split(Spoken("Ahoj. Dobře.", sentences = listOf(SpokenWord(300, 1_300, "Ahoj."), SpokenWord(4_300, 9_900, "Dobře."))), 10_000, 5_000)
        assertEquals(listOf(10_000L to 1_000L, 14_000L to 1_000L), out.map { it.startMs to it.durationMs })
    }

    @Test fun `prubeh ukazuje usek a spotrebu pameti`() = runBlocking {
        var memory = plenty
        val seen = mutableListOf<List<String>>()
        lateinit var transcriber: LocalTranscriber
        transcriber = transcriber({ memory }, seconds = 60.0, onChunk = {
            memory = PhoneMemory(free = 2_900_000_000, own = 1_200_000_000)
            Thread.sleep(700)
            seen += memoryLines(transcriber.run.value!!)
        })
        transcriber.transcribe(File("call_1.me.m4a"), model)
        assertEquals(listOf("Vaše strana, úsek 1 z 3", "Volná paměť 2,9 GB, nejméně 2,9 GB", "Přepis zabírá 1,0 GB, nejvíc 1,0 GB"), seen.first())
        assertEquals("call_1", transcriber.run.value!!.recording)
        assertEquals(listOf("Přepis v telefonu zabral nejvíc 1,0 GB paměti, volné zbylo nejméně 2,9 GB."), memoryLines(transcriber.run.value!!))
    }

    @Test fun `pamet se cte z radku systemu`() {
        val lines = listOf("MemTotal:        7283244 kB", "MemAvailable:    2030188 kB")
        assertEquals(2_030_188L * 1024, PhoneMemory.kilobytes(lines, "MemAvailable:"))
    }

    @Test fun `texty v nastaveni`() {
        assertEquals("668 MB", sizeLabel(667_635_022))
        assertEquals("1,1 GB", sizeLabel(1_085_830_016))
        val ultra = LocalModels.transcripts.first()
        assertNull(modelProblem(ultra, 5_000_000_000, 12_000_000_000))
        assertEquals("V telefonu je málo místa (volných 500 MB)", modelProblem(ultra, 500_000_000, 12_000_000_000))
        assertEquals("Telefon má na tento model málo paměti", modelProblem(ultra, 5_000_000_000, 3_000_000_000))
        assertEquals("Stahuje se, 50 %", downloadLine(DownloadState(true, 50, 100, null)))
        assertEquals("Čeká na Wi-Fi, staženo 20 %", downloadLine(DownloadState(false, 20, 100, null)))
        val local = AzureSettings(transcriptService = TranscriptService.LOCAL, localModel = "parakeet-ultra")
        assertEquals("V telefonu, Parakeet Ultra", processingLine(local, localReady = true))
        assertEquals("V telefonu, Parakeet Ultra se nestáhl", processingLine(local))
        val problems = settingsProblems(0, RecordingSettings(), local, BackupSettings(), 0).map { it.text }
        assertEquals(listOf("Model pro přepis v telefonu není stažený"), problems)
        assertTrue(settingsProblems(0, RecordingSettings(), local, BackupSettings(), 0, localReady = true).isEmpty())
    }

    /** Neznámý jazyk nesmí tiše skončit jako angličtina, model ho pozná ze zvuku. */
    @Test fun whisperKnowsItsLanguages() {
        val vocab = WhisperVocab("""{"a":0}""", """{"<|startoftranscript|>":1,"<|en|>":2,"<|cs|>":3,"<|no|>":4,"<|translate|>":5,"<|transcribe|>":6}""")
        assertEquals(listOf(2L, 3L, 4L), vocab.languages)
        assertEquals(3L, vocab.language("cs"))
        assertEquals(4L, vocab.language("nb"))
        assertEquals(null, vocab.language("auto"))
        assertEquals(null, vocab.language("translate"))
    }
}
