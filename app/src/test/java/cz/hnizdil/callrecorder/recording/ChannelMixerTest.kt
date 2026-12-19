package cz.hnizdil.callrecorder.recording

import java.io.File
import java.util.Random
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChannelMixerTest {
    @get:Rule val tmp = TemporaryFolder()
    private val rate = 16_000

    /** Kanál s tónem dané hlasitosti v každé sekundě (null = jen šum −75 dBFS). */
    private fun channel(seed: Long, vararg tones: Double?): ShortArray {
        val random = Random(seed)
        fun amp(db: Double) = 32768 * 10.0.pow(db / 20)
        return ShortArray(tones.size * rate) { i ->
            val tone = tones[i / rate]?.let { amp(it) * sqrt(2.0) * sin(2 * PI * 500 * i / rate) } ?: 0.0
            (tone + amp(-75.0) * random.nextGaussian()).toInt().toShort()
        }
    }

    private fun mix(left: ShortArray, right: ShortArray): ShortArray {
        val file = File(tmp.root, "s.wav")
        val both = ShortArray(left.size * 2) { if (it % 2 == 0) left[it / 2] else right[it / 2] }
        WavWriter(file, rate, 2).use { it.write(both, both.size) }
        return ChannelMixer.prepare(file)().use { s ->
            assertEquals(1, s.channels)
            val buf = ShortArray(left.size + 10)
            var total = 0
            val part = ShortArray(777)
            while (true) {
                val n = s.read(part)
                if (n <= 0) break
                part.copyInto(buf, total, 0, n); total += n
            }
            buf.copyOf(total)
        }
    }

    private fun ShortArray.db(second: Int): Double {
        var sum = 0.0
        for (i in second * rate + rate / 4 until second * rate + rate * 3 / 4) sum += this[i].toDouble() * this[i]
        return 10 * log10(sum / (rate / 2) / (32768.0 * 32768.0))
    }

    /** Já blíž spodnímu mikrofonu, druhá strana blíž druhému – jako na Pixelu u ucha. */
    @Test
    fun eachSpeakerIsTakenFromTheLouderMicrophone() {
        val left = channel(1, null, -45.0, null, -68.0, null, -45.0, null)
        val right = channel(2, null, -57.0, null, -56.0, null, -57.0, null)
        val out = mix(left, right)
        assertEquals(left.size, out.size)
        assertTrue("já ${out.db(1)}", out.db(1) > -46.5)
        assertTrue("druhá strana ${out.db(3)}", out.db(3) > -57.5)
    }

    @Test
    fun identicalChannelsStayUnchanged() {
        val mono = channel(1, null, -45.0, null)
        val out = mix(mono, mono)
        assertTrue(mono.indices.all { kotlin.math.abs(mono[it] - out[it]) <= 1 })
    }

    @Test
    fun oneDeadChannelDoesNotSpoilTheOther() {
        val live = channel(1, null, -45.0, null, -60.0, null)
        val out = mix(live, ShortArray(live.size))
        assertTrue("${out.db(1)}", out.db(1) > -46.0)
        assertTrue("${out.db(3)}", out.db(3) > -61.0)
    }

    @Test
    fun digitalSilenceStaysSilent() {
        assertTrue(mix(ShortArray(rate), ShortArray(rate)).all { it.toInt() == 0 })
    }
}
