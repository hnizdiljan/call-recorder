package cz.hnizdil.callrecorder.local

import cz.hnizdil.callrecorder.processing.TranscribedPhrase

/** Rozdělí text úseku na věty; časy odhadne podle délky textu (model časy slov nevrací). */
object Sentences {
    private val END = Regex("""(?<=[.?!…])\s+""")

    fun split(text: String, startMs: Int, durationMs: Int): List<TranscribedPhrase> {
        val parts = text.trim().split(END).map { it.trim() }.filter { it.isNotEmpty() }
        val total = parts.sumOf { it.length }.coerceAtLeast(1)
        var at = 0
        return parts.map { part ->
            val begin = startMs + (durationMs.toLong() * at / total)
            at += part.length
            val end = startMs + (durationMs.toLong() * at / total)
            TranscribedPhrase(null, begin, end - begin, part)
        }
    }
}
