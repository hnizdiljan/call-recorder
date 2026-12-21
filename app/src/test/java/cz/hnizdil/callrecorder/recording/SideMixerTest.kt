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

    /** Jedno měření stran platí pro společnou nahrávku i pro každou stranu zvlášť. */
    @Test
    fun oneAnalysisServesMixAndSides() {
        val wav = call()
        val analysis = SideMixer.analyze(wav)
        assertArrayEquals(read(SideMixer.prepare(wav, SideMixer.analyze(wav))), read(SideMixer.prepare(wav, analysis)))
        for (side in 0..1) assertArrayEquals(read(SideMixer.prepareSide(wav, side, SideMixer.analyze(wav))), read(SideMixer.prepareSide(wav, side, analysis)))
        assertEquals(rate * 3, read(SideMixer.prepareSide(wav, 0, analysis)).size)
    }
}
