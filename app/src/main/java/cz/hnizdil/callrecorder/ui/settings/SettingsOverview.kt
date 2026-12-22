package cz.hnizdil.callrecorder.ui.settings

import cz.hnizdil.callrecorder.backup.BackupSettings
import cz.hnizdil.callrecorder.local.LocalModels
import cz.hnizdil.callrecorder.settings.Account
import cz.hnizdil.callrecorder.settings.AzureSettings
import cz.hnizdil.callrecorder.settings.RecordingSettings
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import cz.hnizdil.callrecorder.settings.SummaryService
import cz.hnizdil.callrecorder.settings.TranscriptService
import cz.hnizdil.callrecorder.settings.account
import cz.hnizdil.callrecorder.ui.counted

/** Stránky nastavení a jejich adresy v navigaci. */
enum class SettingsPage(val route: String) {
    RECORDING("settings/recording"), PROCESSING("settings/processing"), AZURE("settings/azure"), GEMINI("settings/gemini"), OPENAI("settings/openai"),
    BACKUP("settings/backup"), PROFILE("settings/profile"), PHONE("settings/phone"), ABOUT("settings/about"),
    DIRECT("settings/direct"), NOTICES("settings/notices"), PRIVACY("settings/privacy"), MODELS("settings/models"), SUMMARY_MODELS("settings/summary-models"),
}

/** Něco, kvůli čemu aplikace nedělá, co má, a stránka, kde se to napraví. */
data class Problem(val text: String, val page: SettingsPage)

/** Problémy od nejzávažnějšího. */
fun settingsProblems(
    missingSetup: Int, recording: RecordingSettings, azure: AzureSettings, backup: BackupSettings, failedBackups: Int, directStopped: Boolean = false,
    localReady: Boolean = false, directKeyExposed: Boolean = false, summaryReady: Boolean = false,
): List<Problem> = listOfNotNull(
    Problem("Telefon není plně nastavený", SettingsPage.PHONE).takeIf { missingSetup > 0 },
    Problem("Nahrávání je vypnuté", SettingsPage.RECORDING).takeIf { !recording.enabled },
    Problem("Přímý záznam hovoru neběží", SettingsPage.DIRECT).takeIf { recording.enabled && directStopped },
    Problem("Přímý záznam je potřeba jednou spustit znovu", SettingsPage.DIRECT).takeIf { directKeyExposed && !directStopped },
    Problem("Přepis nemá připojení k Azure", SettingsPage.PROCESSING)
        .takeIf { azure.transcribes && !azure.transcribesLocally && azure.autoTranscribe && !azure.isConfigured },
    Problem("Klíč k Azure neplatí", SettingsPage.AZURE).takeIf { azure.transcribes && azure.isConfigured && azure.rejectedKey == Account.AZURE },
    Problem("Klíč ke Gemini neplatí", SettingsPage.GEMINI).takeIf { azure.transcriptService == TranscriptService.GEMINI && azure.rejectedKey == Account.GEMINI },
    Problem("Klíč k OpenAI neplatí", SettingsPage.OPENAI).takeIf { azure.transcribes && azure.summaryService == SummaryService.OPENAI && azure.rejectedKey == Account.OPENAI },
    Problem("Shrnutí nemá připojení k OpenAI", SettingsPage.OPENAI).takeIf { azure.transcribes && azure.summaryService == SummaryService.OPENAI && azure.openAiKey.isEmpty() },
    Problem("Model pro přepis v telefonu není stažený", SettingsPage.MODELS).takeIf { azure.transcribesLocally && !localReady },
    Problem("Model pro shrnutí v telefonu není stažený", SettingsPage.SUMMARY_MODELS).takeIf { azure.transcribes && azure.summarizesInPhone && !summaryReady },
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

private fun azurePrice(s: AzureSettings) =
    "asi 0,10 USD za hodinu hovoru" + if (s.splitSides) ", u přímého záznamu s přepisem po stranách 0,20 USD" else ""

private const val SUMMARY_PRICE = "asi 0,05–0,10 USD za hodinu hovoru"

/** Co návrh kontaktu dělá a že u placené služby něco stojí. */
fun contactsText(s: AzureSettings) = "U čísla, které nemáte v kontaktech, se z přepisu zjistí jméno, firma a další údaje. Kontakt uložíte až vy." +
    if (s.summaryService.account != null) " Za každý takový hovor se zaplatí jeden dotaz navíc." else ""

private const val LUNA_PRICE = "méně než 0,01 USD za hodinu hovoru"

/** Co stojí shrnutí službou [service]; cenu jiného než výchozího modelu v Azure aplikace nezná. */
fun summaryCost(s: AzureSettings, service: SummaryService = s.summaryService): String =
    if (service == SummaryService.OPENAI) "Shrnutí stojí $LUNA_PRICE."
    else if (s.deployment == AzureSettings().deployment) "Shrnutí stojí $SUMMARY_PRICE." else "Cena shrnutí závisí na modelu ${s.deployment}."

private fun geminiPrice(s: AzureSettings) =
    "asi 0,19 USD za hodinu hovoru" + if (s.splitSides) ", u přímého záznamu s přepisem po stranách 0,38 USD" else ""

/** Volba Gemini: cena, kam nahrávky jdou a že sama nestačí. */
fun geminiText(s: AzureSettings): String = geminiPrice(s).replaceFirstChar(Char::uppercase) + ". Nahrávky dostane Google. Hovory od 15 minut přepíše Azure." +
    if (s.isConfigured) "" else " Potřebuje i připojený Azure."

/** Volba Azure: cena a kam nahrávky jdou. */
fun azureText(s: AzureSettings): String = azurePrice(s).replaceFirstChar(Char::uppercase) + ". Nahrávky se posílají do vašeho účtu Azure."

/** Kolik stojí přepis službou [service]. */
fun transcriptPrice(s: AzureSettings, service: TranscriptService): String = if (service == TranscriptService.GEMINI) geminiPrice(s) else azurePrice(s)

/** Kam jdou data při přepisu v telefonu; když shrnuje Azure, odchází z něj aspoň text, a záloha odesílá i nahrávky. */
fun inPhonePrivacy(s: AzureSettings, backup: BackupSettings): String {
    val summary = if (s.summarizesInCloud) ", text přepisu se kvůli shrnutí pošle do ${s.summaryService.label}" else ""
    return if (backup.enabled) "Nahrávky se kvůli přepisu nikam neposílají$summary. Záloha je ale ukládá na ${backup.service}." else "Nahrávky telefon neopustí$summary."
}

/** Kam jde text hovoru při shrnutí v telefonu. */
fun inPhoneSummaryPrivacy(backup: BackupSettings): String =
    if (backup.enabled && backup.includeText) "Text hovoru se kvůli shrnutí nikam neposílá, záloha ho ale ukládá na ${backup.service}." else "Text hovoru telefon neopustí."

/** Služby pro shrnutí, do kterých text odchází. */
val SummaryService.label: String get() = if (this == SummaryService.OPENAI) "OpenAI" else "Azure"

/** Volba OpenAI pro shrnutí: model, cena a co se posílá. */
const val LUNA_TEXT = "Model GPT-6 Luna, $LUNA_PRICE. Text přepisu se posílá do vašeho účtu OpenAI, bez jména a čísla z kontaktů."

/** Volba Azure pro shrnutí: model, cena a kam text jde. */
fun summaryText(s: AzureSettings): String = when {
    s.isConfigured && s.deployment != AzureSettings().deployment -> "Model ${s.deployment}. Text přepisu se posílá do vašeho účtu Azure."
    s.isConfigured -> "Model ${s.deployment}, $SUMMARY_PRICE. Text přepisu se posílá do vašeho účtu Azure."
    else -> "${SUMMARY_PRICE.replaceFirstChar(Char::uppercase)}. Text přepisu se posílá do vašeho účtu Azure."
}

/** Kdy budou doplněné hovory hotové. */
fun olderCallsWhen(s: AzureSettings): String = when {
    !s.transcribesLocally && s.summarizesInPhone ->
        "Přepisy budou za několik minut, shrnutí " + if (s.inPhoneWhenCharging) "se připraví, až bude telefon nabíjet." else "se připraví postupně v telefonu."
    !s.transcribesLocally -> "Během několika minut budou hotové."
    s.inPhoneWhenCharging -> "Přepíšou se, až bude telefon nabíjet."
    else -> "Přepíšou se postupně."
}

/** Co stojí doplnění starších hovorů; null, když nic nestojí nebo se bez připojení nic nespustí. */
fun olderCallsCost(s: AzureSettings): String? {
    if (s.transcribesLocally) {
        return if (s.summarizesInCloud) "Přepis v telefonu je zdarma. Text přepisu se pošle do ${s.summaryService.label}. ${summaryCost(s)}" else null
    }
    if (!s.isConfigured) {
        return if (s.summarizesInCloud) "Bez připojení k Azure se doplní jen shrnutí hotových přepisů. Text se pošle do ${s.summaryService.label}. ${summaryCost(s)}" else null
    }
    val summary = when {
        s.summaryService == SummaryService.OPENAI && s.summarizesInCloud -> "Text přepisu se pošle do OpenAI. ${summaryCost(s)}"
        s.summarizesInCloud -> summaryCost(s)
        s.summarizesInPhone -> "Shrnutí v telefonu je zdarma."
        else -> ""
    }
    val transcript = if (s.activeService == TranscriptService.GEMINI) "Gemini stojí ${geminiPrice(s)}" else "Azure stojí ${azurePrice(s)}"
    return "Doplnění je placené. Přepis přes $transcript. $summary".trim()
}

/** Bez klíče Gemini nejde; přepis v telefonu ani vypnutý přepis se tím nemění. */
fun AzureSettings.withoutGemini(): AzureSettings =
    copy(geminiKey = "", transcriptService = if (transcriptService == TranscriptService.GEMINI) TranscriptService.AZURE else transcriptService)

/** Bez klíče OpenAI shrnovat nemá; jiná služba se sama nevybere, text by šel jinam, než uživatel zvolil. */
fun AzureSettings.withoutOpenAi(): AzureSettings =
    copy(openAiKey = "", summaryService = if (summaryService == SummaryService.OPENAI) SummaryService.NONE else summaryService)

fun backupLine(s: BackupSettings, last: String?): String = when {
    !s.enabled && s.account.isNotEmpty() -> "${s.service} je připojený, záloha je vypnutá"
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
