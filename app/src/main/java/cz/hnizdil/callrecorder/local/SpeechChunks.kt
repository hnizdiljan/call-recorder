package cz.hnizdil.callrecorder.local

import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tanh

/** Úsek nahrávky ve vzorcích, [start] včetně, [end] bez. */
data class Chunk(val start: Int, val end: Int)

/**
 * Dělí nahrávku na celky řeči pro místní model. Ticho vynechá (Whisper si v něm vymýšlí věty)
 * a zachovává pauzy mezi promluvami, aby se daly seřadit obě strany hovoru
 * a Whisper se vejde do svého 30sekundového okna.
 */
object SpeechChunks {
    const val RATE = 16_000
    private const val FRAME = RATE / 50 // 20 ms
    private const val GAP_FRAMES = 20 // díra do 0,4 s patří k řeči
    private const val MIN_FRAMES = 10 // kratší zvuk než 0,2 s je šum
    private const val PAD_FRAMES = 12 // 0,24 s okraj kolem řeči
    private const val CONTRAST_DB = 15.0
    private const val QUIET_DB = -45.0 // tišší souvislý zvuk je šum, ne řeč

    fun split(audio: FloatArray, maxSeconds: Float = 25f): List<Chunk> = split(frameDb(audio), maxSeconds)

    /** Hlasitost 20ms rámců v dB. */
    fun frameDb(audio: FloatArray): DoubleArray = DoubleArray(audio.size / FRAME) { i ->
        var sum = 0.0
        for (j in i * FRAME until (i + 1) * FRAME) sum += audio[j] * audio[j]
        10 * log10(sum / FRAME + 1e-10)
    }

    /** [db] je hlasitost 20ms rámců; vrací úseky ve vzorcích. */
    fun split(db: DoubleArray, maxSeconds: Float = 25f): List<Chunk> {
        val n = db.size
        if (n == 0) return emptyList()
        // Práh 10 dB nad šumem pozadí (10. percentil je ticho mezi větami). Když hlasitost skoro nekolísá,
        // v nahrávce buď někdo mluví bez přestávky, nebo je v ní jen šum – rozhodne celková hlasitost.
        val sorted = db.sorted()
        val floor = sorted[(n - 1) / 10]
        val loud = sorted[max(0, n - MIN_FRAMES)]
        val threshold = when {
            loud - floor >= CONTRAST_DB -> floor + 10
            sorted[(n - 1) / 2] > QUIET_DB -> loud - CONTRAST_DB
            else -> return emptyList()
        }.coerceAtLeast(-60.0)
        val runs = mutableListOf<IntArray>()
        var start = -1
        for (i in 0..n) {
            val speech = i < n && db[i] > threshold
            if (speech && start < 0) start = i
            if (!speech && start >= 0) {
                val last = runs.lastOrNull()
                if (last != null && start - last[1] <= GAP_FRAMES) last[1] = i else runs += intArrayOf(start, i)
                start = -1
            }
        }
        val maxFrames = (maxSeconds * 50).toInt()
        val groups = mutableListOf<IntArray>()
        for (r in runs.filter { it[1] - it[0] >= MIN_FRAMES }) {
            var s = max(groups.lastOrNull()?.get(1) ?: 0, r[0] - PAD_FRAMES)
            val e = min(n, r[1] + PAD_FRAMES)
            while (e - s > maxFrames) {
                // Dlouhou řeč rozřízneme v nejtišším místě posledních dvou sekund.
                val end = ((s + maxFrames - min(100, maxFrames / 3))..(s + maxFrames)).minBy { db[it] }
                groups += intArrayOf(s, end)
                s = end
            }
            groups += intArrayOf(s, e)
        }
        return groups.map { Chunk(it[0] * FRAME, it[1] * FRAME) }
    }

    /** Zesílí tichý úsek (tanh zabrání přebuzení) a přidá okraj ticha, jak to modely čekají. */
    fun prepare(samples: FloatArray): FloatArray {
        var sum = 0.0
        for (v in samples) sum += v * v
        val rms = sqrt(sum / max(1, samples.size))
        val gain = min(30.0, 0.08 / (rms + 1e-6)).toFloat()
        val out = FloatArray(LEAD + samples.size + TAIL)
        for (i in samples.indices) out[LEAD + i] = tanh(samples[i] * gain)
        return out
    }

    private const val LEAD = 4_800
    private const val TAIL = 8_000
}
