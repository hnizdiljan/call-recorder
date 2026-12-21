package cz.hnizdil.callrecorder

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter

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
        container = AppContainer(this)
        // ACTION_SCREEN_OFF chodí jen dynamicky zaregistrovanému přijímači; při zhasnutí displeje hned zamkneme.
        registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), RECEIVER_NOT_EXPORTED)
    }
}
