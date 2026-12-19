package cz.hnizdil.callrecorder.recording

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SilenceDetectorTest {
    @Test fun emptyIsSilent() = assertTrue(SilenceDetector.isMostlySilent(emptyList()))

    @Test fun eightyPercentSilentIsSilent() =
        assertTrue(SilenceDetector.isMostlySilent(List(8) { -90 } + List(2) { -30 }))

    /** Skutečný hovor z Pixelu: tichý, ale srozumitelný. */
    @Test fun quietButUsableCallIsNotSilent() = assertFalse(
        SilenceDetector.isMostlySilent(
            listOf(
                -68, -64, -68, -73, -72, -71, -55, -50, -49, -64, -68, -46, -62, -71, -50, -54, -67, -54,
                -64, -45, -41, -58, -69, -66, -63, -56, -53, -59, -44, -52, -67, -62, -69, -51, -68, -59,
            ),
        ),
    )

    @Test fun seventyPercentSilentIsNotSilent() =
        assertFalse(SilenceDetector.isMostlySilent(List(7) { -90 } + List(3) { -30 }))
}
