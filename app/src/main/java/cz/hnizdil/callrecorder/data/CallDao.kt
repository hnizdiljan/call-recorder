package cz.hnizdil.callrecorder.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import cz.hnizdil.callrecorder.settings.MicMode
import kotlinx.coroutines.flow.Flow

@Dao
interface CallDao {
    @Query("UPDATE calls SET favorite = NOT favorite WHERE id = :id")
    suspend fun toggleFavorite(id: Long)

    @Insert suspend fun insert(call: CallEntity): Long

    /** Zapíše jen údaje nahrávače. Vrací 0, když hovor mezitím někdo smazal. */
    suspend fun update(call: CallEntity): Int = updateRecording(
        RecordingUpdate(
            call.id, call.endedAt, call.durationSec, call.phoneNumber, call.contactName, call.direction,
            call.wavPath, call.audioPath, call.originalPath, call.speakerApplied, call.status, call.errorMessage,
            call.silentWarning, call.levelsCsv, call.micMode, call.micDetail, call.headsetWarning, call.localOnly, call.app, call.otherCallers,
        ),
    )

    @Update(entity = CallEntity::class)
    suspend fun updateRecording(recording: RecordingUpdate): Int

    @Delete suspend fun delete(call: CallEntity)

    @Query("SELECT * FROM calls WHERE id = :id")
    suspend fun getById(id: Long): CallEntity?

    @Query("SELECT * FROM calls WHERE status IN (:status)")
    suspend fun findByStatus(vararg status: CallStatus): List<CallEntity>

    @Query("SELECT * FROM calls ORDER BY startedAt DESC")
    fun observeAll(): Flow<List<CallEntity>>

    /** Kdo s kým volal, bez hlasitosti a dalších velkých sloupců; pro kartu při zvonění. */
    @Query("SELECT id, startedAt, phoneNumber, contactName, localOnly FROM calls ORDER BY startedAt DESC")
    suspend fun people(): List<CallPerson>

    @Query("SELECT * FROM calls WHERE id = :id")
    fun observeById(id: Long): Flow<CallEntity?>
}

data class CallPerson(val id: Long, val startedAt: Long, val phoneNumber: String?, val contactName: String?, val localOnly: Boolean)

/** Nahrávač nesmí starší kopií hovoru přepsat oblíbené, souhlas ani stav zpracování a zálohy. */
data class RecordingUpdate(
    val id: Long,
    val endedAt: Long?,
    val durationSec: Int?,
    val phoneNumber: String?,
    val contactName: String?,
    val direction: CallDirection,
    val wavPath: String?,
    val audioPath: String?,
    val originalPath: String?,
    val speakerApplied: Boolean,
    val status: CallStatus,
    val errorMessage: String?,
    val silentWarning: Boolean,
    val levelsCsv: String?,
    val micMode: MicMode?,
    val micDetail: String?,
    val headsetWarning: Boolean,
    val localOnly: Boolean,
    val app: String?,
    val otherCallers: String?,
)
