package cz.hnizdil.callrecorder.ui.tasks

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cz.hnizdil.callrecorder.data.OpenTask
import cz.hnizdil.callrecorder.data.SummaryDao
import cz.hnizdil.callrecorder.data.TaskOwner
import java.time.LocalDate
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class TaskSection(val title: String, val tasks: List<OpenTask>)

/** Moje úkoly podle naléhavosti, pak čekání na ostatní. Úkoly bez jasného vlastníka patří k mým, ať nezapadnou. */
fun groupTasks(tasks: List<OpenTask>, today: LocalDate): List<TaskSection> {
    val (others, mine) = tasks.partition { it.task.owner == TaskOwner.OTHER }
    val byUrgency = mine.groupBy { open ->
        val due = open.task.due?.let(LocalDate::parse)
        when {
            due == null || due > today -> "Později"
            due == today -> "Dnes"
            else -> "Po termínu"
        }
    }
    return listOf("Po termínu", "Dnes", "Později").map { TaskSection(it, byUrgency[it].orEmpty()) }
        .plus(TaskSection("Čekám na druhé", others)).filter { it.tasks.isNotEmpty() }
}

class TasksViewModel(private val summaries: SummaryDao) : ViewModel() {
    /** null, dokud se úkoly nenačtou. */
    val open: StateFlow<List<OpenTask>?> = summaries.observeOpenTasks().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val done: StateFlow<List<OpenTask>?> = summaries.observeDoneTasks().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun setDone(taskId: Long, done: Boolean) = viewModelScope.launch { summaries.setTaskDone(taskId, done) }
}
