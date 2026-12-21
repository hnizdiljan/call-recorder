package cz.hnizdil.callrecorder.recording

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LevelMeterTest {
    @Test
    fun corruptLevelsDoNotCrashOrShiftTime() {
        assertEquals(emptyList<Int>(), "-30,bad,-50".parseLevelsCsv())
        assertEquals(emptyList<Int>(), "-30,,0".parseLevelsCsv())
    }

    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun silenceIsFloor() {
        val meter = LevelMeter()
        meter.add(ShortArray(16_000), 16_000)
        assertEquals(listOf(-90), meter.levels())
    }

    @Test
    fun fullScaleSineIsMinus3() {
        val meter = LevelMeter()
        meter.add(sine(16_000), 16_000)
        val level = meter.levels().single()
        assertTrue("level=$level", abs(level - (-3)) <= 1)
    }

    @Test
    fun onlyFullSecondsCount() {
        val meter = LevelMeter()
        val buf = sine(24_000)
        meter.add(buf, 24_000)
        assertEquals(1, meter.levels().size)
    }

    @Test
    fun countArgumentLimitsSamples() {
        val meter = LevelMeter()
        meter.add(sine(32_000), 16_000)
        assertEquals(1, meter.levels().size)
    }

    @Test
    fun measureWavMatchesLiveMeasurement() {
        val samples = sine(48_000, amplitude = 3000)
        val file = tmp.newFile("m.wav")
        val live = LevelMeter()
        WavWriter(file).use { w ->
            for (chunk in 0 until 30) {
                val part = samples.copyOfRange(chunk * 1600, (chunk + 1) * 1600)
                w.write(part, part.size); live.add(part, part.size)
            }
        }
        assertEquals(live.levels(), LevelMeter.measureWav(file))
    }

    @Test
    fun csvRoundTrip() {
        val levels = listOf(-90, -42, -3)
        assertEquals("-90,-42,-3", levels.toLevelsCsv())
        assertEquals(levels, "-90,-42,-3".parseLevelsCsv())
        assertEquals(emptyList<Int>(), "".parseLevelsCsv())
    }
}
