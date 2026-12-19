package cz.hnizdil.callrecorder.recording

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.content.pm.PackageManager
import android.media.AudioManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import cz.hnizdil.callrecorder.CallRecorderApp
import cz.hnizdil.callrecorder.direct.DirectState
import cz.hnizdil.callrecorder.direct.SafeCapture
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

    override fun onServiceConnected() {
        val container = (application as CallRecorderApp).container
        notifications = RecordingNotifications(this, this)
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
        )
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
