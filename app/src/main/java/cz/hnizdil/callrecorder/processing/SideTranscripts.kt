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
        val sides = listOf(mine, others).mapIndexed { side, phrases ->
            // V dlouhém tichu si rozpoznávání občas slova vymyslí.
            val spoken = if (levels?.channels == 2) SpeakerSides.speechThreshold(levels, side).let { db -> phrases.filter { levels.countAbove(side, it.range, db) > 0 } } else phrases
            // Dlouhé kusy se rozdělí na věty v místech, kdy strana mluví, ať se rozhovor střídá jako ve skutečnosti.
            val speech = if (levels?.channels == 2) levels.rangesAbove(side, SpeakerSides.speechThreshold(levels, side)) else emptyList()
            spoken.flatMap { LongPhrases.bySpeech(it, speech) }.map { it.copy(speaker = side) }
        }
        fun loudness(phrase: TranscribedPhrase): Double {
            val side = phrase.speaker!!
            return levels?.meanDb(side, listOf(phrase.range))?.minus(levels.percentileDb(side, 0.95)) ?: 0.0
        }
        // Skoro stejná věta na obou stranách je ozvěna; patří tomu, u koho je vzhledem k jeho hlasu silnější.
        fun isEchoOf(a: TranscribedPhrase, b: TranscribedPhrase): Boolean {
            if (a.startMs > b.startMs + b.durationMs || b.startMs > a.startMs + a.durationMs) return false
            val words = searchWords(a.text).toSet()
            val same = searchWords(b.text).toSet()
            if (minOf(words.size, same.size) < ECHO_WORDS || (words intersect same).size < ECHO_SHARE * maxOf(words.size, same.size)) return false
            val (la, lb) = loudness(a) to loudness(b)
            return if (la == lb) a.speaker == ME else la < lb
        }
        val (me, other) = sides
        return (me.filter { m -> other.none { isEchoOf(m, it) } } + other.filter { o -> me.none { isEchoOf(o, it) } }).sortedBy { it.startMs }
    }

    private val TranscribedPhrase.range get() = startMs..startMs + durationMs
}
