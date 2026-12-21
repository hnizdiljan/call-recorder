package cz.hnizdil.callrecorder.ui.person

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cz.hnizdil.callrecorder.data.CallDao
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallListRow
import cz.hnizdil.callrecorder.data.ContactRule
import cz.hnizdil.callrecorder.data.ContactRules
import cz.hnizdil.callrecorder.data.OpenTask
import cz.hnizdil.callrecorder.data.PrivacyRule
import cz.hnizdil.callrecorder.data.SpeechSegment
import cz.hnizdil.callrecorder.data.SummaryDao
import cz.hnizdil.callrecorder.data.SummaryEntity
import cz.hnizdil.callrecorder.data.TranscriptDao
import cz.hnizdil.callrecorder.data.samePerson
import cz.hnizdil.callrecorder.data.toListRow
import cz.hnizdil.callrecorder.recording.ChannelLevels
import cz.hnizdil.callrecorder.ui.calls.CallDaySection
import cz.hnizdil.callrecorder.ui.calls.groupCalls
import cz.hnizdil.callrecorder.ui.counted
import cz.hnizdil.callrecorder.ui.detail.speechOf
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
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Všechno, co aplikace ví o hovorech s jedním člověkem. */
data class Person(
    val who: String,
    val totals: String,
    /** Poslední hovor se shrnutím. */
    val last: Pair<CallListRow, SummaryEntity>?,
    val tasks: List<OpenTask>,
    val sections: List<CallDaySection>,
    val rule: PrivacyRule?,
    /** Pravidlo jde nastavit, jen když je podle čeho člověka příště poznat. */
    val canHaveRule: Boolean,
)

/** [anchor] je hovor, ze kterého uživatel přišel; podle něj se pozná člověk. Null, když hovor už není. */
fun person(
    anchor: Long, calls: List<CallListRow>, summaries: List<SummaryEntity>, tasks: List<OpenTask>, rules: List<ContactRule>, today: LocalDate, zone: ZoneId,
): Person? {
    val from = calls.firstOrNull { it.id == anchor } ?: return null
    val theirs = calls.filter { samePerson(from, it) }.sortedByDescending { it.startedAt }
    val ids = theirs.mapTo(mutableSetOf()) { it.id }
    val byCall = summaries.filter { it.callId in ids }.associateBy { it.callId }
    val open = tasks.filter { it.task.callId in ids }
    val length = theirs.sumOf { it.durationSec ?: 0 }
    return Person(
        who = from.who,
        totals = counted(theirs.size, "hovor", "hovory", "hovorů") + if (length > 0) ", celkem ${friendlyDuration(length)}" else "",
        last = theirs.firstNotNullOfOrNull { call -> byCall[call.id]?.let { call to it } },
        tasks = open,
        // Jméno je v nadpisu stránky, řádek proto začíná tím, o čem hovor byl.
        sections = groupCalls(theirs, today, zone, byCall.mapValues { it.value.title }, open.groupingBy { it.task.callId }.eachCount())
            .map { day -> day.copy(items = day.items.map { it.copy(title = it.summaryTitle ?: "Hovor bez shrnutí", summaryTitle = null) }) },
        rule = rules.filter { it.matches(from.phoneNumber, from.contactName) }.minOfOrNull { it.rule },
        canHaveRule = from.phoneNumber != null || from.contactName != null,
    )
}

@JvmName("personFromEntities")
fun person(
    anchor: Long, calls: List<CallEntity>, summaries: List<SummaryEntity>, tasks: List<OpenTask>, rules: List<ContactRule>, today: LocalDate, zone: ZoneId,
): Person? = person(anchor, calls.map { it.toListRow() }, summaries, tasks, rules, today, zone)

@OptIn(ExperimentalCoroutinesApi::class)
class PersonViewModel(
    private val callId: Long,
    private val calls: CallDao,
    private val summaries: SummaryDao,
    private val transcripts: TranscriptDao,
    private val rules: ContactRules,
    private val levels: (String) -> ChannelLevels? = { null },
) : ViewModel() {
    private val personCalls = calls.observeListRow(callId)
        .distinctUntilChangedBy { it?.let { Triple(it.id, it.contactName, it.phoneNumber) } }
        .flatMapLatest { anchor ->
            if (anchor == null) flowOf(emptyList())
            else calls.observeListForPerson(anchor.id, anchor.contactName, anchor.phoneNumber != null).map { candidates ->
                val from = candidates.firstOrNull { it.id == callId } ?: return@map emptyList()
                candidates.filter { samePerson(from, it) }
            }
        }
        .flowOn(Dispatchers.Default)
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), replay = 1)

    private val callIds = personCalls.map { list -> list.map { it.id } }.distinctUntilChanged()

    private val personSummaries = callIds.flatMapLatest { ids ->
        when {
            ids.isEmpty() -> flowOf(emptyList())
            ids.size <= CALL_ID_CHUNK -> summaries.observeSummariesForCalls(ids)
            else -> combine(ids.chunked(CALL_ID_CHUNK).map(summaries::observeSummariesForCalls)) { chunks ->
                chunks.flatMap { it }
            }
        }
    }

    private val personTasks = callIds.flatMapLatest { ids ->
        when {
            ids.isEmpty() -> flowOf(emptyList())
            ids.size <= CALL_ID_CHUNK -> summaries.observeOpenTasksForCalls(ids)
            else -> combine(ids.chunked(CALL_ID_CHUNK).map(summaries::observeOpenTasksForCalls)) { chunks ->
                chunks.flatMap { it }.sortedWith(
                    compareBy<OpenTask>({ it.task.due == null }, { it.task.due }, { -it.startedAt }, { it.task.id }),
                )
            }
        }
    }

    val person: StateFlow<Person?> =
        combine(personCalls, personSummaries, personTasks, rules.all) { theirs, personSummaries, personTasks, allRules ->
            if (theirs.isEmpty()) null
            else person(callId, theirs, personSummaries, personTasks, allRules, LocalDate.now(), ZoneId.systemDefault())
        }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun segments(id: Long): Flow<List<SpeechSegment>> = speechOf(id, calls::getById, levels, transcripts::observeSegments)

    fun setDone(taskId: Long, done: Boolean) = viewModelScope.launch { summaries.setTaskDone(taskId, done) }

    fun setRule(rule: PrivacyRule?) = viewModelScope.launch {
        val call = calls.getById(callId) ?: return@launch
        rules.set(call.contactName ?: call.phoneNumber ?: return@launch, listOfNotNull(call.phoneNumber), rule)
    }
}

private const val CALL_ID_CHUNK = 500
