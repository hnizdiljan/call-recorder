package cz.hnizdil.callrecorder.recording

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Akce „Zahodit“ z notifikace nahrávání. */
class DiscardReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        CallRecorderAccessibilityService.instance?.discardCurrent() ?: DirectCallService.instance?.discardCurrent()
    }
}
