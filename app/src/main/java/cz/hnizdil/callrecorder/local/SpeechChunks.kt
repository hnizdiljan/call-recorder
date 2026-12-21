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
 * a sousední úseky spojí do celků nejvýš [maxSeconds] dlouhých: model pak má souvislosti
 * a Whisper se vejde do svého 30sekundového okna.
 */
object SpeechChunks {
    const val RATE = 16_000
    private const val FRAME = RATE / 50 // 20 ms
    private const val GAP_FRAMES = 20 // díra do 0,4 s patří k řeči
    private const val MIN_FRAMES = 10 // kratší zvuk než 0,2 s je šum
    private const val PAD_FRAMES = 12 // 0,24 s okraj kolem řeči
    private const val SHORT_FRAMES = 500 // úsek pod 10 s nemá dost souvislostí
    private const val NEAR_FRAMES = 150 // přes delší ticho než 3 s se úseky nespojují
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
        val loud = sorted[(n - 1) * 95 / 100]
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
            var s = max(0, r[0] - PAD_FRAMES)
            val e = min(n, r[1] + PAD_FRAMES)
            val last = groups.lastOrNull()
            if (last != null && e - last[0] <= maxFrames) {
                last[1] = e
                continue
            }
            while (e - s > maxFrames) {
                val cut = quietest(db, s + maxFrames * 4 / 5, s + maxFrames)
                groups += intArrayOf(s, cut)
                s = cut
            }
            groups += intArrayOf(s, e)
        }
        balanceEnd(groups, db, maxFrames)
        return groups.map { Chunk(it[0] * FRAME, it[1] * FRAME) }
    }

    /**
     * Na konec hovoru často zbyde jen krátké rozloučení a model v něm bez souvislostí nepozná ani češtinu.
     * Poslední dva úseky se proto rozdělí znovu, zhruba napůl v nejtišším místě.
     */
    private fun balanceEnd(groups: List<IntArray>, db: DoubleArray, maxFrames: Int) {
        val (before, last) = groups.takeLast(2).takeIf { it.size == 2 } ?: return
        if (last[1] - last[0] >= SHORT_FRAMES || last[0] - before[1] > NEAR_FRAMES) return
        val length = last[1] - before[0]
        val from = max(before[0] + length * 2 / 5, last[1] - maxFrames)
        val to = min(before[0] + length * 3 / 5, before[0] + maxFrames)
        if (from > to) return
        val cut = quietest(db, from, to)
        before[1] = cut
        last[0] = cut
    }

    /** Nejtišší místo mezi rámci [from] a [to], ať řez nepadne doprostřed slova; ze stejně tichých to pozdější. */
    private fun quietest(db: DoubleArray, from: Int, to: Int): Int =
        (to downTo from).minBy { i -> (i - 5..i + 5).sumOf { db[it.coerceIn(db.indices)] } }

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
    const val LEAD_MS = LEAD * 1000 / RATE
    private const val TAIL = 8_000
}
