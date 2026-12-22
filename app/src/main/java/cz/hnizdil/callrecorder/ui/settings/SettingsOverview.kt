package cz.hnizdil.callrecorder.ui.settings

import cz.hnizdil.callrecorder.backup.BackupSettings
import cz.hnizdil.callrecorder.settings.StepMode
import cz.hnizdil.callrecorder.settings.AzureSettings
import cz.hnizdil.callrecorder.settings.RecordingSettings
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import cz.hnizdil.callrecorder.settings.TranscriptService
import cz.hnizdil.callrecorder.ui.counted

/** Stránky nastavení a jejich adresy v navigaci. */
enum class SettingsPage(val route: String) {
    MODELS("settings/models"), TRANSCRIPT_PICKER("settings/transcript"), SUMMARY_PICKER("settings/summary"),
    RECORDING("settings/recording"), PROCESSING("settings/processing"), AZURE("settings/azure"), GEMINI("settings/gemini"), OPENAI("settings/openai"),
    BACKUP("settings/backup"), PROFILE("settings/profile"), PHONE("settings/phone"), ABOUT("settings/about"),
    DIRECT("settings/direct"), NOTICES("settings/notices"), PRIVACY("settings/privacy"),
}

/** Něco, kvůli čemu aplikace nedělá, co má, a stránka, kde se to napraví. */
data class Problem(val text: String, val page: SettingsPage)

/** Problémy od nejzávažnějšího. */
fun settingsProblems(
    missingSetup: Int, recording: RecordingSettings, azure: AzureSettings, backup: BackupSettings, failedBackups: Int, directStopped: Boolean = false,
    directKeyExposed: Boolean = false,
): List<Problem> = listOfNotNull(
    Problem("Telefon není plně nastavený", SettingsPage.PHONE).takeIf { missingSetup > 0 },
    Problem("Nahrávání je vypnuté", SettingsPage.RECORDING).takeIf { !recording.enabled },
    Problem("Přímý záznam hovoru neběží", SettingsPage.DIRECT).takeIf { recording.enabled && directStopped },
    Problem("Přímý záznam je potřeba jednou spustit znovu", SettingsPage.DIRECT).takeIf { directKeyExposed && !directStopped },
    (if (azure.transcriptService == TranscriptService.GEMINI) Problem("Přepis nemá připojení ke Gemini", SettingsPage.GEMINI)
    else Problem("Přepis nemá připojení k Azure", SettingsPage.AZURE))
        .takeIf { azure.transcriptMode == StepMode.CLOUD && azure.autoTranscribe && !azure.canTranscribe },
    (if (azure.usesLuna) Problem("Chybí klíč OpenAI pro shrnutí", SettingsPage.OPENAI)
    else Problem("Shrnutí nemá připojení k Azure", SettingsPage.AZURE)).takeIf { azure.summaryMode == StepMode.CLOUD && azure.autoSummary && !azure.canSummarize },
    (backup.problem ?: "Některé hovory nemají zálohu ($failedBackups)".takeIf { failedBackups > 0 })
        ?.takeIf { backup.enabled }?.let { Problem(it, SettingsPage.BACKUP) },
)

fun recordingLine(s: RecordingSettings): String = when {
    !s.enabled -> "Vypnuté"
    s.speakerMethod != SpeakerMethod.OFF -> "Zapnuté, s hlasitým odposlechem"
    s.maxCallVolume -> "Zapnuté, hlasitost na maximum"
    else -> "Zapnuté"
}

fun processingLine(s: AzureSettings): String {
    if (s.transcriptMode == StepMode.OFF && s.summaryMode == StepMode.OFF) return "Vypnuto"
    if (!s.canTranscribe && !s.canSummarize) return "Nepřipojeno"
    val transcript = if (!s.canTranscribe) "Nepřipojeno" else if (s.localTranscript) s.transcriptModel.title else if (s.transcriptService == TranscriptService.GEMINI) "Gemini" else "Azure"
    val summary = if (!s.canSummarize) "Nepřipojeno" else if (s.localSummary) s.summaryModel.title else s.summaryService.label
    if (s.transcriptMode == StepMode.OFF) return "Jen shrnutí · $summary"
    if (s.summaryMode == StepMode.OFF) return "Jen přepis · $transcript"
    return "$transcript → $summary"
}

fun backupLine(s: BackupSettings, last: String?): String = when {
    !s.enabled -> "Vypnutá"
    last != null -> "Google Disk, naposledy $last"
    else -> "Google Disk, čeká na první hovor"
}

fun profileLine(s: AzureSettings): String {
    val words = s.vocabulary.size.takeIf { it > 0 }?.let { counted(it, "pojem", "pojmy", "pojmů") + " ve slovníku" }
    return listOfNotNull(s.userName.ifBlank { null }, words).joinToString(", ").ifEmpty { "Nevyplněno" }
}

/** Co hlídá karta „Vše funguje“. */
fun workingParts(backup: BackupSettings, settings: AzureSettings) = listOfNotNull(
    "Nahrávání", "přepis".takeIf { settings.canTranscribe }, "shrnutí".takeIf { settings.canSummarize },
    "záloha".takeIf { backup.enabled },
).joinToString(", ")
