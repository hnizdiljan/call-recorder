package cz.hnizdil.callrecorder.ui.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cz.hnizdil.callrecorder.data.CallDao
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStorage
import cz.hnizdil.callrecorder.data.PhraseEntity
import cz.hnizdil.callrecorder.data.SummaryDao
import cz.hnizdil.callrecorder.data.SummaryEntity
import cz.hnizdil.callrecorder.data.TaskEntity
import cz.hnizdil.callrecorder.data.TranscriptDao
import cz.hnizdil.callrecorder.data.mustNotLeave
import cz.hnizdil.callrecorder.recording.ChannelLevels
import cz.hnizdil.callrecorder.recording.FinalizeScheduler
import cz.hnizdil.callrecorder.settings.AzureSettings
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Soubor k přehrání/sdílení: hotové M4A, jinak ještě existující WAV (např. když převod selhal). */
fun playableFile(call: CallEntity): File? =
    call.audioPath?.let(::File)?.takeIf { it.exists() } ?: call.wavPath?.let(::File)?.takeIf { it.exists() }

/** Původní neupravený zvuk, pokud je vedle upraveného uložený. */
fun originalFile(call: CallEntity): File? =
    call.originalPath?.takeIf { it != call.audioPath }?.let(::File)?.takeIf { it.exists() }

/** Zvukové soubory hovoru ověřené na disku mimo hlavní vlákno. [loaded] rozlišuje načítání od chybějící nahrávky. */
data class CallFiles(
    val playable: File? = null,
    val original: File? = null,
    val sides: List<File>? = null,
    val loaded: Boolean = false,
)

class CallDetailViewModel(
    private val callId: Long,
    private val dao: CallDao,
    private val storage: CallStorage,
    private val finalizer: FinalizeScheduler,
    private val transcripts: TranscriptDao,
    private val summaries: SummaryDao,
    private val requestTranscript: suspend (Long) -> Unit,
    private val requestSummary: suspend (Long) -> Unit,
    private val clearNotifications: (Long) -> Unit,
    settings: Flow<AzureSettings> = flowOf(AzureSettings()),
) : ViewModel() {
    private val settingsUpdates: SharedFlow<AzureSettings> = settings
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), replay = 1)

    /** false = hovory se jen nahrávají, přepis se nenabízí. */
    val transcribes: StateFlow<Boolean> = settingsUpdates.map { it.transcribes }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    /** Shrnutí připraví jen připojený Azure. */
    val summarizes: StateFlow<Boolean> = settingsUpdates.map { it.isConfigured }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    /** Přepisuje se v telefonu, nahrávka ho neopouští. */
    val inPhone: StateFlow<Boolean> = settingsUpdates.map { it.transcribesLocally }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    private val callUpdates: SharedFlow<CallEntity?> = dao.observeById(callId)
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), replay = 1)

    val call: StateFlow<CallEntity?> = callUpdates
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Hovor už neexistuje (na rozdíl od ještě nenačteného). */
    val missing: StateFlow<Boolean> = callUpdates.map { it == null }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** Existence souborů se kontroluje mimo hlavní vlákno a jen při změně cest. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val files: StateFlow<CallFiles> = callUpdates
        .distinctUntilChangedBy { Triple(it?.audioPath, it?.wavPath, it?.originalPath) }
        .mapLatest { c ->
            if (c == null) {
                CallFiles(loaded = true)
            } else {
                val playable = playableFile(c)
                CallFiles(playable = playable, original = originalFile(c), sides = playable?.let(::sides), loaded = true)
            }
        }
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CallFiles())

    private val phraseUpdates: SharedFlow<List<PhraseEntity>> = transcripts.observePhrases(callId)
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), replay = 1)

    val phrases: StateFlow<List<PhraseEntity>> = phraseUpdates
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Přepis opravdu není (na rozdíl od ještě nenačteného). */
    val withoutTranscript: StateFlow<Boolean> = phraseUpdates.map { it.isEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val summary: StateFlow<SummaryEntity?> = summaries.observeSummary(callId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val tasks: StateFlow<List<TaskEntity>> = summaries.observeTasks(callId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Jemná hlasitost nahrávky, pokud je uložená. */
    suspend fun levels(audio: File): ChannelLevels? = withContext(Dispatchers.IO) { ChannelLevels.read(storage.levelsFor(audio)) }

    /** Moje a druhá strana zvlášť; null, když uložené nejsou. */
    fun sides(audio: File): List<File>? = storage.sidesFor(audio).takeIf { sides -> sides.all { it.length() > 0 } }

    /** Uživatel hovor vidí, oznámení o něm už nepotřebuje. */
    fun opened() = clearNotifications(callId)

    fun transcribe() { viewModelScope.launch { requestTranscript(callId) } }

    fun summarize() { viewModelScope.launch { requestSummary(callId) } }

    fun setTaskDone(taskId: Long, done: Boolean) = viewModelScope.launch { summaries.setTaskDone(taskId, done) }

    /** Když rozlišení mluvčích dopadlo obráceně; shrnutí se musí přepočítat. Soukromý hovor se kvůli tomu neposílá. */
    fun swapSpeakers() = viewModelScope.launch {
        val summarize = dao.getById(callId)?.mustNotLeave != true
        transcripts.swapSpeakers(callId, summarize)
        if (summarize) requestSummary(callId)
    }

    /** Znovu spustí dokončení nahrávky (např. po chybě převodu). */
    fun retry() = finalizer.enqueue(callId)

    fun delete(onDeleted: () -> Unit) {
        viewModelScope.launch {
            dao.getById(callId)?.let { call ->
                withContext(Dispatchers.IO) {
                    storage.deleteFiles(call)
                    dao.delete(call)
                }
            }
            clearNotifications(callId)
            onDeleted()
        }
    }
}
