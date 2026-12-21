package cz.hnizdil.callrecorder.recording

import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Spojí přímý záznam (každá strana ve svém kanálu) do jednoho kanálu. Na rozdíl od [ChannelMixer] pouští obě
 * strany zároveň, takže je slyšet i skákání do řeči. Stranám srovná hlasitost a tu, která zrovna mlčí, ztlumí,
 * aby do řeči druhé nepouštěla hluk z auta.
 */
object SideMixer {
    private const val SPEECH_DB = -23.0
    private const val MAX_CUT_DB = -20.0
    private const val MAX_BOOST_DB = 30.0
    /** Ztlumení mlčící strany. */
    private const val SILENT_SIDE = 0.1f
    /** Bloky kolem řeči, které zůstanou otevřené, ať se neukrojí začátek ani konec slova. */
    private const val MARGIN_BLOCKS = 4
    /** Mezi větami může chodit úplné ticho; počítá se jako šum o této síle (−60 dB), jinak by se za šum vzala sama řeč. */
    private const val LEAST_NOISE = 1e-6f

    /** Jen jedna strana ([channel]), druhá v ní není slyšet. */
    fun prepareSide(wav: File, channel: Int): () -> PcmSource = prepare(wav, channel..channel)

    fun prepare(wav: File): () -> PcmSource = prepare(wav, 0..1)

    private fun prepare(wav: File, sides: IntRange): () -> PcmSource {
        val (gains, block) = gainsOf(wav)
        return { Mixed(WavSource(wav), gains, block, sides) }
    }

    /** Kolikrát se hlasitost stran měřila; jen pro testy. */
    @Volatile internal var analyses = 0
        private set

    private class Analysis(val path: String, val length: Long, val modified: Long, val gains: List<FloatArray>, val block: Int)

    // Služba běží celý den; měření jen přečká převody jednoho hovoru, pak ho systém smí uvolnit.
    private var last = java.lang.ref.SoftReference<Analysis>(null)

    /**
     * Zesílení stran podle celé nahrávky. Společná nahrávka i obě strany přímého záznamu ho mají stejné; spočítá se
     * proto jednou, ne při každém převodu znovu – u hodinového hovoru je to čtení asi 230 MB a filtr na každý vzorek.
     */
    @Synchronized
    private fun gainsOf(wav: File): Pair<List<FloatArray>, Int> {
        last.get()?.takeIf { it.path == wav.absolutePath && it.length == wav.length() && it.modified == wav.lastModified() }
            ?.let { return it.gains to it.block }
        WavSource(wav).use { source ->
            require(source.channels == 2)
            val block = source.sampleRate / SpeechAnalysis.BLOCKS_PER_SECOND
            val gains = blockPowers(source, block).map(::gain)
            analyses++
            last = java.lang.ref.SoftReference(Analysis(wav.absolutePath, wav.length(), wav.lastModified(), gains, block))
            return gains to block
        }
    }

    private fun blockPowers(source: PcmSource, block: Int): List<FloatArray> {
        val filters = List(2) { SpeechAnalysis.HighPass(source.sampleRate) }
        val powers = List(2) { SpeechAnalysis.FloatList() }
        val sums = DoubleArray(2)
        var inBlock = 0
        fun endBlock() {
            for (c in 0..1) { powers[c].add((sums[c] / inBlock).toFloat()); sums[c] = 0.0 }
            inBlock = 0
        }
        val buf = ShortArray(4096)
        while (true) {
            val n = source.read(buf)
            if (n <= 0) break
            for (f in 0 until n / 2) {
                for (c in 0..1) {
                    val v = filters[c].next(buf[2 * f + c] / 32768.0)
                    sums[c] += v * v
                }
                if (++inBlock == block) endBlock()
            }
        }
        if (inBlock > 0) endBlock()
        return powers.map { it.toArray() }
    }

    private fun gain(power: FloatArray): FloatArray {
        val noise = SpeechAnalysis.noiseDb(FloatArray(power.size) { max(power[it], LEAST_NOISE) })
        val speech = BooleanArray(power.size) { i ->
            SpeechAnalysis.levelDb(power, i) > noise[i] + SpeechAnalysis.SPEECH_ABOVE_NOISE_DB
        }
        val spoken = power.indices.filter { speech[it] }
        val level = if (spoken.isEmpty()) SPEECH_DB else SpeechAnalysis.db(spoken.sumOf { power[it].toDouble() } / spoken.size)
        val base = SpeechAnalysis.linear((SPEECH_DB - level).coerceIn(MAX_CUT_DB, MAX_BOOST_DB))
        if (power.isEmpty()) return power
        return SpeechAnalysis.smooth(
            FloatArray(power.size) { i ->
                val open = (max(0, i - MARGIN_BLOCKS)..min(power.size - 1, i + MARGIN_BLOCKS)).any { speech[it] }
                if (open) base else base * SILENT_SIDE
            },
        )
    }

    private class Mixed(private val source: PcmSource, private val gains: List<FloatArray>, private val block: Int, private val sides: IntRange) : PcmSource {
        override val sampleRate get() = source.sampleRate
        override val channels get() = 1
        private var raw = ShortArray(0)
        private var position = 0L

        override fun read(buf: ShortArray): Int {
            if (raw.size != buf.size * 2) raw = ShortArray(buf.size * 2)
            val frames = source.read(raw) / 2
            val last = gains[0].size - 1
            for (f in 0 until frames) {
                val at = ((position++ + 0.5) / block - 0.5).coerceIn(0.0, last.toDouble())
                val i = at.toInt()
                val next = min(i + 1, last)
                var sum = 0.0
                for (c in sides) sum += raw[2 * f + c] * (gains[c][i] + (gains[c][next] - gains[c][i]) * (at - i))
                buf[f] = sum.roundToInt().coerceIn(-32768, 32767).toShort()
            }
            return frames
        }

        override fun close() = source.close()
    }
}
