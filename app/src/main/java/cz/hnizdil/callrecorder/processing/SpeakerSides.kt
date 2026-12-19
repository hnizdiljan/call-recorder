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

    /** Přímý záznam má každou stranu ve svém kanálu, rozhoduje se tedy u každé věty zvlášť; null = hlasitost chybí. */
    fun isMineByChannel(phrase: TranscribedPhrase, levels: ChannelLevels?): Boolean? =
        levels?.takeIf { it.channels == 2 }?.let { score(it, listOf(phrase)) }?.let { it > 0 }

    private fun score(levels: ChannelLevels, phrases: List<TranscribedPhrase>): Double? {
        val ranges = phrases.map { it.startMs..it.startMs + it.durationMs }
        val first = levels.meanDb(0, ranges) ?: return null
        return if (levels.channels == 2) first - (levels.meanDb(1, ranges) ?: return null) else first
    }
}
