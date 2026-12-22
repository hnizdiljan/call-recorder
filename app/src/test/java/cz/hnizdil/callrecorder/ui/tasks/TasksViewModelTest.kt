package cz.hnizdil.callrecorder.ui.tasks

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import cz.hnizdil.callrecorder.data.AppDatabase
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.data.OpenTask
import cz.hnizdil.callrecorder.data.TaskEntity
import cz.hnizdil.callrecorder.data.TaskOwner
import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TasksViewModelTest {
    private val today = LocalDate.of(2026, 12, 18)
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
        .allowMainThreadQueries().build()

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() { Dispatchers.resetMain(); db.close() }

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

    @Test
    fun switchingTabsAndChangingDayRegroupsSections() = runTest {
        val callId = db.callDao().insert(
            CallEntity(startedAt = 1_000L, audioSource = AudioSourceOption.MIC, speakerMethod = SpeakerMethod.OFF, status = CallStatus.RECORDED),
        )
        db.summaryDao().insertTasks(
            listOf(
                TaskEntity(callId = callId, text = "Dnešní úkol", owner = TaskOwner.ME, due = "2026-12-18"),
                TaskEntity(callId = callId, text = "Hotový úkol", owner = TaskOwner.ME, due = null, done = true),
            ),
        )
        val vm = TasksViewModel(db.summaryDao())
        vm.setToday(today)

        val openSections = vm.uiState.first { !it.sections.isNullOrEmpty() }.sections!!
        assertEquals(listOf("Dnes"), openSections.map { it.title })
        assertEquals(listOf("Dnešní úkol"), openSections.single().tasks.map { it.task.text })

        vm.setToday(today.plusDays(1))
        val overdueSections = vm.uiState.first { it.sections.orEmpty().any { s -> s.title == "Po termínu" } }.sections!!
        assertEquals(listOf("Po termínu"), overdueSections.map { it.title })

        vm.setShowDone(true)
        val doneState = vm.uiState.first { it.showDone && it.sections != null }
        assertEquals(true, doneState.showDone)
        assertEquals(listOf("Hotový úkol"), doneState.sections!!.single().tasks.map { it.task.text })
    }

    @Test
    fun emptyDoneTabEmitsEmptySections() = runTest {
        val vm = TasksViewModel(db.summaryDao())
        vm.setShowDone(true)
        val doneSections = vm.uiState.first { it.showDone && it.sections != null }.sections!!
        assertTrue(doneSections.isEmpty())
    }
}
