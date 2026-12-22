package cz.hnizdil.callrecorder.ui.setup

import android.Manifest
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

    /** Jen odepřené povolení, na které se Android už nezeptá, vede do nastavení telefonu. */
    @Test fun blockedAfterFinalDenial() {
        val results = mapOf(Manifest.permission.RECORD_AUDIO to false, Manifest.permission.READ_CONTACTS to false, Manifest.permission.READ_CALL_LOG to true)
        assertEquals(setOf(SetupItem.MICROPHONE), blockedItems(results) { it == Manifest.permission.READ_CONTACTS })
    }

    @Test fun directOnlyDoesNotNeedTheMicrophone() {
        val granted = SetupItem.entries.toSet() - SetupItem.MICROPHONE
        assertTrue(SetupStatus(granted, directOnly = true).isComplete)
        assertEquals(listOf(SetupItem.MICROPHONE), SetupStatus(granted).missing)
    }

    /** Komu telefonuje jen přes operátora, toho přístup k upozorněním nemá obtěžovat. */
    @Test fun notificationAccessOnlyWithCallApps() {
        val granted = SetupItem.entries.toSet() - SetupItem.APP_CALLS
        assertEquals(listOf(SetupItem.APP_CALLS), SetupStatus(granted).missing)
        assertTrue(SetupStatus(granted, callApps = false).isComplete)
    }

    @Test fun completeWhenAllDone() =
        assertTrue(SetupStatus(SetupItem.entries.toSet()).isComplete)
}
