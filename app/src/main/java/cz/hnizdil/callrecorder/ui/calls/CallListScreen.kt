package cz.hnizdil.callrecorder.ui.calls

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.hnizdil.callrecorder.recording.AppCalls
import cz.hnizdil.callrecorder.data.CallDirection
import cz.hnizdil.callrecorder.data.SpeechSegment
import cz.hnizdil.callrecorder.ui.components.ActionText
import cz.hnizdil.callrecorder.ui.components.AppBar
import cz.hnizdil.callrecorder.ui.components.AppIcon
import cz.hnizdil.callrecorder.ui.components.AppIcons
import cz.hnizdil.callrecorder.ui.components.BackButton
import cz.hnizdil.callrecorder.ui.components.ConversationStrip
import cz.hnizdil.callrecorder.ui.components.EDGE
import cz.hnizdil.callrecorder.ui.components.EmptyState
import cz.hnizdil.callrecorder.ui.components.Pill
import cz.hnizdil.callrecorder.ui.components.ProblemCard
import cz.hnizdil.callrecorder.ui.components.SectionTitle
import cz.hnizdil.callrecorder.ui.components.TipCard
import cz.hnizdil.callrecorder.ui.components.conversationOverview
import cz.hnizdil.callrecorder.ui.counted
import cz.hnizdil.callrecorder.ui.settings.SettingsPage
import cz.hnizdil.callrecorder.direct.DirectState
import cz.hnizdil.callrecorder.ui.setup.SetupChecker
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

@Composable
fun CallListScreen(viewModel: CallListViewModel, onOpenCall: (Long) -> Unit, onAsk: () -> Unit, onFix: (SettingsPage) -> Unit) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    val problem by viewModel.problem.collectAsStateWithLifecycle()
    val directTip by viewModel.directTip.collectAsStateWithLifecycle()
    val query by viewModel.query.collectAsStateWithLifecycle()
    val transcribes by viewModel.transcribes.collectAsStateWithLifecycle()
    var searching by rememberSaveable { mutableStateOf(query.isNotEmpty()) }
    val checker = remember { SetupChecker(context) }
    val directRunning by checker.directRunning.collectAsStateWithLifecycle()
    val helper by checker.direct.state.collectAsStateWithLifecycle()
    val enabled by viewModel.recordingEnabled.collectAsStateWithLifecycle()
    val directStopped = enabled && checker.direct.isSetUp && (helper == DirectState.Off || helper is DirectState.Failed)
    LaunchedEffect(directRunning, helper) { viewModel.missingSetup.value = checker.check().missing.size }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.missingSetup.value = checker.check().missing.size }
    fun stopSearching() { searching = false; viewModel.query.value = "" }
    BackHandler(searching) { stopSearching() }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    Scaffold(
        topBar = {
            if (searching) {
                SearchBar(query, { viewModel.query.value = it }, ::stopSearching)
            } else {
                AppBar("Hovory") {
                    if (transcribes) IconButton(onAsk) { Icon(AppIcons.Message, "Zeptat se na hovory") }
                    IconButton({ searching = true }) { Icon(AppIcons.Search, "Hledat v hovorech") }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).imePadding(), contentPadding = PaddingValues(bottom = 16.dp)) {
            if (directStopped && problem?.page != SettingsPage.PHONE) {
                item(key = "directStopped") { ProblemCard("Přímý záznam hovoru neběží", "Vyřešit") { onFix(SettingsPage.DIRECT) } }
            } else problem?.let { item(key = "problem") { ProblemCard(it.text, "Vyřešit") { onFix(it.page) } } }
            if (directTip && !searching) item(key = "directTip") {
                TipCard(
                    "Nahrávejte obě strany čistě",
                    "Přímý záznam nahraje hovor uvnitř telefonu, ne mikrofonem. Druhá strana je pak lépe slyšet a přepis je přesnější. Zprovoznění zabere pár minut.",
                    "Ukázat jak", onHide = viewModel::hideDirectTip,
                ) { onFix(SettingsPage.DIRECT) }
            }
            item(key = "filters") {
                Filters(viewModel, transcribes, onTurnedOff = {
                    scope.launch {
                        val result = snackbar.showSnackbar("Hovory se teď nenahrávají", "Zapnout", duration = SnackbarDuration.Long)
                        if (result == SnackbarResult.ActionPerformed) viewModel.setRecordingEnabled(true)
                    }
                })
            }
            val loaded = state ?: return@LazyColumn
            if (loaded.sections.isEmpty()) item(key = "empty") {
                if (loaded.filtered) {
                    EmptyState(AppIcons.Search, "Nic se nenašlo", "Zkuste jiné slovo nebo vypněte filtr.")
                } else {
                    EmptyState(AppIcons.Phone, "Zatím žádné hovory", "Až dotelefonujete, nahrávka se tu sama objeví.")
                }
            }
            loaded.sections.forEach { section ->
                item(key = "day-" + section.dayLabel) { SectionTitle(section.dayLabel) }
                items(section.items, key = { it.id }) { call ->
                    CallRow(call, viewModel::segments, onRetry = { viewModel.retry(call.id) }) { onOpenCall(call.id) }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchBar(query: String, onChange: (String) -> Unit, onClose: () -> Unit) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { if (query.isEmpty()) focus.requestFocus() }
    TopAppBar(
        navigationIcon = { BackButton(onClose) },
        title = {
            TextField(
                query, onChange, Modifier.fillMaxWidth().focusRequester(focus), singleLine = true,
                placeholder = { Text("Jméno, číslo nebo o čem byla řeč", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                trailingIcon = { if (query.isNotEmpty()) IconButton({ onChange("") }) { Icon(AppIcons.Close, "Smazat hledaný text") } },
                textStyle = MaterialTheme.typography.bodyLarge,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                ),
            )
        },
    )
}

@Composable
private fun Filters(viewModel: CallListViewModel, transcribes: Boolean, onTurnedOff: () -> Unit) {
    val recording by viewModel.recordingEnabled.collectAsStateWithLifecycle()
    val withTasks by viewModel.onlyWithTasks.collectAsStateWithLifecycle()
    Row(Modifier.padding(horizontal = EDGE), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Pill(if (recording) "Nahrávání zapnuté" else "Nahrávání vypnuté", recording, alert = !recording) {
            viewModel.setRecordingEnabled(!recording)
            if (recording) onTurnedOff()
        }
        if (transcribes) Pill("S úkoly", withTasks) { viewModel.onlyWithTasks.value = !withTasks }
    }
}

/** Řádek hovoru; [onRetry] zopakuje krok, který se nepovedl. */
@Composable
fun CallRow(call: CallListItem, segmentsOf: (Long) -> Flow<List<SpeechSegment>>, onRetry: (() -> Unit)?, onOpen: () -> Unit) {
    val segments by remember(call.id) { segmentsOf(call.id) }.collectAsStateWithLifecycle(null)
    val strip = remember(segments, call.durationMs) { conversationOverview(segments.orEmpty(), call.durationMs) }
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = EDGE, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(call.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(call.time, style = MaterialTheme.typography.labelMedium, color = quiet)
        }
        call.summaryTitle?.let { Text(it, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        // Místo se drží i před načtením vět, ať seznam neposkočí.
        if (call.hasStrip && (segments == null || strip != null)) ConversationStrip(strip, Modifier.padding(top = 6.dp, bottom = 8.dp))
        call.warning?.let { Trouble(it) }
        if (call.failed && call.statusLabel != null) Trouble(call.statusLabel)
        Row(verticalAlignment = Alignment.CenterVertically) {
            // Hovor z aplikace (Teams, Messenger…) ukáže její ikonu; směr u něj telefon nezná.
            if (call.app != null) AppIcon(call.app, 16.dp)
            else when (call.direction) {
                CallDirection.INCOMING -> Icon(AppIcons.Incoming, "Příchozí", Modifier.size(16.dp), tint = quiet)
                CallDirection.OUTGOING -> Icon(AppIcons.Outgoing, "Odchozí", Modifier.size(16.dp), tint = quiet)
                CallDirection.UNKNOWN -> {}
            }
            val progress = call.statusLabel.takeIf { !call.failed }
            Text(
                listOf(call.app?.let(AppCalls::label).orEmpty(), call.duration, progress.orEmpty()).filter { it.isNotEmpty() }.joinToString(", "),
                Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.labelMedium, color = quiet,
            )
            if (call.openTasks > 0) Text(
                counted(call.openTasks, "úkol", "úkoly", "úkolů"), style = MaterialTheme.typography.labelMedium, color = quiet,
            )
            if (call.canRetry && onRetry != null) ActionText("Zkusit znovu", onClick = onRetry)
        }
    }
}

@Composable
private fun Trouble(text: String) = Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error)
