package cz.hnizdil.callrecorder.ui.setup

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.LocalActivity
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.hnizdil.callrecorder.CallRecorderApp
import cz.hnizdil.callrecorder.recording.CallNotificationListener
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
        SetupItem.APP_CALLS -> "Přístup k upozorněním"
    }

/** K čemu aplikace povolení potřebuje. */
private val SetupItem.reason: String
    get() = when (this) {
        SetupItem.MICROPHONE -> "Nahrává hovor, když neběží přímý záznam."
        SetupItem.PHONE_STATE -> "Pozná začátek a konec hovoru."
        SetupItem.CALL_LOG -> "Doplní číslo a kdo komu volal."
        SetupItem.CONTACTS -> "Místo čísla ukáže jméno."
        SetupItem.NOTIFICATIONS -> "Řekne vám o hotovém shrnutí i o problému."
        SetupItem.ACCESSIBILITY -> "Bez ní Android nedovolí nahrávat hovor mikrofonem."
        SetupItem.BATTERY -> "Android pak aplikaci neuspí a hovor neunikne."
        SetupItem.APP_CALLS -> "U hovorů z WhatsAppu, Teams a dalších aplikací doplní jméno. Bez něj se nenahrají hovory z Telegramu. Čte jen upozornění na hovory."
    }

/** Co je v telefonu potřeba povolit; nejdřív to, co chybí. */
@SuppressLint("BatteryLife")
@Composable
fun SetupScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val checker = remember { SetupChecker(context) }
    var status by remember { mutableStateOf(checker.check()) }
    val directRuns by DirectCallService.running.collectAsStateWithLifecycle()
    LaunchedEffect(directRuns) { status = checker.check() }
    fun refresh() {
        DirectCallService.recheck(context.applicationContext as CallRecorderApp)
        status = checker.check()
        CallRecorderAccessibilityService.instance?.refreshRegistration()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh() }
    val activity = LocalActivity.current
    // Další žádost o ně by se vrátila bez okna a tlačítko by nic neudělalo.
    var blocked by remember { mutableStateOf(emptySet<SetupItem>()) }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        blocked = blocked + blockedItems(results) { activity?.shouldShowRequestPermissionRationale(it) != false }
        refresh()
    }
    fun open(intent: Intent) = context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    val app = Uri.parse("package:${context.packageName}")
    fun openAppDetails() = open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app))

    FormPage("Oprávnění telefonu", onBack) {
        if (status.missing.isNotEmpty()) SectionTitle("Ještě povolte")
        status.missing.forEach { item ->
            if (item == SetupItem.ACCESSIBILITY) {
                Row(item, done = false)
                Column(Modifier.padding(start = EDGE, end = EDGE, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("1. V usnadnění zapněte službu Call Recorder.", style = MaterialTheme.typography.bodyMedium)
                    Button({ open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) { Text("Otevřít usnadnění") }
                    // Android volbu v nabídce ⋮ ukáže, až když zapnutí jednou odmítne.
                    Text(
                        "2. Když to Android odmítne, v informacích o aplikaci klepněte na ⋮, zvolte Povolit omezená nastavení a službu zapněte znovu.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    OutlinedButton(::openAppDetails) { Text("Informace o aplikaci") }
                    Text(
                        "Nejde zapnout kvůli Pokročilé ochraně? Zprovozněte Nastavení, Nahrávání, Přímý záznam hovoru. Obejde se bez ní.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else if (item in blocked) {
                Row(item, done = false)
                Column(Modifier.padding(start = EDGE, end = EDGE, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Android se už znovu nezeptá. Povolte to v Oprávněních.", style = MaterialTheme.typography.bodyMedium)
                    Button(::openAppDetails) { Text("Otevřít nastavení aplikace") }
                }
            } else {
                Row(item, done = false) {
                    Button({
                        val permission = item.permission
                        when {
                            permission != null -> permissions.launch(arrayOf(permission))
                            item == SetupItem.APP_CALLS -> open(
                                Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
                                    Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                                    ComponentName(context, CallNotificationListener::class.java).flattenToString(),
                                ),
                            )
                            else -> open(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, app))
                        }
                    }) { Text("Povolit") }
                }
            }
        }
        if (status.done.isNotEmpty()) SectionTitle("Hotovo")
        SetupItem.entries.filter { it in status.done }.forEach { item ->
            if (item == SetupItem.ACCESSIBILITY && status.directOnly) SettingRow(
                "Přímý záznam hovoru", (if (directRuns) "Nahrává běžné hovory místo služby usnadnění." else "Zastupuje službu usnadnění, teď ale neběží.") +
                    " Když ji zapnete, nahrají se i hovory z aplikací a mikrofon bude záložní.",
                icon = null, onClick = { open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                trailing = {
                    if (directRuns) Icon(AppIcons.Done, "Běží", tint = MaterialTheme.colorScheme.primary)
                    else Icon(AppIcons.Warning, "Neběží", tint = MaterialTheme.colorScheme.error)
                },
            ) else Row(item, done = true)
        }
        if (status.isComplete && (!status.directOnly || directRuns)) Explanation("Telefon je připravený, hovory se nahrají samy.")
        Explanation(
            "Za to, že smíte hovor nahrát a dál zpracovat, odpovídáte vy; často je potřeba druhou stranu informovat nebo mít její souhlas.",
            Modifier.padding(top = 12.dp),
        )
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
