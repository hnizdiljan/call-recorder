package cz.hnizdil.callrecorder.local

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Process
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.processing.ServiceException
import cz.hnizdil.callrecorder.processing.SummaryRequest
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Zadání pro model. Přes Binder jde jen jeho označení, protože přepis dlouhého hovoru může překročit limit zprávy.
 * Klíče ke službám se do procesu s modelem neposílají.
 */
@Serializable
internal data class AiInput(
    val callId: Long,
    val model: String,
    /** Kolik bajtů paměti má zůstat volných ostatním aplikacím. */
    val keepFree: Long,
    /** Nahrávka k přepisu; null = shrnuje se [request]. */
    val audio: String? = null,
    /** Jazyk hovoru pro Whisper, třeba „cs“; [AUTO_LANGUAGE] = pozná ho model. Parakeet ho pozná vždy. */
    val speech: String = "cs",
    /** Jména a pojmy, kterým má přepis dát přednost; Whisper je nevyužije. */
    val vocabulary: List<String> = emptyList(),
    val previous: LocalRun? = null,
    val request: SummaryRequest? = null,
    /** Místo shrnutí zjistit, kdo je na druhé straně. */
    val contact: Boolean = false,
) {
    /** Jiný přepis nebo model = jiný průběh shrnutí; na hranici paměti výsledek nezávisí. */
    fun progressKey(): String = MessageDigest.getInstance("SHA-256").digest(Json.encodeToString(copy(keepFree = 0)).toByteArray()).toHexString()
}

internal const val AUTO_LANGUAGE = "auto"

/** Jaká chyba se má v hlavním procesu vyhodit. */
internal enum class Failure {
    TEMPORARY, BAD_AUDIO, REJECTED;

    fun toException(message: String): ServiceException = when (this) {
        TEMPORARY -> ServiceException.Temporary(message)
        BAD_AUDIO -> ServiceException.BadAudio(message)
        REJECTED -> ServiceException.Rejected(message)
    }

    companion object {
        fun of(e: Throwable) = when (e) {
            is ServiceException.Temporary -> TEMPORARY
            is ServiceException.BadAudio -> BAD_AUDIO
            else -> REJECTED
        }
    }
}

/** Zadání a výsledky mezi procesy; každé jen po dobu výpočtu. */
internal fun Context.aiTransfers() = File(noBackupFilesDir, "ai-transfer")

internal fun Context.aiTransfer(token: String) = File(aiTransfers(), "${UUID.fromString(token)}")

/** Zvuk převedený pro model, jen po dobu přepisu. */
internal fun Context.aiSound() = File(cacheDir, "prepis")

/** Rozpracované přepisy a shrnutí podle hovoru; mažou se s ním a po uložení výsledku. Nezálohují se. */
fun aiProgress(context: Context) = File(context.noBackupFilesDir, "ai-progress")

/**
 * Počítá modely v samostatném procesu `:ai`. Když model spadne nebo mu systém vezme paměť, nahrávání hovorů běží dál.
 */
class AiService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val current = AtomicReference<String?>()

    private val binder = object : IAiService.Stub() {
        override fun execute(token: String, reply: IAiReply) {
            if (!current.compareAndSet(null, token)) return reply.finished(tr("Model právě pracuje na jiném hovoru"), Failure.TEMPORARY.name)
            scope.launch {
                val failure = runCatching { process(aiTransfer(token), reply) }.exceptionOrNull()
                current.compareAndSet(token, null)
                val message = when (failure) {
                    null -> null
                    is ServiceException -> failure.message
                    is LinkageError -> tr("Telefon tento model nepodporuje, zkuste jiný")
                    is OutOfMemoryError -> tr("Na zpracování v telefonu nestačí paměť, zkuste menší model")
                    // Podrobnosti by mohly obsahovat části hovoru, stačí druh chyby.
                    else -> tr("Zpracování v telefonu selhalo ({0})", failure.javaClass.simpleName)
                }
                runCatching { reply.finished(message, failure?.let { Failure.of(it).name }) }
            }
        }

        /** Rozběhnutý výpočet v nativní knihovně zrušení korutiny nevnímá, proto skončí celý proces. */
        override fun cancel(token: String) {
            if (current.get() == token) stopInference()
        }
    }

    private suspend fun process(dir: File, reply: IAiReply) {
        val raw = File(dir, "input").readBytes()
        val input = Json.decodeFromString<AiInput>(raw.decodeToString())
        val store = ModelStore(File(noBackupFilesDir, "models"), NativeRuntime::of)
        val model = LocalModels.byId(input.model)?.takeIf(store::isReady) ?: throw ServiceException.Rejected(tr("Model není stažený"))
        store.loadRuntime(model)
        val progress = File(aiProgress(this), "${input.callId}")
        // Nativní výpočet zrušení nevnímá a paměť by dál ubývala; uvolní ji jen konec procesu.
        val onLowMemory = { e: ServiceException ->
            runCatching { reply.finished(e.message, Failure.TEMPORARY.name) }
            stopInference()
        }
        val output = if (input.audio != null) {
            val transcriber = LocalTranscriber(
                aiSound(), { engine(store, model, input.speech, input.vocabulary) },
                keepFree = input.keepFree, previous = input.previous,
                onLowMemory = onLowMemory,
                checkpoints = { audio -> SpeechCheckpoints(File(progress, TRANSCRIPT), model, input.speech, input.vocabulary, audio) },
            )
            val watch = scope.launch { transcriber.run.filterNotNull().collect { reply.progress(Json.encodeToString(it)) } }
            try {
                Json.encodeToString(transcriber.transcribe(File(input.audio), model))
            } finally {
                watch.cancel()
            }
        } else {
            val request = requireNotNull(input.request)
            val gemma = GemmaSummarizer(store, model, input.keepFree, onLowMemory)
            if (input.contact) {
                Json.encodeToString(gemma.findContact(request))
            } else {
                Json.encodeToString(gemma.summarize(request, File(progress, "$SUMMARY/${input.progressKey()}")))
            }
        }
        File(dir, "output").writeText(output)
    }

    private fun engine(store: ModelStore, model: LocalModel, speech: String, vocabulary: List<String>): SpeechEngine {
        // Čtyři vlákna stačí; víc by na malých jádrech jen zahřívalo telefon.
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
        val assets = AssetReader { name -> assets.open("asr/$name").use { it.readBytes() } }
        return when (model.family) {
            ModelFamily.PARAKEET -> ParakeetEngine(store.dir(model), assets, threads, vocabulary)
            ModelFamily.WHISPER -> WhisperEngine(store.dir(model), assets, threads, speech)
            ModelFamily.WHISPER_CPP -> Whisper(store.file(model, model.files.single().name), if (model.multilingual) speech else "cs", !model.multilingual)
            ModelFamily.GEMMA -> throw ServiceException.Rejected(tr("Tento model neumí přepisovat"))
        }
    }

    override fun onBind(intent: Intent) = binder

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
        if (current.get() != null) stopInference()
    }

    private fun stopInference() {
        if (android.app.Application.getProcessName() == "$packageName$PROCESS") Process.killProcess(Process.myPid())
    }

    companion object {
        const val PROCESS = ":ai"
        const val TRANSCRIPT = "transcript"
        const val SUMMARY = "summary"
    }
}
