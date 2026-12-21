package cz.hnizdil.callrecorder.local

import cz.hnizdil.callrecorder.processing.ServiceException
import cz.hnizdil.callrecorder.processing.SpokenWord
import cz.hnizdil.callrecorder.processing.TranscribedPhrase
import cz.hnizdil.callrecorder.processing.Transcriber
import cz.hnizdil.callrecorder.settings.AzureSettings
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Přepis staženým modelem přímo v telefonu. Nahrávka nikam neodchází.
 * Model se načte jen na dobu přepisu jednoho hovoru, pak paměť zase uvolní.
 */
class LocalTranscriber(
    private val store: ModelStore,
    private val tempDir: File,
    private val engine: (LocalModel) -> SpeechEngine,
    private val decode: (File, File) -> SpeechSource = { audio, temp -> PcmFile.decode(audio, temp) },
    private val memory: () -> PhoneMemory = PhoneMemory::read,
) : Transcriber {
    /** Strany přímého záznamu se posílají najednou; dva načtené modely by zabraly dvojnásobek paměti. */
    private val oneModel = Mutex()
    private val _run = MutableStateFlow<LocalRun?>(null)
    /** Probíhající nebo poslední přepis; null, dokud od startu aplikace žádný nebyl. */
    val run: StateFlow<LocalRun?> = _run

    override suspend fun transcribe(audio: File, azure: AzureSettings, phrases: List<String>): List<TranscribedPhrase> =
        withContext(Dispatchers.Default) {
            val model = LocalModels.byId(azure.localModel)?.takeIf(store::isReady)
                ?: throw ServiceException.Rejected("Model pro přepis v telefonu není stažený")
            oneModel.withLock {
                try {
                    // Nestačí-li paměť, přepis se odloží; nahrávka se kvůli tomu zbytečně nepřevádí.
                    freeMemory(model)
                    tempDir.mkdirs()
                    // Pád uprostřed přepisu nechá dočasný zvuk; běží vždy jen jeden přepis, ostatní jsou zbytky.
                    tempDir.listFiles { f -> f.name.startsWith(TEMP) && f.name.endsWith(".pcm") }?.forEach { it.delete() }
                    val temp = File.createTempFile(TEMP, ".pcm", tempDir)
                    val decoded = try {
                        decode(audio, temp)
                    } catch (e: Throwable) {
                        temp.delete()
                        throw e
                    }
                    decoded.use { source ->
                        val chunks = SpeechChunks.split(source.frameDb())
                        if (chunks.isEmpty()) emptyList() else watched(audio, model, chunks.size) { onChunk ->
                            engine(model).use { e ->
                                chunks.flatMapIndexed { i, chunk ->
                                    currentCoroutineContext().ensureActive()
                                    onChunk(i + 1)
                                    Sentences.split(e.transcribe(SpeechChunks.prepare(source.read(chunk))), chunk.start / MS, (chunk.end - chunk.start) / MS)
                                }
                            }
                        }
                    }
                } catch (e: OutOfMemoryError) {
                    throw ServiceException.Rejected("Na přepis v telefonu nestačí paměť, zkuste menší model")
                }
            }
        }

    /** Stav paměti, když na model stačí; jinak se přepis odloží na později. */
    private fun freeMemory(model: LocalModel): PhoneMemory {
        val now = memory()
        val needed = model.ramBytes + STOP_BELOW
        if (now.free < needed) {
            throw ServiceException.Temporary("Volné paměti je ${gigabytes(now.free)}, přepis v telefonu začne od ${gigabytes(needed)}")
        }
        return now
    }

    /**
     * Hlídá při přepisu paměť a hlásí průběh. Když jí v telefonu zbývá málo, systém ukončuje ostatní aplikace na pozadí,
     * včetně těch, na kterých uživateli záleží (budík, zdravotní a další). Přepis proto skončí dřív.
     */
    private suspend fun <T> watched(audio: File, model: LocalModel, chunks: Int, block: suspend (onChunk: (Int) -> Unit) -> T): T {
        val before = freeMemory(model)
        val (recording, side) = sideOf(audio)
        val previous = _run.value?.takeIf { it.recording == recording }
        val startFree = shown(before.free)
        _run.value = LocalRun(
            recording, side, 0, chunks, running = true, startFree, minOf(startFree, previous?.lowestFree ?: startFree),
            used = 0, mostUsed = previous?.mostUsed ?: 0,
        )
        try {
            return coroutineScope {
                val watch = launch {
                    while (true) {
                        val now = memory()
                        // Zaokrouhleno na zobrazenou desetinu GB: stejný stav se nehlásí a obrazovka se nepřekresluje.
                        val used = shown((now.own - before.own).coerceAtLeast(0))
                        val free = shown(now.free)
                        _run.update { it?.copy(free = free, lowestFree = minOf(it.lowestFree, free), used = used, mostUsed = maxOf(it.mostUsed, used)) }
                        if (now.free < STOP_BELOW) throw ServiceException.Temporary("V telefonu docházela paměť (zbývalo ${gigabytes(now.free)}), přepis se zastavil")
                        delay(WATCH_MS)
                    }
                }
                block { chunk -> _run.update { it?.copy(chunk = chunk) } }.also { watch.cancel() }
            }
        } finally {
            _run.update { it?.copy(running = false) }
        }
    }

    companion object {
        private const val TEMP = "prepis"
        private const val MS = SpeechChunks.RATE / 1000
        private const val WATCH_MS = 500L
        /** Kolik má vždy zbýt ostatním aplikacím. */
        private const val STOP_BELOW = 1_200_000_000L

        /** Strany přímého záznamu leží vedle nahrávky, viz CallStorage.sidesFor. */
        internal fun sideOf(audio: File): Pair<String, String?> {
            val name = audio.nameWithoutExtension
            return when {
                name.endsWith(".me") -> name.removeSuffix(".me") to "Vaše strana"
                name.endsWith(".other") -> name.removeSuffix(".other") to "Druhá strana"
                else -> name to null
            }
        }
    }
}

/** Desetinné gigabajty: „2,1 GB“. */
/** Na desetiny GB, jak je ukazuje [gigabytes]. */
internal fun shown(bytes: Long): Long = (bytes + 50_000_000) / 100_000_000 * 100_000_000

fun gigabytes(bytes: Long): String = String.format(Locale.forLanguageTag("cs"), "%.1f GB", bytes / 1e9)

/** Zvuk pro přepis: hlasitost rámců a čtení úseků. */
interface SpeechSource : java.io.Closeable {
    fun frameDb(): DoubleArray
    fun read(chunk: Chunk): FloatArray
}

/** Rozdělí text úseku na věty; časy vezme ze slov, a když je model nezná, odhadne je podle délky textu. */
object Sentences {
    private val END = Regex("""(?<=[.?!…])\s+""")

    fun split(spoken: Spoken, startMs: Int, durationMs: Int): List<TranscribedPhrase> {
        if (spoken.words.isEmpty()) return split(spoken.text, startMs, durationMs)
        // Úsek dostal před sebe kus ticha, viz SpeechChunks.prepare.
        val shift = startMs - SpeechChunks.LEAD_MS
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
