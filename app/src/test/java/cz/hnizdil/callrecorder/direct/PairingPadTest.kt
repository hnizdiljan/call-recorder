package cz.hnizdil.callrecorder.direct

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PairingPadTest {
    private val events = mutableListOf<String>()
    private val pad = PairingPad(ApplicationProvider.getApplicationContext<Context>(), onCode = { events += it }, onCancel = { events += "zrušeno" })

    private fun View.all(): List<View> = listOf(this) + if (this is ViewGroup) (0 until childCount).flatMap { getChildAt(it).all() } else emptyList()
    private fun press(vararg keys: String) = keys.forEach { key ->
        pad.shown!!.all().first { it is TextView && it.hasOnClickListeners() && it.text == key }.performClick()
    }

    @Test
    fun codeIsSentAfterLastDigit() {
        pad.show()
        press("⌫", "1", "2", "9", "⌫", "3", "0", "5")
        assertEquals(emptyList<String>(), events)
        press("6")
        assertEquals(listOf("123056"), events)
        assertNull("číselnice zmizí sama", pad.shown)
    }

    @Test
    fun newWindowStartsEmpty() {
        pad.show(); press("1", "2", "3")
        pad.show(); press("4", "5", "6", "7", "8", "9")
        assertEquals(listOf("456789"), events)
    }

    /** Na malém displeji nebo naležato by číslice kód zakryly. */
    @Test
    fun keysCanBeHiddenToReadCode() {
        pad.show(); press("1", "2", "Schovat")
        assertFalse(pad.shown!!.all().first { it is TextView && it.text == "5" }.isShownIn(pad.shown!!))
        press("Ukázat", "3", "4", "5", "6")
        assertEquals(listOf("123456"), events)
    }

    private fun View.isShownIn(root: View): Boolean = visibility == View.VISIBLE && (this === root || (parent as View).isShownIn(root))

    @Test
    fun cancelHidesPad() {
        pad.show(); press("1", "Zrušit")
        assertEquals(listOf("zrušeno"), events)
        assertNull(pad.shown)
    }
}
