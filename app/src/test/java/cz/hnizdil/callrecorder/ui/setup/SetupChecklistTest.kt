package cz.hnizdil.callrecorder.ui.setup

import android.content.ComponentName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SetupChecklistTest {
    private val component = ComponentName(
        "cz.hnizdil.callrecorder", "cz.hnizdil.callrecorder.recording.CallRecorderAccessibilityService",
    )

    @Test fun fullFormAmongOthers() = assertTrue(
        isAccessibilityServiceEnabled(
            "a.b/.X:cz.hnizdil.callrecorder/cz.hnizdil.callrecorder.recording.CallRecorderAccessibilityService",
            component,
        ),
    )

    @Test fun shortForm() = assertTrue(
        isAccessibilityServiceEnabled("cz.hnizdil.callrecorder/.recording.CallRecorderAccessibilityService", component),
    )

    @Test fun nullOrEmpty() {
        assertFalse(isAccessibilityServiceEnabled(null, component))
        assertFalse(isAccessibilityServiceEnabled("", component))
    }

    @Test fun otherService() =
        assertFalse(isAccessibilityServiceEnabled("com.other/.Service", component))

    @Test fun missingInEnumOrder() {
        val status = SetupStatus(setOf(SetupItem.MICROPHONE))
        assertEquals(SetupItem.entries.drop(1), status.missing)
        assertFalse(status.isComplete)
    }

    @Test fun directOnlyDoesNotRequireOrClaimMicrophonePermission() {
        val granted = SetupItem.entries.toSet() - SetupItem.MICROPHONE
        val status = SetupStatus(granted, directOnly = true)
        assertTrue(status.isComplete)
        assertFalse(SetupItem.MICROPHONE in status.done)
        assertEquals(listOf(SetupItem.MICROPHONE), SetupStatus(granted).missing)
    }

    @Test fun completeWhenAllDone() =
        assertTrue(SetupStatus(SetupItem.entries.toSet()).isComplete)
}
