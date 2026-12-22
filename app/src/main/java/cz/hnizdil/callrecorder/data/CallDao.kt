package cz.hnizdil.callrecorder.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import cz.hnizdil.callrecorder.settings.MicMode
import kotlinx.coroutines.flow.Flow

@Dao
interface CallDao {
    @Query("UPDATE calls SET favorite = NOT favorite WHERE id = :id")
    suspend fun toggleFavorite(id: Long)

    @Insert suspend fun insert(call: CallEntity): Long

    /**
     * Zapíše jen údaje nahrávače. Vrací 0, když hovor mezitím někdo smazal. Soukromí jen přidává: starší kopie nesmí
     * zrušit pravidlo, které uživatel mezitím nastavil.
     */
    @Transaction
    suspend fun update(call: CallEntity): Int = updateRecording(
        RecordingUpdate(
            call.id, call.endedAt, call.durationSec, call.phoneNumber, call.contactName, call.direction,
            call.wavPath, call.audioPath, call.originalPath, call.speakerApplied, call.status, call.errorMessage,
            call.silentWarning, call.levelsCsv, call.micMode, call.micDetail, call.headsetWarning, call.app, call.otherCallers,
        ),
    ).also { if (it > 0 && call.localOnly) keepInPhone(call.id) }

    @Query("UPDATE calls SET localOnly = 1 WHERE id = :id")
    suspend fun keepInPhone(id: Long)

    /** Nepovedené zpracování nahrávky se zkusí znovu; vrací 0, když už se zpracovává nebo je hotové. */
    @Query("UPDATE calls SET status = 'FINALIZING', errorMessage = NULL WHERE id = :id AND status = 'FAILED'")
    suspend fun retryRecording(id: Long): Int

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

    /** Hovory, které mohou být se stejným člověkem jako [anchorId]; čísla s předvolbou a bez ní porovná až [samePerson]. */
    @Query(
        "SELECT * FROM calls WHERE id = :anchorId OR (:contactName IS NOT NULL AND contactName = :contactName) " +
            "OR (:hasPhone AND phoneNumber IS NOT NULL) ORDER BY startedAt DESC",
    )
    fun observeForPerson(anchorId: Long, contactName: String?, hasPhone: Boolean): Flow<List<CallEntity>>

    /** Přepsané hovory, na které se smí ptát služba, od nejnovějšího. */
    @Query("SELECT * FROM calls WHERE transcriptStatus = 'DONE' AND NOT localOnly ORDER BY startedAt DESC")
    suspend fun findTranscribedPublic(): List<CallEntity>

    /** Koho se hovory týkají, pro pravidla soukromých kontaktů. */
    @Query("SELECT id, phoneNumber, contactName, otherCallers FROM calls")
    suspend fun contacts(): List<CallContact>

    /** Čísla běžných hovorů bez jména, od posledního; starší už do kontaktů sotva přibydou. */
    @Query(
        "SELECT phoneNumber FROM calls WHERE phoneNumber IS NOT NULL AND contactName IS NULL AND app IS NULL " +
            "GROUP BY phoneNumber ORDER BY MAX(startedAt) DESC LIMIT 100",
    )
    suspend fun unnamedNumbers(): List<String>

    /** Číslo dostalo jméno v kontaktech; do zálohy se dostane s tou příští. */
    @Query(
        "UPDATE calls SET contactName = :name, backupStatus = CASE WHEN backupStatus IN ('DONE', 'RUNNING') AND NOT localOnly THEN 'QUEUED' ELSE backupStatus END " +
            "WHERE phoneNumber = :number AND contactName IS NULL AND app IS NULL",
    )
    suspend fun setContactName(number: String, name: String)

    @Query("SELECT * FROM calls WHERE id = :id")
    fun observeById(id: Long): Flow<CallEntity?>
}

data class CallContact(val id: Long, val phoneNumber: String?, val contactName: String?, val otherCallers: String?)

data class CallPerson(val id: Long, val startedAt: Long, val phoneNumber: String?, val contactName: String?, val localOnly: Boolean)

/** Nahrávač nesmí starší kopií hovoru přepsat oblíbené, soukromí, souhlas ani stav zpracování a zálohy. */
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
    val app: String?,
    val otherCallers: String?,
)
