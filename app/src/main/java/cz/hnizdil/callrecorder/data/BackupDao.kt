package cz.hnizdil.callrecorder.data

import androidx.room.Dao
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** Kolik dokončených nahrávek má zálohu a kolika se nepovedla. */
data class BackupCounts(val total: Int, val done: Int, val failed: Int)

/** Stav zálohy hovorů. */
@Dao
interface BackupDao {
    /** Zařadí dokončenou nahrávku do fronty; vrací 0, když hovor není co zálohovat nebo je soukromý. */
    @Query("UPDATE calls SET backupStatus = 'QUEUED', backupError = NULL WHERE id = :id AND status = 'RECORDED' AND audioPath IS NOT NULL AND NOT localOnly")
    suspend fun queue(id: Long): Int

    @Query(
        "UPDATE calls SET backupStatus = 'QUEUED', backupError = NULL " +
            "WHERE backupStatus IN (:status) AND status = 'RECORDED' AND audioPath IS NOT NULL AND NOT localOnly",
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
    @Query("SELECT id FROM calls WHERE backupStatus IN (:status) AND status = 'RECORDED' AND audioPath IS NOT NULL AND NOT localOnly ORDER BY startedAt DESC")
    suspend fun findCallIds(vararg status: StepStatus): List<Long>

    @Query(
        "SELECT COUNT(*) AS total, COALESCE(SUM(backupStatus = 'DONE'), 0) AS done, COALESCE(SUM(backupStatus = 'FAILED'), 0) AS failed " +
            "FROM calls WHERE status = 'RECORDED' AND audioPath IS NOT NULL AND NOT localOnly",
    )
    fun observeCounts(): Flow<BackupCounts>
}
