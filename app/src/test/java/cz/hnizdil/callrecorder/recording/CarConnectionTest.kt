package cz.hnizdil.callrecorder.recording

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CarConnectionTest {
    /** Napodobuje poskytovatele, kterým Android Auto ohlašuje připojení. */
    class FakeAndroidAuto : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? {
            if (state == BROKEN) throw SecurityException("ne")
            return MatrixCursor(arrayOf("CarConnectionState")).apply { if (state != EMPTY) addRow(arrayOf(state)) }
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, v: ContentValues?): Uri? = null
        override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
        override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
    }

    private val car = CarConnection(ApplicationProvider.getApplicationContext<Context>())

    @Test
    fun readsStateFromAndroidAuto() {
        Robolectric.setupContentProvider(FakeAndroidAuto::class.java, "androidx.car.app.connection")
        state = 2
        assertTrue(car.isConnected())
        for (other in listOf(0, EMPTY, BROKEN)) {
            state = other
            assertFalse("$other", car.isConnected())
        }
    }

    @Test
    fun phoneWithoutAndroidAutoIsNotInCar() = assertFalse(car.isConnected())

    /** Klepnutí na reproduktor by hovor z auta přehodilo do telefonu. */
    @Test
    fun speakerIsNotTurnedOnInCar() = runTest {
        var clicks = 0
        val click = DialerClickAction { clicks++; true }
        assertFalse(AndroidSpeakerphoneController(click) { true }.apply(SpeakerMethod.DIALER_CLICK))
        assertEquals(0, clicks)
        assertTrue(AndroidSpeakerphoneController(click) { false }.apply(SpeakerMethod.DIALER_CLICK))
    }

    private companion object {
        const val EMPTY = -1
        const val BROKEN = -2
        var state = 0
    }
}
