package cz.hnizdil.callrecorder.recording

import java.io.File
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Spojí dva mikrofony do jednoho kanálu tak, že v každém okamžiku převažuje ten, kde je řeč
 * silnější: u ucha je uživatel blíž jednomu a sluchátko s druhou stranou blíž druhému.
 * Prostý průměr by oba hlasy zeslabil a část výšek by se vyrušila.
 */
object ChannelMixer {
    /** Rozdíl hlasitosti v dB, při kterém má silnější kanál desetinásobnou váhu. */
    private const val SELECTIVITY_DB = 4.0
    private const val MAX_DIFFERENCE_DB = 12.0

    /** Změří nahrávku jednou a vrátí, jak ji otevřít; čte se pak víckrát. */
    fun prepare(wav: File): () -> PcmSource {
        WavSource(wav).use { source ->
            if (source.channels == 1) return { WavSource(wav) }
            val block = source.sampleRate / SpeechAnalysis.BLOCKS_PER_SECOND
            val weights = firstChannelWeights(source, block)
            return { Mixed(WavSource(wav), weights, block) }
        }
    }

    private fun firstChannelWeights(source: PcmSource, block: Int): FloatArray {
        val filters = Array(2) { SpeechAnalysis.HighPass(source.sampleRate) }
        val powers = Array(2) { SpeechAnalysis.FloatList() }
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

        val first = powers[0].toArray()
        val second = powers[1].toArray()
        val firstNoise = SpeechAnalysis.noiseDb(first)
        val secondNoise = SpeechAnalysis.noiseDb(second)
        val weights = FloatArray(first.size) { i ->
            val a = SpeechAnalysis.levelDb(first, i)
            val b = SpeechAnalysis.levelDb(second, i)
            val speech = a > firstNoise[i] + SpeechAnalysis.SPEECH_ABOVE_NOISE_DB ||
                b > secondNoise[i] + SpeechAnalysis.SPEECH_ABOVE_NOISE_DB
            if (!speech) {
                Float.NaN
            } else {
                val difference = (a - b).coerceIn(-MAX_DIFFERENCE_DB, MAX_DIFFERENCE_DB)
                (1 / (1 + 10.0.pow(-difference / SELECTIVITY_DB))).toFloat()
            }
        }
        // Bez řeči není podle čeho vybírat, stačí průměr.
        return if (SpeechAnalysis.fillPauses(weights)) SpeechAnalysis.smooth(weights) else FloatArray(first.size) { 0.5f }
    }

    private class Mixed(private val source: PcmSource, private val weights: FloatArray, private val block: Int) : PcmSource {
        override val sampleRate get() = source.sampleRate
        override val channels get() = 1
        private var raw = ShortArray(0)
        private var position = 0L

        override fun read(buf: ShortArray): Int {
            if (raw.size != buf.size * 2) raw = ShortArray(buf.size * 2)
            val frames = source.read(raw) / 2
            for (f in 0 until frames) {
                val at = ((position++ + 0.5) / block - 0.5).coerceIn(0.0, (weights.size - 1).toDouble())
                val i = at.toInt()
                val next = min(i + 1, weights.size - 1)
                val w = weights[i] + (weights[next] - weights[i]) * (at - i)
                buf[f] = (raw[2 * f] * w + raw[2 * f + 1] * (1 - w)).roundToInt().toShort()
            }
            return frames
        }

        override fun close() = source.close()
    }
}
