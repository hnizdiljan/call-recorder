package cz.hnizdil.callrecorder.direct

import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.settings.SecretCipher
import cz.hnizdil.callrecorder.ui.safeErrorDetail
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Spojení s posledním spuštěným pomocníkem, uložené šifrovaně. */
class DirectStore(private val file: File, private val cipher: SecretCipher) {
    private var cached: DirectEndpoint? = null

    /** Uživatel přímý záznam používá, i když zrovna neběží. */
    val isSetUp: Boolean get() = file.exists()

    @OptIn(ExperimentalStdlibApi::class)
    @Synchronized
    fun load(): DirectEndpoint? {
        cached?.let { return it }
        val text = try { cipher.decrypt(file.readText(), AAD) } catch (e: IOException) { null } ?: return null
        val parts = text.split(':')
        val port = parts[0].toIntOrNull() ?: return null
        val key = parts.getOrNull(1)?.let { runCatching { it.hexToByteArray() }.getOrNull() } ?: return null
        return DirectEndpoint(port, key, exposed = parts.getOrNull(2) != SAFE_KEY).also { cached = it }
    }

    @OptIn(ExperimentalStdlibApi::class)
    @Synchronized
    fun save(endpoint: DirectEndpoint) {
        file.writeText(cipher.encrypt("${endpoint.port}:${endpoint.key.toHexString()}" + if (endpoint.exposed) "" else ":$SAFE_KEY", AAD))
        cached = endpoint
    }

    @Synchronized
    fun clear() { file.delete(); cached = null }

    private companion object {
        /** Klíč předaný na vstup pomocníka. Starší verze ho dávaly do příkazu a ten adbd zapisuje do systémového logu. */
        const val SAFE_KEY = "stdin"
        const val AAD = "direct:endpoint"
    }
}

/** Co z ladění telefonu potřebuje zprovoznění pomocníka. */
interface PhoneDebugging {
    /** Port otevřeného okna s kódem; null, když se do [timeoutMs] žádné neotevře. */
    suspend fun pairingPort(timeoutMs: Long): Int?
    suspend fun connectionPort(): Int?
    fun pair(port: Int, code: String)
    /** [input] jde na standardní vstup příkazu; do systémového logu se nezapisuje, na rozdíl od [command]. */
    fun shell(port: Int, command: String, input: ByteArray?, until: (String) -> Boolean): String
    fun isOpen(port: Int): Boolean
    /** Restartuje ladění s jiným [mode] („tcpip:port“, „usb:“). Pomocníka tím ukončí a spojení se může utrhnout dřív, než odpoví. */
    fun restart(port: Int, mode: String)
}

class LocalDebugging(private val ports: AdbPorts) : PhoneDebugging {
    override suspend fun pairingPort(timeoutMs: Long) = ports.pairing(timeoutMs)
    override suspend fun connectionPort() = ports.connection(CONNECTION_WAIT_MS)

    override fun pair(port: Int, code: String) = AdbKey.connect(port).use { socket ->
        val tls = AdbKey.tls(socket)
        AdbPairing.run(tls.inputStream, tls.outputStream, code.toByteArray() + AdbKey.channelSecret(tls), AdbKey.publicKey())
        Unit
    }

    override fun shell(port: Int, command: String, input: ByteArray?, until: (String) -> Boolean): String = open(port) { it.shell(command, input, until) }

    /** Spojením, ne zabráním portu: to po zavřeném spojení ještě minutu nejde a port by vypadal otevřený. */
    override fun isOpen(port: Int) = try { AdbKey.connect(port).close(); true } catch (e: IOException) { false }

    override fun restart(port: Int, mode: String) { open(port) { it.service(mode) } }

    private fun <T> open(port: Int, block: (AdbConnection) -> T): T = AdbKey.connect(port).use { socket ->
        val sign = if (port == OFFLINE_PORT) { token: ByteArray -> socket.soTimeout = AdbKey.READ_TIMEOUT_MS; AdbKey.sign(token) } else null
        // Ladění pošle výzvu hned. Kdo otálí, může ji teprve shánět, aby náš podpis použil jinde.
        if (sign != null) socket.soTimeout = TOKEN_WAIT_MS
        block(AdbConnection.open(socket.inputStream, socket.outputStream, sign) { AdbKey.tls(socket).let { it.inputStream to it.outputStream } })
    }

    private companion object {
        const val TOKEN_WAIT_MS = 500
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
    /** [hopeless]: bez uživatele to nepůjde ani příště. [needsWifi]: spustí se samo, až se telefon připojí k Wi-Fi. */
    data class Failed(
        val message: String, val needsPairing: Boolean = false, val hopeless: Boolean = needsPairing, val needsWifi: Boolean = false,
    ) : DirectState
}

/** Spouštění po restartu; [NEEDS_RESTART] = chybí právo, dá ho až nově spuštěný pomocník. */
enum class AutoStart { OFF, ON, NEEDS_RESTART }

/**
 * Spouštění bez Wi-Fi; [WAITING] = port ladění je zavřený, otevře ho až příští spuštění na známé Wi-Fi.
 * [STILL_OPEN] = uživatel ho vypnul, zavření portu ale ještě není jisté.
 */
enum class OfflineStart { OFF, WAITING, ON, STILL_OPEN }

/**
 * Pevný port ladění, na kterém jde pomocníka spustit bez Wi-Fi; přepnutí USB ho nezavře, restart telefonu ano.
 * Záměrně jiný než obvyklý 5555, na kterém ladění v cizích sítích hledají útočníci.
 */
internal const val OFFLINE_PORT = 47155

private class NeedsUsbDebugging : IOException(tr("Zapněte v telefonu Ladění přes USB, jinak se přímý záznam hned ukončí."))

/** Bez Wi-Fi ladění neposlouchá, ani když jeho přepínač svítí. */
private class NoWifi : IOException(tr("Telefon není připojený k Wi-Fi. Přímý záznam se spouští přes bezdrátové ladění a to bez Wi-Fi nefunguje."))

interface DirectNotifier {
    fun askForCode()
    /** [offerWifi]: upozornění nabídne zapnout Wi-Fi, bez ní se přímý záznam nespustí. */
    fun showDirectResult(ok: Boolean, message: String, offerWifi: Boolean = false)
    /** Záznam je vypnutý, ale právo měnit nastavení telefonu neměl kdo odebrat. */
    fun showDirectPermissionKept()
    fun clearDirect()
    /** Uživatel spouštění bez Wi-Fi vypnul, ladění ale mohlo zůstat otevřené do okolní sítě. */
    fun showPortLeftOpen()
    fun clearPortLeftOpen()
}

/** Zprovoznění pomocníka: párování s laděním, spuštění a kontrola, že běží. */
class DirectSetup(
    private val store: DirectStore,
    private val debugging: PhoneDebugging,
    private val notifier: DirectNotifier,
    private val scope: CoroutineScope,
    private val apkPath: () -> String,
    private val auto: DirectAuto,
    private val switch: DebuggingSwitch,
    private val ping: (DirectEndpoint) -> Boolean = ::answers,
    private val allow: (DirectEndpoint) -> Boolean = ::allowDebugging,
    private val revoke: (DirectEndpoint) -> Boolean = ::revokeDebugging,
    private val quit: (DirectEndpoint) -> Unit = ::quitHelper,
    /** Zapne nebo vypne pravidelnou kontrolu [checkUp]. */
    private val scheduleCheckUp: (Boolean) -> Unit = {},
    private val codeWaitMs: Long = 3 * 60_000L,
    /** Než po připojení k Wi-Fi začne ladění poslouchat. */
    private val wifiSettleMs: Long = 3_000L,
    private val settleMs: Long = 2_000L,
    /** Restart ladění trvá zlomek vteřiny, přepínání USB v autě ho ale opakuje. */
    private val restartWaitMs: Long = 5_000L,
    /** Jak dlouho musí být port zavřený, aby to nebyl jen restart ladění. */
    private val closedForMs: Long = 2_000L,
    /** Během hovoru se pomocník nesmí vyměnit, nahrávání by se přerušilo. */
    private val inCall: () -> Boolean = { false },
) {
    private val mutableState = MutableStateFlow<DirectState>(DirectState.Unknown)
    val state: StateFlow<DirectState> = mutableState
    private var job: Job? = null
    private val aloneLock = Mutex()
    private val mutableStartsAlone = MutableStateFlow(false)
    /** Právě se spouští bez uživatele, nebo na to čeká. */
    val startsAlone: StateFlow<Boolean> = mutableStartsAlone
    /** Serializuje přepínání bezdrátového ladění, recover() i turnOff(), aby si vzájemně nezhasly ladění. */
    private val debuggingLock = Mutex()
    /** Otevírání a zavírání [OFFLINE_PORT] se nesmí potkat, port by zůstal otevřený bez vědomí uživatele. */
    private val portLock = Mutex()
    private val recovered = AtomicBoolean(false)

    private val mutableAutoStart = MutableStateFlow(autoStartState())
    val autoStart: StateFlow<AutoStart> = mutableAutoStart
    private val mutableAskAutoStart = MutableStateFlow(!auto.isOn && !auto.answered)
    /** Nabídnout po zprovoznění spouštění bez uživatele? Sám by si přepínače nemusel všimnout. */
    val askAutoStart: StateFlow<Boolean> = mutableAskAutoStart
    private val mutableOffline = MutableStateFlow(if (auto.offline) OfflineStart.WAITING else OfflineStart.OFF)
    val offline: StateFlow<OfflineStart> = mutableOffline
    val isSetUp: Boolean get() = store.isSetUp
    /** Klíč pomocníka spuštěného starší verzí mohl skončit v systémovém logu; nové spuštění ho vymění. */
    val keyExposed: Boolean get() = store.load()?.exposed == true
    /** Telefon párování po týdnu zapomene; spuštění po restartu by pak chtělo nový kód. */
    val pairingExpires: Boolean get() = switch.pairingExpires
    fun checkPhone() = PhoneCheck(wifi = switch.network() != null, developer = switch.developerOn, usb = switch.usbOn, wireless = switch.isOn)

    private val busy get() = state.value.let { it == DirectState.WaitingForCode || it == DirectState.EnterCode || it == DirectState.Starting }

    /** Zjistí, jestli pomocník běží; rozdělané párování nechá být. */
    suspend fun refresh() {
        if (busy) return
        checkHelper()
        if (!withContext(Dispatchers.IO) { finishClosing() }) return
        // Zavření ukončilo i pomocníka. Kdo ho právě spouští sám, drží zámek a pokračuje.
        checkHelper()
        scope.launch(Dispatchers.IO) { startAlone() }
    }

    private suspend fun checkHelper() {
        suspend fun answers() = withContext(Dispatchers.IO) { answersNow() }
        // Běžící pomocník může jednou zaváhat; prohlásit ho za vypnutého by zastavilo nahrávání.
        val running = answers() || state.value == DirectState.Running && store.isSetUp && run { delay(settleMs); answers() }
        if (!busy && (running || state.value !is DirectState.Failed)) mutableState.value = if (running) DirectState.Running else DirectState.Off
        withContext(Dispatchers.IO) { refreshOffline() }
    }

    /** Po restartu telefonu ladění na portu neposlouchá; kdo na něm pak je, nesmí dostat podpis ani klíč pomocníka. */
    private val openedPort get() = auto.portOpenedIn.let { it != null && it == switch.bootCount }

    /** Port má být zavřený, ale jisté to není: dokud telefon neběží znovu, ladění se s ním může vrátit. */
    private val closingOwed get() = !auto.offline && openedPort
    /** Telefon náš klíč odmítl, zavřít port nejde až do nového spárování nebo restartu telefonu. */
    @Volatile private var closingRefused = false
    /** Na jeden otevřený port stačí upozornit jednou. */
    @Volatile private var closingReported = false

    private fun portOpen() = openedPort && debugging.isOpen(OFFLINE_PORT)

    private fun refreshOffline() {
        mutableOffline.value = when {
            closingOwed -> OfflineStart.STILL_OPEN
            !auto.offline -> OfflineStart.OFF
            portOpen() -> OfflineStart.ON
            else -> OfflineStart.WAITING
        }
    }

    fun beginPairing() = launch {
        mutableState.value = DirectState.WaitingForCode
        debugging.pairingPort(OPENING_WAIT_MS) ?: throw IOException(tr("Okno s kódem se v nastavení telefonu neobjevilo"))
        mutableState.value = DirectState.EnterCode
        notifier.askForCode()
        // Číselnice je nad všemi aplikacemi, po opuštěném párování tam nesmí zůstat.
        delay(codeWaitMs)
        notifier.clearDirect()
        throw IOException(tr("Kód jste nezadali, začněte znovu"))
    }

    /** Kód z upozornění; po spárování pomocníka rovnou spustí. */
    fun enterCode(code: String) = launch {
        val digits = code.filter(Char::isDigit)
        mutableState.value = DirectState.Starting
        // Port se hledá znovu: okno s kódem mohl uživatel mezitím zavřít a otevřít.
        val port = debugging.pairingPort(OPEN_WAIT_MS) ?: throw IOException(tr("Okno s kódem už není otevřené, začněte znovu"))
        debugging.pair(port, digits)
        closingRefused = false
        startHelper()
    }

    /**
     * Bez Wi-Fi počká, až se k ní telefon připojí, a pak to zkusí znovu samo. S právem měnit nastavení
     * zapne ladění sama jen na dobu spuštění, uživatel ho pak zapínat nemusí.
     */
    fun start() = launch(waitForWifi = true) {
        if (!switch.allowed) return@launch startHelper()
        startAndCheck()
        announce()
    }

    private suspend fun startAndCheck() {
        mutableState.value = DirectState.Starting
        val offline = offlineReady()
        if (offline) startHelper(alone = true) else withDebugging { startHelper(alone = true) }
        delay(settleMs)
        if (answersNow()) return
        // Bez ladění USB ukončí Android pomocníka, jakmile se bezdrátové vypne. Přes pevný port se nic nevypíná,
        // tam ho ukončilo další přepnutí USB a příští pokus vyjde.
        throw if (offline) IOException(tr("Pomocník neodpovídá")) else NeedsUsbDebugging()
    }

    /**
     * Zapne nebo vypne spouštění po restartu. Právo k tomu dá aplikaci běžící pomocník; po vypnutí ho aplikace má dál,
     * protože jím zapíná ladění i při ručním spuštění. Odebere se až s celým přímým záznamem.
     */
    fun setAutoStart(on: Boolean) = scope.launch(Dispatchers.IO) {
        answerAutoStart(true)
        if (on) {
            auto.turnOn()
        } else {
            // Hned, zavření portu může čekat na konec hovoru; známé sítě potřebuje ještě nové spuštění po něm.
            auto.stopWanting()
            mutableAutoStart.value = AutoStart.OFF
            stopOffline()
            // Uživatel si to mezitím mohl rozmyslet.
            if (auto.isOn) return@launch
            auto.turnOff()
        }
        askForPermission()
        mutableAutoStart.value = autoStartState()
        scheduleCheckUp(on || closingOwed)
    }

    /** Zapnutí port otevře hned, jen když je telefon na známé Wi-Fi a nevolá se; jinak až při příštím spuštění. */
    fun setOffline(on: Boolean) = scope.launch(Dispatchers.IO) {
        if (on) {
            auto.offline = true
            reportClosing()
            refreshOffline()
            checkUp()
        } else {
            stopOffline()
        }
        startAlone()
    }

    /** Zavření portu ukončí i pomocníka, na známé Wi-Fi se proto hned spustí znovu. */
    private suspend fun stopOffline() {
        if (!auto.offline && !openedPort) return
        // Hned: kdyby proces skončil dřív než hovor, zavření dokončí [finishClosing].
        auto.offline = false
        refreshOffline()
        while (inCall()) delay(CALL_STEP_MS)
        // Uživatel si to mezitím mohl rozmyslet.
        if (auto.offline) return
        closeOffline()
        checkHelper()
        if (state.value != DirectState.Running && switch.allowed && onKnownNetwork) startOnce()
    }

    /**
     * Zavře port a ověří, že zavřený zůstal; restart ladění po přepnutí USB ho jen na chvíli schová. Dokud to jisté
     * není, aplikace si pamatuje, že ho otevřela, a zavření dokončí později: ladění s portem se může vrátit.
     */
    private suspend fun closeOffline(evenInCall: Boolean = false) = portLock.withLock {
        for (attempt in 1..CLOSE_TRIES) {
            if (auto.offline || !portReady() || inCall() && !evenInCall) break
            closingRefused = !restartDebugging(OFFLINE_PORT, "usb:")
            if (closingRefused) break
            if (staysClosed()) {
                auto.portOpenedIn = null
                if (!auto.isOn) scheduleCheckUp(false)
                break
            }
        }
        refreshOffline()
        reportClosing()
    }

    private fun reportClosing() {
        val owed = closingOwed
        if (!owed) notifier.clearPortLeftOpen() else if (!closingReported) notifier.showPortLeftOpen()
        closingReported = owed
    }

    private suspend fun staysClosed() = withTimeoutOrNull(restartWaitMs + closedForMs) {
        var closed = 0L
        while (closed < closedForMs) {
            delay(RESTART_STEP_MS)
            closed = if (debugging.isOpen(OFFLINE_PORT)) 0 else closed + RESTART_STEP_MS
        }
        true
    } ?: false

    /** Dokončí zavření, které se nestihlo: skončil proces, volalo se nebo ladění zrovna neběželo. false = nebylo co. */
    private suspend fun finishClosing(): Boolean {
        if (!closingOwed || closingRefused || inCall() || !portOpen()) return false
        closeOffline()
        return true
    }

    private suspend fun openOffline() = portLock.withLock {
        // Uživatel mohl volbu mezitím vypnout.
        if (!auto.offline || debugging.isOpen(OFFLINE_PORT)) return@withLock
        val port = wirelessPort()
        // Hovor mohl začít během hledání portu a restart ladění by pomocníka, který ho nahrává, ukončil.
        if (inCall()) if (answersNow()) throw IOException(tr("Právě se volá. Přímý záznam spusťte znovu po hovoru.")) else return@withLock
        // Už před otevřením: kdyby se spouštění uprostřed zrušilo, nešel by port zavřít.
        auto.portOpenedIn = switch.bootCount
        restartDebugging(port, "tcpip:$OFFLINE_PORT")
        portReady()
        // Otevřelo ho bezdrátové ladění na téhle síti, příště to na ní půjde bez uživatele.
        if (portOpen()) auto.connected(switch.network())
    }

    /** false = telefon náš klíč nezná; ohlásí to spuštění, které následuje. */
    private fun restartDebugging(port: Int, mode: String): Boolean {
        try {
            debugging.restart(port, mode)
        } catch (e: NotPaired) {
            return false
        } catch (e: Exception) {
            // Restart spojení běžně utrhne a podpis může selhat; jestli proběhl, ukáže až port.
        }
        return true
    }

    private suspend fun offlineReady() = auto.offline && portReady()

    /** Po přepnutí USB se ladění restartuje a port je chvíli zavřený. */
    private suspend fun portReady() = openedPort && withContext(Dispatchers.IO) {
        withTimeoutOrNull(restartWaitMs) { while (!debugging.isOpen(OFFLINE_PORT)) delay(RESTART_STEP_MS); true } ?: false
    }

    /** Uživatel samostatné spouštění nechce; najde ho dál pod přepínačem. */
    fun declineAutoStart() = scope.launch(Dispatchers.IO) { answerAutoStart(true) }

    private fun answerAutoStart(answered: Boolean) {
        auto.answered = answered
        mutableAskAutoStart.value = !answered
    }

    private fun askForPermission() {
        if (auto.isOn && !switch.allowed) store.load()?.let(allow)
    }

    /** Bez sítě, na které se už spojil, by se sám neměl kde spustit. */
    private fun autoStartState() = when {
        !auto.isOn -> AutoStart.OFF
        switch.allowed && auto.hasNetworks -> AutoStart.ON
        else -> AutoStart.NEEDS_RESTART
    }

    /** Po startu aplikace: ladění, které při pádu zůstalo zapnuté, vypne. Proběhne jednou a pod zámkem [debuggingLock]. */
    suspend fun recover() = debuggingLock.withLock {
        if (!recovered.compareAndSet(false, true)) return@withLock
        if (auto.leftOn && switch.allowed) switch.isOn = false
        auto.leftOn = false
        if (auto.isOn || closingOwed) scheduleCheckUp(true)
        if (closingOwed) scope.launch(Dispatchers.IO) { refresh() }
        // Po aktualizaci ze starší verze, která klíč dávala do příkazu, se nečeká na pravidelnou kontrolu.
        if (store.load()?.exposed == true) scope.launch(Dispatchers.IO) { checkUp() }
    }

    private val mayStartAlone get() = isSetUp && auto.isOn && switch.allowed
    private val onKnownNetwork get() = switch.network()?.let(auto::knows) == true

    /**
     * Spustí pomocníka bez uživatele. Počká na Wi-Fi, na které už běžel, a ladění zapne jen na dobu spouštění;
     * s otevřeným pevným portem Wi-Fi nepotřebuje.
     * Vrátí se, až pomocník běží nebo když dojdou pokusy; neúspěch ohlásí.
     */
    suspend fun startAlone() {
        if (!mayStartAlone || !aloneLock.tryLock()) return
        try {
            mutableStartsAlone.value = true
            val waits = ArrayDeque(RETRY_MS)
            // Pomocníka mezitím mohl na nové Wi-Fi spustit uživatel, pak už není na co čekat.
            // Bez Wi-Fi telefon o síti nic neohlásí, první stav se proto zjistí přímo.
            val networks = switch.networks.onStart { emit(switch.network()) }.distinctUntilChanged()
            val runs = state.map { it == DirectState.Running }.distinctUntilChanged()
            // Ladění na pevném portu může v autě naběhnout, až když se kabel ustálí, a síť se u toho nezmění.
            val again = flow {
                emit(Unit)
                if (auto.offline && openedPort) for (ms in RETRY_MS) { delay(ms); emit(Unit) }
            }
            combine(networks, runs, again) { network, running, _ -> network to running }
                .first { (network, runs) -> runs || (network != null && auto.knows(network) || offlineReady()) && tryHere(waits) }
        } finally {
            mutableStartsAlone.value = false
            aloneLock.unlock()
        }
    }

    /** false = zkusit to dál, až se telefon připojí jinam. */
    private suspend fun tryHere(waits: ArrayDeque<Long>): Boolean {
        while (waits.isNotEmpty()) {
            delay(waits.removeFirst())
            if (!mayStartAlone) return true
            refresh()
            if (state.value == DirectState.Running) return true
            if (busy) continue
            if (!onKnownNetwork && !offlineReady()) return false
            startOnce()
            if (state.value == DirectState.Running) return true
            if ((state.value as? DirectState.Failed)?.hopeless == true) break
        }
        (state.value as? DirectState.Failed)?.let { notifier.showDirectResult(false, it.message) }
        return true
    }

    /**
     * Pravidelná kontrola: pomocníka, který neběží, zkusí spustit. Platnost párování se odsud prodloužit nedá,
     * Android ji při bezdrátovém ladění počítá od zadání kódu, ne od posledního spojení.
     */
    suspend fun checkUp() {
        if (inCall()) return
        if (!mayStartAlone) {
            if (closingOwed) refresh() else if (!auto.isOn) scheduleCheckUp(false)
            return
        }
        if (!aloneLock.tryLock()) return
        try {
            refresh()
            // Klíč, který mohl skončit v systémovém logu, se vymění novým spuštěním pomocníka.
            val stale = store.load()?.exposed == true
            // Když telefon port jednou neotevřel, běžící pomocník se kvůli dalšímu pokusu nevyměňuje.
            val runs = state.value == DirectState.Running && !stale && (offline.value != OfflineStart.WAITING || openedPort)
            if (!busy && !runs && (onKnownNetwork || offlineReady())) startOnce()
        } finally {
            aloneLock.unlock()
        }
    }

    private suspend fun startOnce() = launch(alone = true) {
        startAndCheck()
        notifier.clearDirect()
    }.join()

    private fun answersNow() = store.load()?.let(ping) ?: false

    /** Ladění, které si zapnul uživatel, nechá zapnuté. */
    private suspend fun <T> withDebugging(block: suspend () -> T): T = debuggingLock.withLock {
        if (switch.isOn && !auto.leftOn) return@withLock block()
        auto.leftOn = true
        try {
            switch.isOn = true
            return@withLock block()
        } finally {
            switch.isOn = false
            auto.leftOn = false
        }
    }

    /** Spustí příkaz přes ladění a zapamatuje si, že tady to jde. */
    private suspend fun connect(command: String, input: ByteArray? = null, until: (String) -> Boolean = { false }): String {
        if (auto.offline && !portOpen()) openOffline()
        refreshOffline()
        if (offline.value == OfflineStart.ON) return debugging.shell(OFFLINE_PORT, command, input, until)
        return debugging.shell(wirelessPort(), command, input, until).also { auto.connected(switch.network()) }
    }

    private suspend fun wirelessPort() =
        debugging.connectionPort() ?: throw if (switch.network() == null) NoWifi() else IOException(tr("Bezdrátové ladění není zapnuté"))

    fun cancel() {
        job?.cancel()
        notifier.clearDirect()
        mutableState.value = DirectState.Off
    }

    /**
     * Odebere aplikaci právo měnit nastavení telefonu, vypne pomocníka a přestane ho chtít. Právo může odebrat jen
     * běžící pomocník; když neběží nebo je ze starší verze, vypne se záznam i tak a uživatel se to dozví.
     */
    fun turnOff() = launch {
        debuggingLock.withLock {
            val existing = store.load()
            if (switch.allowed) existing?.let { runCatching { revoke(it) } }
            val kept = switch.allowed
            existing?.let { runCatching { quit(it) } }
            auto.offline = false
            closeOffline(evenInCall = true)
            store.clear()
            auto.turnOff()
            refreshOffline()
            answerAutoStart(false)
            scheduleCheckUp(closingOwed)
            mutableAutoStart.value = autoStartState()
            mutableState.value = DirectState.Off
            if (kept) notifier.showDirectPermissionKept()
        }
    }

    @OptIn(ExperimentalStdlibApi::class)
    private suspend fun startHelper(alone: Boolean = false) {
        mutableState.value = DirectState.Starting
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        // Bez trap by zavření spojení s laděním pomocníka ukončilo. Klíč nesmí být v příkazu: adbd každý příkaz
        // zapisuje do systémového logu, a odtud by ho mohl vyčíst kdokoli s přístupem k logu. Pomocník ho přečte ze vstupu.
        val command = "trap '' HUP; CLASSPATH='${apkPath()}' exec app_process /system/bin " +
            "--nice-name=${DirectHelper.PROCESS} ${DirectHelper::class.java.name} 2>/dev/null"
        val output = connect(command, (key.toHexString() + "\n").toByteArray()) { READY.containsMatchIn(it) }
        val helperPort = READY.find(output)?.groupValues?.get(1)?.toIntOrNull() ?: throw IOException(tr("Pomocník se v telefonu nespustil"))
        val endpoint = DirectEndpoint(helperPort, key)
        if (!ping(endpoint)) throw IOException(tr("Pomocník neodpovídá"))
        store.save(endpoint)
        askForPermission()
        mutableAutoStart.value = autoStartState()
        mutableState.value = DirectState.Running
        if (!alone) announce()
    }

    private fun announce() = notifier.showDirectResult(
        true,
        if (switch.usbOn != false) tr("Hovory se teď nahrávají přímo, i v autě. Bezdrátové ladění můžete vypnout a od Wi-Fi se odpojit.")
        else tr("Zapněte ještě Ladění přes USB. Bez něj přímý záznam skončí, jakmile vypnete bezdrátové."),
    )

    /**
     * [alone]: spouští se bez uživatele, neúspěch se ohlásí, až když dojdou pokusy.
     * [waitForWifi]: chybí-li Wi-Fi, počká na ni a zkusí to znovu; [cancel] čekání ukončí.
     */
    private fun launch(alone: Boolean = false, waitForWifi: Boolean = false, block: suspend () -> Unit): Job {
        job?.cancel()
        return scope.launch(Dispatchers.IO) {
            while (true) {
                try {
                    block()
                    return@launch
                } catch (e: CancellationException) {
                    throw e
                } catch (e: NoWifi) {
                    fail(e, alone)
                    if (!waitForWifi) return@launch
                    switch.networks.first { it != null }
                    delay(wifiSettleMs)
                    mutableState.value = DirectState.Starting
                } catch (e: Exception) {
                    fail(e, alone)
                    return@launch
                }
            }
        }.also { job = it }
    }

    private fun fail(e: Exception, alone: Boolean) {
        val message = when (e) {
            is WrongPairingCode -> tr("Kód nesouhlasí. Otevřete okno s kódem znovu a opište nový.")
            is NotPaired -> tr("Telefon aplikaci nezná, spárujte ji znovu.")
            is java.net.ConnectException -> tr("Ladění neodpovídá. Nechte okno s kódem otevřené, dokud kód neodešlete.")
            else -> safeErrorDetail(e)
        }
        val needsPairing = e is WrongPairingCode || e is NotPaired
        val needsWifi = e is NoWifi
        // Nové spuštění se nepovedlo, dřívější pomocník ale může běžet dál.
        mutableState.value = if (answersNow()) DirectState.Running
        else DirectState.Failed(message, needsPairing, needsPairing || e is NeedsUsbDebugging, needsWifi)
        if (!alone) notifier.showDirectResult(false, message, offerWifi = needsWifi)
    }

    companion object {
        /** Uživatel mezitím hledá v nastavení okno s kódem. */
        private const val OPENING_WAIT_MS = 5 * 60_000L
        private const val OPEN_WAIT_MS = 10_000L
        private const val RESTART_STEP_MS = 200L
        private const val CALL_STEP_MS = 1_000L
        private const val CLOSE_TRIES = 2
        /** Po restartu chvíli trvá, než telefon ladění v síti ohlásí. */
        private val RETRY_MS = listOf(3_000L, 20_000L, 60_000L, 10 * 60_000L)
        private val READY = Regex(DirectHelper.READY + "(\\d+)\\s")

        fun answers(endpoint: DirectEndpoint): Boolean = try {
            DirectLink.open(endpoint, DirectProtocol.Command.PING).close()
            true
        } catch (e: IOException) {
            false
        }

        /** false i u pomocníka ze starší verze, který to ještě neumí. */
        fun allowDebugging(endpoint: DirectEndpoint): Boolean = try {
            DirectLink.open(endpoint, DirectProtocol.Command.ALLOW_DEBUGGING).close()
            true
        } catch (e: IOException) {
            false
        }

        /** Odebere WRITE_SECURE_SETTINGS přes běžícího pomocníka. */
        fun revokeDebugging(endpoint: DirectEndpoint): Boolean = try {
            DirectLink.open(endpoint, DirectProtocol.Command.REVOKE_DEBUGGING).close()
            true
        } catch (e: IOException) {
            false
        }

        fun quitHelper(endpoint: DirectEndpoint) {
            DirectLink.open(endpoint, DirectProtocol.Command.QUIT).close()
        }
    }
}
