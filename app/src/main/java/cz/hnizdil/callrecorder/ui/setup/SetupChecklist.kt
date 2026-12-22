package cz.hnizdil.callrecorder.ui.setup

import android.Manifest
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.PowerManager
import android.provider.Settings
import cz.hnizdil.callrecorder.CallRecorderApp
import cz.hnizdil.callrecorder.recording.AppCalls
import cz.hnizdil.callrecorder.recording.CallNotificationListener
import cz.hnizdil.callrecorder.recording.CallRecorderAccessibilityService

enum class SetupItem { MICROPHONE, PHONE_STATE, CALL_LOG, CONTACTS, NOTIFICATIONS, ACCESSIBILITY, BATTERY, APP_CALLS }

/**
 * [directOnly]: nahrává jen přímý záznam, služba usnadnění ani mikrofon pak potřeba nejsou.
 * [callApps]: v telefonu je aplikace pro volání jako WhatsApp.
 */
data class SetupStatus(val done: Set<SetupItem>, val directOnly: Boolean = false, val callApps: Boolean = true) {
    val missing: List<SetupItem>
        get() = SetupItem.entries.filter {
            it !in done && when (it) {
                SetupItem.MICROPHONE -> !directOnly
                SetupItem.APP_CALLS -> callApps && !directOnly
                else -> true
            }
        }
    val isComplete: Boolean get() = missing.isEmpty()
}

/** Je naše služba v seznamu zapnutých služeb usnadnění (hodnota Settings.Secure)? */
fun isAccessibilityServiceEnabled(enabledServicesSetting: String?, component: ComponentName): Boolean =
    enabledServicesSetting.orEmpty().split(':')
        .any { it.isNotBlank() && ComponentName.unflattenFromString(it.trim()) == component }

val SetupItem.permission: String?
    get() = when (this) {
        SetupItem.MICROPHONE -> Manifest.permission.RECORD_AUDIO
        SetupItem.PHONE_STATE -> Manifest.permission.READ_PHONE_STATE
        SetupItem.CALL_LOG -> Manifest.permission.READ_CALL_LOG
        SetupItem.CONTACTS -> Manifest.permission.READ_CONTACTS
        SetupItem.NOTIFICATIONS -> Manifest.permission.POST_NOTIFICATIONS
        SetupItem.ACCESSIBILITY, SetupItem.BATTERY, SetupItem.APP_CALLS -> null
    }

/**
 * Povolení, na která se Android už znovu nezeptá: po žádosti zůstala odepřená a [rationale]
 * (shouldShowRequestPermissionRationale) vrací false. Povolit jdou jen v nastavení telefonu.
 */
fun blockedItems(results: Map<String, Boolean>, rationale: (String) -> Boolean): Set<SetupItem> =
    SetupItem.entries.filterTo(mutableSetOf()) { item -> item.permission?.let { results[it] == false && !rationale(it) } == true }

fun Context.accessibilityConfigured(): Boolean = isAccessibilityServiceEnabled(
    Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
    ComponentName(this, CallRecorderAccessibilityService::class.java),
)

class SetupChecker(private val context: Context) {
    private val direct = (context.applicationContext as CallRecorderApp).container.direct
    val directState = direct.state

    fun check(): SetupStatus {
        val accessibility = context.accessibilityConfigured()
        val directOnly = !accessibility && direct.isSetUp
        val done = SetupItem.entries.filter { item ->
            when (item) {
                SetupItem.ACCESSIBILITY -> accessibility || directOnly
                SetupItem.BATTERY -> context.getSystemService(PowerManager::class.java)
                    .isIgnoringBatteryOptimizations(context.packageName)
                SetupItem.APP_CALLS -> context.getSystemService(NotificationManager::class.java)
                    .isNotificationListenerAccessGranted(ComponentName(context, CallNotificationListener::class.java))
                else -> context.checkSelfPermission(item.permission!!) == PackageManager.PERMISSION_GRANTED
            }
        }
        // Bez aplikací pro volání by přístup k upozorněním k ničemu nebyl.
        val callApps = AppCalls.KNOWN.keys.any { app -> runCatching { context.packageManager.getApplicationInfo(app, 0).enabled }.getOrDefault(false) }
        return SetupStatus(done.toSet(), directOnly, callApps)
    }
}
