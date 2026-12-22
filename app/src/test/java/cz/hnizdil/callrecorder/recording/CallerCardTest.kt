package cz.hnizdil.callrecorder.recording

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import cz.hnizdil.callrecorder.data.AppDatabase
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.data.SummaryEntity
import cz.hnizdil.callrecorder.data.TaskEntity
import cz.hnizdil.callrecorder.data.TaskOwner
import cz.hnizdil.callrecorder.settings.AppSettings
import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CallerCardTest {
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
        .allowMainThreadQueries().build()

    @After fun close() = db.close()

    private suspend fun call(startedAt: Long, title: String?, number: String = "+420777123456", local: Boolean = false): Long {
        val id = db.callDao().insert(
            CallEntity(
                startedAt = startedAt, phoneNumber = number, contactName = "Jan", status = CallStatus.RECORDED, localOnly = local,
                audioSource = AudioSourceOption.MIC, speakerMethod = SpeakerMethod.OFF,
            ),
        )
        if (title != null) db.summaryDao().insertSummary(SummaryEntity(id, title, "", emptyList()))
        return id
    }

    private suspend fun last(caller: Caller = Caller("777123456", "Jan")) =
        lastTime(caller, db.callDao(), db.summaryDao(), LocalDate.of(2026, 12, 19), ZoneId.of("Europe/Prague"))

    @Test
    fun showsLastTopicAndOpenPromises() = runTest {
        val old = call(1_797_500_000_000, "Starší")
        call(1_797_585_300_000, "Nabídka na servis")
        call(1_797_590_000_000, null)
        db.summaryDao().insertTasks(
            listOf(
                TaskEntity(callId = old, text = "Poslat fotku", owner = TaskOwner.ME, due = null),
                TaskEntity(callId = old, text = "Poslat nabídku", owner = TaskOwner.OTHER, due = null),
                TaskEntity(callId = old, text = "Hotovo", owner = TaskOwner.ME, due = null, done = true),
            ),
        )
        assertEquals(LastTime("Jan", "Naposledy včera: Nabídka na servis", listOf("Vy: Poslat fotku", "Jan: Poslat nabídku")), last())
    }

    @Test
    fun strangerHiddenAndPrivateCallersShowNothing() = runTest {
        call(1_797_585_300_000, "Nabídka")
        assertNull(last(Caller("+420999999999", null)))
        assertNull(last(Caller(null, null)))
        call(1_797_590_000_000, "Zdraví", local = true)
        assertNull(last())
    }

    @Test
    fun callerCardIsHiddenWhenAppLockIsEnabled() {
        assertTrue(shouldShowCallerCard(AppSettings(callerCard = true, locked = false), phoneLocked = false))
        assertFalse(shouldShowCallerCard(AppSettings(callerCard = true, locked = true), phoneLocked = false))
        assertFalse(shouldShowCallerCard(AppSettings(callerCard = true, callerCardWhenLocked = true, locked = true), phoneLocked = true))
        assertFalse(shouldShowCallerCard(AppSettings(callerCard = true, callerCardWhenLocked = false, locked = false), phoneLocked = true))
    }
}
