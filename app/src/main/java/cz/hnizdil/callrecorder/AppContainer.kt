package cz.hnizdil.callrecorder

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import androidx.room.Room
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import cz.hnizdil.callrecorder.backup.BackupProcessor
import cz.hnizdil.callrecorder.backup.BackupSettingsStore
import cz.hnizdil.callrecorder.backup.DataStoreBackupSettingsStore
import cz.hnizdil.callrecorder.backup.DriveClient
import cz.hnizdil.callrecorder.backup.GoogleDriveAuth
import cz.hnizdil.callrecorder.backup.MicrosoftAuth
import cz.hnizdil.callrecorder.backup.OneDrive
import cz.hnizdil.callrecorder.backup.RestoreProcessor
import cz.hnizdil.callrecorder.data.AppDatabase
import cz.hnizdil.callrecorder.data.AudioCleaner
import cz.hnizdil.callrecorder.data.CallDao
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.data.CallStorage
import cz.hnizdil.callrecorder.data.ContactRules
import cz.hnizdil.callrecorder.data.StepStatus
import cz.hnizdil.callrecorder.direct.AdbPorts
import cz.hnizdil.callrecorder.direct.DirectAuto
import cz.hnizdil.callrecorder.direct.DirectCapture
import cz.hnizdil.callrecorder.direct.DirectSetup
import cz.hnizdil.callrecorder.direct.DirectStore
import cz.hnizdil.callrecorder.direct.DirectWorker
import cz.hnizdil.callrecorder.direct.LocalDebugging
import cz.hnizdil.callrecorder.direct.PhoneDebuggingSwitch
import cz.hnizdil.callrecorder.local.AiClient
import cz.hnizdil.callrecorder.local.AiService
import cz.hnizdil.callrecorder.local.LocalModels
import cz.hnizdil.callrecorder.local.ModelDownloader
import cz.hnizdil.callrecorder.local.ModelDownloads
import cz.hnizdil.callrecorder.local.ModelStore
import cz.hnizdil.callrecorder.local.NativeRuntime
import cz.hnizdil.callrecorder.local.aiProgress
import cz.hnizdil.callrecorder.local.encodesSides
import cz.hnizdil.callrecorder.processing.AzureAssistant
import cz.hnizdil.callrecorder.processing.AzureHttp
import cz.hnizdil.callrecorder.processing.AzureSummarizer
import cz.hnizdil.callrecorder.processing.AzureTranscriber
import cz.hnizdil.callrecorder.processing.BackupWorker
import cz.hnizdil.callrecorder.processing.CallArchive
import cz.hnizdil.callrecorder.processing.CallStepWorker
import cz.hnizdil.callrecorder.processing.ContactSuggestions
import cz.hnizdil.callrecorder.processing.GeminiTranscriber
import cz.hnizdil.callrecorder.processing.LocalSummarizeWorker
import cz.hnizdil.callrecorder.processing.LocalTranscribeWorker
import cz.hnizdil.callrecorder.processing.LunaSummarizer
import cz.hnizdil.callrecorder.processing.RestoreWorker
import cz.hnizdil.callrecorder.processing.ServiceHttp
import cz.hnizdil.callrecorder.processing.SummarizeWorker
import cz.hnizdil.callrecorder.processing.Summarizer
import cz.hnizdil.callrecorder.processing.SummaryProcessor
import cz.hnizdil.callrecorder.processing.TranscribeWorker
import cz.hnizdil.callrecorder.processing.Transcriber
import cz.hnizdil.callrecorder.processing.TranscriptionProcessor
import cz.hnizdil.callrecorder.processing.TrialSummarizeWorker
import cz.hnizdil.callrecorder.processing.TrialTranscribeWorker
import cz.hnizdil.callrecorder.processing.driveScheduler
import cz.hnizdil.callrecorder.recording.AacEncoder
import cz.hnizdil.callrecorder.recording.AndroidCallInfoProvider
import cz.hnizdil.callrecorder.recording.AppCallNotifications
import cz.hnizdil.callrecorder.recording.CallMonitor
import cz.hnizdil.callrecorder.recording.CallRecorderAccessibilityService
import cz.hnizdil.callrecorder.recording.ChannelLevels
import cz.hnizdil.callrecorder.recording.DirectCallService
import cz.hnizdil.callrecorder.recording.FinalizeRecordingWorker
import cz.hnizdil.callrecorder.recording.FinalizeScheduler
import cz.hnizdil.callrecorder.recording.FlacEncoder
import cz.hnizdil.callrecorder.recording.RecordingFinalizer
import cz.hnizdil.callrecorder.recording.RecordingNotifications
import cz.hnizdil.callrecorder.recording.audioSeconds
import cz.hnizdil.callrecorder.recording.contactName
import cz.hnizdil.callrecorder.reminders.Reminders
import cz.hnizdil.callrecorder.settings.AppSettingsStore
import cz.hnizdil.callrecorder.settings.AzureSettingsStore
import cz.hnizdil.callrecorder.settings.DataStoreAppSettingsStore
import cz.hnizdil.callrecorder.settings.DataStoreAzureSettingsStore
import cz.hnizdil.callrecorder.settings.DataStoreSettingsStore
import cz.hnizdil.callrecorder.settings.KeystoreSecretCipher
import cz.hnizdil.callrecorder.settings.SettingsStore
import cz.hnizdil.callrecorder.settings.importAzureSettings
import cz.hnizdil.callrecorder.ui.AppLock
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Fronta přepisů: v telefonu i ve službě má hovor jedinou úlohu, takže přeřazení tu starou nahradí. Do verze 0.9.0
 * měl přepis v telefonu vlastní frontu [LEGACY_IN_PHONE].
 */
private const val TRANSCRIBE = "transcribe"
private const val SUMMARIZE = "summarize"
private const val LEGACY_IN_PHONE = "transcribe-local"

/** Chyba práce na pozadí (třeba databáze) nesmí shodit aplikaci uprostřed hovoru. Do logu jde jen její druh. */
val logErrors = CoroutineExceptionHandler { _, e -> Log.w("CallRecorder", "Práce na pozadí selhala: ${e.javaClass.simpleName}") }

/** Ruční skládání závislostí aplikace. Vše líně, ať start aplikace nic zbytečně nealokuje. */
class AppContainer(val context: Context) {
    /** Práce na pozadí, která nepatří žádné obrazovce. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + logErrors)

    val database: AppDatabase by lazy {
        Room.databaseBuilder(context, AppDatabase::class.java, AppDatabase.NAME).addMigrations(AppDatabase.MIGRATION_9_10).build()
    }
    val callDao: CallDao get() = database.callDao()
    val storage: CallStorage by lazy { CallStorage(File(context.filesDir, "recordings"), aiProgress(context)) }

    /** Hlasitost stran k nahrávce [audioPath]; null, když uložená není. */
    fun levelsOf(audioPath: String): ChannelLevels? = ChannelLevels.read(storage.levelsFor(File(audioPath)))
    val settingsStore: SettingsStore by lazy { DataStoreSettingsStore(context) }
    private val appSettingsStore: DataStoreAppSettingsStore by lazy { DataStoreAppSettingsStore(context) }
    val appSettings: AppSettingsStore get() = appSettingsStore
    val isAppLocked: Boolean get() = appSettingsStore.isLockedFailClosed
    val contactRules by lazy {
        ContactRules(
            database.contactRuleDao(), callDao, onReleased = { backup.requestMissing(); backup.recover() },
            inPhone = { azureStore.current().let { ContactRules.InPhone(it.transcribesLocally, it.summarizesInPhone) } },
        )
    }
    val reminders by lazy { Reminders(context, appSettings, database.summaryDao(), notifications) }
    val notifications: RecordingNotifications by lazy { RecordingNotifications(context, isAppLocked = ::isAppLocked) }
    val finalizer: RecordingFinalizer by lazy {
        RecordingFinalizer(
            callDao, storage, AacEncoder(), FlacEncoder(), AndroidCallInfoProvider(context), notifications, contactRules::ruleFor, contactRules::any,
            sideEncoder = AacEncoder(32_000),
            splitSides = { azureStore.current().encodesSides },
        )
    }
    val azureStore: AzureSettingsStore by lazy { DataStoreAzureSettingsStore(context, KeystoreSecretCipher()) }
    private val http by lazy { ServiceHttp() }
    private val azureHttp by lazy { AzureHttp(http) }
    val transcriber: Transcriber by lazy { AzureTranscriber(azureHttp) }
    val gemini: Transcriber by lazy { GeminiTranscriber(http) }
    val summarizer: Summarizer by lazy { AzureSummarizer(azureHttp) }
    val luna by lazy { LunaSummarizer(http) }
    val modelStore by lazy { ModelStore(File(context.noBackupFilesDir, "models"), NativeRuntime::of) }
    val modelDownloader by lazy { ModelDownloader(modelStore) }
    val modelDownloads by lazy { ModelDownloads(context, modelStore) }
    private val ai by lazy { AiClient(context, exists = { callDao.getById(it) != null }) }
    /** Průběh přepisu v telefonu pro obrazovku hovoru. */
    val localRun get() = ai.run
    val transcription: TranscriptionProcessor by lazy {
        TranscriptionProcessor(
            callDao, database.transcriptDao(), storage, azureStore, transcriber, gemini,
            CallStepWorker.scheduler<TranscribeWorker>(context, TRANSCRIBE),
            summaries::enqueue, notifications,
            local = ai.transcriber, localReady = modelStore::isReady,
            localScheduler = CallStepWorker.scheduler<LocalTranscribeWorker>(context, TRANSCRIBE, needsNetwork = false),
            chargingScheduler = CallStepWorker.scheduler<LocalTranscribeWorker>(context, TRANSCRIBE, needsNetwork = false, charging = true),
            trialScheduler = CallStepWorker.scheduler<TrialTranscribeWorker>(context, TRANSCRIBE, needsNetwork = false),
            hasWork = { CallStepWorker.isWaiting(context, TRANSCRIBE, it) },
            isTrial = { CallStepWorker.isWaiting(context, TRANSCRIBE, it, TrialTranscribeWorker::class.java) },
            backUp = { backup.startAfter(it) },
        ).also(::startRerouting)
    }

    /**
     * Změna služby, volby nabíjení nebo paměti přeřadí čekající přepisy; jinak by třeba dál čekaly na nabíječku. Běží
     * od prvního použití přepisu, ať proces vznikl jakkoli.
     */
    private fun startRerouting(processor: TranscriptionProcessor) {
        appScope.launch {
            azureStore.settings.map(processor::route).distinctUntilChanged().drop(1).collect { runCatching { processor.reroute() } }
        }
        appScope.launch {
            azureStore.settings.map(summaries::route).distinctUntilChanged().drop(1).collect { runCatching { summaries.reroute() } }
        }
    }
    val summaries: SummaryProcessor by lazy {
        SummaryProcessor(
            callDao, database.transcriptDao(), database.summaryDao(), azureStore, summarizer,
            CallStepWorker.scheduler<SummarizeWorker>(context, SUMMARIZE), notifications,
            backUp = { backup.startAfter(it) },
            beforeNotify = { appSettings.current() },
            local = ai.summarizer, localReady = modelStore::isReady,
            localScheduler = CallStepWorker.scheduler<LocalSummarizeWorker>(context, SUMMARIZE, needsNetwork = false),
            chargingScheduler = CallStepWorker.scheduler<LocalSummarizeWorker>(context, SUMMARIZE, needsNetwork = false, charging = true),
            trialScheduler = CallStepWorker.scheduler<TrialSummarizeWorker>(context, SUMMARIZE, needsNetwork = false),
            isTrial = { CallStepWorker.isWaiting(context, SUMMARIZE, it, TrialSummarizeWorker::class.java) },
            hasWork = { CallStepWorker.isWaiting(context, SUMMARIZE, it) },
            forgetProgress = { storage.forgetProgress(it, AiService.SUMMARY) },
            openAi = luna,
            contacts = contactSuggestions,
        )
    }
    val contactSuggestions by lazy {
        ContactSuggestions(
            callDao, database.contactSuggestionDao(),
            canLookUp = { context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED },
            nameOf = { contactName(context, it) },
            nameCalls = contactRules::nameCalls,
        )
    }

    val backupStore: BackupSettingsStore by lazy { DataStoreBackupSettingsStore(context) }
    private val microsoft by lazy { MicrosoftAuth(http, OneDrive(http), backupStore, KeystoreSecretCipher()) }
    val driveAuth by lazy { GoogleDriveAuth(context) }
    val drive by lazy { DriveClient(http) }
    val backup: BackupProcessor by lazy {
        BackupProcessor(
            callDao, database.transcriptDao(), database.summaryDao(), database.backupDao(), backupStore, driveAuth, drive,
            microsoft = microsoft,
            scheduler = driveScheduler<BackupWorker>(context, "backup"),
            notifier = notifications,
        )
    }

    val restore by lazy {
        RestoreProcessor(
            database.backupDao(), storage, backupStore, driveAuth, drive, driveScheduler<RestoreWorker>(context, "restore"), notifications,
            contactRules::ruleFor, { appSettings.current().keepAudioDays }, ::audioSeconds, microsoft = microsoft,
        )
    }

    val archive by lazy { CallArchive(callDao, database.transcriptDao(), database.summaryDao(), azureStore, AzureAssistant(azureHttp)) }
    val cleaner by lazy { AudioCleaner(callDao, database.transcriptDao(), storage, appSettings, backupStore) }
    val lock = AppLock()

    private val directStore by lazy { DirectStore(File(context.noBackupFilesDir, "direct"), KeystoreSecretCipher()) }
    val direct: DirectSetup by lazy {
        DirectSetup(
            directStore, LocalDebugging(AdbPorts(context)), notifications, appScope,
            apkPath = { context.applicationInfo.sourceDir }, DirectAuto(context.noBackupFilesDir), PhoneDebuggingSwitch(context),
            scheduleCheckUp = { DirectWorker.schedule(context, it) },
            inCall = { AiClient.callActive.value },
        )
    }
    val callMonitor = CallMonitor()
    val appCalls = AppCallNotifications()
    val directAudio by lazy { directCapture() }
    fun directCapture(onCut: () -> Unit = {}) = DirectCapture(onCut = onCut, endpoint = directStore::load)

    /** Zruší čekající i běžící práci na hovoru, který uživatel maže. */
    fun cancelWork(callId: Long) {
        val work = WorkManager.getInstance(context)
        listOf(TRANSCRIBE, SUMMARIZE).forEach { work.cancelUniqueWork("$it-$callId") }
    }

    /** Čekající hovory pouští ten dokončený; po smazaném by v telefonu zůstala celá fronta stát. */
    suspend fun resumeWork() {
        transcription.recover()
        summaries.recover()
    }

    /** Po pádu nebo smazání uprostřed výpočtu by na disku zůstal čitelný text hovoru. */
    private suspend fun cleanUpProgress() {
        ai.cleanUp()
        storage.callsInProgress().filter { callDao.getById(it) == null }.forEach { storage.forgetProgress(it) }
    }

    /** Naváže na rozpracované hovory, kterým se ztratila naplánovaná úloha, a uklidí přímý záznam po pádu. */
    suspend fun recoverProcessing() {
        recoverStep { appSettings.current() }
        recoverStep { direct.recover() }
        recoverStep { cleanUpProgress() }
        // Bez zapnuté služby usnadnění by hovor přerušený pádem zůstal navždy „Nahrává se“.
        recoverStep {
            val listens = CallRecorderAccessibilityService.instance != null || DirectCallService.instance != null || callMonitor.isActive
            if (!listens) {
                callDao.findByStatus(CallStatus.RECORDING, CallStatus.FINALIZING).forEach { finalizeScheduler.enqueue(it.id) }
            }
        }
        // Bez rozpracovaných hovorů se nemusí vytvářet klienti služeb ani číst klíče.
        recoverStep {
            val waiting = database.transcriptDao().findCallIds(StepStatus.QUEUED, StepStatus.RUNNING)
            if (waiting.isNotEmpty()) {
                val work = WorkManager.getInstance(context)
                waiting.forEach { work.cancelUniqueWork("$LEGACY_IN_PHONE-$it") }
                transcription.recover()
            }
        }
        recoverStep { if (database.summaryDao().findCallIds(StepStatus.QUEUED, StepStatus.RUNNING).isNotEmpty()) summaries.recover() }
        recoverStep { if (backupStore.current().enabled) backup.recover() }
        recoverStep { if (backupStore.current().restore != null) restore.recover() }
        recoverStep { completeRuntimes() }
        recoverStep { reminders.schedule() }
        recoverStep { cleaner.clean() }
    }

    /** Dřív byly knihovny pro modely v APK. Kdo model používá, tomu se po aktualizaci doplní samy, zase jen přes Wi-Fi. */
    private suspend fun completeRuntimes() {
        val settings = azureStore.current()
        val used = listOfNotNull(settings.localModel.takeIf { settings.transcribesLocally }, settings.summaryModel.takeIf { settings.summarizesInPhone })
        used.filter(modelStore::lacksRuntime).mapNotNull(LocalModels::byId).forEach { modelDownloads.start(it, restart = false) }
    }

    /** Potíž v jedné části nesmí zastavit ostatní. */
    private suspend inline fun recoverStep(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    /** Doplní chybějící přepisy a shrnutí; vrací počet zařazených hovorů, null, když je nemá kdo přepsat ani shrnout. */
    suspend fun processMissing(): Int? = withContext(NonCancellable) {
        val settings = azureStore.current()
        val transcribes = if (settings.transcribesLocally) modelStore.isReady(settings.localModel) else settings.isConfigured
        val summarizes = settings.canSummarize(modelStore::isReady)
        if (!transcribes && !summarizes) null
        else (if (transcribes) transcription.requestMissing() else 0) + if (summarizes) summaries.requestMissing() else 0
    }

    /** Převezme připojení k Azure přenesené z počítače, pokud nějaké čeká, a výsledek nechá skriptu v souboru. */
    suspend fun importAzureSettings(): Boolean? =
        importAzureSettings(File(context.filesDir, "azure.json"), azureStore)
            ?.also { ok -> runCatching { File(context.filesDir, "azure.result").writeText(if (ok) "ok" else "chyba") } }

    val finalizeScheduler = FinalizeScheduler { callId ->
        FinalizeRecordingWorker.enqueue(context, callId)
    }
}
