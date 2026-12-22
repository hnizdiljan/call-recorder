package cz.hnizdil.callrecorder.processing

import cz.hnizdil.callrecorder.i18n.Texts
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.data.CallDao
import cz.hnizdil.callrecorder.data.CallDirection
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.PhraseEntity
import cz.hnizdil.callrecorder.data.SummaryDao
import cz.hnizdil.callrecorder.data.SummaryEntity
import cz.hnizdil.callrecorder.data.TaskEntity
import cz.hnizdil.callrecorder.data.TranscriptDao
import cz.hnizdil.callrecorder.data.ftsQuery
import cz.hnizdil.callrecorder.data.searchWords
import cz.hnizdil.callrecorder.data.speakersKnown
import cz.hnizdil.callrecorder.settings.AzureSettingsStore
import cz.hnizdil.callrecorder.ui.taskLine
import cz.hnizdil.callrecorder.ui.who
import java.time.Instant
import java.time.ZonedDateTime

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
    private val language: () -> String = { Texts.output.toLanguageTag() },
) {
    private val labels get() = PromptWords.of(language())

    suspend fun ask(text: String, previous: List<Pair<String, String>>): ArchiveAnswer {
        val settings = azure.current()
        if (!settings.isConfigured) throw ServiceException.Rejected(tr("Chybí připojení k Azure"))
        val known = calls.findTranscribedPublic()
        if (known.isEmpty()) throw ServiceException.Rejected(tr("Zatím tu není žádný přepsaný hovor, ze kterého by šlo odpovědět"))
        val byId = known.associateBy { it.id }
        val question = Question(text, previous.takeLast(MAX_PREVIOUS), labels.moment.format(now()), settings.userName, language())
        val lead = assistant.choose(question, index(known), settings)
        val chosen = lead.calls.mapNotNull(byId::get).distinct()
        if (lead.answer != null) return ArchiveAnswer(lead.answer, chosen.take(MAX_SOURCES).map { it.source(null) })

        val found = lead.words.mapNotNull(::ftsQuery).flatMap { transcripts.searchCalls(it) }.groupingBy { it }.eachCount()
            .entries.sortedByDescending { it.value }.mapNotNull { byId[it.key] }
        // Mezi dvěma dotazy mohl uživatel hovor označit za soukromý nebo ho smazat.
        val read = (chosen + found).distinct().filter { calls.getById(it.id)?.localOnly == false }.take(MAX_CALLS)
        if (read.isEmpty()) return ArchiveAnswer(tr("V hovorech o tom nic není."), emptyList())
        val phrases = read.associate { it.id to transcripts.getPhrases(it.id) }
        val reply = assistant.answer(question, transcripts(read, phrases, lead.words.flatMap(::searchWords)), settings)
        val sources = reply.places.mapNotNull { place ->
            val call = byId[place.callId] ?: return@mapNotNull null
            phrases[place.callId]?.getOrNull(place.phrase)?.let { call.source(it.startMs) }
        }
        return ArchiveAnswer(reply.text, sources.distinct().take(MAX_SOURCES))
    }

    private fun CallEntity.source(startMs: Long?) = Source(id, who, startedAt, startMs)

    /** Seznam hovorů od nejnovějšího; co se nevejde, jsou nejstarší hovory a najde je už jen hledání slov. */
    private suspend fun index(known: List<CallEntity>): String {
        return buildString {
            // Po dávkách: z velkého archivu se vejde jen začátek, zbytek není potřeba číst.
            for (batch in known.chunked(INDEX_BATCH)) {
                val ids = batch.map { it.id }
                if (!addCalls(batch, summaries.getSummaries(ids).associateBy { it.callId }, summaries.getTasks(ids).groupBy { it.callId })) break
            }
        }
    }

    /** false = další hovory se už nevejdou. */
    private fun StringBuilder.addCalls(calls: List<CallEntity>, texts: Map<Long, SummaryEntity>, tasks: Map<Long, List<TaskEntity>>): Boolean {
        for (call in calls) {
            val entry = buildString {
                append(heading(call))
                val summary = texts[call.id]
                if (summary == null) append("\n${labels.noSummary}") else {
                    append("\n${summary.title}. ${summary.summary}")
                    summary.keyPoints.forEach { append("\n- $it") }
                }
                tasks[call.id].orEmpty().forEach { append("\n- ${if (it.done) labels.doneTask else labels.task}: ${taskLine(it, call.who)}") }
                append("\n\n")
            }
            if (length + entry.length > MAX_INDEX) return false
            append(entry)
        }
        return true
    }

    private fun transcripts(read: List<CallEntity>, phrases: Map<Long, List<PhraseEntity>>, words: List<String>): String {
        val lines = read.associate { call ->
            val sentences = phrases.getValue(call.id)
            val known = speakersKnown(sentences, call.micMode)
            call.id to sentences.mapIndexed { i, phrase -> "$i. ${if (!known) "" else if (phrase.isMe) "${labels.me}: " else "${call.who}: "}${phrase.shownText}\n" }
        }
        // Každému hovoru stejný díl místa, ať jeden dlouhý nevytlačí ostatní; co krátké nevyužijí, dostanou delší.
        val room = mutableMapOf<Long, Int>()
        var left = MAX_TRANSCRIPTS
        lines.entries.sortedBy { (_, text) -> text.sumOf { it.length } }.forEachIndexed { i, (id, text) ->
            room[id] = minOf(text.sumOf { it.length }, left / (lines.size - i)).also { left -= it }
        }
        return buildString {
            for (call in read) {
                append(heading(call)).append('\n')
                val text = lines.getValue(call.id)
                val shown = excerpt(text, room.getValue(call.id)) { i -> searchWords(phrases.getValue(call.id)[i].shownText).any { word -> words.any(word::startsWith) } }
                var next = 0
                for (i in shown) {
                    if (i > next) append("${labels.skipped}\n")
                    append(text[i])
                    next = i + 1
                }
                if (next < text.size) append("${labels.cut}\n")
                append('\n')
            }
        }
    }

    /** Pořadí vět, které se vejdou do [room] znaků: celý hovor, jinak okolí vět s hledaným slovem, jinak začátek. */
    private fun excerpt(lines: List<String>, room: Int, isFound: (Int) -> Boolean): List<Int> {
        if (lines.sumOf { it.length } <= room) return lines.indices.toList()
        val found = lines.indices.filter(isFound)
        val shown = java.util.TreeSet<Int>()
        var left = room
        // Okolí všech nalezených míst roste najednou, aby se dostalo na každé.
        val order = if (found.isEmpty()) lines.indices.asSequence() else lines.indices.asSequence().flatMap { step -> found.asSequence().flatMap { sequenceOf(it - step, it + step) } }
        for (i in order) {
            if (i !in lines.indices || i in shown) continue
            if (lines[i].length > left) break
            left -= lines[i].length
            shown += i
        }
        return shown.toList()
    }

    private fun heading(call: CallEntity): String {
        val kind = when (call.direction) {
            CallDirection.INCOMING -> labels.incoming
            CallDirection.OUTGOING -> labels.outgoing
            CallDirection.UNKNOWN -> labels.call
        }
        return "[${call.id}] ${labels.moment.format(Instant.ofEpochMilli(call.startedAt).atZone(now().zone))}, $kind, ${call.who}"
    }

    private companion object {
        const val MAX_PREVIOUS = 3
        const val MAX_CALLS = 6
        const val MAX_SOURCES = 4
        /** Znaky, ne tokeny; čeština má na token asi tři. */
        const val MAX_INDEX = 60_000
        const val INDEX_BATCH = 50
        const val MAX_TRANSCRIPTS = 150_000
    }
}
