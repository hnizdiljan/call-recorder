package cz.hnizdil.callrecorder.local

import cz.hnizdil.callrecorder.processing.ServiceException
import cz.hnizdil.callrecorder.processing.TranscribedPhrase
import cz.hnizdil.callrecorder.processing.Transcriber
import cz.hnizdil.callrecorder.settings.AzureSettings
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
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
) : Transcriber {
    override suspend fun transcribe(audio: File, azure: AzureSettings, phrases: List<String>): List<TranscribedPhrase> =
        withContext(Dispatchers.IO) {
            val model = LocalModels.byId(azure.localModel)?.takeIf(store::isReady)
                ?: throw ServiceException.Rejected("Model pro přepis v telefonu není stažený")
            try {
                tempDir.mkdirs()
                decode(audio, File.createTempFile("prepis", ".pcm", tempDir)).use { source ->
                    val chunks = SpeechChunks.split(source.frameDb())
                    if (chunks.isEmpty()) return@withContext emptyList()
                    engine(model).use { e ->
                        chunks.flatMap { chunk ->
                            coroutineContext.ensureActive()
                            val samples = SpeechChunks.prepare(source.read(chunk))
                            val text = withContext(Dispatchers.Default) { e.transcribe(samples) }
                            Sentences.split(text, chunk.start / MS, (chunk.end - chunk.start) / MS)
                        }
                    }
                }
            } catch (e: OutOfMemoryError) {
                throw ServiceException.Rejected("Na přepis v telefonu nestačí paměť, zkuste menší model")
            }
        }

    private companion object {
        const val MS = SpeechChunks.RATE / 1000
    }
}

/** Zvuk pro přepis: hlasitost rámců a čtení úseků. */
interface SpeechSource : java.io.Closeable {
    fun frameDb(): DoubleArray
    fun read(chunk: Chunk): FloatArray
}

/** Rozdělí text úseku na věty; časy odhadne podle délky textu (model časy slov nevrací). */
object Sentences {
    private val END = Regex("""(?<=[.?!…])\s+""")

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
