package cz.hnizdil.callrecorder.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import cz.hnizdil.callrecorder.local.LocalModels
import cz.hnizdil.callrecorder.local.ModelFamily
import cz.hnizdil.callrecorder.local.timesWordsInPhone
import cz.hnizdil.callrecorder.settings.Account
import cz.hnizdil.callrecorder.settings.AzureSettings
import cz.hnizdil.callrecorder.settings.AzureSettingsStore
import cz.hnizdil.callrecorder.settings.SettingsStore
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import cz.hnizdil.callrecorder.settings.SummaryService
import cz.hnizdil.callrecorder.settings.TranscriptService
import cz.hnizdil.callrecorder.settings.account
import cz.hnizdil.callrecorder.ui.components.ActionText
import cz.hnizdil.callrecorder.ui.components.AppIcons
import cz.hnizdil.callrecorder.ui.components.Badge
import cz.hnizdil.callrecorder.ui.components.ConfirmDialog
import cz.hnizdil.callrecorder.ui.components.EDGE
import cz.hnizdil.callrecorder.ui.components.Explanation
import cz.hnizdil.callrecorder.ui.components.FormPage
import cz.hnizdil.callrecorder.ui.components.Panel
import cz.hnizdil.callrecorder.ui.components.ProblemCard
import cz.hnizdil.callrecorder.ui.components.SectionTitle
import cz.hnizdil.callrecorder.ui.components.SettingRow
import cz.hnizdil.callrecorder.ui.components.SwitchRow
import cz.hnizdil.callrecorder.ui.components.rememberUndo
import cz.hnizdil.callrecorder.ui.counted
import cz.hnizdil.callrecorder.ui.momentLabel
import cz.hnizdil.callrecorder.ui.setup.SetupChecker
import cz.hnizdil.callrecorder.ui.setup.SetupItem
import cz.hnizdil.callrecorder.ui.tasks.rememberToday
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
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
    LaunchedEffect(direct) { missing = checker.check().missing.size }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { missing = checker.check().missing.size }
    val today = rememberToday()
    val total = SetupItem.entries.size

    FormPage("Nastavení", onBack = null) {
        val downloads by container.modelDownloads.states.collectAsStateWithLifecycle(emptyMap())
        val localReady = remember(downloads, azure.localModel) { container.modelStore.isReady(azure.localModel) }
        val problems = settingsProblems(
            missing, recording, azure, backup, counts?.failed ?: 0, container.direct.isSetUp && (direct == DirectState.Off || direct is DirectState.Failed), localReady,
            directKeyExposed = direct == DirectState.Running && container.direct.keyExposed,
            summaryReady = remember(downloads, azure.summaryModel) { container.modelStore.isReady(azure.summaryModel) },
        )
        if (problems.isEmpty()) AllWorks(workingParts(backup, azure)) else problems.forEach { ProblemCard(it.text, "Vyřešit") { onOpen(it.page) } }
        SettingRow("Nahrávání", recordingLine(recording), icon = AppIcons.Microphone, onClick = { onOpen(SettingsPage.RECORDING) })
        SettingRow("Přepis a shrnutí", processingLine(azure, localReady), icon = AppIcons.Document, onClick = { onOpen(SettingsPage.PROCESSING) })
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
    val backup = container.backupStore.settings.collectAsStateWithLifecycle(null).value ?: return
    // Po přepnutí hned odejdou i hovory, které čekaly na práci v telefonu; za ty se platí, proto se nejdřív zeptat.
    var switching by remember { mutableStateOf<Switch?>(null) }
    fun choose(service: TranscriptService) = scope.launch {
        val waiting = if (settings.transcribesLocally && service != TranscriptService.NONE && service != TranscriptService.LOCAL) container.database.transcriptDao().countWaiting() else 0
        val change: (AzureSettings) -> AzureSettings = { it.copy(transcriptService = service) }
        if (waiting == 0) store.update(change)
        else switching = Switch(if (service == TranscriptService.GEMINI) "Gemini" else "Azure", "Přepis stojí ${transcriptPrice(settings, service)}.", waiting, change)
    }
    val downloads by container.modelDownloads.states.collectAsStateWithLifecycle(emptyMap())
    val localReady = remember(downloads, settings.localModel) { container.modelStore.isReady(settings.localModel) }
    val summaryReady = remember(downloads, settings.summaryModel) { container.modelStore.isReady(settings.summaryModel) }
    FormPage("Přepis a shrnutí", onBack) {
        SectionTitle("Přepis dělá")
        Column(Modifier.selectableGroup()) {
            ServiceOption(
                "Azure", azureText(settings),
                selected = settings.activeService == TranscriptService.AZURE, connected = settings.isConfigured,
                onSelect = { choose(TranscriptService.AZURE) }, onConnect = { onOpen(SettingsPage.AZURE) }, connectedLabel = keyLabel(settings, Account.AZURE),
            )
            ServiceOption(
                "Gemini", geminiText(settings),
                selected = settings.activeService == TranscriptService.GEMINI, connected = settings.geminiKey.isNotEmpty(),
                onSelect = { choose(TranscriptService.GEMINI) }, onConnect = { onOpen(SettingsPage.GEMINI) }, connectedLabel = keyLabel(settings, Account.GEMINI),
            )
            ServiceOption(
                "V telefonu", "Zdarma a bez internetu, ale méně přesné. ${inPhonePrivacy(settings, backup)}",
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
        val auto = if (!settings.summarizesInPhone && !settings.summarizesInCloud) "Přepis se připraví sám." else "Přepis, shrnutí a úkoly se připraví samy."
        SwitchRow("Zpracovat hned po hovoru", auto, settings.autoTranscribe) { on ->
            scope.launch { store.update { it.copy(autoTranscribe = on) } }
        }
        if (settings.transcribesLocally && LocalModels.byId(settings.localModel).let { it?.family == ModelFamily.WHISPER_CPP && it.multilingual }) {
            SwitchRow("Poznat jazyk hovoru", "Zapněte, když telefonujete i jinak než česky. Krátké české hovory pak model může splést.", settings.whisperAutoLanguage) { on ->
                scope.launch { store.update { it.copy(whisperAutoLanguage = on) } }
            }
        }
        if (settings.transcribesLocally) {
            SettingRow("Model v telefonu", processingLine(settings, localReady).removePrefix("V telefonu, "), onClick = { onOpen(SettingsPage.MODELS) })
        }
        // Kdo co řekl, pozná model s časy slov i ze společné nahrávky.
        if (!settings.timesWordsInPhone) {
            val sidesCost = if (settings.transcribesLocally) "trvá dvakrát déle" else "stojí dvojnásobek"
            SwitchRow("Přepisovat každou stranu zvlášť", "Jen u přímého záznamu hovoru. Pozná, kdo co řekl, hlavně když mluvíte oba najednou, ale přepis $sidesCost.", settings.splitSides) { on ->
                scope.launch { store.update { it.copy(splitSides = on) } }
            }
        }
        SectionTitle("Shrnutí a úkoly připraví")
        fun summarizeBy(service: SummaryService) = scope.launch {
            // I mezi službami: čekající hovory by dostal někdo jiný, než komu byly určené.
            val waiting = if (service.account != null && service != settings.summaryService) container.database.summaryDao().countWaiting() else 0
            val change: (AzureSettings) -> AzureSettings = { it.copy(summaryService = service) }
            if (waiting == 0) store.update(change) else switching = Switch(service.label, summaryCost(settings, service), waiting, change)
        }
        Column(Modifier.selectableGroup()) {
            ServiceOption(
                "Azure", summaryText(settings),
                selected = settings.summaryService == SummaryService.AZURE, connected = settings.isConfigured,
                onSelect = { summarizeBy(SummaryService.AZURE) }, onConnect = { onOpen(SettingsPage.AZURE) }, connectedLabel = keyLabel(settings, Account.AZURE),
            )
            ServiceOption(
                "OpenAI", LUNA_TEXT,
                selected = settings.summaryService == SummaryService.OPENAI, connected = settings.openAiKey.isNotEmpty(),
                onSelect = { summarizeBy(SummaryService.OPENAI) }, onConnect = { onOpen(SettingsPage.OPENAI) }, connectedLabel = keyLabel(settings, Account.OPENAI),
            )
            ServiceOption(
                "V telefonu", "Zdarma a bez internetu, shrne i soukromé hovory. Trvá několik minut, může něco vynechat nebo splést, důležité si ověřte.",
                selected = settings.summarizesInPhone, connected = summaryReady,
                onSelect = { summarizeBy(SummaryService.LOCAL) }, onConnect = { onOpen(SettingsPage.SUMMARY_MODELS) },
                connectedLabel = "Staženo", connectLabel = "Vybrat model",
            )
            ServiceOption(
                "Nikdo, jen přepis", "Text hovoru zůstane bez shrnutí a úkolů.",
                selected = settings.summaryService == SummaryService.NONE, onSelect = { summarizeBy(SummaryService.NONE) },
            )
        }
        if (settings.summaryService != SummaryService.NONE) SwitchRow(
            "Navrhovat nové kontakty", contactsText(settings), settings.suggestContacts,
        ) { on -> scope.launch { store.update { it.copy(suggestContacts = on) } } }
        if (settings.transcribesLocally || settings.summarizesInPhone) SwitchRow(
            "V telefonu jen při nabíjení",
            "Práce v telefonu ho vytíží na několik minut. Při nabíjení nebere baterii, hovor ale počká, až telefon připojíte.",
            settings.inPhoneWhenCharging,
        ) { on -> scope.launch { store.update { it.copy(inPhoneWhenCharging = on) } } }
        OlderCalls(container)
    }
    switching?.let { s ->
        ConfirmDialog(
            "Přepnout na ${s.service}?", "Pošlou se tam i čekající hovory (${s.waiting}). ${s.price}", "Přepnout",
            onDismiss = { switching = null }, danger = false,
        ) { switching = null; scope.launch { store.update(s.change) } }
    }
}

/** Přepnutí na placenou službu, které čeká na potvrzení. */
private class Switch(val service: String, val price: String, val waiting: Int, val change: (AzureSettings) -> AzureSettings)

private fun keyLabel(settings: AzureSettings, account: Account) = if (settings.isRejected(account)) "Klíč neplatí" else "Připojeno"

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
    }
    Text(text, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    // Pod textem: vedle názvu by se to s velkým písmem nevešlo a klepnutí vedle by přepnulo službu.
    if (onConnect != null) FlowRow(
        Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.End), itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        if (connected) Badge(connectedLabel)
        ActionText(if (connected) "Upravit" else connectLabel, onClick = onConnect)
    }
}

/** Doplnění přepisů a shrnutí hovorů, které je nemají. Běží na pozadí; na placené se nejdřív zeptá. */
@Composable
private fun OlderCalls(container: AppContainer) {
    val scope = rememberCoroutineScope()
    val settings = container.azureStore.settings.collectAsStateWithLifecycle(null).value
    val inPhone = settings?.transcribesLocally == true
    val cost = settings?.let(::olderCallsCost)
    val summarizes = settings?.canSummarize(container.modelStore::isReady) == true
    val summarizesInPhone = settings?.summarizesInPhone == true
    val missing by remember(inPhone, summarizes, summarizesInPhone) {
        container.database.summaryDao().observeMissingCount(inPhone, summarizes, summarizesInPhone)
    }.collectAsStateWithLifecycle(null)
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf(false) }
    val calls = counted(missing ?: 0, "hovor", "hovory", "hovorů")
    val state = message ?: when (missing) {
        null -> "Zjišťuje se, kolik jich je"
        0 -> "Všechny hovory jsou zpracované."
        else -> "$calls bez přepisu nebo shrnutí"
    }
    fun start() {
        busy = true
        scope.launch {
            message = when (val count = container.processMissing()) {
                null -> if (container.azureStore.current().transcribesLocally) "Nejdřív stáhněte model." else "Nejdřív připojte Azure."
                0 -> "Zbylé hovory čekají na připojení ke službě, která je přepíše."
                else -> "Zařazeno: ${counted(count, "hovor", "hovory", "hovorů")}. " + olderCallsWhen(container.azureStore.current())
            }
            busy = false
        }
    }
    SettingRow("Doplnit starší hovory", state, trailing = {
        if ((missing ?: 0) > 0) ActionText("Spustit", enabled = !busy) { if (cost != null) confirming = true else start() }
    })
    if (confirming && cost != null) ConfirmDialog("Doplnit $calls?", cost, "Doplnit", onDismiss = { confirming = false }, danger = false) { start() }
}

/** Údaje, které pomáhají přepisu a shrnutí. Ukládají se samy při psaní. */
@Composable
fun ProfilePage(store: AzureSettingsStore, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val settings = store.settings.collectAsStateWithLifecycle(null).value ?: return
    // Odchod ze stránky nesmí zahodit poslední písmeno.
    fun save(change: (AzureSettings) -> AzureSettings) = scope.launch { withContext(NonCancellable) { store.update(change) } }
    var name by rememberSaveable { mutableStateOf(settings.userName) }
    var lastSavedName by remember { mutableStateOf(settings.userName) }
    val pendingName by rememberUpdatedState(name.trim())
    LaunchedEffect(pendingName) {
        if (pendingName == lastSavedName) return@LaunchedEffect
        delay(NAME_SAVE_DEBOUNCE_MS)
        lastSavedName = pendingName
        withContext(NonCancellable) { store.update { it.copy(userName = pendingName) } }
    }
    LaunchedEffect(Unit) {
        try {
            awaitCancellation()
        } finally {
            if (pendingName != lastSavedName) {
                val toSave = pendingName
                lastSavedName = toSave
                withContext(NonCancellable) { store.update { it.copy(userName = toSave) } }
            }
        }
    }
    var word by rememberSaveable { mutableStateOf("") }
    fun add() {
        val added = word.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }
        word = ""
        if (added.isNotEmpty()) save { it.copy(vocabulary = (it.vocabulary + added).distinct()) }
    }
    val undo = rememberUndo()
    FormPage("Moje jméno a slovník", onBack, undo) {
        OutlinedTextField(
            name, { name = it },
            Modifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 8.dp), label = { Text("Moje jméno") }, singleLine = true,
            supportingText = { Text("Shrnutí pak pozná, kdy se mluví o vás, a přepis jméno nezkomolí.") },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = {
                if (pendingName != lastSavedName) {
                    val toSave = pendingName
                    lastSavedName = toSave
                    save { it.copy(userName = toSave) }
                }
            }),
        )
        SectionTitle("Slovník")
        Explanation("Jména, firmy a pojmy, které přepis jinak komolí. Posílají se službám, které hovory přepisují a shrnují.")
        OutlinedTextField(
            word, { word = it }, Modifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 8.dp),
            label = { Text("Nový pojem") }, singleLine = true,
            trailingIcon = { if (word.isNotBlank()) TextButton(::add) { Text("Přidat") } },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { add() }),
        )
        FlowRow(Modifier.padding(horizontal = EDGE), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            settings.vocabulary.forEach { item ->
                InputChip(
                    selected = false, onClick = {
                        save { it.copy(vocabulary = it.vocabulary - item) }
                        undo.show("Odebráno ze slovníku: $item") { save { it.copy(vocabulary = (it.vocabulary + item).distinct()) } }
                    }, label = { Text(item) },
                    modifier = Modifier.semantics(mergeDescendants = true) {},
                    trailingIcon = { Icon(AppIcons.Close, "Odebrat", Modifier.size(18.dp)) },
                )
            }
        }
    }
}

private const val NAME_SAVE_DEBOUNCE_MS = 400L
