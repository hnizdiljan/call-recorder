package cz.hnizdil.callrecorder.processing

/**
 * Dlouhé věty přepisu rozdělí na jednotlivé věty s co nejpřesnějším časem. U přímého záznamu se každá
 * strana přepisuje zvlášť a služba v ní pauzy, kdy mluví druhá strana, nepozná – vrátí pak třeba
 * čtyři minuty jako jednu „větu“ a rozhovor se po složení stran nestřídá.
 */
object LongPhrases {
    /** Delší věty se dělí; kratší necháváme, jak je služba vrátila. */
    const val MAX_MS = 12_000L
    private val END = Regex("""(?<=[.?!…])\s+""")

    fun sentences(text: String): List<String> = text.trim().split(END).map { it.trim() }.filter { it.isNotEmpty() }

    /** Podle časů slov od služby; null, když slova k textu nesedí. */
    fun byWords(phrase: TranscribedPhrase, words: List<TimedWord>): List<TranscribedPhrase>? {
        if (phrase.durationMs <= MAX_MS || words.isEmpty()) return null
        val parts = sentences(phrase.text)
        val counts = parts.map { it.split(Regex("""\s+""")).size }
        if (counts.sum() != words.size) return null
        var at = 0
        return parts.mapIndexed { i, text ->
            val first = words[at]
            val last = words[at + counts[i] - 1]
            at += counts[i]
            phrase.copy(startMs = first.startMs, durationMs = last.startMs + last.durationMs - first.startMs, text = text)
        }
    }

    /**
     * Věty rozloží do úseků [speech] (ms, seřazené), kdy strana opravdu mluví, podle délky textu.
     * Bez řeči v rozsahu věty ji vrátí beze změny.
     */
    fun bySpeech(phrase: TranscribedPhrase, speech: List<LongRange>): List<TranscribedPhrase> {
        if (phrase.durationMs <= MAX_MS) return listOf(phrase)
        val end = phrase.startMs + phrase.durationMs
        val inside = speech.mapNotNull { r ->
            val from = maxOf(r.first, phrase.startMs)
            val to = minOf(r.last, end)
            if (to > from) from..to else null
        }
        val total = inside.sumOf { it.last - it.first }
        val parts = sentences(phrase.text)
        if (total < 1_000 || parts.size < 2) return listOf(phrase)
        val chars = parts.sumOf { it.length }.toDouble()
        // Začátky úseků řeči v čase řeči (bez pauz).
        val starts = inside.runningFold(0L) { sum, r -> sum + (r.last - r.first) }
        // Čas v pořadí řeči převede na čas v nahrávce; [closing] = konec věty patří do předchozího úseku.
        fun at(spoken: Long, closing: Boolean): Long {
            for ((i, r) in inside.withIndex()) {
                val left = spoken - starts[i]
                val length = r.last - r.first
                if (left < length || (closing && left == length)) return r.first + left
            }
            return inside.last().last
        }
        var cursor = 0L
        return parts.mapIndexed { n, text ->
            val length = (total * text.length / chars).toLong()
            // Věta, které by v úseku zbyl jen zlomek času, nejspíš začíná až po tom, co domluví druhá strana.
            val segment = starts.indexOfLast { it <= cursor }.coerceAtMost(inside.size - 1)
            val rest = starts[segment + 1] - cursor
            val start = if (rest < length / 2 && segment + 1 < inside.size) starts[segment + 1] else cursor
            cursor = if (n == parts.lastIndex) total else minOf(start + length, total)
            val from = at(start, closing = false)
            val to = at(cursor, closing = true)
            phrase.copy(startMs = from, durationMs = (to - from).coerceAtLeast(0), text = text)
        }
    }
}

/** Slovo s časem, jak ho vrací služba. */
data class TimedWord(val startMs: Long, val durationMs: Long)
