package cz.hnizdil.callrecorder.recording

import android.Manifest
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import cz.hnizdil.callrecorder.CallRecorderApp
import cz.hnizdil.callrecorder.direct.DirectOnlyCapture
import cz.hnizdil.callrecorder.direct.DirectState
import cz.hnizdil.callrecorder.direct.usbChanges
import cz.hnizdil.callrecorder.direct.whileRunning
import cz.hnizdil.callrecorder.ui.setup.accessibilityConfigured
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/** Sleduje běžné telefonní hovory, aniž by otevírala mikrofon nebo potřebovala přístup k obrazovce. */
class DirectCallService : Service() {
    private val container get() = (application as CallRecorderApp).container
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val states = Channel<Int>(Channel.UNLIMITED)
    private val phone by lazy { getSystemService(TelephonyManager::class.java) }
    private lateinit var controller: CallSessionController
    private val caller by lazy {
        LiveCaller(container.contactRules::ruleFor, {
            checkSelfPermission(Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED &&
                container.contactRules.anyoneUnrecorded()
        }, { contactName(this, it) })
    }
    private val numbers = object : BroadcastReceiver() {
        @Suppress("DEPRECATION")
        override fun onReceive(context: Context, intent: Intent) {
            val key = TelephonyManager.EXTRA_INCOMING_NUMBER
            caller.onBroadcast(intent.getStringExtra(TelephonyManager.EXTRA_STATE) == TelephonyManager.EXTRA_STATE_IDLE,
                intent.hasExtra(key), intent.getStringExtra(key))
        }
    }
    private val callback = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
        override fun onCallStateChanged(state: Int) {
            if (instance !== this@DirectCallService) return
            states.trySend(state)
        }
    }

    override fun onBind(intent: Intent?) = null

    private var starting = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(RecordingNotifications.ID_MONITOR, container.notifications.monitor())
        if (!starting && instance !== this) {
            starting = true
            scope.launch(Dispatchers.Main) {
                val enabled = runCatching { container.settingsStore.current().enabled }.getOrDefault(false)
                if (intent == null) runCatching { container.direct.refresh() }
                if (enabled && container.direct.state.value == DirectState.Running) registerMonitor() else stopSelf()
                starting = false
            }
        }
        return START_STICKY
    }

    private fun registerMonitor() {
        val notifications = container.notifications
        if (!eligible(this) || !container.direct.isSetUp) {
            stopSelf()
            return
        }
        controller = CallSessionController(
            container.settingsStore, container.callDao, container.storage,
            DirectOnlyCapture(container.directOnlyAudio), SpeakerphoneController { false },
            notifications, container.finalizeScheduler,
            DefaultInCallAudio(AndroidCallAudioOutput(this) { false }), scope, caller,
        )
        try {
            registerReceiver(numbers, IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED), RECEIVER_NOT_EXPORTED)
            phone.registerTelephonyCallback(mainExecutor, callback)
        } catch (_: RuntimeException) {
            runCatching { unregisterReceiver(numbers) }
            notifications.showFailure("Povolte přístup ke stavu telefonu.")
            stopSelf()
            return
        }
        instance = this
        notifications.clearDirectUnavailable()
        mutableRunning.value = true
        scope.launch {
            container.callMonitor.listen(states, controller::recoverOrphans, controller::onCallState)
        }
        scope.launch {
            while (isActive) {
                delay(60_000)
                if (controller.currentCallId == null) runCatching { container.direct.refresh() }
            }
        }
        scope.launch {
            usbChanges(this@DirectCallService).whileRunning(container.direct.state).collect {
                runCatching { container.direct.refresh() }
            }
        }
    }

    fun discardCurrent() { scope.launch { controller.discardCurrent() } }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
            mutableRunning.value = false
            runCatching { phone.unregisterTelephonyCallback(callback) }
            unregisterReceiver(numbers)
            states.close()
        }
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private val mutableRunning = MutableStateFlow(false)
        val running = mutableRunning.asStateFlow()
        @Volatile var instance: DirectCallService? = null
            private set

        private fun eligible(context: Context) = CallRecorderAccessibilityService.instance == null &&
            !context.accessibilityConfigured() &&
            context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED

        fun observe(app: CallRecorderApp) {
            val c = app.container
            c.appScope.launch(Dispatchers.Main) {
                combine(c.direct.state, c.settingsStore.settings) { state, settings -> state to settings.enabled }
                    .distinctUntilChanged().collect { (state, enabled) ->
                        if (!enabled || state == DirectState.Off || state is DirectState.Failed) {
                            app.stopService(Intent(app, DirectCallService::class.java))
                            if (!enabled || !c.direct.isSetUp) c.notifications.clearDirectUnavailable()
                            if (enabled && c.direct.isSetUp && eligible(app)) {
                                c.notifications.showDirectUnavailable()
                                if (state == DirectState.Off) launch(Dispatchers.IO) { runCatching { c.direct.startAlone() } }
                            }
                        } else if (state == DirectState.Running) ensureStarted(app)
                    }
            }
            c.appScope.launch(Dispatchers.IO) {
                if (c.direct.isSetUp && !app.accessibilityConfigured()) {
                    runCatching { c.direct.recover() }
                    runCatching { c.direct.refresh() }.onFailure { c.notifications.showDirectUnavailable() }
                }
            }
        }

        fun ensureStarted(app: CallRecorderApp) {
            val c = app.container
            c.appScope.launch(Dispatchers.Main) {
                if (instance == null && eligible(app) && runCatching { c.settingsStore.current().enabled }.getOrDefault(false) &&
                    c.direct.state.value == DirectState.Running) {
                    runCatching { app.startForegroundService(Intent(app, DirectCallService::class.java)) }
                        .onFailure { c.notifications.showDirectUnavailable() }
                }
            }
        }
    }
}
