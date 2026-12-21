package cz.hnizdil.callrecorder.backup

import cz.hnizdil.callrecorder.data.BackupDao
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStorage
import cz.hnizdil.callrecorder.data.PrivacyRule
import cz.hnizdil.callrecorder.data.StepStatus
import cz.hnizdil.callrecorder.data.encodeOverviewStrip
import cz.hnizdil.callrecorder.processing.Outcome
import cz.hnizdil.callrecorder.processing.ServiceException
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Co je na Disku a v telefonu ne: celé hovory, nebo jen nahrávky k hovorům, které tu jsou. */
data class Missing(val calls: Int, val recordings: Int) {
    val total get() = calls + recordings
}

/**
 * Obnova hovorů z Google Disku. Doplňuje jen to, co v telefonu chybí, a nic nepřepisuje, takže se dá kdykoli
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
) {
    private class OnDrive(val data: Map<Long, DriveFile>, val audio: Map<Long, DriveFile>) {
        val calls get() = data.keys + audio.keys
    }

    private val lock = Mutex()

    suspend fun check(): Missing = auth.withToken(store.current().account) { token ->
        val there = onDrive(token)
        val here = backups.startTimes().toSet()
        Missing(there.calls.count { it !in here }, withoutAudio(there).size)
    }

    suspend fun start(missing: Missing) {
        store.update { it.copy(restore = RestoreStep.CALLS, restoreLeft = missing.total, restoreProblem = null) }
        scheduler.enqueue(BackupStart.RESTART, store.current().wifiOnly)
    }

    /** Co se už vrátilo, zůstane. */
    suspend fun stop() = store.update { it.copy(restore = null) }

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
                auth.withToken(settings.account) { restore(it, clock() + MAX_RUN_MS) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ServiceException.Temporary) {
                return Outcome.RETRY
            } catch (e: Exception) {
                fail(if (e is ServiceException) e.message!! else "Obnova selhala (${e.javaClass.simpleName})", needsSignIn = e is ServiceException.SignedOut)
            }
            return Outcome.DONE
        }
    }

    /** Pokusy došly. */
    suspend fun giveUp() = fail("Obnova se nedokončila, Google Disk neodpovídá. Spusťte ji znovu.")

    private suspend fun fail(message: String, needsSignIn: Boolean = false) {
        store.update { it.copy(restore = null, restoreProblem = message) }
        // Bez přihlášení nefunguje ani záloha.
        if (needsSignIn) {
            store.update { it.copy(problem = message, needsSignIn = true) }
            notifier.showBackupProblem(message)
        }
    }

    private suspend fun restore(token: String, end: Long) {
        var refused = 0
        /** Soubor, který mezitím zmizel z Disku nebo se stáhl poškozený, nesmí zastavit ostatní. */
        suspend fun attempt(block: suspend () -> Boolean) {
            if (!try { block() } catch (e: ServiceException.Rejected) { false }) refused++
        }
        val there = onDrive(token)
        if (store.current().restore == RestoreStep.CALLS) {
            val missing = (there.calls - backups.startTimes().toSet()).sortedDescending()
            val recordings = withoutAudio(there).size
            missing.forEachIndexed { i, startedAt ->
                if (!goOn(end, missing.size - i + recordings)) return
                attempt { restoreCall(token, startedAt, there); true }
            }
            // Co od teď uživatel smaže, se při pokračování nesmí vrátit.
            store.update { if (it.restore == null) it else it.copy(restore = RestoreStep.AUDIO) }
        }
        val waiting = withoutAudio(there)
        waiting.forEachIndexed { i, call ->
            if (!goOn(end, waiting.size - i)) return
            val file = there.audio.getValue(call.startedAt)
            if (storage.freeSpace() < (file.size ?: 0) + RESERVE) {
                throw ServiceException.Rejected("V telefonu není dost místa, nahrávky se neobnovily všechny")
            }
            attempt { restoreAudio(token, call, file) }
        }
        store.update { it.copy(restore = null, restoreProblem = if (refused > 0) "Něco se z Disku nestáhlo, zkuste obnovu znovu" else null) }
    }

    /** false = uživatel obnovu zastavil, nebo dochází čas úlohy a pokračuje další. */
    private suspend fun goOn(end: Long, left: Int): Boolean {
        val settings = store.current()
        if (settings.restore == null) return false
        if (clock() >= end) {
            scheduler.enqueue(BackupStart.APPEND, settings.wifiOnly)
            return false
        }
        store.update { it.copy(restoreLeft = left) }
        return true
    }

    private suspend fun restoreCall(token: String, startedAt: Long, there: OnDrive) {
        val saved = there.data[startedAt]?.let { CallBackup.parse(drive.readText(token, it.id)) }?.copy(startedAt = startedAt)
            ?: CallBackup.fromFileName(startedAt, (there.audio[startedAt] ?: there.data[startedAt])?.name.orEmpty())
        // Kontakt mohl být mezitím označený za soukromý.
        backups.insertRestored(saved.call(localOnly = ruleFor(saved.number, saved.name) != null), saved)
    }

    /** false = stažený soubor neodpovídá tomu na Disku. */
    private suspend fun restoreAudio(token: String, call: CallEntity, file: DriveFile): Boolean {
        val target = storage.restoredFile(call.startedAt, EXTENSIONS[file.mimeType] ?: "m4a")
        val part = File(target.path + ".part")
        try {
            // Stažený soubor mohl zůstat z pokusu, který systém zastavil těsně před zápisem.
            if (!target.exists() || file.md5Checksum != md5(target)) {
                drive.download(token, file.id, part)
                if (file.md5Checksum != null && file.md5Checksum != md5(part)) return false
                if (!part.renameTo(target)) return false
            }
            val durationSec = seconds(target)
            if (backups.setAudio(call.id, target.path, durationSec) == 0) {
                target.delete()
            } else if (call.durationSec == null && durationSec != null && durationSec > 0 && call.transcriptStatus == StepStatus.DONE) {
                val segments = backups.segments(call.id)
                if (segments.isNotEmpty()) backups.setStrip(call.id, encodeOverviewStrip(segments, durationSec * 1000L))
            }
            return true
        } finally {
            part.delete()
        }
    }

    private suspend fun onDrive(token: String): OnDrive {
        // Ze dvou kopií platí starší, tu záloha aktualizuje.
        suspend fun files(kind: String) = drive.list(token, kind).reversed()
            .mapNotNull { file -> file.appProperties["call"]?.toLongOrNull()?.let { it to file } }.toMap()
        return OnDrive(files(BackupProcessor.DATA), files(BackupProcessor.AUDIO))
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
        /** Kolik místa má v telefonu zbýt na nové hovory. */
        const val RESERVE = 300L * 1024 * 1024
        val EXTENSIONS = mapOf("audio/mp4" to "m4a", "audio/flac" to "flac", "audio/wav" to "wav")
    }
}
