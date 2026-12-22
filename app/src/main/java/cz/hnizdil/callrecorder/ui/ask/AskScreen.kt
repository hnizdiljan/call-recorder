package cz.hnizdil.callrecorder.ui.ask

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.hnizdil.callrecorder.i18n.mark
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.processing.Source
import cz.hnizdil.callrecorder.ui.components.ActionText
import cz.hnizdil.callrecorder.ui.components.AppBar
import cz.hnizdil.callrecorder.ui.components.AppIcons
import cz.hnizdil.callrecorder.ui.components.EDGE
import cz.hnizdil.callrecorder.ui.components.Explanation
import cz.hnizdil.callrecorder.ui.components.SectionTitle
import cz.hnizdil.callrecorder.ui.components.SettingRow
import cz.hnizdil.callrecorder.ui.formatDuration
import cz.hnizdil.callrecorder.ui.momentLabel
import cz.hnizdil.callrecorder.ui.tasks.rememberToday
import java.time.LocalDate

private val EXAMPLES = listOf(mark("Co mám tento týden komu poslat?"), mark("S kým mám domluvenou schůzku?"), mark("Na jaké ceně jsme se naposledy domluvili?"))

/** Otázky na všechny hovory najednou; odpověď odkazuje na místa v nahrávkách. */
@Composable
fun AskScreen(viewModel: AskViewModel, onOpen: (callId: Long, startMs: Long?) -> Unit, onBack: () -> Unit) {
    val exchanges by viewModel.exchanges.collectAsStateWithLifecycle()
    val today = rememberToday()
    val list = rememberLazyListState()
    var text by rememberSaveable { mutableStateOf("") }
    val waiting = exchanges.any { it.waiting }
    fun send() { if (viewModel.ask(text)) text = "" }
    LaunchedEffect(exchanges.size) { if (exchanges.isNotEmpty()) list.animateScrollToItem(exchanges.size - 1) }
    Scaffold(
        Modifier.imePadding(),
        topBar = { AppBar(tr("Zeptat se na hovory"), onBack) },
        bottomBar = {
            OutlinedTextField(
                text, { text = it }, Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp),
                placeholder = { Text(tr("Na co se chcete zeptat?")) }, maxLines = 4, shape = MaterialTheme.shapes.large,
                trailingIcon = { IconButton(::send, enabled = text.isNotBlank() && !waiting) { Icon(AppIcons.Send, tr("Zeptat se")) } },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send() }),
            )
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), list, contentPadding = PaddingValues(bottom = 16.dp)) {
            if (exchanges.isEmpty()) {
                item(key = "about", contentType = "about") { Explanation(tr("Odpoví model v Azure podle shrnutí a přepisů vašich hovorů. Soukromé hovory se neposílají.")) }
                item(key = "examples", contentType = "section") { SectionTitle(tr("Třeba")) }
                items(EXAMPLES, key = { it }, contentType = { "example" }) { example ->
                    val question = tr(example)
                    SettingRow(question, null, onClick = { viewModel.ask(question) })
                }
            }
            items(exchanges, key = { it.id }, contentType = { "exchange" }) { exchange ->
                Exchange(exchange, today, onOpen, onRetry = { viewModel.ask(exchange.question) })
            }
        }
    }
}

@Composable
private fun Exchange(exchange: Exchange, today: LocalDate, onOpen: (Long, Long?) -> Unit, onRetry: () -> Unit) = Column(
    Modifier.fillMaxWidth().padding(vertical = 12.dp).semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(6.dp),
) {
    Text(exchange.question, Modifier.padding(horizontal = EDGE).semantics { heading() }, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    if (exchange.waiting) {
        Text(tr("Procházím hovory"), Modifier.padding(horizontal = EDGE), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = EDGE))
    }
    exchange.error?.let {
        Text(it, Modifier.padding(horizontal = EDGE), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error)
        ActionText(tr("Zkusit znovu"), Modifier.padding(horizontal = EDGE), onClick = onRetry)
    }
    exchange.answer?.let { answer ->
        SelectionContainer { Text(answer.text, Modifier.padding(horizontal = EDGE), style = MaterialTheme.typography.bodyLarge) }
        answer.sources.forEach { SourceRow(it, today) { onOpen(it.callId, it.startMs) } }
    }
}

@Composable
private fun SourceRow(source: Source, today: LocalDate, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(onClickLabel = tr("Otevřít hovor"), onClick = onClick).heightIn(min = 48.dp).padding(horizontal = EDGE),
    Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Icon(if (source.startMs != null) AppIcons.Play else AppIcons.Phone, null, tint = quiet)
    val place = source.startMs?.let { tr(", čas {0}", formatDuration((it / 1000).toInt())) }.orEmpty()
    Text("${source.who}, ${momentLabel(source.startedAt, today)}$place", style = MaterialTheme.typography.bodyMedium, color = quiet)
}
