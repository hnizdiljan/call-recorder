package cz.hnizdil.callrecorder.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import cz.hnizdil.callrecorder.settings.SummaryService
import cz.hnizdil.callrecorder.settings.TranscriptService
import kotlinx.coroutines.flow.Flow

/** Přepisy a jejich stav. Stav se mění cíleně po sloupcích, aby nepřepsal jiné změny hovoru. */
@Dao
interface TranscriptDao {
    @Query("SELECT * FROM phrases WHERE callId = :callId ORDER BY startMs, id")
    fun observePhrases(callId: Long): Flow<List<PhraseEntity>>

    @Query("SELECT * FROM phrases WHERE callId = :callId ORDER BY startMs, id")
    suspend fun getPhrases(callId: Long): List<PhraseEntity>

    @Query("SELECT startMs, durationMs, isMe FROM phrases WHERE callId = :callId ORDER BY startMs, id")
    fun observeSegments(callId: Long): Flow<List<SpeechSegment>>

    /** Hovory s větou, která odpovídá dotazu z [ftsQuery]. */
    @Query("SELECT DISTINCT phrases.callId FROM phrases JOIN phrases_fts ON phrases.id = phrases_fts.rowid WHERE phrases_fts MATCH :query")
    suspend fun searchCalls(query: String): List<Long>

    @Query("UPDATE calls SET summaryStatus = :status, summaryError = NULL WHERE id = :callId")
    suspend fun setSummaryStatus(callId: Long, status: StepStatus)

    /** Vrací 0, když hovor mezitím někdo smazal. */
    @Query("UPDATE calls SET transcriptStatus = :status, transcriptError = :error WHERE id = :callId")
    suspend fun setStatus(callId: Long, status: StepStatus, error: String?): Int

    /** Souhlas s odesláním textu soukromého hovoru jen službě [to]; zvuk se jím nepovoluje. */
    @Query("UPDATE calls SET sendApproved = 1, textTo = :to WHERE id = :callId AND localOnly")
    suspend fun approveText(callId: Long, to: SummaryService)

    /** Souhlas s odesláním zvuku soukromého hovoru jen službě [to]. */
    @Query("UPDATE calls SET audioTo = :to WHERE id = :callId AND localOnly")
    suspend fun approveAudio(callId: Long, to: TranscriptService)

    /**
     * Zařadí hovor, který ještě přepis neměl; vrací 0, když už ho někdo zařadil.
     * Hovor, který nesmí z telefonu, jen když [inPhone] – přepis v telefonu ho nikam neposílá.
     */
    @Query("UPDATE calls SET transcriptStatus = 'QUEUED' WHERE id = :callId AND transcriptStatus = 'NONE' AND (:inPhone OR NOT localOnly)")
    suspend fun claimForAuto(callId: Long, inPhone: Boolean = false): Int

    @Query("SELECT id FROM calls WHERE transcriptStatus IN (:status)")
    suspend fun findCallIds(vararg status: StepStatus): List<Long>

    /** Hovory bez přepisu; [inPhone] = přepisuje se v telefonu, takže smějí i ty, které telefon nesmí opustit. */
    @Query(
        "SELECT id FROM calls WHERE transcriptStatus IN ('NONE', 'FAILED') AND status = 'RECORDED' " +
            "AND audioPath IS NOT NULL AND NOT silentWarning AND (:inPhone OR NOT localOnly) ORDER BY startedAt DESC",
    )
    suspend fun findMissing(inPhone: Boolean = false): List<Long>

    /** Smaže chybu staré fronty, jen když hovor pořád čeká; vrací 0, když se mezitím rozběhl nebo skončil. */
    @Query("UPDATE calls SET transcriptError = NULL WHERE id = :callId AND transcriptStatus = 'QUEUED'")
    suspend fun clearQueuedError(callId: Long): Int

    /** Přerušený pokus vrátí do fronty; hotový nebo mezitím změněný stav nechá být. */
    @Query("UPDATE calls SET transcriptStatus = 'QUEUED' WHERE id = :callId AND transcriptStatus = 'RUNNING'")
    suspend fun requeue(callId: Long)

    /** Služba odmítla klíč: další čekající hovor by dopadl stejně. */
    @Query("UPDATE calls SET transcriptStatus = 'FAILED', transcriptError = :error WHERE id = :callId AND transcriptStatus IN ('QUEUED', 'RUNNING')")
    suspend fun failWaiting(callId: Long, error: String)

    /** Kolik čekajících hovorů by po přepnutí na placenou službu hned odešlo. */
    @Query("SELECT COUNT(*) FROM calls WHERE transcriptStatus = 'QUEUED' AND NOT localOnly")
    suspend fun countWaiting(): Int

    @Query("SELECT COUNT(*) FROM phrases WHERE callId = :callId")
    suspend fun countPhrases(callId: Long): Int

    @Query("UPDATE phrases SET isMe = NOT isMe WHERE callId = :callId")
    suspend fun swapPhrases(callId: Long)

    @Query(
        "UPDATE tasks SET owner = CASE owner WHEN 'ME' THEN 'OTHER' WHEN 'OTHER' THEN 'ME' ELSE owner END WHERE callId = :callId",
    )
    suspend fun swapTaskOwners(callId: Long)

    /** Úkoly změní vlastníka hned, i bez připojení; text shrnutí se pak přepočítá, když [summarize]. */
    @Transaction
    suspend fun swapSpeakers(callId: Long, summarize: Boolean) {
        if (countPhrases(callId) == 0) return
        swapPhrases(callId)
        swapTaskOwners(callId)
        if (summarize) setSummaryStatus(callId, StepStatus.QUEUED)
        backUpAgain(callId)
    }

    /** Zálohovaný hovor se změněným textem odejde s další zálohou. */
    @Query("UPDATE calls SET backupStatus = 'QUEUED' WHERE id = :callId AND backupStatus IN ('DONE', 'RUNNING') AND NOT localOnly")
    suspend fun backUpAgain(callId: Long)

    @Query("UPDATE calls SET originalPath = NULL WHERE id = :callId")
    suspend fun clearOriginal(callId: Long)

    /**
     * Původní nahrávky starší než [before] u hovorů bez přepisu, které nečekají na přepis ani zálohu. Po přepisu
     * původní nahrávka zůstává jen schválně (služba nepřečetla běžnou), ta se nemaže.
     */
    @Query(
        "SELECT id, audioPath, originalPath, durationSec FROM calls WHERE originalPath IS NOT NULL AND audioPath IS NOT NULL " +
            "AND originalPath != audioPath AND startedAt < :before AND status = 'RECORDED' " +
            "AND transcriptStatus IN ('NONE', 'FAILED') AND backupStatus != 'RUNNING'",
    )
    suspend fun findOldOriginals(before: Long): List<OldOriginal>

    /** Vrací 0, když hovor mezitím někdo poslal k přepisu nebo se zálohuje. */
    @Query("UPDATE calls SET originalPath = NULL WHERE id = :callId AND transcriptStatus IN ('NONE', 'FAILED') AND backupStatus != 'RUNNING'")
    suspend fun forgetOriginal(callId: Long): Int

    /**
     * Nahrávky hovorů před [before], které už nejsou potřeba: mají přepis a, když [backedUpOnly], i zálohu.
     * Soukromé hovory zálohu mít nemohou.
     */
    @Query(
        "SELECT id FROM calls WHERE startedAt < :before AND status = 'RECORDED' AND audioPath IS NOT NULL AND transcriptStatus = 'DONE' " +
            "AND EXISTS (SELECT 1 FROM phrases WHERE callId = calls.id) AND (NOT :backedUpOnly OR localOnly OR backupStatus = 'DONE')",
    )
    suspend fun findOldAudio(before: Long, backedUpOnly: Boolean): List<Long>

    /** Kolik hovorů by vrátil [findOldAudio]. */
    @Query(
        "SELECT COUNT(*) FROM calls WHERE startedAt < :before AND status = 'RECORDED' AND audioPath IS NOT NULL AND transcriptStatus = 'DONE' " +
            "AND EXISTS (SELECT 1 FROM phrases WHERE callId = calls.id) AND (NOT :backedUpOnly OR localOnly OR backupStatus = 'DONE')",
    )
    suspend fun countOldAudio(before: Long, backedUpOnly: Boolean): Int

    /** Vrací 0, když hovor mezitím někdo poslal znovu k přepisu. */
    @Query("UPDATE calls SET audioPath = NULL, originalPath = NULL WHERE id = :callId AND transcriptStatus = 'DONE' AND backupStatus != 'RUNNING'")
    suspend fun forgetAudio(callId: Long): Int

    @Query("DELETE FROM phrases WHERE callId = :callId")
    suspend fun deletePhrases(callId: Long)

    @Insert suspend fun insertPhrases(phrases: List<PhraseEntity>)

    /** Nahradí přepis novým a rovnou ho zařadí ke shrnutí; false, když hovor už neexistuje. */
    @Transaction
    suspend fun replace(callId: Long, phrases: List<PhraseEntity>): Boolean {
        if (setStatus(callId, StepStatus.DONE, null) == 0) return false
        deletePhrases(callId)
        insertPhrases(phrases)
        setSummaryStatus(callId, if (phrases.isEmpty()) StepStatus.NONE else StepStatus.QUEUED)
        return true
    }
}

data class OldOriginal(val id: Long, val audioPath: String, val originalPath: String, val durationSec: Int?)
