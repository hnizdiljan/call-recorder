package cz.hnizdil.callrecorder.backup

import cz.hnizdil.callrecorder.data.CallDirection
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.data.MIC_INPUT_PREFIX
import cz.hnizdil.callrecorder.data.PhraseEntity
import cz.hnizdil.callrecorder.data.StepStatus
import cz.hnizdil.callrecorder.data.SummaryEntity
import cz.hnizdil.callrecorder.data.TaskEntity
import cz.hnizdil.callrecorder.data.TaskOwner
import cz.hnizdil.callrecorder.data.alsoCalled
import cz.hnizdil.callrecorder.data.onlyMyVoice
import cz.hnizdil.callrecorder.data.withAlsoCalled
import cz.hnizdil.callrecorder.i18n.Texts
import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.MicMode
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * Hovor v podobě, ze které ho jde v telefonu obnovit. Soubory na Disku přežijí verze aplikace: pole se smějí
 * jen přidávat, s výchozí hodnotou, a jména se nesmějí měnit.
 */
@Serializable
data class CallBackup(
    val startedAt: Long,
    val endedAt: Long? = null,
    val durationSec: Int? = null,
    val number: String? = null,
    val name: String? = null,
    val direction: CallDirection = CallDirection.UNKNOWN,
    val micMode: MicMode? = null,
    /** Nahrál ho mikrofon auta nebo sluchátek; adresa zařízení do zálohy nepatří. */
    val onlyMyVoice: Boolean = false,
    val silent: Boolean = false,
    val levels: String? = null,
    val phrases: List<Phrase> = emptyList(),
    val summary: Summary? = null,
    val tasks: List<Task> = emptyList(),
    /** Aplikace, přes kterou hovor šel (Teams…). */
    val app: String? = null,
    /** Kdo další mohl být v nahrávce. */
    val alsoCalled: List<String> = emptyList(),
) {
    @Serializable
    data class Phrase(
        val speaker: Int? = null, val isMe: Boolean, val startMs: Long, val durationMs: Long, val text: String,
        val corrected: String? = null, val uncertain: Boolean = false,
    )

    @Serializable data class Summary(val title: String, val text: String, val keyPoints: List<String> = emptyList())

    @Serializable
    data class Task(
        val text: String, val owner: TaskOwner = TaskOwner.UNKNOWN, val due: String? = null, val time: String? = null, val done: Boolean = false,
    )

    fun toText(): String = JSON.encodeToString(this)

    fun call(localOnly: Boolean) = CallEntity(
        startedAt = startedAt, endedAt = endedAt, durationSec = durationSec, phoneNumber = number, contactName = name, direction = direction,
        audioSource = AudioSourceOption.VOICE_RECOGNITION, speakerMethod = SpeakerMethod.OFF, status = CallStatus.RECORDED,
        silentWarning = silent, levelsCsv = levels, micMode = micMode,
        micDetail = if (onlyMyVoice) "${MIC_INPUT_PREFIX}XX:XX:XX:XX:XX:XX;" else null,
        transcriptStatus = if (phrases.isEmpty()) StepStatus.NONE else StepStatus.DONE,
        summaryStatus = if (summary == null) StepStatus.NONE else StepStatus.DONE,
        backupStatus = StepStatus.DONE, localOnly = localOnly, app = app,
    ).withAlsoCalled(alsoCalled)

    fun phrases(callId: Long) = phrases.map { PhraseEntity(0, callId, it.speaker, it.isMe, it.startMs, it.durationMs, it.text, it.corrected, it.uncertain) }
    fun summary(callId: Long) = summary?.let { SummaryEntity(callId, it.title, it.text, it.keyPoints) }

    /** Soubor v záloze mohl někdo upravit; termín, který není datum, by shodil seznam úkolů při každém otevření. */
    fun tasks(callId: Long) = tasks.map {
        val due = it.due?.let { d -> runCatching { LocalDate.parse(d).toString() }.getOrNull() }
        val time = if (due == null) null else it.time?.let { t -> runCatching { LocalTime.parse(t).format(HOUR) }.getOrNull() }
        TaskEntity(0, callId, it.text, it.owner, due, time, it.done)
    }

    companion object {
        private val JSON = Json { ignoreUnknownKeys = true; coerceInputValues = true; explicitNulls = false }
        private val HOUR: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
        private val FILE_NAME = Regex("""^\d{4}-\d{2}-\d{2} \d{2}-\d{2} (.+)\.\w+$""")
        private val NUMBER = Regex("""^\+?[\d ]{3,}$""")

        fun of(call: CallEntity, phrases: List<PhraseEntity>, summary: SummaryEntity?, tasks: List<TaskEntity>) = CallBackup(
            call.startedAt, call.endedAt, call.durationSec, call.phoneNumber, call.contactName, call.direction, call.micMode, call.onlyMyVoice,
            call.silentWarning, call.levelsCsv,
            phrases.map { Phrase(it.speaker, it.isMe, it.startMs, it.durationMs, it.text, it.correctedText, it.uncertain) },
            summary?.let { Summary(it.title, it.summary, it.keyPoints) },
            tasks.map { Task(it.text, it.owner, it.due, it.time, it.done) },
            call.app, call.alsoCalled,
        )

        /** null, když soubor někdo přepsal něčím jiným. */
        fun parse(text: String): CallBackup? = try { JSON.decodeFromString(serializer(), text) } catch (e: SerializationException) { null }

        /** Hovor z doby, kdy se ukládala jen nahrávka: s kým byl, prozradí jen jméno souboru. */
        fun fromFileName(startedAt: Long, fileName: String): CallBackup {
            val who = FILE_NAME.find(fileName)?.groupValues?.get(1)?.takeIf { it !in Texts.everyFormOf("Skryté číslo") }
            val isNumber = who != null && NUMBER.matches(who)
            return CallBackup(startedAt, number = who.takeIf { isNumber }, name = who.takeIf { !isNumber })
        }
    }
}
