package cz.hnizdil.callrecorder.ui.settings

import cz.hnizdil.callrecorder.backup.BackupSettings
import cz.hnizdil.callrecorder.i18n.counted
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.local.LocalModels
import cz.hnizdil.callrecorder.settings.Account
import cz.hnizdil.callrecorder.settings.AzureSettings
import cz.hnizdil.callrecorder.settings.RecordingSettings
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import cz.hnizdil.callrecorder.settings.SummaryService
import cz.hnizdil.callrecorder.settings.TranscriptService
import cz.hnizdil.callrecorder.settings.account

/** Stránky nastavení a jejich adresy v navigaci. */
enum class SettingsPage(val route: String) {
    RECORDING("settings/recording"), PROCESSING("settings/processing"), AZURE("settings/azure"), GEMINI("settings/gemini"), OPENAI("settings/openai"),
    BACKUP("settings/backup"), PROFILE("settings/profile"), LANGUAGE("settings/language"), PHONE("settings/phone"), ABOUT("settings/about"),
    DIRECT("settings/direct"), NOTICES("settings/notices"), PRIVACY("settings/privacy"), MODELS("settings/models"), SUMMARY_MODELS("settings/summary-models"),
}

/** Něco, kvůli čemu aplikace nedělá, co má, a stránka, kde se to napraví. */
data class Problem(val text: String, val page: SettingsPage)

/** Problémy od nejzávažnějšího. */
fun settingsProblems(
    missingSetup: Int, recording: RecordingSettings, azure: AzureSettings, backup: BackupSettings, failedBackups: Int, directStopped: Boolean = false,
    localReady: Boolean = false, directKeyExposed: Boolean = false, summaryReady: Boolean = false,
): List<Problem> = listOfNotNull(
    Problem(tr("Telefon není plně nastavený"), SettingsPage.PHONE).takeIf { missingSetup > 0 },
    Problem(tr("Nahrávání je vypnuté"), SettingsPage.RECORDING).takeIf { !recording.enabled },
    Problem(tr("Přímý záznam hovoru neběží"), SettingsPage.DIRECT).takeIf { recording.enabled && directStopped },
    Problem(tr("Přímý záznam je potřeba jednou spustit znovu"), SettingsPage.DIRECT).takeIf { directKeyExposed && !directStopped },
    Problem(tr("Přepis nemá připojení k Azure"), SettingsPage.PROCESSING)
        .takeIf { azure.transcribes && !azure.transcribesLocally && azure.autoTranscribe && !azure.isConfigured },
    Problem(tr("Klíč k Azure neplatí"), SettingsPage.AZURE).takeIf { azure.transcribes && azure.isConfigured && azure.rejectedKey == Account.AZURE },
    Problem(tr("Klíč ke Gemini neplatí"), SettingsPage.GEMINI).takeIf { azure.transcriptService == TranscriptService.GEMINI && azure.rejectedKey == Account.GEMINI },
    Problem(tr("Klíč k OpenAI neplatí"), SettingsPage.OPENAI).takeIf { azure.transcribes && azure.summaryService == SummaryService.OPENAI && azure.rejectedKey == Account.OPENAI },
    Problem(tr("Shrnutí nemá připojení k OpenAI"), SettingsPage.OPENAI).takeIf { azure.transcribes && azure.summaryService == SummaryService.OPENAI && azure.openAiKey.isEmpty() },
    Problem(tr("Model pro přepis v telefonu není stažený"), SettingsPage.MODELS).takeIf { azure.transcribesLocally && !localReady },
    Problem(tr("Model pro shrnutí v telefonu není stažený"), SettingsPage.SUMMARY_MODELS).takeIf { azure.transcribes && azure.summarizesInPhone && !summaryReady },
    (backup.problem ?: tr("Některé hovory nemají zálohu ({0})", failedBackups).takeIf { failedBackups > 0 })
        ?.takeIf { backup.enabled }?.let { Problem(it, SettingsPage.BACKUP) },
)

fun recordingLine(s: RecordingSettings): String = when {
    !s.enabled -> tr("Vypnuté")
    s.speakerMethod != SpeakerMethod.OFF -> tr("Zapnuté, s hlasitým odposlechem")
    s.maxCallVolume -> tr("Zapnuté, hlasitost na maximum")
    else -> tr("Zapnuté")
}

/** Gemini platí, jen když má klíč; jinak přepisuje Azure. */
val AzureSettings.activeService: TranscriptService
    get() = if (transcriptService == TranscriptService.GEMINI && geminiKey.isEmpty()) TranscriptService.AZURE else transcriptService

fun processingLine(s: AzureSettings, localReady: Boolean = false): String {
    if (!s.transcribes) return tr("Vypnuté, hovory se jen nahrávají")
    if (s.transcribesLocally) {
        val name = LocalModels.byId(s.localModel)?.name ?: return tr("V telefonu, model není vybraný")
        return if (localReady) tr("V telefonu, {0}", name) else tr("V telefonu, {0} se nestáhl", name)
    }
    if (!s.isConfigured) return tr("Nepřipojeno")
    val service = if (s.activeService == TranscriptService.GEMINI) "Gemini" else "Azure"
    return service + if (s.autoTranscribe) tr(", hned po hovoru") else tr(", jen na požádání")
}

private fun azurePrice(s: AzureSettings) =
    tr("asi 0,10 USD za hodinu hovoru") + if (s.splitSides) tr(", u přímého záznamu s přepisem po stranách 0,20 USD") else ""

private val SUMMARY_PRICE: String get() = tr("asi 0,05–0,10 USD za hodinu hovoru")

/** Co návrh kontaktu dělá a že u placené služby něco stojí. */
fun contactsText(s: AzureSettings) = tr("U čísla, které nemáte v kontaktech, se z přepisu zjistí jméno, firma a další údaje. Kontakt uložíte až vy.") +
    if (s.summaryService.account != null) tr(" Za každý takový hovor se zaplatí jeden dotaz navíc.") else ""

private val LUNA_PRICE: String get() = tr("méně než 0,01 USD za hodinu hovoru")

/** Co stojí shrnutí službou [service]; cenu jiného než výchozího modelu v Azure aplikace nezná. */
fun summaryCost(s: AzureSettings, service: SummaryService = s.summaryService): String =
    if (service == SummaryService.OPENAI) tr("Shrnutí stojí {0}.", LUNA_PRICE)
    else if (s.deployment == AzureSettings().deployment) tr("Shrnutí stojí {0}.", SUMMARY_PRICE) else tr("Cena shrnutí závisí na modelu {0}.", s.deployment)

private fun geminiPrice(s: AzureSettings) =
    tr("asi 0,19 USD za hodinu hovoru") + if (s.splitSides) tr(", u přímého záznamu s přepisem po stranách 0,38 USD") else ""

/** Volba Gemini: cena, kam nahrávky jdou a že sama nestačí. */
fun geminiText(s: AzureSettings): String = geminiPrice(s).replaceFirstChar(Char::uppercase) + tr(". Nahrávky dostane Google. Hovory od 15 minut přepíše Azure.") +
    if (s.isConfigured) "" else tr(" Potřebuje i připojený Azure.")

/** Volba Azure: cena a kam nahrávky jdou. */
fun azureText(s: AzureSettings): String = azurePrice(s).replaceFirstChar(Char::uppercase) + tr(". Nahrávky se posílají do vašeho účtu Azure.")

/** Kolik stojí přepis službou [service]. */
fun transcriptPrice(s: AzureSettings, service: TranscriptService): String = if (service == TranscriptService.GEMINI) geminiPrice(s) else azurePrice(s)

/** Kam jdou data při přepisu v telefonu; když shrnuje Azure, odchází z něj aspoň text, a záloha odesílá i nahrávky. */
fun inPhonePrivacy(s: AzureSettings, backup: BackupSettings): String {
    val summary = if (s.summarizesInCloud) tr(", text přepisu se kvůli shrnutí pošle do {0}", s.summaryService.label) else ""
    return if (backup.enabled) tr("Nahrávky se kvůli přepisu nikam neposílají{0}. Záloha je ale ukládá na {1}.", summary, backup.service) else tr("Nahrávky telefon neopustí{0}.", summary)
}

/** Kam jde text hovoru při shrnutí v telefonu. */
fun inPhoneSummaryPrivacy(backup: BackupSettings): String =
    if (backup.enabled && backup.includeText) tr("Text hovoru se kvůli shrnutí nikam neposílá, záloha ho ale ukládá na {0}.", backup.service) else tr("Text hovoru telefon neopustí.")

/** Služby pro shrnutí, do kterých text odchází. */
val SummaryService.label: String get() = if (this == SummaryService.OPENAI) "OpenAI" else "Azure"

/** Volba OpenAI pro shrnutí: model, cena a co se posílá. */
val LUNA_TEXT: String get() = tr("Model GPT-6 Luna, {0}. Text přepisu se posílá do vašeho účtu OpenAI, bez jména a čísla z kontaktů.", LUNA_PRICE)

/** Volba Azure pro shrnutí: model, cena a kam text jde. */
fun summaryText(s: AzureSettings): String = when {
    s.isConfigured && s.deployment != AzureSettings().deployment -> tr("Model {0}. Text přepisu se posílá do vašeho účtu Azure.", s.deployment)
    s.isConfigured -> tr("Model {0}, {1}. Text přepisu se posílá do vašeho účtu Azure.", s.deployment, SUMMARY_PRICE)
    else -> tr("{0}. Text přepisu se posílá do vašeho účtu Azure.", SUMMARY_PRICE.replaceFirstChar(Char::uppercase))
}

/** Kdy budou doplněné hovory hotové. */
fun olderCallsWhen(s: AzureSettings): String = when {
    !s.transcribesLocally && s.summarizesInPhone ->
        tr("Přepisy budou za několik minut, shrnutí ") + if (s.inPhoneWhenCharging) tr("se připraví, až bude telefon nabíjet.") else tr("se připraví postupně v telefonu.")
    !s.transcribesLocally -> tr("Během několika minut budou hotové.")
    s.inPhoneWhenCharging -> tr("Přepíšou se, až bude telefon nabíjet.")
    else -> tr("Přepíšou se postupně.")
}

/** Co stojí doplnění starších hovorů; null, když nic nestojí nebo se bez připojení nic nespustí. */
fun olderCallsCost(s: AzureSettings): String? {
    if (s.transcribesLocally) {
        return if (s.summarizesInCloud) tr("Přepis v telefonu je zdarma. Text přepisu se pošle do {0}. {1}", s.summaryService.label, summaryCost(s)) else null
    }
    if (!s.isConfigured) {
        return if (s.summarizesInCloud) tr("Bez připojení k Azure se doplní jen shrnutí hotových přepisů. Text se pošle do {0}. {1}", s.summaryService.label, summaryCost(s)) else null
    }
    val summary = when {
        s.summaryService == SummaryService.OPENAI && s.summarizesInCloud -> tr("Text přepisu se pošle do OpenAI. {0}", summaryCost(s))
        s.summarizesInCloud -> summaryCost(s)
        s.summarizesInPhone -> tr("Shrnutí v telefonu je zdarma.")
        else -> ""
    }
    val transcript = if (s.activeService == TranscriptService.GEMINI) tr("Gemini stojí {0}", geminiPrice(s)) else tr("Azure stojí {0}", azurePrice(s))
    return tr("Doplnění je placené. Přepis přes {0}. {1}", transcript, summary).trim()
}

/** Bez klíče Gemini nejde; přepis v telefonu ani vypnutý přepis se tím nemění. */
fun AzureSettings.withoutGemini(): AzureSettings =
    copy(geminiKey = "", transcriptService = if (transcriptService == TranscriptService.GEMINI) TranscriptService.AZURE else transcriptService)

/** Bez klíče OpenAI shrnovat nemá; jiná služba se sama nevybere, text by šel jinam, než uživatel zvolil. */
fun AzureSettings.withoutOpenAi(): AzureSettings =
    copy(openAiKey = "", summaryService = if (summaryService == SummaryService.OPENAI) SummaryService.NONE else summaryService)

fun backupLine(s: BackupSettings, last: String?): String = when {
    !s.enabled && s.account.isNotEmpty() -> tr("{0} je připojený, záloha je vypnutá", s.service)
    !s.enabled -> tr("Vypnutá")
    last != null -> tr("{0}, naposledy {1}", s.service, last)
    else -> tr("{0}, čeká na první hovor", s.service)
}

fun profileLine(s: AzureSettings): String {
    val words = s.vocabulary.size.takeIf { it > 0 }?.let { counted(it, "pojem", "pojmy", "pojmů") + tr(" ve slovníku") }
    return listOfNotNull(s.userName.ifBlank { null }, words).joinToString(", ").ifEmpty { tr("Nevyplněno") }
}

/** Co hlídá karta „Vše funguje“. */
fun workingParts(backup: BackupSettings, azure: AzureSettings): String {
    val parts = listOfNotNull(tr("Nahrávání"), tr("přepis").takeIf { azure.transcribes }, tr("záloha").takeIf { backup.enabled })
    return if (parts.size == 1) parts[0] else parts.dropLast(1).joinToString(", ") + tr(" i ") + parts.last()
}
