package cz.hnizdil.callrecorder.data

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Co o sobě neznámý člověk v hovoru řekl; null = nezaznělo. */
@Serializable
data class ContactDetails(
    val name: String? = null,
    val company: String? = null,
    @SerialName("job_title") val jobTitle: String? = null,
    /** Další číslo, na které se mu má volat. */
    val phone: String? = null,
    val email: String? = null,
    val address: String? = null,
    /** Kdo to je a co se řešilo. */
    val note: String? = null,
) {
    /** Pod čím ho nabídnout. */
    val title: String? get() = name ?: company
}

/** Návrh nového kontaktu z hovoru s číslem, které v kontaktech není. */
@Entity(
    tableName = "contact_suggestions",
    foreignKeys = [ForeignKey(CallEntity::class, ["id"], ["callId"], onDelete = ForeignKey.CASCADE)],
)
data class ContactSuggestion(@PrimaryKey val callId: Long, @Embedded val details: ContactDetails)

/** Číslo, které uživatel do kontaktů nechce. Platí pro všechny jeho hovory a přežije i jejich smazání. */
@Entity(tableName = "refused_contacts")
data class RefusedContact(@PrimaryKey val number: String)

@Dao
interface ContactSuggestionDao {
    @Query("SELECT * FROM contact_suggestions WHERE callId = :callId")
    fun observe(callId: Long): Flow<ContactSuggestion?>

    @Upsert suspend fun save(suggestion: ContactSuggestion)

    @Query("DELETE FROM contact_suggestions WHERE callId = :callId")
    suspend fun delete(callId: Long)

    @Upsert suspend fun refuse(contact: RefusedContact)

    @Query("SELECT number FROM refused_contacts")
    fun observeRefused(): Flow<List<String>>

    @Query("SELECT number FROM refused_contacts")
    suspend fun refused(): List<String>
}
