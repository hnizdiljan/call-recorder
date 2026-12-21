package cz.hnizdil.callrecorder.ui.calls

import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallListRow
import cz.hnizdil.callrecorder.data.SummaryDao
import cz.hnizdil.callrecorder.data.TranscriptDao
import cz.hnizdil.callrecorder.data.foldForSearch
import cz.hnizdil.callrecorder.data.ftsQuery
import cz.hnizdil.callrecorder.data.searchWords
import cz.hnizdil.callrecorder.data.toListRow

/** Hledání hovorů. Každé slovo může být jinde: ve jménu, čísle, shrnutí nebo přepisu. */
class CallSearch(private val transcripts: TranscriptDao, private val summaries: SummaryDao) {
    /** Čísla odpovídajících hovorů; null, když není co hledat. */
    suspend fun find(text: String, calls: List<CallListRow>): Set<Long>? {
        val words = searchWords(text)
        if (words.isEmpty()) return null
        // Telefonní číslo se často píše po trojicích.
        val digits = words.joinToString("").takeIf { joined -> joined.all(Char::isDigit) }
        val numbers = if (digits == null) emptySet() else calls.filter { digits in it.phoneNumber.orEmpty() }.mapTo(mutableSetOf()) { it.id }
        val foldedNames = calls.map { it.contactName?.let(::foldForSearch).orEmpty() }
        val phones = calls.map { it.phoneNumber.orEmpty() }
        return numbers + words.map { word ->
            val matched = mutableSetOf<Long>()
            for (i in calls.indices) {
                if (word in foldedNames[i] || word in phones[i]) matched += calls[i].id
            }
            val query = ftsQuery(word)
            if (query != null) {
                matched += summaries.searchCalls(query)
                matched += transcripts.searchCalls(query)
            }
            matched
        }.reduce { all, next -> all.apply { retainAll(next) } }
    }

    @JvmName("findEntities")
    suspend fun find(text: String, calls: List<CallEntity>): Set<Long>? = find(text, calls.map { it.toListRow() })
}
