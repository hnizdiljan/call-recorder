package cz.hnizdil.callrecorder.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/** Poslední shrnutý hovor ze zadaných. */
data class LatestCallTitle(val callId: Long, val startedAt: Long, val title: String)

/** Shrnutí, úkoly a jejich stav. */
@Dao
interface SummaryDao {
    @Query("SELECT * FROM summaries WHERE callId = :callId")
    fun observeSummary(callId: Long): Flow<SummaryEntity?>

    @Query("SELECT * FROM tasks WHERE callId = :callId ORDER BY id")
    fun observeTasks(callId: Long): Flow<List<TaskEntity>>

    @Query("SELECT * FROM summaries")
    fun observeSummaries(): Flow<List<SummaryEntity>>

    @Query("SELECT * FROM summaries")
    suspend fun getAllSummaries(): List<SummaryEntity>

    @Query("SELECT * FROM tasks ORDER BY done, due IS NULL, due, id")
    suspend fun getAllTasks(): List<TaskEntity>

    @Query("SELECT * FROM summaries WHERE callId IN (:callIds)")
    fun observeSummariesForCalls(callIds: List<Long>): Flow<List<SummaryEntity>>

    @Query("SELECT callId, title FROM summaries")
    fun observeTitles(): Flow<List<CallTitle>>

    @Query(
        "SELECT summaries.callId, calls.startedAt, summaries.title " +
            "FROM summaries JOIN calls ON calls.id = summaries.callId " +
            "WHERE summaries.callId IN (:callIds) ORDER BY calls.startedAt DESC LIMIT 1",
    )
    suspend fun findLatestTitleForCalls(callIds: List<Long>): LatestCallTitle?

    /** Dávkovaná varianta [findLatestTitleForCalls] pro kontakty s velkým počtem hovorů. */
    @Transaction
    suspend fun findLatestTitleForCallsChunked(callIds: List<Long>): LatestCallTitle? {
        if (callIds.isEmpty()) return null
        if (callIds.size <= SQL_CHUNK_SIZE) return findLatestTitleForCalls(callIds)
        return callIds.chunked(SQL_CHUNK_SIZE)
            .mapNotNull { findLatestTitleForCalls(it) }
            .maxByOrNull { it.startedAt }
    }

    /** Nejbližší termíny první, úkoly bez termínu na konci od nejnovějšího hovoru. */
    @Query(
        "SELECT tasks.*, calls.contactName, calls.phoneNumber, calls.startedAt, summaries.title AS callTitle, calls.app " +
            "FROM tasks JOIN calls ON calls.id = tasks.callId LEFT JOIN summaries ON summaries.callId = tasks.callId " +
            "WHERE NOT tasks.done ORDER BY tasks.due IS NULL, tasks.due, calls.startedAt DESC, tasks.id",
    )
    fun observeOpenTasks(): Flow<List<OpenTask>>

    /** Sleduje jen tabulku úkolů, ne hovory: nepřepočítává se při každé změně stavu hovoru. */
    @Query("SELECT EXISTS(SELECT 1 FROM tasks WHERE NOT done)")
    fun observeHasOpenTasks(): Flow<Boolean>

    @Query(
        "SELECT tasks.*, calls.contactName, calls.phoneNumber, calls.startedAt, summaries.title AS callTitle, calls.app " +
            "FROM tasks JOIN calls ON calls.id = tasks.callId LEFT JOIN summaries ON summaries.callId = tasks.callId " +
            "WHERE NOT tasks.done ORDER BY tasks.due IS NULL, tasks.due, calls.startedAt DESC, tasks.id",
    )
    suspend fun openTasks(): List<OpenTask>

    @Query(
        "SELECT tasks.*, calls.contactName, calls.phoneNumber, calls.startedAt, summaries.title AS callTitle, calls.app " +
            "FROM tasks JOIN calls ON calls.id = tasks.callId LEFT JOIN summaries ON summaries.callId = tasks.callId " +
            "WHERE NOT tasks.done AND tasks.callId IN (:callIds) " +
            "ORDER BY tasks.due IS NULL, tasks.due, calls.startedAt DESC, tasks.id",
    )
    fun observeOpenTasksForCalls(callIds: List<Long>): Flow<List<OpenTask>>

    @Query(
        "SELECT tasks.*, calls.contactName, calls.phoneNumber, calls.startedAt, summaries.title AS callTitle, calls.app " +
            "FROM tasks JOIN calls ON calls.id = tasks.callId LEFT JOIN summaries ON summaries.callId = tasks.callId " +
            "WHERE NOT tasks.done AND tasks.callId IN (:callIds) " +
            "ORDER BY tasks.due IS NULL, tasks.due, calls.startedAt DESC, tasks.id LIMIT :limit",
    )
    suspend fun findOpenTasksForCalls(callIds: List<Long>, limit: Int): List<OpenTask>

    /** Dávkovaná varianta [findOpenTasksForCalls] se zachováním globálního řazení a limitu. */
    @Transaction
    suspend fun findOpenTasksForCallsChunked(callIds: List<Long>, limit: Int): List<OpenTask> {
        if (callIds.isEmpty() || limit <= 0) return emptyList()
        if (callIds.size <= SQL_CHUNK_SIZE) return findOpenTasksForCalls(callIds, limit)
        return callIds.chunked(SQL_CHUNK_SIZE)
            .flatMap { findOpenTasksForCalls(it, limit) }
            .sortedWith(compareBy<OpenTask>({ it.task.due == null }, { it.task.due }, { -it.startedAt }, { it.task.id }))
            .take(limit)
    }

    @Query(
        "SELECT tasks.*, calls.contactName, calls.phoneNumber, calls.startedAt, summaries.title AS callTitle, calls.app " +
            "FROM tasks JOIN calls ON calls.id = tasks.callId LEFT JOIN summaries ON summaries.callId = tasks.callId " +
            "WHERE tasks.done ORDER BY calls.startedAt DESC, tasks.id",
    )
    fun observeDoneTasks(): Flow<List<OpenTask>>

    @Query("SELECT callId, COUNT(*) AS count FROM tasks WHERE NOT done GROUP BY callId")
    fun observeOpenTaskCounts(): Flow<List<OpenTaskCount>>

    /** Hovory se shrnutím, které odpovídá dotazu z [ftsQuery]. */
    @Query("SELECT summaries.callId FROM summaries JOIN summaries_fts ON summaries.callId = summaries_fts.rowid WHERE summaries_fts MATCH :query")
    suspend fun searchCalls(query: String): List<Long>

    /** Kolik hovorů by zařadilo doplnění chybějících přepisů a shrnutí; [inPhone] viz [TranscriptDao.findMissing], [summarizes] = je kdo shrne, [summarizesInPhone] = smí i hovory, které telefon nesmí opustit. */
    @Query(
        "SELECT COUNT(*) FROM calls WHERE " +
            "((:inPhone OR NOT localOnly) AND transcriptStatus IN ('NONE', 'FAILED') AND status = 'RECORDED' " +
            "AND audioPath IS NOT NULL AND NOT silentWarning) OR " +
            "(:summarizes AND (:summarizesInPhone OR NOT localOnly) AND summaryStatus IN ('NONE', 'FAILED') AND transcriptStatus = 'DONE' " +
            "AND EXISTS (SELECT 1 FROM phrases WHERE callId = calls.id))",
    )
    fun observeMissingCount(inPhone: Boolean = false, summarizes: Boolean = true, summarizesInPhone: Boolean = false): Flow<Int>

    @Query("UPDATE tasks SET done = :done WHERE id = :taskId")
    suspend fun markTask(taskId: Long, done: Boolean)

    /** Zálohovaný hovor zařadí znovu; odešle se s další zálohou, kvůli jednomu úkolu se telefon nebudí. */
    @Query("UPDATE calls SET backupStatus = 'QUEUED' WHERE backupStatus IN ('DONE', 'RUNNING') AND NOT localOnly AND id = (SELECT callId FROM tasks WHERE id = :taskId)")
    suspend fun backUpAgain(taskId: Long)

    @Transaction
    suspend fun setTaskDone(taskId: Long, done: Boolean) {
        markTask(taskId, done)
        backUpAgain(taskId)
    }

    /** Vrací 0, když hovor mezitím někdo smazal. */
    @Query("UPDATE calls SET summaryStatus = :status, summaryError = :error WHERE id = :callId")
    suspend fun setStatus(callId: Long, status: StepStatus, error: String?): Int

    /** Přerušený pokus vrátí do fronty; hotový nebo mezitím změněný stav nechá být. */
    @Query("UPDATE calls SET summaryStatus = 'QUEUED' WHERE id = :callId AND summaryStatus = 'RUNNING'")
    suspend fun requeue(callId: Long)

    @Query("SELECT id FROM calls WHERE summaryStatus IN (:status)")
    suspend fun findCallIds(vararg status: StepStatus): List<Long>

    @Query(
        "SELECT id FROM calls WHERE (:inPhone OR NOT localOnly) AND summaryStatus IN ('NONE', 'FAILED') AND transcriptStatus = 'DONE' " +
            "AND EXISTS (SELECT 1 FROM phrases WHERE callId = calls.id) ORDER BY startedAt DESC",
    )
    suspend fun findMissing(inPhone: Boolean = false): List<Long>

    @Query("SELECT EXISTS (SELECT 1 FROM summaries WHERE callId = :callId)")
    suspend fun hasSummary(callId: Long): Boolean

    @Query("SELECT * FROM phrases WHERE callId = :callId ORDER BY startMs, id")
    suspend fun phrases(callId: Long): List<PhraseEntity>

    @Query("SELECT * FROM tasks WHERE callId = :callId AND done ORDER BY id")
    suspend fun doneTasks(callId: Long): List<TaskEntity>

    @Query("DELETE FROM tasks WHERE callId = :callId")
    suspend fun deleteTasks(callId: Long)

    @Query("UPDATE phrases SET correctedText = NULL, uncertain = 0 WHERE callId = :callId AND (correctedText IS NOT NULL OR uncertain != 0)")
    suspend fun clearCorrections(callId: Long)

    @Query("UPDATE phrases SET correctedText = :text, uncertain = :uncertain WHERE id = :phraseId")
    suspend fun correct(phraseId: Long, text: String?, uncertain: Boolean)

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun insertSummary(summary: SummaryEntity)
    @Insert suspend fun insertTasks(tasks: List<TaskEntity>)

    /**
     * Uloží shrnutí místo předchozího; splněné úkoly zůstanou splněné, i když je model napodruhé
     * nevrátí. Vrací false a nic nezmění, když hovor zmizel nebo jeho věty či mluvčí už nejsou
     * ty ze [source], ze kterých shrnutí vzniklo.
     */
    @Transaction
    suspend fun replace(
        callId: Long, source: List<PhraseEntity>, summary: SummaryEntity, tasks: List<TaskEntity>, corrections: List<PhraseCorrection>,
    ): Boolean {
        if (source.isEmpty() || phrases(callId).map { it.id to it.isMe } != source.map { it.id to it.isMe }) return false
        if (setStatus(callId, StepStatus.DONE, null) == 0) return false
        val done = doneTasks(callId).toMutableList()
        val merged = tasks.map { task ->
            val match = done.firstOrNull { it.owner == task.owner && taskKey(it.text) == taskKey(task.text) }
            task.copy(done = match != null && done.remove(match))
        }
        deleteTasks(callId)
        insertSummary(summary)
        insertTasks(merged + done.map { it.copy(id = 0) })
        clearCorrections(callId)
        corrections.forEach { correct(it.phraseId, it.text, it.uncertain) }
        return true
    }
}

private const val SQL_CHUNK_SIZE = 500

private fun taskKey(text: String) = text.trim().trimEnd('.').lowercase()
