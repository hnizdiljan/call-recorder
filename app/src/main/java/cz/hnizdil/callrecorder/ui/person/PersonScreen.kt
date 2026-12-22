package cz.hnizdil.callrecorder.ui.person

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.hnizdil.callrecorder.data.TaskOwner
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.ui.calls.CallRow
import cz.hnizdil.callrecorder.ui.components.AppBar
import cz.hnizdil.callrecorder.ui.components.AppIcons
import cz.hnizdil.callrecorder.ui.components.EDGE
import cz.hnizdil.callrecorder.ui.components.EmptyState
import cz.hnizdil.callrecorder.ui.components.Explanation
import cz.hnizdil.callrecorder.ui.components.SectionTitle
import cz.hnizdil.callrecorder.ui.components.SettingRow
import cz.hnizdil.callrecorder.ui.components.rememberUndo
import cz.hnizdil.callrecorder.ui.momentLabel
import cz.hnizdil.callrecorder.ui.tasks.TaskRow
import cz.hnizdil.callrecorder.ui.tasks.addToCalendar
import cz.hnizdil.callrecorder.ui.tasks.rememberToday
import cz.hnizdil.callrecorder.ui.tasks.taskDoneText

/** Historie s jedním člověkem: o čem byla řeč naposledy, co je mezi vámi otevřené a všechny hovory. */
@Composable
fun PersonScreen(viewModel: PersonViewModel, onOpenCall: (Long) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val person by viewModel.person.collectAsStateWithLifecycle()
    val today = rememberToday()
    var choosing by rememberSaveable { mutableStateOf(false) }
    val missing by viewModel.missing.collectAsStateWithLifecycle()
    val undo = rememberUndo()
    Scaffold(topBar = { AppBar(person?.who.orEmpty(), onBack) }, snackbarHost = { SnackbarHost(undo.host) }) { padding ->
        if (missing || person?.sections?.isEmpty() == true) {
            return@Scaffold EmptyState(AppIcons.Phone, tr("Žádné hovory"), tr("Hovory s tímto člověkem už v telefonu nejsou."), Modifier.padding(padding).verticalScroll(rememberScrollState()))
        }
        val p = person ?: return@Scaffold
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(bottom = 24.dp)) {
            item(key = "totals") { Explanation(p.totals) }
            if (p.canHaveRule) item(key = "rule") { SettingRow(tr("Soukromí"), p.rule.label + p.ruleOf?.let { tr(", podle kontaktu {0} se stejným číslem", it) }.orEmpty(), onClick = { choosing = true }) }
            p.last?.let { (call, summary) ->
                item(key = "last") {
                    SectionTitle(tr("Naposledy, {0}", momentLabel(call.startedAt, today)))
                    Column(
                        Modifier.fillMaxWidth().clickable { onOpenCall(call.id) }.padding(horizontal = EDGE, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(summary.title, style = MaterialTheme.typography.titleMedium)
                        Text(summary.summary, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
            if (p.tasks.isNotEmpty()) item(key = "tasks-title") { SectionTitle(tr("Otevřené úkoly")) }
            items(p.tasks, key = { "task-${it.task.id}" }) { item ->
                val owner = when (item.task.owner) {
                    TaskOwner.ME -> tr("Vy")
                    TaskOwner.OTHER -> p.who
                    TaskOwner.UNKNOWN -> tr("Není jasné, čí")
                }
                TaskRow(
                    item.task, owner, today, Modifier.animateItem().padding(horizontal = 8.dp), onDone = { done -> viewModel.setDone(item.task.id, done); undo.show(taskDoneText(done)) { viewModel.setDone(item.task.id, !done) } },
                    onCalendar = { context.addToCalendar(item.task, p.who, item.startedAt) }, onClick = { onOpenCall(item.task.callId) },
                )
            }
            p.sections.forEach { section ->
                item(key = "day-" + section.dayLabel) { SectionTitle(section.dayLabel) }
                items(section.items, key = { it.id }) { call ->
                    if (call.id != section.items.first().id) HorizontalDivider(Modifier.padding(horizontal = EDGE))
                    CallRow(call, viewModel::segments, onRetry = null, showInitials = false) { onOpenCall(call.id) }
                }
            }
        }
        if (choosing) RuleDialog(p.who, p.rule, p.sharedWith, onDismiss = { choosing = false }) { choosing = false; viewModel.setRule(it) }
    }
}
