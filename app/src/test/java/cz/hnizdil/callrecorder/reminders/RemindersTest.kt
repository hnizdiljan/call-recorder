package cz.hnizdil.callrecorder.reminders

import android.app.AlarmManager
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import cz.hnizdil.callrecorder.data.AppDatabase
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.data.TaskEntity
import cz.hnizdil.callrecorder.data.TaskOwner
import cz.hnizdil.callrecorder.settings.AppSettings
import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.FakeAppSettingsStore
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemindersTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
    private val store = FakeAppSettingsStore(AppSettings(reminderMinute = 450))
    private val shown = mutableListOf<Overview>()
    private var now = ZonedDateTime.of(2026, 12, 21, 7, 0, 0, 0, ZoneId.of("Europe/Prague"))
    private val reminders = Reminders(context, store, db.summaryDao(), { shown += it }, { now })
    private val alarms = shadowOf(context.getSystemService(AlarmManager::class.java))

    @After fun close() = db.close()

    @Test
    fun alarmFollowsSettings() = runTest {
        reminders.schedule(); reminders.schedule()
        assertEquals(now.plusMinutes(30).toInstant().toEpochMilli(), alarms.scheduledAlarms.single().triggerAtMs)
        store.update { it.copy(reminders = false) }
        reminders.schedule()
        assertEquals(0, alarms.scheduledAlarms.size)
    }

    private suspend fun task() {
        val call = db.callDao().insert(
            CallEntity(startedAt = 1, contactName = "Jan", status = CallStatus.RECORDED, audioSource = AudioSourceOption.MIC, speakerMethod = SpeakerMethod.OFF),
        )
        db.summaryDao().insertTasks(listOf(TaskEntity(callId = call, text = "Poslat fotku", owner = TaskOwner.ME, due = "2026-12-21")))
    }

    @Test
    fun overviewComesOnceADay() = runTest {
        task()
        reminders.schedule()
        assertEquals("před časem nic", 0, shown.size)
        now = now.plusMinutes(40)
        reminders.ring(); reminders.ring(); reminders.schedule()
        assertEquals(listOf("Poslat fotku (Jan)"), shown.single().lines)
    }

    /** Telefon byl v 7:30 vypnutý, nebo aplikaci někdo otevřel dřív, než systém budík doručil. */
    @Test
    fun missedOverviewComesLater() = runTest {
        task()
        reminders.schedule()
        now = now.plusHours(2)
        reminders.schedule(); reminders.schedule()
        assertEquals(1, shown.size)
    }

    @Test
    fun nothingComesAfterInstallationTurningOffOrLate() = runTest {
        task()
        now = now.plusHours(2)
        reminders.schedule()
        assertEquals("po instalaci", 0, shown.size)
        store.update { it.copy(reminders = false, overviewDay = 0) }
        reminders.ring()
        store.update { it.copy(reminders = true) }
        now = now.plusHours(6)
        reminders.schedule()
        assertEquals("odpoledne", 0, shown.size)
    }

    @Test
    fun doneTasksAreSkippedInOverview() = runTest {
        val call = db.callDao().insert(
            CallEntity(startedAt = 1, contactName = "Jan", status = CallStatus.RECORDED, audioSource = AudioSourceOption.MIC, speakerMethod = SpeakerMethod.OFF),
        )
        db.summaryDao().insertTasks(
            listOf(
                TaskEntity(callId = call, text = "Hotový úkol", owner = TaskOwner.ME, due = "2026-12-21", done = true),
            ),
        )
        reminders.schedule()
        now = now.plusMinutes(40)
        reminders.ring()
        assertEquals(0, shown.size)
    }

    /** Při pomalém nebo selhávajícím čtení DB zůstane další budík nastavený a dnešní den se neoznačí jako vyřízený. */
    @Test
    fun slowDaoTimeoutDoesNotMarkDayDoneAndAlarmStillSchedules() = runTest {
        task()
        reminders.schedule()
        now = now.plusMinutes(40)
        val slowDao = object : cz.hnizdil.callrecorder.data.SummaryDao by db.summaryDao() {
            override suspend fun openTasks(): List<cz.hnizdil.callrecorder.data.OpenTask> {
                kotlinx.coroutines.delay(5_000)
                return db.summaryDao().openTasks()
            }
        }
        val slowReminders = Reminders(context, store, slowDao, { shown += it }, { now })
        slowReminders.scheduleAlarmOnly()
        assertEquals(now.plusDays(1).withHour(7).withMinute(30).toInstant().toEpochMilli(), alarms.scheduledAlarms.last().triggerAtMs)
        val timedOut = try {
            kotlinx.coroutines.withTimeout(50) { slowReminders.ring() }
            false
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
            true
        }
        assertEquals(true, timedOut)
        assertEquals(0, shown.size)
        // Dnešní přehled se ještě může dohnat po otevření aplikace.
        reminders.schedule()
        assertEquals(1, shown.size)
    }
}
