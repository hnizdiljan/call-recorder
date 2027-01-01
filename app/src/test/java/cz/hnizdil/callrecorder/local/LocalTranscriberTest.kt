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
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalTranscriberTest {
    private companion object { const val GB = 1_000_000_000L }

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

    private val pieces = listOf("<unk>", "▁f", "ú", "oo", "dor", "a", "u", "▁no", "vák", "▁to", "▁fú", "▁foo", ".", "máš", "▁máš", "mobil", "▁mobil", "▁jan", "<blk>")
    private val pieceVocab = ParakeetVocab(pieces.mapIndexed { i, piece -> "$piece $i" })

    /** Každý snímek nabízí tokeny s danou jistotou; po každém se jde na další snímek. */
    private fun heard(boost: List<String>, vararg frames: Map<String, Float>): String {
        val blank = pieceVocab.blank
        val tokens = TdtDecoder.decode(frames.size, blank, pieces.size, WordBoost(pieceVocab.tokens, boost)) { t, _, _ ->
            val logits = FloatArray(pieces.size + 2) { -50f }
            for ((piece, score) in frames[t]) logits[pieces.indexOf(piece)] = score
            logits[pieces.size + 1] = 9f
            TdtDecoder.Step(logits, TdtDecoder.State(floatArrayOf(), floatArrayOf()))
        }
        return pieceVocab.text(tokens.map { it.id })
    }

    private val fudoru = arrayOf(mapOf("▁f" to 9f), mapOf("ú" to 9f, "oo" to 6f), mapOf("dor" to 9f), mapOf("u" to 9f, "a" to 8f))

    @Test fun `slovo ze slovnicku nahradi podobne znejici a necha mu pad`() {
        assertEquals("fúdoru", heard(emptyList(), *fudoru))
        assertEquals("foodoru", heard(listOf("Foodora"), *fudoru))
    }

    @Test fun `slovo, ktere zni jinak, slovnicek neprepise`() {
        assertEquals("fúdoru", heard(listOf("foodora"), mapOf("▁f" to 9f), mapOf("ú" to 9f, "oo" to 1f), mapOf("dor" to 9f), mapOf("u" to 9f)))
    }

    /** „To je“ nesmí začít jako „Novák“ jen proto, že je Novák ve slovníčku. */
    @Test fun `nedokoncene slovo ze slovnicku se vrati zpet`() {
        val start = mapOf("▁to" to 9f, "▁no" to 7f)
        assertEquals("to to", heard(listOf("Novák"), start, mapOf("▁to" to 9f)))
        assertEquals("konec nahrávky", "to", heard(listOf("Novák"), start))
        assertEquals("novák", heard(listOf("Novák"), start, mapOf("vák" to 9f)))
    }

    /** Nejlepší začátek („f“) do konce nedojde, další („foo“) ano. */
    @Test fun `slovnicek vyzkousi vic zacatku slova`() {
        assertEquals("foodor", heard(listOf("foodora"), mapOf("▁f" to 9f, "▁fú" to 8f, "▁foo" to 5f), mapOf("dor" to 9f)))
    }

    /** „To Novák“: z nedokončeného „foo“ nesmí zbýt útržek, i když hned po něm jiné slovo ze slovníčku dokončené je. */
    @Test fun `po nedokoncenem slove nezbude utrzek`() {
        assertEquals("to novák", heard(listOf("foodora", "Novák"), mapOf("▁to" to 9f, "▁foo" to 7f), mapOf("▁no" to 9f), mapOf("vák" to 9f)))
    }

    /** „…volá? Novák“: tečku, otazník ani konec předchozího slova slovníček nesmí spolknout. */
    @Test fun `slovo ze slovnicku nesmaze, co zaznelo pred nim`() {
        assertEquals("to.vák", heard(listOf("Novák"), mapOf("▁to" to 9f), mapOf("." to 9f, "▁no" to 6f), mapOf("vák" to 9f)))
        assertEquals("toavák", heard(listOf("Novák"), mapOf("▁to" to 9f), mapOf("a" to 9f, "▁no" to 4f), mapOf("vák" to 9f)))
    }

    /** V hovoru s Tomášem se „to máš“ nesmí změnit v „Tomáš“. */
    @Test fun `dve slova se ve jmeno nespoji`() {
        val said = arrayOf(mapOf("▁to" to 9f), mapOf("▁máš" to 9f, "máš" to 8f))
        assertEquals("to máš", heard(listOf("Tomáš"), *said))
        assertEquals("tomáš", heard(listOf("Tomáš"), mapOf("▁to" to 9f), mapOf("máš" to 9f, "▁máš" to 8f)))
    }

    @Test fun `interpunkce uvnitr slova ze slovnicku zustane`() {
        assertEquals("to.", heard(listOf("Tomáš"), mapOf("▁to" to 9f), mapOf("." to 9f, "máš" to 4f)))
    }

    /** Každý kousek zní jen o trochu hůř, dohromady ale jde o jiné slovo. */
    @Test fun `mnoho malych neshod uz neni podobne slovo`() {
        assertEquals("fúau", heard(listOf("foodora"), mapOf("▁f" to 9f), mapOf("ú" to 9f, "oo" to 4f), mapOf("a" to 9f, "dor" to 4f), mapOf("u" to 9f)))
    }

    @Test fun `slovnicek zna i rozlozenou diakritiku a z T-Mobile nedela mobil`() {
        val novak = arrayOf(mapOf("▁to" to 9f, "▁no" to 7f), mapOf("vák" to 9f))
        assertEquals("novák", heard(listOf("Nova\u0301k"), *novak))
        assertEquals("tomobil", heard(listOf("T-Mobile"), mapOf("▁to" to 9f, "▁mobil" to 6f), mapOf("mobil" to 9f)))
    }

    /** Do ticha se slovo nevloží, ani když ho model zvažuje. */
    @Test fun `slovnicek do ticha nic nevlozi`() {
        assertEquals("", heard(listOf("Novák"), mapOf("<blk>" to 9f, "▁no" to 8f), mapOf("<blk>" to 9f, "vák" to 8f)))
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
            memory = { plenty }, keepFree = GB,
        )
        val out = transcriber.transcribe(File("a.m4a"), model)
        assertEquals(listOf("Dobrý den.", "Tady Jan."), out.map(TranscribedPhrase::text))
        assertTrue(out.all { it.speaker == null })
        assertTrue("začátek ${out[0].startMs}", out[0].startMs in 2_600L..3_000L)
        assertEquals(1, lengths.size)
        assertTrue(engineClosed && source.closed)
    }

    @Test fun `ticho model ani nenacte`() = runBlocking {
        val transcriber = LocalTranscriber(tmp.root, engine = { error("model se nemá načíst") }, decode = { _, _ -> FakeSource(tone(5.0, 99.0, 99.0)) }, memory = { plenty }, keepFree = GB)
        assertTrue(transcriber.transcribe(File("a.m4a"), model).isEmpty())
    }

    /** Přepis přerušený pádem aplikace nechal dočasný zvuk (asi 115 MB na hodinu); další přepis ho uklidí. */
    @Test fun `zbytek po spadlem prepisu se uklidi`() = runBlocking {
        val temp = tmp.newFolder("tmp")
        val leftover = File(temp, "prepis123.pcm").apply { writeText("x") }
        val other = File(temp, "jiny.txt").apply { writeText("x") }
        LocalTranscriber(temp, engine = { error("model se nemá načíst") }, decode = { _, _ -> FakeSource(tone(5.0, 99.0, 99.0)) }, memory = { plenty }, keepFree = GB)
            .transcribe(File("a.m4a"), model)
        assertFalse(leftover.exists())
        assertTrue(other.exists())
    }

    /** Nahrávku se nepovedlo převést: rozpracovaný dočasný soubor nezůstane. */
    @Test fun `nepovedeny prevod nenecha docasny soubor`() = runBlocking {
        val temp = tmp.newFolder("tmp")
        val transcriber = LocalTranscriber(temp, engine = { error("model se nemá načíst") }, decode = { _, file -> file.writeText("půl"); throw java.io.IOException("vadná nahrávka") }, memory = { plenty }, keepFree = GB)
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
    private fun transcriber(memory: () -> PhoneMemory, seconds: Double = 60.0, onOpen: () -> Unit = {}, onClose: () -> Unit = {}, onChunk: () -> Unit = {}, checkpoints: (File) -> SpeechCheckpoints? = { null }, keepFree: Long = GB) =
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
            memory = memory, keepFree = keepFree, checkpoints = checkpoints,
        )

    @Test fun `s malo volnou pameti se model ani nenacte`() = runBlocking {
        val transcriber = transcriber({ PhoneMemory(free = 900_000_000, own = 0) }, onOpen = { error("model se nemá načíst") })
        try {
            transcriber.transcribe(File("a.m4a"), model)
            fail()
        } catch (e: ServiceException.Temporary) {
            assertEquals("Při posledním pokusu bylo volné paměti 0,9 GB, Parakeet Ultra začne od 1,0 GB", e.message)
        }
    }

    /** Systém při načítání modelu odloží nepoužívané aplikace, místo na celý model předem volné být nemusí. */
    @Test fun `prepis zacne, i kdyz na cely model volna pamet nestaci`() = runBlocking {
        assertTrue(transcriber({ PhoneMemory(free = 1_100_000_000, own = 0) }).transcribe(File("a.m4a"), model).isNotEmpty())
    }

    @Test fun `o hranici pameti rozhoduje nastaveni`() = runBlocking {
        val low = { PhoneMemory(free = 600_000_000, own = 0) }
        assertTrue(transcriber(low, keepFree = GB / 2).transcribe(File("a.m4a"), model).isNotEmpty())
        try {
            transcriber({ PhoneMemory(free = 1_400_000_000, own = 0) }, keepFree = GB * 3 / 2).transcribe(File("a.m4a"), model)
            fail()
        } catch (e: ServiceException.Temporary) {
            assertEquals("Při posledním pokusu bylo volné paměti 1,4 GB, Parakeet Ultra začne od 1,5 GB", e.message)
        }
    }

    /** Whisper v telefonu s málo pamětí nikdo nezkoušel; marně by ho načítal pořád dokola. */
    @Test fun `whisper dal ceka na pamet pro cely model`() {
        val whisper = LocalModels.all.first { it.family == ModelFamily.WHISPER || it.family == ModelFamily.WHISPER_CPP }
        assertThrows(ServiceException.Temporary::class.java) { PhoneMemory(free = whisper.ramBytes + GB - 1, own = 0).requireFor(whisper, GB) }
        PhoneMemory(free = whisper.ramBytes + GB, own = 0).requireFor(whisper, GB)
    }

    @Test fun `shrnuti zacne, i kdyz na cely model volna pamet nestaci`() {
        val gemma = LocalModels.byId("gemma-4-e2b")!!
        assertThrows(ServiceException.Temporary::class.java) { PhoneMemory(free = GB - 1, own = 0).requireFor(gemma, GB) }
        PhoneMemory(free = GB, own = 0).requireFor(gemma, GB)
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
            memory = { PhoneMemory(free = 900_000_000, own = 0) }, keepFree = GB,
        )
        try {
            transcriber.transcribe(File("a.m4a"), model)
            fail()
        } catch (e: ServiceException.Temporary) {
            assertTrue(e.message!!.startsWith("Při posledním pokusu bylo volné paměti 0,9 GB"))
        }
    }

    @Test fun `kdyz pamet dochazi, prepis skonci a model uvolni`() = runBlocking {
        val free = AtomicLong(4_000_000_000)
        var chunks = 0
        var closed = false
        val transcriber = transcriber(
            { PhoneMemory(free.get(), own = 0) }, seconds = 200.0, onClose = { closed = true },
            onChunk = { chunks++; free.set(900_000_000); Thread.sleep(700) },
        )
        try {
            transcriber.transcribe(File("a.m4a"), model)
            fail()
        } catch (e: ServiceException.Temporary) {
            assertEquals("V telefonu docházela paměť (zbývalo 0,9 GB), zpracování se zastavilo", e.message)
        }
        assertTrue("úseků $chunks", chunks < 3)
        assertTrue(closed)
        assertEquals(false, transcriber.run.value!!.running)
    }

    /** Přepis přerušený hovorem nebo systémem nezačíná znovu a cizí průběh nikdy nepoužije. */
    @Test fun `preruseny prepis navaze na hotove useky`() = runBlocking {
        val root = tmp.newFolder("progress")
        fun saved(speech: String = "cs", of: LocalModel = model, words: List<String> = emptyList()) = { audio: File -> SpeechCheckpoints(root, of, speech, words, audio) }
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
        assertNull(saved(words = listOf("Foodora"))(File("a.m4a")).read(chunk))
        assertNull(saved(of = LocalModels.transcripts.last())(File("a.m4a")).read(chunk))
        val whisper = LocalModels.all.first { it.family == ModelFamily.WHISPER }
        saved(of = whisper)(File("a.m4a")).save(chunk, whole)
        assertEquals("slovníček Whisper nevyužije, nový pojem jeho práci nezahodí", whole, saved(of = whisper, words = listOf("Foodora"))(File("a.m4a")).read(chunk))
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
        val gemma = LocalModels.byId("gemma-4-e4b")!!
        assertNull("telefon s 8 GB", modelProblem(gemma, 50_000_000_000, 7_400_000_000))
        assertEquals("Telefon má na tento model málo paměti", modelProblem(gemma, 50_000_000_000, 5_700_000_000))
        assertEquals("telefon se 4 GB", "Telefon má na tento model málo paměti", modelProblem(LocalModels.byId("gemma-4-e2b")!!, 50_000_000_000, 3_800_000_000))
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
