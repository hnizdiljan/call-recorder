package cz.hnizdil.callrecorder.ui.calls

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import cz.hnizdil.callrecorder.data.CallDirection
import cz.hnizdil.callrecorder.data.SpeechSegment
import cz.hnizdil.callrecorder.direct.DirectState
import cz.hnizdil.callrecorder.i18n.counted
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.recording.AppCalls
import cz.hnizdil.callrecorder.recording.DirectCallService
import cz.hnizdil.callrecorder.ui.components.ActionText
import cz.hnizdil.callrecorder.ui.components.AppBar
import cz.hnizdil.callrecorder.ui.components.AppIcon
import cz.hnizdil.callrecorder.ui.components.AppIcons
import cz.hnizdil.callrecorder.ui.components.BackButton
import cz.hnizdil.callrecorder.ui.components.ConversationStrip
import cz.hnizdil.callrecorder.ui.components.EDGE
import cz.hnizdil.callrecorder.ui.components.EmptyState
import cz.hnizdil.callrecorder.ui.components.Initials
import cz.hnizdil.callrecorder.ui.components.Pill
import cz.hnizdil.callrecorder.ui.components.ProblemCard
import cz.hnizdil.callrecorder.ui.components.SectionTitle
import cz.hnizdil.callrecorder.ui.components.TimeCode
import cz.hnizdil.callrecorder.ui.components.TipCard
import cz.hnizdil.callrecorder.ui.components.conversationOverview
import cz.hnizdil.callrecorder.ui.components.rememberLevels
import cz.hnizdil.callrecorder.ui.settings.SettingsPage
import cz.hnizdil.callrecorder.ui.setup.SetupChecker
import cz.hnizdil.callrecorder.ui.softText
import kotlinx.coroutines.flow.Flow

@Composable
fun CallListScreen(viewModel: CallListViewModel, onOpenCall: (Long) -> Unit, onAsk: () -> Unit, onFix: (SettingsPage) -> Unit) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    val problem by viewModel.problem.collectAsStateWithLifecycle()
    val directTip by viewModel.directTip.collectAsStateWithLifecycle()
    val query by viewModel.query.collectAsStateWithLifecycle()
    val transcribes by viewModel.transcribes.collectAsStateWithLifecycle()
    val asks by viewModel.asks.collectAsStateWithLifecycle()
    val filter by viewModel.filter.collectAsStateWithLifecycle()
    val recording by viewModel.recordingEnabled.collectAsStateWithLifecycle()
    var searching by rememberSaveable { mutableStateOf(query.isNotEmpty()) }
    val checker = remember { SetupChecker(context) }
    val directRuns by DirectCallService.running.collectAsStateWithLifecycle()
    val helper by checker.directState.collectAsStateWithLifecycle()
    var directOnly by remember { mutableStateOf(false) }
    fun check() = checker.check().let { viewModel.missingSetup.value = it.missing.size; directOnly = it.directOnly }
    LaunchedEffect(directRuns, helper) { check() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { check() }
    fun stopSearching() { searching = false; viewModel.query.value = "" }
    BackHandler(searching) { stopSearching() }
    Scaffold(
        topBar = {
            if (searching) {
                SearchBar(query, { viewModel.query.value = it }, ::stopSearching)
            } else {
                AppBar(tr("Hovory")) {
                    val scheme = MaterialTheme.colorScheme
                    val round = Modifier.size(48.dp).padding(3.dp).background(scheme.surfaceContainerHigh, CircleShape)
                    IconButton({ onFix(SettingsPage.RECORDING) }, round) {
                        Icon(if (recording) AppIcons.Microphone else AppIcons.MicrophoneOff, if (recording) tr("Nahrávání zapnuté, nastavit") else tr("Nahrávání vypnuté, nastavit"),
                            tint = if (recording) scheme.primary else scheme.error)
                    }
                    IconButton({ searching = true }, if (asks) round else Modifier.padding(end = 8.dp).then(round)) { Icon(AppIcons.Search, tr("Hledat v hovorech")) }
                    if (asks) IconButton(onAsk, Modifier.padding(end = 8.dp).then(round)) { Icon(AppIcons.Spark, tr("Zeptat se na hovory"), tint = scheme.primary) }
                }
            }
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).imePadding(), contentPadding = PaddingValues(bottom = 16.dp)) {
            // Bez služby usnadnění ho nemá co zastoupit, hovory by se nenahrály vůbec.
            if (directOnly && recording && (helper == DirectState.Off || helper is DirectState.Failed)) {
                item(key = "directStopped") { ProblemCard(tr("Hovory se teď nenahrávají, přímý záznam neběží"), tr("Vyřešit")) { onFix(SettingsPage.DIRECT) } }
            } else problem?.let { item(key = "problem") { ProblemCard(it.text, tr("Vyřešit")) { onFix(it.page) } } }
            if (directTip && !searching) item(key = "directTip") {
                TipCard(
                    tr("Nahrávejte obě strany čistě"),
                    tr("Přímý záznam nahraje hovor uvnitř telefonu, ne mikrofonem. Druhá strana je pak lépe slyšet a přepis je přesnější. Zprovoznění zabere pár minut."),
                    tr("Ukázat jak"), onHide = viewModel::hideDirectTip,
                ) { onFix(SettingsPage.DIRECT) }
            }
            item(key = "filters") {
                Filters(viewModel, state?.taskCalls ?: 0, transcribes)
            }
            if (!recording) item(key = "recording") {
                ProblemCard(tr("Nahrávání je vypnuté"), tr("Zapnout")) { viewModel.setRecordingEnabled(true) }
            }
            val loaded = state ?: return@LazyColumn
            if (loaded.sections.isEmpty()) item(key = "empty") {
                if (filter == CallFilter.FAVORITES && query.isBlank()) {
                    EmptyState(AppIcons.Bookmark, tr("Žádné oblíbené hovory"), tr("Otevřete hovor a klepněte nahoře na záložku."))
                } else if (transcribes && filter == CallFilter.TASKS && query.isBlank()) {
                    EmptyState(AppIcons.Tasks, tr("Žádný hovor s otevřeným úkolem"), tr("Úkoly se tu objeví po shrnutí hovoru."))
                } else if (loaded.filtered) {
                    EmptyState(AppIcons.Search, tr("Nic se nenašlo"), if (filter == CallFilter.ALL) tr("Zkuste jiné slovo.") else tr("Zkuste jiné slovo nebo vyberte Všechny."))
                } else {
                    val ready = problem?.page != SettingsPage.PHONE
                    EmptyState(AppIcons.Phone, tr("Zatím žádné hovory"), when {
                        !recording -> tr("Nahrávání je vypnuté. Zapněte ho nahoře.")
                        ready -> tr("Až dotelefonujete, nahrávka se tu sama objeví.")
                        else -> tr("Nejdřív dokončete nastavení telefonu, pak se hovory nahrají samy.")
                    })
                }
            }
            loaded.sections.forEach { section ->
                item(key = "day-" + section.dayLabel) { SectionTitle(section.dayLabel) }
                items(section.items, key = { it.id }) { call ->
                    if (call.id != section.items.first().id) HorizontalDivider(Modifier.padding(horizontal = EDGE))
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
                placeholder = { Text(tr("Jméno, číslo nebo o čem byla řeč"), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                trailingIcon = { if (query.isNotEmpty()) IconButton({ onChange("") }) { Icon(AppIcons.Close, tr("Smazat hledaný text")) } },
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
private fun Filters(viewModel: CallListViewModel, count: Int, transcribes: Boolean) {
    val filter by viewModel.filter.collectAsStateWithLifecycle()
    val selected = if (!transcribes && filter == CallFilter.TASKS) CallFilter.ALL else filter
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = EDGE, end = EDGE, top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // Druhé klepnutí na vybraný štítek filtr zruší.
        fun toggle(to: CallFilter) { viewModel.filter.value = if (selected == to) CallFilter.ALL else to }
        Pill(tr("Všechny"), selected == CallFilter.ALL) { viewModel.filter.value = CallFilter.ALL }
        if (transcribes) Pill(if (count > 0) tr("S úkoly ({0})", count) else tr("S úkoly"), selected == CallFilter.TASKS) { toggle(CallFilter.TASKS) }
        Pill(tr("Oblíbené"), selected == CallFilter.FAVORITES) { toggle(CallFilter.FAVORITES) }
    }
}

/** Řádek hovoru; [onRetry] zopakuje krok, který se nepovedl. */
@Composable
fun CallRow(call: CallListItem, segmentsOf: (Long) -> Flow<List<SpeechSegment>>, onRetry: (() -> Unit)?, showInitials: Boolean = true, onOpen: () -> Unit) {
    val levels = rememberLevels(call.levelsCsv, bars = 25)
    val strip = if (levels != null && levels.isEmpty() && call.hasStrip) {
        val segments by remember(call.id) { segmentsOf(call.id) }.collectAsStateWithLifecycle(null)
        remember(segments, call.durationMs) { conversationOverview(segments.orEmpty(), call.durationMs) }
    } else null
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = EDGE, vertical = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(13.dp)) {
        if (showInitials) Initials(call.contactName.orEmpty())
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(call.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (call.favorite) Icon(AppIcons.Bookmarked, tr("Oblíbené"), Modifier.size(16.dp), tint = scheme.primary)
                TimeCode(call.time)
            }
            call.app?.let { Text(AppCalls.label(it), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant) }
            call.summaryTitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = scheme.softText, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            // Nahrávka, která chybí, nemá délku ani průběh; prázdný řádek by nad chybou nechal mezeru.
            if (call.duration.isNotEmpty() || call.openTasks > 0 || call.app != null || call.direction != CallDirection.UNKNOWN) Row(Modifier.fillMaxWidth().padding(top = 3.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                if (call.app != null) AppIcon(call.app, 16.dp)
                else when (call.direction) {
                    CallDirection.INCOMING -> Icon(AppIcons.Incoming, tr("Příchozí"), Modifier.size(15.dp), tint = scheme.onSurfaceVariant)
                    CallDirection.OUTGOING -> Icon(AppIcons.Outgoing, tr("Odchozí"), Modifier.size(15.dp), tint = scheme.onSurfaceVariant)
                    CallDirection.UNKNOWN -> {}
                }
                if (call.duration.isNotEmpty()) TimeCode(call.duration)
                Box(Modifier.weight(1f)) {
                    ConversationStrip(strip, levels.orEmpty(), Modifier.widthIn(max = 100.dp))
                }
                if (call.openTasks > 0) {
                    Icon(AppIcons.Tasks, null, Modifier.size(15.dp), tint = scheme.primary)
                    Text(counted(call.openTasks, "úkol", "úkoly", "úkolů"), style = MaterialTheme.typography.labelSmall, color = scheme.primary)
                }
            }
            call.warning?.let { Trouble(it) }
            call.statusLabel?.let { if (call.failed) Trouble(it) else Text(it, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant) }
            if (call.canRetry && onRetry != null) ActionText(tr("Zkusit znovu"), onClick = onRetry)
        }
    }
}

@Composable
private fun Trouble(text: String) = Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error)
