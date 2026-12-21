package cz.hnizdil.callrecorder.recording

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChannelLevelsTest {
    @get:Rule val tmp = TemporaryFolder()

    /** Dvě sekundy: v první je silnější 1. kanál, v druhé 2. kanál. */
    private fun stereoWav(): File {
        val loud = sine(16_000, amplitude = 4000)
        val quiet = sine(16_000, amplitude = 1000)
        val frames = ShortArray(64_000)
        for (i in 0 until 16_000) {
            frames[2 * i] = loud[i]; frames[2 * i + 1] = quiet[i]
            frames[32_000 + 2 * i] = quiet[i]; frames[32_000 + 2 * i + 1] = loud[i]
        }
        return File(tmp.root, "s.wav").also { f -> WavWriter(f, 16_000, 2).use { it.write(frames, frames.size) } }
    }

    private fun ChannelLevels.differenceDb(range: LongRange) =
        meanDb(0, listOf(range))!! - meanDb(1, listOf(range))!!

    @Test
    fun stereoKeepsChannelDifference() {
        val levels = ChannelLevels.measure(stereoWav())
        assertEquals(2, levels.channels)
        assertEquals(12.0, levels.differenceDb(200L..900L), 1.1)
        assertEquals(-12.0, levels.differenceDb(1100L..1900L), 1.1)
    }

    @Test
    fun noLevelOutsideRecording() {
        assertNull(ChannelLevels.measure(stereoWav()).meanDb(0, listOf(5_000L..6_000L)))
    }

    @Test
    fun roundTripsThroughFile() {
        val levels = ChannelLevels.measure(stereoWav())
        val file = File(tmp.root, "s.lev")
        levels.write(file)
        val read = ChannelLevels.read(file)!!
        assertEquals(2, read.channels)
        assertEquals(levels.meanDb(1, listOf(0L..2_000L))!!, read.meanDb(1, listOf(0L..2_000L))!!, 0.0)
    }

    @Test
    fun missingOrBrokenFileIsNull() {
        assertNull(ChannelLevels.read(File(tmp.root, "neni.lev")))
        assertNull(ChannelLevels.read(tmp.newFile("prazdny.lev")))
        assertNull(ChannelLevels.read(tmp.newFile("spatny.lev").apply { writeBytes(byteArrayOf(9, 1, 1)) }))
    }

    @Test
    fun fromBlockPowersMatchesDirectMeasure() {
        val wav = stereoWav()
        val direct = ChannelLevels.measure(wav)
        val derived = ChannelLevels.fromBlockPowers(SpeechAnalysis.measureBlockPowers(wav))
        assertEquals(direct.channels, derived.channels)
        for (ch in 0..1) {
            assertEquals(direct.meanDb(ch, listOf(0L..2_000L))!!, derived.meanDb(ch, listOf(0L..2_000L))!!, 0.01)
            assertEquals(direct.loudest(ch, 5), derived.loudest(ch, 5))
        }
    }
}
