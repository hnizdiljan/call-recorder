package cz.hnizdil.callrecorder.ui.settings

import cz.hnizdil.callrecorder.backup.BackupSettings
import cz.hnizdil.callrecorder.settings.AzureSettings
import cz.hnizdil.callrecorder.settings.RecordingSettings
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import cz.hnizdil.callrecorder.local.LocalModels
import cz.hnizdil.callrecorder.settings.TranscriptService
import cz.hnizdil.callrecorder.ui.counted

/** Stránky nastavení a jejich adresy v navigaci. */
enum class SettingsPage(val route: String) {
    RECORDING("settings/recording"), PROCESSING("settings/processing"), AZURE("settings/azure"), GEMINI("settings/gemini"),
    BACKUP("settings/backup"), PROFILE("settings/profile"), PHONE("settings/phone"), ABOUT("settings/about"),
    DIRECT("settings/direct"), NOTICES("settings/notices"), PRIVACY("settings/privacy"), MODELS("settings/models"),
}

/** Něco, kvůli čemu aplikace nedělá, co má, a stránka, kde se to napraví. */
data class Problem(val text: String, val page: SettingsPage)

/** Problémy od nejzávažnějšího. */
fun settingsProblems(
    missingSetup: Int, recording: RecordingSettings, azure: AzureSettings, backup: BackupSettings, failedBackups: Int, directStopped: Boolean = false,
    localReady: Boolean = false, directKeyExposed: Boolean = false,
): List<Problem> = listOfNotNull(
    Problem("Telefon není plně nastavený", SettingsPage.PHONE).takeIf { missingSetup > 0 },
    Problem("Nahrávání je vypnuté", SettingsPage.RECORDING).takeIf { !recording.enabled },
    Problem("Přímý záznam hovoru neběží", SettingsPage.DIRECT).takeIf { recording.enabled && directStopped },
    Problem("Přímý záznam je potřeba jednou spustit znovu", SettingsPage.DIRECT).takeIf { directKeyExposed && !directStopped },
    Problem("Přepis nemá připojení k Azure", SettingsPage.PROCESSING)
        .takeIf { azure.transcribes && !azure.transcribesLocally && azure.autoTranscribe && !azure.isConfigured },
    Problem("Model pro přepis v telefonu není stažený", SettingsPage.MODELS).takeIf { azure.transcribesLocally && !localReady },
    (backup.problem ?: "Některé hovory nemají zálohu ($failedBackups)".takeIf { failedBackups > 0 })
        ?.takeIf { backup.enabled }?.let { Problem(it, SettingsPage.BACKUP) },
)

fun recordingLine(s: RecordingSettings): String = when {
    !s.enabled -> "Vypnuté"
    s.speakerMethod != SpeakerMethod.OFF -> "Zapnuté, s hlasitým odposlechem"
    s.maxCallVolume -> "Zapnuté, hlasitost na maximum"
    else -> "Zapnuté"
}

/** Gemini platí, jen když má klíč; jinak přepisuje Azure. */
val AzureSettings.activeService: TranscriptService
    get() = if (transcriptService == TranscriptService.GEMINI && geminiKey.isEmpty()) TranscriptService.AZURE else transcriptService

fun processingLine(s: AzureSettings, localReady: Boolean = false): String {
    if (!s.transcribes) return "Vypnuté, hovory se jen nahrávají"
    if (s.transcribesLocally) {
        val name = LocalModels.byId(s.localModel)?.name ?: return "V telefonu, model není vybraný"
        return if (localReady) "V telefonu, $name" else "V telefonu, $name se nestáhl"
    }
    if (!s.isConfigured) return "Nepřipojeno"
    val service = if (s.activeService == TranscriptService.GEMINI) "Gemini" else "Azure"
    return service + if (s.autoTranscribe) ", hned po hovoru" else ", jen na požádání"
}

fun backupLine(s: BackupSettings, last: String?): String = when {
    !s.enabled -> "Vypnutá"
    last != null -> "${s.service}, naposledy $last"
    else -> "${s.service}, čeká na první hovor"
}

fun profileLine(s: AzureSettings): String {
    val words = s.vocabulary.size.takeIf { it > 0 }?.let { counted(it, "pojem", "pojmy", "pojmů") + " ve slovníku" }
    return listOfNotNull(s.userName.ifBlank { null }, words).joinToString(", ").ifEmpty { "Nevyplněno" }
}

/** Co hlídá karta „Vše funguje“. */
fun workingParts(backup: BackupSettings, azure: AzureSettings): String {
    val parts = listOfNotNull("Nahrávání", "přepis".takeIf { azure.transcribes }, "záloha".takeIf { backup.enabled })
    return if (parts.size == 1) parts[0] else parts.dropLast(1).joinToString(", ") + " i " + parts.last()
}
