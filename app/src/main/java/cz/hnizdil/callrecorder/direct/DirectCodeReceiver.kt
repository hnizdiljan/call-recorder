package cz.hnizdil.callrecorder.direct

import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import cz.hnizdil.callrecorder.CallRecorderApp

/** Kód napsaný do upozornění; okno s kódem v nastavení se při odchodu zavře, proto se nepíše v aplikaci. */
class DirectCodeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(CODE) ?: return
        (context.applicationContext as CallRecorderApp).container.direct.enterCode(code.toString())
    }

    companion object {
        const val CODE = "code"
    }
}
