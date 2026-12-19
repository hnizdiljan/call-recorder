package cz.hnizdil.callrecorder.ui.tasks

import cz.hnizdil.callrecorder.data.OpenTask
import cz.hnizdil.callrecorder.data.TaskEntity
import cz.hnizdil.callrecorder.data.TaskOwner
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TasksViewModelTest {
    private val today = LocalDate.of(2026, 12, 18)
    private fun open(id: Long, owner: TaskOwner, due: String? = null) =
        OpenTask(TaskEntity(id, 1, "úkol $id", owner, due), "Jan", null, 0, "Nabídka")
    private fun groups(vararg tasks: OpenTask) = groupTasks(tasks.toList(), today).map { s -> s.title to s.tasks.map { it.task.id } }

    @Test
    fun myTasksAreSplitByUrgency() = assertEquals(
        listOf("Po termínu" to listOf(1L), "Dnes" to listOf(2L), "Později" to listOf(3L, 4L), "Čekám na druhé" to listOf(5L, 6L)),
        groups(
            open(1, TaskOwner.ME, "2026-12-17"), open(2, TaskOwner.ME, "2026-12-18"), open(3, TaskOwner.ME, "2026-12-19"),
            open(4, TaskOwner.ME), open(5, TaskOwner.OTHER, "2026-12-01"), open(6, TaskOwner.OTHER),
        ),
    )

    @Test
    fun unclearTasksBelongToMine() = assertEquals(listOf("Později" to listOf(1L)), groups(open(1, TaskOwner.UNKNOWN)))

    @Test
    fun nothingMeansNoSections() = assertTrue(groupTasks(emptyList(), today).isEmpty())
}
