package cz.hnizdil.callrecorder.ui.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.hnizdil.callrecorder.direct.AutoStart
import cz.hnizdil.callrecorder.direct.DirectSetup
import cz.hnizdil.callrecorder.direct.DirectState
import cz.hnizdil.callrecorder.recording.CallRecorderAccessibilityService
import cz.hnizdil.callrecorder.ui.components.AppIcons
import cz.hnizdil.callrecorder.ui.components.EDGE
import cz.hnizdil.callrecorder.ui.components.Explanation
import cz.hnizdil.callrecorder.ui.components.FormPage
import cz.hnizdil.callrecorder.ui.components.Panel
import cz.hnizdil.callrecorder.ui.components.ProblemCard
import cz.hnizdil.callrecorder.ui.components.SectionTitle
import cz.hnizdil.callrecorder.ui.components.SwitchRow
import kotlinx.coroutines.launch

/** Stav přímého záznamu do jednoho řádku; [used]: uživatel ho už někdy zprovoznil. */
fun directLine(state: DirectState, used: Boolean): String = when (state) {
    DirectState.Running -> "Běží"
    DirectState.WaitingForCode, DirectState.EnterCode, DirectState.Starting -> "Zprovozňuje se"
    DirectState.Unknown -> "Zjišťuji stav"
    else -> if (used) "Neběží, spusťte ho znovu" else "Vypnutý"
}

/** Zprovoznění přímého záznamu přes bezdrátové ladění telefonu. */
@Composable
fun DirectPage(direct: DirectSetup, onOpen: (SettingsPage) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by direct.state.collectAsStateWithLifecycle()
    val autoStart by direct.autoStart.collectAsStateWithLifecycle()
    // Bez služby usnadnění by Android aplikaci během párování na pozadí uspal a hovory by se stejně nenahrávaly.
    var serviceRuns by remember { mutableStateOf(true) }
    var pairingExpires by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        pairingExpires = direct.pairingExpires
        serviceRuns = CallRecorderAccessibilityService.instance != null
        scope.launch { direct.refresh() }
    }
    val failed = state as? DirectState.Failed
    FormPage("Přímý záznam hovoru", onBack) {
        Explanation("Nahraje obě strany přímo z hovoru místo mikrofonem. Druhá strana je pak dobře slyšet i v autě přes handsfree.")
        if (failed != null) Text(failed.message, Modifier.padding(horizontal = EDGE, vertical = 8.dp), color = MaterialTheme.colorScheme.error)
        when (state) {
            DirectState.Unknown -> Unit
            DirectState.Running -> Running(context, autoStart, pairingExpires, direct::setAutoStart, direct::start, direct::turnOff)
            DirectState.Starting -> Explanation("Spouštím…")
            DirectState.WaitingForCode, DirectState.EnterCode -> Pairing(context, state == DirectState.EnterCode, direct::cancel)
            else -> if (!serviceRuns) {
                ProblemCard("Nejdřív zapněte službu, která nahrává hovory", "Otevřít") { onOpen(SettingsPage.PHONE) }
            } else if (direct.isSetUp && failed?.needsPairing != true) {
                StartAgain(context, autoStart, direct::start, onPair = { direct.beginPairing(); context.openWirelessDebugging() })
            } else {
                SectionTitle("Jak ho zprovoznit")
                Step(1, "Povolte vývojářské možnosti: Nastavení, Informace o telefonu, sedmkrát klepněte na Číslo sestavení.")
                Step(2, "Klepněte tady na Spárovat. Otevře se nastavení telefonu.")
                Step(3, "Otevřete Bezdrátové ladění, zapněte ho a klepněte na Párovat zařízení pomocí párovacího kódu.")
                Step(4, "Okno s kódem nechte otevřené, stáhněte horní lištu a kód opište do upozornění Call Recorderu.")
                Button({ direct.beginPairing(); context.openWirelessDebugging() }, Modifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 12.dp)) { Text("Spárovat") }
                Explanation("Telefon musí být na Wi-Fi. Po restartu telefonu se přímý záznam může spouštět sám, zapnete to tady.")
            }
        }
    }
}

@Composable
private fun Running(context: Context, autoStart: AutoStart, pairingExpires: Boolean, onAutoStart: (Boolean) -> Unit, onStart: () -> Unit, onTurnOff: () -> Unit) {
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(AppIcons.Done, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.padding(start = 14.dp)) {
                Text("Přímý záznam běží", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Mikrofon nahrává zároveň jako záloha.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    Explanation("Bezdrátové ladění teď kvůli bezpečnosti vypněte. Ladění přes USB nechte zapnuté, jinak telefon přímý záznam ukončí.")
    SwitchRow(
        "Spouštět po restartu telefonu",
        "Aplikace dostane právo měnit nastavení telefonu. Na Wi-Fi, kde přímý záznam už běžel, zapne na pár vteřin bezdrátové ladění a zase ho vypne.",
        autoStart != AutoStart.OFF, onAutoStart,
    )
    when (autoStart) {
        AutoStart.OFF -> Explanation("Po restartu telefonu ho jinak musíte spustit tady. Aplikace vás na to upozorní.")
        AutoStart.ON -> if (pairingExpires) {
            Explanation(
                "Android párování za 7 dní zapomene a po dalším restartu by chtěl nový kód. Nechcete-li to, zapněte ve vývojářských možnostech " +
                    "„Vypnout časový limit autorizací adb“. Platí to pak i pro všechny spárované počítače.",
            )
            OutlinedButton({ context.openDeveloperOptions(PAIRING_LIMIT) }, Modifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 4.dp)) { Text("Otevřít nastavení telefonu") }
        }
        AutoStart.NEEDS_RESTART -> {
            Explanation("Ještě jeden krok: přímý záznam se musí jednou spustit znovu. Zapněte Bezdrátové ladění, vraťte se sem a klepněte na Spustit znovu.")
            OutlinedButton({ context.openWirelessDebugging() }, Modifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 4.dp)) { Text("Otevřít nastavení telefonu") }
            Button(onStart, Modifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 4.dp)) { Text("Spustit znovu") }
        }
    }
    TextButton(onTurnOff, Modifier.padding(horizontal = 8.dp)) { Text("Vypnout přímý záznam", color = MaterialTheme.colorScheme.error) }
}

@Composable
private fun Pairing(context: Context, codeShown: Boolean, onCancel: () -> Unit) {
    SectionTitle(if (codeShown) "Opište kód" else "Čekám na okno s kódem")
    Explanation(
        if (codeShown) "Stáhněte horní lištu a kód z okna napište do upozornění Call Recorderu. Okno s kódem přitom nezavírejte."
        else "V nastavení telefonu otevřete Bezdrátové ladění a klepněte na Párovat zařízení pomocí párovacího kódu.",
    )
    OutlinedButton({ context.openWirelessDebugging() }, Modifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 8.dp)) { Text("Otevřít nastavení telefonu") }
    TextButton(onCancel, Modifier.padding(horizontal = 8.dp)) { Text("Zrušit") }
}

@Composable
private fun StartAgain(context: Context, autoStart: AutoStart, onStart: () -> Unit, onPair: () -> Unit) {
    SectionTitle("Přímý záznam neběží")
    if (autoStart == AutoStart.ON) Explanation("Spustí se sám, jakmile bude telefon na Wi-Fi, kde už běžel. Nechcete-li čekat, spusťte ho ručně.")
    Explanation("Zapněte v telefonu Bezdrátové ladění, vraťte se sem a klepněte na Spustit. Zatím se hovory nahrávají mikrofonem.")
    OutlinedButton({ context.openWirelessDebugging() }, Modifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 4.dp)) { Text("Otevřít nastavení telefonu") }
    Button(onStart, Modifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 4.dp)) { Text("Spustit") }
    TextButton(onPair, Modifier.padding(horizontal = 8.dp)) { Text("Spárovat znovu") }
}

@Composable
private fun Step(number: Int, text: String) = Row(Modifier.padding(horizontal = EDGE, vertical = 6.dp)) {
    Text("$number.", Modifier.padding(end = 10.dp), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    Text(text, style = MaterialTheme.typography.bodyLarge)
}

/**
 * Vývojářské možnosti se zvýrazněnou položkou. Jestli jsou zapnuté, se aplikace neptá: Android 17 jí na Pixelu
 * hlásil, že ne, i když zapnuté byly. Když zapnuté nejsou, vysvětlí to nastavení telefonu samo a návod je v prvním kroku.
 */
internal fun Context.openWirelessDebugging() = openDeveloperOptions("toggle_adb_wireless")

private const val PAIRING_LIMIT = "adb_authorization_timeout"

private fun Context.openDeveloperOptions(key: String) {
    val developer = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
        .putExtra(":settings:fragment_args_key", key)
        .putExtra(":settings:show_fragment_args", Bundle().apply { putString(":settings:fragment_args_key", key) })
    // Vlastní úloha, ať nastavení po návratu nezakrývá aplikaci.
    for (intent in listOf(developer, Intent(Settings.ACTION_SETTINGS))) {
        try {
            return startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            continue
        }
    }
}
