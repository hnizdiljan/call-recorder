package cz.hnizdil.callrecorder.recording

import android.media.AudioDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Test

class AndroidCallAudioOutputTest {
    @Test
    fun mapsDevicesToRoutes() {
        assertEquals(CallRoute.EARPIECE, AndroidCallAudioOutput.routeOf(listOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)))
        assertEquals(CallRoute.SPEAKER, AndroidCallAudioOutput.routeOf(listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)))
        assertEquals(CallRoute.HEADSET, AndroidCallAudioOutput.routeOf(listOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO)))
        assertEquals(CallRoute.HEADSET, AndroidCallAudioOutput.routeOf(listOf(AudioDeviceInfo.TYPE_WIRED_HEADPHONES)))
        assertEquals(CallRoute.UNKNOWN, AndroidCallAudioOutput.routeOf(emptyList()))
    }

    @Test
    fun bluetoothWithAndroidAutoIsCar() {
        assertEquals(CallRoute.CAR, AndroidCallAudioOutput.routeOf(listOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO)) { true })
        // Hovor přepnutý v autě zpátky do telefonu se chová jako obyčejný.
        assertEquals(CallRoute.EARPIECE, AndroidCallAudioOutput.routeOf(listOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)) { true })
        assertEquals(CallRoute.HEADSET, AndroidCallAudioOutput.routeOf(listOf(AudioDeviceInfo.TYPE_WIRED_HEADSET)) { true })
    }
}
