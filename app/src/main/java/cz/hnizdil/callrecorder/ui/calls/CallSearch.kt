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
        val names = calls.map { it to foldForSearch(it.contactName.orEmpty()) }
        return numbers + words.map { word ->
            val query = ftsQuery(word)!!
            val named = names.filter { (call, name) -> word in name || word in call.phoneNumber.orEmpty() }.map { it.first }
            named.ids() + summaries.searchCalls(query) + transcripts.searchCalls(query)
        }.reduce { all, next -> all intersect next }
    }

    private fun List<CallEntity>.ids(): Set<Long> = mapTo(mutableSetOf()) { it.id }
}
