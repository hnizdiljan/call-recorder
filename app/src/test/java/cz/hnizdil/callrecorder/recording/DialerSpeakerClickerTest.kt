package cz.hnizdil.callrecorder.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DialerSpeakerClickerTest {
    private fun node(text: String? = null, desc: String? = null, id: String? = null, clickable: Boolean = true, checked: Boolean = false) =
        NodeSnapshot(text, desc, id, clickable, checked)

    @Test fun czechText() =
        assertEquals(1, DialerSpeakerClicker.pick(listOf(node("Ztlumit"), node("Reproduktor"))))

    @Test fun englishDescription() =
        assertEquals(0, DialerSpeakerClicker.pick(listOf(node(desc = "Speaker"))))

    @Test fun viewId() =
        assertEquals(0, DialerSpeakerClicker.pick(listOf(node(id = "com.google.android.dialer:id/speaker_button"))))

    @Test fun alreadyCheckedReturnsNull() =
        assertNull(DialerSpeakerClicker.pick(listOf(node("Hlasitý odposlech", checked = true))))

    @Test fun prefersClickable() =
        assertEquals(1, DialerSpeakerClicker.pick(listOf(node("Reproduktor", clickable = false), node(desc = "reproduktor"))))

    @Test fun nothingMatches() =
        assertNull(DialerSpeakerClicker.pick(listOf(node("Klávesnice"), node("Ztlumit"))))
}
