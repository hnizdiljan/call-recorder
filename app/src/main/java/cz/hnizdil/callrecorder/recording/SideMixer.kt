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

    /** Předpočítané zesílení obou stran z jednoho měření WAV; sdílí se pro celkový mix i jednotlivé strany. */
    internal class Prepared(val wav: File, val gains: List<FloatArray>, val block: Int) {
        val all: () -> PcmSource = { Mixed(WavSource(wav), gains, block, 0..1) }
        fun side(channel: Int): () -> PcmSource = { Mixed(WavSource(wav), gains, block, channel..channel) }
    }

    /** Jen jedna strana ([channel]), druhá v ní není slyšet. */
    fun prepareSide(wav: File, channel: Int): () -> PcmSource = prepare(wav, SpeechAnalysis.measureBlockPowers(wav)).side(channel)

    fun prepare(wav: File): () -> PcmSource = prepare(wav, SpeechAnalysis.measureBlockPowers(wav)).all

    internal fun prepare(wav: File, analysis: WavBlockPowers): Prepared {
        require(analysis.channels == 2)
        return Prepared(wav, analysis.powers.map(::gain), analysis.block)
    }

    private fun gain(power: FloatArray): FloatArray {
        val noise = SpeechAnalysis.noiseDb(FloatArray(power.size) { max(power[it], LEAST_NOISE) })
        val speech = BooleanArray(power.size) { i ->
            SpeechAnalysis.levelDb(power, i) > noise[i] + SpeechAnalysis.SPEECH_ABOVE_NOISE_DB
        }
        var spokenSum = 0.0
        var spokenCount = 0
        for (i in power.indices) {
            if (speech[i]) {
                spokenSum += power[i].toDouble()
                spokenCount++
            }
        }
        val level = if (spokenCount == 0) SPEECH_DB else SpeechAnalysis.db(spokenSum / spokenCount)
        val base = SpeechAnalysis.linear((SPEECH_DB - level).coerceIn(MAX_CUT_DB, MAX_BOOST_DB))
        if (power.isEmpty()) return power
        val silent = base * SILENT_SIDE
        val rawGain = FloatArray(power.size)
        var activeSpeech = 0
        for (j in 0 until min(power.size, MARGIN_BLOCKS)) {
            if (speech[j]) activeSpeech++
        }
        for (i in power.indices) {
            val addIdx = i + MARGIN_BLOCKS
            if (addIdx < power.size && speech[addIdx]) activeSpeech++
            val removeIdx = i - MARGIN_BLOCKS - 1
            if (removeIdx >= 0 && speech[removeIdx]) activeSpeech--
            rawGain[i] = if (activeSpeech > 0) base else silent
        }
        return SpeechAnalysis.smooth(rawGain)
    }

    private class Mixed(
        private val source: PcmSource,
        private val gains: List<FloatArray>,
        private val block: Int,
        sides: IntRange,
    ) : PcmSource {
        private val firstSide = sides.first
        private val lastSide = sides.last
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
                for (c in firstSide..lastSide) sum += raw[2 * f + c] * (gains[c][i] + (gains[c][next] - gains[c][i]) * (at - i))
                buf[f] = sum.roundToInt().coerceIn(-32768, 32767).toShort()
            }
            return frames
        }

        override fun close() = source.close()
    }
}
