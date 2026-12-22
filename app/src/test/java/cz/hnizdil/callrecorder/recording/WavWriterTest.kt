package cz.hnizdil.callrecorder.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WavWriterTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun closeWritesCorrectHeader() {
        val file = tmp.newFile("a.wav")
        WavWriter(file).use { it.write(sine(16_000), 16_000) }
        assertEquals(44L + 32_000, file.length())
        assertEquals(36 + 32_000, file.leInt(4))
        assertEquals(32_000, file.leInt(40))
        assertEquals(16_000, file.leInt(24))
    }

    @Test
    fun headerIsWrittenImmediately() {
        val file = tmp.newFile("b.wav")
        val writer = WavWriter(file)
        assertEquals(44L, file.length())
        writer.close()
    }

    @Test
    fun repairHeaderFixesCrashedFile() {
        val file = tmp.newFile("c.wav").writeCrashedWav(32_000)
        assertTrue(WavWriter.repairHeader(file))
        assertEquals(36 + 32_000, file.leInt(4))
        assertEquals(32_000, file.leInt(40))
    }

    @Test
    fun repairHeaderWithoutDataReturnsFalse() {
        val file = tmp.newFile("d.wav").writeCrashedWav(0)
        assertFalse(WavWriter.repairHeader(file))
    }

    @Test
    fun repairHeaderTruncatesOddByte() {
        val file = tmp.newFile("e.wav").writeCrashedWav(32_001)
        assertTrue(WavWriter.repairHeader(file))
        assertEquals(44L + 32_000, file.length())
        assertEquals(32_000, file.leInt(40))
    }

    @Test
    fun bufferedWritesAndRawPcmBytesRoundTripAcrossMultipleBuffers() {
        val file = tmp.newFile("buf.wav")
        val part1 = ShortArray(40_000) { ((it * 13) % 20_000 - 10_000).toShort() } // 80 KB > 64 KB buffer
        val part2 = ShortArray(35_000) { ((it * 29) % 20_000 - 10_000).toShort() } // 70 KB
        val rawBytes = ByteArray(part2.size * 2)
        for (i in part2.indices) {
            rawBytes[2 * i] = part2[i].toByte()
            rawBytes[2 * i + 1] = (part2[i].toInt() shr 8).toByte()
        }
        WavWriter(file, 16_000, channels = 2).use { wav ->
            wav.write(part1, part1.size)
            wav.writePcmBytes(rawBytes, 0, rawBytes.size)
        }
        val expectedBytes = (part1.size + part2.size) * 2
        assertEquals(44L + expectedBytes, file.length())
        assertEquals(expectedBytes, file.leInt(40))
        WavSource(file).use { src ->
            val all = ShortArray(part1.size + part2.size)
            var offset = 0
            val chunk = ShortArray(4096)
            while (true) {
                val n = src.read(chunk)
                if (n <= 0) break
                System.arraycopy(chunk, 0, all, offset, n)
                offset += n
            }
            assertEquals(all.size, offset)
            assertTrue((part1 + part2).contentEquals(all))
        }
    }

    /** M10: Časové spláchnutí (250 ms) zapíše krátký záznam na disk ještě před close(), takže pád nepřijde o audio. */
    @Test
    fun periodicFlushPersistsShortRecordingBeforeClose() {
        val file = tmp.newFile("crash.wav")
        var nowNs = 0L
        val writer = WavWriter(file, 16_000, channels = 1, flushIntervalMs = 250L, nanoClock = { nowNs })
        val chunk = sine(1_600) // 3 200 B << 64 KB
        writer.write(chunk, chunk.size)
        nowNs += 300_000_000L // 300 ms
        writer.write(chunk, chunk.size)
        // Bez volání close() simulujeme pád procesu: data musí být už na disku a repairHeader je zachrání.
        assertEquals(44L + 6_400, file.length())
        assertTrue(WavWriter.repairHeader(file))
        assertEquals(6_400, file.leInt(40))
        runCatching { writer.close() }
    }

    /** L1: Stereo WAV useknutý v půlce rámce (lichý počet vzorků) se zarovná na 4 bajty (blockAlign). */
    @Test
    fun repairHeaderAlignsStereoToFourByteBlockAlign() {
        val file = tmp.newFile("stereo-cut.wav")
        WavWriter(file, 16_000, channels = 2).use { it.write(sine(16_000), 16_000) }
        // Přidáme 2 neúplné bajty (půl stereo rámce) → délka dat = 32_002, repairHeader musí zkrátit na 32_000.
        file.appendBytes(byteArrayOf(1, 2))
        assertEquals(44L + 32_002, file.length())
        assertTrue(WavWriter.repairHeader(file))
        assertEquals(44L + 32_000, file.length())
        assertEquals(32_000, file.leInt(40))
    }

    /** H1: close() propaguje chybu flush() a zároveň zavře podkladový soubor. */
    @Test
    fun closePropagatesFlushFailure() {
        val file = tmp.newFile("fail.wav")
        val writer = object : WavWriter(file) {
            override fun flush() { throw java.io.IOException("disk plný") }
        }
        val thrown = runCatching { writer.close() }.exceptionOrNull()
        assertTrue(thrown is java.io.IOException)
    }
}
