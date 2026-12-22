package cz.hnizdil.callrecorder.processing

import cz.hnizdil.callrecorder.recording.ChannelLevels
import kotlin.math.pow
import kotlin.math.sqrt
import kotlinx.serialization.Serializable

/** Slovo přepisu a kdy v nahrávce zaznělo. */
@Serializable
data class SpokenWord(val startMs: Long, val endMs: Long, val text: String) {
    val endsSentence: Boolean get() = text.last() in ".?!…"
}

/** Kdo v úseku (ms) mluví: 1 = jen uživatel, -1 = jen druhá strana, 0 = nejde poznat. */
fun interface Voices {
    fun mine(range: LongRange): Double

    companion object {
        /** Rozdíl hlasitosti stran, od kterého je jasné, kdo mluví. */
        private const val CLEAR_DB = 12.0
        private const val MIN_BLOCKS = 50
        private const val MIN_SPREAD_DB = 6.0
        /** Jeden hlas rozdělený napůl dá asi 2,7; dva hlasy u ucha naměřily přes 5. */
        private const val MIN_SEPARATION = 4.0

        /** Přímý záznam: kanál pro každou stranu. Každá se měří proti svému hlasu, druhá bývá o hodně silnější. */
        fun byTracks(levels: ChannelLevels): Voices {
            val thresholds = List(2) { SpeakerSides.speechThreshold(levels, it) }
            val loud = List(2) { levels.percentileDb(it, 0.95) }
            return Voices { range ->
                val (me, other) = List(2) { levels.meanAbove(it, range, thresholds[it]) - loud[it] }
                ((me - other) / CLEAR_DB).coerceIn(-1.0, 1.0)
            }
        }

        /**
         * Dva mikrofony telefonu u ucha: uživatel je silnější v prvním, druhá strana ve druhém. Null, když rozdíly
         * netvoří dvě jasné skupiny (hlasitý odposlech, sluchátka) – mluvčí by se jen hádali.
         */
        fun byMicrophones(levels: ChannelLevels): Voices? {
            val channels = List(2) { levels.loudest(it, 1) }
            val thresholds = List(2) { maxOf(levels.percentileDb(it, 0.95) - 20, levels.percentileDb(it, 0.1) + 10) }
            val differences = channels[0].indices.map { i ->
                (channels[0][i] - channels[1][i]).toDouble().takeIf { (0..1).any { c -> channels[c][i] > thresholds[c] } }
            }
            val spoken = differences.filterNotNull().sorted()
            if (spoken.size < MIN_BLOCKS) return null
            var other = spoken[spoken.size / 10]
            var me = spoken[spoken.size * 9 / 10]
            repeat(20) {
                val (low, high) = spoken.partition { it <= (other + me) / 2 }
                if (low.isEmpty() || high.isEmpty()) return null
                other = low.average()
                me = high.average()
            }
            val middle = (other + me) / 2
            val within = sqrt(spoken.sumOf { (it - if (it <= middle) other else me).pow(2) } / spoken.size)
            if (me - other < maxOf(MIN_SPREAD_DB, MIN_SEPARATION * within)) return null
            return Voices { range ->
                val from = (range.first / ChannelLevels.BLOCK_MS).toInt().coerceIn(0, differences.size)
                val to = ((range.last + ChannelLevels.BLOCK_MS - 1) / ChannelLevels.BLOCK_MS).coerceIn(from.toLong(), differences.size.toLong()).toInt()
                val heard = differences.subList(from, to).filterNotNull()
                if (heard.isEmpty()) 0.0 else ((heard.average() - middle) / (me - middle)).coerceIn(-1.0, 1.0)
            }
        }
    }
}

/**
 * Rozdělí přepis společné nahrávky mezi uživatele a druhou stranu podle toho, kdo při slově mluví.
 * Strana přímého záznamu přepsaná samostatně dá modelu jen útržky („jo“, „hm“) a ten v nich nepozná ani jazyk.
 */
object WordSpeakers {
    /** Slovo bez dalšího za sebou doznívá nejvýš takhle dlouho. */
    private const val TAIL_MS = 400L
    private const val PAUSE_MS = 600L

    fun split(words: List<SpokenWord>, voices: Voices): List<TranscribedPhrase> {
        if (words.isEmpty()) return emptyList()
        val sides = speakers(words, voices)
        val phrases = mutableListOf<MutableList<Int>>()
        for (i in words.indices) {
            if (i == 0 || sides[i] != sides[i - 1] || words[i - 1].endsSentence) phrases += mutableListOf(i) else phrases.last() += i
        }
        return phrases.map { part ->
            val start = words[part.first()].startMs
            TranscribedPhrase(sides[part.first()], start, words[part.last()].endMs - start, part.joinToString(" ") { words[it].text })
        }
    }

    /**
     * Nejlevnější střídání mluvčích: proti tomu, kdo je při slově slyšet, stojí cena za změnu. Uprostřed věty je
     * vysoká, jinak by krátké „jo“ druhé strany vzalo mluvčímu kus věty.
     */
    private fun speakers(words: List<SpokenWord>, voices: Voices): List<Int> {
        val mine = words.indices.map { i -> voices.mine(heardIn(words, i)) }
        var cost = doubleArrayOf(-mine[0], mine[0])
        val cameFrom = words.indices.drop(1).map { i ->
            val change = changeCost(words[i - 1], words[i])
            val from = IntArray(2) { side -> if (cost[side] <= cost[1 - side] + change) side else 1 - side }
            cost = DoubleArray(2) { side -> cost[from[side]] + (if (from[side] == side) 0.0 else change) + if (side == SideTranscripts.ME) -mine[i] else mine[i] }
            from
        }
        val last = if (cost[SideTranscripts.ME] <= cost[SideTranscripts.OTHER]) SideTranscripts.ME else SideTranscripts.OTHER
        return cameFrom.asReversed().runningFold(last) { side, from -> from[side] }.asReversed()
    }

    private fun changeCost(before: SpokenWord, after: SpokenWord) = when {
        before.endsSentence -> 0.3
        after.startMs - before.endMs > PAUSE_MS -> 0.8
        before.text.endsWith(",") -> 1.0
        else -> 3.0
    }

    /** Kdy je slovo slyšet, bez začátku dalšího. */
    private fun heardIn(words: List<SpokenWord>, i: Int): LongRange {
        val end = minOf(words[i].endMs + TAIL_MS, words.getOrNull(i + 1)?.startMs ?: Long.MAX_VALUE)
        return words[i].startMs..end.coerceAtLeast(words[i].startMs + 1)
    }
}
