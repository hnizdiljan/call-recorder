package cz.hnizdil.callrecorder.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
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

    /** Zařadí hovor, který ještě přepis neměl; vrací 0, když už ho někdo zařadil. */
    @Query("UPDATE calls SET transcriptStatus = 'QUEUED' WHERE id = :callId AND transcriptStatus = 'NONE'")
    suspend fun claimForAuto(callId: Long): Int

    @Query("SELECT id FROM calls WHERE transcriptStatus IN (:status)")
    suspend fun findCallIds(vararg status: StepStatus): List<Long>

    @Query(
        "SELECT id FROM calls WHERE transcriptStatus IN ('NONE', 'FAILED') AND status = 'RECORDED' " +
            "AND audioPath IS NOT NULL AND NOT silentWarning ORDER BY startedAt DESC",
    )
    suspend fun findMissing(): List<Long>

    /** Přerušený pokus vrátí do fronty; hotový nebo mezitím změněný stav nechá být. */
    @Query("UPDATE calls SET transcriptStatus = 'QUEUED' WHERE id = :callId AND transcriptStatus = 'RUNNING'")
    suspend fun requeue(callId: Long)

    @Query("SELECT COUNT(*) FROM phrases WHERE callId = :callId")
    suspend fun countPhrases(callId: Long): Int

    @Query("UPDATE phrases SET isMe = NOT isMe WHERE callId = :callId")
    suspend fun swapPhrases(callId: Long)

    @Query(
        "UPDATE tasks SET owner = CASE owner WHEN 'ME' THEN 'OTHER' WHEN 'OTHER' THEN 'ME' ELSE owner END WHERE callId = :callId",
    )
    suspend fun swapTaskOwners(callId: Long)

    /** Úkoly změní vlastníka hned, i bez připojení; text shrnutí se pak přepočítá. */
    @Transaction
    suspend fun swapSpeakers(callId: Long) {
        if (countPhrases(callId) == 0) return
        swapPhrases(callId)
        swapTaskOwners(callId)
        setSummaryStatus(callId, StepStatus.QUEUED)
    }

    @Query("UPDATE calls SET originalPath = NULL WHERE id = :callId")
    suspend fun clearOriginal(callId: Long)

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
