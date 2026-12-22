package cz.hnizdil.callrecorder.ui.calls

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cz.hnizdil.callrecorder.backup.BackupSettingsStore
import cz.hnizdil.callrecorder.data.BackupDao
import cz.hnizdil.callrecorder.data.CallDao
import cz.hnizdil.callrecorder.data.CallDirection
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.data.SpeechSegment
import cz.hnizdil.callrecorder.data.StepStatus
import cz.hnizdil.callrecorder.data.SummaryDao
import cz.hnizdil.callrecorder.data.TranscriptDao
import cz.hnizdil.callrecorder.data.mayRead
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.processing.mayHear
import cz.hnizdil.callrecorder.recording.ChannelLevels
import cz.hnizdil.callrecorder.recording.FinalizeScheduler
import cz.hnizdil.callrecorder.recording.parseLevelsCsv
import cz.hnizdil.callrecorder.settings.AppSettings
import cz.hnizdil.callrecorder.settings.AppSettingsStore
import cz.hnizdil.callrecorder.settings.AzureSettingsStore
import cz.hnizdil.callrecorder.settings.MicMode
import cz.hnizdil.callrecorder.settings.RecordingSettings
import cz.hnizdil.callrecorder.settings.SettingsStore
import cz.hnizdil.callrecorder.settings.SummaryService
import cz.hnizdil.callrecorder.ui.dayLabel
import cz.hnizdil.callrecorder.ui.detail.SpeechStrips
import cz.hnizdil.callrecorder.ui.formatDuration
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
    /** Nepovedený krok jde zopakovat; hovor bez zvuku ne a odeslání soukromého se potvrzuje až v detailu. */
    val canRetry: Boolean,
    val openTasks: Int,
    /** Je z čeho nakreslit proužek rozhovoru. */
    val hasStrip: Boolean,
    /** Aplikace, přes kterou hovor šel (Teams…); null = běžný hovor. */
    val app: String? = null,
    val levelsCsv: String?,
    val contactName: String?,
    val favorite: Boolean,
)

data class CallDaySection(val dayLabel: String, val items: List<CallListItem>)

fun groupCalls(
    calls: List<CallEntity>, today: LocalDate, zone: ZoneId, titles: Map<Long, String> = emptyMap(), openTasks: Map<Long, Int> = emptyMap(),
    transcribes: Boolean = true, inPhone: Boolean = false, mayHear: (CallEntity) -> Boolean = { inPhone || !it.localOnly },
    summaryService: SummaryService = SummaryService.AZURE,
): List<CallDaySection> =
    calls.sortedByDescending { it.startedAt }
        .groupBy { Instant.ofEpochMilli(it.startedAt).atZone(zone).toLocalDate() }
        .map { (day, dayCalls) -> CallDaySection(dayLabel(day, today), dayCalls.map { it.toItem(zone, titles[it.id], openTasks[it.id] ?: 0, transcribes, mayHear(it), it.mayRead(summaryService)) }) }

/** Bez přepisů nepovedený přepis nikoho nezajímá. */
private fun CallEntity.failed(transcribes: Boolean) = status == CallStatus.FAILED ||
    transcribes && (transcriptStatus == StepStatus.FAILED || transcriptStatus == StepStatus.DONE && summaryStatus == StepStatus.FAILED)

private fun CallEntity.toItem(zone: ZoneId, summaryTitle: String?, openTasks: Int, transcribes: Boolean, mayHear: Boolean, mayRead: Boolean) = CallListItem(
    id = id,
    levelsCsv = levelsCsv,
    contactName = contactName,
    favorite = favorite,
    title = who,
    time = timeLabel(startedAt, zone),
    duration = formatDuration(durationSec),
    direction = direction,
    durationMs = (durationSec ?: 0) * 1000L,
    summaryTitle = summaryTitle,
    openTasks = openTasks,
    app = app,
    // Přímý záznam ukáže, kdo kdy mluvil, i bez přepisu.
    hasStrip = transcriptStatus == StepStatus.DONE || micMode == MicMode.DIRECT && status == CallStatus.RECORDED && audioPath != null,
    failed = failed(transcribes),
    canRetry = if (status == CallStatus.FAILED) wavPath != null else failed(transcribes) && if (transcriptStatus == StepStatus.FAILED) mayHear else mayRead,
    statusLabel = when (status) {
        CallStatus.RECORDING -> tr("Nahrává se")
        CallStatus.FINALIZING -> tr("Zpracovává se")
        // Co se stalo, říká varování pod jménem.
        CallStatus.FAILED -> tr("Chyba").takeIf { errorMessage == null }
        CallStatus.RECORDED -> if (!transcribes) tr("Jen v telefonu").takeIf { localOnly } else when (transcriptStatus) {
            StepStatus.NONE -> if (localOnly) tr("Jen v telefonu") else null
            StepStatus.QUEUED -> tr("Čeká na přepis")
            StepStatus.RUNNING -> tr("Přepisuje se")
            StepStatus.DONE -> when (summaryStatus) {
                StepStatus.NONE -> tr("Přepsáno")
                StepStatus.QUEUED -> tr("Čeká na shrnutí")
                StepStatus.RUNNING -> tr("Shrnuje se")
                StepStatus.DONE -> null
                StepStatus.FAILED -> tr("Shrnutí se nepodařilo")
            }
            StepStatus.FAILED -> tr("Přepis se nepodařil")
        }
    },
    warning = if (status == CallStatus.FAILED) errorMessage else qualityWarning(if (silentWarning) levelsCsv?.parseLevelsCsv().orEmpty() else null) ?: errorMessage,
)

/** Co seznam ukazuje; [filtered] = část hovorů je schovaná hledáním nebo filtrem. */
data class CallListState(val sections: List<CallDaySection>, val filtered: Boolean, val taskCalls: Int)

enum class CallFilter { ALL, TASKS, FAVORITES }

internal fun buildCallList(
    calls: List<CallEntity>, titles: Map<Long, String>, open: Map<Long, Int>, found: Set<Long>?, selected: CallFilter, transcribes: Boolean = true,
    inPhone: Boolean = false, mayHear: (CallEntity) -> Boolean = { inPhone || !it.localOnly },
    summaryService: SummaryService = SummaryService.AZURE,
): CallListState {
    val matching = calls.filter { found == null || it.id in found }
    val effective = if (!transcribes && selected == CallFilter.TASKS) CallFilter.ALL else selected
    val shown = when (effective) {
        CallFilter.ALL -> matching
        CallFilter.TASKS -> matching.filter { it.id in open }
        CallFilter.FAVORITES -> matching.filter { it.favorite }
    }
    return CallListState(
        groupCalls(shown, LocalDate.now(), ZoneId.systemDefault(), titles, open, transcribes, inPhone, mayHear, summaryService),
        filtered = found != null || effective != CallFilter.ALL,
        taskCalls = matching.count { it.id in open },
    )
}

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
    val filter = MutableStateFlow(CallFilter.ALL)

    /** Jedno čtení archivu pro seznam i hledání. */
    private val calls = dao.observeAll().shareIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), replay = 1)
    /** Další písmeno zruší předchozí hledání; krátká prodleva šetří práci při psaní. */
    private val found = combine(query, calls) { text, all -> text to all }
        .mapLatest { (text, all) -> if (text.isBlank()) null else { delay(150); search.find(text, all) } }

    /** false = hovory se jen nahrávají a obrazovka nenabízí nic, co potřebuje přepis. */
    val transcribes: StateFlow<Boolean> = azure.settings.map { it.transcribes }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    /** Na hovory jde se ptát; odpovídá jen připojený Azure. */
    val asks: StateFlow<Boolean> = azure.settings.map { it.transcribes && it.isConfigured }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** null, dokud se hovory nenačtou. */
    val state: StateFlow<CallListState?> =
        combine(calls, summaries.observeTitles(), summaries.observeOpenTaskCounts(), found, combine(filter, azure.settings, ::Pair)) { calls, titles, counts, found, (selected, azure) ->
            buildCallList(
                calls, titles.associate { it.callId to it.title }, counts.associate { it.callId to it.count }, found, selected,
                azure.transcribes, azure.transcribesLocally, azure::mayHear, azure.summaryService,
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
            settingsProblems(missing, RecordingSettings(), a, b, counts.failed, localReady = localReady(a.localModel), summaryReady = localReady(a.summaryModel)).firstOrNull()
        }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val directTip: StateFlow<Boolean> =
        combine(app.settings, directUsed, problem, calls) { settings, used, problem, all -> showsDirectTip(settings, used, problem, all.isNotEmpty()) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun hideDirectTip() {
        viewModelScope.launch { app.update { it.copy(directTip = false) } }
    }

    /** Při rolování se proužky přímých hovorů nepočítají znovu. */
    private val strips = SpeechStrips(dao::getById, levels, transcripts::observeSegments)

    fun segments(callId: Long): Flow<List<SpeechSegment>> = strips.of(callId)

    fun setRecordingEnabled(enabled: Boolean) {
        viewModelScope.launch { settings.update { it.copy(enabled = enabled) } }
    }

    /** Zopakuje krok, který se nepovedl. */
    fun retry(callId: Long) {
        viewModelScope.launch {
            val call = dao.getById(callId) ?: return@launch
            when {
                call.status == CallStatus.FAILED -> if (dao.retryRecording(callId) == 1) finalizer.enqueue(callId)
                call.transcriptStatus == StepStatus.FAILED -> requestTranscript(callId)
                call.summaryStatus == StepStatus.FAILED -> requestSummary(callId)
            }
        }
    }
}
