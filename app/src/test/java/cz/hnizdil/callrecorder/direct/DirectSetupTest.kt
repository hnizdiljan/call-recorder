package cz.hnizdil.callrecorder.direct

import cz.hnizdil.callrecorder.settings.AesGcmCipher
import java.io.File
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DirectSetupTest {
    @get:Rule val tmp = TemporaryFolder()
    private val file by lazy { File(tmp.root, "endpoint") }
    private val cipher = AesGcmCipher { SecretKeySpec(ByteArray(32), "AES") }
    private val store by lazy { DirectStore(file, cipher) }
    private val events = mutableListOf<String>()
    private var running = true

    private inner class Phone(val code: String = "123456", val known: Boolean = true, var debugging: Boolean = true, val answer: String = "PORT 4321\n") : PhoneDebugging {
        var paired = false
        lateinit var command: String
        var input: ByteArray? = null
        var window: Int? = 1111
        override suspend fun pairingPort(timeoutMs: Long) = window
        override suspend fun connectionPort() = if (debugging) 2222 else null
        override fun pair(port: Int, code: String) { assertEquals(window, port); if (code != this.code) throw WrongPairingCode(); paired = true }
        override fun shell(port: Int, command: String, input: ByteArray?, until: (String) -> Boolean): String {
            assertEquals(2222, port)
            if (!known && !paired) throw NotPaired()
            this.command = command
            this.input = input
            return answer
        }
        override fun isOpen(port: Int) = false
        override fun restart(port: Int, mode: String) = throw AssertionError("ladění se nemá restartovat")
    }

    private var lastMessage = ""
    private var offeredWifi = false
    @Volatile private var portWarning = false
    private var portWarnings = 0
    private val notifier = object : DirectNotifier {
        override fun askForCode() { events += "kód" }
        override fun showDirectResult(ok: Boolean, message: String, offerWifi: Boolean) {
            events += if (ok) "běží" else "chyba"; lastMessage = message; offeredWifi = offerWifi
        }
        override fun showDirectPermissionKept() { events += "právo zůstalo" }
        override fun clearDirect() { events += "pryč" }
        override fun showPortLeftOpen() { portWarning = true; portWarnings++ }
        override fun clearPortLeftOpen() { portWarning = false }
    }

    private val auto by lazy { DirectAuto(tmp.root) }
    private val switch = object : DebuggingSwitch {
        override var allowed = false
        val changes = mutableListOf<Boolean>()
        override var isOn = false
            set(on) { field = on; changes += on }
        override val pairingExpires = true
        override var usbOn: Boolean? = true
        override val developerOn = true
        override val networks = MutableStateFlow<String?>("doma")
        /** Ladění USB je vypnuté, pomocník bez bezdrátového nežije. */
        var needed = false
        override fun network() = networks.value
        override var bootCount = 7
    }
    private val planned = mutableListOf<Boolean>()
    /** Starší pomocník oprávnění dát neumí. */
    private var oldHelper = false

    private fun setup(phone: PhoneDebugging, scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default), codeWaitMs: Long = 60_000) = DirectSetup(
        store, phone, notifier, scope, { "/data/app/x/base.apk" }, auto, switch, ping = { running },
        allow = { if (!oldHelper) switch.allowed = true; !oldHelper }, codeWaitMs = codeWaitMs, wifiSettleMs = 0, settleMs = 0,
    )

    private suspend inline fun <reified S : DirectState> DirectSetup.reach(): S = withTimeout(5_000) { state.first { it is S } as S }

    @Test
    fun pairingWithCodeStartsHelper() = runBlocking {
        val phone = Phone(known = false)
        val setup = setup(phone)
        setup.beginPairing(); setup.reach<DirectState.EnterCode>()
        phone.window = 3333 // okno zavřené a znovu otevřené
        setup.enterCode(" 123 456 "); setup.reach<DirectState.Running>()
        assertEquals(4321, store.load()!!.port)
        assertTrue(phone.command.startsWith("trap '' HUP; CLASSPATH='/data/app/x/base.apk' "))
        assertTrue(phone.command.contains(DirectHelper::class.java.name))
    }

    /** Jedno zaváhání pomocníka nesmí zastavit nahrávání. */
    @Test
    fun oneMissedAnswerDoesNotStopTheHelper() = runBlocking {
        store.save(DirectEndpoint(1, ByteArray(32)))
        val answers = ArrayDeque(listOf(true, false, true, false, false))
        val setup = DirectSetup(store, Phone(), notifier, CoroutineScope(Dispatchers.Default), { "" }, auto, switch, ping = { answers.removeFirst() }, settleMs = 0)
        setup.refresh(); assertEquals(DirectState.Running, setup.state.value)
        setup.refresh(); assertEquals(DirectState.Running, setup.state.value)
        setup.refresh(); assertEquals(DirectState.Off, setup.state.value)
    }

    /** Číselnice je nad všemi aplikacemi, opuštěné párování ji tam nesmí nechat. */
    @Test
    fun abandonedPairingEnds() = runBlocking {
        val setup = setup(Phone(), codeWaitMs = 50)
        setup.beginPairing()
        assertEquals("Kód jste nezadali, začněte znovu", setup.reach<DirectState.Failed>().message)
    }

    /** adbd zapisuje každý příkaz do systémového logu; klíč pomocníka proto jde na jeho vstup. */
    @OptIn(ExperimentalStdlibApi::class)
    @Test
    fun keyGoesToInputNotToLoggedCommand() = runBlocking {
        val phone = Phone()
        val setup = setup(phone)
        setup.start(); setup.reach<DirectState.Running>()
        val key = store.load()!!.key.toHexString()
        assertFalse(phone.command.contains(key))
        assertEquals("$key\n", phone.input!!.decodeToString())
        assertFalse(store.load()!!.exposed)
        assertFalse("nový záznam klíče", DirectStore(file, cipher).load()!!.exposed)
    }

    /** Klíč ze starší verze mohl skončit v logu: pomocník se spustí znovu s novým, i když běží. */
    @Test
    fun exposedKeyIsReplaced() = runTest {
        prepareAuto()
        // Starší verze text s polem nesvazovala.
        file.writeText(cipher.encrypt("4321:" + "ab".repeat(32), aad = ""))
        val old = DirectStore(file, cipher)
        assertTrue(old.load()!!.exposed)
        val setup = DirectSetup(
            old, restarted(), notifier, CoroutineScope(SupervisorJob() + Dispatchers.Default), { "x" }, auto, switch,
            ping = { running && it.port == 4321 }, allow = { true },
        )
        setup.checkUp()
        assertEquals(listOf(true, false), switch.changes)
        assertFalse(old.load()!!.exposed)
        assertFalse(old.load()!!.key.contentEquals(ByteArray(32) { 0xab.toByte() }))
    }

    /** Spuštění bez Wi-Fi počká, až se telefon připojí, a pomocníka pak spustí samo; upozornění nabídne Wi-Fi zapnout. */
    @Test
    fun startWithoutWifiContinuesOnceConnected() = runBlocking {
        switch.networks.value = null
        val phone = Phone(debugging = false)
        val setup = setup(phone)
        setup.start()
        assertTrue(setup.reach<DirectState.Failed>().needsWifi)
        assertTrue(offeredWifi)
        phone.debugging = true
        switch.networks.value = "kavárna"
        setup.reach<DirectState.Running>()
        assertEquals(listOf("chyba", "běží"), events)
        assertFalse(offeredWifi)
        assertEquals("Hovory se teď nahrávají přímo, i v autě. Bezdrátové ladění můžete vypnout a od Wi-Fi se odpojit.", lastMessage)
    }

    /** S právem měnit nastavení zapne ruční spuštění ladění samo a po spuštění ho zase vypne. */
    @Test
    fun manualStartWithPermissionTogglesDebugging() = runBlocking {
        switch.allowed = true
        val setup = setup(Phone())
        setup.start()
        setup.reach<DirectState.Running>()
        assertEquals(listOf(true, false), switch.changes)
    }

    /** Bez ladění přes USB pomocník skončí s vypnutím bezdrátového; úspěch se nesmí ohlásit předem. */
    @Test
    fun manualStartReportsHelperThatDidNotSurvive() = runBlocking {
        switch.allowed = true
        val setup = DirectSetup(
            store, Phone(), notifier, CoroutineScope(SupervisorJob() + Dispatchers.Default), { "x" }, auto, switch,
            ping = { running && switch.isOn }, allow = { true }, settleMs = 0,
        )
        setup.start()
        assertTrue(setup.reach<DirectState.Failed>().hopeless)
        assertFalse("běží" in events)
    }

    /** Zrušené čekání na Wi-Fi pomocníka po připojení nespustí. */
    @Test
    fun cancelledWaitForWifiStartsNothing() = runBlocking {
        switch.networks.value = null
        val phone = Phone(debugging = false)
        val setup = setup(phone)
        setup.start()
        setup.reach<DirectState.Failed>()
        setup.cancel()
        phone.debugging = true
        switch.networks.value = "kavárna"
        kotlinx.coroutines.delay(200)
        assertEquals(DirectState.Off, setup.state.value)
        assertFalse(store.isSetUp)
    }

    /** Bez Wi-Fi bezdrátové ladění neposlouchá, i když jeho přepínač svítí; hláška má říct, co chybí doopravdy. */
    @Test
    fun withoutWifiSaysToConnect() = runBlocking {
        switch.networks.value = null
        val setup = setup(Phone(debugging = false)); setup.start()
        assertEquals(
            DirectState.Failed("Telefon není připojený k Wi-Fi. Přímý záznam se spouští přes bezdrátové ladění a to bez Wi-Fi nefunguje.", needsWifi = true),
            setup.reach<DirectState.Failed>(),
        )
    }

    @Test
    fun failuresSayWhatToDo() = runBlocking {
        val wrong = setup(Phone(code = "999999"))
        wrong.beginPairing(); wrong.reach<DirectState.EnterCode>(); wrong.enterCode("123456")
        assertTrue(wrong.reach<DirectState.Failed>().needsPairing)
        val unknown = setup(Phone(known = false)); unknown.start()
        assertTrue(unknown.reach<DirectState.Failed>().needsPairing)
        val off = setup(Phone(debugging = false)); off.start()
        assertEquals(DirectState.Failed("Bezdrátové ladění není zapnuté"), off.reach<DirectState.Failed>())
        val silent = setup(Phone(answer = "")); silent.start()
        assertEquals("Pomocník se v telefonu nespustil", silent.reach<DirectState.Failed>().message)
        assertFalse(store.isSetUp)
    }

    @Test
    fun closedCodeWindowIsExplained() = runBlocking {
        val setup = setup(Phone().apply { window = null })
        setup.enterCode("123456")
        assertEquals("Okno s kódem už není otevřené, začněte znovu", setup.reach<DirectState.Failed>().message)
    }

    @Test
    fun closedPortIsRecognized() {
        val server = java.net.ServerSocket(0)
        val port = server.localPort
        assertTrue(isInUse(port))
        server.close()
        assertFalse(isInUse(port))
        assertFalse(isInUse(0))
    }

    @Test
    fun refreshShowsWhetherHelperRuns() = runBlocking {
        val setup = setup(Phone())
        setup.refresh(); assertEquals(DirectState.Off, setup.state.value)
        store.save(DirectEndpoint(1, ByteArray(32)))
        setup.refresh(); assertEquals(DirectState.Running, setup.state.value)
        running = false
        setup.refresh(); assertEquals(DirectState.Off, setup.state.value)
        assertTrue("po restartu telefonu se má nabídnout spuštění", store.isSetUp)
        setup.turnOff()
        withTimeout(5_000) { while (store.isSetUp) kotlinx.coroutines.delay(10) }
    }

    @Test
    fun endpointIsStoredEncrypted() {
        val key = ByteArray(32) { 7 }
        store.save(DirectEndpoint(4321, key))
        assertFalse(file.readText().contains("4321:"))
        val loaded = DirectStore(file, cipher).load()!!
        assertEquals(4321, loaded.port); assertArrayEquals(key, loaded.key)
        file.writeText("poškozené")
        assertNull(DirectStore(file, cipher).load())
    }

    /** Formát veřejného klíče podle adb (android_pubkey). */
    @Test
    fun publicKeyHasAdbFormat() {
        val key = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().public as RSAPublicKey
        val text = String(AdbKey.encode(key, "jméno"))
        assertTrue(text.endsWith(" jméno\u0000"))
        val data = ByteBuffer.wrap(Base64.getDecoder().decode(text.substringBefore(' '))).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(524, data.capacity())
        assertEquals(64, data.getInt())
        val n0inv = data.getInt()
        val modulus = BigInteger(1, ByteArray(256).also(data::get).reversedArray())
        assertEquals(key.modulus, modulus)
        assertEquals("n0inv je záporná převrácená hodnota", -1, modulus.toInt() * n0inv)
        assertEquals(BigInteger.TWO.pow(4096).mod(modulus), BigInteger(1, ByteArray(256).also(data::get).reversedArray()))
        assertEquals(65537, data.getInt())
    }

    /** Ladění odpovídá, jen když ho aplikace zapnula. */
    private fun restarted(code: String = "PORT 4321\n", known: Boolean = true) = object : PhoneDebugging by Phone(answer = code, known = known) {
        override suspend fun connectionPort() = if (switch.isOn) 2222 else null
    }
    private fun prepareAuto() { store.save(DirectEndpoint(1, ByteArray(32))); auto.turnOn(); auto.connected("doma"); switch.allowed = true; running = true }
    /** Dokud se pomocník nespustí znovu, neodpovídá. */
    private fun afterRestart(phone: PhoneDebugging) = DirectSetup(
        store, phone, notifier, CoroutineScope(SupervisorJob() + Dispatchers.Default), { "x" }, auto, switch, ping = { running && it.port == 4321 && !(switch.needed && !switch.isOn) }, allow = { true },
        scheduleCheckUp = { planned += it },
    )

    @Test
    fun helperStartsAloneAndDebuggingIsTurnedOffAgain() = runTest {
        prepareAuto()
        val setup = afterRestart(restarted())
        setup.startAlone()
        assertEquals(DirectState.Running, setup.state.value)
        assertEquals(listOf(true, false), switch.changes)
        assertEquals("uživatele neruší", listOf("pryč"), events)
    }

    /** Ladění, které si zapnul uživatel, mu aplikace nevypne. */
    @Test
    fun debuggingTurnedOnByUserStaysOn() = runTest {
        prepareAuto(); switch.isOn = true; switch.changes.clear()
        afterRestart(restarted()).startAlone()
        assertEquals(emptyList<Boolean>(), switch.changes)
    }

    @Test
    fun strangeNetworkIsLeftAlone() = runTest {
        prepareAuto(); switch.networks.value = "kavárna"
        val setup = afterRestart(restarted())
        val waiting = launch { setup.startAlone() }
        testScheduler.advanceUntilIdle()
        assertEquals(emptyList<Boolean>(), switch.changes)
        switch.networks.value = "doma"
        waiting.join()
        assertEquals(DirectState.Running, setup.state.value)
    }

    /** Zapomenuté párování samo nezmizí, další pokusy by jen zapínaly ladění. */
    @Test
    fun failureAlwaysTurnsDebuggingOff() = runTest {
        prepareAuto()
        val setup = afterRestart(restarted(known = false))
        setup.startAlone()
        assertTrue((setup.state.value as DirectState.Failed).needsPairing)
        assertEquals(listOf(true, false), switch.changes)
        assertEquals("a řekne se to jednou", listOf("chyba"), events)
    }

    @Test
    fun withoutConsentNothingHappens() = runTest {
        prepareAuto(); auto.turnOff()
        afterRestart(restarted()).startAlone()
        auto.turnOn(); auto.connected("doma"); switch.allowed = false
        afterRestart(restarted()).startAlone()
        assertEquals(emptyList<Boolean>(), switch.changes)
    }

    @Test
    fun autoStartNeedsPermissionFromHelper() = runBlocking {
        store.save(DirectEndpoint(1, ByteArray(32))); oldHelper = true
        val setup = setup(Phone())
        setup.setAutoStart(true).join()
        assertEquals(AutoStart.NEEDS_RESTART, setup.autoStart.value)
        oldHelper = false
        setup.start(); setup.reach<DirectState.Running>()
        assertEquals(AutoStart.ON, setup.autoStart.value)
        assertTrue(auto.knows("doma"))
        setup.turnOff(); setup.reach<DirectState.Off>()
        assertEquals(AutoStart.OFF, setup.autoStart.value)
        assertFalse(auto.knows("doma"))
    }

    /** Kdo by bez ladění USB vypnul bezdrátové, o pomocníka by hned přišel. */
    @Test
    fun missingUsbDebuggingIsReportedRightAfterStart() = runBlocking {
        val setup = setup(Phone())
        setup.start().join()
        assertTrue(lastMessage, "můžete vypnout" in lastMessage)
        switch.usbOn = false
        setup.start().join()
        assertTrue(lastMessage, "Zapněte ještě Ladění přes USB" in lastMessage)
        assertEquals(DirectState.Running, setup.state.value)
    }

    /** Telefon, který stav ladění USB skrývá, se nestraší, že je vypnuté. */
    @Test
    fun hiddenUsbDebuggingIsNotReportedAsOff() = runBlocking {
        switch.usbOn = null
        val setup = setup(Phone())
        setup.start().join()
        assertTrue(lastMessage, "můžete vypnout" in lastMessage)
        assertEquals(null, setup.checkPhone().usb)
    }

    /** Odpověď platí i po restartu aplikace, nové zprovoznění se zeptá znovu. */
    @Test
    fun autoStartIsOfferedOncePerSetup() = runBlocking {
        val declined = setup(Phone())
        assertTrue(declined.askAutoStart.value)
        declined.declineAutoStart().join()
        assertFalse(declined.askAutoStart.value)
        assertEquals(AutoStart.OFF, declined.autoStart.value)
        assertFalse(setup(Phone()).askAutoStart.value)
        declined.start(); declined.reach<DirectState.Running>()
        declined.turnOff().join()
        assertTrue(declined.askAutoStart.value)
        declined.setAutoStart(true).join()
        assertFalse(declined.askAutoStart.value)
        assertFalse(setup(Phone()).askAutoStart.value)
    }

    /** Kdo spouštění zapnul ve starší verzi, toho se aplikace neptá. */
    @Test
    fun autoStartTurnedOnEarlierIsNotOffered() {
        auto.turnOn()
        assertFalse(setup(Phone()).askAutoStart.value)
    }

    /** Čekání by jinak blokovalo hlídání dalších přepnutí USB. */
    @Test
    fun waitingEndsWhenUserStartsHelperElsewhere() = runTest {
        prepareAuto(); switch.networks.value = "kavárna"
        val setup = afterRestart(restarted())
        val waiting = launch { setup.startAlone() }
        testScheduler.advanceUntilIdle()
        assertFalse(waiting.isCompleted)
        switch.isOn = true // ladění zapnul uživatel
        setup.start().join()
        testScheduler.advanceUntilIdle()
        val ended = waiting.isCompleted
        waiting.cancel()
        assertTrue(ended)
    }

    /** Opakovaný pokus nesmí zapnout ladění v síti, kam se telefon mezitím přesunul. */
    @Test
    fun retryChecksNetworkAgain() = runTest {
        prepareAuto()
        val setup = afterRestart(restarted(code = ""))
        val waiting = launch { setup.startAlone() }
        testScheduler.advanceTimeBy(1_000)
        switch.networks.value = "kavárna"
        testScheduler.advanceTimeBy(3_600_000)
        assertEquals(emptyList<Boolean>(), switch.changes)
        assertFalse(auto.knows("kavárna"))
        waiting.cancel()
    }

    @Test
    fun hopelessAttemptsEndAndAreReported() = runTest {
        prepareAuto()
        val setup = afterRestart(restarted(code = ""))
        setup.startAlone()
        assertEquals("čtyři pokusy", 8, switch.changes.size)
        assertEquals(listOf("chyba"), events)
        switch.changes.clear(); switch.needed = true
        afterRestart(restarted()).startAlone()
        assertEquals("bez ladění USB stačí jeden", listOf(true, false), switch.changes)
    }

    /** Aplikace skončila dřív, než ladění vypnula. */
    @Test
    fun debuggingLeftOnByCrashIsTurnedOff() = runTest {
        prepareAuto(); switch.isOn = true; switch.changes.clear()
        afterRestart(restarted()).recover()
        assertEquals("zapnul si ho uživatel", emptyList<Boolean>(), switch.changes)
        auto.leftOn = true
        afterRestart(restarted()).recover()
        assertEquals(listOf(false), switch.changes)
        assertFalse(auto.leftOn)
    }

    /** Spojení párování neprodlouží, ladění by se zapínalo zbytečně. */
    @Test
    fun runningHelperIsLeftAlone() = runTest {
        prepareAuto(); store.save(DirectEndpoint(4321, ByteArray(32)))
        auto.connected("doma"); File(tmp.root, "direct.networks").setLastModified(0)
        afterRestart(restarted()).checkUp()
        assertEquals(emptyList<Boolean>(), switch.changes)
    }

    @Test
    fun checkUpStartsMissingHelper() = runTest {
        prepareAuto()
        val setup = afterRestart(restarted())
        switch.networks.value = null
        setup.checkUp()
        assertEquals(emptyList<Boolean>(), switch.changes)
        switch.networks.value = "doma"
        setup.checkUp()
        assertEquals(DirectState.Running, setup.state.value)
    }

    @Test
    fun networkIsRecognizedByRouterToo() {
        auto.connected("a/1"); auto.connected("b")
        assertTrue(auto.knows("a/1")); assertTrue(auto.knows("b")); assertTrue(auto.knows("b/7"))
        assertFalse("jiný router se stejnou adresou", auto.knows("a/2")); assertFalse("router ještě není známý", auto.knows("a"))
    }

    @Test
    fun failedRestartKeepsRunningHelper() = runBlocking {
        store.save(DirectEndpoint(1, ByteArray(32)))
        val setup = setup(Phone(debugging = false))
        setup.start().join()
        assertEquals(DirectState.Running, setup.state.value)
        assertEquals(listOf("chyba"), events)
    }

    /** Druhé volání téže instance (služba i aplikace) nesmí zhasnout ladění, které mezitím sama zapnula. */
    @Test
    fun recoveryRunsOnce() = runTest {
        prepareAuto(); switch.isOn = true; switch.changes.clear()
        val setup = afterRestart(restarted())
        setup.recover()
        auto.leftOn = true
        setup.recover()
        assertEquals(emptyList<Boolean>(), switch.changes)
    }

    /** Restart ladění ukončí pomocníka; pevný port přežije, dokud ho aplikace nezavře. */
    private inner class CarPhone(@Volatile var portOpen: Boolean = false, val opens: Boolean = true, val opensAfterMs: Long = 0, val onSearch: () -> Unit = {}, val forgotKey: Boolean = false) : PhoneDebugging {
        var ignoredClosings = 0
        val steps = mutableListOf<String>()
        var helperRuns = false
        init { if (portOpen) auto.portOpenedIn = switch.bootCount }
        override suspend fun pairingPort(timeoutMs: Long): Int? = null
        override suspend fun connectionPort() = (if (switch.isOn && switch.network() != null) 2222 else null).also { onSearch() }
        override fun pair(port: Int, code: String) = Unit
        override fun isOpen(port: Int) = port == OFFLINE_PORT && portOpen
        override fun restart(port: Int, mode: String) {
            steps += "$port $mode"
            if (forgotKey) throw NotPaired()
            helperRuns = false
            when {
                !opens -> Unit
                mode == "usb:" && ignoredClosings-- > 0 -> { portOpen = false; kotlin.concurrent.thread { Thread.sleep(250); portOpen = true } }
                mode == "tcpip:$OFFLINE_PORT" && opensAfterMs > 0 -> openLater()
                else -> portOpen = mode == "tcpip:$OFFLINE_PORT"
            }
            throw java.io.EOFException() // restart spojení utrhne
        }
        override fun shell(port: Int, command: String, input: ByteArray?, until: (String) -> Boolean): String {
            steps += "$port pomocník"
            helperRuns = true
            return "PORT 4321\n"
        }
    }
    private fun CarPhone.openLater() = kotlin.concurrent.thread { Thread.sleep(opensAfterMs); portOpen = true }
    @Volatile private var calling = false
    /** Bez Wi-Fi telefon o síti neohlásí vůbec nic, ani že chybí. */
    private val silentSwitch = object : DebuggingSwitch by switch {
        override val networks = switch.networks.filterNotNull()
        override var isOn by switch::isOn
    }
    private fun inCar(phone: CarPhone) = DirectSetup(
        store, phone, notifier, CoroutineScope(SupervisorJob() + Dispatchers.Default), { "x" }, auto, silentSwitch,
        ping = { phone.helperRuns }, allow = { true }, revoke = { true }, quit = {}, scheduleCheckUp = { planned += it }, settleMs = 0, restartWaitMs = 1_500, closedForMs = 400, inCall = { calling },
    )

    @Test
    fun openPortStartsHelperWithoutWifi() = runTest {
        prepareAuto(); auto.offline = true; switch.networks.value = null
        val phone = CarPhone(portOpen = true)
        val setup = inCar(phone)
        setup.startAlone()
        assertEquals(DirectState.Running, setup.state.value)
        assertEquals(listOf("$OFFLINE_PORT pomocník"), phone.steps)
        assertEquals("bezdrátové ladění není potřeba", emptyList<Boolean>(), switch.changes)
    }

    /** Cizí Wi-Fi, kde se spustil přes pevný port, se nesmí stát známou: bezdrátové ladění tam nikdo nepovolil. */
    @Test
    fun openPortDoesNotMakeStrangeNetworkKnown() = runTest {
        prepareAuto(); auto.offline = true; switch.networks.value = "kavárna"
        val setup = inCar(CarPhone(portOpen = true))
        setup.startAlone()
        assertEquals(DirectState.Running, setup.state.value)
        assertFalse(auto.knows("kavárna"))
    }

    /** Po restartu telefonu je port zavřený a otevřít ho jde jen přes bezdrátové ladění. */
    @Test
    fun portOpensWithFirstStartOnKnownNetwork() = runTest {
        prepareAuto(); auto.offline = true; switch.networks.value = null
        val phone = CarPhone()
        val setup = inCar(phone)
        val waiting = launch { setup.startAlone() }
        testScheduler.advanceUntilIdle()
        assertEquals(emptyList<String>(), phone.steps)
        assertEquals(OfflineStart.WAITING, setup.offline.value)
        switch.networks.value = "doma"
        waiting.join()
        assertEquals("pomocník až po restartu ladění", listOf("2222 tcpip:$OFFLINE_PORT", "$OFFLINE_PORT pomocník"), phone.steps)
        assertEquals(listOf(true, false), switch.changes)
        assertEquals(OfflineStart.ON, setup.offline.value)
    }

    /** Telefon, který pevný port nedovolí, nesmí přijít o přímý záznam úplně. */
    @Test
    fun helperStartsEvenWhenPortDoesNotOpen() = runTest {
        prepareAuto(); auto.offline = true
        val phone = CarPhone(opens = false)
        val setup = inCar(phone)
        setup.startAlone()
        assertEquals(DirectState.Running, setup.state.value)
        assertEquals("2222 pomocník", phone.steps.last())
        assertEquals(OfflineStart.WAITING, setup.offline.value)
    }

    @Test
    fun switchOpensAndClosesPort() = runBlocking {
        prepareAuto()
        val phone = CarPhone().apply { helperRuns = true }
        val setup = inCar(phone)
        setup.setOffline(true).join()
        assertEquals(OfflineStart.ON, setup.offline.value)
        assertTrue(phone.portOpen); assertTrue(phone.helperRuns)
        setup.setOffline(false).join()
        assertEquals(OfflineStart.OFF, setup.offline.value)
        assertFalse(phone.portOpen)
        assertTrue("přes Wi-Fi se spustí znovu", phone.helperRuns)
        assertEquals("2222 pomocník", phone.steps.last())
    }

    /** Otevření portu pomocníka restartuje, nahrávaný hovor by se přerušil. */
    @Test
    fun portDoesNotOpenDuringCall() = runBlocking {
        prepareAuto(); calling = true
        val phone = CarPhone().apply { helperRuns = true }
        val setup = inCar(phone)
        setup.setOffline(true).join()
        assertEquals(emptyList<String>(), phone.steps)
        assertEquals(OfflineStart.WAITING, setup.offline.value)
        calling = false
        setup.checkUp()
        assertEquals(OfflineStart.ON, setup.offline.value)
    }

    @Test
    fun portIsClosedWithAutoStartAndWithDirectRecording() = runBlocking {
        prepareAuto(); auto.offline = true
        val phone = CarPhone(portOpen = true).apply { helperRuns = true }
        inCar(phone).setAutoStart(false).join()
        assertFalse(phone.portOpen); assertFalse(auto.offline)
        assertTrue("běžící záznam se vypnutím volby neztratí", phone.helperRuns)
        prepareAuto(); auto.offline = true; phone.portOpen = true; auto.portOpenedIn = switch.bootCount
        inCar(phone).turnOff().join()
        assertFalse(phone.portOpen); assertFalse(auto.offline)
    }

    /** Restart ladění chvíli trvá; kdo volbu mezitím vypne, nesmí mít port otevřený, až ladění naběhne. */
    @Test
    fun portStillOpeningIsClosedToo() = runBlocking {
        prepareAuto()
        val phone = CarPhone(opensAfterMs = 600)
        val setup = inCar(phone)
        val opening = setup.setOffline(true)
        withTimeout(5_000) { while (phone.steps.isEmpty()) delay(10) }
        setup.setOffline(false).join(); opening.join()
        delay(800)
        assertFalse(phone.portOpen); assertFalse(auto.offline)
    }

    /** Totéž při vypnutí celého přímého záznamu; to rozdělané spouštění zruší. */
    @Test
    fun turningOffClosesPortStillOpening() = runBlocking {
        prepareAuto()
        val phone = CarPhone(opensAfterMs = 600)
        val setup = inCar(phone)
        setup.setOffline(true)
        withTimeout(5_000) { while (phone.steps.isEmpty()) delay(10) }
        setup.turnOff().join()
        delay(800)
        assertFalse(phone.portOpen)
    }

    /** Přepnutí USB ladění restartuje a port na okamžik zmizí; zavřený tím není. */
    @Test
    fun portIsClosedEvenWhenUsbJustSwitched() = runBlocking {
        prepareAuto(); auto.offline = true
        val phone = CarPhone(portOpen = true, opensAfterMs = 600).apply { portOpen = false; openLater() }
        inCar(phone).setOffline(false).join()
        delay(800)
        assertFalse(phone.portOpen)
    }

    /** Bez ladění USB port neposlouchá, telefon si ho ale pamatuje a s laděním ho zase otevře. */
    @Test
    fun portThatComesBackLaterIsClosedThen() = runBlocking {
        prepareAuto(); auto.offline = true
        val phone = CarPhone(portOpen = true).apply { portOpen = false }
        val setup = inCar(phone)
        setup.setOffline(false).join()
        assertEquals("zavření zatím není jisté", OfflineStart.STILL_OPEN, setup.offline.value)
        assertTrue(portWarning)
        phone.portOpen = true
        setup.refresh()
        assertFalse(phone.portOpen); assertFalse(portWarning)
        assertEquals(OfflineStart.OFF, setup.offline.value)
        assertNull(auto.portOpenedIn)
    }

    /** Vypnutý záznam: port se ohlásí a plánovaná kontrola ho hlídá dál, i když už nemá co spouštět. */
    @Test
    fun turnedOffRecordingStillWatchesOpenPort() = runBlocking {
        prepareAuto(); auto.offline = true
        val phone = CarPhone(portOpen = true).apply { portOpen = false }
        val setup = inCar(phone)
        setup.turnOff().join()
        assertTrue(portWarning); assertTrue(planned.last())
        phone.portOpen = true
        setup.checkUp()
        assertFalse(phone.portOpen); assertFalse(portWarning); assertFalse(planned.last())
    }

    /** Telefon klíč zapomněl: zavřít port nejde, upozornit stačí jednou a nezkouší se to pořád dokola. */
    @Test
    fun refusedClosingIsReportedOnce() = runBlocking {
        prepareAuto(); auto.offline = true
        val phone = CarPhone(portOpen = true, forgotKey = true)
        val setup = inCar(phone)
        setup.turnOff().join()
        assertTrue(portWarning)
        val tries = phone.steps.size
        setup.refresh(); setup.refresh()
        assertEquals(tries, phone.steps.size)
        assertEquals(1, portWarnings)
        assertEquals(OfflineStart.STILL_OPEN, setup.offline.value)
    }

    /** Dodatečné zavření ukončí i pomocníka; na známé Wi-Fi se musí spustit znovu. */
    @Test
    fun helperReturnsAfterLateClosing() = runBlocking {
        prepareAuto()
        val phone = CarPhone(portOpen = true).apply { helperRuns = true }
        val setup = inCar(phone)
        setup.refresh()
        assertFalse(phone.portOpen)
        withTimeout(8_000) { while (!phone.helperRuns) delay(50) }
    }

    /** Vypnuté automatické spouštění se nesmí ztratit, když proces skončí ještě během hovoru. */
    @Test
    fun autoStartIsOffEvenWhileClosingWaitsForCall() = runBlocking {
        prepareAuto(); auto.offline = true; calling = true
        val phone = CarPhone(portOpen = true).apply { helperRuns = true }
        val turning = inCar(phone).setAutoStart(false)
        delay(300)
        assertFalse(auto.isOn); assertTrue(phone.portOpen)
        calling = false
        turning.join()
        assertFalse(phone.portOpen)
    }

    /** Proces skončil uprostřed zavírání: volba je vypnutá, port ale otevřený. */
    @Test
    fun interruptedClosingIsFinishedAfterRestart() = runBlocking {
        prepareAuto()
        val phone = CarPhone(portOpen = true)
        val setup = inCar(phone)
        setup.refresh()
        assertFalse(phone.portOpen); assertFalse(portWarning)
        assertEquals(OfflineStart.OFF, setup.offline.value)
    }

    /** Přepnutí USB těsně po zavření ladění s portem vrátí; jedno zmizení ještě neznamená zavřeno. */
    @Test
    fun portReturningRightAfterClosingIsClosedAgain() = runBlocking {
        prepareAuto(); auto.offline = true
        val phone = CarPhone(portOpen = true).apply { ignoredClosings = 1 }
        inCar(phone).setOffline(false).join()
        delay(800)
        assertFalse(phone.portOpen); assertFalse(portWarning)
    }

    /** Kdo volbu nemá, nesmí při vypnutí automatického spouštění čekat na konec hovoru. */
    @Test
    fun autoStartTurnsOffDuringCallWithoutPort() = runBlocking {
        prepareAuto(); calling = true
        val phone = CarPhone().apply { helperRuns = true }
        withTimeout(2_000) { inCar(phone).setAutoStart(false).join() }
        assertFalse(auto.isOn)
        assertEquals(emptyList<String>(), phone.steps)
    }

    /** Hledání portu trvá i vteřiny; hovor, který mezitím začal, se nesmí přerušit. */
    @Test
    fun callStartedMeanwhileKeepsItsHelper() = runBlocking {
        prepareAuto()
        val phone = CarPhone(onSearch = { calling = true }).apply { helperRuns = true }
        val setup = inCar(phone)
        val opening = setup.setOffline(true)
        withTimeout(5_000) { opening.join() }
        assertEquals(emptyList<String>(), phone.steps)
        assertTrue(phone.helperRuns)
        assertEquals(DirectState.Running, setup.state.value)
    }

    /** V autě naběhne ladění třeba až po minutě a síť se přitom nezmění. */
    @Test
    fun helperStartsWhenPortAppearsLater() = runTest {
        prepareAuto(); auto.offline = true; switch.networks.value = null
        val phone = CarPhone(portOpen = true).apply { portOpen = false }
        val setup = inCar(phone)
        val starting = launch { setup.startAlone() }
        kotlin.concurrent.thread { Thread.sleep(1_800); phone.portOpen = true }
        starting.join()
        assertEquals(DirectState.Running, setup.state.value)
    }

    /** Telefon, který port jednou neotevřel, nesmí při každé kontrole přijít o běžícího pomocníka. */
    @Test
    fun refusedPortDoesNotReplaceRunningHelper() = runBlocking {
        prepareAuto(); auto.offline = true
        val phone = CarPhone(opens = false).apply { helperRuns = true }
        val setup = inCar(phone)
        setup.checkUp()
        val before = phone.steps.size
        assertTrue(before > 0)
        setup.checkUp()
        assertEquals(before, phone.steps.size)
    }

    /** Síť, na které port otevřelo bezdrátové ladění, je ověřená; po restartu telefonu se na ní má záznam spustit sám. */
    @Test
    fun networkThatOpenedPortBecomesKnown() = runBlocking {
        prepareAuto(); auto.offline = true; switch.networks.value = "chata"
        val setup = inCar(CarPhone())
        setup.start(); setup.reach<DirectState.Running>()
        assertTrue(auto.knows("chata"))
    }

    /** Port, o kterém si uživatel myslí, že je zavřený, nesmí zůstat otevřený potichu. */
    @Test
    fun portThatStaysOpenIsReported() = runBlocking {
        prepareAuto(); auto.offline = true
        val setup = inCar(CarPhone(portOpen = true, opens = false))
        setup.setOffline(false).join()
        assertTrue("nové spuštění pomocníka upozornění nesmaže", portWarning)
        assertEquals(OfflineStart.STILL_OPEN, setup.offline.value)
    }

    /** Zavření portu pomocníka ukončí, nahrávaný hovor by se přerušil. */
    @Test
    fun portClosesAfterCall() = runBlocking {
        prepareAuto(); auto.offline = true; calling = true
        val phone = CarPhone(portOpen = true).apply { helperRuns = true }
        val closing = inCar(phone).setOffline(false)
        delay(500)
        assertTrue(phone.helperRuns); assertTrue(phone.portOpen)
        calling = false
        closing.join()
        assertFalse(phone.portOpen); assertFalse(auto.offline)
    }

    /** Po restartu telefonu ladění na portu neposlouchá; kdo tam je, nesmí dostat podpis ani klíč pomocníka. */
    @Test
    fun strangerOnPortAfterRebootGetsNothing() = runTest {
        prepareAuto(); auto.offline = true
        val phone = CarPhone(portOpen = true)
        switch.bootCount++
        val setup = inCar(phone)
        setup.startAlone()
        assertEquals(DirectState.Running, setup.state.value)
        assertEquals(listOf("2222 pomocník"), phone.steps)
        assertEquals(OfflineStart.WAITING, setup.offline.value)
    }

    /** Klíč podepisuje otisk, který si ladění vymyslelo; podpis musí odpovídat běžnému SHA-1 s RSA. */
    @Test
    fun signedTokenIsSha1Signature() {
        val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val data = "cokoli".toByteArray()
        val token = java.security.MessageDigest.getInstance("SHA-1").digest(data)
        val signature = javax.crypto.Cipher.getInstance("RSA/ECB/PKCS1Padding").run { init(javax.crypto.Cipher.ENCRYPT_MODE, keys.private); doFinal(AdbKey.digestInfo(token)) }
        assertTrue(java.security.Signature.getInstance("SHA1withRSA").run { initVerify(keys.public); update(data); verify(signature) })
    }

    private fun turningOff(revoke: (DirectEndpoint) -> Boolean) = DirectSetup(
        store, Phone(), notifier, CoroutineScope(SupervisorJob() + Dispatchers.Default), { "x" }, auto, switch,
        ping = { true }, allow = { true }, revoke = revoke, quit = {},
    )

    /** Pomocník po restartu neběží a právo odebrat nemůže; vypnout přímý záznam musí jít i tak. */
    @Test
    fun turningOffWorksWithoutHelper() = runBlocking {
        prepareAuto(); events.clear()
        val setup = turningOff { false }
        setup.turnOff().join()
        assertFalse(store.isSetUp)
        assertFalse(auto.isOn)
        assertEquals(DirectState.Off, setup.state.value)
        assertEquals("zůstalo právo, uživatel o tom ví", listOf("právo zůstalo"), events)
    }

    /** Vypnutí samostatného spouštění právo nechá, ruční spuštění jím zapíná ladění; odebere ho až vypnutí záznamu. */
    @Test
    fun permissionIsRevokedWithDirectRecordingOnly() = runBlocking {
        var revoked = 0
        prepareAuto(); events.clear()
        val setup = turningOff { revoked++; switch.allowed = false; true }
        setup.setAutoStart(false).join()
        assertEquals(0, revoked)
        setup.turnOff().join()
        assertEquals(1, revoked)
        assertEquals(DirectState.Off, setup.state.value)
        assertTrue(events.isEmpty())
    }
}
