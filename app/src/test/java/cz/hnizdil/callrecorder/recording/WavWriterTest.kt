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
}
