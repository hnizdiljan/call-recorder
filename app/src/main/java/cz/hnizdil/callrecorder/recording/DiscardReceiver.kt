package cz.hnizdil.callrecorder.recording

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Akce z notifikace nahrávání: „Zahodit“ se nejdřív zeptá, nahrávku zahodí až druhé klepnutí. */
class DiscardReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ASK -> RecordingNotifications(context).askToDiscard(true)
            KEEP -> RecordingNotifications(context).askToDiscard(false)
            DISCARD -> CallRecorderAccessibilityService.instance?.discardCurrent() ?: DirectCallService.instance?.discardCurrent()
        }
    }

    companion object {
        const val ASK = "cz.hnizdil.callrecorder.ASK_DISCARD"
        const val KEEP = "cz.hnizdil.callrecorder.KEEP_RECORDING"
        const val DISCARD = "cz.hnizdil.callrecorder.DISCARD"
    }
}
