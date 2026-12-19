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

    @Query("SELECT * FROM calls WHERE id = :id")
    fun observeById(id: Long): Flow<CallEntity?>
}
