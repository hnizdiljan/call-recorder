package cz.hnizdil.callrecorder.recording

import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import cz.hnizdil.callrecorder.recording.CallSessionController.Companion.STATE_IDLE
import cz.hnizdil.callrecorder.recording.CallSessionController.Companion.STATE_OFFHOOK
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UnreportedCallsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val telegram = "org.telegram.messenger"

    /** Průběh skutečného hovoru z Telegramu: vyzvánění, spojení, konec. */
    @Test
    fun telegramCallStartsWhenConnectedAndEndsOnce() = runTest {
        val shown = MutableStateFlow(false); val mode = MutableStateFlow(false); val mic = MutableStateFlow(false)
        val seen = mutableListOf<Boolean>()
        val job = launch { appCallRuns(shown, mode, mic).collect { seen += it } }
        runCurrent()
        shown.value = true; mode.value = true; advanceTimeBy(6_000)
        mode.value = false; advanceTimeBy(13_000)
        assertEquals("vyzvánění se nenahrává", listOf(false), seen)
        mode.value = true; mic.value = true; advanceTimeBy(2_000)
        mic.value = false; advanceTimeBy(2_000)
        assertEquals("ztlumený mikrofon hovor neukončí", listOf(false, true), seen)
        mode.value = false; runCurrent()
        shown.value = false; runCurrent()
        assertEquals(listOf(false, true, false), seen)
        job.cancel()
    }

    /** Hlasový asistent nebo hra mají mikrofon i režim hovoru, ale žádné upozornění na hovor. */
    @Test
    fun withoutNotificationNothingIsRecorded() = runTest {
        val seen = mutableListOf<Boolean>()
        val job = launch { appCallRuns(MutableStateFlow(false), MutableStateFlow(true), MutableStateFlow(true)).collect { seen += it } }
        advanceTimeBy(10_000)
        assertEquals(listOf(false), seen)
        job.cancel()
    }

    @Test
    fun appCallAloneIsRecorded() {
        val switch = CallSwitch()
        assertEquals(emptyList<Int>(), switch.next(STATE_IDLE, false))
        assertEquals(listOf(STATE_OFFHOOK), switch.next(STATE_IDLE, true))
        assertEquals(listOf(STATE_IDLE), switch.next(STATE_IDLE, false))
    }

    /** WhatsApp hovor telefonu hlásí: nahrává se jednou, i když jeho upozornění zmizí později. */
    @Test
    fun reportedAppCallIsRecordedOnce() {
        val switch = CallSwitch()
        assertEquals(listOf(STATE_OFFHOOK), switch.next(STATE_OFFHOOK, false))
        assertEquals(emptyList<Int>(), switch.next(STATE_OFFHOOK, true))
        assertEquals(listOf(STATE_IDLE), switch.next(STATE_IDLE, true))
        assertEquals(emptyList<Int>(), switch.next(STATE_IDLE, false))
        assertEquals("další hovor z Telegramu", listOf(STATE_OFFHOOK), switch.next(STATE_IDLE, true))
    }

    /** Běžný hovor během Telegramu je s někým jiným a patří do vlastní nahrávky. */
    @Test
    fun phoneCallDuringAppCallHasItsOwnRecording() {
        val switch = CallSwitch()
        switch.next(STATE_IDLE, true)
        assertEquals(emptyList<Int>(), switch.next(RINGING, true))
        assertEquals(listOf(STATE_IDLE, STATE_OFFHOOK), switch.next(STATE_OFFHOOK, true))
        assertEquals(listOf(STATE_IDLE), switch.next(STATE_IDLE, false))
    }

    /** Zmeškaný hovor musí dojít až k nahrávání, aby po něm nezůstalo jméno volajícího. */
    @Test
    fun missedCallIsPassedOn() {
        val switch = CallSwitch()
        assertEquals(listOf(RINGING), switch.next(RINGING, false))
        assertEquals(listOf(STATE_IDLE), switch.next(STATE_IDLE, false))
    }

    @Test
    fun telegramKeepsTheNameInText() {
        val running = Notification.Builder(context, "other").setContentTitle("Probíhající hovor v Telegramu").setContentText("Eva Malá").setOngoing(true).build()
        assertEquals(AppCall(telegram, "Eva Malá", ongoing = true), running.appCall(telegram, 201))
        assertNull("jiné upozornění Telegramu", running.appCall(telegram, 5))
        assertNull("stejné číslo u jiné aplikace", running.appCall("com.whatsapp", 201))
    }

    @Test
    fun callStyleNamesTheCaller() {
        val intent = PendingIntent.getActivity(context, 0, Intent(), PendingIntent.FLAG_IMMUTABLE)
        val ongoing = Notification.Builder(context, "calls")
            .setStyle(Notification.CallStyle.forOngoingCall(Person.Builder().setName("Eva Malá").build(), intent)).build()
        assertEquals(AppCall("com.whatsapp", "Eva Malá", ongoing = true), ongoing.appCall("com.whatsapp"))
    }

    @Test
    fun removedAndChangedNotificationsAreTracked() {
        val source = AppCallNotifications()
        source.connected(emptyMap())
        source.posted("a", AppCall(telegram, null))
        source.posted("a", AppCall(telegram, "Eva"))
        assertEquals(mapOf("a" to AppCall(telegram, "Eva")), source.calls.value)
        source.posted("a", null)
        assertEquals("upozornění už o hovoru není", emptyMap<String, AppCall>(), source.calls.value)
        source.posted("b", AppCall(telegram, "Jan")); source.disconnected()
        assertEquals(emptyMap<String, AppCall>(), source.calls.value)
    }

    private companion object {
        const val RINGING = 1
    }
}
