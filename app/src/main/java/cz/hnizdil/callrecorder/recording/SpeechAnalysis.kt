package cz.hnizdil.callrecorder.recording

import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/** Výkon každého kanálu po 50ms blocích (po horní propusti) z jednoho průchodu WAV. */
internal class WavBlockPowers(
    val sampleRate: Int,
    val channels: Int,
    val block: Int,
    val powers: List<FloatArray>,
    /** Počet úplných 50ms bloků (bez případného posledního nedokončeného). */
    val fullBlocks: Int,
    /** Úrovně po sekundách, pokud se měřily v témže průchodu. */
    val levels: List<Int>? = null,
)

/** Společné výpočty nad hlasitostí po 50ms blocích. */
internal object SpeechAnalysis {
    const val BLOCKS_PER_SECOND = 20
    private const val HIGH_PASS_HZ = 100.0
    const val SPEECH_ABOVE_NOISE_DB = 6.0
    private const val NOISE_PERCENTILE = 0.15
    /** Šum se odhaduje zvlášť z 15 s před a po daném místě, protože okolí se během hovoru mění. */
    private const val NOISE_WINDOW_BLOCKS = 300
    private const val NOISE_STEP_BLOCKS = 20
    private const val SMOOTHING_BLOCKS = 8

    /** Tabulka pro 10^(dB/20) v rozsahu −100..+60 dB po 0,1 dB: nahrazuje statisíce volání pow(). */
    private const val LUT_MIN_DB = -100.0
    private const val LUT_MAX_DB = 60.0
    private const val LUT_SCALE = 10.0
    private val LINEAR_LUT = FloatArray(((LUT_MAX_DB - LUT_MIN_DB) * LUT_SCALE).toInt() + 1) { i ->
        10.0.pow((LUT_MIN_DB + i / LUT_SCALE) / 20.0).toFloat()
    }

    /** Jedním průchodem WAV změří 50ms bloky výkonu všech kanálů (případně i [LevelMeter]). */
    fun measureBlockPowers(wav: File, measureLevels: Boolean = false): WavBlockPowers = WavSource(wav).use { source ->
        val channels = source.channels
        val block = source.sampleRate / BLOCKS_PER_SECOND
        val filters = Array(channels) { HighPass(source.sampleRate) }
        val powers = List(channels) { FloatList() }
        val sums = DoubleArray(channels)
        val meter = if (measureLevels) LevelMeter(source.sampleRate * channels) else null
        var inBlock = 0
        var fullBlocks = 0
        fun endBlock(complete: Boolean) {
            for (c in 0 until channels) { powers[c].add((sums[c] / inBlock).toFloat()); sums[c] = 0.0 }
            if (complete) fullBlocks++
            inBlock = 0
        }
        val buf = ShortArray(4096)
        while (true) {
            val n = source.read(buf)
            if (n <= 0) break
            meter?.add(buf, n)
            val frames = n / channels
            for (f in 0 until frames) {
                for (c in 0 until channels) {
                    val v = filters[c].next(buf[channels * f + c] / 32768.0)
                    sums[c] += v * v
                }
                if (++inBlock == block) endBlock(complete = true)
            }
        }
        if (inBlock > 0) endBlock(complete = false)
        WavBlockPowers(source.sampleRate, channels, block, powers.map { it.toArray() }, fullBlocks, meter?.levels())
    }

    /**
     * Hladina šumu pro každý blok. Z okna před a po se bere vyšší hodnota, takže se po příchodu
     * do hluku zvýší hned. V úsecích bez zvuku je nekonečno – tam se řeč nehledá.
     */
    fun noiseDb(power: FloatArray): DoubleArray {
        val window = FloatArray(NOISE_WINDOW_BLOCKS)
        fun percentileDb(from: Int, to: Int): Double {
            var n = 0
            for (i in max(0, from) until min(power.size, to)) if (power[i] > 1e-10f) window[n++] = power[i]
            if (n < NOISE_STEP_BLOCKS) return Double.NEGATIVE_INFINITY
            window.sort(0, n)
            return db(window[((n - 1) * NOISE_PERCENTILE).toInt()].toDouble())
        }
        val result = DoubleArray(power.size)
        for (from in power.indices step NOISE_STEP_BLOCKS) {
            val to = min(power.size, from + NOISE_STEP_BLOCKS)
            val noise = max(percentileDb(to - NOISE_WINDOW_BLOCKS, to), percentileDb(from, from + NOISE_WINDOW_BLOCKS))
            result.fill(if (noise == Double.NEGATIVE_INFINITY) Double.POSITIVE_INFINITY else noise, from, to)
        }
        return result
    }

    /** Hlasitost v dB vyhlazená přes 400 ms kolem bloku [i]. */
    fun levelDb(power: FloatArray, i: Int): Double {
        var sum = 0.0
        var count = 0
        for (j in max(0, i - SMOOTHING_BLOCKS / 2) until min(power.size, i + SMOOTHING_BLOCKS / 2)) {
            sum += power[j]; count++
        }
        return db(sum / count)
    }

    /** Pauzy doplní plynulým přechodem mezi sousední řečí; false, když v záznamu řeč není. */
    fun fillPauses(gain: FloatArray): Boolean {
        var last = -1
        for (i in gain.indices) {
            if (gain[i].isNaN()) continue
            if (last < 0) {
                gain.fill(gain[i], 0, i)
            } else {
                for (j in last + 1 until i) gain[j] = gain[last] + (gain[i] - gain[last]) * (j - last) / (i - last)
            }
            last = i
        }
        if (last < 0) return false
        gain.fill(gain[last], last, gain.size)
        return true
    }

    fun smooth(gain: FloatArray): FloatArray {
        val half = SMOOTHING_BLOCKS / 2
        val weights = FloatArray(2 * half + 1) { (0.5 + 0.5 * cos(PI * (it - half) / (half + 1))).toFloat() }
        val total = weights.sum()
        return FloatArray(gain.size) { i ->
            var sum = 0f
            for (w in weights.indices) sum += weights[w] * gain[(i + w - half).coerceIn(gain.indices)]
            sum / total
        }
    }

    /** Butterworthův filtr 4. řádu (dvě sekce 2. řádu). */
    class HighPass(sampleRate: Int) {
        private val first = Section(sampleRate, 0.5412)
        private val second = Section(sampleRate, 1.3066)
        fun next(x: Double) = second.next(first.next(x))

        private class Section(sampleRate: Int, q: Double) {
            private val w = 2 * PI * HIGH_PASS_HZ / sampleRate
            private val alpha = sin(w) / (2 * q)
            private val b0 = (1 + cos(w)) / 2 / (1 + alpha)
            private val a1 = -2 * cos(w) / (1 + alpha)
            private val a2 = (1 - alpha) / (1 + alpha)
            private var x1 = 0.0
            private var x2 = 0.0
            private var y1 = 0.0
            private var y2 = 0.0

            fun next(x: Double): Double {
                val y = b0 * (x - 2 * x1 + x2) - a1 * y1 - a2 * y2
                x2 = x1; x1 = x; y2 = y1; y1 = y
                return y
            }
        }
    }

    /** Rostoucí pole floatů bez boxování. */
    class FloatList {
        private var data = FloatArray(1024)
        var size = 0
            private set
        fun add(v: Float) {
            if (size == data.size) data = data.copyOf(size * 2)
            data[size++] = v
        }
        operator fun get(index: Int): Float = data[index]
        fun toArray(): FloatArray = data.copyOf(size)
    }

    fun db(power: Double) = 10 * log10(power + 1e-12)
    fun linear(db: Double): Float {
        if (db >= LUT_MIN_DB && db < LUT_MAX_DB) {
            val pos = (db - LUT_MIN_DB) * LUT_SCALE
            val i = pos.toInt()
            val frac = (pos - i).toFloat()
            val a = LINEAR_LUT[i]
            return a + (LINEAR_LUT[i + 1] - a) * frac
        }
        if (db == LUT_MAX_DB) return LINEAR_LUT[LINEAR_LUT.lastIndex]
        return 10.0.pow(db / 20).toFloat()
    }
}
