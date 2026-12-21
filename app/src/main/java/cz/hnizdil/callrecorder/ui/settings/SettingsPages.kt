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
import cz.hnizdil.callrecorder.backup.BackupSettings
import cz.hnizdil.callrecorder.direct.DirectSetup
import cz.hnizdil.callrecorder.direct.DirectState
import cz.hnizdil.callrecorder.local.DownloadState
import cz.hnizdil.callrecorder.settings.AppSettings
import cz.hnizdil.callrecorder.settings.AzureSettings
import cz.hnizdil.callrecorder.settings.AzureSettingsStore
import cz.hnizdil.callrecorder.settings.RecordingSettings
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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class SettingsScreenState(
    val recording: RecordingSettings,
    val azure: AzureSettings,
    val backup: BackupSettings,
    val app: AppSettings,
    val privateContactsCount: Int = 0,
    val failedBackups: Int = 0,
    val direct: DirectState = DirectState.Unknown,
    val downloads: Map<String, DownloadState> = emptyMap(),
)

/** Rozcestník nastavení: nahoře, jestli vše funguje, pod tím jednotlivé části se současným stavem. */
@Composable
fun SettingsScreen(container: AppContainer, onOpen: (SettingsPage) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val checker = remember { SetupChecker(context) }
    var missing by remember { mutableIntStateOf(checker.check().missing.size) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        scope.launch { container.direct.refresh() }
        missing = checker.check().missing.size
    }
    val state = remember(container) {
        combine(
            combine(
                container.settingsStore.settings,
                container.azureStore.settings,
                container.backupStore.settings,
                container.appSettings.settings,
            ) { recording, azure, backup, app ->
                SettingsScreenState(recording, azure, backup, app)
            },
            container.contactRules.all.map { it.size }.distinctUntilChanged(),
            container.database.backupDao().observeCounts().map { it.failed }.distinctUntilChanged(),
            container.direct.state,
            container.modelDownloads.states.onStart { emit(emptyMap()) }.distinctUntilChanged(),
        ) { base, privateContactsCount, failedBackups, direct, downloads ->
            base.copy(
                privateContactsCount = privateContactsCount,
                failedBackups = failedBackups,
                direct = direct,
                downloads = downloads,
            )
        }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(null).value ?: return
    val today = rememberToday()
    val total = SetupItem.entries.size

    FormPage("Nastavení", onBack = null) {
        val localReady = remember(state.downloads, state.azure.localModel) { container.modelStore.isReady(state.azure.localModel) }
        val problems = settingsProblems(
            missing, state.recording, state.azure, state.backup, state.failedBackups, container.direct.isSetUp && state.direct == DirectState.Off, localReady,
            directKeyExposed = state.direct == DirectState.Running && container.direct.keyExposed,
        )
        if (problems.isEmpty()) AllWorks(workingParts(state.backup, state.azure)) else problems.forEach { ProblemCard(it.text, "Vyřešit") { onOpen(it.page) } }
        SettingRow("Nahrávání", recordingLine(state.recording), icon = AppIcons.Microphone, onClick = { onOpen(SettingsPage.RECORDING) })
        SettingRow("Přepis a shrnutí", processingLine(state.azure, localReady), icon = AppIcons.Document, onClick = { onOpen(SettingsPage.PROCESSING) })
        SettingRow(
            "Záloha", backupLine(state.backup, state.backup.lastBackupAt?.let { momentLabel(it, today) }),
            icon = AppIcons.CloudUpload, onClick = { onOpen(SettingsPage.BACKUP) },
        )
        SettingRow("Upozornění", noticesLine(state.app), icon = AppIcons.Bell, onClick = { onOpen(SettingsPage.NOTICES) })
        SettingRow("Soukromí", privacyLine(state.app, state.privateContactsCount), icon = AppIcons.Lock, onClick = { onOpen(SettingsPage.PRIVACY) })
        SettingRow("Moje jméno a slovník", profileLine(state.azure), icon = AppIcons.Person, onClick = { onOpen(SettingsPage.PROFILE) })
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
    fun choose(service: TranscriptService) = scope.launch { store.update { it.copy(transcriptService = service) } }
    val downloads by container.modelDownloads.states.collectAsStateWithLifecycle(emptyMap())
    val localReady = remember(downloads, settings.localModel) { container.modelStore.isReady(settings.localModel) }
    FormPage("Přepis a shrnutí", onBack) {
        SectionTitle("Přepis dělá")
        Column(Modifier.selectableGroup()) {
            ServiceOption(
                "Azure", "Asi 0,10 USD za hodinu hovoru",
                selected = settings.activeService == TranscriptService.AZURE, connected = settings.isConfigured,
                onSelect = { choose(TranscriptService.AZURE) }, onConnect = { onOpen(SettingsPage.AZURE) },
            )
            ServiceOption(
                "Gemini", "Asi 0,19 USD za hodinu. Nahrávky dostane Google. Hovory od 15 minut přepíše Azure.",
                selected = settings.activeService == TranscriptService.GEMINI, connected = settings.geminiKey.isNotEmpty(),
                onSelect = { choose(TranscriptService.GEMINI) }, onConnect = { onOpen(SettingsPage.GEMINI) },
            )
            ServiceOption(
                "V telefonu", "Zdarma a bez internetu, ale méně přesné. Nahrávky telefon neopustí.",
                selected = settings.transcribesLocally, connected = localReady,
                onSelect = { choose(TranscriptService.LOCAL) }, onConnect = { onOpen(SettingsPage.MODELS) },
                connectedLabel = "Staženo", connectLabel = "Vybrat model",
            )
            ServiceOption(
                "Nikdo, jen nahrávat", "Zdarma a bez připojení. U hovoru uvidíte, kdy se mluví, ale shrnutí ani úkoly se nepřipraví.",
                selected = !settings.transcribes, onSelect = { choose(TranscriptService.NONE) },
            )
        }
        if (!settings.transcribes) return@FormPage
        val auto = if (settings.transcribesLocally && !settings.isConfigured) "Přepis se připraví sám." else "Přepis, shrnutí a úkoly se připraví samy."
        SwitchRow("Zpracovat hned po hovoru", auto, settings.autoTranscribe) { on ->
            scope.launch { store.update { it.copy(autoTranscribe = on) } }
        }
        if (settings.transcribesLocally) SettingRow("Model v telefonu", processingLine(settings, localReady).removePrefix("V telefonu, "), onClick = { onOpen(SettingsPage.MODELS) })
        val sidesCost = if (settings.transcribesLocally) "trvá dvakrát déle" else "stojí dvojnásobek"
        SwitchRow("Přepisovat každou stranu zvlášť", "Jen u přímého záznamu hovoru. Pozná, kdo co řekl, hlavně když mluvíte oba najednou, ale přepis $sidesCost.", settings.splitSides) { on ->
            scope.launch { store.update { it.copy(splitSides = on) } }
        }
        val summary = when {
            settings.isConfigured -> "Vždy Azure, ${settings.deployment}"
            settings.transcribesLocally -> "Jen s připojeným Azure, teď se nepřipravují"
            else -> "Vždy Azure, nepřipojeno"
        }
        SettingRow("Shrnutí a úkoly", summary, onClick = { onOpen(SettingsPage.AZURE) })
        OlderCalls(container)
    }
}

/** [onConnect] null = volba žádné připojení nepotřebuje. */
@Composable
private fun ServiceOption(
    name: String, text: String, selected: Boolean, onSelect: () -> Unit, connected: Boolean = true, onConnect: (() -> Unit)? = null,
    connectedLabel: String = "Připojeno", connectLabel: String = "Připojit",
) = Panel(
    Modifier.selectable(selected, role = Role.RadioButton, onClick = if (connected || onConnect == null) onSelect else onConnect), selected,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected, onClick = null)
        Text(name, Modifier.weight(1f).padding(horizontal = 10.dp), style = MaterialTheme.typography.titleMedium)
        if (onConnect == null) return@Row
        if (connected) Box(Modifier.clip(CircleShape).clickable(onClickLabel = "Upravit", role = Role.Button, onClick = onConnect)) { Badge(connectedLabel) }
        else ActionText(connectLabel, onClick = onConnect)
    }
    Text(text, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Doplnění přepisů a shrnutí hovorů, které je nemají. Běží na pozadí. */
@Composable
private fun OlderCalls(container: AppContainer) {
    val scope = rememberCoroutineScope()
    val inPhone = container.azureStore.settings.collectAsStateWithLifecycle(null).value?.transcribesLocally == true
    val missing by remember(inPhone) { container.database.summaryDao().observeMissingCount(inPhone) }.collectAsStateWithLifecycle(0)
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val state = message ?: if (missing == 0) "Všechny hovory jsou zpracované." else "${counted(missing, "hovor", "hovory", "hovorů")} bez přepisu nebo shrnutí"
    SettingRow("Doplnit starší hovory", state, trailing = {
        if (missing > 0) ActionText("Spustit", enabled = !busy) {
            busy = true
            scope.launch {
                message = when (val count = container.processMissing()) {
                    null -> if (container.azureStore.current().transcribesLocally) "Nejdřív stáhněte model." else "Nejdřív připojte Azure."
                    else -> "Zařazeno: ${counted(count, "hovor", "hovory", "hovorů")}. Během několika minut budou hotové."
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
