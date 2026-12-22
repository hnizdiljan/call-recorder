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
import cz.hnizdil.callrecorder.direct.AutoStart
import cz.hnizdil.callrecorder.direct.DirectOnlyCapture
import cz.hnizdil.callrecorder.direct.DirectState
import cz.hnizdil.callrecorder.direct.usbChanges
import cz.hnizdil.callrecorder.direct.whileRunning
import cz.hnizdil.callrecorder.local.AiClient
import cz.hnizdil.callrecorder.logErrors
import cz.hnizdil.callrecorder.ui.setup.accessibilityConfigured
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Nahrává běžné telefonní hovory jen přímým záznamem, když je služba usnadnění vypnutá (třeba kvůli Pokročilé ochraně).
 * Mikrofon neotevírá a k obrazovce ani upozorněním jiných aplikací přístup nemá.
 */
class DirectCallService : Service() {
    private val container get() = (application as CallRecorderApp).container
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + logErrors)
    private val states = Channel<Int>(Channel.UNLIMITED)
    private val phone by lazy { getSystemService(TelephonyManager::class.java) }
    private lateinit var controller: CallSessionController
    private val caller by lazy {
        LiveCaller(
            container.contactRules::ruleFor,
            {
                checkSelfPermission(Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED &&
                    container.contactRules.anyoneUnrecorded()
            },
            nameFor = { contactName(this, it) },
        )
    }
    private val numbers = object : BroadcastReceiver() {
        /** Číslo jinudy než tímto (zastaralým) rozhlasem běžná aplikace během hovoru nezjistí. */
        @Suppress("DEPRECATION")
        override fun onReceive(context: Context, intent: Intent) {
            val key = TelephonyManager.EXTRA_INCOMING_NUMBER
            caller.onBroadcast(
                intent.getStringExtra(TelephonyManager.EXTRA_STATE) == TelephonyManager.EXTRA_STATE_IDLE, intent.hasExtra(key), intent.getStringExtra(key),
            )
        }
    }
    private val callback = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
        override fun onCallStateChanged(state: Int) {
            states.trySend(state)
        }
    }
    private var starting = false

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (runCatching { startForeground(RecordingNotifications.ID_MONITOR, container.notifications.monitor()) }.isFailure) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!starting && instance !== this) {
            starting = true
            scope.launch(Dispatchers.Main) {
                // Po obnovení systémem se o pomocníkovi ještě nic neví.
                if (container.direct.state.value == DirectState.Unknown) runCatching { container.direct.refresh() }
                val enabled = runCatching { container.settingsStore.current().enabled }.getOrDefault(false)
                if (enabled && container.direct.state.value == DirectState.Running && eligible(this@DirectCallService)) listen() else stopSelf()
                starting = false
            }
        }
        return START_STICKY
    }

    private fun listen() {
        val notifications = container.notifications
        controller = CallSessionController(
            onRecording = { AiClient.callActive.value = it },
            settings = container.settingsStore,
            dao = container.callDao,
            storage = container.storage,
            capture = DirectOnlyCapture(container.directAudio),
            speaker = { false },
            notifier = notifications,
            finalizer = container.finalizeScheduler,
            inCallAudio = DefaultInCallAudio(AndroidCallAudioOutput(this) { false }),
            scope = scope,
            caller = caller,
        )
        registerReceiver(numbers, IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED), RECEIVER_NOT_EXPORTED)
        try {
            phone.registerTelephonyCallback(mainExecutor, callback)
        } catch (_: SecurityException) {
            unregisterReceiver(numbers)
            return stopSelf()
        }
        instance = this
        mutableRunning.value = true
        notifications.clearDirectUnavailable()
        scope.launch {
            container.callMonitor.listen(states, controller::recoverOrphans) { state ->
                controller.onCallState(state)
                // Pomocník mohl skončit během hovoru; další by se bez něj nenahrál.
                if (state == CallSessionController.STATE_IDLE) scope.launch { runCatching { container.direct.refresh() } }
            }
        }
        scope.launch {
            while (isActive) {
                delay(CHECK_MS)
                if (controller.currentCallId == null) runCatching { container.direct.refresh() }
            }
        }
        scope.launch {
            usbChanges(this@DirectCallService).whileRunning(container.direct.state).collect { runCatching { container.direct.refresh() } }
        }
    }

    fun discardCurrent() {
        scope.launch { controller.discardCurrent() }
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
            mutableRunning.value = false
            phone.unregisterTelephonyCallback(callback)
            unregisterReceiver(numbers)
        }
        // Rozdělanou nahrávku dokončí [CallMonitor] i po zrušení.
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        /** Jak často se mimo hovor ověří, že pomocník žije. */
        private const val CHECK_MS = 15 * 60_000L
        /** Za tu dobu se pomocník na domácí Wi-Fi stihne po restartu spustit sám. */
        private const val ALONE_MS = 60_000L

        private val mutableRunning = MutableStateFlow(false)
        val running: StateFlow<Boolean> = mutableRunning
        @Volatile var instance: DirectCallService? = null
            private set

        /** Se zapnutou službou usnadnění nahrává ona, i mikrofonem jako zálohou. */
        private fun eligible(context: Context) = CallRecorderAccessibilityService.instance == null && !context.accessibilityConfigured() &&
            context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED

        /** Drží službu zapnutou, dokud pomocník běží a nahrávání je zapnuté; volá se jednou při startu procesu. */
        fun observe(app: CallRecorderApp) {
            val c = app.container
            c.appScope.launch(Dispatchers.IO) {
                combine(c.direct.state, c.settingsStore.settings.map { it.enabled }.distinctUntilChanged(), ::Pair).collectLatest { (state, enabled) ->
                    if (enabled && state == DirectState.Running) return@collectLatest ensureStarted(app)
                    if (enabled && state != DirectState.Off && state !is DirectState.Failed) return@collectLatest
                    // Rozběhnutý hovor se dokončí; zaváhání pomocníka při kontrole ho nesmí useknout.
                    AiClient.callActive.first { !it }
                    app.stopService(Intent(app, DirectCallService::class.java))
                    if (!enabled || !c.direct.isSetUp || !eligible(app)) return@collectLatest c.notifications.clearDirectUnavailable()
                    if (state == DirectState.Off) c.appScope.launch(Dispatchers.IO) { runCatching { c.direct.startAlone() } }
                    if (c.direct.autoStart.value == AutoStart.ON) delay(ALONE_MS)
                    c.notifications.showDirectUnavailable()
                }
            }
            c.appScope.launch(Dispatchers.IO) {
                if (!c.direct.isSetUp || app.accessibilityConfigured()) return@launch
                runCatching { c.direct.recover() }
                runCatching { c.direct.refresh() }
            }
        }

        fun ensureStarted(app: CallRecorderApp) {
            val c = app.container
            c.appScope.launch(Dispatchers.IO) {
                if (instance != null || !c.direct.isSetUp || c.direct.state.value != DirectState.Running || !eligible(app)) return@launch
                if (!runCatching { c.settingsStore.current().enabled }.getOrDefault(false)) return@launch
                // Na pozadí to Android dovolí jen aplikaci s baterií bez omezení.
                runCatching { app.startForegroundService(Intent(app, DirectCallService::class.java)) }
                    .onFailure { c.notifications.showDirectUnavailable() }
            }
        }
    }
}
