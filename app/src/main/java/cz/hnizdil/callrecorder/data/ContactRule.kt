package cz.hnizdil.callrecorder.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/** Od nejpřísnějšího. */
enum class PrivacyRule {
    /** Hovor se nenahrává. */
    NO_RECORD,
    /** Hovor se nahraje, ale sám se nikam neposílá. */
    LOCAL_ONLY,
}

/** Soukromý kontakt. Jméno i čísla jsou opsané, aby pravidlo platilo i po smazání kontaktu. */
@Entity(tableName = "contact_rules")
data class ContactRule(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val numbers: List<String>,
    val rule: PrivacyRule,
) {
    /** Shoda jména stačí: kontakt mohl dostat nové číslo. */
    fun matches(number: String?, contactName: String?): Boolean =
        (contactName != null && contactName == name) || (number != null && numbers.any { sameNumber(it, number) })
}

private const val SIGNIFICANT_DIGITS = 9

/** Je to stejné číslo, i když je jednou s předvolbou a podruhé bez ní? */
fun sameNumber(a: String, b: String): Boolean = numberKey(a).let { it.isNotEmpty() && it == numberKey(b) }

private fun numberKey(number: String): String = number.filter(Char::isDigit).takeLast(SIGNIFICANT_DIGITS).ifEmpty { number.trim() }

/** Jsou hovory se stejným člověkem? */
fun samePerson(a: CallEntity, b: CallEntity): Boolean =
    a.id == b.id || (a.contactName != null && a.contactName == b.contactName) ||
        (a.phoneNumber != null && b.phoneNumber != null && sameNumber(a.phoneNumber, b.phoneNumber))

@Dao
interface ContactRuleDao {
    @Query("SELECT * FROM contact_rules ORDER BY name")
    fun observeAll(): Flow<List<ContactRule>>

    @Query("SELECT * FROM contact_rules")
    suspend fun all(): List<ContactRule>

    @Insert suspend fun insert(rule: ContactRule)
    @Delete suspend fun delete(rule: ContactRule)

    /** Co čekalo na odeslání, se odeslat nesmí; rozběhnutý krok se zastaví před dalším odesláním. Hotová záloha na Disku zůstává. */
    @Query(
        "UPDATE calls SET localOnly = 1, sendApproved = 0, audioTo = NULL, " +
            "transcriptStatus = CASE transcriptStatus WHEN 'QUEUED' THEN 'NONE' ELSE transcriptStatus END, " +
            "summaryStatus = CASE summaryStatus WHEN 'QUEUED' THEN 'NONE' ELSE summaryStatus END, " +
            "backupStatus = CASE WHEN backupStatus IN ('DONE', 'RUNNING') THEN backupStatus ELSE 'NONE' END, backupError = NULL WHERE id = :callId",
    )
    suspend fun keepLocal(callId: Long)

    @Query("UPDATE calls SET localOnly = 0 WHERE id = :callId")
    suspend fun release(callId: Long)

    /** Nahradí dosavadní pravidla člověka; null je zruší. [calls] jsou jeho hovory. */
    @Transaction
    suspend fun replace(old: List<ContactRule>, new: ContactRule?, calls: List<Long>) {
        old.forEach { delete(it) }
        if (new != null) insert(new)
        calls.forEach { if (new != null) keepLocal(it) else release(it) }
    }
}
