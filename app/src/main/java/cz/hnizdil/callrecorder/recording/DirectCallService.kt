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
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.local.AiClient
import cz.hnizdil.callrecorder.logErrors
import cz.hnizdil.callrecorder.ui.setup.accessibilityConfigured
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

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
    private var listens = false

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (runCatching { startForeground(RecordingNotifications.ID_MONITOR, container.notifications.monitor(watch.value)) }.isFailure) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (instance === this) return START_STICKY
        instance = this
        scope.launch(Dispatchers.Main) {
            // O ukončení rozhoduje [observe], počká totiž na konec hovoru.
            watch.collect { now ->
                if (now == null || now == DirectWatch.OFF) return@collect
                container.notifications.update(now)
                if (now != DirectWatch.PAIRING && !listens) listens = listen()
                mutableRunning.value = listens && now == DirectWatch.READY
            }
        }
        return START_STICKY
    }

    /** false, když sledovat hovory nejde. */
    private fun listen(): Boolean {
        val notifications = container.notifications
        controller = CallSessionController(
            onRecording = { AiClient.callActive.value = it },
            settings = container.settingsStore,
            dao = container.callDao,
            storage = container.storage,
            capture = DirectOnlyCapture(
                container.directCapture {
                    notifications.showFailure(tr("Přímý záznam během hovoru skončil. Zbytek hovoru se nenahrává."), saved = true)
                },
            ),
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
            return false
        }
        scope.launch {
            container.callMonitor.listen(states, controller::recoverOrphans) { state ->
                // Bez pomocníka by po každém hovoru zůstal jen řádek s chybou; na nenahrávání už upozorňuje aplikace.
                val skip = state == CallSessionController.STATE_OFFHOOK && controller.currentCallId == null && watch.value != DirectWatch.READY
                if (!skip) controller.onCallState(state)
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
        return true
    }

    fun discardCurrent() {
        if (listens) scope.launch { controller.discardCurrent() }
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
            mutableRunning.value = false
        }
        if (listens) {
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
        private const val STOP_MS = 5_000L
        private const val HANDOVER_MS = 1_000L

        private val mutableRunning = MutableStateFlow(false)
        /** Služba běží, zná stav telefonu a pomocník je připravený: další hovor se nahraje. */
        val running: StateFlow<Boolean> = mutableRunning
        private val watch = MutableStateFlow<DirectWatch?>(null)
        @Volatile var instance: DirectCallService? = null
            private set

        /** Co se o telefonu zjišťuje jen na vyžádání; [attempt] vynutí nový pokus o spuštění služby. */
        private data class Phone(val accessibility: Boolean, val allowed: Boolean, val attempt: Int = 0)
        private val phoneState = MutableStateFlow<Phone?>(null)

        /** Po změně služby usnadnění nebo oprávnění a při návratu do aplikace. */
        fun recheck(app: CallRecorderApp) {
            val accessibility = CallRecorderAccessibilityService.instance != null || app.accessibilityConfigured()
            val allowed = app.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
            phoneState.update {
                val denied = watch.value.let { w -> w != null && w != DirectWatch.OFF } && instance == null
                Phone(accessibility, allowed, (it?.attempt ?: 0) + if (denied) 1 else 0)
            }
        }

        /** Trvalé oznámení se jinak mění jen se stavem; po změně jazyka by zůstalo ve starém. */
        fun showAgain(app: CallRecorderApp) {
            val now = watch.value
            if (instance != null && now != null && now != DirectWatch.OFF) app.container.notifications.update(now)
        }

        /** Drží službu zapnutou, dokud je k čemu; volá se jednou při startu procesu. */
        fun observe(app: CallRecorderApp) {
            val c = app.container
            recheck(app)
            c.appScope.launch(Dispatchers.IO) {
                var warned = false
                combine(
                    c.direct.state, c.settingsStore.settings.map { it.enabled }.distinctUntilChanged(), phoneState.filterNotNull(), c.direct.autoStart, c.direct.startsAlone,
                ) { helper, enabled, phone, auto, starting ->
                    DirectConditions(helper, enabled, phone.accessibility, phone.allowed, c.direct.isSetUp, auto == AutoStart.ON, starting) to phone.attempt
                }.distinctUntilChanged().collectLatest { (now, _) ->
                    val next = now.watch ?: return@collectLatest
                    if (next == DirectWatch.OFF) {
                        // Rozběhnutý hovor se dokončí.
                        AiClient.callActive.first { !it }
                        watch.value = next
                        // Až do konce: služba, která teprve končí, by se při rychlém návratu považovala za běžící.
                        withContext(NonCancellable) {
                            app.stopService(Intent(app, DirectCallService::class.java))
                            withTimeoutOrNull(STOP_MS) { while (instance != null) delay(50) }
                        }
                    } else {
                        watch.value = next
                        if (instance == null && !start(app)) return@collectLatest c.notifications.showDirectUnavailable(blocked = true)
                        // Službu, která ještě neukázala upozornění, nesmí nic zastavit, Android by aplikaci ukončil.
                        withContext(NonCancellable) { withTimeoutOrNull(STOP_MS) { while (instance == null) delay(50) } }
                        // V [appScope]: změny stavu, které spouštění samo dělá, by ho jinak zrušily.
                        if (now.canStartAlone) c.appScope.launch(Dispatchers.IO) { runCatching { c.direct.startAlone() } }
                    }
                    if (!now.recordsNothing) {
                        if (next == DirectWatch.READY || next == DirectWatch.OFF) {
                            warned = false
                            c.notifications.clearDirectUnavailable()
                        }
                        return@collectLatest
                    }
                    if (warned) return@collectLatest
                    if (next == DirectWatch.WAITING) delay(ALONE_MS)
                    warned = true
                    c.notifications.showDirectUnavailable()
                }
            }
            c.appScope.launch(Dispatchers.IO) {
                if (!c.direct.isSetUp || phoneState.value?.accessibility == true) return@launch
                runCatching { c.direct.recover() }
                runCatching { c.direct.refresh() }
            }
            c.appScope.launch(Dispatchers.IO) { phoneState.filterNotNull().map { it.accessibility }.distinctUntilChanged().collect { warnAboutAccessibility(app, it) } }
        }

        /** Když služba usnadnění zmizí (vypne ji třeba Pokročilá ochrana), přímý záznam ji zastoupí jen zčásti; řekne se to jednou. */
        private fun warnAboutAccessibility(app: CallRecorderApp, on: Boolean) {
            val seen = File(app.noBackupFilesDir, "accessibility")
            if (on) {
                runCatching { seen.createNewFile() }
            } else if (seen.delete() && app.container.direct.isSetUp) {
                app.container.notifications.clearDirect()
                app.container.notifications.showAccessibilityOff()
                // Pokusy o spuštění skončily spolu se službou; po neúspěchu by je jinak nikdo neobnovil.
                val failed = app.container.direct.state.value as? DirectState.Failed
                if (failed != null && !failed.hopeless) app.container.appScope.launch(Dispatchers.IO) {
                    delay(HANDOVER_MS)
                    runCatching { app.container.direct.startAlone() }
                }
            }
        }

        /** Na pozadí to Android dovolí jen aplikaci s baterií bez omezení. */
        private fun start(app: CallRecorderApp) = runCatching { app.startForegroundService(Intent(app, DirectCallService::class.java)) }.isSuccess
    }
}
