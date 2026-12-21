package cz.hnizdil.callrecorder.backup

import cz.hnizdil.callrecorder.data.CallDirection
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.data.PhraseEntity
import cz.hnizdil.callrecorder.data.SummaryEntity
import cz.hnizdil.callrecorder.data.TaskEntity
import cz.hnizdil.callrecorder.data.TaskOwner
import cz.hnizdil.callrecorder.recording.parseLevelsCsv
import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class BackupTextTest {
    private val zone = ZoneId.of("Europe/Prague")
    private fun call(name: String?, number: String? = null) = CallEntity(
        id = 7, startedAt = 1_797_596_760_000, contactName = name, phoneNumber = number, direction = CallDirection.OUTGOING, durationSec = 65,
        audioSource = AudioSourceOption.VOICE_RECOGNITION, speakerMethod = SpeakerMethod.OFF, status = CallStatus.RECORDED,
    )
    private fun phrase(ms: Long, me: Boolean, text: String, fixed: String? = null, unsure: Boolean = false) =
        PhraseEntity(callId = 7, speaker = 0, isMe = me, startMs = ms, durationMs = 1, text = text, correctedText = fixed, uncertain = unsure)

    @Test
    fun fileNameIsSafeEverywhere() {
        assertEquals("2026-12-18 13-26 A-B- -C-", backupName(call("A/B: \"C?"), zone))
        assertEquals("2026-12-18 13-26 +420777", backupName(call(null, "+420777"), zone))
        assertEquals("2026-12-18 13-26 Skryté číslo", backupName(call(null), zone))
    }

    /** Zálohu na Disku mohl někdo upravit; vadný termín nebo hlasitost nesmí po obnovení shodit seznam hovorů a úkolů. */
    @Test
    fun damagedBackupIsRepaired() {
        val text = """{"startedAt":1,"silent":true,"levels":"x,-20","tasks":[{"text":"A","due":"zítra","time":"9:00"},{"text":"B","due":"2026-12-21","time":"xx"}]}"""
        val backup = CallBackup.parse(text)!!
        assertEquals(listOf(null, "2026-12-21"), backup.tasks(1).map { it.due })
        assertEquals(listOf<String?>(null, null), backup.tasks(1).map { it.time })
        assertEquals(emptyList<Int>(), backup.levels!!.parseLevelsCsv())
    }

    @Test
    fun textHasSummaryTasksAndTranscript() {
        val text = backupText(
            call("Petr"), SummaryEntity(7, "Nabídka", "Shrnutí.", listOf("12 000 Kč")),
            listOf(TaskEntity(callId = 7, text = "Poslat fotku", owner = TaskOwner.ME, due = "2026-12-21", done = true)),
            listOf(phrase(0, true, "Dobrý den."), phrase(3000, false, "dépéhá", "DPH"), phrase(65_000, false, "mhm", unsure = true)), zone,
        )
        assertEquals(
            """
            Nabídka
            Petr, odchozí hovor 18. 12. 2026 13:26, délka 1:05

            Shrnutí.

            • 12 000 Kč

            Úkoly:
            • Já: Poslat fotku (21. 12. 2026)

            Přepis:
            0:00 Já: Dobrý den.
            0:03 Petr: DPH
            1:05 Petr: mhm (nejisté)
            """.trimIndent() + "\n",
            text,
        )
    }

    @Test
    fun transcriptAloneIsEnough() = assertEquals(
        "Petr, odchozí hovor 18. 12. 2026 13:26, délka 1:05\n\nPřepis:\n0:00 Já: Haló\n",
        backupText(call("Petr"), null, emptyList(), listOf(phrase(0, true, "Haló")), zone),
    )
}
