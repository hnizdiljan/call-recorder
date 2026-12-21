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

    /** Připravené zesílení společné nahrávky (a případně i obou stran přímého záznamu) z jednoho průchodu. */
    internal class Prepared(
        val openMain: () -> PcmSource,
        val openSide: (channel: Int) -> PcmSource,
    )

    /** Otevře WAV jako upravený jednokanálový zvuk stejné délky. [direct]: kanály jsou strany hovoru, ne mikrofony. */
    fun open(wav: File, direct: Boolean = false): PcmSource {
        val analysis = SpeechAnalysis.measureBlockPowers(wav)
        return prepareAll(wav, analysis, direct, withSides = false).openMain()
    }

    /** Jedna strana přímého záznamu pro samostatný přepis; časy sedí s celou nahrávkou. */
    fun openSide(wav: File, channel: Int): PcmSource {
        val analysis = SpeechAnalysis.measureBlockPowers(wav)
        val prepared = SideMixer.prepare(wav, analysis)
        return enhance(prepared.side(channel), analysis.sampleRate)
    }

    /**
     * Spočítá průběh zesílení ze sdíleného měření [analysis]. Při [direct] a [withSides] změří společný mix
     * i obě strany najednou v jednom průchodu WAV místo tří samostatných čtení.
     */
    internal fun prepareAll(wav: File, analysis: WavBlockPowers, direct: Boolean, withSides: Boolean): Prepared {
        val step = analysis.sampleRate / STEPS_PER_SECOND
        if (!direct) {
            val mixed = ChannelMixer.prepare(wav, analysis)
            val mainGain = mixed().use { analyze(it, step) }
            return Prepared(
                openMain = { EnhancedSource(mixed(), mainGain, step) },
                openSide = { ch -> openSide(wav, ch) },
            )
        }
        val sideMixer = SideMixer.prepare(wav, analysis)
        if (!withSides) {
            val mainGain = sideMixer.all().use { analyze(it, step) }
            return Prepared(
                openMain = { EnhancedSource(sideMixer.all(), mainGain, step) },
                openSide = { ch -> enhance(sideMixer.side(ch), analysis.sampleRate) },
            )
        }
        val mainAnalyzer = Analyzer(analysis.sampleRate, step)
        val sideAnalyzers = Array(2) { Analyzer(analysis.sampleRate, step) }
        val gains = sideMixer.gains
        val block = sideMixer.block
        val last = gains[0].size - 1
        WavSource(wav).use { source ->
            val raw = ShortArray(8192)
            var position = 0L
            while (true) {
                val n = source.read(raw)
                if (n <= 0) break
                val frames = n / 2
                for (f in 0 until frames) {
                    val at = ((position++ + 0.5) / block - 0.5).coerceIn(0.0, last.toDouble())
                    val i = at.toInt()
                    val next = min(i + 1, last)
                    val frac = at - i
                    val g0 = gains[0][i] + (gains[0][next] - gains[0][i]) * frac
                    val g1 = gains[1][i] + (gains[1][next] - gains[1][i]) * frac
                    val s0 = raw[2 * f] * g0
                    val s1 = raw[2 * f + 1] * g1
                    mainAnalyzer.add((s0 + s1).roundToInt().coerceIn(-32768, 32767).toShort())
                    sideAnalyzers[0].add(s0.roundToInt().coerceIn(-32768, 32767).toShort())
                    sideAnalyzers[1].add(s1.roundToInt().coerceIn(-32768, 32767).toShort())
                }
            }
        }
        val mainGain = mainAnalyzer.finish()
        val sideGains = sideAnalyzers.map { it.finish() }
        return Prepared(
            openMain = { EnhancedSource(sideMixer.all(), mainGain, step) },
            openSide = { ch -> EnhancedSource(sideMixer.side(ch)(), sideGains[ch], step) },
        )
    }

    private fun enhance(mixed: () -> PcmSource, sampleRate: Int): PcmSource {
        val step = sampleRate / STEPS_PER_SECOND
        val gain = mixed().use { analyze(it, step) }
        return EnhancedSource(mixed(), gain, step)
    }

    /** Výsledné zesílení pro střed každého 5ms kroku. */
    private fun analyze(source: PcmSource, step: Int): FloatArray {
        val analyzer = Analyzer(source.sampleRate, step)
        val buf = ShortArray(4096)
        while (true) {
            val n = source.read(buf)
            if (n <= 0) break
            for (i in 0 until n) analyzer.add(buf[i])
        }
        return analyzer.finish()
    }

    private class Analyzer(sampleRate: Int, private val step: Int) {
        private val filter = HighPass(sampleRate)
        private val peaks = FloatList()
        private val powers = FloatList()
        private var peak = 0f
        private var inStep = 0
        private var sum = 0.0
        private var inBlock = 0

        fun add(sample: Short) {
            val v = filter.next(sample / 32768.0)
            val av = abs(v).toFloat()
            if (av > peak) peak = av
            sum += v * v
            if (++inStep == step) { peaks.add(peak); peak = 0f; inStep = 0 }
            if (++inBlock == step * STEPS_PER_BLOCK) {
                powers.add((sum / inBlock).toFloat()); sum = 0.0; inBlock = 0
            }
        }

        fun finish(): FloatArray {
            if (inStep > 0) peaks.add(peak)
            if (inBlock > 0) powers.add((sum / inBlock).toFloat())
            val level = levelingGainDb(powers.toArray())
            return limit(peaks, level)
        }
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

    /**
     * Spojí zesílení s omezovačem, který špičky ztlumí s předstihem a pak se plynule vrací.
     * Klouzavé okno o 5 prvcích ušetří pomocné pole o délce celé nahrávky (u hodinového hovoru několik MB).
     */
    private fun limit(peaks: FloatList, levelDb: FloatArray): FloatArray {
        val count = peaks.size
        if (count == 0) return FloatArray(0)
        val ceiling = linear(PEAK_DB)
        val maxBlock = (levelDb.size - 1).coerceAtLeast(0)
        val maxBlockF = maxBlock.toFloat()
        fun levelAt(i: Int): Float {
            val pos = ((i + 0.5f) / STEPS_PER_BLOCK - 0.5f).coerceIn(0f, maxBlockF)
            val a = pos.toInt()
            val b = min(a + 1, maxBlock)
            return linear((levelDb[a] + (levelDb[b] - levelDb[a]) * (pos - a)).toDouble())
        }
        val windowSize = 2 * LIMITER_LOOK_STEPS + 1
        val winLevel = FloatArray(windowSize)
        val winPeak = FloatArray(windowSize)
        fun fill(j: Int) {
            val lv = levelAt(j)
            val slot = j % windowSize
            winLevel[slot] = lv
            winPeak[slot] = peaks[j] * lv
        }
        for (j in 0 until min(LIMITER_LOOK_STEPS, count)) fill(j)
        val out = FloatArray(count)
        var previous = 1f
        for (i in 0 until count) {
            val ahead = i + LIMITER_LOOK_STEPS
            if (ahead < count) fill(ahead)
            var needed = 1f
            val from = max(0, i - LIMITER_LOOK_STEPS)
            val to = min(count - 1, ahead)
            for (j in from..to) {
                val peak = winPeak[j % windowSize]
                if (peak > ceiling) needed = min(needed, ceiling / peak)
            }
            previous = min(needed, previous + (1f - previous) * LIMITER_RELEASE)
            out[i] = winLevel[i % windowSize] * previous
        }
        return out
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
