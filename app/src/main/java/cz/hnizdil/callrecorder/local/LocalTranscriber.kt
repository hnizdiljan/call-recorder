package cz.hnizdil.callrecorder.local

import cz.hnizdil.callrecorder.i18n.Texts
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.processing.ServiceException
import cz.hnizdil.callrecorder.processing.SpokenWord
import cz.hnizdil.callrecorder.processing.TranscribedPhrase
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/** Přepis staženým modelem. Model se načte jen na dobu přepisu jedné nahrávky, pak paměť zase uvolní. */
class LocalTranscriber(
    private val tempDir: File,
    private val engine: () -> SpeechEngine,
    private val decode: (File, File) -> SpeechSource = { audio, temp -> PcmFile.decode(audio, temp) },
    private val memory: () -> PhoneMemory = PhoneMemory::read,
    private val keepFree: Long,
    /** Průběh předchozí strany téhož hovoru; krajní hodnoty paměti platí pro celý hovor. */
    previous: LocalRun? = null,
    private val checkpoints: (File) -> SpeechCheckpoints? = { null },
    /** Docházející paměť; na konec rozpočítaného úseku se nečeká. */
    private val onLowMemory: (ServiceException) -> Unit = {},
) {
    private val _run = MutableStateFlow(previous)
    val run: StateFlow<LocalRun?> = _run

    suspend fun transcribe(audio: File, model: LocalModel): List<TranscribedPhrase> = withContext(Dispatchers.IO) {
        // Nestačí-li paměť, přepis se odloží; nahrávka se kvůli tomu zbytečně nepřevádí.
        memory().requireFor(model, keepFree)
        tempDir.mkdirs()
        // Pád uprostřed přepisu nechá dočasný zvuk; běží vždy jen jeden přepis, ostatní jsou zbytky.
        tempDir.listFiles { f -> f.name.startsWith(TEMP) && f.name.endsWith(".pcm") }?.forEach { it.delete() }
        val temp = File.createTempFile(TEMP, ".pcm", tempDir)
        val decoded = try {
            decode(audio, temp)
        } catch (e: Throwable) {
            temp.delete()
            throw when {
                e !is Exception || e is CancellationException || e is ServiceException -> e
                tempDir.usableSpace < SPARE_BYTES -> ServiceException.Rejected(tr("Na převod nahrávky není v telefonu dost místa"))
                // Hovor může mít ještě původní zvuk, který přečíst půjde.
                else -> ServiceException.BadAudio(tr("Nahrávka nejde přečíst"))
            }
        }
        decoded.use { source ->
            val chunks = SpeechChunks.split(source.frameDb())
            val saved = checkpoints(audio)
            if (chunks.isEmpty()) emptyList() else watched(audio, model, chunks.size) { onChunk ->
                // Když je všechno hotové z přerušeného běhu, model se vůbec nenačte.
                val loaded = lazy(engine)
                try {
                    chunks.flatMapIndexed { i, chunk ->
                        currentCoroutineContext().ensureActive()
                        onChunk(i + 1)
                        saved?.read(chunk) ?: Sentences.split(
                            loaded.value.transcribe(SpeechChunks.prepare(source.read(chunk))), chunk.start / MS, (chunk.end - chunk.start) / MS,
                        ).also { saved?.save(chunk, it) }
                    }
                } finally {
                    if (loaded.isInitialized()) loaded.value.close()
                }
            }
        }
    }

    /** Hlásí průběh přepisu a hlídá při něm paměť. */
    private suspend fun <T> watched(audio: File, model: LocalModel, chunks: Int, block: suspend (onChunk: (Int) -> Unit) -> T): T {
        val before = memory().requireFor(model, keepFree)
        val (recording, side) = sideOf(audio)
        val previous = _run.value?.takeIf { it.recording == recording }
        val startFree = shown(before.free)
        _run.value = LocalRun(
            recording, side, 0, chunks, running = true, startFree, minOf(startFree, previous?.lowestFree ?: startFree),
            used = 0, mostUsed = previous?.mostUsed ?: 0,
        )
        try {
            return whileMemoryLasts(memory, keepFree, onMemory = { now ->
                // Zaokrouhleno na zobrazenou desetinu GB: stejný stav se nehlásí a obrazovka se nepřekresluje.
                val used = shown((now.own - before.own).coerceAtLeast(0))
                val free = shown(now.free)
                _run.update { it?.copy(free = free, lowestFree = minOf(it.lowestFree, free), used = used, mostUsed = maxOf(it.mostUsed, used)) }
            }, onLow = onLowMemory) {
                block { chunk -> _run.update { it?.copy(chunk = chunk) } }
            }
        } finally {
            _run.update { it?.copy(running = false) }
        }
    }

    companion object {
        private const val SPARE_BYTES = 20_000_000L
        private const val TEMP = "prepis"
        private const val MS = SpeechChunks.RATE / 1000

        /** Strany přímého záznamu leží vedle nahrávky, viz CallStorage.sidesFor. */
        internal fun sideOf(audio: File): Pair<String, String?> {
            val name = audio.nameWithoutExtension
            return when {
                name.endsWith(".me") -> name.removeSuffix(".me") to tr("Vaše strana")
                name.endsWith(".other") -> name.removeSuffix(".other") to tr("Druhá strana")
                else -> name to null
            }
        }
    }
}

/** Na desetiny GB, jak je ukazuje [gigabytes]. */
internal fun shown(bytes: Long): Long = (bytes + 50_000_000) / 100_000_000 * 100_000_000

/** Desetinné gigabajty: „2,1 GB“. */
fun gigabytes(bytes: Long): String = String.format(Texts.language.locale, "%.1f GB", bytes / 1e9)

/** Zvuk pro přepis: hlasitost rámců a čtení úseků. */
interface SpeechSource : java.io.Closeable {
    fun frameDb(): DoubleArray
    fun read(chunk: Chunk): FloatArray
}

/** Rozdělí text úseku na věty; časy vezme ze slov, a když je model nezná, odhadne je podle délky textu. */
object Sentences {
    private val END = Regex("""(?<=[.?!…])\s+""")

    fun split(spoken: Spoken, startMs: Int, durationMs: Int): List<TranscribedPhrase> {
        // Úsek dostal před sebe kus ticha, viz SpeechChunks.prepare.
        val shift = startMs - SpeechChunks.LEAD_MS
        if (spoken.sentences.isNotEmpty()) {
            val end = startMs.toLong() + durationMs
            return spoken.sentences.map {
                val from = (it.startMs + shift).coerceIn(startMs.toLong(), end - 1)
                TranscribedPhrase(null, from, ((it.endMs + shift).coerceAtMost(end) - from).coerceAtLeast(1), it.text)
            }
        }
        if (spoken.words.isEmpty()) return split(spoken.text, startMs, durationMs)
        val words = spoken.words.map { it.copy(startMs = (it.startMs + shift).coerceAtLeast(0), endMs = (it.endMs + shift).coerceAtLeast(0)) }
        val sentences = mutableListOf<MutableList<SpokenWord>>()
        for ((i, word) in words.withIndex()) if (i == 0 || words[i - 1].endsSentence) sentences += mutableListOf(word) else sentences.last() += word
        return sentences.map { s -> TranscribedPhrase(null, s.first().startMs, s.last().endMs - s.first().startMs, s.joinToString(" ") { it.text }, s) }
    }

    fun split(text: String, startMs: Int, durationMs: Int): List<TranscribedPhrase> {
        val parts = text.trim().split(END).map { it.trim() }.filter { it.isNotEmpty() }
        val total = parts.sumOf { it.length }.coerceAtLeast(1)
        var at = 0
        return parts.map { part ->
            val begin = startMs + (durationMs.toLong() * at / total)
            at += part.length
            val end = startMs + (durationMs.toLong() * at / total)
            TranscribedPhrase(null, begin, end - begin, part)
        }
    }
}
