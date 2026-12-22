package cz.hnizdil.callrecorder.ui.settings

import cz.hnizdil.callrecorder.backup.BackupSettings
import cz.hnizdil.callrecorder.direct.DirectState
import cz.hnizdil.callrecorder.settings.AppSettings
import cz.hnizdil.callrecorder.settings.AzureSettings
import cz.hnizdil.callrecorder.settings.SummaryService
import cz.hnizdil.callrecorder.settings.StepMode
import cz.hnizdil.callrecorder.settings.RecordingSettings
import cz.hnizdil.callrecorder.settings.TranscriptService
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsOverviewTest {
    private val azure = AzureSettings("https://a.cognitiveservices.azure.com", "klic")
    private fun problems(
        missing: Int = 0, recording: RecordingSettings = RecordingSettings(), azure: AzureSettings = this.azure, backup: BackupSettings = BackupSettings(), failed: Int = 0,
    ) = settingsProblems(missing, recording, azure, backup, failed).map { it.page to it.text }

    @Test fun changingSummaryProviderRequiresNewConsentAndKeepsLocalTranscription() {
        val old = azure.copy(transcriptMode = StepMode.LOCAL, autoTranscribe = true, autoSummary = true, openAiKey = "test")
        val next = old.selectProcessing(false) { it.copy(summaryService = SummaryService.LUNA) }
        assertTrue(next.localTranscript && next.autoTranscribe && !next.autoSummary)
        assertTrue(next.canSummarize && next.processingPrivacy().contains("OpenAI"))
        assertTrue(processingLine(next).contains("GPT-6 Luna"))
        assertEquals(old, old.selectProcessing(false) { it.copy(summaryService = SummaryService.AZURE) })
        assertTrue(next.selectProcessing(true) { it.copy(transcriptMode = StepMode.OFF) }.autoTranscribe.not())
    }

    @Test
    fun workingAppHasNoProblems() {
        assertEquals(emptyList<Any>(), problems())
        assertEquals(emptyList<Any>(), problems(azure = AzureSettings(autoTranscribe = false)))
        assertEquals("vypnutá záloha nic nehlásí", emptyList<Any>(), problems(backup = BackupSettings(enabled = false, problem = "x")))
    }

    @Test
    fun mostSeriousProblemIsFirst() = assertEquals(
        listOf(
            SettingsPage.PHONE to "Telefon není plně nastavený",
            SettingsPage.RECORDING to "Nahrávání je vypnuté",
            SettingsPage.AZURE to "Přepis nemá připojení k Azure",
            SettingsPage.BACKUP to "Přihlaste se znovu ke Google Disku",
        ),
        problems(2, RecordingSettings(enabled = false), AzureSettings(autoTranscribe = true, transcriptMode = StepMode.CLOUD), BackupSettings(enabled = true, problem = "Přihlaste se znovu ke Google Disku")),
    )

    @Test
    fun callsWithoutBackupAreReported() {
        val on = BackupSettings(enabled = true)
        assertEquals(listOf(SettingsPage.BACKUP to "Některé hovory nemají zálohu (2)"), problems(backup = on, failed = 2))
        assertEquals("příčina je důležitější než počet", listOf(SettingsPage.BACKUP to "x"), problems(backup = on.copy(problem = "x"), failed = 2))
        assertEquals(emptyList<Any>(), problems(failed = 2))
    }

    @Test
    fun rowsDescribeCurrentChoice() {
        assertEquals("Azure → Azure", processingLine(azure))
        assertEquals("Gemini → Azure", processingLine(azure.copy(transcriptService = TranscriptService.GEMINI, geminiKey = "k")))
        assertEquals("Nepřipojeno → Azure", processingLine(azure.copy(transcriptService = TranscriptService.GEMINI, autoTranscribe = false)))
        assertEquals("Vypnuto", processingLine(AzureSettings()))
        assertEquals("Nepřipojeno", processingLine(AzureSettings(transcriptMode = StepMode.CLOUD)))
        assertEquals("Jen přepis · Azure", processingLine(azure.copy(summaryMode = StepMode.OFF)))
        assertEquals("Vypnutá", backupLine(BackupSettings(), null))
        assertEquals("Google Disk, naposledy dnes 13:31", backupLine(BackupSettings(enabled = true), "dnes 13:31"))
        assertEquals("Google Disk, čeká na první hovor", backupLine(BackupSettings(enabled = true), null))
        assertEquals("Jan, 2 pojmy ve slovníku", profileLine(azure.copy(userName = "Jan", vocabulary = listOf("a", "b"))))
        assertEquals("Nevyplněno", profileLine(azure))
    }

    @Test
    fun recordingWithoutTranscriptsNeedsNoService() {
        val off = azure.copy(transcriptMode = StepMode.OFF, summaryMode = StepMode.OFF)
        assertEquals(emptyList<Any>(), problems(azure = off))
        assertEquals("Vypnuto", processingLine(off))
        assertEquals("klíč Gemini nic nezapne", "Vypnuto", processingLine(off.copy(transcriptService = TranscriptService.GEMINI, geminiKey = "k")))
        assertEquals("Nahrávání", workingParts(BackupSettings(), off))
        assertEquals("Nahrávání, záloha", workingParts(BackupSettings(enabled = true), off))
        assertEquals("Nahrávání, přepis, shrnutí, záloha", workingParts(BackupSettings(enabled = true), azure))
    }

    @Test
    fun stoppedDirectRecordingIsReported() {
        fun pages(recording: RecordingSettings) = settingsProblems(0, recording, azure, BackupSettings(), 0, directStopped = true).map { it.page }
        assertEquals(listOf(SettingsPage.DIRECT), pages(RecordingSettings()))
        assertEquals("vypnuté nahrávání je závažnější", listOf(SettingsPage.RECORDING), pages(RecordingSettings(enabled = false)))
        assertEquals("Neběží, spusťte ho znovu", directLine(DirectState.Off, used = true))
        assertEquals("Vypnutý", directLine(DirectState.Off, used = false))
        assertEquals("Běží", directLine(DirectState.Running, used = true))
    }

    @Test
    fun noticesAndPrivacyDescribeThemselves() {
        assertEquals("Přehled úkolů v 8:00, kdo volá", noticesLine(AppSettings()))
        assertEquals("Kdo volá", noticesLine(AppSettings(reminders = false)))
        assertEquals("Vypnuté", noticesLine(AppSettings(reminders = false, callerCard = false)))
        assertEquals("Zámek, soukromé kontakty, mazání nahrávek", privacyLine(AppSettings(), 0))
        assertEquals("Zamčená aplikace, 2 soukromé kontakty, mazání nahrávek po roce", privacyLine(AppSettings(locked = true, keepAudioDays = 365), 2))
    }

    @Test
    fun exposedDirectKeyAsksForRestart() {
        val problems = settingsProblems(0, RecordingSettings(), AzureSettings(), BackupSettings(), 0, directKeyExposed = true).map { it.text }
        assertTrue("Přímý záznam je potřeba jednou spustit znovu" in problems)
        assertTrue(settingsProblems(0, RecordingSettings(), AzureSettings(), BackupSettings(), 0).none { "znovu" in it.text })
    }
}
