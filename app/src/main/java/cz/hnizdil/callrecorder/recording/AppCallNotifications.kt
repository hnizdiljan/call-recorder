package cz.hnizdil.callrecorder.recording

import android.app.Notification
import android.app.Person
import android.content.ComponentName
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import cz.hnizdil.callrecorder.CallRecorderApp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** Hovory, které teď aplikace pro volání hlásí svým upozorněním; plní je [CallNotificationListener]. */
class AppCallNotifications {
    private val mutable = MutableStateFlow<Map<String, AppCall>>(emptyMap())
    /** Podle klíče upozornění, od nejstaršího. */
    val calls: StateFlow<Map<String, AppCall>> = mutable

    /** Uživatel dal aplikaci přístup k upozorněním; služba usnadnění je pak číst nemusí. */
    @Volatile var connected = false
        private set

    fun connected(current: Map<String, AppCall>) {
        connected = true
        mutable.value = current
    }

    fun posted(key: String, call: AppCall?) = mutable.update { if (call == null) it - key else it + (key to call) }

    fun removed(key: String) = mutable.update { it - key }

    fun disconnected() {
        connected = false
        mutable.value = emptyMap()
    }
}

/**
 * Přístup k upozorněním. Proti službě usnadnění dostane i jejich změny (jméno často přibude až po chvíli) a celý obsah
 * na zamčeném telefonu. Čte jen upozornění na hovor od [AppCalls.KNOWN], ostatní hned zahodí.
 */
class CallNotificationListener : NotificationListenerService() {
    private val calls get() = (application as CallRecorderApp).container.appCalls

    override fun onListenerConnected() {
        val current = runCatching { activeNotifications }.getOrNull().orEmpty().sortedBy { it.postTime }
        calls.connected(current.mapNotNull { sbn -> sbn.appCall()?.let { sbn.key to it } }.toMap())
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName in AppCalls.KNOWN) calls.posted(sbn.key, sbn.appCall())
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) = calls.removed(sbn.key)

    override fun onListenerDisconnected() {
        calls.disconnected()
        runCatching { requestRebind(ComponentName(this, CallNotificationListener::class.java)) }
    }

    override fun onDestroy() {
        calls.disconnected()
        super.onDestroy()
    }

    private fun StatusBarNotification.appCall() = notification.appCall(packageName, id)
}

/** Hovor z upozornění aplikace; null, když o hovoru není. [id] zná jen přístup k upozorněním. */
fun Notification.appCall(app: String, id: Int? = null): AppCall? {
    // Telegram běžící hovor jako hovor neoznačí: nadpis je obecný a jméno stojí v textu.
    if (AppCalls.isTelegramCall(app, id)) return AppCalls.from(app, isCall = true, person = extras.getCharSequence(Notification.EXTRA_TEXT), title = null, ongoing = true)
    return AppCalls.from(
        app,
        isCall = category == Notification.CATEGORY_CALL || extras.containsKey(Notification.EXTRA_CALL_TYPE),
        person = extras.getParcelable(Notification.EXTRA_CALL_PERSON, Person::class.java)?.name,
        title = extras.getCharSequence(Notification.EXTRA_TITLE),
        text = extras.getCharSequence(Notification.EXTRA_TEXT),
        ongoing = extras.getInt(Notification.EXTRA_CALL_TYPE) == Notification.CallStyle.CALL_TYPE_ONGOING,
    )
}
