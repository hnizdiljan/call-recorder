package cz.hnizdil.callrecorder.local

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Process
import cz.hnizdil.callrecorder.data.CallDirection
import cz.hnizdil.callrecorder.processing.*
import cz.hnizdil.callrecorder.settings.AzureSettings
import java.io.File
import java.security.MessageDigest
import java.time.ZonedDateTime
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// Přes Binder jde jen identifikátor. Přepis dlouhého hovoru může překročit limit transakce.
// Přenosový adresář ani kontrolní body se nezálohují. Do :ai neposíláme cloudové klíče.
@Serializable
internal data class AiInput(
    val callId: Long,
    val model: Model,
    val audio: String? = null,
    val autoLanguage: Boolean = false,
    val vocabulary: List<String> = emptyList(),
    val direction: CallDirection = CallDirection.UNKNOWN,
    val otherParty: String? = null,
    val userName: String = "",
    val date: String = "",
    val phrases: List<Pair<Boolean, String>> = emptyList(),
    val done: List<SummaryTask> = emptyList(),
    val onlyUser: Boolean = false,
)

internal fun Context.aiTransfer(token: String) = File(noBackupFilesDir, "ai-transfer/${UUID.fromString(token)}")
internal fun Context.aiProgress(id: Long) = File(noBackupFilesDir, "ai-progress/$id")

/** Pouze interní vázaná služba. Android ji spouští v samostatném procesu :ai. */
class AiService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val current = AtomicReference<String?>()

    private val binder = object : IAiService.Stub() {
        override fun execute(token: String, reply: IAiReply) {
            if (!current.compareAndSet(null, token)) {
                reply.finished("Model je právě používán", true)
                return
            }
            scope.launch {
                val failure = runCatching { process(aiTransfer(token)) }.exceptionOrNull()
                current.compareAndSet(token, null)
                val message = when (failure) {
                    null -> null
                    is ServiceException -> failure.message
                    else -> "Místní zpracování selhalo (${failure.javaClass.simpleName})"
                }
                runCatching { reply.finished(message, failure is ServiceException.Temporary) }
            }
        }

        override fun cancel(token: String) {
            // Nativní inference nemusí reagovat na zrušení korutiny. Zastavit smíme jen vlastní :ai.
            if (current.compareAndSet(token, "stopping")) stopInference()
        }
    }

    private suspend fun process(dir: File) {
        val raw = File(dir, "input").readBytes()
        val input = Json.decodeFromString<AiInput>(raw.decodeToString())
        val key = MessageDigest.getInstance("SHA-256").digest(raw).toHexString()
        val progress = File(aiProgress(input.callId), "${input.model.isTranscript}/$key").apply { mkdirs() }
        val output = if (input.model.isTranscript) {
            val settings = AzureSettings(transcriptModel = input.model, whisperAutoLanguage = input.autoLanguage)
            val phrases = localTranscriber(this, progress).transcribe(File(requireNotNull(input.audio)), settings, input.vocabulary)
            Json.encodeToString(phrases)
        } else {
            val request = SummaryRequest(input.direction, input.otherParty, input.userName,
                ZonedDateTime.parse(input.date), input.phrases, input.done, input.onlyUser)
            Json.encodeToString(localSummarizer(this, progress).summarize(request, AzureSettings(summaryModel = input.model)))
        }
        File(dir, "output").writeText(output)
    }

    override fun onBind(intent: Intent) = binder

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
        if (current.get() != null) stopInference()
    }

    private fun stopInference() {
        if (android.app.Application.getProcessName() == "$packageName:ai") Process.killProcess(Process.myPid())
    }
}
