package cz.hnizdil.callrecorder.processing

import cz.hnizdil.callrecorder.data.searchWords
import cz.hnizdil.callrecorder.recording.ChannelLevels

/** Složí samostatné přepisy obou stran přímého záznamu do jednoho rozhovoru. */
object SideTranscripts {
    const val ME = 0
    const val OTHER = 1
    /** Kratší věty („Jo, jasně“) mohou oba říct opravdu najednou. */
    private const val ECHO_WORDS = 3
    /** Ozvěnu rozpoznávání občas slyší o slovo jinak. */
    private const val ECHO_SHARE = 0.75

    /** Mluvčí je strana, na které věta zazněla. [levels] null = hlasitost chybí, nic se nevynechá. */
    fun merge(mine: List<TranscribedPhrase>, others: List<TranscribedPhrase>, levels: ChannelLevels?): List<TranscribedPhrase> {
        val p95 = levels?.let { l -> DoubleArray(l.channels) { l.percentileDb(it, 0.95) } }
        fun prepare(side: Int, phrases: List<TranscribedPhrase>): List<IndexedPhrase> {
            // V dlouhém tichu si rozpoznávání občas slova vymyslí.
            val db = if (levels?.channels == 2) SpeakerSides.speechThreshold(levels, side) else null
            val spoken = if (db != null) phrases.filter { levels!!.countAbove(side, it.range, db) > 0 } else phrases
            // Dlouhé kusy se rozdělí na věty v místech, kdy strana mluví, ať se rozhovor střídá jako ve skutečnosti.
            val speech = if (db != null) levels!!.rangesAbove(side, db) else emptyList()
            return spoken
                .flatMap { LongPhrases.bySpeech(it, speech) }
                .map { phrase ->
                    val tagged = phrase.copy(speaker = side)
                    IndexedPhrase(tagged, tagged.startMs + tagged.durationMs, searchWords(tagged.text).toSet())
                }
                .sortedBy { it.phrase.startMs }
        }

        val me = prepare(ME, mine)
        val other = prepare(OTHER, others)
        val meEcho = BooleanArray(me.size)
        val otherEcho = BooleanArray(other.size)

        // Skoro stejná věta na obou stranách je ozvěna; patří tomu, u koho je vzhledem k jeho hlasu silnější.
        var lo = 0
        for (i in me.indices) {
            val m = me[i]
            while (lo < other.size && other[lo].endMs < m.phrase.startMs) lo++
            if (m.words.size < ECHO_WORDS) continue
            var j = lo
            while (j < other.size && other[j].phrase.startMs <= m.endMs) {
                val o = other[j]
                if (!(meEcho[i] && otherEcho[j]) && o.endMs >= m.phrase.startMs && o.words.size >= ECHO_WORDS) {
                    val maxWords = maxOf(m.words.size, o.words.size)
                    if (sharedWordCount(m.words, o.words) >= ECHO_SHARE * maxWords) {
                        val lm = m.loudness(levels, p95)
                        val loDb = o.loudness(levels, p95)
                        if (lm <= loDb) meEcho[i] = true else otherEcho[j] = true
                    }
                }
                j++
            }
        }

        val result = ArrayList<TranscribedPhrase>(me.size + other.size)
        var i = 0
        var j = 0
        while (i < me.size && meEcho[i]) i++
        while (j < other.size && otherEcho[j]) j++
        while (i < me.size && j < other.size) {
            if (me[i].phrase.startMs <= other[j].phrase.startMs) {
                result.add(me[i++].phrase)
                while (i < me.size && meEcho[i]) i++
            } else {
                result.add(other[j++].phrase)
                while (j < other.size && otherEcho[j]) j++
            }
        }
        while (i < me.size) {
            result.add(me[i++].phrase)
            while (i < me.size && meEcho[i]) i++
        }
        while (j < other.size) {
            result.add(other[j++].phrase)
            while (j < other.size && otherEcho[j]) j++
        }
        return result
    }

    private class IndexedPhrase(
        val phrase: TranscribedPhrase,
        val endMs: Long,
        val words: Set<String>,
    ) {
        private var cachedLoudness = Double.NaN

        fun loudness(levels: ChannelLevels?, p95: DoubleArray?): Double {
            if (cachedLoudness.isNaN()) {
                val side = phrase.speaker!!
                cachedLoudness = if (levels != null && p95 != null && side < p95.size) {
                    levels.meanDb(side, listOf(phrase.startMs..endMs))?.minus(p95[side]) ?: 0.0
                } else {
                    0.0
                }
            }
            return cachedLoudness
        }
    }

    private fun sharedWordCount(a: Set<String>, b: Set<String>): Int {
        val (smaller, larger) = if (a.size <= b.size) a to b else b to a
        var count = 0
        for (word in smaller) if (word in larger) count++
        return count
    }

    private val TranscribedPhrase.range get() = startMs..startMs + durationMs
}
