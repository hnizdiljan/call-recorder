package cz.hnizdil.callrecorder.data

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.TypeConverter

@Entity(
    tableName = "summaries",
    foreignKeys = [ForeignKey(CallEntity::class, ["id"], ["callId"], onDelete = ForeignKey.CASCADE)],
)
data class SummaryEntity(
    @PrimaryKey val callId: Long,
    val title: String,
    val summary: String,
    val keyPoints: List<String>,
)

enum class TaskOwner { ME, OTHER, UNKNOWN }

@Entity(
    tableName = "tasks",
    foreignKeys = [ForeignKey(CallEntity::class, ["id"], ["callId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("callId"), Index("done", "callId")],
)
data class TaskEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val callId: Long,
    val text: String,
    val owner: TaskOwner,
    /** Datum RRRR-MM-DD, pokud v hovoru zaznělo. */
    val due: String?,
    /** Hodina HH:MM, pokud zazněla i ta. */
    val time: String? = null,
    val done: Boolean = false,
)

/** Oprava věty přepisu; [text] je null, když se jen označuje jako nejistá. */
data class PhraseCorrection(val phraseId: Long, val text: String?, val uncertain: Boolean)

data class CallTitle(val callId: Long, val title: String)

/** Úkol s údaji o hovoru, ze kterého je. */
data class OpenTask(
    @Embedded val task: TaskEntity,
    val contactName: String?,
    val phoneNumber: String?,
    val startedAt: Long,
    val callTitle: String?,
    val app: String? = null,
)

class ListConverter {
    @TypeConverter fun toText(lines: List<String>): String = lines.joinToString("\n") { it.replace('\n', ' ') }
    @TypeConverter fun toList(text: String): List<String> = if (text.isEmpty()) emptyList() else text.split('\n')
}
