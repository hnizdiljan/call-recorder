package cz.hnizdil.callrecorder

import android.app.Application
import cz.hnizdil.callrecorder.recording.DirectCallService

class CallRecorderApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        DirectCallService.observe(this)
    }
}
