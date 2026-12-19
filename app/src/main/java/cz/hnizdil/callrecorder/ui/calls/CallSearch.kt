package cz.hnizdil.callrecorder.ui.calls

import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.SummaryDao
import cz.hnizdil.callrecorder.data.TranscriptDao
import cz.hnizdil.callrecorder.data.foldForSearch
import cz.hnizdil.callrecorder.data.ftsQuery
import cz.hnizdil.callrecorder.data.searchWords

/** Hledání hovorů. Každé slovo může být jinde: ve jménu, čísle, shrnutí nebo přepisu. */
class CallSearch(private val transcripts: TranscriptDao, private val summaries: SummaryDao) {
    /** Čísla odpovídajících hovorů; null, když není co hledat. */
    suspend fun find(text: String, calls: List<CallEntity>): Set<Long>? {
        val words = searchWords(text)
        if (words.isEmpty()) return null
        // Telefonní číslo se často píše po trojicích.
        val digits = words.joinToString("").takeIf { joined -> joined.all(Char::isDigit) }
        val numbers = if (digits == null) emptySet() else calls.filter { digits in it.phoneNumber.orEmpty() }.ids()
        val texts = summaries.searchTexts().associate { it.callId to foldForSearch(it.text) }
        return numbers + words.map { word ->
            val named = calls.filter {
                word in foldForSearch(it.contactName.orEmpty()) || word in it.phoneNumber.orEmpty() || word in texts[it.id].orEmpty()
            }
            named.ids() + transcripts.searchCalls(ftsQuery(word)!!)
        }.reduce { all, next -> all intersect next }
    }

    private fun List<CallEntity>.ids(): Set<Long> = mapTo(mutableSetOf()) { it.id }
}
