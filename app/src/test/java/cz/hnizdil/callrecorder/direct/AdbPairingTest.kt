package cz.hnizdil.callrecorder.direct

import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.math.BigInteger
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbPairingTest {
    private val a = "a".toByteArray()
    private val b = "b".toByteArray()

    private fun keys(clientCode: String, serverCode: String): Pair<ByteArray, ByteArray> {
        val client = Spake2(Spake2.Role.CLIENT, a, b, clientCode.toByteArray())
        val server = Spake2(Spake2.Role.SERVER, b, a, serverCode.toByteArray())
        return client.key(server.message)!! to server.key(client.message)!!
    }

    @Test
    fun sameCodeGivesSameKeyAndOtherCodeDoesNot() {
        repeat(5) { i ->
            val (x, y) = keys("12345$i", "12345$i")
            assertArrayEquals(x, y)
            assertEquals(64, x.size)
        }
        val (x, y) = keys("123456", "123457")
        assertFalse(x.contentEquals(y))
    }

    /** Známé hodnoty křivky: dvojnásobek základního bodu a násobek řádem. */
    @Test
    fun curveArithmeticMatchesKnownValues() {
        assertEquals("5866666666666666666666666666666666666666666666666666666666666666", Ed25519.BASE.encode().toHexString())
        assertEquals("c9a3f86aae465f0e56513864510f3997561fa2c9e85ea21dc2292309f3cd6022", (Ed25519.BASE * BigInteger.TWO).encode().toHexString())
        assertEquals("01" + "00".repeat(31), (Ed25519.BASE * Ed25519.ORDER).encode().toHexString())
        assertNull(Ed25519.decode(ByteArray(32).also { it[0] = 2 }))
        assertNull(Ed25519.decode(ByteArray(31)))
    }

    private fun pair(clientCode: String, serverCode: String): Pair<ByteArray, ByteArray> {
        val toServer = PipedOutputStream(); val serverIn = PipedInputStream(toServer, 20_000)
        val toClient = PipedOutputStream(); val clientIn = PipedInputStream(toClient, 20_000)
        val server = CompletableFuture.supplyAsync {
            try { AdbPairing.serve(serverIn, toClient, serverCode.toByteArray(), "telefon".toByteArray()) } finally { toClient.close() }
        }
        val mine = AdbPairing.run(clientIn, toServer, clientCode.toByteArray(), "muj klic".toByteArray())
        return mine to server.get(10, TimeUnit.SECONDS)
    }

    @Test
    fun bothSidesLearnTheOther() {
        val (phone, app) = pair("123456", "123456")
        assertTrue(String(phone).trimEnd('\u0000').endsWith("telefon"))
        assertEquals("muj klic", String(app.copyOfRange(1, app.size)).trimEnd('\u0000'))
        assertEquals(8192, app.size)
    }

    @Test
    fun wrongCodeIsReported() {
        assertThrows(WrongPairingCode::class.java) {
            try { pair("123456", "654321") } catch (e: ExecutionException) { throw e.cause!! }
        }
    }

    /** Kanonická validace bodů a skalárů: odmítne y >= P, nulové x se znaménkem 1 i body malého řádu. */
    @Test
    fun spake2RejectsNonCanonicalPointsScalarsAndIdentitySharedSecret() {
        // y = P (2^255 - 19): nekanonické kódování.
        val yEqP = ByteArray(32) { 0xff.toByte() }.apply { this[0] = 0xed.toByte(); this[31] = 0x7f.toByte() }
        assertNull(Ed25519.decode(yEqP))

        // y = 1 (x = 0) se znaménkovým bitem 1: nekanonické kódování bodu (0, 1).
        val zeroXNegSign = ByteArray(32).apply { this[0] = 1; this[31] = 0x80.toByte() }
        assertNull(Ed25519.decode(zeroXNegSign))

        // Skalár >= ORDER není kanonický, skalár = 1 je kanonický.
        val oneScalar = ByteArray(32).apply { this[0] = 1 }
        assertTrue(Ed25519.isCanonicalScalar(oneScalar))
        val nonCanonicalScalar = ByteArray(32) { 0xff.toByte() }
        assertFalse(Ed25519.isCanonicalScalar(nonCanonicalScalar))

        // Zpráva rovnající se N * w dá (point - N*w) = neutrální bod → sharedPoint je identita → odmítnuto.
        val password = "123456".toByteArray()
        val client = Spake2(Spake2.Role.CLIENT, a, b, password)
        val pwHash = java.security.MessageDigest.getInstance("SHA-512").digest(password)
        val pwScalar = (0..2).fold(Ed25519.scalar(pwHash)) { s, bit ->
            if (s.testBit(bit)) s + Ed25519.ORDER.shiftLeft(bit) else s
        }
        val nPoint = Ed25519.decode("10e3df0ae37d8e7a99b5fe74b44672103dbddcbd06af680d71329a11693bc778".hexToByteArray())!!
        val degenerateServerMsg = (nPoint * pwScalar).encode()
        assertNull("neutrální sdílený bod se musí odmítnout", client.key(degenerateServerMsg))
    }
}
