package cz.hnizdil.callrecorder.backup

import cz.hnizdil.callrecorder.data.BackupDao
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStorage
import cz.hnizdil.callrecorder.data.PrivacyRule
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.processing.Outcome
import cz.hnizdil.callrecorder.processing.ServiceException
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock

/** Co je na Disku a v telefonu ne: celé hovory, nebo jen nahrávky k hovorům, které tu jsou. */
data class Missing(val calls: Int, val recordings: Int) {
    val total get() = calls + recordings
}

/**
 * Obnova hovorů ze zálohy. Doplňuje jen to, co v telefonu chybí, a nic nepřepisuje, takže se dá kdykoli
 * přerušit a pustit znovu. Hovor se pozná podle začátku, stejně jako při zálohování.
 */
class RestoreProcessor(
    private val backups: BackupDao,
    private val storage: CallStorage,
    private val store: BackupSettingsStore,
    private val auth: DriveAuth,
    private val drive: DriveClient,
    private val scheduler: BackupScheduler,
    private val notifier: BackupNotifier,
    private val ruleFor: suspend (number: String?, name: String?) -> PrivacyRule?,
    /** Starší nahrávky by se po stažení hned zase uklidily. */
    private val keepAudioDays: suspend () -> Int?,
    private val seconds: (File) -> Int?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val microsoft: MicrosoftAuth? = null,
    private val freeSpace: () -> Long = storage::freeSpace,
) {
    private class OnDrive(val data: Map<Long, DriveFile>, val audio: Map<Long, DriveFile>) {
        val calls get() = data.keys + audio.keys
    }

    private val lock = Mutex()

    private suspend fun <T> withSource(settings: BackupSettings, block: suspend (RestoreSource, String) -> T): T {
        if (!settings.oneDrive) return auth.withToken(settings.account) { block(drive, it) }
        val ms = requireNotNull(microsoft)
        return ms.withToken(settings.account) { block(ms.drive, it) }
    }

    suspend fun awaitStopped() = lock.withLock { Unit }

    suspend fun check(): Missing = withSource(store.current()) { source, token ->
        val there = onDrive(source, token)
        val here = backups.startTimes().toSet()
        Missing(there.calls.count { it !in here }, withoutAudio(there).size)
    }

    suspend fun start(missing: Missing) {
        store.update { it.copy(restore = RestoreStep.CALLS, restoreLeft = missing.total, restoreProblem = null) }
        scheduler.enqueue(BackupStart.RESTART, store.current().wifiOnly)
    }

    /** Co se už vrátilo, zůstane. */
    suspend fun stop() {
        store.update { it.copy(restore = null) }
        scheduler.cancel()
    }

    /** Uživatel změnil, jestli se smí stahovat i přes mobilní data. */
    suspend fun networkChanged() {
        val settings = store.current()
        if (settings.restore != null) scheduler.enqueue(BackupStart.RESTART, settings.wifiOnly)
    }

    /** Naváže na obnovu, které se ztratila naplánovaná úloha. */
    suspend fun recover() {
        val settings = store.current()
        if (settings.restore != null) scheduler.enqueue(BackupStart.KEEP, settings.wifiOnly)
    }

    /** RETRY = výpadek, má smysl počkat. */
    suspend fun run(): Outcome {
        lock.withLock {
            val settings = store.current()
            if (settings.restore == null) return Outcome.DONE
            try {
                withSource(settings) { source, token -> restore(source, token, clock() + MAX_RUN_MS) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ServiceException.Temporary) {
                return Outcome.RETRY
            } catch (e: Exception) {
                fail(if (e is ServiceException) e.message!! else tr("Obnova selhala ({0})", e.javaClass.simpleName), needsSignIn = e is ServiceException.SignedOut)
            }
            return Outcome.DONE
        }
    }

    /** Pokusy došly. */
    suspend fun giveUp() {
        val settings = store.current()
        if (settings.restore != null) fail(tr("Obnova se nedokončila, {0} neodpovídá. Spusťte ji znovu.", settings.service))
    }

    private suspend fun fail(message: String, needsSignIn: Boolean = false) {
        store.update { it.copy(restore = null, restoreProblem = message) }
        // Bez přihlášení nefunguje ani záloha.
        if (needsSignIn) {
            store.update { it.copy(problem = message, needsSignIn = true) }
            notifier.showBackupProblem(message)
        }
    }

    /** Omezí frekvenci zápisů `restoreLeft` do DataStore a zaručí přísně klesající hodnotu pod zámkem. */
    private inner class ProgressThrottle(initialLeft: Int) {
        private val gate = Mutex()
        private var left = initialLeft
        private var lastAt = 0L
        private var sinceUpdate = 0

        suspend fun itemDone() = gate.withLock {
            left = (left - 1).coerceAtLeast(0)
            val now = clock()
            sinceUpdate++
            if (left > 0 && sinceUpdate < PROGRESS_EVERY_ITEMS && now - lastAt < PROGRESS_INTERVAL_MS) return@withLock
            lastAt = now
            sinceUpdate = 0
            store.update { it.copy(restoreLeft = left) }
        }

        suspend fun flush() = gate.withLock {
            lastAt = clock()
            sinceUpdate = 0
            store.update { it.copy(restoreLeft = left) }
        }
    }

    private suspend fun restore(source: RestoreSource, token: String, end: Long) {
        val refused = AtomicInteger(0)
        /** Soubor, který mezitím zmizel z Disku nebo se stáhl poškozený, nesmí zastavit ostatní. */
        suspend fun attempt(block: suspend () -> Boolean) {
            if (!try { block() } catch (e: ServiceException.Rejected) { false }) refused.incrementAndGet()
        }
        val there = onDrive(source, token)
        if (store.current().restore == RestoreStep.CALLS) {
            val missing = (there.calls - backups.startTimes().toSet()).sortedDescending()
            val recordings = withoutAudio(there).size
            val progress = ProgressThrottle(missing.size + recordings)
            val done = runBounded(missing, end, progress) { startedAt ->
                attempt { restoreCall(source, token, startedAt, there); true }
            }
            if (!done) return
            // Co od teď uživatel smaže, se při pokračování nesmí vrátit.
            store.update { if (it.restore == null) it else it.copy(restore = RestoreStep.AUDIO, restoreLeft = recordings) }
        }
        val waiting = withoutAudio(there)
        val audioProgress = ProgressThrottle(waiting.size)
        val spaceLock = Mutex()
        var reservedBytes = 0L
        val done = runBounded(
            items = waiting,
            end = end,
            progress = audioProgress,
            reserve = { call ->
                val size = there.audio.getValue(call.startedAt).size ?: 0L
                spaceLock.withLock {
                    if (freeSpace() - reservedBytes < size + RESERVE) {
                        throw ServiceException.Rejected(tr("V telefonu není dost místa, nahrávky se neobnovily všechny"))
                    }
                    reservedBytes += size
                }
                size
            },
            release = { size ->
                spaceLock.withLock { reservedBytes = (reservedBytes - size).coerceAtLeast(0L) }
            },
        ) { call ->
            val file = there.audio.getValue(call.startedAt)
            attempt { restoreAudio(source, token, call, file) }
        }
        if (!done) return
        store.update {
            it.copy(
                restore = null,
                restoreLeft = 0,
                restoreProblem = when {
                    refused.get() == 0 -> null
                    source is OneDrive -> tr("Část zálohy na OneDrivu chybí nebo je poškozená. Dokončete zálohu a opakujte obnovu.")
                    else -> tr("Něco se z Disku nestáhlo, zkuste obnovu znovu")
                },
            )
        }
    }

    /**
     * Stahuje nejvýš [MAX_PARALLEL_DOWNLOADS] položek najednou, hlídá zastavení uživatelem,
     * časový rozpočet úlohy i souhrnnou rezervaci volného místa na disku.
     * Vrací false, když se obnova zastavila nebo odložila do další úlohy.
     */
    private suspend fun <T> runBounded(
        items: List<T>,
        end: Long,
        progress: ProgressThrottle,
        reserve: suspend (T) -> Long = { 0L },
        release: suspend (Long) -> Unit = {},
        block: suspend (T) -> Unit,
    ): Boolean {
        val semaphore = Semaphore(MAX_PARALLEL_DOWNLOADS)
        val stopped = AtomicBoolean(false)
        val timedOut = AtomicBoolean(false)
        coroutineScope {
            for (item in items) {
                if (stopped.get()) break
                if (store.current().restore == null) { stopped.set(true); break }
                if (clock() >= end) { timedOut.set(true); stopped.set(true); break }
                semaphore.acquire()
                if (stopped.get() || store.current().restore == null) {
                    stopped.set(true)
                    semaphore.release()
                    break
                }
                if (clock() >= end) {
                    timedOut.set(true)
                    stopped.set(true)
                    semaphore.release()
                    break
                }
                val reserved = try {
                    reserve(item)
                } catch (t: Throwable) {
                    semaphore.release()
                    throw t
                }
                launch {
                    try {
                        block(item)
                        progress.itemDone()
                    } finally {
                        try { release(reserved) } finally { semaphore.release() }
                    }
                }
            }
        }
        if (timedOut.get()) {
            progress.flush()
            val settings = store.current()
            if (settings.restore != null) scheduler.enqueue(BackupStart.APPEND, settings.wifiOnly)
            return false
        }
        return !stopped.get()
    }

    private suspend fun restoreCall(source: RestoreSource, token: String, startedAt: Long, there: OnDrive) {
        val parsed = there.data[startedAt]?.let { CallBackup.parse(source.readText(token, it.id)) }
        // Samotný zvuk na OneDrivu může pocházet z přerušené zálohy. Bez JSON bychom
        // ztratili kontakt a další pokus by přeskočil přepis i úkoly.
        if (source is OneDrive && parsed?.startedAt != startedAt) {
            throw ServiceException.Rejected(tr("Neúplná záloha hovoru na OneDrivu"))
        }
        val saved = parsed?.copy(startedAt = startedAt)
            ?: CallBackup.fromFileName(startedAt, (there.audio[startedAt] ?: there.data[startedAt])?.name.orEmpty())
        // Kontakt mohl být mezitím označený za soukromý.
        val people = listOf(saved.number to saved.name) + saved.alsoCalled.filter { it.isNotEmpty() }.map { it to it }
        backups.insertRestored(saved.call(localOnly = people.any { (number, name) -> ruleFor(number, name) != null }), saved)
    }

    /** false = stažený soubor neodpovídá tomu na Disku. */
    private suspend fun restoreAudio(source: RestoreSource, token: String, call: CallEntity, file: DriveFile): Boolean {
        val target = storage.restoredFile(call.startedAt, EXTENSIONS[file.mimeType] ?: "m4a")
        val part = File(target.path + ".part")
        try {
            // Stažený soubor mohl zůstat z pokusu, který systém zastavil těsně před zápisem.
            if (!target.exists() || file.md5Checksum == null || file.md5Checksum != md5(target)) {
                val downloadedMd5 = source.download(token, file.id, part)
                if (file.size != null && part.length() != file.size) return false
                if (file.md5Checksum != null && file.md5Checksum != downloadedMd5) return false
                if (!part.renameTo(target)) return false
            }
            if (backups.setAudio(call.id, target.path, seconds(target)) == 0) target.delete()
            return true
        } finally {
            part.delete()
        }
    }

    private suspend fun onDrive(source: RestoreSource, token: String): OnDrive {
        // Ze dvou kopií platí starší, tu záloha aktualizuje.
        val inventory = source.inventory(token)
        fun files(entries: List<DriveFile>) = entries.reversed()
            .mapNotNull { file -> file.appProperties["call"]?.toLongOrNull()?.let { it to file } }.toMap()
        return OnDrive(files(inventory.data), files(inventory.audio))
    }

    private suspend fun withoutAudio(there: OnDrive): List<CallEntity> {
        val since = keepAudioDays()?.let { clock() - TimeUnit.DAYS.toMillis(it.toLong()) } ?: 0
        return backups.findWithoutAudio(since).filter { it.startedAt in there.audio }
    }

    private fun md5(file: File): String {
        val digest = MessageDigest.getInstance("MD5")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val MAX_RUN_MS = 7 * 60_000L
        const val MAX_PARALLEL_DOWNLOADS = 3
        const val PROGRESS_EVERY_ITEMS = 10
        const val PROGRESS_INTERVAL_MS = 1_000L
        /** Kolik místa má v telefonu zbýt na nové hovory. */
        const val RESERVE = 300L * 1024 * 1024
        val EXTENSIONS = mapOf("audio/mp4" to "m4a", "audio/flac" to "flac", "audio/wav" to "wav")
    }
}
