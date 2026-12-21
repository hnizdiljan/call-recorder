package cz.hnizdil.callrecorder.backup

import cz.hnizdil.callrecorder.data.BackupDao
import cz.hnizdil.callrecorder.data.CallDao
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.StepStatus
import cz.hnizdil.callrecorder.data.SummaryDao
import cz.hnizdil.callrecorder.data.TranscriptDao
import cz.hnizdil.callrecorder.data.audioMimeType
import cz.hnizdil.callrecorder.processing.Outcome
import cz.hnizdil.callrecorder.processing.ServiceException
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody

fun interface BackupScheduler {
    /** Naplánuje průchod frontou. */
    fun enqueue(mode: BackupStart, wifiOnly: Boolean)
    fun cancel() {}
}

/** Co s úlohou, která už čeká nebo běží: zařadit se za ni, nahradit ji, nebo ji nechat být. */
enum class BackupStart { APPEND, RESTART, KEEP }

fun interface BackupNotifier {
    /** Záloha nefunguje a uživatel s tím musí něco udělat; null = už zase funguje. */
    fun showBackupProblem(message: String?)
}

/**
 * Záloha hovorů do vybrané služby. Frontu tvoří stavy hovorů v databázi a prochází ji jediná úloha, hovor
 * po hovoru. Opakování nic nezdvojí: co na Disku je, se přeskočí nebo přepíše.
 */
class BackupProcessor(
    private val calls: CallDao,
    private val transcripts: TranscriptDao,
    private val summaries: SummaryDao,
    private val backups: BackupDao,
    private val store: BackupSettingsStore,
    private val auth: DriveAuth,
    private val drive: DriveClient,
    private val scheduler: BackupScheduler,
    private val notifier: BackupNotifier,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val clock: () -> Long = System::currentTimeMillis,
    private val microsoft: MicrosoftAuth? = null,
) {
    /** Dva průchody naráz by založily dvě stejné složky. */
    private val lock = Mutex()
    private val folderLock = Mutex()

    /** Po nahrání hovoru a znovu po shrnutí, když přibude text. Nesmí ohrozit krok, po kterém se volá. */
    suspend fun startAfter(callId: Long) {
        try {
            val settings = store.current()
            if (settings.enabled && backups.queue(callId) == 1) scheduler.enqueue(BackupStart.APPEND, settings.wifiOnly)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            runCatching { report("Zálohu se nepodařilo spustit (${e.javaClass.simpleName})") }
        }
    }

    /** Doplní hovory, které zálohu nemají nebo se nepovedla. Vrací jejich počet. */
    suspend fun requestMissing(): Int = request(StepStatus.NONE, StepStatus.FAILED)

    /** Projde znovu všechny hovory; nahrávky, které na Disku jsou, se neposílají. */
    suspend fun requestAll(): Int = request(*StepStatus.entries.toTypedArray())

    private suspend fun request(vararg status: StepStatus): Int = withContext(NonCancellable) {
        val settings = store.current()
        if (!settings.enabled) return@withContext 0
        val count = backups.queueAll(*status)
        if (count > 0) scheduler.enqueue(BackupStart.RESTART, settings.wifiOnly)
        count
    }

    /** Ruční opakování po problému; když už není co zálohovat, problém pominul. */
    suspend fun retry() = withContext(NonCancellable) { if (requestMissing() == 0) clearProblem() }

    suspend fun connect(token: String) = attach(drive.email(token), null)

    suspend fun connectMicrosoft(show: (DeviceCode) -> Unit) {
        val login = requireNotNull(microsoft).login(show)
        attach(login.account, login.encryptedRefresh)
    }

    /** Jedna lokální fronta patří vždy jedinému cíli. Přihlášení samo o sobě nedává souhlas k odeslání. */
    private suspend fun attach(account: String, refresh: String?) = lock.withLock {
        val old = store.current()
        val ms = refresh != null
        require(account.isNotBlank())
        if (old.account.isNotEmpty() && (old.oneDrive != ms || old.account != account)) {
            throw ServiceException.Rejected("Pro změnu cíle nejprve odpojte původní účet")
        }
        withContext(NonCancellable) {
            if (old.account.isEmpty()) backups.forgetAll()
            clearProblem()
            store.update {
                it.copy(account = account, oneDrive = ms, encryptedRefresh = refresh.orEmpty(), needsSignIn = false,
                    restoreProblem = if (old.needsSignIn) null else it.restoreProblem)
            }
            if (old.enabled) requestMissing()
        }
    }

    /** Přesune složku zálohy do složky, kterou uživatel vybral. Co už je zálohované, jde s ní. */
    suspend fun chooseFolder(token: String, folderId: String) = withContext(NonCancellable) {
        val target = drive.target(token, folderId)
        when {
            !target.isFolder -> throw ServiceException.Rejected("Vyberte složku, ne soubor")
            "kind" in target.appProperties -> throw ServiceException.Rejected("Tohle je složka samotné zálohy, vyberte jinou")
            !target.capabilities.canAddChildren -> throw ServiceException.Rejected("Do složky ${target.name} nemáte právo ukládat")
        }
        drive.move(token, rootFolder(token), target.id)
        store.update { it.copy(folder = target.name) }
    }

    /** Zapomene účet i to, co je zálohované, ať se pod jiným účtem uloží všechno. Na Disku nic nemaže. */
    suspend fun disconnect() = withContext(NonCancellable) {
        store.update { it.copy(enabled = false, restore = null) }
        scheduler.cancel()
        lock.withLock {
            notifier.showBackupProblem(null)
            store.update { BackupSettings(wifiOnly = it.wifiOnly, includeText = it.includeText) }
            microsoft?.clear("")
            backups.forgetAll()
        }
    }

    /** Vypnutí na Disku nic nemaže. Po zapnutí se projdou všechny hovory, mezitím mohl přibýt i přepis k už zálohované nahrávce. */
    suspend fun setEnabled(enabled: Boolean) = withContext(NonCancellable) {
        store.update { it.copy(enabled = enabled && it.account.isNotEmpty()) }
        if (enabled) {
            requestAll()
            store.update { it.copy(dataSaved = true) }
        } else {
            scheduler.cancel()
            // Zrušená úloha po sobě frontu neuklidí. Hovor, který se právě dokončil, se po zapnutí jen znovu ověří.
            backups.clearQueue()
            notifier.showBackupProblem(null)
        }
    }

    suspend fun setIncludeText(include: Boolean) = withContext(NonCancellable) {
        store.update { it.copy(includeText = include) }
        if (include) requestAll()
        else if (store.current().enabled && backups.findCallIds(StepStatus.RUNNING, StepStatus.QUEUED).isNotEmpty()) {
            scheduler.enqueue(BackupStart.RESTART, store.current().wifiOnly)
        }
    }

    suspend fun setWifiOnly(wifiOnly: Boolean) = withContext(NonCancellable) {
        store.update { it.copy(wifiOnly = wifiOnly) }
        if (backups.findCallIds(StepStatus.QUEUED, StepStatus.RUNNING).isNotEmpty()) scheduler.enqueue(BackupStart.RESTART, wifiOnly)
    }

    /** Naváže na frontu, které se ztratila naplánovaná úloha. */
    suspend fun recover() {
        val settings = store.current()
        if (settings.enabled && !settings.dataSaved) {
            requestAll()
            store.update { it.copy(dataSaved = true) }
        } else if (settings.enabled && backups.findCallIds(StepStatus.QUEUED, StepStatus.RUNNING).isNotEmpty()) {
            scheduler.enqueue(BackupStart.KEEP, settings.wifiOnly)
        }
    }

    /** Projde frontu od nejnovějšího hovoru. RETRY = výpadek, zbytek fronty počká na další pokus. */
    suspend fun run(): Outcome = lock.withLock {
        try {
            backups.requeueInterrupted()
            processQueue()
        } catch (e: CancellationException) {
            withContext(NonCancellable) { backups.requeueInterrupted() }
            throw e
        }
    }

    private suspend fun processQueue(): Outcome {
        val end = clock() + MAX_RUN_MS
        val tried = mutableSetOf<Long>()
        while (true) {
            val settings = store.current()
            if (!settings.enabled) {
                backups.clearQueue()
                return Outcome.DONE
            }
            val call = backups.findCallIds(StepStatus.QUEUED).firstNotNullOfOrNull { calls.getById(it) } ?: return Outcome.DONE
            if (clock() >= end) {
                scheduler.enqueue(BackupStart.APPEND, settings.wifiOnly)
                return Outcome.DONE
            }
            tried += call.id
            if (!backUp(call, settings)) return Outcome.RETRY
            // Když Disk zase funguje, zaslouží si další pokus i dřívější neúspěchy; v jednom průchodu jen jeden.
            val failed = backups.findCallIds(StepStatus.FAILED)
            if (call.id !in failed) failed.filter { it !in tried }.forEach { backups.queue(it) }
        }
    }

    /** Pokusy došly: co zbylo ve frontě, se nezálohovalo. */
    suspend fun giveUp() {
        if (!store.current().enabled) return
        val message = backups.findCallIds(StepStatus.QUEUED).firstNotNullOfOrNull { calls.getById(it)?.backupError } ?: "${store.current().service} neodpovídá"
        backups.failQueue(message)
        report(message)
    }

    /** Vrací false, když má smysl počkat a zkusit to později. Stav se zapíše, jen když hovor mezitím nikdo nezařadil znovu. */
    private suspend fun backUp(call: CallEntity, settings: BackupSettings): Boolean {
        if (backups.markRunning(call.id) == 0) return true
        // Bez cesty nahrávku uklidil uživatel, jinak zmizela.
        val audio = call.audioPath?.let(::File)
        if (audio == null && !settings.includeText) {
            backups.finish(call.id, StepStatus.NONE, null)
            return true
        }
        if (audio?.exists() == false) {
            backups.finish(call.id, StepStatus.FAILED, "Nahrávka chybí")
            return true
        }
        try {
            val access = if (settings.oneDrive) requireNotNull(microsoft) else auth
            suspend fun checkConsent() {
                val current = store.current()
                if (!current.enabled || current.account != settings.account || current.oneDrive != settings.oneDrive ||
                    calls.getById(call.id)?.localOnly != false
                ) throw UploadStopped()
                if (current.includeText != settings.includeText || current.wifiOnly != settings.wifiOnly) {
                    throw ServiceException.Temporary("Změnilo se nastavení zálohy")
                }
            }
            access.withToken(settings.account) {
                checkConsent()
                upload(it, call, audio, settings, ::checkConsent)
            }
            checkConsent()
            backups.finish(call.id, StepStatus.DONE, null)
            clearProblem()
            store.update { it.copy(lastBackupAt = clock()) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UploadStopped) {
            backups.finish(call.id, StepStatus.NONE, null)
        } catch (e: ServiceException.Temporary) {
            backups.finish(call.id, StepStatus.QUEUED, e.message)
            return false
        } catch (e: ServiceException.SignedOut) {
            // Bez přihlášení neprojde ani žádný další hovor.
            backups.finish(call.id, StepStatus.FAILED, e.message)
            backups.failQueue(e.message!!)
            report(e.message!!, needsSignIn = true)
        } catch (e: Exception) {
            val message = if (e is ServiceException) e.message!! else "Záloha selhala (${e.javaClass.simpleName})"
            backups.finish(call.id, StepStatus.FAILED, message)
            report(message)
        }
        return true
    }

    /** Stejný problém se hlásí jednou, ne po každém hovoru. */
    private suspend fun report(message: String, needsSignIn: Boolean = false) {
        if (store.current().problem != message) notifier.showBackupProblem(message)
        store.update { it.copy(problem = message, needsSignIn = needsSignIn) }
    }

    private suspend fun clearProblem() {
        if (store.current().problem == null) return
        notifier.showBackupProblem(null)
        store.update { it.copy(problem = null, needsSignIn = false) }
    }

    private class UploadStopped : Exception()

    private suspend fun upload(
        token: String, call: CallEntity, audio: File?, settings: BackupSettings, checkConsent: suspend () -> Unit,
    ) {
        val zone = zone()
        val phrases = if (settings.includeText) transcripts.getPhrases(call.id) else emptyList()
        if (audio == null && phrases.isEmpty()) throw UploadStopped()
        val summary = if (phrases.isEmpty()) null else summaries.observeSummary(call.id).first()
        val tasks = if (phrases.isEmpty()) emptyList() else summaries.observeTasks(call.id).first()
        if (settings.oneDrive) {
            requireNotNull(microsoft).drive.save(token, call.startedAt, audio,
                CallBackup.of(call, phrases, summary, tasks).toText(),
                if (phrases.isEmpty()) null else backupText(call, summary, tasks, phrases, zone), checkConsent)
            return
        }
        val month = Instant.ofEpochMilli(call.startedAt).atZone(zone).format(MONTH)
        val name = backupName(call, zone)
        // Začátek hovoru zůstává stejný i po přeinstalaci, číslo řádku v databázi ne.
        fun tags(kind: String) = mapOf("kind" to kind, "call" to call.startedAt.toString())
        suspend fun save(kind: String, fileName: String, mime: String, text: String, folder: suspend () -> String) {
            val bytes = text.toByteArray()
            val body = bytes.toRequestBody("$mime; charset=utf-8".toMediaType())
            val old = drive.find(token, tags(kind))
            if (old == null) drive.create(token, fileName, mime, folder(), tags(kind), body, checkConsent)
            else if (old.md5Checksum != md5(bytes)) drive.replaceContent(token, old.id, body, checkConsent)
        }
        if (audio != null) {
            val content = audio.asRequestBody(audioMimeType(audio).toMediaType())
            val found = drive.find(token, tags(AUDIO))
            if (found == null) drive.create(token, "$name.${audio.extension}", audioMimeType(audio), monthFolder(token, month), tags(AUDIO), content, checkConsent)
            else if (found.size != audio.length()) drive.replaceContent(token, found.id, content, checkConsent)
        }
        // Po vypnutí přepisů v záloze se dřív uložená data nesmí přepsat prázdnými.
        if (phrases.isNotEmpty() || drive.find(token, tags(DATA)) == null) {
            save(DATA, "$name.json", "application/json", CallBackup.of(call, phrases, summary, tasks).toText()) { dataFolder(token) }
        }
        if (phrases.isNotEmpty()) save("text", "$name.txt", "text/plain", backupText(call, summary, tasks, phrases, zone)) { monthFolder(token, month) }
    }

    private suspend fun dataFolder(token: String): String {
        val tags = mapOf("kind" to "data-folder")
        return drive.find(token, tags)?.id ?: drive.createFolder(token, DATA_FOLDER_NAME, rootFolder(token), tags)
    }

    private suspend fun monthFolder(token: String, month: String): String {
        val tags = mapOf("kind" to "month", "month" to month)
        return drive.find(token, tags)?.id ?: drive.createFolder(token, month, rootFolder(token), tags)
    }

    /** Výběr složky může přijít uprostřed zálohy, složka se ale smí založit jen jednou. */
    private suspend fun rootFolder(token: String): String = folderLock.withLock {
        val tags = mapOf("kind" to "root")
        drive.find(token, tags)?.id ?: drive.createFolder(token, FOLDER_NAME, null, tags).also {
            store.update { it.copy(folder = "") }
        }
    }

    private fun md5(bytes: ByteArray) = MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }

    companion object {
        const val FOLDER_NAME = "Nahrávky hovorů"
        private const val DATA_FOLDER_NAME = "Data pro obnovu"
        const val AUDIO = "audio"
        const val DATA = "data"
        /** Systém dá úloze 10 minut; rozdělaný hovor se musí stihnout dokončit. */
        private const val MAX_RUN_MS = 7 * 60_000L
        private val MONTH = DateTimeFormatter.ofPattern("yyyy-MM")
    }
}
