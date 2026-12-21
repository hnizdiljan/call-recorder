package cz.hnizdil.callrecorder.recording

import java.io.File
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SpeechEnhancerTest {
    @get:Rule val tmp = TemporaryFolder()
    private val rate = 16_000

    private fun amp(db: Double) = 32768 * 10.0.pow(db / 20)

    /** Sekundy zvuku: tón o efektivní hodnotě [toneDb] (null = pauza) a šum [noiseDb]. */
    private fun signal(tones: List<Double?>, noiseDb: Double, freq: Double = 500.0): ShortArray {
        val random = Random(1)
        return ShortArray(tones.size * rate) { i ->
            val tone = tones[i / rate]?.let { amp(it) * sqrt(2.0) * sin(2 * PI * freq * i / rate) } ?: 0.0
            (tone + amp(noiseDb) * random.nextGaussian()).toInt().coerceIn(-32768, 32767).toShort()
        }
    }

    private fun wav(samples: ShortArray, channels: Int = 1): File = File(tmp.root, "in.wav").also { f ->
        WavWriter(f, rate, channels).use { it.write(samples, samples.size) }
    }

    private fun enhance(file: File, chunk: Int = 1000): ShortArray = SpeechEnhancer.open(file).use { s ->
        assertEquals(1, s.channels)
        assertEquals(rate, s.sampleRate)
        val out = ArrayList<Short>()
        val buf = ShortArray(chunk)
        while (true) {
            val n = s.read(buf)
            if (n <= 0) break
            for (i in 0 until n) out += buf[i]
        }
        out.toShortArray()
    }

    /** RMS prostřední poloviny dané sekundy. */
    private fun ShortArray.db(second: Int): Double {
        val from = second * rate + rate / 4
        var sum = 0.0
        for (i in from until from + rate / 2) sum += this[i].toDouble() * this[i]
        return 10 * log10(sum / (rate / 2) / (32768.0 * 32768.0) + 1e-12)
    }

    @Test
    fun loudAndQuietSpeakerEndUpSimilarlyLoud() {
        val out = enhance(wav(signal(listOf(null, -42.0, null, -60.0, null, -42.0, null, -60.0, null), -88.0)))
        assertTrue("hlasitá ${out.db(1)}", out.db(1) in -24.0..-17.0)
        assertTrue("rozdíl ${out.db(1)} / ${out.db(3)}", abs(out.db(1) - out.db(3)) <= 6)
    }

    @Test
    fun quietSpeakerInNoiseIsAmplifiedOnlyUpToTheNoiseCeiling() {
        val input = signal(listOf(null, -42.0, null, -60.0, null), -76.0)
        val gain = enhance(wav(input)).let { it.db(3) - input.db(3) }
        assertTrue("zesílení $gain", gain in 22.0..30.0)
    }

    @Test
    fun noiseBetweenSentencesStaysLow() {
        val out = enhance(wav(signal(listOf(null, -42.0, null, null, null, -60.0, null), -76.0)))
        assertTrue("pauza ${out.db(3)}", out.db(3) <= -48)
    }

    @Test
    fun peaksAreLimited() {
        val out = enhance(wav(signal(listOf(null, -60.0, -8.0, -60.0, null), -76.0)))
        val peak = out.maxOf { abs(it.toInt()) }
        assertTrue("špička $peak", peak <= amp(-1.5) + 1)
    }

    @Test
    fun rumbleBelowSpeechIsRemoved() {
        val rumble = signal(List(4) { -30.0 }, -90.0, freq = 40.0)
        val speech = signal(listOf(null, -45.0, null, null), -90.0)
        val out = enhance(wav(ShortArray(speech.size) { (speech[it] + rumble[it]).toShort() }))
        assertTrue("odstup ${out.db(1) - out.db(3)}", out.db(1) - out.db(3) >= 10)
    }

    @Test
    fun noisySurroundingsDoNotMakeSpeechQuieter() {
        val input = signal(listOf(null, -30.0, null, -30.0, null), -45.0)
        val out = enhance(wav(input))
        assertTrue("před ${input.db(1)}, po ${out.db(1)}", out.db(1) > input.db(1) + 5)
    }

    /** Z tiché místnosti na ulici: hluk se nesmí zesílit jen proto, že předtím bylo ticho. */
    @Test
    fun noiseRisingDuringCallIsNotAmplifiedLikeSpeech() {
        val quiet = signal(List(20) { if (it % 2 == 1) -42.0 else null }, -72.0)
        val noisy = signal(List(20) { if (it % 2 == 1) -32.0 else null }, -45.0)
        val input = quiet + noisy
        val out = enhance(wav(input))
        for (pause in listOf(22, 28, 36)) {
            val before = input.db(pause + 1) - input.db(pause)
            val after = out.db(pause + 1) - out.db(pause)
            assertTrue("odstup řeči od hluku v $pause s: před $before, po $after", after > before - 4)
        }
    }

    @Test
    fun digitalSilenceStaysSilent() {
        val out = enhance(wav(ShortArray(3 * rate)))
        assertEquals(3 * rate, out.size)
        assertTrue(out.all { it.toInt() == 0 })
    }

    @Test
    fun emptyAndVeryShortInputKeepTheirLength() {
        assertEquals(0, enhance(wav(ShortArray(0))).size)
        assertEquals(37, enhance(wav(ShortArray(37) { 100 })).size)
    }

    @Test
    fun resultDoesNotDependOnReadSize() {
        val file = wav(signal(listOf(null, -42.0, -60.0, null), -76.0))
        assertTrue(enhance(file, 4096).contentEquals(enhance(file, 333)))
    }

    @Test
    fun stereoIsMixedToMonoOfTheSameDuration() {
        val mono = signal(listOf(null, -42.0, null), -76.0)
        val stereo = ShortArray(mono.size * 2) { mono[it / 2] }
        val out = enhance(wav(stereo, channels = 2))
        assertEquals(mono.size, out.size)
        assertTrue("řeč ${out.db(1)}", out.db(1) in -24.0..-17.0)
    }

    @Test
    fun linearLutMatchesPowAcrossRange() {
        for (db in listOf(-120.0, -100.0, -60.05, -23.17, -1.5, 0.0, 12.34, 45.0, 60.0, 80.0)) {
            val expected = 10.0.pow(db / 20.0)
            val actual = SpeechAnalysis.linear(db).toDouble()
            val relErr = abs(actual - expected) / expected
            assertTrue("db=$db expected=$expected actual=$actual relErr=$relErr", relErr < 1e-4)
        }
    }
}
