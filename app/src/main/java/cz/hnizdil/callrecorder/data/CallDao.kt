package cz.hnizdil.callrecorder.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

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

    /** Kdo s kým volal, bez hlasitosti a dalších velkých sloupců; pro kartu při zvonění. */
    @Query("SELECT id, startedAt, phoneNumber, contactName, localOnly FROM calls ORDER BY startedAt DESC")
    suspend fun people(): List<CallPerson>

    @Query("SELECT * FROM calls WHERE id = :id")
    fun observeById(id: Long): Flow<CallEntity?>
}

data class CallPerson(val id: Long, val startedAt: Long, val phoneNumber: String?, val contactName: String?, val localOnly: Boolean)
