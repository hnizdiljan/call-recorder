package cz.hnizdil.callrecorder.local

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.RemoteException
import cz.hnizdil.callrecorder.processing.*
import java.io.File
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json

internal class AiCall(val id: Long) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<AiCall>
}

internal class AiClient(private val context: Context) {
    companion object {
        val callActive = MutableStateFlow(false)
        private val serial = Mutex()
    }

    private suspend fun id() = requireNotNull(currentCoroutineContext()[AiCall]).id

    val transcriber = Transcriber { file, settings, words ->
        Json.decodeFromString<List<TranscribedPhrase>>(invoke(
            AiInput(id(), settings.transcriptModel, file.path, settings.whisperAutoLanguage, words),
        ))
    }
    val summarizer = Summarizer { request, settings ->
        Json.decodeFromString<CallSummary>(invoke(AiInput(id(), settings.summaryModel,
            direction = request.direction, otherParty = request.otherParty, userName = request.userName,
            date = request.startedAt.toString(), phrases = request.phrases, done = request.doneTasks,
            onlyUser = request.onlyUser)))
    }

    private suspend fun invoke(input: AiInput) = withContext(Dispatchers.IO) {
        serial.withLock {
            // Zabrání smazání modelu během práce v druhém procesu.
            input.model.download.withLock {
                callActive.first { !it }
                val token = UUID.randomUUID().toString()
                val dir = context.aiTransfer(token)
                dir.parentFile?.listFiles()?.forEach { it.deleteRecursively() }
                check(dir.mkdirs())
                try {
                    File(dir, "input").writeText(Json.encodeToString(input))
                    while (!runUntilCall(token)) callActive.first { !it }
                    File(dir, "output").readText()
                } finally {
                    dir.deleteRecursively()
                }
            }
        }
    }

    private suspend fun runUntilCall(token: String): Boolean = coroutineScope {
        val result = CompletableDeferred<Unit>()
        val connection = object : ServiceConnection {
            @Volatile var remote: IAiService? = null
            val reply = object : IAiReply.Stub() {
                override fun finished(error: String?, retryable: Boolean) {
                    if (error == null) result.complete(Unit)
                    else result.completeExceptionally(if (retryable) ServiceException.Temporary(error) else ServiceException.Rejected(error))
                }
            }

            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                if (result.isCompleted) return
                remote = IAiService.Stub.asInterface(binder)
                try { remote?.execute(token, reply) } catch (_: RemoteException) { disconnected() }
            }
            fun disconnected() {
                result.completeExceptionally(ServiceException.Temporary("Místní zpracování bylo přerušeno"))
            }
            override fun onServiceDisconnected(name: ComponentName) = disconnected()
            override fun onBindingDied(name: ComponentName) = disconnected()
            override fun onNullBinding(name: ComponentName) = disconnected()
        }
        if (!context.bindService(Intent(context, AiService::class.java), connection, Context.BIND_AUTO_CREATE)) {
            throw ServiceException.Temporary("Službu pro místní zpracování nelze spustit")
        }
        val incoming = async { callActive.first { it } }
        try {
            select {
                incoming.onAwait { false }
                result.onAwait { true }
            }
        } finally {
            incoming.cancel()
            if (!result.isCompleted) {
                result.cancel()
                runCatching { connection.remote?.cancel(token) }
            }
            context.unbindService(connection)
        }
    }
}
