package cz.hnizdil.callrecorder.processing

import cz.hnizdil.callrecorder.data.speakersKnown
import cz.hnizdil.callrecorder.data.CallDao
import cz.hnizdil.callrecorder.data.CallDirection
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.PhraseEntity
import cz.hnizdil.callrecorder.data.StepStatus
import cz.hnizdil.callrecorder.data.SummaryDao
import cz.hnizdil.callrecorder.data.TranscriptDao
import cz.hnizdil.callrecorder.data.ftsQuery
import cz.hnizdil.callrecorder.settings.AzureSettingsStore
import cz.hnizdil.callrecorder.ui.taskLine
import cz.hnizdil.callrecorder.ui.who
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.flow.first

/** Hovor, ze kterého odpověď plyne; [startMs] je místo v nahrávce, null = celý hovor. */
data class Source(val callId: Long, val who: String, val startedAt: Long, val startMs: Long?)

data class ArchiveAnswer(val text: String, val sources: List<Source>)

/**
 * Odpovědi na otázky ze všech hovorů. Nejdřív model ze shrnutí vybere, kam se podívat, a teprve z pár přepisů
 * odpoví; celý archiv by byl drahý a nevešel by se. Soukromé hovory se neposílají.
 */
class CallArchive(
    private val calls: CallDao,
    private val transcripts: TranscriptDao,
    private val summaries: SummaryDao,
    private val azure: AzureSettingsStore,
    private val assistant: Assistant,
    private val now: () -> ZonedDateTime = ZonedDateTime::now,
) {
    suspend fun ask(text: String, previous: List<Pair<String, String>>): ArchiveAnswer {
        val settings = azure.current()
        if (!settings.isConfigured) throw ServiceException.Rejected("Chybí připojení k Azure")
        val known = calls.observeAll().first().filter { it.transcriptStatus == StepStatus.DONE && !it.localOnly }
        if (known.isEmpty()) throw ServiceException.Rejected("Zatím tu není žádný přepsaný hovor, ze kterého by šlo odpovědět")
        val byId = known.associateBy { it.id }
        val question = Question(text, previous.takeLast(MAX_PREVIOUS), MOMENT.format(now()), settings.userName)
        val lead = assistant.choose(question, index(known), settings)
        val chosen = lead.calls.mapNotNull(byId::get).distinct()
        if (lead.answer != null) return ArchiveAnswer(lead.answer, chosen.take(MAX_SOURCES).map { it.source(null) })

        val found = lead.words.mapNotNull(::ftsQuery).flatMap { transcripts.searchCalls(it) }.groupingBy { it }.eachCount()
            .entries.sortedByDescending { it.value }.mapNotNull { byId[it.key] }
        val read = (chosen + found).distinct().take(MAX_CALLS)
        if (read.isEmpty()) return ArchiveAnswer("V hovorech o tom nic není.", emptyList())
        val phrases = read.associate { it.id to transcripts.getPhrases(it.id) }
        val reply = assistant.answer(question, transcripts(read, phrases), settings)
        val sources = reply.places.mapNotNull { place ->
            val call = byId[place.callId] ?: return@mapNotNull null
            phrases[place.callId]?.getOrNull(place.phrase)?.let { call.source(it.startMs) }
        }
        return ArchiveAnswer(reply.text, sources.distinct().take(MAX_SOURCES))
    }

    private fun CallEntity.source(startMs: Long?) = Source(id, who, startedAt, startMs)

    /** Seznam hovorů od nejnovějšího; co se nevejde, jsou nejstarší hovory a najde je už jen hledání slov. */
    private suspend fun index(known: List<CallEntity>): String {
        val texts = summaries.observeSummaries().first().associateBy { it.callId }
        val tasks = (summaries.observeOpenTasks().first() + summaries.observeDoneTasks().first()).groupBy { it.task.callId }
        return buildString {
            for (call in known.sortedByDescending { it.startedAt }) {
                val entry = buildString {
                    append(heading(call))
                    val summary = texts[call.id]
                    if (summary == null) append("\nBez shrnutí.") else {
                        append("\n${summary.title}. ${summary.summary}")
                        summary.keyPoints.forEach { append("\n- $it") }
                    }
                    tasks[call.id].orEmpty().forEach { append("\n- ${if (it.task.done) "splněný úkol" else "úkol"}: ${taskLine(it.task, call.who)}") }
                    append("\n\n")
                }
                if (length + entry.length > MAX_INDEX) break
                append(entry)
            }
        }
    }

    private fun transcripts(read: List<CallEntity>, phrases: Map<Long, List<PhraseEntity>>) = buildString {
        // Každému hovoru stejný díl místa, ať jeden dlouhý nevytlačí ostatní.
        val share = MAX_TRANSCRIPTS / read.size
        for (call in read) {
            append(heading(call)).append('\n')
            val end = length + share
            val known = speakersKnown(phrases.getValue(call.id), call.micMode)
            for ((i, phrase) in phrases.getValue(call.id).withIndex()) {
                val who = if (!known) "" else if (phrase.isMe) "Já: " else "${call.who}: "
                val line = "$i. $who${phrase.shownText}\n"
                if (length + line.length > end) {
                    append("(zbytek hovoru se nevešel)\n")
                    break
                }
                append(line)
            }
            append('\n')
        }
    }

    private fun heading(call: CallEntity): String {
        val kind = when (call.direction) {
            CallDirection.INCOMING -> "příchozí"
            CallDirection.OUTGOING -> "odchozí"
            CallDirection.UNKNOWN -> "hovor"
        }
        return "[${call.id}] ${MOMENT.format(Instant.ofEpochMilli(call.startedAt).atZone(now().zone))}, $kind, ${call.who}"
    }

    private companion object {
        const val MAX_PREVIOUS = 3
        const val MAX_CALLS = 6
        const val MAX_SOURCES = 4
        /** Znaky, ne tokeny; čeština má na token asi tři. */
        const val MAX_INDEX = 60_000
        const val MAX_TRANSCRIPTS = 150_000
        val MOMENT: DateTimeFormatter = DateTimeFormatter.ofPattern("EEEE d. M. yyyy H:mm", Locale.forLanguageTag("cs"))
    }
}
