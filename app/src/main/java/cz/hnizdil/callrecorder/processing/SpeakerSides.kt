package cz.hnizdil.callrecorder.processing

import cz.hnizdil.callrecorder.data.CallDirection
import cz.hnizdil.callrecorder.recording.ChannelLevels

/**
 * Určí, kteří mluvčí z přepisu jsou uživatel. U ucha je uživatel silnější v 1. mikrofonu a druhá
 * strana ve 2. (na Pixelu zhruba +4 a −2 dB); s jedním mikrofonem je prostě hlasitější.
 */
object SpeakerSides {
    private const val MIN_STEREO_SPREAD_DB = 2.0
    private const val MIN_MONO_SPREAD_DB = 3.0
    /** Hranice mezi naměřenými hodnotami, když mluví jen jeden. */
    private const val SINGLE_SPEAKER_DB = 1.0
    /** Podíl řeči ve větě, od kterého věta patří jen jednomu. */
    private const val CLEAR_SHARE = 0.8

    /** [onlyMine]: druhá strana v nahrávce není, i když rozpoznávání slyší víc hlasů. [headset]: zvuk šel do sluchátek nebo auta, jediný hlas v nahrávce je tedy uživatelův. */
    fun mySpeakers(
        phrases: List<TranscribedPhrase>,
        levels: ChannelLevels?,
        direction: CallDirection,
        headset: Boolean = false,
        onlyMine: Boolean = false,
    ): Set<Int?> {
        if (phrases.isEmpty()) return emptySet()
        if (onlyMine) return phrases.map { it.speaker }.toSet()
        if (headset && phrases.all { it.speaker == phrases[0].speaker }) return setOf(phrases[0].speaker)
        // Od nejvíc mluvícího; hranici určují dva hlavní, ne krátké omyly diarizace.
        val bySpeaker = phrases.groupBy { it.speaker }.entries.sortedByDescending { (_, p) -> p.sumOf { it.durationMs } }
        val scores = levels?.let { l ->
            bySpeaker.mapNotNull { (speaker, p) -> score(l, p)?.let { speaker to it } }
        }.orEmpty()
        val boundary = when {
            levels == null || scores.isEmpty() -> null
            scores.size == 1 -> SINGLE_SPEAKER_DB.takeIf { levels.channels == 2 }
            else -> {
                val (a, b) = scores.take(2).map { it.second }
                val minSpread = if (levels.channels == 2) MIN_STEREO_SPREAD_DB else MIN_MONO_SPREAD_DB
                ((a + b) / 2).takeIf { kotlin.math.abs(a - b) >= minSpread }
            }
        }
        if (boundary != null) return scores.filter { it.second > boundary }.map { it.first }.toSet()

        // Kdo hovor přijal, promluví první.
        val first = phrases.minBy { it.startMs }.speaker
        return if (direction == CallDirection.INCOMING) setOf(first) else bySpeaker.map { it.key }.toSet() - first
    }

    /**
     * Která věta je uživatelova v přímém záznamu, kde má každá strana svůj kanál; null = hlasitost chybí.
     * Nejde porovnat hlasitost kanálů: druhá strana bývá i o 15 dB silnější, a kdyby do věty jen krátce promluvila,
     * připadla by jí celá. Počítá se proto, jak dlouho ve větě kdo mluví. Když mluví skoro jen jeden, je to jeho věta;
     * když oba, platí mluvčí z rozpoznávání, o kterém rozhodly jeho jednoznačné věty.
     */
    fun mineByChannel(phrases: List<TranscribedPhrase>, levels: ChannelLevels?): List<Boolean>? {
        if (levels?.channels != 2) return null
        val thresholds = List(2) { speechThreshold(levels, it) }
        val shares = phrases.map { p ->
            val (me, other) = List(2) { levels.countAbove(it, p.startMs..p.startMs + p.durationMs, thresholds[it]) }
            if (me + other == 0) null else me.toDouble() / (me + other)
        }
        fun clear(share: Double?) = when {
            share == null -> null
            share >= CLEAR_SHARE -> true
            share <= 1 - CLEAR_SHARE -> false
            else -> null
        }
        val mySpeakers = phrases.indices.groupBy { phrases[it].speaker }.filterValues { own ->
            val votes = own.mapNotNull { clear(shares[it]) }
            if (votes.isNotEmpty()) votes.count { it } * 2 > votes.size
            else own.mapNotNull { shares[it] }.let { it.isNotEmpty() && it.average() > 0.5 }
        }.keys
        return phrases.indices.map { clear(shares[it]) ?: (phrases[it].speaker in mySpeakers) }
    }

    /** Nad touto hlasitostí se v kanálu mluví; odvozuje se od hlasité řeči i od šumu právě tohoto kanálu. */
    private fun speechThreshold(levels: ChannelLevels, channel: Int): Double {
        val loud = levels.percentileDb(channel, 0.95)
        return maxOf(loud - 20, levels.percentileDb(channel, 0.1) + 10, -55.0).coerceAtMost(maxOf(loud - 6, -55.0))
    }

    private fun score(levels: ChannelLevels, phrases: List<TranscribedPhrase>): Double? {
        val ranges = phrases.map { it.startMs..it.startMs + it.durationMs }
        val first = levels.meanDb(0, ranges) ?: return null
        return if (levels.channels == 2) first - (levels.meanDb(1, ranges) ?: return null) else first
    }
}
