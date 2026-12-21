package cz.hnizdil.callrecorder.local

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechChunksTest {
    private val rate = SpeechChunks.RATE

    /** Nahrávka z úseků (od, do v sekundách) tónu na tichém šumu. */
    private fun audio(seconds: Double, vararg speech: Pair<Double, Double>): FloatArray {
        var seed = 1L
        return FloatArray((seconds * rate).toInt()) { i ->
            seed = seed * 6364136223846793005L + 1
            val noise = ((seed ushr 33) % 1000 - 500) / 500f * 0.001f
            val t = i.toDouble() / rate
            val loud = speech.any { (a, b) -> t >= a && t < b }
            noise + if (loud) (0.3 * sin(2 * PI * 220 * t)).toFloat() else 0f
        }
    }

    private fun Chunk.seconds() = start.toDouble() / rate to end.toDouble() / rate

    @Test fun `ticho se vynecha a blizke vety se spoji`() {
        val chunks = SpeechChunks.split(audio(20.0, 2.0 to 4.0, 4.3 to 6.0, 12.0 to 14.0))
        assertEquals(1, chunks.size)
        val (a, b) = chunks[0].seconds()
        assertTrue("začátek $a", abs(a - 1.76) < 0.05)
        assertTrue("konec $b", abs(b - 14.24) < 0.05)
    }

    @Test fun `celky nepresahnou nejvetsi delku`() {
        val chunks = SpeechChunks.split(audio(70.0, 1.0 to 20.0, 22.0 to 40.0, 45.0 to 68.0), maxSeconds = 25f)
        assertTrue(chunks.size >= 3)
        assertTrue(chunks.all { it.end - it.start <= 25 * rate })
        assertTrue(chunks.zipWithNext().all { (a, b) -> a.end <= b.start })
    }

    @Test fun `dlouha souvisla rec se rozdeli`() {
        val chunks = SpeechChunks.split(audio(62.0, 1.0 to 61.0), maxSeconds = 25f)
        assertEquals(3, chunks.size)
        assertTrue(chunks.all { it.end - it.start <= 25 * rate })
    }

    /** Samotné „Tak čau“ by model bez souvislostí přepsal cizím jazykem. */
    @Test fun `kratky konec dostane k sobe kus predchozi reci`() {
        val (before, last) = SpeechChunks.split(audio(30.0, 1.0 to 12.0, 13.0 to 24.0, 25.5 to 29.0)).map { it.seconds() }
        assertTrue("dělí se v tichu: ${before.second}", before.second in 12.0..13.0)
        assertEquals(before.second, last.first, 0.0)
        assertTrue("konec ${last.second}", abs(last.second - 29.24) < 0.05)
    }

    @Test fun `konec po dlouhem tichu zustane samostatny`() {
        val chunks = SpeechChunks.split(audio(36.0, 1.0 to 24.0, 30.0 to 33.0)).map { it.seconds() }
        assertEquals(2, chunks.size)
        assertTrue("začátek ${chunks[1].first}", abs(chunks[1].first - 29.76) < 0.05)
    }

    @Test fun `samo ticho nema zadny usek`() {
        assertTrue(SpeechChunks.split(audio(10.0)).isEmpty())
        assertTrue(SpeechChunks.split(FloatArray(100)).isEmpty())
    }

    @Test fun `kratke cvaknuti neni rec`() {
        assertTrue(SpeechChunks.split(audio(10.0, 5.0 to 5.1)).isEmpty())
    }

    @Test fun `priprava zesili tichou rec a prida okraje`() {
        val quiet = FloatArray(16_000) { (0.01 * sin(2 * PI * 200 * it / rate)).toFloat() }
        val out = SpeechChunks.prepare(quiet)
        assertEquals(4_800 + 16_000 + 8_000, out.size)
        assertEquals(0f, out[100])
        val peak = out.maxOf { abs(it) }
        assertTrue("špička $peak", peak > 0.09 && peak <= 1f)
    }

    @Test fun `samy sum bez reci neni rec ani bez ticha`() {
        val hum = FloatArray(10 * rate) { (0.002 * sin(2 * PI * 50 * it / rate)).toFloat() }
        assertTrue(SpeechChunks.split(hum).isEmpty())
    }

    /** Dlouhá řeč bez pauzy se dělí v nejtišším místě ke konci okna, ne uprostřed slova. */
    @Test
    fun longSpeechIsCutAtTheQuietestPlace() {
        val db = DoubleArray(40 * 50) { -20.0 }
        for (i in 1_100..1_110) db[i] = -34.0 // 22. sekunda: jen krátké ztišení
        val chunks = SpeechChunks.split(db)
        assertEquals(1_105.0, chunks[0].end / 320.0, 6.0)
        assertEquals(chunks[0].end, chunks[1].start)
        assertTrue(chunks.all { it.end - it.start <= 25 * 16_000 })
    }
}
