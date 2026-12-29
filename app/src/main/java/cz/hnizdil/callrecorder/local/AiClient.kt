package cz.hnizdil.callrecorder.local

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.RemoteException
import cz.hnizdil.callrecorder.data.ContactDetails
import cz.hnizdil.callrecorder.i18n.Texts
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.processing.CallSummary
import cz.hnizdil.callrecorder.processing.ServiceException
import cz.hnizdil.callrecorder.processing.Summarizer
import cz.hnizdil.callrecorder.processing.SummaryRequest
import cz.hnizdil.callrecorder.processing.Transcriber
import cz.hnizdil.callrecorder.settings.AzureSettings
import java.io.File
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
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
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json

/** Hovor, na kterém úloha pracuje; podle něj se ukládá a maže rozpracovaný výsledek. */
class AiCall(val id: Long) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<AiCall>
}

/**
 * Přepis a shrnutí modelem v telefonu. Výpočet běží v procesu [AiService], vždy jen jeden: dva načtené modely by zabraly
 * dvojnásobek paměti. Během telefonování se zastaví a po hovoru naváže na hotové úseky.
 */
class AiClient(
    private val context: Context,
    /** Smazaný hovor po sobě nesmí nechat rozpracovaný text. */
    private val exists: suspend (Long) -> Boolean = { true },
) {
    private val oneModel = Mutex()
    private val _run = MutableStateFlow<LocalRun?>(null)
    /** Probíhající nebo poslední přepis; null, dokud od startu aplikace žádný nebyl. */
    val run: StateFlow<LocalRun?> = _run

    val transcriber = Transcriber { audio, settings, vocabulary ->
        try {
            Json.decodeFromString(
                invoke { AiInput(callId(), settings.localModel, settings.keepFreeBytes, audio.path, settings.speechLanguage(Texts.output.language), vocabulary, previous = _run.value) },
            )
        } finally {
            _run.update { it?.copy(running = false) }
        }
    }

    val summarizer = object : Summarizer {
        override suspend fun summarize(request: SummaryRequest, azure: AzureSettings): CallSummary =
            Json.decodeFromString(invoke { AiInput(callId(), azure.summaryModel, azure.keepFreeBytes, request = request) })

        override suspend fun findContact(request: SummaryRequest, azure: AzureSettings): ContactDetails =
            Json.decodeFromString(invoke { AiInput(callId(), azure.summaryModel, azure.keepFreeBytes, request = request, contact = true) })
    }

    /** Po pádu aplikace uprostřed výpočtu zůstane na disku zadání s přepisem a převedený zvuk. */
    suspend fun cleanUp() = withContext(Dispatchers.IO) {
        if (!oneModel.tryLock()) return@withContext
        try {
            context.aiTransfers().deleteRecursively()
            context.aiSound().deleteRecursively()
        } finally {
            oneModel.unlock()
        }
    }

    private suspend fun callId() = requireNotNull(currentCoroutineContext()[AiCall]).id

    private suspend fun invoke(input: suspend () -> AiInput): String = withContext(Dispatchers.IO) {
        oneModel.withLock {
            callActive.first { !it }
            val token = UUID.randomUUID().toString()
            val dir = context.aiTransfer(token)
            // Běží vždy jen jeden výpočet; co tu je, zůstalo po pádu.
            context.aiTransfers().deleteRecursively()
            check(dir.mkdirs())
            val task = input()
            try {
                File(dir, "input").writeText(Json.encodeToString(task))
                while (!runUntilCall(token)) callActive.first { !it }
                File(dir, "output").readText()
            } finally {
                dir.deleteRecursively()
                // Ukončený proces po sobě převedený zvuk neuklidí.
                context.aiSound().deleteRecursively()
                withContext(NonCancellable) {
                    if (!exists(task.callId)) File(aiProgress(context), "${task.callId}").deleteRecursively()
                }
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
        val gone = CompletableDeferred<Unit>()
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
                gone.complete(Unit)
                result.completeExceptionally(ServiceException.Temporary(tr("Systém zpracování v telefonu přerušil")))
            }
        }
        if (!context.bindService(Intent(context, AiService::class.java), connection, Context.BIND_AUTO_CREATE)) {
            context.unbindService(connection)
            throw ServiceException.Temporary(tr("Zpracování v telefonu nejde spustit"))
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
                val remote = connection.remote
                // Proces s modelem skončí; dokud neskončí, zapisoval by dál a další výpočet by se připojil k umírajícímu.
                if (remote != null && runCatching { remote.cancel(token) }.isSuccess) {
                    withContext(NonCancellable) { withTimeoutOrNull(STOP_WAIT_MS) { gone.await() } }
                }
            }
            context.unbindService(connection)
        }
    }

    companion object {
        private const val STOP_WAIT_MS = 3_000L

        /** Právě se telefonuje. Výpočet by bral výkon nahrávání, proto počká. */
        val callActive = MutableStateFlow(false)
    }
}
