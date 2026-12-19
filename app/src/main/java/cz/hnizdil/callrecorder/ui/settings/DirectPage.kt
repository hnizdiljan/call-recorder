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
    // Bez služby usnadnění by Android aplikaci během párování na pozadí uspal a hovory by se stejně nenahrávaly.
    var serviceRuns by remember { mutableStateOf(true) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        serviceRuns = CallRecorderAccessibilityService.instance != null
        scope.launch { direct.refresh() }
    }
    val failed = state as? DirectState.Failed
    FormPage("Přímý záznam hovoru", onBack) {
        Explanation("Nahraje obě strany přímo z hovoru místo mikrofonem. Druhá strana je pak dobře slyšet i v autě přes handsfree.")
        if (failed != null) Text(failed.message, Modifier.padding(horizontal = EDGE, vertical = 8.dp), color = MaterialTheme.colorScheme.error)
        when (state) {
            DirectState.Unknown -> Unit
            DirectState.Running -> Running(direct::turnOff)
            DirectState.Starting -> Explanation("Spouštím…")
            DirectState.WaitingForCode, DirectState.EnterCode -> Pairing(context, state == DirectState.EnterCode, direct::cancel)
            else -> if (!serviceRuns) {
                ProblemCard("Nejdřív zapněte službu, která nahrává hovory", "Otevřít") { onOpen(SettingsPage.PHONE) }
            } else if (direct.isSetUp && failed?.needsPairing != true) {
                StartAgain(context, direct::start, onPair = { direct.beginPairing(); context.openWirelessDebugging() })
            } else {
                SectionTitle("Jak ho zprovoznit")
                Step(1, "Povolte vývojářské možnosti: Nastavení, Informace o telefonu, sedmkrát klepněte na Číslo sestavení.")
                Step(2, "Klepněte tady na Spárovat. Otevře se nastavení telefonu.")
                Step(3, "Otevřete Bezdrátové ladění, zapněte ho a klepněte na Spárovat zařízení pomocí párovacího kódu.")
                Step(4, "Okno s kódem nechte otevřené, stáhněte horní lištu a kód opište do upozornění Call Recorderu.")
                Button({ direct.beginPairing(); context.openWirelessDebugging() }, Modifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 12.dp)) { Text("Spárovat") }
                Explanation("Telefon musí být na Wi-Fi. Po restartu telefonu se přímý záznam spouští znovu, kód už ale zpravidla není potřeba.")
            }
        }
    }
}

@Composable
private fun Running(onTurnOff: () -> Unit) {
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
    Explanation("Bezdrátové ladění teď kvůli bezpečnosti vypněte. Ladění USB nechte zapnuté, jinak telefon přímý záznam ukončí.")
    Explanation("Po restartu telefonu ho tady spusťte znovu. Aplikace vás na to upozorní.")
    TextButton(onTurnOff, Modifier.padding(horizontal = 8.dp)) { Text("Vypnout přímý záznam", color = MaterialTheme.colorScheme.error) }
}

@Composable
private fun Pairing(context: Context, codeShown: Boolean, onCancel: () -> Unit) {
    SectionTitle(if (codeShown) "Opište kód" else "Čekám na okno s kódem")
    Explanation(
        if (codeShown) "Stáhněte horní lištu a kód z okna napište do upozornění Call Recorderu. Okno s kódem přitom nezavírejte."
        else "V nastavení telefonu otevřete Bezdrátové ladění a klepněte na Spárovat zařízení pomocí párovacího kódu.",
    )
    OutlinedButton({ context.openWirelessDebugging() }, Modifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 8.dp)) { Text("Otevřít nastavení telefonu") }
    TextButton(onCancel, Modifier.padding(horizontal = 8.dp)) { Text("Zrušit") }
}

@Composable
private fun StartAgain(context: Context, onStart: () -> Unit, onPair: () -> Unit) {
    SectionTitle("Přímý záznam neběží")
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
internal fun Context.openWirelessDebugging() {
    val key = "toggle_adb_wireless"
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
