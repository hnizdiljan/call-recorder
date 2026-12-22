package cz.hnizdil.callrecorder

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import cz.hnizdil.callrecorder.i18n.Texts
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
        if (getProcessName() == "$packageName${AiService.PROCESS}") return Texts.load(this)
        Texts.keepCzechAfterUpdate(this)
        Texts.load(this)
        container = AppContainer(this)
        // ACTION_SCREEN_OFF chodí jen dynamicky zaregistrovanému přijímači; při zhasnutí displeje hned zamkneme.
        registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF), RECEIVER_NOT_EXPORTED)
        DirectCallService.observe(this)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val before = Texts.language
        Texts.load(this)
        if (Texts.language == before || !::container.isInitialized) return
        container.notifications.nameChannels()
        DirectCallService.showAgain(this)
    }
}
