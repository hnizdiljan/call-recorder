package cz.hnizdil.callrecorder.recording

import cz.hnizdil.callrecorder.recording.SpeechAnalysis.FloatList
import cz.hnizdil.callrecorder.recording.SpeechAnalysis.HighPass
import cz.hnizdil.callrecorder.recording.SpeechAnalysis.SPEECH_ABOVE_NOISE_DB
import cz.hnizdil.callrecorder.recording.SpeechAnalysis.fillPauses
import cz.hnizdil.callrecorder.recording.SpeechAnalysis.levelDb
import cz.hnizdil.callrecorder.recording.SpeechAnalysis.linear
import cz.hnizdil.callrecorder.recording.SpeechAnalysis.noiseDb
import cz.hnizdil.callrecorder.recording.SpeechAnalysis.smooth
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Úprava řeči pro přepis: spojení mikrofonů ([ChannelMixer]) nebo stran hovoru ([SideMixer]), ořez dunění, vyrovnání hlasitosti obou stran a omezení špiček.
 * První průchod změří hlasitost a spočítá průběh zesílení, druhý (při čtení) ho použije.
 * V paměti je jen průběh zesílení (asi 3 MB na hodinu hovoru), ne zvuk.
 */
object SpeechEnhancer {
    private const val TARGET_DB = -20.0
    private const val MAX_GAIN_DB = 45.0
    /** I v hluku se řeč smí zesílit aspoň o tolik, i když tím zesílí také hluk. */
    private const val MIN_GAIN_LIMIT_DB = 12.0
    private const val NOISE_OUT_DB = -50.0
    private const val PEAK_DB = -1.5

    /** Krok omezovače je 5 ms, krok vyrovnání hlasitosti 50 ms. */
    private const val STEPS_PER_SECOND = 200
    private const val STEPS_PER_BLOCK = 10
    private const val LIMITER_LOOK_STEPS = 2
    private const val LIMITER_RELEASE = 0.05f

    /** Otevře WAV jako upravený jednokanálový zvuk stejné délky. [direct]: kanály jsou strany hovoru, ne mikrofony. */
    fun open(wav: File, direct: Boolean = false, sides: SideMixer.Analysis? = null): PcmSource =
        enhance(wav, if (direct) SideMixer.prepare(wav, sides ?: SideMixer.analyze(wav)) else ChannelMixer.prepare(wav))

    /** Jedna strana přímého záznamu pro samostatný přepis; časy sedí s celou nahrávkou. */
    fun openSide(wav: File, channel: Int, sides: SideMixer.Analysis? = null): PcmSource =
        enhance(wav, SideMixer.prepareSide(wav, channel, sides ?: SideMixer.analyze(wav)))

    private fun enhance(wav: File, mixed: () -> PcmSource): PcmSource {
        val step = WavSource(wav).use { it.sampleRate / STEPS_PER_SECOND }
        val gain = mixed().use { analyze(it, step) }
        return EnhancedSource(mixed(), gain, step)
    }

    /** Výsledné zesílení pro střed každého 5ms kroku. */
    private fun analyze(source: PcmSource, step: Int): FloatArray {
        val filter = HighPass(source.sampleRate)
        val peaks = FloatList()
        val powers = FloatList()
        val buf = ShortArray(4096)
        var peak = 0f
        var inStep = 0
        var sum = 0.0
        var inBlock = 0
        while (true) {
            val n = source.read(buf)
            if (n <= 0) break
            for (i in 0 until n) {
                val v = filter.next(buf[i] / 32768.0)
                peak = max(peak, abs(v).toFloat())
                sum += v * v
                if (++inStep == step) { peaks.add(peak); peak = 0f; inStep = 0 }
                if (++inBlock == step * STEPS_PER_BLOCK) {
                    powers.add((sum / inBlock).toFloat()); sum = 0.0; inBlock = 0
                }
            }
        }
        if (inStep > 0) peaks.add(peak)
        if (inBlock > 0) powers.add((sum / inBlock).toFloat())
        val level = levelingGainDb(powers.toArray())
        return limit(peaks.toArray(), level)
    }

    /** Zesílení v dB pro každý 50ms blok; pauzy přebírají zesílení okolní řeči. */
    private fun levelingGainDb(power: FloatArray): FloatArray {
        val noise = noiseDb(power)
        val gain = FloatArray(power.size) { Float.NaN }
        for (i in power.indices) {
            val level = levelDb(power, i)
            val noiseDb = noise[i]
            val maxGain = (NOISE_OUT_DB - noiseDb).coerceIn(MIN_GAIN_LIMIT_DB, MAX_GAIN_DB)
            if (level > noiseDb + SPEECH_ABOVE_NOISE_DB) gain[i] = min(TARGET_DB - level, maxGain).toFloat()
        }
        return if (fillPauses(gain)) smooth(gain) else FloatArray(power.size)
    }

    /** Spojí zesílení s omezovačem, který špičky ztlumí s předstihem a pak se plynule vrací. */
    private fun limit(peaks: FloatArray, levelDb: FloatArray): FloatArray {
        val ceiling = linear(PEAK_DB)
        val level = FloatArray(peaks.size) { i ->
            val pos = ((i + 0.5f) / STEPS_PER_BLOCK - 0.5f).coerceIn(0f, (levelDb.size - 1).toFloat())
            val a = pos.toInt()
            val b = min(a + 1, levelDb.size - 1)
            linear((levelDb[a] + (levelDb[b] - levelDb[a]) * (pos - a)).toDouble())
        }
        var previous = 1f
        return FloatArray(peaks.size) { i ->
            var needed = 1f
            for (j in max(0, i - LIMITER_LOOK_STEPS)..min(peaks.size - 1, i + LIMITER_LOOK_STEPS)) {
                val peak = peaks[j] * level[j]
                if (peak > ceiling) needed = min(needed, ceiling / peak)
            }
            previous = min(needed, previous + (1f - previous) * LIMITER_RELEASE)
            level[i] * previous
        }
    }

    private class EnhancedSource(private val source: PcmSource, private val gain: FloatArray, private val step: Int) : PcmSource {
        override val sampleRate get() = source.sampleRate
        override val channels get() = 1
        private val filter = HighPass(source.sampleRate)
        private val ceiling = linear(PEAK_DB)
        private var position = 0L

        override fun read(buf: ShortArray): Int {
            val n = source.read(buf)
            for (i in 0 until n) {
                val at = ((position++ + 0.5) / step - 0.5).coerceIn(0.0, (gain.size - 1).toDouble())
                val a = at.toInt()
                val b = min(a + 1, gain.size - 1)
                val g = gain[a] + (gain[b] - gain[a]) * (at - a)
                val v = (filter.next(buf[i] / 32768.0) * g).coerceIn(-ceiling.toDouble(), ceiling.toDouble())
                buf[i] = (v * 32768).roundToInt().toShort()
            }
            return n
        }

        override fun close() = source.close()
    }
}
