package cz.hnizdil.callrecorder.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.hnizdil.callrecorder.AppContainer
import cz.hnizdil.callrecorder.BuildConfig
import cz.hnizdil.callrecorder.direct.DirectSetup
import cz.hnizdil.callrecorder.direct.DirectState
import cz.hnizdil.callrecorder.settings.StepMode
import cz.hnizdil.callrecorder.settings.AzureSettings
import cz.hnizdil.callrecorder.local.Model
import cz.hnizdil.callrecorder.settings.AzureSettingsStore
import cz.hnizdil.callrecorder.settings.SettingsStore
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import cz.hnizdil.callrecorder.settings.TranscriptService
import cz.hnizdil.callrecorder.ui.components.ActionText
import cz.hnizdil.callrecorder.ui.components.AppIcons
import cz.hnizdil.callrecorder.ui.components.Badge
import cz.hnizdil.callrecorder.ui.components.EDGE
import cz.hnizdil.callrecorder.ui.components.Explanation
import cz.hnizdil.callrecorder.ui.components.FormPage
import cz.hnizdil.callrecorder.ui.components.Panel
import cz.hnizdil.callrecorder.ui.components.ProblemCard
import cz.hnizdil.callrecorder.ui.components.SectionTitle
import cz.hnizdil.callrecorder.ui.components.SettingRow
import cz.hnizdil.callrecorder.ui.components.SwitchRow
import cz.hnizdil.callrecorder.ui.counted
import cz.hnizdil.callrecorder.ui.momentLabel
import cz.hnizdil.callrecorder.ui.setup.SetupChecker
import cz.hnizdil.callrecorder.ui.setup.SetupItem
import cz.hnizdil.callrecorder.ui.tasks.rememberToday
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Rozcestník nastavení: nahoře, jestli vše funguje, pod tím jednotlivé části se současným stavem. */
@Composable
fun SettingsScreen(container: AppContainer, onOpen: (SettingsPage) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val direct by container.direct.state.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { scope.launch { container.direct.refresh() } }
    val recording = container.settingsStore.settings.collectAsStateWithLifecycle(null).value ?: return
    val azure = container.azureStore.settings.collectAsStateWithLifecycle(null).value ?: return
    val backup = container.backupStore.settings.collectAsStateWithLifecycle(null).value ?: return
    val app = container.appSettings.settings.collectAsStateWithLifecycle(null).value ?: return
    val privateContacts by container.contactRules.all.collectAsStateWithLifecycle(emptyList())
    val counts by remember { container.database.backupDao().observeCounts() }.collectAsStateWithLifecycle(null)
    val checker = remember { SetupChecker(context) }
    var missing by remember { mutableIntStateOf(checker.check().missing.size) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { missing = checker.check().missing.size }
    val today = rememberToday()
    val total = SetupItem.entries.size

    FormPage("Nastavení", onBack = null) {
        val problems = settingsProblems(
            missing, recording, azure, backup, counts?.failed ?: 0, container.direct.isSetUp && direct == DirectState.Off,
            directKeyExposed = direct == DirectState.Running && container.direct.keyExposed,
        )
        val missingModels = listOfNotNull(
            if (azure.localTranscript && !azure.transcriptModel.isReady()) azure.transcriptModel.title else null,
            if (azure.localSummary && !azure.summaryModel.isReady()) azure.summaryModel.title else null,
        )
        if (problems.isEmpty() && missingModels.isEmpty()) AllWorks(workingParts(backup, azure))
        problems.forEach { ProblemCard(it.text, "Vyřešit") { onOpen(it.page) } }
        if (missingModels.isNotEmpty()) ProblemCard("Chybí ${missingModels.joinToString(" a ")}", "Vybrat") { onOpen(SettingsPage.MODELS) }
        SettingRow("Nahrávání", recordingLine(recording), icon = AppIcons.Microphone, onClick = { onOpen(SettingsPage.RECORDING) })
        SettingRow("Přepis a shrnutí", processingLine(azure), icon = AppIcons.Document, onClick = { onOpen(SettingsPage.PROCESSING) })
        SettingRow(
            "Záloha", backupLine(backup, backup.lastBackupAt?.let { momentLabel(it, today) }),
            icon = AppIcons.CloudUpload, onClick = { onOpen(SettingsPage.BACKUP) },
        )
        SettingRow("Upozornění", noticesLine(app), icon = AppIcons.Bell, onClick = { onOpen(SettingsPage.NOTICES) })
        SettingRow("Soukromí", privacyLine(app, privateContacts.size), icon = AppIcons.Lock, onClick = { onOpen(SettingsPage.PRIVACY) })
        SettingRow("Moje jméno a slovník", profileLine(azure), icon = AppIcons.Person, onClick = { onOpen(SettingsPage.PROFILE) })
        SettingRow(
            "Oprávnění telefonu", "Hotovo ${total - missing} z $total",
            icon = AppIcons.Smartphone, onClick = { onOpen(SettingsPage.PHONE) },
        )
        SettingRow("O aplikaci", "Verze ${BuildConfig.VERSION_NAME} a co je nového", icon = AppIcons.Info, onClick = { onOpen(SettingsPage.ABOUT) })
    }
}

@Composable
private fun AllWorks(parts: String) = Panel {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(AppIcons.Done, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.padding(start = 14.dp)) {
            Text("Vše funguje", style = MaterialTheme.typography.titleMedium)
            Text(parts, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun RecordingPage(store: SettingsStore, direct: DirectSetup, onOpen: (SettingsPage) -> Unit, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val directState by direct.state.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { scope.launch { direct.refresh() } }
    val settings = store.settings.collectAsStateWithLifecycle(null).value ?: return
    FormPage("Nahrávání", onBack) {
        SwitchRow("Nahrávat hovory", "Každý hovor se nahraje sám, bez klepnutí.", settings.enabled) { on ->
            scope.launch { store.update { it.copy(enabled = on) } }
        }
        SettingRow("Přímý záznam hovoru", directLine(directState, direct.isSetUp), onClick = { onOpen(SettingsPage.DIRECT) })
        SectionTitle("Když nahrává jen mikrofon")
        SwitchRow("Hlasitost hovoru na maximum", "Jen s telefonem u ucha. Po hovoru se hlasitost vrátí.", settings.maxCallVolume) { on ->
            scope.launch { store.update { it.copy(maxCallVolume = on) } }
        }
        SwitchRow(
            "Zapínat hlasitý odposlech", "Na začátku hovoru za vás aplikace klepne na Reproduktor.", settings.speakerMethod != SpeakerMethod.OFF,
        ) { on ->
            scope.launch { store.update { it.copy(speakerMethod = if (on) SpeakerMethod.DIALER_CLICK else SpeakerMethod.OFF) } }
        }
    }
}

/** Kdo přepisuje, kdy, a doplnění starších hovorů. */
@Composable
fun ProcessingPage(container: AppContainer, onOpen: (SettingsPage) -> Unit, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val store = container.azureStore
    val settings = store.settings.collectAsStateWithLifecycle(null).value ?: return
    val transcriptReady = !settings.localTranscript || settings.transcriptModel.isReady()
    val summaryReady = !settings.localSummary || settings.summaryModel.isReady()
    fun save(change: (AzureSettings) -> AzureSettings) {
        scope.launch { withContext(NonCancellable) { store.update(change) } }
    }
    fun choose(service: TranscriptService) = save { it.copy(transcriptService = service) }
    FormPage("Přepis a shrnutí", onBack) {
        Explanation("Každý krok můžete spustit v detailu hovoru nebo zapnout automatické zpracování.")
        for (transcript in listOf(true, false)) {
            val mode = if (transcript) settings.transcriptMode else settings.summaryMode
            val model = if (transcript) settings.transcriptModel else settings.summaryModel
            val label = if (transcript) "Přepis" else "Shrnutí a úkoly"
            val service = if (transcript && settings.transcriptService == TranscriptService.GEMINI) "Gemini" else "Azure"
            val ready = if (transcript) transcriptReady else summaryReady
            val configured = if (transcript) settings.canTranscribe else settings.canSummarize
            val description = when (mode) {
                StepMode.OFF -> "Krok se nespustí ani automaticky."
                StepMode.LOCAL -> if (ready) model.title else "Chybí model · ${model.title}"
                StepMode.CLOUD -> when {
                    !configured -> "Chybí připojení · $service"
                    transcript -> "Nahrávku zpracuje $service."
                    else -> "Přepis se odešle do Azure."
                }
            }
            StepChoice(label, description, mode) { new ->
                save {
                    if (transcript) it.copy(transcriptMode = new, autoTranscribe = false)
                    else it.copy(summaryMode = new, autoSummary = false)
                }
            }
            if (mode == StepMode.LOCAL && !ready) {
                ActionText("Vybrat a stáhnout model", Modifier.padding(horizontal = EDGE)) { onOpen(SettingsPage.MODELS) }
            }
            val automatic = if (transcript) settings.autoTranscribe else settings.autoSummary
            if (mode != StepMode.OFF && ((ready && configured) || automatic)) {
                SwitchRow(if (transcript) "Přepsat po hovoru" else "Shrnout po přepisu",
                    when {
                        !ready || !configured -> "Pozastaveno do dokončení nastavení"
                        !automatic -> "Ručně v detailu hovoru"
                        !transcript && !settings.localSummary -> "Přepis se automaticky odešle do Azure."
                        else -> "Automaticky"
                    }, automatic) { on ->
                    save { if (transcript) it.copy(autoTranscribe = on) else it.copy(autoSummary = on) }
                }
            }
            if (transcript && mode == StepMode.LOCAL && model == Model.WHISPER) {
                SwitchRow("Rozpoznat jazyk", "Vypnutý přepínač zachová češtinu.", settings.whisperAutoLanguage) { on ->
                    save { it.copy(whisperAutoLanguage = on) }
                }
            }
        }
        if (settings.summaryMode != StepMode.OFF && settings.transcriptMode == StepMode.OFF) {
            Explanation("Shrnutí je dostupné jen u hovorů s hotovým přepisem.")
        }
        Explanation("Soukromé hovory zůstanou v telefonu. V detailu pro ně můžete jednorázově použít stažený model.")
        SettingRow("Místní modely", "Vybrat modely, stáhnout je nebo uvolnit místo", onClick = { onOpen(SettingsPage.MODELS) })
        if (settings.transcriptMode != StepMode.OFF) {
            SectionTitle("Nahrávka")
            SwitchRow("Přepisovat každou stranu zvlášť", if (settings.localTranscript) "U přímého záznamu rozliší vás a druhou stranu." else "U přímého záznamu pomůže rozlišit mluvčí. Placený přepis stojí dvojnásobek.", settings.splitSides) { on ->
                scope.launch { store.update { it.copy(splitSides = on) } }
            }
        }
        if (settings.transcriptMode == StepMode.CLOUD) {
            SectionTitle("Cloudový přepis")
            Column(Modifier.selectableGroup()) {
                ServiceOption(
                    "Azure", "Asi 0,10 USD za hodinu hovoru",
                    selected = settings.transcriptService == TranscriptService.AZURE, connected = settings.isConfigured,
                    onSelect = { choose(TranscriptService.AZURE) }, onConnect = { onOpen(SettingsPage.AZURE) },
                )
                ServiceOption(
                    "Gemini", "Asi 0,19 USD za hodinu. Nahrávky dostane Google. Hovory od 15 minut přepíše Azure.",
                    selected = settings.transcriptService == TranscriptService.GEMINI, connected = settings.geminiKey.isNotEmpty(),
                    onSelect = { choose(TranscriptService.GEMINI) }, onConnect = { onOpen(SettingsPage.GEMINI) },
                )
            }
        }
        if (settings.summaryMode == StepMode.CLOUD) {
            SettingRow("Cloudové shrnutí", if (settings.isConfigured) "Azure, ${settings.deployment}" else "Připojit Azure", onClick = { onOpen(SettingsPage.AZURE) })
        }
        if (settings.transcriptMode != StepMode.OFF || settings.summaryMode != StepMode.OFF) {
            OlderCalls(container, settings, transcriptReady && settings.canTranscribe, summaryReady && settings.canSummarize)
        }
    }
}

private val StepMode.label get() = when (this) {
    StepMode.LOCAL -> "V telefonu"
    StepMode.CLOUD -> "Cloud"
    StepMode.OFF -> "Vypnuto"
}

@Composable
private fun StepChoice(title: String, description: String, mode: StepMode, choose: (StepMode) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    SettingRow(title, description, onClick = { expanded = true }, trailing = {
        Box {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(mode.label, color = MaterialTheme.colorScheme.primary)
                Icon(AppIcons.Chevron, null, tint = MaterialTheme.colorScheme.primary)
            }
            DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                for (value in listOf(StepMode.LOCAL, StepMode.CLOUD, StepMode.OFF)) {
                    DropdownMenuItem(text = { Text(value.label) },
                        modifier = Modifier.semantics { selected = value == mode },
                        onClick = {
                            expanded = false
                            if (value != mode) choose(value)
                        })
                }
            }
        }
    })
}

@Composable
private fun ServiceOption(name: String, text: String, selected: Boolean, connected: Boolean, onSelect: () -> Unit, onConnect: () -> Unit) = Panel(
    Modifier.selectable(selected, role = Role.RadioButton, onClick = if (connected) onSelect else onConnect), selected,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected, onClick = null)
        Text(name, Modifier.weight(1f).padding(horizontal = 10.dp), style = MaterialTheme.typography.titleMedium)
        if (connected) Box(Modifier.clip(CircleShape).clickable(onClickLabel = "Upravit připojení", role = Role.Button, onClick = onConnect)) { Badge("Připojeno") }
        else ActionText("Připojit", onClick = onConnect)
    }
    Text(text, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Doplnění přepisů a shrnutí hovorů, které je nemají. Běží na pozadí. */
@Composable
private fun OlderCalls(container: AppContainer, settings: AzureSettings, enableT: Boolean, enableS: Boolean) {
    val scope = rememberCoroutineScope()
    if (!enableT && !enableS) return
    val missing by remember(settings, enableT, enableS) {
        container.database.summaryDao().observeMissingCount(settings.localTranscript, settings.localSummary, enableT, enableS)
    }.collectAsStateWithLifecycle(0)
    var message by remember(settings, enableT, enableS) { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val steps = when {
        enableT && enableS -> "přepis a shrnutí"
        enableT -> "přepis"
        else -> "shrnutí"
    }
    val state = message ?: if (missing == 0) "Pro vybrané kroky není co doplnit." else "${counted(missing, "hovor", "hovory", "hovorů")} · $steps"
    if (missing > 0) {
        if (enableT && !settings.localTranscript) Explanation(
            if (settings.transcriptService == TranscriptService.GEMINI) "Nahrávky se odešlou do Gemini, delší do Azure. Soukromé hovory se neodešlou."
            else "Nahrávky se odešlou do Azure. Soukromé hovory se neodešlou."
        )
        if (enableS && !settings.localSummary) Explanation("Přepisy se odešlou do Azure. Soukromé hovory se neodešlou.")
    }
    SettingRow("Doplnit starší hovory", state, trailing = {
        if (missing > 0) ActionText("Spustit", enabled = !busy) {
            busy = true
            scope.launch {
                message = when (val count = container.processMissing()) {
                    null -> "Nejdřív vyberte místní model nebo připojte službu."
                    else -> "Zařazeno: ${counted(count, "hovor", "hovory", "hovorů")}."
                }
                busy = false
            }
        }
    })
}

/** Údaje, které pomáhají přepisu a shrnutí. Ukládají se samy při psaní. */
@Composable
fun ProfilePage(store: AzureSettingsStore, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val settings = store.settings.collectAsStateWithLifecycle(null).value ?: return
    // Odchod ze stránky nesmí zahodit poslední písmeno.
    fun save(change: (AzureSettings) -> AzureSettings) = scope.launch { withContext(NonCancellable) { store.update(change) } }
    var name by rememberSaveable { mutableStateOf(settings.userName) }
    var word by rememberSaveable { mutableStateOf("") }
    fun add() {
        val added = word.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }
        word = ""
        if (added.isNotEmpty()) save { it.copy(vocabulary = (it.vocabulary + added).distinct()) }
    }
    FormPage("Moje jméno a slovník", onBack) {
        OutlinedTextField(
            name, { text -> name = text; save { it.copy(userName = text.trim()) } },
            Modifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 8.dp), label = { Text("Moje jméno") }, singleLine = true,
            supportingText = { Text("Shrnutí pak pozná, kdy se mluví o vás.") },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
        )
        SectionTitle("Slovník")
        Explanation("Jména, firmy a pojmy, které přepis jinak komolí. Posílají se službě, která hovory přepisuje.")
        OutlinedTextField(
            word, { word = it }, Modifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 8.dp),
            label = { Text("Nový pojem") }, singleLine = true,
            trailingIcon = { if (word.isNotBlank()) TextButton(::add) { Text("Přidat") } },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { add() }),
        )
        FlowRow(Modifier.padding(horizontal = EDGE), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            settings.vocabulary.forEach { item ->
                InputChip(
                    selected = false, onClick = { save { it.copy(vocabulary = it.vocabulary - item) } }, label = { Text(item) },
                    modifier = Modifier.semantics(mergeDescendants = true) {},
                    trailingIcon = { Icon(AppIcons.Close, "Odebrat", Modifier.size(18.dp)) },
                )
            }
        }
    }
}
