package cz.hnizdil.callrecorder

import android.app.Application

class CallRecorderApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        if (getProcessName() == "$packageName:ai") return
        container = AppContainer(this)
    }
}
