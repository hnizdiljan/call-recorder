package cz.hnizdil.callrecorder.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import cz.hnizdil.callrecorder.settings.MicMode

/** Stav jednoho kroku zpracování hovoru (přepis, shrnutí). */
enum class StepStatus { NONE, QUEUED, RUNNING, DONE, FAILED }

/** Jedna věta přepisu. */
@Entity(
    tableName = "phrases",
    foreignKeys = [ForeignKey(CallEntity::class, ["id"], ["callId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("callId", "startMs")],
)
data class PhraseEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val callId: Long,
    /** Číslo mluvčího, jak ho rozlišila služba; null, když mluvčí nerozlišuje (přepis v telefonu). */
    val speaker: Int?,
    val isMe: Boolean,
    val startMs: Long,
    val durationMs: Long,
    /** Text přesně tak, jak ho vrátilo rozpoznávání řeči. */
    val text: String,
    /** Oprava přeslechu podle souvislosti. */
    val correctedText: String? = null,
    /** Věta nedává smysl, přepis v ní nejspíš chybuje. */
    @ColumnInfo(defaultValue = "0") val uncertain: Boolean = false,
) {
    val shownText: String get() = correctedText ?: text
}

/**
 * Jestli přepis ví, kdo co řekl. Přímý záznam to pozná podle strany hovoru, služby podle hlasu;
 * přepis v telefonu u nahrávky z mikrofonu mluvčí nerozliší.
 */
fun speakersKnown(phrases: List<PhraseEntity>, micMode: MicMode?): Boolean =
    micMode == MicMode.DIRECT || phrases.any { it.speaker != null }
