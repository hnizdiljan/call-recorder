package cz.hnizdil.callrecorder.backup

import cz.hnizdil.callrecorder.data.BackupDao
import cz.hnizdil.callrecorder.data.CallDao
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.StepStatus
import cz.hnizdil.callrecorder.data.SummaryDao
import cz.hnizdil.callrecorder.data.TranscriptDao
import cz.hnizdil.callrecorder.data.audioMimeType
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.processing.Outcome
import cz.hnizdil.callrecorder.processing.ServiceException
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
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
            runCatching { report(tr("Zálohu se nepodařilo spustit ({0})", e.javaClass.simpleName)) }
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
            throw ServiceException.Rejected(tr("Pro změnu cíle nejprve odpojte původní účet"))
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
            !target.isFolder -> throw ServiceException.Rejected(tr("Vyberte složku, ne soubor"))
            "kind" in target.appProperties -> throw ServiceException.Rejected(tr("Tohle je složka samotné zálohy, vyberte jinou"))
            !target.capabilities.canAddChildren -> throw ServiceException.Rejected(tr("Do složky {0} nemáte právo ukládat", target.name))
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

    /** Stav jedné dávky zálohy, svázaný s účtem a úložištěm; při jejich změně se celý vynuluje. */
    private inner class BatchState {
        private var boundTo: Pair<Boolean, String>? = null
        private var token: String? = null
        var rootFolderId: String? = null
        var dataFolderId: String? = null
        val monthFolderIds = HashMap<String, String>()
        var prefetched = false
        var anyDone = false
        /** V tomto průchodu už se problém ukázal; různé potíže více hovorů by se jinak střídaly. */
        var reported = false
        val remoteFiles = HashMap<String, MutableMap<Long, DriveFile>>()
        var lastBackupSavedAt = 0L
        var pendingBackupAt: Long? = null
        var callsSinceSave = 0

        fun bind(settings: BackupSettings) {
            val target = settings.oneDrive to settings.account
            if (boundTo == target) return
            boundTo = target
            token = null
            rootFolderId = null
            dataFolderId = null
            monthFolderIds.clear()
            prefetched = false
            remoteFiles.clear()
        }

        /** Vypršelý token jednou obnoví; celé [block] jde bezpečně opakovat. */
        suspend fun <T> withToken(settings: BackupSettings, block: suspend (String) -> T): T {
            bind(settings)
            val access = if (settings.oneDrive) requireNotNull(microsoft) else auth
            val current = token ?: (access.token(settings.account) ?: throw ServiceException.SignedOut()).also { token = it }
            return try {
                block(current)
            } catch (e: ServiceException.SignedOut) {
                access.clear(current)
                token = null
                val fresh = access.token(settings.account) ?: throw e
                token = fresh
                block(fresh)
            }
        }

        suspend fun prefetch(settings: BackupSettings) = withToken(settings) { tok ->
            coroutineScope {
                val audio = async { drive.list(tok, AUDIO) }
                val data = async { drive.list(tok, DATA) }
                val text = async { drive.list(tok, TEXT) }
                fun index(list: List<DriveFile>): MutableMap<Long, DriveFile> =
                    list.reversed().mapNotNull { f -> f.appProperties["call"]?.toLongOrNull()?.let { it to f } }.toMap(HashMap())
                remoteFiles[AUDIO] = index(audio.await())
                remoteFiles[DATA] = index(data.await())
                remoteFiles[TEXT] = index(text.await())
                prefetched = true
            }
        }

        fun findCached(kind: String, startedAt: Long): DriveFile? = remoteFiles[kind]?.get(startedAt)

        fun remember(kind: String, startedAt: Long, file: DriveFile) {
            if (prefetched) remoteFiles.getOrPut(kind) { HashMap() }[startedAt] = file
        }
    }

    private suspend fun flushLastBackup(batch: BatchState, force: Boolean = false) {
        val pending = batch.pendingBackupAt ?: return
        if (!force && batch.callsSinceSave < LAST_BACKUP_EVERY_CALLS && pending - batch.lastBackupSavedAt < LAST_BACKUP_THROTTLE_MS) return
        batch.pendingBackupAt = null
        batch.lastBackupSavedAt = pending
        batch.callsSinceSave = 0
        store.update { it.copy(lastBackupAt = pending) }
    }

    private suspend fun processQueue(): Outcome {
        val end = clock() + MAX_RUN_MS
        val tried = mutableSetOf<Long>()
        val batch = BatchState()
        try {
            while (true) {
                val settings = store.current()
                if (!settings.enabled) {
                    backups.clearQueue()
                    return Outcome.DONE
                }
                batch.bind(settings)
                val queued = backups.findCallIds(StepStatus.QUEUED)
                if (queued.isEmpty()) {
                    // Až celý průchod bez potíží; hovor, který zálohovat nejde, by jinak upozornil po každém dalším.
                    if (batch.anyDone && !batch.reported) clearProblem()
                    return Outcome.DONE
                }
                if (!settings.oneDrive && !batch.prefetched && queued.size > PREFETCH_THRESHOLD) {
                    try {
                        batch.prefetch(settings)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: ServiceException.Temporary) {
                        return Outcome.RETRY
                    } catch (e: ServiceException.SignedOut) {
                        backups.failQueue(e.message!!)
                        report(e.message!!, needsSignIn = true)
                        return Outcome.DONE
                    } catch (_: Exception) {
                        // Při chybě přednačtení pokračujeme po jednom hovoru, aby se chyba zapsala ke konkrétnímu hovoru.
                    }
                }
                val call = queued.firstNotNullOfOrNull { calls.getById(it) } ?: return Outcome.DONE
                if (clock() >= end) {
                    scheduler.enqueue(BackupStart.APPEND, settings.wifiOnly)
                    return Outcome.DONE
                }
                tried += call.id
                if (!backUp(call, settings, batch)) return Outcome.RETRY
                // Když Disk zase funguje, zaslouží si další pokus i dřívější neúspěchy; v jednom průchodu jen jeden.
                val failed = backups.findCallIds(StepStatus.FAILED)
                if (call.id !in failed) failed.filter { it !in tried }.forEach { backups.queue(it) }
            }
        } finally {
            withContext(NonCancellable) { flushLastBackup(batch, force = true) }
        }
    }

    /** Pokusy došly: co zbylo ve frontě, se nezálohovalo. */
    suspend fun giveUp() {
        if (!store.current().enabled) return
        val message = backups.findCallIds(StepStatus.QUEUED).firstNotNullOfOrNull { calls.getById(it)?.backupError } ?: tr("{0} neodpovídá", store.current().service)
        backups.failQueue(message)
        report(message)
    }

    /** Vrací false, když má smysl počkat a zkusit to později. Stav se zapíše, jen když hovor mezitím nikdo nezařadil znovu. */
    private suspend fun backUp(call: CallEntity, settings: BackupSettings, batch: BatchState): Boolean {
        if (backups.markRunning(call.id) == 0) return true
        // Bez cesty nahrávku uklidil uživatel, jinak zmizela.
        val audio = call.audioPath?.let(::File)
        if (audio == null && !settings.includeText) {
            backups.finish(call.id, StepStatus.NONE, null)
            return true
        }
        if (audio?.exists() == false) {
            backups.finish(call.id, StepStatus.FAILED, tr("Nahrávka chybí"))
            return true
        }
        try {
            suspend fun checkConsent() {
                val current = store.current()
                if (!current.enabled || current.account != settings.account || current.oneDrive != settings.oneDrive ||
                    calls.getById(call.id)?.localOnly != false
                ) throw UploadStopped()
                if (current.includeText != settings.includeText || current.wifiOnly != settings.wifiOnly) {
                    throw ServiceException.Temporary(tr("Změnilo se nastavení zálohy"))
                }
            }
            batch.withToken(settings) {
                checkConsent()
                upload(it, call, audio, settings, batch, ::checkConsent)
            }
            checkConsent()
            backups.finish(call.id, StepStatus.DONE, null)
            batch.anyDone = true
            batch.pendingBackupAt = clock()
            batch.callsSinceSave++
            flushLastBackup(batch)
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
            batch.reported = true
            report(e.message!!, needsSignIn = true)
        } catch (e: Exception) {
            val message = if (e is ServiceException) e.message!! else tr("Záloha selhala ({0})", e.javaClass.simpleName)
            backups.finish(call.id, StepStatus.FAILED, message)
            if (!batch.reported) report(message)
            batch.reported = true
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
        token: String, call: CallEntity, audio: File?, settings: BackupSettings, batch: BatchState, checkConsent: suspend () -> Unit,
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
        suspend fun findFile(kind: String): DriveFile? =
            if (batch.prefetched) batch.findCached(kind, call.startedAt) else drive.find(token, tags(kind))
        suspend fun save(kind: String, fileName: String, mime: String, text: String, folder: suspend () -> String) {
            val bytes = text.toByteArray()
            val hash = md5(bytes)
            val body = bytes.toRequestBody("$mime; charset=utf-8".toMediaType())
            val old = findFile(kind)
            if (old == null) {
                val id = drive.create(token, fileName, mime, folder(), tags(kind), body, checkConsent)
                batch.remember(kind, call.startedAt, DriveFile(id, bytes.size.toLong(), hash))
            } else if (old.md5Checksum != hash) {
                drive.replaceContent(token, old.id, body, checkConsent)
                batch.remember(kind, call.startedAt, old.copy(size = bytes.size.toLong(), md5Checksum = hash))
            }
        }
        if (audio != null) {
            val content = audio.asRequestBody(audioMimeType(audio).toMediaType())
            val found = findFile(AUDIO)
            if (found == null) {
                val id = drive.create(token, "$name.${audio.extension}", audioMimeType(audio), monthFolder(token, month, batch), tags(AUDIO), content, checkConsent)
                batch.remember(AUDIO, call.startedAt, DriveFile(id, audio.length()))
            } else if (found.size != audio.length()) {
                drive.replaceContent(token, found.id, content, checkConsent)
                batch.remember(AUDIO, call.startedAt, found.copy(size = audio.length()))
            }
        }
        // Po vypnutí přepisů v záloze se dřív uložená data nesmí přepsat prázdnými.
        if (phrases.isNotEmpty() || findFile(DATA) == null) {
            save(DATA, "$name.json", "application/json", CallBackup.of(call, phrases, summary, tasks).toText()) { dataFolder(token, batch) }
        }
        if (phrases.isNotEmpty()) save(TEXT, "$name.txt", "text/plain", backupText(call, summary, tasks, phrases, zone)) { monthFolder(token, month, batch) }
    }

    private suspend fun dataFolder(token: String, batch: BatchState? = null): String {
        batch?.dataFolderId?.let { return it }
        val tags = mapOf("kind" to "data-folder")
        return (drive.find(token, tags)?.id ?: drive.createFolder(token, DATA_FOLDER_NAME, rootFolder(token, batch), tags))
            .also { batch?.dataFolderId = it }
    }

    private suspend fun monthFolder(token: String, month: String, batch: BatchState? = null): String {
        batch?.monthFolderIds?.get(month)?.let { return it }
        // Kdo zálohuje od starší verze, tomu se jméno složky zjistí teď.
        if (store.current().ownFolder.isEmpty()) rootFolder(token, batch)
        val tags = mapOf("kind" to "month", "month" to month)
        return (drive.find(token, tags)?.id ?: drive.createFolder(token, month, rootFolder(token, batch), tags))
            .also { batch?.monthFolderIds?.put(month, it) }
    }

    /** Výběr složky může přijít uprostřed zálohy, složka se ale smí založit jen jednou. */
    private suspend fun rootFolder(token: String, batch: BatchState? = null): String {
        batch?.rootFolderId?.let { return it }
        return folderLock.withLock {
            batch?.rootFolderId?.let { return@withLock it }
            val tags = mapOf("kind" to "root")
            val found = drive.find(token, tags)
            if (found != null && found.name.isNotEmpty() && found.name != store.current().ownFolder) store.update { it.copy(ownFolder = found.name) }
            (found?.id ?: FOLDER_NAME.let { name ->
                drive.createFolder(token, name, null, tags).also { store.update { s -> s.copy(folder = "", ownFolder = name) } }
            }).also { batch?.rootFolderId = it }
        }
    }

    private fun md5(bytes: ByteArray) = MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }

    companion object {
        val FOLDER_NAME: String get() = tr("Nahrávky hovorů")
        private val DATA_FOLDER_NAME get() = tr("Data pro obnovu")
        const val AUDIO = "audio"
        const val DATA = "data"
        const val TEXT = "text"
        /** Nad tento počet hovorů ve frontě se seznam na Disku načte hromadně přes list(). */
        const val PREFETCH_THRESHOLD = 5
        private const val LAST_BACKUP_THROTTLE_MS = 5_000L
        private const val LAST_BACKUP_EVERY_CALLS = 20
        /** Systém dá úloze 10 minut; rozdělaný hovor se musí stihnout dokončit. */
        private const val MAX_RUN_MS = 7 * 60_000L
        private val MONTH = DateTimeFormatter.ofPattern("yyyy-MM")
    }
}
