package cz.hnizdil.callrecorder.ui.tasks

import android.provider.CalendarContract.EXTRA_EVENT_ALL_DAY
import android.provider.CalendarContract.EXTRA_EVENT_BEGIN_TIME
import android.provider.CalendarContract.EXTRA_EVENT_END_TIME
import android.provider.CalendarContract.Events
import cz.hnizdil.callrecorder.data.TaskEntity
import cz.hnizdil.callrecorder.data.TaskOwner
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CalendarEventTest {
    private val prague = ZoneId.of("Europe/Prague")
    private fun intent(due: String?, time: String? = null) =
        calendarIntent(TaskEntity(callId = 1, text = "Sejít se", owner = TaskOwner.ME, due = due, time = time), "Jan", 1_797_585_300_000, prague)

    @Test
    fun meetingHasItsHour() = with(intent("2026-12-21", "14:30")!!) {
        assertEquals("Sejít se", getStringExtra(Events.TITLE))
        assertEquals("Z hovoru: Jan, 18. 12. 2026 10:15", getStringExtra(Events.DESCRIPTION))
        assertEquals(Instant.parse("2026-12-21T13:30:00Z").toEpochMilli(), getLongExtra(EXTRA_EVENT_BEGIN_TIME, 0))
        assertEquals(Instant.parse("2026-12-21T14:30:00Z").toEpochMilli(), getLongExtra(EXTRA_EVENT_END_TIME, 0))
        assertEquals(false, getBooleanExtra(EXTRA_EVENT_ALL_DAY, true))
    }

    @Test
    fun taskWithoutHourTakesTheWholeDay() = with(intent("2026-12-21")!!) {
        assertEquals(true, getBooleanExtra(EXTRA_EVENT_ALL_DAY, false))
        assertEquals(Instant.parse("2026-12-21T00:00:00Z").toEpochMilli(), getLongExtra(EXTRA_EVENT_BEGIN_TIME, 0))
    }

    @Test
    fun taskWithoutDateHasNoEvent() = assertNull(intent(null))
}
