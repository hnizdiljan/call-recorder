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
    fun prepare(wav: File): () -> PcmSource = prepare(wav, SpeechAnalysis.measureBlockPowers(wav))

    /** Sestaví mix ze sdíleného měření [analysis] bez dalšího čtení WAV. */
    internal fun prepare(wav: File, analysis: WavBlockPowers): () -> PcmSource {
        if (analysis.channels == 1) return { WavSource(wav) }
        val weights = firstChannelWeights(analysis.powers[0], analysis.powers[1])
        return { Mixed(WavSource(wav), weights, analysis.block) }
    }

    private fun firstChannelWeights(first: FloatArray, second: FloatArray): FloatArray {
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
