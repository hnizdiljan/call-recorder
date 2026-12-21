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
}

/** Co s úlohou, která už čeká nebo běží: zařadit se za ni, nahradit ji, nebo ji nechat být. */
enum class BackupStart { APPEND, RESTART, KEEP }

fun interface BackupNotifier {
    /** Záloha nefunguje a uživatel s tím musí něco udělat; null = už zase funguje. */
    fun showBackupProblem(message: String?)
}

/**
 * Záloha hovorů na Google Disk. Frontu tvoří stavy hovorů v databázi a prochází ji jediná úloha, hovor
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

    /** Po přihlášení uloží účet, zapne zálohu a zařadí všechno, co na Disku ještě není. */
    suspend fun connect(token: String) = withContext(NonCancellable) {
        val account = drive.email(token)
        clearProblem()
        store.update { it.copy(enabled = true, account = account) }
        requestMissing()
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
        notifier.showBackupProblem(null)
        store.update { BackupSettings(wifiOnly = it.wifiOnly, includeText = it.includeText) }
        backups.forgetAll()
    }

    /** Vypnutí na Disku nic nemaže; po zapnutí se doplní, co mezitím přibylo. */
    suspend fun setEnabled(enabled: Boolean) = withContext(NonCancellable) {
        store.update { it.copy(enabled = enabled) }
        if (enabled) requestMissing() else notifier.showBackupProblem(null)
    }

    suspend fun setIncludeText(include: Boolean) = withContext(NonCancellable) {
        store.update { it.copy(includeText = include) }
        if (include) requestAll()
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

    /** Stav jedné dávky zálohy: svázaný s konkrétním účtem (při změně účtu se celý vynuluje). */
    private inner class BatchState {
        private var boundAccount: String? = null
        private var token: String? = null
        var rootFolderId: String? = null
        var dataFolderId: String? = null
        val monthFolderIds = HashMap<String, String>()
        var prefetched = false
        val remoteFiles = HashMap<String, MutableMap<Long, DriveFile>>()
        var lastBackupSavedAt = 0L
        var pendingBackupAt: Long? = null
        var callsSinceSave = 0

        fun ensureAccount(account: String) {
            if (boundAccount == account) return
            boundAccount = account
            token = null
            rootFolderId = null
            dataFolderId = null
            monthFolderIds.clear()
            prefetched = false
            remoteFiles.clear()
        }

        suspend fun <T> withToken(account: String, block: suspend (String) -> T): T {
            ensureAccount(account)
            val current = token ?: (auth.token(account) ?: throw ServiceException.SignedOut()).also { token = it }
            return try {
                block(current)
            } catch (e: ServiceException.SignedOut) {
                auth.clear(current)
                token = null
                val fresh = auth.token(account) ?: throw e
                token = fresh
                block(fresh)
            }
        }

        suspend fun prefetch(account: String) = withToken(account) { tok ->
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
                batch.ensureAccount(settings.account)
                val queued = backups.findCallIds(StepStatus.QUEUED)
                if (queued.isEmpty()) return Outcome.DONE
                if (!batch.prefetched && queued.size > PREFETCH_THRESHOLD) {
                    try {
                        batch.prefetch(settings.account)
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
        val message = backups.findCallIds(StepStatus.QUEUED).firstNotNullOfOrNull { calls.getById(it)?.backupError } ?: "Google Disk neodpovídá"
        backups.failQueue(message)
        report(message)
    }

    /** Vrací false, když má smysl počkat a zkusit to později. Stav se zapíše, jen když hovor mezitím nikdo nezařadil znovu. */
    private suspend fun backUp(call: CallEntity, settings: BackupSettings, batch: BatchState): Boolean {
        if (backups.markRunning(call.id) == 0) return true
        // Bez cesty nahrávku uklidil uživatel, jinak zmizela.
        val audio = call.audioPath?.let(::File)
        if (audio?.exists() == false) {
            backups.finish(call.id, StepStatus.FAILED, "Nahrávka chybí")
            return true
        }
        try {
            batch.withToken(settings.account) { upload(it, call, audio, settings, batch) }
            backups.finish(call.id, StepStatus.DONE, null)
            clearProblem()
            batch.pendingBackupAt = clock()
            batch.callsSinceSave++
            flushLastBackup(batch)
        } catch (e: CancellationException) {
            throw e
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

    private suspend fun upload(token: String, call: CallEntity, audio: File?, settings: BackupSettings, batch: BatchState) {
        val zone = zone()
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
                val id = drive.create(token, fileName, mime, folder(), tags(kind), body)
                batch.remember(kind, call.startedAt, DriveFile(id, bytes.size.toLong(), hash))
            } else if (old.md5Checksum != hash) {
                drive.replaceContent(token, old.id, body)
                batch.remember(kind, call.startedAt, old.copy(size = bytes.size.toLong(), md5Checksum = hash))
            }
        }
        if (audio != null) {
            val content = audio.asRequestBody(audioMimeType(audio).toMediaType())
            val found = findFile(AUDIO)
            if (found == null) {
                val id = drive.create(token, "$name.${audio.extension}", audioMimeType(audio), monthFolder(token, month, batch), tags(AUDIO), content)
                batch.remember(AUDIO, call.startedAt, DriveFile(id, audio.length()))
            } else if (found.size != audio.length()) {
                drive.replaceContent(token, found.id, content)
                batch.remember(AUDIO, call.startedAt, found.copy(size = audio.length()))
            }
        }
        val phrases = if (settings.includeText) transcripts.getPhrases(call.id) else emptyList()
        val summary = if (phrases.isEmpty()) null else summaries.observeSummary(call.id).first()
        val tasks = if (phrases.isEmpty()) emptyList() else summaries.observeTasks(call.id).first()
        // Po vypnutí přepisů v záloze se dřív uložená data nesmí přepsat prázdnými.
        if (settings.includeText || findFile(DATA) == null) {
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
            (drive.find(token, tags)?.id ?: drive.createFolder(token, FOLDER_NAME, null, tags).also {
                store.update { s -> s.copy(folder = "") }
            }).also { batch?.rootFolderId = it }
        }
    }

    private fun md5(bytes: ByteArray) = MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }

    companion object {
        const val FOLDER_NAME = "Nahrávky hovorů"
        private const val DATA_FOLDER_NAME = "Data pro obnovu"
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
