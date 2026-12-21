package cz.hnizdil.callrecorder.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import cz.hnizdil.callrecorder.backup.CallBackup
import kotlinx.coroutines.flow.Flow

/** Kolik dokončených nahrávek má zálohu a kolika se nepovedla. */
data class BackupCounts(val total: Int, val done: Int, val failed: Int)

/** Hovor je co zálohovat: má nahrávku, nebo po jejím úklidu aspoň přepis. Soukromé hovory se nezálohují. */
private const val TO_BACK_UP = "status = 'RECORDED' AND (audioPath IS NOT NULL OR transcriptStatus = 'DONE') AND NOT localOnly"

/** Stav zálohy hovorů. */
@Dao
interface BackupDao {
    /** Zařadí dokončenou nahrávku do fronty; vrací 0, když hovor není co zálohovat nebo je soukromý. */
    @Query("UPDATE calls SET backupStatus = 'QUEUED', backupError = NULL WHERE id = :id AND $TO_BACK_UP")
    suspend fun queue(id: Long): Int

    @Query(
        "UPDATE calls SET backupStatus = 'QUEUED', backupError = NULL " +
            "WHERE backupStatus IN (:status) AND $TO_BACK_UP",
    )
    suspend fun queueAll(vararg status: StepStatus): Int

    @Query("UPDATE calls SET backupStatus = 'RUNNING' WHERE id = :id AND backupStatus = 'QUEUED'")
    suspend fun markRunning(id: Long): Int

    /** Výsledek pokusu; hovor, který mezitím někdo zařadil znovu, zůstane ve frontě. */
    @Query("UPDATE calls SET backupStatus = :status, backupError = :error WHERE id = :id AND backupStatus = 'RUNNING'")
    suspend fun finish(id: Long, status: StepStatus, error: String?)

    @Query("UPDATE calls SET backupStatus = CASE WHEN localOnly THEN 'NONE' ELSE 'QUEUED' END WHERE backupStatus = 'RUNNING'")
    suspend fun requeueInterrupted()

    @Query("UPDATE calls SET backupStatus = 'FAILED', backupError = :error WHERE backupStatus = 'QUEUED'")
    suspend fun failQueue(error: String)

    @Query("UPDATE calls SET backupStatus = 'NONE', backupError = NULL WHERE backupStatus IN ('QUEUED', 'RUNNING')")
    suspend fun clearQueue()

    @Query("UPDATE calls SET backupStatus = 'NONE', backupError = NULL")
    suspend fun forgetAll()

    /** Dokončené nahrávky se zálohou v některém ze stavů, nejnovější první. */
    @Query("SELECT id FROM calls WHERE backupStatus IN (:status) AND $TO_BACK_UP ORDER BY startedAt DESC")
    suspend fun findCallIds(vararg status: StepStatus): List<Long>

    @Query(
        "SELECT COUNT(*) AS total, COALESCE(SUM(backupStatus = 'DONE'), 0) AS done, COALESCE(SUM(backupStatus = 'FAILED'), 0) AS failed " +
            "FROM calls WHERE $TO_BACK_UP",
    )
    fun observeCounts(): Flow<BackupCounts>

    @Insert suspend fun insertCall(call: CallEntity): Long
    @Insert suspend fun insertPhrases(phrases: List<PhraseEntity>)
    @Insert suspend fun insertSummary(summary: SummaryEntity)
    @Insert suspend fun insertTasks(tasks: List<TaskEntity>)

    /** Vrátí hovor ze zálohy najednou i s přepisem a úkoly; nahrávka se k němu stáhne potom. */
    @Transaction
    suspend fun insertRestored(call: CallEntity, backup: CallBackup) {
        val phrases = backup.phrases(0)
        val strip = if (phrases.isNotEmpty() && call.strip == null) encodePhrasesStrip(phrases, call.durationSec) else call.strip
        val id = insertCall(call.copy(strip = strip))
        insertPhrases(backup.phrases(id))
        backup.summary(id)?.let { insertSummary(it) }
        insertTasks(backup.tasks(id))
    }

    @Query("SELECT startMs, durationMs, isMe FROM phrases WHERE callId = :callId ORDER BY startMs, id")
    suspend fun segments(callId: Long): List<SpeechSegment>

    @Query("UPDATE calls SET strip = :strip WHERE id = :id")
    suspend fun setStrip(id: Long, strip: String)

    @Query("SELECT startedAt FROM calls")
    suspend fun startTimes(): List<Long>

    /** Hovory bez nahrávky; s přepisem jen od [since], starší by se zase uklidily. */
    @Query("SELECT * FROM calls WHERE status = 'RECORDED' AND audioPath IS NULL AND (startedAt >= :since OR transcriptStatus != 'DONE') ORDER BY startedAt DESC")
    suspend fun findWithoutAudio(since: Long): List<CallEntity>

    /** Vrací 0, když hovor mezitím zmizel nebo nahrávku už má. */
    @Query("UPDATE calls SET audioPath = :path, durationSec = COALESCE(durationSec, :seconds) WHERE id = :id AND audioPath IS NULL")
    suspend fun setAudio(id: Long, path: String, seconds: Int?): Int
}
