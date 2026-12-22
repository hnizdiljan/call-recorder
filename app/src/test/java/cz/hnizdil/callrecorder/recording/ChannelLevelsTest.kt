package cz.hnizdil.callrecorder.recording

import java.io.File
import kotlin.math.pow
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

    private fun fromBytes(vararg bytes: Int): ChannelLevels {
        val file = tmp.newFile("raw_${System.nanoTime()}.lev")
        file.writeBytes(ByteArray(bytes.size) { bytes[it].toByte() })
        return ChannelLevels.read(file)!!
    }

    @Test
    fun percentileAndMeanDbEdgeCases() {
        val empty = fromBytes(1)
        assertEquals(SpeechAnalysis.db(0.0), empty.percentileDb(0, 0.95), 0.0)
        assertNull(empty.meanDb(0, listOf(0L..1_000L)))

        val bounds = fromBytes(2, -128, 0)
        for (share in listOf(0.0, 0.5, 0.95, 1.0)) {
            assertEquals(-128.0, bounds.percentileDb(0, share), 0.0)
            assertEquals(0.0, bounds.percentileDb(1, share), 0.0)
        }
        assertEquals(SpeechAnalysis.db(10.0.pow(-128.0 / 10.0)), bounds.meanDb(0, listOf(0L..100L))!!, 1e-12)
        assertEquals(SpeechAnalysis.db(1.0), bounds.meanDb(1, listOf(0L..100L))!!, 1e-12)

        val ch0 = intArrayOf(-20, -128, -50, -50, 0, -90, -10, -50, -90, 0)
        val ch1 = intArrayOf(-80, -30, -30, -15, -128, -5, -30, -60, -15, -80)
        val interleaved = IntArray(1 + ch0.size * 2).apply {
            this[0] = 2
            for (i in ch0.indices) {
                this[1 + 2 * i] = ch0[i]
                this[2 + 2 * i] = ch1[i]
            }
        }
        val levels = fromBytes(*interleaved)
        val sorted0 = ch0.sorted()
        val sorted1 = ch1.sorted()
        for (share in listOf(0.0, 0.1, 0.25, 0.5, 0.75, 0.95, 1.0)) {
            val idx = ((ch0.size - 1) * share).toInt()
            assertEquals(sorted0[idx].toDouble(), levels.percentileDb(0, share), 0.0)
            assertEquals(sorted1[idx].toDouble(), levels.percentileDb(1, share), 0.0)
        }
        val expectedMean0 = SpeechAnalysis.db(ch0.sumOf { 10.0.pow(it / 10.0) } / ch0.size)
        val expectedMean1 = SpeechAnalysis.db(ch1.sumOf { 10.0.pow(it / 10.0) } / ch1.size)
        assertEquals(expectedMean0, levels.meanDb(0, listOf(0L..1_000L))!!, 1e-12)
        assertEquals(expectedMean1, levels.meanDb(1, listOf(0L..1_000L))!!, 1e-12)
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
