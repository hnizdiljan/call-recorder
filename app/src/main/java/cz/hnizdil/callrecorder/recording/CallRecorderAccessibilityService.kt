package cz.hnizdil.callrecorder.recording

import android.Manifest
import android.accessibilityservice.AccessibilityService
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
import cz.hnizdil.callrecorder.direct.DirectState
import cz.hnizdil.callrecorder.direct.SafeCapture
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Služba usnadnění: její zapnutí dovolí nahrávat mikrofon během hovoru.
 * Mimo hovor nepřijímá žádné události; čeká jen na změnu stavu telefonu.
 */
class CallRecorderAccessibilityService : AccessibilityService(), DialerClickAction {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val callStates = Channel<Int>(Channel.UNLIMITED)
    private val windowEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val car by lazy { CarConnection(this) }
    private lateinit var controller: CallSessionController
    private lateinit var notifications: RecordingNotifications
    private var callback: TelephonyCallback? = null
    private lateinit var caller: LiveCaller
    private lateinit var card: CallerCard
    private val numbers = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = onPhoneState(intent)
    }

    override fun onServiceConnected() {
        val container = (application as CallRecorderApp).container
        notifications = RecordingNotifications(this, this)
        card = CallerCard(this)
        caller = LiveCaller(container.contactRules::ruleFor, ::canWaitForNumber, nameFor = { contactName(this, it) })
        controller = CallSessionController(
            settings = container.settingsStore,
            dao = container.callDao,
            storage = container.storage,
            capture = SafeCapture(
                AudioRecordCapture(
                    preferredMic = {
                        if (car.isConnected()) AudioRecordCapture.phoneMic(getSystemService(AudioManager::class.java)) else null
                    },
                ),
                container.directAudio, container.storage::directFor,
                onDirectMissing = { if (container.direct.isSetUp) notifications.showDirectStopped() },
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
        scope.launch { controller.recoverOrphans() }
        scope.launch {
            // Služba se připojuje i po restartu telefonu, který přímý záznam ukončí.
            container.direct.refresh()
            if (container.direct.isSetUp && container.direct.state.value == DirectState.Off) notifications.showDirectStopped()
        }
        scope.launch { runCatching { container.recoverProcessing() } }
        refreshRegistration()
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
        if (state != TelephonyManager.EXTRA_STATE_RINGING) card.hide()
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
        if (!settings.callerCard || (card.isPhoneLocked && !settings.callerCardWhenLocked)) return
        val last = lastTime(who, container.callDao, container.database.summaryDao(), LocalDate.now(), ZoneId.systemDefault()) ?: return
        withContext(Dispatchers.Main) {
            // Mezitím mohl hovor skončit nebo ho uživatel zvedl.
            if (getSystemService(TelephonyManager::class.java).callStateForSubscription == TelephonyManager.CALL_STATE_RINGING) card.show(last)
        }
    }

    fun discardCurrent() {
        scope.launch { controller.discardCurrent() }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        windowEvents.tryEmit(Unit)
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
        info.eventTypes = if (enabled) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        } else {
            0
        }
        serviceInfo = info
    }

    override fun onDestroy() {
        instance = null
        callback?.let { getSystemService(TelephonyManager::class.java).unregisterTelephonyCallback(it) }
        callback = null
        if (::card.isInitialized) {
            card.hide()
            runCatching { unregisterReceiver(numbers) }
        }
        if (::controller.isInitialized) {
            runBlocking { runCatching { controller.onCallState(CallSessionController.STATE_IDLE) } }
        }
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        @Volatile var instance: CallRecorderAccessibilityService? = null
            private set
    }
}
