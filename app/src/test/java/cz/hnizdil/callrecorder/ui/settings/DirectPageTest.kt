package cz.hnizdil.callrecorder.ui.settings

import android.app.Application
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DirectPageTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    /** Android 17 aplikaci tvrdil, že jsou vývojářské možnosti vypnuté, a ta pak otevřela jen informace o telefonu. */
    @Test
    fun developerOptionsOpenEvenWhenReportedOff() {
        Settings.Global.putInt(app.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0)
        app.openWirelessDebugging()
        val intent = shadowOf(app).nextStartedActivity
        assertEquals(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS, intent.action)
        assertEquals("toggle_adb_wireless", intent.getStringExtra(":settings:fragment_args_key"))
    }
}
