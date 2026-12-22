package cz.hnizdil.callrecorder.recording

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.app.Person
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import cz.hnizdil.callrecorder.CallRecorderApp
import cz.hnizdil.callrecorder.logErrors
import cz.hnizdil.callrecorder.direct.AutoStart
import cz.hnizdil.callrecorder.direct.DirectState
import cz.hnizdil.callrecorder.direct.PairingPad
import cz.hnizdil.callrecorder.direct.SafeCapture
import cz.hnizdil.callrecorder.direct.usbChanges
import cz.hnizdil.callrecorder.direct.whileRunning
import cz.hnizdil.callrecorder.local.AiClient
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Služba usnadnění: její zapnutí dovolí nahrávat mikrofon během hovoru.
 * Mimo hovor nepřijímá žádné události; čeká jen na změnu stavu telefonu.
 */
class CallRecorderAccessibilityService : AccessibilityService(), DialerClickAction {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + logErrors)
    private val callStates = Channel<Int>(Channel.UNLIMITED)
    private val windowEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val car by lazy { CarConnection(this) }
    private lateinit var controller: CallSessionController
    private lateinit var notifications: RecordingNotifications
    private var callback: TelephonyCallback? = null
    private lateinit var caller: LiveCaller
    private lateinit var card: CallerCard
    private val pairingPad by lazy {
        val direct = (application as CallRecorderApp).container.direct
        PairingPad(this, onCode = { direct.enterCode(it) }, onCancel = direct::cancel)
    }
    /** Během hovoru se zjistilo, že pomocník neběží; spouští se až po něm. */
    @Volatile private var directMissing = false
    /** Pomocník běží, ale záznam odmítl; dokud ho zase nepřijme, nahrává mikrofon od začátku naplno. */
    @Volatile private var directRefused = false
    private var inCall = false
    @Volatile private var ringing = false
    private val numbers = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = onPhoneState(intent)
    }

    override fun onServiceConnected() {
        val container = (application as CallRecorderApp).container
        notifications = RecordingNotifications(this, this, isAppLocked = container::isAppLocked)
        card = CallerCard(this)
        caller = LiveCaller(container.contactRules::ruleFor, ::canWaitForNumber, nameFor = { contactName(this, it) })
        // Mikrofon je při přímém záznamu jen záloha a stačí mu jeden kanál.
        val backupOnly = { container.direct.state.value == DirectState.Running && !directMissing && !directRefused }
        controller = CallSessionController(
            onRecording = { AiClient.callActive.value = it },
            settings = container.settingsStore,
            dao = container.callDao,
            storage = container.storage,
            capture = SafeCapture(
                AudioRecordCapture(
                    preferredMic = {
                        if (car.isConnected()) AudioRecordCapture.phoneMic(getSystemService(AudioManager::class.java)) else null
                    },
                    backupOnly = backupOnly,
                ),
                container.directAudio, container.storage::directFor,
                onDirectMissing = {
                    if (container.direct.isSetUp) {
                        directMissing = true
                        directRefused = true
                        showDirectStopped()
                    }
                },
                onDirectRuns = { directRefused = false },
                backupOnly = backupOnly,
            ),
            speaker = AndroidSpeakerphoneController(this, car::isConnected),
            notifier = notifications,
            finalizer = container.finalizeScheduler,
            inCallAudio = DefaultInCallAudio(AndroidCallAudioOutput(this, car::isConnected)),
            scope = scope,
            caller = caller,
        )
        registerReceiver(numbers, IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED), RECEIVER_NOT_EXPORTED)
        setWindowEventsEnabled(false)
        instance = this
        scope.launch {
            for (state in callStates) runCatching { controller.onCallState(state) }
        }
        scope.launch {
            // Počkáme na dokončení asynchronního ukončení předchozí instance služby, aby recoverOrphans nezasáhl zavíraný WAV.
            pendingShutdown?.join()
            shutdownLock.withLock { controller.recoverOrphans() }
        }
        scope.launch {
            // Služba se připojuje i po restartu telefonu, který přímý záznam ukončí.
            runCatching { container.direct.recover() }
            runCatching { startDirect() }
        }
        scope.launch {
            usbChanges(this@CallRecorderAccessibilityService).whileRunning(container.direct.state).collect {
                runCatching { if (!waitsForCallEnd()) startDirect() }
            }
        }
        scope.launch(Dispatchers.Main) {
            container.direct.state.collect { if (it == DirectState.EnterCode) pairingPad.show() else pairingPad.hide() }
        }
        scope.launch { runCatching { container.recoverProcessing() } }
        refreshRegistration()
    }

    /** Když má přímý záznam běžet a neběží, zkusí ho spustit; upozorní, jen když se to samo brzy nepovede. */
    private suspend fun startDirect() = coroutineScope {
        val direct = (application as CallRecorderApp).container.direct
        direct.refresh()
        if (!direct.isSetUp || direct.state.value == DirectState.Running) return@coroutineScope
        val warning = launch {
            if (direct.autoStart.value == AutoStart.ON) delay(ALONE_MS)
            if (direct.isSetUp && direct.state.value != DirectState.Running) showDirectStopped()
        }
        direct.startAlone()
        // Samostatný start skončil: buď běží, nebo už neúspěch ohlásil sám.
        if (direct.state.value == DirectState.Running || direct.state.value is DirectState.Failed) warning.cancel()
    }

    /** Během hovoru se pomocník nespouští, zkontroluje se až po něm. */
    private suspend fun waitsForCallEnd() = withContext(Dispatchers.Main) { inCall.also { if (it) directMissing = true } }

    private fun showDirectStopped() = (application as CallRecorderApp).container.direct.let { direct ->
        val hopeless = (direct.state.value as? DirectState.Failed)?.hopeless == true
        notifications.showDirectStopped(startsAlone = direct.autoStart.value == AutoStart.ON && !hopeless, noWifi = !direct.checkPhone().wifi)
    }

    /** Zaregistruje sledování hovorů, pokud už je k tomu oprávnění (volá i kontrola oprávnění po udělení). */
    fun refreshRegistration() {
        if (callback != null) return
        if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return
        val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
            override fun onCallStateChanged(state: Int) {
                callStates.trySend(state)
            }
        }
        getSystemService(TelephonyManager::class.java).registerTelephonyCallback(mainExecutor, cb)
        callback = cb
    }

    /** Číslo jinudy než tímto (zastaralým) rozhlasem běžná aplikace během hovoru nezjistí. */
    @Suppress("DEPRECATION")
    private fun onPhoneState(intent: Intent) {
        val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE)
        inCall = state != TelephonyManager.EXTRA_STATE_IDLE
        ringing = state == TelephonyManager.EXTRA_STATE_RINGING
        // Číselnice by překryla obrazovku hovoru.
        (application as CallRecorderApp).container.direct.let { if (inCall && it.state.value == DirectState.EnterCode) it.cancel() }
        if (state != TelephonyManager.EXTRA_STATE_RINGING) card.hide()
        if (state == TelephonyManager.EXTRA_STATE_IDLE && directMissing) {
            directMissing = false
            scope.launch { runCatching { startDirect() } }
        }
        val key = TelephonyManager.EXTRA_INCOMING_NUMBER
        val new = caller.onBroadcast(state == TelephonyManager.EXTRA_STATE_IDLE, intent.hasExtra(key), intent.getStringExtra(key))
        if (new && state == TelephonyManager.EXTRA_STATE_RINGING) scope.launch { runCatching { showCard() } }
    }

    /** Bez oprávnění k výpisu hovorů telefon číslo neposílá a čekání by jen ukrojilo začátek nahrávky. */
    private suspend fun canWaitForNumber(): Boolean =
        checkSelfPermission(Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED &&
            (application as CallRecorderApp).container.contactRules.anyoneUnrecorded()

    private suspend fun showCard() {
        val container = (application as CallRecorderApp).container
        val who = caller.newest() ?: return
        val settings = container.appSettings.current()
        if (!shouldShowCallerCard(settings, card.isPhoneLocked)) return
        val last = lastTime(who, container.callDao, container.database.summaryDao(), LocalDate.now(), ZoneId.systemDefault()) ?: return
        withContext(Dispatchers.Main) {
            // Mezitím mohl hovor skončit nebo ho uživatel zvedl. Dotaz na stav telefonu by vynechal druhou SIM.
            if (ringing) card.show(last)
        }
    }

    fun discardCurrent() {
        scope.launch { controller.discardCurrent() }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) {
            windowEvents.tryEmit(Unit)
            return
        }
        // Upozornění chodí jen od aplikací pro volání (accessibility_service_config.xml); z hovoru se vezme
        // aplikace a jméno, vše ostatní (třeba zprávy) se hned zahodí.
        val notification = event.parcelableData as? Notification ?: return
        val call = AppCalls.from(
            event.packageName?.toString() ?: return,
            isCall = notification.category == Notification.CATEGORY_CALL || notification.extras.containsKey(Notification.EXTRA_CALL_TYPE),
            person = notification.extras.getParcelable(Notification.EXTRA_CALL_PERSON, Person::class.java)?.name,
            title = notification.extras.getCharSequence(Notification.EXTRA_TITLE),
            ongoing = notification.extras.getInt(Notification.EXTRA_CALL_TYPE) == Notification.CallStyle.CALL_TYPE_ONGOING,
        ) ?: return
        scope.launch { runCatching { controller.onAppCall(call) } }
    }

    override fun onInterrupt() = Unit

    override suspend fun clickSpeaker(timeoutMs: Long): Boolean = withContext(Dispatchers.Main) {
        setWindowEventsEnabled(true)
        try {
            withTimeoutOrNull(timeoutMs) {
                while (!tryClickSpeaker()) windowEvents.first()
                true
            } ?: false
        } finally {
            setWindowEventsEnabled(false)
        }
    }

    private fun tryClickSpeaker(): Boolean {
        val roots = windows.mapNotNull { it.root }.filter { it.packageName == DialerSpeakerClicker.DIALER_PACKAGE }
        val nodes = ArrayList<AccessibilityNodeInfo>()
        roots.forEach { collect(it, nodes) }
        val snapshots = nodes.map {
            NodeSnapshot(
                it.text?.toString(), it.contentDescription?.toString(), it.viewIdResourceName,
                it.isClickable, it.isChecked,
            )
        }
        val index = DialerSpeakerClicker.pick(snapshots) ?: return snapshots.any { it.isChecked && isSpeakerLike(it) }
        var target: AccessibilityNodeInfo? = nodes[index]
        while (target != null && !target.isClickable) target = target.parent
        return target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
    }

    private fun isSpeakerLike(node: NodeSnapshot) = DialerSpeakerClicker.pick(listOf(node.copy(isChecked = false))) != null

    private fun collect(node: AccessibilityNodeInfo, out: MutableList<AccessibilityNodeInfo>) {
        out += node
        for (i in 0 until node.childCount) node.getChild(i)?.let { collect(it, out) }
    }

    private fun setWindowEventsEnabled(enabled: Boolean) {
        val info = serviceInfo ?: return
        // Upozornění aplikací pro volání chodí vždy: hovor z nich ohlásí dřív, než začne.
        info.eventTypes = AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED or if (enabled) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        } else {
            0
        }
        serviceInfo = info
    }

    override fun onDestroy() {
        instance = null
        AiClient.callActive.value = false
        callback?.let { getSystemService(TelephonyManager::class.java).unregisterTelephonyCallback(it) }
        callback = null
        if (::card.isInitialized) {
            card.hide()
            pairingPad.hide()
            runCatching { unregisterReceiver(numbers) }
        }
        if (::notifications.isInitialized) runCatching { notifications.hideRecording() }
        val activeController = if (::controller.isInitialized) controller else null
        scope.cancel()
        // Ukončení záznamu nesmí blokovat hlavní vlákno (join vláken a zápis do DB mohou trvat sekundy → ANR).
        if (activeController != null) {
            pendingShutdown = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                shutdownLock.withLock {
                    runCatching { activeController.onCallState(CallSessionController.STATE_IDLE) }
                }
            }
        }
        super.onDestroy()
    }

    companion object {
        /** Samostatný start po restartu se za tu dobu na domácí Wi-Fi stihne. */
        private const val ALONE_MS = 3 * 60_000L
        /** Koordinuje asynchronní ukončení staré instance služby s recoverOrphans() nové instance. */
        internal val shutdownLock = Mutex()
        @Volatile internal var pendingShutdown: Job? = null

        @Volatile var instance: CallRecorderAccessibilityService? = null
            private set

        /** Služba běží nebo ještě ukládá poslední nahrávku; rozdělané hovory si pak hlídá sama. */
        val handlesRecordings: Boolean get() = instance != null || pendingShutdown?.isActive == true
    }
}
