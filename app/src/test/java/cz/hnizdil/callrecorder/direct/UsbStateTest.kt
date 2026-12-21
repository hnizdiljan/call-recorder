package cz.hnizdil.callrecorder.direct

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UsbStateTest {
    /** Android 17 na Pixelu aplikacím hlásí vypnuté vývojářské možnosti i ladění, i když zapnuté jsou. */
    @Test
    fun hiddenSettingsAreUnknown() {
        assertNull(usbState(developer = 0, adb = 0))
        assertNull(usbState(developer = null, adb = null))
    }

    @Test
    fun visibleSettingsAreTrusted() {
        assertEquals(true, usbState(developer = 1, adb = 1))
        assertEquals(false, usbState(developer = 1, adb = 0))
        assertNull(usbState(developer = 1, adb = null))
    }
}
