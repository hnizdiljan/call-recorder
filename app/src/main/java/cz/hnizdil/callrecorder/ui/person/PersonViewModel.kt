package cz.hnizdil.callrecorder.ui.person

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cz.hnizdil.callrecorder.data.CallDao
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.ContactRule
import cz.hnizdil.callrecorder.data.ContactRules
import cz.hnizdil.callrecorder.data.OpenTask
import cz.hnizdil.callrecorder.data.PrivacyRule
import cz.hnizdil.callrecorder.data.SpeechSegment
import cz.hnizdil.callrecorder.data.SummaryDao
import cz.hnizdil.callrecorder.data.SummaryEntity
import cz.hnizdil.callrecorder.data.TranscriptDao
import cz.hnizdil.callrecorder.data.samePerson
import cz.hnizdil.callrecorder.i18n.counted
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.recording.ChannelLevels
import cz.hnizdil.callrecorder.ui.calls.CallDaySection
import cz.hnizdil.callrecorder.ui.calls.groupCalls
import cz.hnizdil.callrecorder.ui.detail.SpeechStrips
import cz.hnizdil.callrecorder.ui.friendlyDuration
import cz.hnizdil.callrecorder.ui.who
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Všechno, co aplikace ví o hovorech s jedním člověkem. */
data class Person(
    val who: String,
    val totals: String,
    /** Poslední hovor se shrnutím. */
    val last: Pair<CallEntity, SummaryEntity>?,
    val tasks: List<OpenTask>,
    val sections: List<CallDaySection>,
    val rule: PrivacyRule?,
    /** Pravidlo platí kvůli společnému číslu s jiným kontaktem; ruší se u něj. */
    val ruleOf: String?,
    /** Další soukromé kontakty se stejným číslem. */
    val sharedWith: List<String>,
    /** Pravidlo jde nastavit, jen když je podle čeho člověka příště poznat. */
    val canHaveRule: Boolean,
)

/** Podle [from], hovoru, ze kterého uživatel přišel, se pozná člověk; mezi [calls] už být nemusí. */
fun person(
    from: CallEntity, calls: List<CallEntity>, summaries: List<SummaryEntity>, tasks: List<OpenTask>, rules: List<ContactRule>, today: LocalDate, zone: ZoneId,
    transcribes: Boolean = true,
): Person {
    val theirs = calls.filter { samePerson(from, it) }.sortedByDescending { it.startedAt }
    val ids = theirs.mapTo(mutableSetOf()) { it.id }
    val byCall = summaries.filter { it.callId in ids }.associateBy { it.callId }
    val open = tasks.filter { it.task.callId in ids }
    val length = theirs.sumOf { it.durationSec ?: 0 }
    val applied = rules.filter { it.matches(from.phoneNumber, from.contactName) }.minByOrNull { it.rule }
    return Person(
        who = from.who,
        totals = counted(theirs.size, "hovor", "hovory", "hovorů") + if (length > 0) tr(", celkem {0}", friendlyDuration(length)) else "",
        last = theirs.firstNotNullOfOrNull { call -> byCall[call.id]?.let { call to it } },
        tasks = open,
        // Jméno je v nadpisu stránky, řádek proto začíná tím, o čem hovor byl.
        sections = groupCalls(theirs, today, zone, byCall.mapValues { it.value.title }, open.groupingBy { it.task.callId }.eachCount(), transcribes)
            .map { day -> day.copy(items = day.items.map { it.copy(title = it.summaryTitle ?: tr("Hovor bez shrnutí"), summaryTitle = null) }) },
        rule = applied?.rule,
        ruleOf = applied?.name?.takeIf { it != from.who },
        sharedWith = rules.filter { it.matches(from.phoneNumber, from.contactName) }.map { it.name } - from.who,
        canHaveRule = from.phoneNumber != null || from.contactName != null,
    )
}

private const val MAX_IDS = 500

@OptIn(ExperimentalCoroutinesApi::class)
class PersonViewModel(
    private val callId: Long,
    private val calls: CallDao,
    private val summaries: SummaryDao,
    private val transcripts: TranscriptDao,
    private val rules: ContactRules,
    private val levels: (String) -> ChannelLevels? = { null },
    transcribes: Flow<Boolean> = flowOf(true),
) : ViewModel() {
    /** Hovor, ze kterého uživatel přišel; platí i po jeho smazání, ostatní hovory s člověkem nezmizí. */
    private val anchor = calls.observeById(callId).scan(null as CallEntity?) { last, now -> now ?: last }.drop(1)
        .shareIn(viewModelScope, SharingStarted.Lazily, replay = 1)

    /** Hovor zmizel dřív, než se stránka otevřela (třeba po návratu do ukončené aplikace). */
    val missing: StateFlow<Boolean> = anchor.map { it == null }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** Jen hovory, které mohou být s tímhle člověkem; celý archiv se kvůli jedné stránce nečte. */
    private val theirs = anchor
        .distinctUntilChangedBy { Triple(it?.id, it?.contactName, it?.phoneNumber) }
        .flatMapLatest { from ->
            if (from == null) flowOf(emptyList())
            else calls.observeForPerson(from.id, from.contactName, from.phoneNumber != null).map { all -> all.filter { samePerson(from, it) } }
        }
        .flowOn(Dispatchers.Default).shareIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), replay = 1)
    private val ids = theirs.map { list -> list.map { it.id } }.distinctUntilChanged()

    /** SQLite bere jen omezený počet hodnot najednou. */
    private fun <T> ofCalls(ids: List<Long>, query: (List<Long>) -> Flow<List<T>>): Flow<List<T>> =
        if (ids.isEmpty()) flowOf(emptyList()) else combine(ids.chunked(MAX_IDS).map(query)) { parts -> parts.flatMap { it } }

    val person: StateFlow<Person?> =
        combine(
            combine(anchor.filterNotNull(), theirs, transcribes, ::Triple), ids.flatMapLatest { ofCalls(it, summaries::observeSummariesForCalls) }, ids.flatMapLatest { ofCalls(it, summaries::observeOpenTasksForCalls) }, rules.all,
        ) { (from, calls, transcribes), summaries, tasks, rules ->
            val ordered = tasks.sortedWith(compareBy<OpenTask>({ it.task.due == null }, { it.task.due }, { -it.startedAt }, { it.task.id }))
            person(from, calls, summaries, ordered, rules, LocalDate.now(), ZoneId.systemDefault(), transcribes)
        }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val strips = SpeechStrips(calls::getById, levels, transcripts::observeSegments)

    fun segments(id: Long): Flow<List<SpeechSegment>> = strips.of(id)

    fun setDone(taskId: Long, done: Boolean) = viewModelScope.launch { summaries.setTaskDone(taskId, done) }

    fun setRule(rule: PrivacyRule?) = viewModelScope.launch {
        val call = anchor.first() ?: return@launch
        val name = call.contactName ?: call.phoneNumber ?: return@launch
        val numbers = listOfNotNull(call.phoneNumber)
        if (rule == null) rules.release(name, numbers) else rules.set(name, numbers, rule)
    }
}
