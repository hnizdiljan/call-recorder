package cz.hnizdil.callrecorder.ui.settings

import cz.hnizdil.callrecorder.backup.BackupSettings
import cz.hnizdil.callrecorder.direct.DirectState
import cz.hnizdil.callrecorder.local.LocalModels
import cz.hnizdil.callrecorder.settings.Account
import cz.hnizdil.callrecorder.settings.AppSettings
import cz.hnizdil.callrecorder.settings.AzureSettings
import cz.hnizdil.callrecorder.settings.RecordingSettings
import cz.hnizdil.callrecorder.settings.SummaryService
import cz.hnizdil.callrecorder.settings.TranscriptService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsOverviewTest {
    private val azure = AzureSettings("https://a.cognitiveservices.azure.com", "klic")
    private fun problems(
        missing: Int = 0, recording: RecordingSettings = RecordingSettings(), azure: AzureSettings = this.azure, backup: BackupSettings = BackupSettings(), failed: Int = 0,
    ) = settingsProblems(missing, recording, azure, backup, failed).map { it.page to it.text }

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
            SettingsPage.PROCESSING to "Přepis nemá připojení k Azure",
            SettingsPage.BACKUP to "Přihlaste se znovu ke Google Disku",
        ),
        problems(2, RecordingSettings(enabled = false), AzureSettings(), BackupSettings(enabled = true, problem = "Přihlaste se znovu ke Google Disku")),
    )

    @Test
    fun rejectedKeyIsReportedWhereItCanBeFixed() {
        assertEquals(listOf(SettingsPage.AZURE to "Klíč k Azure neplatí"), problems(azure = azure.copy(rejectedKey = Account.AZURE)))
        val gemini = azure.copy(transcriptService = TranscriptService.GEMINI, geminiKey = "k", rejectedKey = Account.GEMINI)
        assertEquals(listOf(SettingsPage.GEMINI to "Klíč ke Gemini neplatí"), problems(azure = gemini))
        assertEquals("Gemini se nepoužívá", emptyList<Any>(), problems(azure = gemini.copy(transcriptService = TranscriptService.AZURE)))
    }

    @Test
    fun callsWithoutBackupAreReported() {
        val on = BackupSettings(enabled = true)
        assertEquals(listOf(SettingsPage.BACKUP to "Některé hovory nemají zálohu (2)"), problems(backup = on, failed = 2))
        assertEquals("příčina je důležitější než počet", listOf(SettingsPage.BACKUP to "x"), problems(backup = on.copy(problem = "x"), failed = 2))
        assertEquals(emptyList<Any>(), problems(failed = 2))
    }

    @Test
    fun rowsDescribeCurrentChoice() {
        assertEquals("Azure, hned po hovoru", processingLine(azure))
        assertEquals("Gemini, hned po hovoru", processingLine(azure.copy(transcriptService = TranscriptService.GEMINI, geminiKey = "k")))
        assertEquals("Azure, jen na požádání", processingLine(azure.copy(transcriptService = TranscriptService.GEMINI, autoTranscribe = false)))
        assertEquals("Nepřipojeno", processingLine(AzureSettings()))
        assertEquals("Vypnutá", backupLine(BackupSettings(), null))
        assertEquals("Google Disk je připojený, záloha je vypnutá", backupLine(BackupSettings(account = "jan@example.com"), null))
        assertEquals("Google Disk, naposledy dnes 13:31", backupLine(BackupSettings(enabled = true), "dnes 13:31"))
        assertEquals("Google Disk, čeká na první hovor", backupLine(BackupSettings(enabled = true), null))
        assertEquals("Jan, 2 pojmy ve slovníku", profileLine(azure.copy(userName = "Jan", vocabulary = listOf("a", "b"))))
        assertEquals("Nevyplněno", profileLine(azure))
    }

    @Test
    fun recordingWithoutTranscriptsNeedsNoService() {
        val off = AzureSettings(transcriptService = TranscriptService.NONE)
        assertEquals(emptyList<Any>(), problems(azure = off))
        assertEquals("Vypnuté, hovory se jen nahrávají", processingLine(off))
        assertEquals("klíč Gemini nic nezapne", TranscriptService.NONE, azure.copy(transcriptService = TranscriptService.NONE, geminiKey = "k").activeService)
        assertEquals("Nahrávání", workingParts(BackupSettings(), off))
        assertEquals("Nahrávání i záloha", workingParts(BackupSettings(enabled = true), off))
        assertEquals("Nahrávání, přepis i záloha", workingParts(BackupSettings(enabled = true), azure))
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

    /** Kdo volí službu, musí vědět, kolik stojí a kam data jdou. */
    @Test
    fun servicesSayPriceAndWhereDataGo() {
        assertEquals("Asi 0,10 USD za hodinu hovoru. Nahrávky se posílají do vašeho účtu Azure.", azureText(azure.copy(splitSides = false)))
        assertTrue("0,20 USD" in azureText(azure))
        val off = BackupSettings()
        val on = BackupSettings(enabled = true)
        assertEquals("Nahrávky telefon neopustí.", inPhonePrivacy(AzureSettings(), off))
        assertTrue("pošle do Azure" in inPhonePrivacy(azure, off))
        assertEquals("Nahrávky telefon neopustí.", inPhonePrivacy(azure.copy(summaryService = SummaryService.LOCAL), off))
        assertFalse("záloha nahrávky odesílá", "neopustí" in inPhonePrivacy(AzureSettings(), on))
        assertTrue("Záloha je ale ukládá na Google Disk" in inPhonePrivacy(AzureSettings(), on))
        assertEquals("Text hovoru telefon neopustí.", inPhoneSummaryPrivacy(off))
        assertFalse("neopustí" in inPhoneSummaryPrivacy(on))
        assertEquals("cenu cizího modelu aplikace nezná", "Model vlastni. Text přepisu se posílá do vašeho účtu Azure.", summaryText(azure.copy(deployment = "vlastni")))
        assertEquals("Model gpt-6.2-sol, asi 0,05–0,10 USD za hodinu hovoru. Text přepisu se posílá do vašeho účtu Azure.", summaryText(azure))
        assertEquals("Asi 0,05–0,10 USD za hodinu hovoru. Text přepisu se posílá do vašeho účtu Azure.", summaryText(AzureSettings()))
    }

    @Test
    fun olderCallsAskOnlyWhenPaid() {
        assertTrue("0,10 USD" in olderCallsCost(azure)!!)
        assertTrue("0,19 USD" in olderCallsCost(azure.copy(transcriptService = TranscriptService.GEMINI, geminiKey = "k"))!!)
        assertTrue("obě strany stojí dvakrát tolik i u Gemini", "0,38 USD" in olderCallsCost(azure.copy(transcriptService = TranscriptService.GEMINI, geminiKey = "k"))!!)
        assertTrue("shrnutí je placené i u přepisu v telefonu", "do Azure" in olderCallsCost(azure.copy(transcriptService = TranscriptService.LOCAL))!!)
        assertNull(olderCallsCost(AzureSettings(transcriptService = TranscriptService.LOCAL)))
        assertNull("bez připojení se nic nespustí", olderCallsCost(AzureSettings()))
        val local = azure.copy(summaryService = SummaryService.LOCAL)
        assertTrue("Shrnutí v telefonu je zdarma." in olderCallsCost(local)!!)
        assertNull("v telefonu je zdarma obojí", olderCallsCost(local.copy(transcriptService = TranscriptService.LOCAL)))
    }

    @Test
    fun openAiSaysPriceRecipientAndProblems() {
        val luna = azure.copy(summaryService = SummaryService.OPENAI, openAiKey = "sk")
        assertEquals(emptyList<Any>(), problems(azure = luna))
        assertEquals(listOf(SettingsPage.OPENAI to "Klíč k OpenAI neplatí"), problems(azure = luna.copy(rejectedKey = Account.OPENAI)))
        assertEquals(listOf(SettingsPage.OPENAI to "Shrnutí nemá připojení k OpenAI"), problems(azure = luna.copy(openAiKey = "")))
        val phone = AzureSettings(transcriptService = TranscriptService.LOCAL, summaryService = SummaryService.OPENAI, openAiKey = "sk")
        assertTrue("pošle do OpenAI" in inPhonePrivacy(phone, BackupSettings()))
        assertEquals("Přepis v telefonu je zdarma. Text přepisu se pošle do OpenAI. Shrnutí stojí méně než 0,01 USD za hodinu hovoru.", olderCallsCost(phone))
        assertTrue("do OpenAI" in olderCallsCost(luna)!! && "0,05" !in olderCallsCost(luna)!!)
        val alone = AzureSettings(openAiKey = "k", summaryService = SummaryService.OPENAI)
        assertTrue("i bez Azure se před placením ptá", "jen shrnutí" in olderCallsCost(alone)!!)
        assertEquals("text se sám nepřesměruje do Azure", SummaryService.NONE, luna.withoutOpenAi().summaryService)
        assertEquals(SummaryService.AZURE, luna.copy(summaryService = SummaryService.AZURE).withoutOpenAi().summaryService)
    }

    /** Odebrání klíče Gemini nesmí hovory přepisované v telefonu začít posílat do Azure. */
    @Test
    fun removingGeminiKeyKeepsOtherServices() {
        val gemini = azure.copy(geminiKey = "k")
        fun after(service: TranscriptService) = gemini.copy(transcriptService = service).withoutGemini()
        assertEquals("", after(TranscriptService.GEMINI).geminiKey)
        assertEquals(TranscriptService.AZURE, after(TranscriptService.GEMINI).transcriptService)
        assertEquals(TranscriptService.LOCAL, after(TranscriptService.LOCAL).transcriptService)
        assertEquals(TranscriptService.NONE, after(TranscriptService.NONE).transcriptService)
    }

    @Test
    fun restoreAndModelTextsAreAccurate() {
        assertEquals(listOf("Zbývá 1 hovor", "Zbývají 3 hovory", "Zbývá 5 hovorů"), listOf(1, 3, 5).map(::restoreLeftText))
        val model = LocalModels.transcripts.first()
        assertEquals("Přepis v telefonu bez něj nepůjde. Pro další použití ho budete muset znovu stáhnout (${sizeLabel(model.bytes)}).", deleteModelText(model, chosen = true))
        assertEquals("Pro další použití ho budete muset znovu stáhnout (${sizeLabel(model.bytes)}).", deleteModelText(model, chosen = false))
    }

    @Test
    fun exposedDirectKeyAsksForRestart() {
        val problems = settingsProblems(0, RecordingSettings(), AzureSettings(), BackupSettings(), 0, directKeyExposed = true).map { it.text }
        assertTrue("Přímý záznam je potřeba jednou spustit znovu" in problems)
        assertTrue(settingsProblems(0, RecordingSettings(), AzureSettings(), BackupSettings(), 0).none { "znovu" in it.text })
    }
}
