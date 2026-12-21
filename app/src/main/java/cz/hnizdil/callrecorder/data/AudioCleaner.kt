package cz.hnizdil.callrecorder.data

import cz.hnizdil.callrecorder.backup.BackupSettingsStore
import cz.hnizdil.callrecorder.settings.AppSettingsStore
import java.util.concurrent.TimeUnit

/** Maže staré nahrávky, které už mají přepis; přepis, shrnutí a úkoly zůstávají. */
class AudioCleaner(
    private val calls: CallDao,
    private val transcripts: TranscriptDao,
    private val storage: CallStorage,
    private val settings: AppSettingsStore,
    private val backup: BackupSettingsStore,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** Kolik nahrávek by se hned smazalo, kdyby se uchovávaly jen [days] dnů. */
    suspend fun count(days: Int): Int =
        transcripts.countOldAudio(clock() - TimeUnit.DAYS.toMillis(days.toLong()), backedUpOnly = backup.current().enabled)

    /** Uklidí podle nastavení; bez něj nic nemaže. */
    suspend fun clean() {
        val days = settings.current().keepAudioDays ?: return
        for (id in old(days)) {
            val call = calls.getById(id) ?: continue
            // Nejdřív databáze: kdyby aplikace skončila uprostřed, zbude soubor navíc, ne odkaz do prázdna.
            if (transcripts.forgetAudio(id) == 1) storage.deleteFiles(call)
        }
    }

    private suspend fun old(days: Int) =
        transcripts.findOldAudio(clock() - TimeUnit.DAYS.toMillis(days.toLong()), backedUpOnly = backup.current().enabled)
}
