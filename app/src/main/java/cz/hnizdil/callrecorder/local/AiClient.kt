package cz.hnizdil.callrecorder.local

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.RemoteException
import cz.hnizdil.callrecorder.processing.ServiceException
import cz.hnizdil.callrecorder.processing.Summarizer
import cz.hnizdil.callrecorder.processing.Transcriber
import java.io.File
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/** Hovor, na kterém úloha pracuje; podle něj se ukládá a maže rozpracovaný výsledek. */
class AiCall(val id: Long) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<AiCall>
}

/**
 * Přepis a shrnutí modelem v telefonu. Výpočet běží v procesu [AiService], vždy jen jeden: dva načtené modely by zabraly
 * dvojnásobek paměti. Během telefonování se zastaví a po hovoru naváže na hotové úseky.
 */
class AiClient(private val context: Context) {
    private val oneModel = Mutex()
    private val _run = MutableStateFlow<LocalRun?>(null)
    /** Probíhající nebo poslední přepis; null, dokud od startu aplikace žádný nebyl. */
    val run: StateFlow<LocalRun?> = _run

    val transcriber = Transcriber { audio, settings, _ ->
        try {
            Json.decodeFromString(
                invoke { AiInput(callId(), settings.localModel, audio.path, settings.whisperAutoLanguage, previous = _run.value) },
            )
        } finally {
            _run.update { it?.copy(running = false) }
        }
    }

    val summarizer = Summarizer { request, settings ->
        Json.decodeFromString(invoke { AiInput(callId(), settings.summaryModel, request = request) })
    }

    private suspend fun callId() = requireNotNull(currentCoroutineContext()[AiCall]).id

    private suspend fun invoke(input: suspend () -> AiInput): String = withContext(Dispatchers.IO) {
        oneModel.withLock {
            callActive.first { !it }
            val token = UUID.randomUUID().toString()
            val dir = context.aiTransfer(token)
            // Běží vždy jen jeden výpočet; co tu je, zůstalo po pádu.
            dir.parentFile?.listFiles()?.forEach { it.deleteRecursively() }
            check(dir.mkdirs())
            try {
                File(dir, "input").writeText(Json.encodeToString(input()))
                while (!runUntilCall(token)) callActive.first { !it }
                File(dir, "output").readText()
            } finally {
                dir.deleteRecursively()
            }
        }
    }

    /** false = výpočet přerušil telefonní hovor. */
    private suspend fun runUntilCall(token: String): Boolean = coroutineScope {
        val result = CompletableDeferred<Unit>()
        val reply = object : IAiReply.Stub() {
            override fun progress(run: String) {
                if (!result.isCompleted) _run.value = Json.decodeFromString<LocalRun>(run)
            }

            override fun finished(error: String?, kind: String?) {
                if (error == null) result.complete(Unit)
                else result.completeExceptionally((Failure.entries.firstOrNull { it.name == kind } ?: Failure.REJECTED).toException(error))
            }
        }
        val connection = object : ServiceConnection {
            @Volatile var remote: IAiService? = null

            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                if (result.isCompleted) return
                remote = IAiService.Stub.asInterface(binder)
                try { remote?.execute(token, reply) } catch (_: RemoteException) { interrupted() }
            }

            override fun onServiceDisconnected(name: ComponentName) = interrupted()
            override fun onBindingDied(name: ComponentName) = interrupted()
            override fun onNullBinding(name: ComponentName) = interrupted()

            private fun interrupted() {
                result.completeExceptionally(ServiceException.Temporary("Systém zpracování v telefonu přerušil"))
            }
        }
        if (!context.bindService(Intent(context, AiService::class.java), connection, Context.BIND_AUTO_CREATE)) {
            context.unbindService(connection)
            throw ServiceException.Temporary("Zpracování v telefonu nejde spustit")
        }
        val call = async { callActive.first { it } }
        try {
            select {
                result.onAwait { true }
                call.onAwait { false }
            }
        } finally {
            call.cancel()
            if (!result.isCompleted) {
                result.cancel()
                runCatching { connection.remote?.cancel(token) }
            }
            context.unbindService(connection)
        }
    }

    companion object {
        /** Právě se telefonuje. Výpočet by bral výkon nahrávání, proto počká. */
        val callActive = MutableStateFlow(false)
    }
}
