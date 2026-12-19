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
}
