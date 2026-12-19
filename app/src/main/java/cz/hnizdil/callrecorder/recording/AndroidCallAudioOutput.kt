package cz.hnizdil.callrecorder.recording

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.core.content.edit

/**
 * Výstup hovoru podle AudioManageru. Trasu zjišťuje jen krátce po začátku hovoru
 * a po ohlášené změně zařízení, nikdy opakovaně.
 */
class AndroidCallAudioOutput(private val context: Context, private val inCar: () -> Boolean) : CallAudioOutput {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private var onChange: (() -> Unit)? = null

    private val check = Runnable { runCatching { onChange?.invoke() } }
    private val deviceListener = AudioManager.OnCommunicationDeviceChangedListener { scheduleCheck() }
    private val modeListener = AudioManager.OnModeChangedListener { scheduleCheck() }
    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = scheduleCheck()
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = scheduleCheck()
    }

    override val route: CallRoute
        get() = if (audio.mode == AudioManager.MODE_IN_CALL || audio.mode == AudioManager.MODE_IN_COMMUNICATION) {
            volumeRoute
        } else {
            CallRoute.UNKNOWN
        }

    override val volumeRoute: CallRoute
        get() = routeOf(audio.getAudioDevicesForAttributes(attributes).map { it.type }, inCar)

    override var volume: Int
        get() = audio.getStreamVolume(AudioManager.STREAM_VOICE_CALL)
        set(value) { runCatching { audio.setStreamVolume(AudioManager.STREAM_VOICE_CALL, value, 0) } }

    override val maxVolume: Int get() = audio.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL)

    private val prefs by lazy { context.getSharedPreferences("call_audio", Context.MODE_PRIVATE) }
    override var savedVolume: Int?
        get() = prefs.getInt(SAVED_VOLUME, -1).takeIf { it >= 0 }
        set(value) = prefs.edit { if (value == null) remove(SAVED_VOLUME) else putInt(SAVED_VOLUME, value) }

    override fun observe(onChange: () -> Unit) {
        this.onChange = onChange
        audio.addOnCommunicationDeviceChangedListener(context.mainExecutor, deviceListener)
        audio.addOnModeChangedListener(context.mainExecutor, modeListener)
        audio.registerAudioDeviceCallback(deviceCallback, handler)
        handler.postDelayed(check, SETTLE_MS)
    }

    override fun stopObserving() {
        onChange = null
        handler.removeCallbacks(check)
        audio.removeOnCommunicationDeviceChangedListener(deviceListener)
        audio.removeOnModeChangedListener(modeListener)
        audio.unregisterAudioDeviceCallback(deviceCallback)
    }

    /** Přepnutí trasy chvíli trvá; víc změn za sebou se vyřídí jednou kontrolou. */
    private fun scheduleCheck() {
        handler.removeCallbacks(check)
        handler.postDelayed(check, SETTLE_MS)
    }

    companion object {
        private const val SETTLE_MS = 1_500L
        private const val SAVED_VOLUME = "volume_before_call"

        internal fun routeOf(types: List<Int>, inCar: () -> Boolean = { false }): CallRoute = when {
            types.any { it in BLUETOOTH } && inCar() -> CallRoute.CAR
            types.any { it in HEADSETS } -> CallRoute.HEADSET
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER in types -> CallRoute.SPEAKER
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE in types -> CallRoute.EARPIECE
            else -> CallRoute.UNKNOWN
        }

        private val BLUETOOTH = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET,
        )
        private val HEADSETS = BLUETOOTH + setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_HEARING_AID,
        )
    }
}
