package cz.hnizdil.callrecorder.ui.setup

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.PowerManager
import android.provider.Settings
import cz.hnizdil.callrecorder.recording.CallRecorderAccessibilityService

enum class SetupItem { MICROPHONE, PHONE_STATE, CALL_LOG, CONTACTS, NOTIFICATIONS, ACCESSIBILITY, BATTERY }

data class SetupStatus(val done: Set<SetupItem>) {
    val missing: List<SetupItem> get() = SetupItem.entries.filter { it !in done }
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
        SetupItem.ACCESSIBILITY, SetupItem.BATTERY -> null
    }

/**
 * Povolení, na která se Android už znovu nezeptá: po žádosti zůstala odepřená a [rationale]
 * (shouldShowRequestPermissionRationale) vrací false. Povolit jdou jen v nastavení telefonu.
 */
fun blockedItems(results: Map<String, Boolean>, rationale: (String) -> Boolean): Set<SetupItem> =
    SetupItem.entries.filterTo(mutableSetOf()) { item -> item.permission?.let { results[it] == false && !rationale(it) } == true }

class SetupChecker(private val context: Context) {
    fun check(): SetupStatus {
        val done = SetupItem.entries.filter { item ->
            when (item) {
                SetupItem.ACCESSIBILITY -> isAccessibilityServiceEnabled(
                    Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
                    ComponentName(context, CallRecorderAccessibilityService::class.java),
                )
                SetupItem.BATTERY -> context.getSystemService(PowerManager::class.java)
                    .isIgnoringBatteryOptimizations(context.packageName)
                else -> context.checkSelfPermission(item.permission!!) == PackageManager.PERMISSION_GRANTED
            }
        }
        return SetupStatus(done.toSet())
    }
}
