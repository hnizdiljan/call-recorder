package cz.hnizdil.callrecorder.reminders

import cz.hnizdil.callrecorder.data.OpenTask
import cz.hnizdil.callrecorder.data.TaskEntity
import cz.hnizdil.callrecorder.data.TaskOwner
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OverviewTest {
    private val today = LocalDate.of(2026, 12, 21)
    private fun task(text: String, due: String?, owner: TaskOwner = TaskOwner.ME, time: String? = null) =
        OpenTask(TaskEntity(0, 1, text, owner, due, time), "Jan", null, 0, null)

    @Test
    fun onlyWhatMattersTodayIsListed() {
        val tasks = listOf(
            task("Bez termínu", null), task("Zítra", "2026-12-22"), task("Poslat fotku", "2026-12-21"),
            task("Sejít se", "2026-12-21", time = "14:30"), task("Zavolat", "2026-12-21", time = "09:00"),
            task("Zaplatit", "2026-12-20"), task("Dávno", "2026-12-01"), task("Poslat nabídku", "2026-12-21", TaskOwner.OTHER),
            task("Zjistit cenu", "2026-12-14", TaskOwner.UNKNOWN),
        )
        assertEquals(
            Overview(
                "Dnes 3 úkoly, 2 úkoly po termínu, 1 slib od druhých",
                listOf(
                    "09:00 Zavolat (Jan)", "14:30 Sejít se (Jan)", "Poslat fotku (Jan)",
                    "Po termínu: Zaplatit (Jan)", "Po termínu: Zjistit cenu (Jan)", "Jan: Poslat nabídku",
                ),
            ),
            overview(tasks, today),
        )
    }

    @Test
    fun quietDayHasNoOverview() {
        assertNull(overview(emptyList(), today))
        assertNull(overview(listOf(task("Zítra", "2026-12-22"), task("Bez termínu", null)), today))
    }

    @Test
    fun reminderComesAtTheSameLocalTime() {
        val prague = ZoneId.of("Europe/Prague")
        fun at(month: Int, day: Int, hour: Int) = ZonedDateTime.of(2027, month, day, hour, 0, 0, 0, prague)
        assertEquals(at(1, 5, 8), nextReminder(at(1, 5, 7), 480))
        assertEquals("právě teď už přišel", at(1, 6, 8), nextReminder(at(1, 5, 8), 480))
        assertEquals("přes změnu času", at(3, 28, 8), nextReminder(at(3, 27, 9), 480))
    }
}
