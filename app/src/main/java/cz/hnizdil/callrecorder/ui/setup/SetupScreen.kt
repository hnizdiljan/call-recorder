package cz.hnizdil.callrecorder.ui.setup

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import cz.hnizdil.callrecorder.CallRecorderApp
import cz.hnizdil.callrecorder.recording.CallRecorderAccessibilityService
import cz.hnizdil.callrecorder.recording.DirectCallService
import cz.hnizdil.callrecorder.ui.components.AppIcons
import cz.hnizdil.callrecorder.ui.components.EDGE
import cz.hnizdil.callrecorder.ui.components.Explanation
import cz.hnizdil.callrecorder.ui.components.FormPage
import cz.hnizdil.callrecorder.ui.components.SectionTitle
import cz.hnizdil.callrecorder.ui.components.SettingRow

private val SetupItem.title: String
    get() = when (this) {
        SetupItem.MICROPHONE -> "Mikrofon"
        SetupItem.PHONE_STATE -> "Stav telefonu"
        SetupItem.CALL_LOG -> "Výpis hovorů"
        SetupItem.CONTACTS -> "Kontakty"
        SetupItem.NOTIFICATIONS -> "Upozornění"
        SetupItem.ACCESSIBILITY -> "Služba usnadnění"
        SetupItem.BATTERY -> "Baterie bez omezení"
    }

/** K čemu aplikace povolení potřebuje. */
private val SetupItem.reason: String
    get() = when (this) {
        SetupItem.MICROPHONE -> "Pro nahrávání mikrofonem. Přímý záznam funguje i bez něj."
        SetupItem.PHONE_STATE -> "Pozná začátek a konec hovoru."
        SetupItem.CALL_LOG -> "Doplní číslo a kdo komu volal."
        SetupItem.CONTACTS -> "Místo čísla ukáže jméno."
        SetupItem.NOTIFICATIONS -> "Řekne vám o hotovém shrnutí i o problému."
        SetupItem.ACCESSIBILITY -> "Potřebná jen pro nahrávání mikrofonem. Alternativou je přímý záznam."
        SetupItem.BATTERY -> "Android pak aplikaci neuspí a hovor neunikne."
    }

/** Co je v telefonu potřeba povolit; nejdřív to, co chybí. */
@SuppressLint("BatteryLife")
@Composable
fun SetupScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val checker = remember { SetupChecker(context) }
    var status by remember { mutableStateOf(checker.check()) }
    val directRunning by checker.directRunning.collectAsStateWithLifecycle()
    val helper by checker.direct.state.collectAsStateWithLifecycle()
    LaunchedEffect(directRunning, helper) { status = checker.check() }
    fun refresh() {
        DirectCallService.ensureStarted(context.applicationContext as CallRecorderApp)
        status = checker.check()
        CallRecorderAccessibilityService.instance?.refreshRegistration()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh() }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh() }
    fun open(intent: Intent) = context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    val app = Uri.parse("package:${context.packageName}")

    FormPage("Oprávnění telefonu", onBack) {
        if (status.missing.isNotEmpty()) SectionTitle("Ještě povolte")
        status.missing.forEach { item ->
            if (item == SetupItem.ACCESSIBILITY) {
                Row(item, done = false)
                Column(Modifier.padding(start = EDGE, end = EDGE, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("1. V informacích o aplikaci klepněte na ⋮ a zvolte Povolit omezená nastavení.", style = MaterialTheme.typography.bodyMedium)
                    OutlinedButton({ open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app)) }) { Text("Informace o aplikaci") }
                    Text("2. V usnadnění zapněte službu Call Recorder.", style = MaterialTheme.typography.bodyMedium)
                    Button({ open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) { Text("Otevřít usnadnění") }
                    Text(
                        "Při zapnuté Pokročilé ochraně použijte Nastavení → Nahrávání → Přímý záznam hovoru.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                Row(item, done = false) {
                    Button({
                        val permission = item.permission
                        if (permission != null) permissions.launch(arrayOf(permission)) else open(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, app))
                    }) { Text("Povolit") }
                }
            }
        }
        if (status.done.isNotEmpty()) SectionTitle("Hotovo")
        SetupItem.entries.filter { it in status.done }.forEach {
            if (it == SetupItem.ACCESSIBILITY && status.directOnly) {
                SettingRow("Přímý záznam hovoru", if (directRunning) "Běží bez služby usnadnění." else "Nastaveno bez služby usnadnění. Nahrávání není aktivní.", icon = null,
                    trailing = { Icon(AppIcons.Done, "Připraveno", tint = MaterialTheme.colorScheme.primary) })
            } else Row(it, done = true)
        }
        if (status.isComplete) Explanation("Všechna potřebná oprávnění jsou nastavená.")
    }
}

@Composable
private fun Row(item: SetupItem, done: Boolean, action: (@Composable () -> Unit)? = null) = SettingRow(
    item.title, item.reason, icon = null,
    trailing = action ?: {
        if (done) {
            Icon(AppIcons.Done, "Povoleno", tint = MaterialTheme.colorScheme.primary)
        } else {
            Icon(AppIcons.Warning, "Chybí", tint = MaterialTheme.colorScheme.error)
        }
    },
)
