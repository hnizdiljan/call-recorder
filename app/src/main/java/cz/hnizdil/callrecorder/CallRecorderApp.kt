package cz.hnizdil.callrecorder

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import cz.hnizdil.callrecorder.local.AiService
import cz.hnizdil.callrecorder.recording.DirectCallService

class CallRecorderApp : Application() {
    lateinit var container: AppContainer
        private set

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) container.lock.lockNow()
        }
    }

    override fun onCreate() {
        super.onCreate()
        // Proces s modelem nepotřebuje databázi, klíče ani úlohy na pozadí.
        if (getProcessName() == "$packageName${AiService.PROCESS}") return
        container = AppContainer(this)
        // ACTION_SCREEN_OFF chodí jen dynamicky zaregistrovanému přijímači; při zhasnutí displeje hned zamkneme.
        registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), RECEIVER_NOT_EXPORTED)
        DirectCallService.observe(this)
    }
}
