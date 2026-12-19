package cz.hnizdil.callrecorder.direct

import cz.hnizdil.callrecorder.settings.SecretCipher
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Spojení s posledním spuštěným pomocníkem, uložené šifrovaně. */
class DirectStore(private val file: File, private val cipher: SecretCipher) {
    private var cached: DirectEndpoint? = null

    /** Uživatel přímý záznam používá, i když zrovna neběží. */
    val isSetUp: Boolean get() = file.exists()

    @OptIn(ExperimentalStdlibApi::class)
    @Synchronized
    fun load(): DirectEndpoint? {
        cached?.let { return it }
        val text = try { cipher.decrypt(file.readText()) } catch (e: IOException) { null } ?: return null
        val port = text.substringBefore(':').toIntOrNull() ?: return null
        return DirectEndpoint(port, text.substringAfter(':').hexToByteArray()).also { cached = it }
    }

    @OptIn(ExperimentalStdlibApi::class)
    @Synchronized
    fun save(endpoint: DirectEndpoint) {
        file.writeText(cipher.encrypt("${endpoint.port}:${endpoint.key.toHexString()}"))
        cached = endpoint
    }

    @Synchronized
    fun clear() { file.delete(); cached = null }
}

/** Co z ladění telefonu potřebuje zprovoznění pomocníka. */
interface PhoneDebugging {
    /** Port otevřeného okna s kódem; null, když se do [timeoutMs] žádné neotevře. */
    suspend fun pairingPort(timeoutMs: Long): Int?
    suspend fun connectionPort(): Int?
    fun pair(port: Int, code: String)
    fun shell(port: Int, command: String, until: (String) -> Boolean): String
}

class LocalDebugging(private val ports: AdbPorts) : PhoneDebugging {
    override suspend fun pairingPort(timeoutMs: Long) = ports.pairing(timeoutMs)
    override suspend fun connectionPort() = ports.connection(CONNECTION_WAIT_MS)

    override fun pair(port: Int, code: String) = AdbKey.connect(port).use { socket ->
        val tls = AdbKey.tls(socket)
        AdbPairing.run(tls.inputStream, tls.outputStream, code.toByteArray() + AdbKey.channelSecret(tls), AdbKey.publicKey())
        Unit
    }

    override fun shell(port: Int, command: String, until: (String) -> Boolean): String = AdbKey.connect(port).use { socket ->
        AdbConnection.open(socket.inputStream, socket.outputStream) { AdbKey.tls(socket).let { it.inputStream to it.outputStream } }
            .shell(command, until)
    }

    private companion object {
        const val CONNECTION_WAIT_MS = 10_000L
    }
}

sealed interface DirectState {
    data object Unknown : DirectState
    data object Off : DirectState
    /** Čeká se, až uživatel v nastavení telefonu otevře okno s kódem. */
    data object WaitingForCode : DirectState
    /** Okno s kódem je otevřené, kód se píše do upozornění. */
    data object EnterCode : DirectState
    data object Starting : DirectState
    data object Running : DirectState
    data class Failed(val message: String, val needsPairing: Boolean = false) : DirectState
}

interface DirectNotifier {
    fun askForCode()
    fun showDirectResult(ok: Boolean, message: String)
    fun clearDirect()
}

/** Zprovoznění pomocníka: párování s laděním, spuštění a kontrola, že běží. */
class DirectSetup(
    private val store: DirectStore,
    private val debugging: PhoneDebugging,
    private val notifier: DirectNotifier,
    private val scope: CoroutineScope,
    private val apkPath: () -> String,
    private val ping: (DirectEndpoint) -> Boolean = ::answers,
) {
    private val mutableState = MutableStateFlow<DirectState>(DirectState.Unknown)
    val state: StateFlow<DirectState> = mutableState
    private var job: Job? = null
    val isSetUp: Boolean get() = store.isSetUp

    private val busy get() = state.value.let { it == DirectState.WaitingForCode || it == DirectState.EnterCode || it == DirectState.Starting }

    /** Zjistí, jestli pomocník běží; rozdělané párování nechá být. */
    suspend fun refresh() {
        if (busy) return
        val running = withContext(Dispatchers.IO) { store.load()?.let(ping) ?: false }
        if (!busy && (running || state.value !is DirectState.Failed)) mutableState.value = if (running) DirectState.Running else DirectState.Off
    }

    fun beginPairing() = launch {
        mutableState.value = DirectState.WaitingForCode
        debugging.pairingPort(OPENING_WAIT_MS) ?: throw IOException("Okno s kódem se v nastavení telefonu neobjevilo")
        mutableState.value = DirectState.EnterCode
        notifier.askForCode()
    }

    /** Kód z upozornění; po spárování pomocníka rovnou spustí. */
    fun enterCode(code: String) = launch {
        val digits = code.filter(Char::isDigit)
        mutableState.value = DirectState.Starting
        // Port se hledá znovu: okno s kódem mohl uživatel mezitím zavřít a otevřít.
        val port = debugging.pairingPort(OPEN_WAIT_MS) ?: throw IOException("Okno s kódem už není otevřené, začněte znovu")
        debugging.pair(port, digits)
        startHelper()
    }

    fun start() = launch { startHelper() }

    fun cancel() {
        job?.cancel()
        notifier.clearDirect()
        mutableState.value = DirectState.Off
    }

    /** Vypne pomocníka a přestane ho chtít. */
    fun turnOff() = launch {
        store.load()?.let { runCatching { DirectLink.open(it, DirectProtocol.Command.QUIT).close() } }
        store.clear()
        mutableState.value = DirectState.Off
    }

    @OptIn(ExperimentalStdlibApi::class)
    private suspend fun startHelper() {
        mutableState.value = DirectState.Starting
        val port = debugging.connectionPort() ?: throw IOException("Bezdrátové ladění není zapnuté")
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        // Bez trap by zavření spojení s laděním pomocníka ukončilo.
        val command = "trap '' HUP; CLASSPATH='${apkPath()}' ${DirectHelper.KEY_VARIABLE}=${key.toHexString()} exec app_process /system/bin " +
            "--nice-name=${DirectHelper.PROCESS} ${DirectHelper::class.java.name} </dev/null 2>/dev/null"
        val output = debugging.shell(port, command) { READY.containsMatchIn(it) }
        val helperPort = READY.find(output)?.groupValues?.get(1)?.toInt() ?: throw IOException("Pomocník se v telefonu nespustil")
        val endpoint = DirectEndpoint(helperPort, key)
        if (!ping(endpoint)) throw IOException("Pomocník neodpovídá")
        store.save(endpoint)
        mutableState.value = DirectState.Running
        notifier.showDirectResult(true, "Hovory se teď nahrávají přímo, i v autě. Bezdrátové ladění můžete vypnout.")
    }

    private fun launch(block: suspend () -> Unit) {
        job?.cancel()
        job = scope.launch(Dispatchers.IO) {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = when (e) {
                    is WrongPairingCode -> "Kód nesouhlasí. Otevřete okno s kódem znovu a opište nový."
                    is NotPaired -> "Telefon aplikaci nezná, spárujte ji znovu."
                    is java.net.ConnectException -> "Ladění neodpovídá. Nechte okno s kódem otevřené, dokud kód neodešlete."
                    else -> e.message ?: "Nepodařilo se to (${e.javaClass.simpleName})"
                }
                mutableState.value = DirectState.Failed(message, needsPairing = e is WrongPairingCode || e is NotPaired)
                notifier.showDirectResult(false, message)
            }
        }
    }

    companion object {
        /** Uživatel mezitím hledá v nastavení okno s kódem. */
        private const val OPENING_WAIT_MS = 5 * 60_000L
        private const val OPEN_WAIT_MS = 10_000L
        private val READY = Regex(DirectHelper.READY + "(\\d+)\\s")

        fun answers(endpoint: DirectEndpoint): Boolean = try {
            DirectLink.open(endpoint, DirectProtocol.Command.PING).close()
            true
        } catch (e: IOException) {
            false
        }
    }
}
