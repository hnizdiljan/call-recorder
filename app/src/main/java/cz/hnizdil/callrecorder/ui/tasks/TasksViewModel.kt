package cz.hnizdil.callrecorder.ui.tasks

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cz.hnizdil.callrecorder.data.OpenTask
import cz.hnizdil.callrecorder.data.SummaryDao
import cz.hnizdil.callrecorder.data.TaskOwner
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class TaskSection(val title: String, val tasks: List<OpenTask>)

/** Společný stav aktivní záložky a jejích sekcí; [sections] == null značí přechodné načítání záložky. */
data class TasksUiState(val showDone: Boolean = false, val sections: List<TaskSection>? = null)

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
    val showDone = MutableStateFlow(false)
    private val today = MutableStateFlow(LocalDate.now())

    /** Pozoruje vždy jen aktivní záložku, při přepnutí vyčistí staré položky a třídí mimo hlavní vlákno. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val uiState: StateFlow<TasksUiState> = showDone
        .flatMapLatest { done ->
            flow {
                emit(TasksUiState(done, null))
                val source = if (done) {
                    summaries.observeDoneTasks().map { listOf(TaskSection("", it)).filter { s -> s.tasks.isNotEmpty() } }
                } else {
                    combine(summaries.observeOpenTasks(), today, ::groupTasks)
                }
                emitAll(source.map { TasksUiState(done, it) })
            }
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TasksUiState())

    /** null, dokud se úkoly aktuální záložky nenačtou. */
    val sections: StateFlow<List<TaskSection>?> = uiState
        .map { it.sections }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun setShowDone(done: Boolean) { showDone.value = done }

    fun setToday(date: LocalDate) { today.value = date }

    fun setDone(taskId: Long, done: Boolean) = viewModelScope.launch { summaries.setTaskDone(taskId, done) }
}
