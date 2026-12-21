package cz.hnizdil.callrecorder.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

private const val CALL_LIST_COLUMNS =
    "id, startedAt, durationSec, phoneNumber, contactName, direction, wavPath, audioPath, status, errorMessage, " +
        "silentWarning, CASE WHEN silentWarning THEN levelsCsv ELSE NULL END AS silentLevelsCsv, " +
        "micMode, substr(micDetail, 1, 24) AS micInput, headsetWarning, transcriptStatus, summaryStatus, localOnly, app, strip"

@Dao
interface CallDao {
    @Insert suspend fun insert(call: CallEntity): Long
    /** Vrací počet změněných řádků; 0 = hovor mezitím někdo smazal. */
    @Update suspend fun update(call: CallEntity): Int
    @Delete suspend fun delete(call: CallEntity)

    @Query("SELECT * FROM calls WHERE id = :id")
    suspend fun getById(id: Long): CallEntity?

    @Query("SELECT * FROM calls WHERE status IN (:status)")
    suspend fun findByStatus(vararg status: CallStatus): List<CallEntity>

    @Query("SELECT * FROM calls ORDER BY startedAt DESC")
    fun observeAll(): Flow<List<CallEntity>>

    @Query("SELECT * FROM calls WHERE id = :id")
    fun observeById(id: Long): Flow<CallEntity?>

    @Query("SELECT $CALL_LIST_COLUMNS FROM calls ORDER BY startedAt DESC")
    fun observeList(): Flow<List<CallListRow>>

    @Query("SELECT $CALL_LIST_COLUMNS FROM calls WHERE id = :id")
    fun observeListRow(id: Long): Flow<CallListRow?>

    @Query(
        "SELECT $CALL_LIST_COLUMNS FROM calls " +
            "WHERE id = :anchorId OR (:contactName IS NOT NULL AND contactName = :contactName) OR (:hasPhone AND phoneNumber IS NOT NULL) " +
            "ORDER BY startedAt DESC",
    )
    fun observeListForPerson(anchorId: Long, contactName: String?, hasPhone: Boolean): Flow<List<CallListRow>>

    @Query(
        "SELECT $CALL_LIST_COLUMNS FROM calls " +
            "WHERE (:contactName IS NOT NULL AND contactName = :contactName) OR (:hasPhone AND phoneNumber IS NOT NULL) " +
            "ORDER BY startedAt DESC",
    )
    suspend fun findForCaller(contactName: String?, hasPhone: Boolean): List<CallListRow>

    @Query("SELECT $CALL_LIST_COLUMNS FROM calls WHERE transcriptStatus = 'DONE' AND NOT localOnly ORDER BY startedAt DESC")
    suspend fun findTranscribedPublic(): List<CallListRow>

    @Query("SELECT id, phoneNumber, contactName FROM calls")
    suspend fun listForContactRules(): List<CallContactRef>
}
