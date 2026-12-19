package cz.hnizdil.callrecorder.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class InCallAudioTest {
    private class FakeOutput : CallAudioOutput {
        override var route = CallRoute.UNKNOWN
        override var volumeRoute = CallRoute.EARPIECE
        val volumes = mutableMapOf(CallRoute.EARPIECE to 13, CallRoute.SPEAKER to 9, CallRoute.HEADSET to 7, CallRoute.CAR to 5)
        override var volume: Int
            get() = volumes.getValue(volumeRoute)
            set(value) { volumes[volumeRoute] = value }
        override val maxVolume = 15
        override var savedVolume: Int? = null
        var listener: (() -> Unit)? = null
        override fun observe(onChange: () -> Unit) { listener = onChange }
        override fun stopObserving() { listener = null }
        fun switchTo(next: CallRoute) {
            route = next
            if (next != CallRoute.UNKNOWN) volumeRoute = next
            listener?.invoke()
        }
    }

    private val output = FakeOutput()
    private val audio = DefaultInCallAudio(output)
    private var warnings = 0
    /** Při zavěšení telefon nejdřív opustí režim hovoru, teprve pak se o tom dozví aplikace. */
    private fun hangUp() { output.route = CallRoute.UNKNOWN; audio.stop() }
    private fun start(raise: Boolean = true) = audio.start(raise) { warnings++ }

    @Test
    fun earpieceIsRaisedToMaximumAndRestored() {
        start(); output.switchTo(CallRoute.EARPIECE)
        assertEquals(15, output.volumes[CallRoute.EARPIECE])
        hangUp()
        assertEquals(13, output.volumes[CallRoute.EARPIECE])
        assertEquals(null, output.listener)
        assertEquals(0, warnings)
    }

    @Test
    fun routeKnownAtStartIsHandledImmediately() {
        output.route = CallRoute.EARPIECE
        start()
        assertEquals(15, output.volumes[CallRoute.EARPIECE])
    }

    @Test
    fun turnedOff_volumeIsNotTouched() {
        start(raise = false); output.switchTo(CallRoute.EARPIECE); hangUp()
        assertEquals(13, output.volumes[CallRoute.EARPIECE])
    }

    @Test
    fun headsetWarnsOnceAndKeepsItsVolume() {
        start(); output.switchTo(CallRoute.HEADSET); output.switchTo(CallRoute.HEADSET)
        assertEquals(1, warnings)
        hangUp()
        assertEquals(7, output.volumes[CallRoute.HEADSET])
    }

    @Test
    fun speakerVolumeIsNotTouched() {
        start(); output.switchTo(CallRoute.SPEAKER); hangUp()
        assertEquals(9, output.volumes[CallRoute.SPEAKER])
    }

    @Test
    fun volumeChangedByUserIsKept() {
        start(); output.switchTo(CallRoute.EARPIECE)
        output.volume = 10
        hangUp()
        assertEquals(10, output.volumes[CallRoute.EARPIECE])
    }

    @Test
    fun endingOnAnotherRoute_restoresEarpieceInNextCall() {
        start(); output.switchTo(CallRoute.EARPIECE); output.switchTo(CallRoute.SPEAKER); hangUp()
        assertEquals(9, output.volumes[CallRoute.SPEAKER])
        start(); output.switchTo(CallRoute.EARPIECE); hangUp()
        assertEquals(13, output.volumes[CallRoute.EARPIECE])
    }

    @Test
    fun volumeIsRestoredAfterAppWasKilledDuringCall() {
        start(); output.switchTo(CallRoute.EARPIECE)
        output.route = CallRoute.UNKNOWN
        DefaultInCallAudio(output).restoreLeftoverVolume()
        assertEquals(13, output.volumes[CallRoute.EARPIECE])
        assertEquals(null, output.savedVolume)
    }

    @Test
    fun unknownRouteChangesNothing() {
        start(); output.switchTo(CallRoute.UNKNOWN); hangUp()
        assertEquals(0, warnings)
        assertFalse(output.volumes.values.contains(15))
    }

    /** V autě druhou stranu zachytí mikrofon telefonu, není před čím varovat. */
    @Test
    fun carNeitherWarnsNorChangesVolume() {
        start(); output.switchTo(CallRoute.CAR); hangUp()
        assertEquals(0, warnings)
        assertEquals(5, output.volumes[CallRoute.CAR])
    }
}
