package cz.hnizdil.callrecorder.ui.calls

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cz.hnizdil.callrecorder.settings.MicMode
import cz.hnizdil.callrecorder.ui.detail.speechOf
import cz.hnizdil.callrecorder.recording.ChannelLevels
import cz.hnizdil.callrecorder.backup.BackupSettingsStore
import cz.hnizdil.callrecorder.data.BackupDao
import cz.hnizdil.callrecorder.data.CallDao
import cz.hnizdil.callrecorder.data.CallDirection
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallListRow
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.data.SpeechSegment
import cz.hnizdil.callrecorder.data.StepStatus
import cz.hnizdil.callrecorder.data.SummaryDao
import cz.hnizdil.callrecorder.data.TranscriptDao
import cz.hnizdil.callrecorder.data.decodeStripBands
import cz.hnizdil.callrecorder.data.toListRow
import cz.hnizdil.callrecorder.recording.FinalizeScheduler
import cz.hnizdil.callrecorder.settings.AppSettings
import cz.hnizdil.callrecorder.settings.AppSettingsStore
import cz.hnizdil.callrecorder.settings.AzureSettingsStore
import cz.hnizdil.callrecorder.settings.RecordingSettings
import cz.hnizdil.callrecorder.settings.SettingsStore
import cz.hnizdil.callrecorder.ui.components.Band
import cz.hnizdil.callrecorder.ui.components.Conversation
import cz.hnizdil.callrecorder.ui.dayLabel
import cz.hnizdil.callrecorder.ui.friendlyDuration
import cz.hnizdil.callrecorder.ui.qualityWarning
import cz.hnizdil.callrecorder.ui.settings.Problem
import cz.hnizdil.callrecorder.ui.settings.SettingsPage
import cz.hnizdil.callrecorder.ui.settings.settingsProblems
import cz.hnizdil.callrecorder.ui.timeLabel
import cz.hnizdil.callrecorder.ui.who
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class CallListItem(
    val id: Long,
    val title: String,
    val time: String,
    val duration: String,
    val durationMs: Long,
    val direction: CallDirection,
    val summaryTitle: String?,
    val statusLabel: String?,
    val warning: String?,
    val failed: Boolean,
    /** Nepovedený krok jde zopakovat; hovor bez zvuku ne. */
    val canRetry: Boolean,
    val openTasks: Int,
    /** Je z čeho nakreslit proužek rozhovoru. */
    val hasStrip: Boolean,
    /** Předpočítaný proužek z databáze; null = starší hovor bez uloženého proužku, nebo bez řeči. */
    val strip: Conversation? = null,
    /** Aplikace, přes kterou hovor šel (Teams…); null = běžný hovor. */
    val app: String? = null,
)

data class CallDaySection(val dayLabel: String, val items: List<CallListItem>)

fun groupCalls(
    calls: List<CallListRow>, today: LocalDate, zone: ZoneId, titles: Map<Long, String> = emptyMap(), openTasks: Map<Long, Int> = emptyMap(),
    transcribes: Boolean = true,
): List<CallDaySection> =
    calls.sortedByDescending { it.startedAt }
        .groupBy { Instant.ofEpochMilli(it.startedAt).atZone(zone).toLocalDate() }
        .map { (day, dayCalls) -> CallDaySection(dayLabel(day, today), dayCalls.map { it.toItem(zone, titles[it.id], openTasks[it.id] ?: 0, transcribes) }) }

@JvmName("groupCallEntities")
fun groupCalls(
    calls: List<CallEntity>, today: LocalDate, zone: ZoneId, titles: Map<Long, String> = emptyMap(), openTasks: Map<Long, Int> = emptyMap(),
    transcribes: Boolean = true,
): List<CallDaySection> = groupCalls(calls.map { it.toListRow() }, today, zone, titles, openTasks, transcribes)

/** Bez přepisů nepovedený přepis nikoho nezajímá. */
private fun CallListRow.failed(transcribes: Boolean) = status == CallStatus.FAILED ||
    transcribes && (transcriptStatus == StepStatus.FAILED || transcriptStatus == StepStatus.DONE && summaryStatus == StepStatus.FAILED)

private fun decodeStrip(raw: String): Conversation? = decodeStripBands(raw)?.let { (mine, theirs) ->
    Conversation(mine.map { Band(it.first, it.second) }, theirs.map { Band(it.first, it.second) })
}

private fun CallListRow.toItem(zone: ZoneId, summaryTitle: String?, openTasks: Int, transcribes: Boolean): CallListItem {
    val decodedStrip = strip?.let(::decodeStrip)
    return CallListItem(
        id = id,
        title = who,
        time = timeLabel(startedAt, zone),
        duration = friendlyDuration(durationSec),
        direction = direction,
        durationMs = (durationSec ?: 0) * 1000L,
        summaryTitle = summaryTitle,
        openTasks = openTasks,
        app = app,
        // Přímý záznam ukáže, kdo kdy mluvil, i bez přepisu; předpočítaný prázdný proužek znamená bez řeči.
        hasStrip = when {
            decodedStrip != null -> true
            strip != null -> false
            else -> transcriptStatus == StepStatus.DONE || micMode == MicMode.DIRECT && status == CallStatus.RECORDED && audioPath != null
        },
        strip = decodedStrip,
        failed = failed(transcribes),
        canRetry = failed(transcribes) && (status != CallStatus.FAILED || wavPath != null),
        statusLabel = when (status) {
            CallStatus.RECORDING -> "Nahrává se"
            CallStatus.FINALIZING -> "Zpracovává se"
            CallStatus.FAILED -> "Chyba"
            CallStatus.RECORDED -> if (!transcribes) "Jen v telefonu".takeIf { localOnly } else when (transcriptStatus) {
                StepStatus.NONE -> if (localOnly) "Jen v telefonu" else null
                StepStatus.QUEUED -> "Čeká na přepis"
                StepStatus.RUNNING -> "Přepisuje se"
                StepStatus.DONE -> when (summaryStatus) {
                    StepStatus.NONE -> "Přepsáno"
                    StepStatus.QUEUED -> "Čeká na shrnutí"
                    StepStatus.RUNNING -> "Shrnuje se"
                    StepStatus.DONE -> null
                    StepStatus.FAILED -> "Shrnutí se nepodařilo"
                }
                StepStatus.FAILED -> "Přepis se nepodařil"
            }
        },
        warning = if (status == CallStatus.FAILED) errorMessage else qualityWarning ?: errorMessage,
    )
}

/** Co seznam ukazuje; [filtered] = část hovorů je schovaná hledáním nebo filtrem. */
data class CallListState(val sections: List<CallDaySection>, val filtered: Boolean)

/** Tip na přímý záznam má smysl, až když je telefon nastavený a uživatel má s čím srovnávat. */
fun showsDirectTip(settings: AppSettings, directUsed: Boolean, problem: Problem?, hasCalls: Boolean): Boolean =
    settings.directTip && !directUsed && problem?.page != SettingsPage.PHONE && hasCalls

@OptIn(ExperimentalCoroutinesApi::class)
class CallListViewModel(
    private val dao: CallDao,
    private val transcripts: TranscriptDao,
    summaries: SummaryDao,
    private val settings: SettingsStore,
    azure: AzureSettingsStore,
    backup: BackupSettingsStore,
    backups: BackupDao,
    private val app: AppSettingsStore,
    /** Zprovoznil už uživatel přímý záznam? */
    directUsed: Flow<Boolean>,
    private val requestTranscript: suspend (Long) -> Unit,
    private val requestSummary: suspend (Long) -> Unit,
    private val finalizer: FinalizeScheduler,
    private val localReady: (String) -> Boolean = { false },
    private val levels: (String) -> ChannelLevels? = { null },
) : ViewModel() {
    private val search = CallSearch(transcripts, summaries)
    val query = MutableStateFlow("")
    val onlyWithTasks = MutableStateFlow(false)

    /** Jedno čtení archivu pro seznam i hledání. */
    private val calls = dao.observeList().shareIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), replay = 1)
    /** Další písmeno zruší předchozí hledání; krátká prodleva šetří práci při psaní. */
    private val found = combine(query, calls) { text, all -> text to all }
        .mapLatest { (text, all) -> if (text.isBlank()) null else { delay(150); search.find(text, all) } }

    /** false = hovory se jen nahrávají a obrazovka nenabízí nic, co potřebuje přepis. */
    val transcribes: StateFlow<Boolean> = azure.settings.map { it.transcribes }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    /** null, dokud se hovory nenačtou. */
    val state: StateFlow<CallListState?> =
        combine(calls, summaries.observeTitles(), summaries.observeOpenTaskCounts(), found, combine(onlyWithTasks, azure.settings, ::Pair)) { calls, titles, counts, found, (onlyTasks, azure) ->
            val withTasks = onlyTasks && azure.transcribes
            val open = counts.associate { it.callId to it.count }
            val shown = calls.filter { (found == null || it.id in found) && (!withTasks || it.id in open) }
            CallListState(
                groupCalls(shown, LocalDate.now(), ZoneId.systemDefault(), titles.associate { it.callId to it.title }, open, azure.transcribes),
                filtered = found != null || withTasks,
            )
        }
            // Hledání i skládání seznamu roste s archivem, na hlavním vlákně by trhalo psaní.
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val recordingEnabled: StateFlow<Boolean> = settings.settings.map { it.enabled }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    /** Kolik kroků nastavení telefonu chybí; obrazovka to zjišťuje při každém návratu. */
    val missingSetup = MutableStateFlow(0)

    /** Nejzávažnější problém; vypnuté nahrávání je vidět na přepínači. */
    val problem: StateFlow<Problem?> =
        combine(missingSetup, azure.settings, backup.settings, backups.observeCounts()) { missing, a, b, counts ->
            settingsProblems(missing, RecordingSettings(), a, b, counts.failed, localReady = localReady(a.localModel)).firstOrNull()
        }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val directTip: StateFlow<Boolean> =
        combine(app.settings, directUsed, problem, calls) { settings, used, problem, all -> showsDirectTip(settings, used, problem, all.isNotEmpty()) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun hideDirectTip() {
        viewModelScope.launch { app.update { it.copy(directTip = false) } }
    }

    fun segments(callId: Long): Flow<List<SpeechSegment>> = speechOf(callId, dao::getById, levels, transcripts::observeSegments)

    fun setRecordingEnabled(enabled: Boolean) {
        viewModelScope.launch { settings.update { it.copy(enabled = enabled) } }
    }

    /** Zopakuje krok, který se nepovedl. */
    fun retry(callId: Long) {
        viewModelScope.launch {
            val call = dao.getById(callId) ?: return@launch
            when {
                call.status == CallStatus.FAILED -> finalizer.enqueue(callId)
                call.transcriptStatus == StepStatus.FAILED -> requestTranscript(callId)
                call.summaryStatus == StepStatus.FAILED -> requestSummary(callId)
            }
        }
    }
}
