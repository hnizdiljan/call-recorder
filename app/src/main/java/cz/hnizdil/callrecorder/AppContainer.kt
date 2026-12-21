package cz.hnizdil.callrecorder

import android.content.Context
import androidx.room.Room
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import cz.hnizdil.callrecorder.recording.ChannelLevels
import cz.hnizdil.callrecorder.backup.BackupProcessor
import cz.hnizdil.callrecorder.backup.BackupSettingsStore
import cz.hnizdil.callrecorder.backup.DataStoreBackupSettingsStore
import cz.hnizdil.callrecorder.backup.DriveClient
import cz.hnizdil.callrecorder.backup.GoogleDriveAuth
import cz.hnizdil.callrecorder.backup.RestoreProcessor
import cz.hnizdil.callrecorder.data.AppDatabase
import cz.hnizdil.callrecorder.data.AudioCleaner
import cz.hnizdil.callrecorder.data.CallDao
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
import cz.hnizdil.callrecorder.local.AssetReader
import cz.hnizdil.callrecorder.local.LocalTranscriber
import cz.hnizdil.callrecorder.local.ModelDownloader
import cz.hnizdil.callrecorder.local.ModelDownloads
import cz.hnizdil.callrecorder.local.ModelFamily
import cz.hnizdil.callrecorder.local.ModelStore
import cz.hnizdil.callrecorder.local.ParakeetEngine
import cz.hnizdil.callrecorder.local.WhisperEngine
import cz.hnizdil.callrecorder.processing.AzureAssistant
import cz.hnizdil.callrecorder.processing.AzureHttp
import cz.hnizdil.callrecorder.processing.AzureSummarizer
import cz.hnizdil.callrecorder.processing.AzureTranscriber
import cz.hnizdil.callrecorder.processing.BackupWorker
import cz.hnizdil.callrecorder.processing.CallArchive
import cz.hnizdil.callrecorder.processing.CallStepWorker
import cz.hnizdil.callrecorder.processing.GeminiTranscriber
import cz.hnizdil.callrecorder.processing.LocalTranscribeWorker
import cz.hnizdil.callrecorder.processing.RestoreWorker
import cz.hnizdil.callrecorder.processing.ServiceHttp
import cz.hnizdil.callrecorder.processing.SummarizeWorker
import cz.hnizdil.callrecorder.processing.Summarizer
import cz.hnizdil.callrecorder.processing.SummaryProcessor
import cz.hnizdil.callrecorder.processing.TranscribeWorker
import cz.hnizdil.callrecorder.processing.Transcriber
import cz.hnizdil.callrecorder.processing.TranscriptionProcessor
import cz.hnizdil.callrecorder.processing.driveScheduler
import cz.hnizdil.callrecorder.recording.AacEncoder
import cz.hnizdil.callrecorder.recording.AndroidCallInfoProvider
import cz.hnizdil.callrecorder.recording.FinalizeRecordingWorker
import cz.hnizdil.callrecorder.recording.FinalizeScheduler
import cz.hnizdil.callrecorder.recording.FlacEncoder
import cz.hnizdil.callrecorder.recording.RecordingFinalizer
import cz.hnizdil.callrecorder.recording.RecordingNotifications
import cz.hnizdil.callrecorder.recording.audioSeconds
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
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Ruční skládání závislostí aplikace. Vše líně, ať start aplikace nic zbytečně nealokuje. */
class AppContainer(val context: Context) {
    /** Sdílený rozsah pro práce na pozadí vázané na proces aplikace. */
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val recoveryScheduled = AtomicBoolean(false)

    val database: AppDatabase by lazy {
        Room.databaseBuilder(context, AppDatabase::class.java, "call-recorder.db")
            .addMigrations(AppDatabase.MIGRATION_7_8)
            .build()
    }
    val callDao: CallDao get() = database.callDao()
    val storage: CallStorage by lazy { CallStorage(File(context.filesDir, "recordings")) }

    /** Hlasitost stran k nahrávce [audioPath]; null, když uložená není. */
    fun levelsOf(audioPath: String): ChannelLevels? = ChannelLevels.read(storage.levelsFor(File(audioPath)))
    val settingsStore: SettingsStore by lazy { DataStoreSettingsStore(context) }
    val appSettings: AppSettingsStore by lazy { DataStoreAppSettingsStore(context) }
    val contactRules by lazy { ContactRules(database.contactRuleDao(), callDao) }
    val reminders by lazy { Reminders(context, appSettings, database.summaryDao(), notifications) }
    val notifications: RecordingNotifications by lazy { RecordingNotifications(context) }
    val finalizer: RecordingFinalizer by lazy {
        RecordingFinalizer(
            callDao, storage, AacEncoder(), FlacEncoder(), AndroidCallInfoProvider(context), notifications, contactRules::ruleFor, contactRules::any,
            sideEncoder = AacEncoder(32_000),
            // Bez přepisu slouží strany k poslechu jen jedné z nich.
            splitSides = { azureStore.current().let { it.splitSides || !it.transcribes } },
        )
    }
    val azureStore: AzureSettingsStore by lazy { DataStoreAzureSettingsStore(context, KeystoreSecretCipher()) }
    private val http by lazy { ServiceHttp() }
    private val azureHttp by lazy { AzureHttp(http) }
    val transcriber: Transcriber by lazy { AzureTranscriber(azureHttp) }
    val gemini: Transcriber by lazy { GeminiTranscriber(http) }
    val summarizer: Summarizer by lazy { AzureSummarizer(azureHttp) }
    val modelStore by lazy { ModelStore(File(context.noBackupFilesDir, "models")) }
    val modelDownloader by lazy { ModelDownloader(modelStore) }
    val modelDownloads by lazy { ModelDownloads(context, modelStore) }
    private val local by lazy {
        // Čtyři vlákna stačí; víc by na malých jádrech jen zahřívalo telefon.
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
        val assets = AssetReader { name -> context.assets.open("asr/$name").use { it.readBytes() } }
        LocalTranscriber(modelStore, File(context.cacheDir, "prepis"), engine = { model ->
            when (model.family) {
                ModelFamily.PARAKEET -> ParakeetEngine(modelStore.dir(model), assets, threads)
                ModelFamily.WHISPER -> WhisperEngine(modelStore.dir(model), assets, threads)
            }
        })
    }
    val transcription: TranscriptionProcessor by lazy {
        TranscriptionProcessor(
            callDao, database.transcriptDao(), storage, azureStore, transcriber, gemini,
            CallStepWorker.scheduler<TranscribeWorker>(context, "transcribe"),
            CallStepWorker.scheduler<SummarizeWorker>(context, "summarize"), notifications,
            local = local, localReady = modelStore::isReady,
            localScheduler = CallStepWorker.scheduler<LocalTranscribeWorker>(context, "transcribe-local", needsNetwork = false),
        )
    }
    val summaries: SummaryProcessor by lazy {
        SummaryProcessor(
            callDao, database.transcriptDao(), database.summaryDao(), azureStore, summarizer,
            CallStepWorker.scheduler<SummarizeWorker>(context, "summarize"), notifications, backUp = { backup.startAfter(it) },
        )
    }

    val backupStore: BackupSettingsStore by lazy { DataStoreBackupSettingsStore(context) }
    val driveAuth by lazy { GoogleDriveAuth(context) }
    val drive by lazy { DriveClient(http) }
    val backup: BackupProcessor by lazy {
        BackupProcessor(
            callDao, database.transcriptDao(), database.summaryDao(), database.backupDao(), backupStore, driveAuth, drive,
            scheduler = driveScheduler<BackupWorker>(context, "backup"),
            notifier = notifications,
        )
    }

    val restore by lazy {
        RestoreProcessor(
            database.backupDao(), storage, backupStore, driveAuth, drive, driveScheduler<RestoreWorker>(context, "restore"), notifications,
            contactRules::ruleFor, { appSettings.current().keepAudioDays }, ::audioSeconds,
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
        )
    }
    val directAudio by lazy { DirectCapture(directStore::load) }

    /** Jednou za běh procesu po prvním vykreslení naváže na přerušenou práci. */
    fun scheduleStartupRecovery() {
        if (!recoveryScheduled.compareAndSet(false, true)) return
        appScope.launch(Dispatchers.IO) { recoverProcessing() }
    }

    /** Naváže na rozpracované hovory, kterým se ztratila naplánovaná úloha. */
    suspend fun recoverProcessing() {
        // Lehké kontroly napřed, ať běžný start zbytečně nevytváří klienty, šifrování ani WorkManager.
        recoverStep {
            if (database.transcriptDao().findCallIds(StepStatus.QUEUED, StepStatus.RUNNING).isNotEmpty()) transcription.recover()
        }
        recoverStep {
            if (database.summaryDao().findCallIds(StepStatus.QUEUED, StepStatus.RUNNING).isNotEmpty()) summaries.recover()
        }
        val backupSettings = try {
            backupStore.current()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (backupSettings != null) {
            recoverStep {
                if (backupSettings.enabled && (!backupSettings.dataSaved || database.backupDao().findCallIds(StepStatus.QUEUED, StepStatus.RUNNING).isNotEmpty())) {
                    backup.recover()
                }
            }
            recoverStep {
                if (backupSettings.restore != null) restore.recover()
            }
        }
        recoverStep { reminders.schedule() }
        recoverStep {
            if (appSettings.current().keepAudioDays != null) cleaner.clean()
        }
    }

    private suspend inline fun recoverStep(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    /** Doplní chybějící přepisy a shrnutí; vrací počet zařazených hovorů, null bez připojení k Azure. */
    suspend fun processMissing(): Int? = withContext(NonCancellable) {
        val settings = azureStore.current()
        when {
            settings.transcribesLocally && !modelStore.isReady(settings.localModel) -> null
            settings.transcribesLocally -> transcription.requestMissing() + if (settings.isConfigured) summaries.requestMissing() else 0
            settings.isConfigured -> transcription.requestMissing() + summaries.requestMissing()
            else -> null
        }
    }

    /** Převezme připojení k Azure přenesené z počítače, pokud nějaké čeká, a výsledek nechá skriptu v souboru. */
    suspend fun importAzureSettings(): Boolean? =
        importAzureSettings(File(context.filesDir, "azure.json"), azureStore)
            ?.also { ok -> runCatching { File(context.filesDir, "azure.result").writeText(if (ok) "ok" else "chyba") } }

    val finalizeScheduler = FinalizeScheduler { callId ->
        val request = OneTimeWorkRequestBuilder<FinalizeRecordingWorker>()
            .setInputData(workDataOf(FinalizeRecordingWorker.KEY_CALL_ID to callId))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork("finalize-$callId", ExistingWorkPolicy.KEEP, request)
    }
}
