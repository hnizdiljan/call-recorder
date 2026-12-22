package cz.hnizdil.callrecorder.ui.tasks

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.hnizdil.callrecorder.data.OpenTask
import cz.hnizdil.callrecorder.data.TaskOwner
import cz.hnizdil.callrecorder.ui.callerName
import cz.hnizdil.callrecorder.ui.components.AppBar
import cz.hnizdil.callrecorder.ui.components.AppIcons
import cz.hnizdil.callrecorder.ui.components.EDGE
import cz.hnizdil.callrecorder.ui.components.EmptyState
import cz.hnizdil.callrecorder.ui.components.Pill
import cz.hnizdil.callrecorder.ui.components.SectionTitle
import kotlinx.coroutines.launch

/** Úkoly ze všech hovorů. */
@Composable
fun TasksScreen(viewModel: TasksViewModel, onOpenCall: (Long) -> Unit) {
    val ui by viewModel.uiState.collectAsStateWithLifecycle()
    val showDone by viewModel.showDone.collectAsStateWithLifecycle()
    val today = rememberToday()
    LaunchedEffect(today) { viewModel.setToday(today) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    fun mark(task: OpenTask, isDone: Boolean) {
        viewModel.setDone(task.task.id, isDone)
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            val result = snackbar.showSnackbar(if (isDone) "Úkol je hotový" else "Úkol je zase otevřený", "Vrátit", duration = SnackbarDuration.Short)
            if (result == SnackbarResult.ActionPerformed) viewModel.setDone(task.task.id, !isDone)
        }
    }
    Scaffold(topBar = { AppBar("Úkoly") }, snackbarHost = { SnackbarHost(snackbar) }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(bottom = 16.dp)) {
            item(key = "filters", contentType = "filters") {
                Row(Modifier.padding(horizontal = EDGE), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("Otevřené", !showDone) { viewModel.setShowDone(false) }
                    Pill("Hotové", showDone) { viewModel.setShowDone(true) }
                }
            }
            val loaded = ui.sections.takeIf { ui.showDone == showDone } ?: return@LazyColumn
            if (loaded.isEmpty()) item(key = "empty", contentType = "empty") {
                if (showDone) {
                    EmptyState(AppIcons.Tasks, "Zatím nic hotového", "Odškrtnuté úkoly najdete tady.")
                } else {
                    EmptyState(AppIcons.Tasks, "Žádné otevřené úkoly", "Co si v hovoru domluvíte, se tu objeví po jeho shrnutí.")
                }
            }
            loaded.forEach { section ->
                if (section.title.isNotEmpty()) item(key = section.title, contentType = "section") { SectionTitle(section.title) }
                items(section.tasks, key = { it.task.id }, contentType = { "task" }) { item ->
                    val who = callerName(item.contactName, item.phoneNumber, item.app)
                    val unclear = if (item.task.owner == TaskOwner.UNKNOWN) "není jasné, čí" else null
                    TaskRow(
                        item.task, listOfNotNull(who, unclear).joinToString(", "), today, Modifier.animateItem().padding(horizontal = 8.dp),
                        onDone = { mark(item, it) }, onCalendar = { context.addToCalendar(item.task, who, item.startedAt) }, onClick = { onOpenCall(item.task.callId) },
                    )
                }
            }
        }
    }
}
