package cz.hnizdil.callrecorder.data

import kotlin.math.roundToInt

private const val OVERVIEW_MIN_BAND = 0.025f
private const val OVERVIEW_MERGE_GAP = 0.025f
private const val STRIP_SCALE = 1000

/**
 * Zakóduje proužek rozhovoru do krátkého textu (`"0-250,500-1000|100-400"`), aby seznam hovorů
 * nemusel číst věty přepisu ani soubory hlasitosti. Prázdný text = vypočítáno, ale bez řeči.
 */
fun encodeOverviewStrip(segments: List<SpeechSegment>, durationMs: Long): String {
    if (segments.isEmpty() || durationMs <= 0L) return ""
    val ordered = if (isOrdered(segments)) segments else segments.sortedBy { it.startMs }
    val mine = encodeLane(ordered, durationMs, mine = true)
    val theirs = encodeLane(ordered, durationMs, mine = false)
    if (mine.isEmpty() && theirs.isEmpty()) return ""
    return "$mine|$theirs"
}

/** Zkratka pro přepis: při chybějící délce hovoru vezme konec poslední věty. */
fun encodePhrasesStrip(phrases: List<PhraseEntity>, durationSec: Int?): String {
    if (phrases.isEmpty()) return ""
    val segments = phrases.map { SpeechSegment(it.startMs, it.durationMs, it.isMe) }
    val durationMs = durationSec?.takeIf { it > 0 }?.times(1000L)
        ?: segments.maxOfOrNull { it.startMs + it.durationMs } ?: 0L
    return encodeOverviewStrip(segments, durationMs)
}

/** Přečte uložený proužek zpět na úseky (0–1) uživatele a druhé strany; null pro prázdný nebo poškozený text. */
fun decodeStripBands(raw: String): Pair<List<Pair<Float, Float>>, List<Pair<Float, Float>>>? {
    if (raw.isEmpty()) return null
    val sep = raw.indexOf('|')
    if (sep < 0) return null
    val mine = parseLane(raw.substring(0, sep)) ?: return null
    val theirs = parseLane(raw.substring(sep + 1)) ?: return null
    if (mine.isEmpty() && theirs.isEmpty()) return null
    return mine to theirs
}

private fun isOrdered(segments: List<SpeechSegment>): Boolean {
    for (i in 1 until segments.size) {
        if (segments[i].startMs < segments[i - 1].startMs) return false
    }
    return true
}

private fun encodeLane(segments: List<SpeechSegment>, durationMs: Long, mine: Boolean): String {
    val starts = mutableListOf<Float>()
    val ends = mutableListOf<Float>()
    for (s in segments) {
        if (s.isMe != mine) continue
        val from = (s.startMs.toFloat() / durationMs).coerceIn(0f, 1f - OVERVIEW_MIN_BAND)
        val to = ((s.startMs + s.durationMs).toFloat() / durationMs).coerceIn(minOf(from + OVERVIEW_MIN_BAND, 1f), 1f)
        if (starts.isNotEmpty() && from - ends.last() <= OVERVIEW_MERGE_GAP) {
            ends[ends.lastIndex] = maxOf(ends.last(), to)
        } else {
            starts += from
            ends += to
        }
    }
    if (starts.isEmpty()) return ""
    return buildString {
        for (i in starts.indices) {
            if (i > 0) append(',')
            val from = (starts[i] * STRIP_SCALE).roundToInt().coerceIn(0, STRIP_SCALE)
            val to = (ends[i] * STRIP_SCALE).roundToInt().coerceIn(from, STRIP_SCALE)
            append(from).append('-').append(to)
        }
    }
}

private fun parseLane(part: String): List<Pair<Float, Float>>? {
    if (part.isEmpty()) return emptyList()
    val bands = mutableListOf<Pair<Float, Float>>()
    var pos = 0
    while (pos <= part.length) {
        val comma = part.indexOf(',', pos).let { if (it < 0) part.length else it }
        val dash = part.indexOf('-', pos)
        if (dash <= pos || dash >= comma) return null
        val from = part.substring(pos, dash).toIntOrNull() ?: return null
        val to = part.substring(dash + 1, comma).toIntOrNull() ?: return null
        if (from !in 0..STRIP_SCALE || to !in from..STRIP_SCALE) return null
        bands += (from / STRIP_SCALE.toFloat()) to (to / STRIP_SCALE.toFloat())
        pos = comma + 1
    }
    return bands
}
