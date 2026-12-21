package cz.hnizdil.callrecorder.recording

import java.io.File
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SideMixerTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rate = 16_000

    /** Dvě strany, každá mluví jinou sekundu. */
    private fun call(): File = File(tmp.root, "call.wav").also { f ->
        val frames = rate * 3
        val samples = ShortArray(frames * 2) { i ->
            val frame = i / 2
            val speaks = if (i % 2 == 0) frame < rate else frame in rate * 2 until rate * 3
            if (speaks) (3000 * sin(2 * PI * 400 * frame / rate)).toInt().toShort() else 0
        }
        WavWriter(f, rate, 2).use { it.write(samples, samples.size) }
    }

    private fun read(source: () -> PcmSource): ShortArray = source().use { s ->
        val out = mutableListOf<Short>()
        val buf = ShortArray(1000)
        while (true) { val n = s.read(buf); if (n <= 0) break; for (i in 0 until n) out += buf[i] }
        out.toShortArray()
    }

    /** Přímý záznam dává společnou nahrávku i obě strany; hlasitost stran se z nahrávky změří jen jednou. */
    @Test
    fun mixAndSidesShareOneAnalysis() {
        val wav = call()
        val before = SideMixer.analyses
        val mixed = read(SideMixer.prepare(wav))
        val me = read(SideMixer.prepareSide(wav, 0))
        val other = read(SideMixer.prepareSide(wav, 1))
        assertEquals(1, SideMixer.analyses - before)
        assertEquals(mixed.size, me.size)
        assertEquals(mixed.size, other.size)
    }

    /** Jiná nahrávka se změří znovu, výsledek se nepoplete. */
    @Test
    fun changedRecordingIsAnalysedAgain() {
        val wav = call()
        val first = read(SideMixer.prepareSide(wav, 0))
        WavWriter(wav, rate, 2).use { w -> val s = ShortArray(rate * 2); w.write(s, s.size) }
        val silent = read(SideMixer.prepareSide(wav, 0))
        assertEquals(rate, silent.size)
        assertArrayEquals(ShortArray(rate), silent)
        assertEquals(rate * 3, first.size)
    }
}
