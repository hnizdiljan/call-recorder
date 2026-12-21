package cz.hnizdil.callrecorder.direct

import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UsbChangesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    /** Stav USB systém hlásí i hned po registraci, to ale žádná změna není. */
    @Suppress("DEPRECATION")
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun onlyChangesAfterRegistrationAreReported() = runTest(UnconfinedTestDispatcher()) {
        context.sendStickyBroadcast(Intent(USB_STATE))
        var changes = 0
        val watching = backgroundScope.launch { usbChanges(context).collect { changes++ } }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, changes)
        repeat(2) {
            context.sendBroadcast(Intent(USB_STATE))
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertEquals(2, changes)
        watching.cancel()
        context.sendBroadcast(Intent(USB_STATE))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, changes)
    }

    /** Otevřené nastavení aplikace stav během čekání přepíše na Off, pomocník se přesto musí vrátit. */
    @Test
    fun helperRunningBeforeChangeIsRemembered() = runTest {
        val state = MutableStateFlow<DirectState>(DirectState.Running)
        var restarts = 0
        val watching = launch { flowOf(Unit).whileRunning(state).collect { restarts++ } }
        testScheduler.advanceTimeBy(1_000)
        state.value = DirectState.Off
        watching.join()
        assertEquals(1, restarts)
        flowOf(Unit).whileRunning(state).collect { restarts++ }
        assertEquals("nabíječka bez pomocníka", 1, restarts)
    }

    /** Vypnuté službě usnadnění Android příjemce odebere dřív, než se sledování stihne ukončit. */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun watchingEndsAfterServiceIsGone() = runTest(UnconfinedTestDispatcher()) {
        val service = object : ContextWrapper(context) {
            override fun unregisterReceiver(receiver: BroadcastReceiver) = throw IllegalArgumentException("Receiver not registered")
        }
        launch { usbChanges(service).collect {} }.cancelAndJoin()
    }
}
