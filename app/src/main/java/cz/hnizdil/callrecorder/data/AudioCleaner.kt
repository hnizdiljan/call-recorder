package cz.hnizdil.callrecorder.data

import cz.hnizdil.callrecorder.backup.BackupSettingsStore
import cz.hnizdil.callrecorder.settings.AppSettingsStore
import cz.hnizdil.callrecorder.recording.isPlayable
import java.io.File
import java.util.concurrent.TimeUnit

private const val ORIGINAL_DAYS = 30L

/** Maže staré nahrávky, které už mají přepis; přepis, shrnutí a úkoly zůstávají. */
class AudioCleaner(
    private val calls: CallDao,
    private val transcripts: TranscriptDao,
    private val storage: CallStorage,
    private val settings: AppSettingsStore,
    private val backup: BackupSettingsStore,
    private val clock: () -> Long = System::currentTimeMillis,
    private val playable: (File, Int?) -> Boolean = ::isPlayable,
) {
    /** Kolik nahrávek by se hned smazalo, kdyby se uchovávaly jen [days] dnů. */
    suspend fun count(days: Int): Int =
        transcripts.countOldAudio(clock() - TimeUnit.DAYS.toMillis(days.toLong()), backedUpOnly = backup.current().enabled)

    /** Uklidí podle nastavení; bez něj maže jen staré původní nahrávky, které už nejsou potřeba. */
    suspend fun clean() {
        cleanOriginals()
        val days = settings.current().keepAudioDays ?: return
        for (id in old(days)) {
            val call = calls.getById(id) ?: continue
            // Nejdřív databáze: kdyby aplikace skončila uprostřed, zbude soubor navíc, ne odkaz do prázdna.
            if (transcripts.forgetAudio(id) == 1) storage.deleteFiles(call)
        }
    }

    /**
     * Bezztrátová původní nahrávka (asi 2 MB za minutu) slouží jen k přesnějšímu přepisu; po přepisu se maže sama.
     * U hovoru bez přepisu odejde po [ORIGINAL_DAYS] dnech, ale jen když běžnou nahrávku jde přehrát.
     */
    private suspend fun cleanOriginals() {
        for (call in transcripts.findOldOriginals(clock() - TimeUnit.DAYS.toMillis(ORIGINAL_DAYS))) {
            if (!playable(File(call.audioPath), call.durationSec)) continue
            if (transcripts.forgetOriginal(call.id) == 1) File(call.originalPath).delete()
        }
    }

    private suspend fun old(days: Int) =
        transcripts.findOldAudio(clock() - TimeUnit.DAYS.toMillis(days.toLong()), backedUpOnly = backup.current().enabled)
}
