package cz.hnizdil.callrecorder.direct

import java.io.DataInputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AdbConnectionTest {
    private class Packet(val command: String, val arg0: Int, val arg1: Int, val data: ByteArray)

    private fun DataInputStream.packet(): Packet {
        val header = ByteBuffer.wrap(ByteArray(24).also(::readFully)).order(ByteOrder.LITTLE_ENDIAN)
        val command = header.getInt()
        val arg0 = header.getInt()
        val arg1 = header.getInt()
        val size = header.getInt()
        val name = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(command).array().decodeToString()
        return Packet(name, arg0, arg1, ByteArray(size).also(::readFully))
    }

    private fun OutputStream.packet(command: String, arg0: Int, arg1: Int, data: ByteArray = ByteArray(0)) {
        val code = ByteBuffer.wrap(command.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).getInt()
        write(
            ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(code).putInt(arg0).putInt(arg1).putInt(data.size).putInt(data.sumOf { it.toInt() and 0xFF }).putInt(code.inv())
                .array() + data,
        )
        flush()
    }

    /**
     * Tajemství pro příkaz jde na jeho vstup, ne do textu příkazu (ten adbd zapisuje do logu),
     * a až když adbd potvrdí otevření proudu – dřív by ho zahodil.
     */
    @Test
    fun inputIsWrittenAfterStreamOpens() {
        val toPhone = PipedInputStream(1 shl 16)
        val fromApp = PipedOutputStream(toPhone)
        val toApp = PipedInputStream(1 shl 16)
        val fromPhone = PipedOutputStream(toApp)
        val seen = mutableListOf<Packet>()
        val phone = thread {
            val input = DataInputStream(toPhone)
            seen += input.packet() // CNXN
            fromPhone.packet("STLS", 0x01000000, 0)
            seen += input.packet() // STLS
            fromPhone.packet("CNXN", 0x01000001, 4096, "device::\u0000".toByteArray())
            seen += input.packet() // OPEN
            fromPhone.packet("OKAY", 77, 1)
            seen += input.packet() // WRTE se vstupem
            fromPhone.packet("OKAY", 77, 1)
            fromPhone.packet("WRTE", 77, 1, "PORT 4321\n".toByteArray())
            seen += input.packet() // OKAY
            seen += input.packet() // CLSE
        }
        val output = AdbConnection.open(toApp, fromApp, { throw AssertionError("přes TLS se nepodepisuje") }) { toApp to fromApp }
            .shell("spust", "tajne\n".toByteArray()) { it.contains("PORT") }
        phone.join(5_000)
        assertEquals("PORT 4321\n", output)
        val open = seen[2]
        assertEquals("OPEN", open.command)
        assertEquals("shell:spust\u0000", open.data.decodeToString())
        val write = seen[3]
        assertEquals("WRTE", write.command)
        assertEquals("do proudu, který telefon ohlásil", 77, write.arg1)
        assertEquals("tajne\n", write.data.decodeToString())
        assertEquals(listOf("OKAY", "CLSE"), seen.drop(4).map { it.command })
    }

    /** Pevný port nabízí místo TLS podpis; [again]: podpis neznámého klíče ladění odmítne novou výzvou. */
    private fun overPlainPort(again: Boolean): List<Packet> {
        val toPhone = PipedInputStream(1 shl 16)
        val fromApp = PipedOutputStream(toPhone)
        val toApp = PipedInputStream(1 shl 16)
        val fromPhone = PipedOutputStream(toApp)
        val seen = mutableListOf<Packet>()
        val token = ByteArray(20) { it.toByte() }
        fromPhone.packet("AUTH", 1, 0, token)
        if (again) fromPhone.packet("AUTH", 1, 0, token) else fromPhone.packet("CNXN", 0x01000001, 4096, "device::\u0000".toByteArray())
        AdbConnection.open(toApp, fromApp, { it.reversedArray() }) { throw AssertionError("TLS se nenabízí") }
        val input = DataInputStream(toPhone)
        repeat(2) { seen += input.packet() }
        return seen
    }

    @Test
    fun plainPortIsOpenedWithSignature() {
        val signature = overPlainPort(again = false)[1]
        assertEquals("AUTH", signature.command)
        assertEquals("podpis, ne nový klíč: ten by na telefonu otevřel dotaz", 2, signature.arg0)
        assertEquals((19 downTo 0).toList(), signature.data.map { it.toInt() })
    }

    /** Bezdrátové ladění nabízí vždy TLS; kdo na něm chce podpis, vydává se za telefon. */
    @Test
    fun wirelessPortGetsNoSignature() {
        val fromPhone = java.io.ByteArrayOutputStream().apply { packet("AUTH", 1, 0, ByteArray(20)) }
        val sent = java.io.ByteArrayOutputStream()
        val e = assertThrows(java.io.IOException::class.java) { AdbConnection.open(fromPhone.toByteArray().inputStream(), sent, null) { throw AssertionError("bez TLS") } }
        assertEquals("Ladění nenabízí bezpečné spojení", e.message)
        assertEquals(1, String(sent.toByteArray(), Charsets.ISO_8859_1).split("CNXN").size - 1)
        assertEquals(false, "AUTH" in String(sent.toByteArray(), Charsets.ISO_8859_1))
    }

    /** Podepisuje se jen výzva v podobě, v jaké ji ladění posílá. */
    @Test
    fun onlyTokenIsSigned() {
        val fromPhone = java.io.ByteArrayOutputStream().apply { packet("AUTH", 1, 0, ByteArray(32)) }
        assertThrows(java.io.IOException::class.java) {
            AdbConnection.open(fromPhone.toByteArray().inputStream(), java.io.ByteArrayOutputStream(), { throw AssertionError("nemá se podepsat") }) { throw AssertionError("bez TLS") }
        }
    }

    @Test
    fun unknownKeyIsNotPaired() {
        assertThrows(NotPaired::class.java) { overPlainPort(again = true) }
    }
}
