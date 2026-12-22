package cz.hnizdil.callrecorder.ui.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cz.hnizdil.callrecorder.data.CallDao
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStorage
import cz.hnizdil.callrecorder.data.ContactDetails
import cz.hnizdil.callrecorder.data.ContactSuggestion
import cz.hnizdil.callrecorder.data.ContactSuggestionDao
import cz.hnizdil.callrecorder.data.PhraseEntity
import cz.hnizdil.callrecorder.data.RefusedContact
import cz.hnizdil.callrecorder.data.StepStatus
import cz.hnizdil.callrecorder.data.SummaryDao
import cz.hnizdil.callrecorder.data.SummaryEntity
import cz.hnizdil.callrecorder.data.TaskEntity
import cz.hnizdil.callrecorder.data.TranscriptDao
import cz.hnizdil.callrecorder.data.mayRead
import cz.hnizdil.callrecorder.data.sameNumber
import cz.hnizdil.callrecorder.local.LocalRun
import cz.hnizdil.callrecorder.processing.mayHear
import cz.hnizdil.callrecorder.processing.usesGemini
import cz.hnizdil.callrecorder.recording.ChannelLevels
import cz.hnizdil.callrecorder.recording.FinalizeScheduler
import cz.hnizdil.callrecorder.settings.AzureSettings
import cz.hnizdil.callrecorder.settings.SummaryService
import cz.hnizdil.callrecorder.settings.TranscriptService
import cz.hnizdil.callrecorder.settings.account
import cz.hnizdil.callrecorder.ui.settings.activeService
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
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

/** Zvukové soubory hovoru, které v telefonu opravdu jsou; [loaded] odliší načítání od chybějící nahrávky. */
data class CallFiles(val playable: File? = null, val original: File? = null, val sides: List<File>? = null, val loaded: Boolean = false)

class CallDetailViewModel(
    private val callId: Long,
    private val dao: CallDao,
    private val storage: CallStorage,
    private val finalizer: FinalizeScheduler,
    private val transcripts: TranscriptDao,
    private val summaries: SummaryDao,
    private val requestTranscript: suspend (callId: Long, approve: Boolean) -> Unit,
    private val requestSummary: suspend (callId: Long, approve: Boolean) -> Unit,
    private val clearNotifications: (Long) -> Unit,
    private val settings: Flow<AzureSettings> = flowOf(AzureSettings()),
    private val requestInPhone: suspend (Long) -> Unit = {},
    private val requestSummaryInPhone: suspend (Long) -> Unit = {},
    private val localReady: (model: String) -> Boolean = { false },
    private val cancelWork: (Long) -> Unit = {},
    private val resumeWork: suspend () -> Unit = {},
    /** Průběh přepisu v telefonu, i když se zrovna týká jiného hovoru. */
    runs: StateFlow<LocalRun?> = MutableStateFlow(null),
    private val suggestions: ContactSuggestionDao? = null,
) : ViewModel() {
    /** false = hovory se jen nahrávají, přepis se nenabízí. */
    val transcribes: StateFlow<Boolean> = settings.map { it.transcribes }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    /** Zvolená služba nebo model shrnutí připravit umí. */
    val summarizes: StateFlow<Boolean> = settings.map { it.canSummarize(localReady) }.flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    val summaryService: StateFlow<SummaryService> = settings.map { it.summaryService }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SummaryService.AZURE)

    /** Shrnuje se jinde, ale stažený model by to zvládl i v telefonu. */
    val canSummarizeInPhone: StateFlow<Boolean> = settings.map { !it.summarizesInPhone && localReady(it.summaryModel) }.flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** Přepisuje se v telefonu, nahrávka ho neopouští. */
    val inPhone: StateFlow<Boolean> = settings.map { it.transcribesLocally }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** Práce v telefonu čeká na nabíječku. */
    val waitsForCharger: StateFlow<Boolean> = settings.map { it.inPhoneWhenCharging }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** Zvolená služba přepsat umí; bez připojení nebo modelu by přepis jen skončil chybou. */
    val canTranscribe: StateFlow<Boolean> = settings.map { if (it.transcribesLocally) localReady(it.localModel) else it.isConfigured && !it.isRejected(it.activeService.account) }.flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    /** Služba, která přepisuje, odmítla klíč. */
    val transcriptKeyRejected: StateFlow<Boolean> = settings.map { !it.transcribesLocally && it.isConfigured && it.isRejected(it.activeService.account) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** Služba odmítla klíč, další pokus o shrnutí by dopadl stejně. */
    val summaryKeyRejected: StateFlow<Boolean> = settings.map { it.isRejected(it.summaryService.account) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** Model pro přepis v telefonu je stažený. */
    val modelReady: StateFlow<Boolean> = settings.map { localReady(it.localModel) }.flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    // Jeden dotaz pro hovor i pro přepis; odvozené stavy z nich jen čtou.
    private val callRow = dao.observeById(callId).shareIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 1)
    private val phraseRows = transcripts.observePhrases(callId).shareIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 1)
    private val summaryRow = summaries.observeSummary(callId).shareIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 1)

    /** Ví se, jestli hovor přepis a shrnutí má; do té doby by obrazovka na okamžik nabídla to, co už je hotové. */
    val contentLoaded: StateFlow<Boolean> = combine(phraseRows, summaryRow, settings) { _, _, _ -> true }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val call: StateFlow<CallEntity?> = callRow.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Na disk se sahá mimo hlavní vlákno a jen když se změní cesty; strany hovoru vznikají až s hotovou nahrávkou. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val files: StateFlow<CallFiles> = callRow.distinctUntilChangedBy { listOf(it?.audioPath, it?.wavPath, it?.originalPath, it?.status) }
        .mapLatest { call ->
            val playable = call?.let(::playableFile)
            CallFiles(playable, call?.let(::originalFile), playable?.let(::sides), loaded = true)
        }
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CallFiles())

    /** Přepisuje Gemini, nahrávka tedy jde Googlu a ke shrnutí jde jen text. */
    val gemini: StateFlow<Boolean> = combine(settings, callRow) { azure, call -> usesGemini(azure, call?.durationSec) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** Zvuk hovoru smí tam, kde se teď přepisuje; false = nejdřív se zeptat. */
    val mayHear: StateFlow<Boolean> = combine(settings, callRow) { azure, call -> call == null || azure.mayHear(call) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    /** Průběh přepisu v telefonu jen pro tento hovor; přepis jiného hovoru obrazovku nepřekresluje. */
    val localRun: StateFlow<LocalRun?> = combine(runs, callRow) { run, call ->
        val recording = (call?.audioPath ?: call?.wavPath)?.let { File(it).nameWithoutExtension }
        run?.takeIf { it.recording == recording }
    }.distinctUntilChanged().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Hovor už neexistuje (na rozdíl od ještě nenačteného). */
    val missing: StateFlow<Boolean> = callRow.map { it == null }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val phrases: StateFlow<List<PhraseEntity>> = phraseRows.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Přepis opravdu není (na rozdíl od ještě nenačteného). */
    val withoutTranscript: StateFlow<Boolean> = phraseRows.map { it.isEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val summary: StateFlow<SummaryEntity?> = summaryRow.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val tasks: StateFlow<List<TaskEntity>> = summaries.observeTasks(callId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Kdo je nejspíš na neznámém čísle. Zůstává i po odmítnutí, nový kontakt se z něj předvyplní. */
    val suggestion: StateFlow<ContactSuggestion?> = (suggestions?.observe(callId) ?: flowOf(null))
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Návrh kontaktu k zobrazení: číslo pořád nemá jméno a uživatel ho neodmítl ani návrhy nevypnul. */
    val offeredContact: StateFlow<ContactDetails?> = combine(
        suggestion, callRow, settings, suggestions?.observeRefused() ?: flowOf(emptyList()),
    ) { found, call, now, refused ->
        val number = call?.phoneNumber
        found?.details?.takeIf { now.suggestContacts && number != null && call.contactName == null && refused.none { sameNumber(it, number) } }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun dismissContact() { viewModelScope.launch { dao.getById(callId)?.phoneNumber?.let { suggestions?.refuse(RefusedContact(it)) } } }

    /** Jemná hlasitost nahrávky, pokud je uložená. */
    suspend fun levels(audio: File): ChannelLevels? = withContext(Dispatchers.IO) { ChannelLevels.read(storage.levelsFor(audio)) }

    /** Moje a druhá strana zvlášť; null, když uložené nejsou. */
    fun sides(audio: File): List<File>? = storage.sidesFor(audio).takeIf { sides -> sides.all { it.length() > 0 } }

    /** Uživatel hovor vidí, oznámení o něm už nepotřebuje. */
    fun opened() = clearNotifications(callId)

    /** [approve] = uživatel potvrdil odeslání soukromého hovoru. */
    fun transcribe(approve: Boolean = false) { viewModelScope.launch { requestTranscript(callId, approve) } }

    fun toggleFavorite() { viewModelScope.launch { dao.toggleFavorite(callId) } }

    fun transcribeInPhone() { viewModelScope.launch { requestInPhone(callId) } }

    fun summarizeInPhone() { viewModelScope.launch { requestSummaryInPhone(callId) } }

    fun summarize(approve: Boolean = false) { viewModelScope.launch { requestSummary(callId, approve) } }

    fun setTaskDone(taskId: Long, done: Boolean) = viewModelScope.launch { summaries.setTaskDone(taskId, done) }

    /** Když rozlišení mluvčích dopadlo obráceně; shrnutí se musí přepočítat. Soukromý hovor se kvůli tomu neposílá. */
    fun swapSpeakers() = viewModelScope.launch {
        // Bez služby nebo modelu by hotové shrnutí jen nahradila chyba.
        val now = settings.first()
        // Hovor, který shrnutí nemá, by kvůli prohození začal platit za nové.
        val call = dao.getById(callId)
        val expected = summaries.hasSummary(callId) || call?.summaryStatus == StepStatus.QUEUED || call?.summaryStatus == StepStatus.RUNNING
        val summarize = expected && withContext(Dispatchers.IO) { now.canSummarize(localReady) } && call?.mayRead(now.summaryService) != false
        transcripts.swapSpeakers(callId, summarize)
        // Mohl by to být uživatel sám.
        suggestions?.delete(callId)
        if (summarize) requestSummary(callId, false)
    }

    /** Znovu spustí dokončení nahrávky (např. po chybě převodu). */
    fun retry() { viewModelScope.launch { if (dao.retryRecording(callId) == 1) finalizer.enqueue(callId) } }

    fun delete(onDeleted: () -> Unit) {
        viewModelScope.launch {
            cancelWork(callId)
            dao.getById(callId)?.let { call -> withContext(Dispatchers.IO) { storage.deleteFiles(call); dao.delete(call) } }
            clearNotifications(callId)
            runCatching { resumeWork() }
            onDeleted()
        }
    }
}
