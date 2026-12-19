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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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

    private inner class Phone(val code: String = "123456", val known: Boolean = true, val debugging: Boolean = true, val answer: String = "PORT 4321\n") : PhoneDebugging {
        var paired = false
        lateinit var command: String
        var window: Int? = 1111
        override suspend fun pairingPort(timeoutMs: Long) = window
        override suspend fun connectionPort() = if (debugging) 2222 else null
        override fun pair(port: Int, code: String) { assertEquals(window, port); if (code != this.code) throw WrongPairingCode(); paired = true }
        override fun shell(port: Int, command: String, until: (String) -> Boolean): String {
            assertEquals(2222, port)
            if (!known && !paired) throw NotPaired()
            this.command = command
            return answer
        }
    }

    private val notifier = object : DirectNotifier {
        override fun askForCode() { events += "kód" }
        override fun showDirectResult(ok: Boolean, message: String) { events += if (ok) "běží" else "chyba" }
        override fun clearDirect() { events += "pryč" }
    }

    private fun setup(phone: PhoneDebugging) =
        DirectSetup(store, phone, notifier, CoroutineScope(SupervisorJob() + Dispatchers.Default), { "/data/app/x/base.apk" }, ping = { running })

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
}
