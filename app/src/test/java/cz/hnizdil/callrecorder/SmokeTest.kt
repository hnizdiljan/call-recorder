package cz.hnizdil.callrecorder

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SmokeTest {
    @Test
    fun appNameIsCallRecorder() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("Call Recorder", context.getString(R.string.app_name))
    }
}
