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
import kotlinx.coroutines.flow.MutableStateFlow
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
    }

    private var lastMessage = ""
    private var offeredWifi = false
    private val notifier = object : DirectNotifier {
        override fun askForCode() { events += "kód" }
        override fun showDirectResult(ok: Boolean, message: String, offerWifi: Boolean) {
            events += if (ok) "běží" else "chyba"; lastMessage = message; offeredWifi = offerWifi
        }
        override fun clearDirect() { events += "pryč" }
    }

    private val auto by lazy { DirectAuto(tmp.root) }
    private val switch = object : DebuggingSwitch {
        override var allowed = false
        val changes = mutableListOf<Boolean>()
        override var isOn = false
            set(on) { field = on; changes += on }
        override val pairingExpires = true
        override var usbOn = true
        override val developerOn = true
        override val networks = MutableStateFlow<String?>("v2:doma")
        /** Ladění USB je vypnuté, pomocník bez bezdrátového nežije. */
        var needed = false
        override fun network() = networks.value
    }
    private val planned = mutableListOf<Boolean>()
    /** Starší pomocník oprávnění dát neumí. */
    private var oldHelper = false

    private fun setup(phone: PhoneDebugging, scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default), codeWaitMs: Long = 60_000) = DirectSetup(
        store, phone, notifier, scope, { "/data/app/x/base.apk" }, auto, switch, ping = { running },
        allow = { if (!oldHelper) switch.allowed = true; !oldHelper },
        revoke = { switch.allowed = false; true },
        quit = {},
        codeWaitMs = codeWaitMs, wifiSettleMs = 0,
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
        // Starší verze šifrovala bez AAD; DirectStore ji musí zpětně přečíst a označit klíč k výměně.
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
        switch.networks.value = "v2:kavárna"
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
        switch.networks.value = "v2:kavárna"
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
    private fun prepareAuto() { store.save(DirectEndpoint(1, ByteArray(32))); auto.turnOn(); auto.connected("v2:doma"); switch.allowed = true; running = true }
    /** Dokud se pomocník nespustí znovu, neodpovídá. */
    private fun afterRestart(phone: PhoneDebugging) = DirectSetup(
        store, phone, notifier, CoroutineScope(SupervisorJob() + Dispatchers.Default), { "x" }, auto, switch, ping = { running && it.port == 4321 && !(switch.needed && !switch.isOn) }, allow = { true },
        revoke = { switch.allowed = false; true }, quit = {},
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
        prepareAuto(); switch.networks.value = "v2:kavárna"
        val setup = afterRestart(restarted())
        val waiting = launch { setup.startAlone() }
        testScheduler.advanceUntilIdle()
        assertEquals(emptyList<Boolean>(), switch.changes)
        switch.networks.value = "v2:doma"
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
        auto.turnOn(); auto.connected("v2:doma"); switch.allowed = false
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
        assertTrue(auto.knows("v2:doma"))
        setup.turnOff(); setup.reach<DirectState.Off>()
        assertEquals(AutoStart.OFF, setup.autoStart.value)
        assertFalse(auto.knows("v2:doma"))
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
        prepareAuto(); switch.networks.value = "v2:kavárna"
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
        switch.networks.value = "v2:kavárna"
        testScheduler.advanceTimeBy(3_600_000)
        assertEquals(emptyList<Boolean>(), switch.changes)
        assertFalse(auto.knows("v2:kavárna"))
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
        val second = afterRestart(restarted())
        second.recover()
        assertEquals(listOf(false), switch.changes)
        assertFalse(auto.leftOn)
        // M7: opakované volání recover() na téže instanci už podruhé nezasáhne do ladění.
        auto.leftOn = true
        second.recover()
        assertEquals("druhé recover() na stejné instanci je no-op", listOf(false), switch.changes)
    }

    /** Spojení párování neprodlouží, ladění by se zapínalo zbytečně. */
    @Test
    fun runningHelperIsLeftAlone() = runTest {
        prepareAuto(); store.save(DirectEndpoint(4321, ByteArray(32)))
        auto.connected("v2:doma"); File(tmp.root, "direct.networks").setLastModified(0)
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
        switch.networks.value = "v2:doma"
        setup.checkUp()
        assertEquals(DirectState.Running, setup.state.value)
    }

    @Test
    fun networkIsRecognizedByExactFingerprintOnly() {
        auto.connected("v2:a/1"); auto.connected("v2:b")
        assertTrue(auto.knows("v2:a/1")); assertTrue(auto.knows("v2:b"))
        assertFalse("slabý IPv4 fallback bez prefixu nesmí projít", auto.knows("v2:b/7"))
        assertFalse("jiný router se stejnou adresou", auto.knows("v2:a/2"))
        assertFalse("router ještě není známý", auto.knows("v2:a"))
    }

    @Test
    fun failedRestartKeepsRunningHelper() = runBlocking {
        store.save(DirectEndpoint(1, ByteArray(32)))
        val setup = setup(Phone(debugging = false))
        setup.start().join()
        assertEquals(DirectState.Running, setup.state.value)
        assertEquals(listOf("chyba"), events)
    }

    /** H6: Selhání odebrání WRITE_SECURE_SETTINGS při turnOff() zachová endpoint a zobrazí upozornění. */
    @Test
    fun failedRevokeOnTurnOffKeepsEndpointAndReportsWarning() = runBlocking {
        switch.allowed = true
        store.save(DirectEndpoint(4321, ByteArray(32)))
        val setup = DirectSetup(
            store, Phone(), notifier, CoroutineScope(SupervisorJob() + Dispatchers.Default), { "x" }, auto, switch,
            ping = { true }, allow = { true }, revoke = { false }, quit = {},
        )
        setup.turnOff().join()
        assertTrue("endpoint zůstane pro opakování", store.isSetUp)
        assertTrue(setup.state.value is DirectState.Failed)
        assertTrue("upozornění na neodebrané oprávnění", "oprávnění" in lastMessage)
    }

    /** Vypnutí automatického spouštění i celého přímého záznamu odebere WRITE_SECURE_SETTINGS. */
    @Test
    fun disablingAutoStartOrTurningOffRevokesPermission() = runBlocking {
        var revoked = 0
        switch.allowed = true
        store.save(DirectEndpoint(1, ByteArray(32)))
        val setup = DirectSetup(
            store, Phone(), notifier, CoroutineScope(SupervisorJob() + Dispatchers.Default), { "x" }, auto, switch,
            ping = { true }, allow = { true }, revoke = { revoked++; switch.allowed = false; true }, quit = {},
        )
        setup.setAutoStart(false).join()
        assertEquals(1, revoked)

        switch.allowed = true
        store.save(DirectEndpoint(1, ByteArray(32)))
        setup.turnOff().join()
        assertEquals(2, revoked)
        assertFalse(store.isSetUp)
    }

    /** M5 & M6: Staré v1 otisky se ignorují, slabá obecná IPv4 síť (192.168.1.1/24 + veřejný DNS) se neukládá jako důvěryhodná. */
    @Test
    fun legacyV1FingerprintsAreIgnoredAndWeakIpv4IsNotTrusted() {
        File(tmp.root, "direct.networks").writeText("0123456789abcdef\n0123456789abcdef/fedcba9876543210\n")
        assertFalse("staré v1 otisky se nepočítají", auto.hasNetworks)
        assertFalse(auto.knows("0123456789abcdef"))

        val gw = listOf(java.net.InetAddress.getByName("192.168.1.1"))
        val pfx24 = listOfNotNull(networkPrefix(java.net.InetAddress.getByName("192.168.1.42"), 24))
        val weak = wifiFingerprint(gw, emptyList(), gw[0], listOf(java.net.InetAddress.getByName("8.8.8.8")), null, pfx24)!!
        assertTrue(weak.startsWith(DirectAuto.WEAK_PREFIX))
        val privateDns = wifiFingerprint(gw, emptyList(), gw[0], gw, null, pfx24, privateDns = "dns.example")!!
        assertTrue(privateDns.startsWith(DirectAuto.WEAK_PREFIX))
        auto.connected(weak)
        assertFalse("obecná 192.168.1.1 bez IPv6/domény/vlastního DNS nesmí být důvěryhodná", auto.hasNetworks)
        assertFalse(auto.knows(weak))
    }

    /** Dvě různé Wi-Fi na 192.168.1.1 se rozliší podle DNS a prefixů; změna klientské IP v téže podsíti otisk nemění. */
    @Test
    fun wifiFingerprintDistinguishesSameGatewayAndStaysStableAcrossClientIpChanges() {
        val gw = listOf(java.net.InetAddress.getByName("192.168.1.1"))
        val pfxHome1 = listOfNotNull(
            networkPrefix(java.net.InetAddress.getByName("192.168.1.42"), 24),
            networkPrefix(java.net.InetAddress.getByName("2001:db8:1:2::cafe"), 64),
        )
        val pfxHome2 = listOfNotNull(
            networkPrefix(java.net.InetAddress.getByName("192.168.1.99"), 24),
            networkPrefix(java.net.InetAddress.getByName("2001:db8:1:2::beef"), 64),
        )
        val home1 = wifiFingerprint(gw, emptyList(), gw[0], listOf(java.net.InetAddress.getByName("1.1.1.1")), "home.lan", pfxHome1)!!
        val home2 = wifiFingerprint(gw, emptyList(), gw[0], listOf(java.net.InetAddress.getByName("1.1.1.1")), "home.lan", pfxHome2)!!
        val cafe = wifiFingerprint(gw, emptyList(), gw[0], listOf(java.net.InetAddress.getByName("8.8.8.8")), "home.lan", pfxHome1)!!
        val otherPrefix = wifiFingerprint(
            gw, emptyList(), gw[0], listOf(java.net.InetAddress.getByName("1.1.1.1")), "home.lan",
            listOfNotNull(networkPrefix(java.net.InetAddress.getByName("192.168.1.42"), 16)),
        )!!
        assertTrue(home1.startsWith(DirectAuto.FINGERPRINT_VERSION))
        assertEquals("stejná síť při jiné klientské IP", home1, home2)
        assertFalse("jiný DNS nesmí kolidovat", home1 == cafe)
        assertFalse("jiná maska podsítě nesmí kolidovat", home1 == otherPrefix)
    }
}
