package cz.hnizdil.callrecorder.ui.settings

import android.app.NotificationManager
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import cz.hnizdil.callrecorder.direct.OfflineStart
import cz.hnizdil.callrecorder.direct.PhoneCheck
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.recording.CallRecorderAccessibilityService
import cz.hnizdil.callrecorder.recording.DirectCallService
import cz.hnizdil.callrecorder.ui.components.AppIcons
import cz.hnizdil.callrecorder.ui.components.ConfirmDialog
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
    DirectState.Running -> tr("Běží")
    DirectState.WaitingForCode, DirectState.EnterCode, DirectState.Starting -> tr("Zprovozňuje se")
    DirectState.Unknown -> tr("Zjišťuji stav")
    else -> if (used) tr("Neběží, spusťte ho znovu") else tr("Vypnutý")
}

/** Zprovoznění přímého záznamu přes bezdrátové ladění telefonu. */
@Composable
fun DirectPage(direct: DirectSetup, onOpen: (SettingsPage) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by direct.state.collectAsStateWithLifecycle()
    val autoStart by direct.autoStart.collectAsStateWithLifecycle()
    val offline by direct.offline.collectAsStateWithLifecycle()
    val askAutoStart by direct.askAutoStart.collectAsStateWithLifecycle()
    // Služba usnadnění ukáže číselnici na kód a nahrává i mikrofonem; bez ní se kód píše do upozornění a záloha není.
    var hasBackup by remember { mutableStateOf(true) }
    val recordsAlone by DirectCallService.running.collectAsStateWithLifecycle()
    var canEnterCode by remember { mutableStateOf(true) }
    var pairingExpires by remember { mutableStateOf(false) }
    var phone by remember { mutableStateOf(direct.checkPhone()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        pairingExpires = direct.pairingExpires
        phone = direct.checkPhone()
        hasBackup = CallRecorderAccessibilityService.instance != null
        canEnterCode = hasBackup || context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
        scope.launch { direct.refresh() }
    }
    if (state == DirectState.Running && askAutoStart) AutoStartDialog({ direct.setAutoStart(true) }, { direct.declineAutoStart() })
    val failed = state as? DirectState.Failed
    FormPage(tr("Přímý záznam hovoru"), onBack) {
        Explanation(tr("Nahraje obě strany přímo z hovoru místo mikrofonem. Druhá strana je pak dobře slyšet i v autě přes handsfree."))
        if (!hasBackup) Explanation(tr("Služba usnadnění je vypnutá. Přímý záznam se bez ní obejde, ale nahraje jen běžné hovory, ne hovory z aplikací jako WhatsApp, a mikrofon ho nezastoupí."))
        if (failed != null) Text(failed.message, Modifier.padding(horizontal = EDGE, vertical = 8.dp), color = MaterialTheme.colorScheme.error)
        when (state) {
            DirectState.Unknown -> Unit
            DirectState.Running -> Running(context, autoStart, offline, pairingExpires, phone, direct.keyExposed, hasBackup, recordsAlone, direct::setAutoStart, direct::setOffline, direct::start, direct::turnOff)
            DirectState.Starting -> Explanation(tr("Spouštím…"))
            DirectState.WaitingForCode, DirectState.EnterCode -> Pairing(context, state == DirectState.EnterCode, hasBackup, direct::cancel)
            else -> if (!canEnterCode && (!direct.isSetUp || failed?.needsPairing == true)) {
                ProblemCard(tr("Párovací kód se píše do upozornění. Nejdřív je povolte."), tr("Otevřít")) { onOpen(SettingsPage.PHONE) }
            } else if (failed?.needsWifi == true) {
                WaitForWifi(context, direct::cancel)
            } else if (direct.isSetUp && failed?.needsPairing != true) {
                StartAgain(context, autoStart, phone.wifi || offline == OfflineStart.ON, hasBackup, direct::start, onPair = { direct.beginPairing(); context.openWirelessDebugging() })
            } else {
                DirectGuide(context, phone) { direct.beginPairing(); context.openWirelessDebugging() }
                Explanation(tr("Po restartu telefonu se přímý záznam může spouštět automaticky, zapnete to tady."))
            }
        }
        // Port ladění zůstává otevřený, i když záznam neběží; zavřít ho musí jít i tehdy.
        if ((state == DirectState.Off || failed != null) && offline != OfflineStart.OFF) OfflineRow(offline, direct::setOffline)
    }
}

/** Zavřít jde jen odpovědí, aplikace se už podruhé neptá. */
@Composable
private fun AutoStartDialog(onTurnOn: () -> Unit, onDecline: () -> Unit) = AlertDialog(
    onDismissRequest = {},
    title = { Text(tr("Spouštět přímý záznam automaticky?")) },
    text = {
        Text(
            tr("Po restartu telefonu a po přepnutí USB se přímý záznam vypne. Na Wi-Fi, kde už běžel, ho aplikace může znovu spustit automaticky. " +
                "Dostane k tomu právo měnit nastavení telefonu a na pár vteřin zapne bezdrátové ladění."),
            Modifier.verticalScroll(rememberScrollState()),
        )
    },
    confirmButton = { TextButton(onTurnOn) { Text(tr("Zapnout")) } },
    dismissButton = { TextButton(onDecline) { Text(tr("Teď ne")) } },
)

@Composable
private fun Running(
    context: Context, autoStart: AutoStart, offline: OfflineStart, pairingExpires: Boolean, phone: PhoneCheck, keyExposed: Boolean, hasBackup: Boolean, recordsAlone: Boolean,
    onAutoStart: (Boolean) -> Unit, onOffline: (Boolean) -> Unit, onStart: () -> Unit, onTurnOff: () -> Unit,
) {
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(AppIcons.Done, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.padding(start = 14.dp)) {
                Text(tr("Přímý záznam běží"), style = MaterialTheme.typography.titleMedium)
                Text(
                    when {
                        hasBackup -> tr("Mikrofon nahrává zároveň jako záloha.")
                        recordsAlone -> tr("Běžné hovory se nahrávají samy.")
                        else -> tr("Hovory se zatím nenahrávají. Zapněte nahrávání a v oprávněních povolte stav telefonu.")
                    },
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    // Výměna klíče chce bezdrátové ladění zapnuté; rada ho vypnout by jí odporovala.
    val swapsKey = keyExposed && autoStart != AutoStart.NEEDS_RESTART
    if (swapsKey) {
        Explanation(
            tr("Spusťte přímý záznam jednou znovu: vymění se tím přístupový klíč, který starší verze ukládala i do systémového záznamu telefonu. " +
                "Zapněte Bezdrátové ladění, vraťte se sem a klepněte na Spustit znovu."),
        )
        OutlinedButton({ context.openWirelessDebugging() }, Modifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 4.dp)) { Text(tr("Otevřít nastavení telefonu")) }
        Button(onStart, Modifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 4.dp)) { Text(tr("Spustit znovu")) }
    }
    // Telefon, který stav ladění skrývá, se nestraší; upozorní se jen na jistě vypnuté.
    if (phone.usb == false) {
        ProblemCard(tr("Zapněte Ladění přes USB. Bez něj přímý záznam skončí, jakmile vypnete bezdrátové."), tr("Otevřít")) { context.openUsbDebugging() }
    } else if (phone.wireless && !swapsKey) {
        Explanation(tr("Bezdrátové ladění teď kvůli bezpečnosti vypněte. Ladění přes USB nechte zapnuté, jinak telefon přímý záznam ukončí."))
        OutlinedButton({ context.openWirelessDebugging() }, Modifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 4.dp)) { Text(tr("Vypnout bezdrátové ladění")) }
    } else {
        Explanation(tr("Ladění přes USB nechte zapnuté, jinak telefon přímý záznam ukončí."))
    }
    SwitchRow(
        tr("Spouštět automaticky po restartu a přepnutí USB"),
        tr("Aplikace dostane právo měnit nastavení telefonu. Na Wi-Fi, kde přímý záznam už běžel, zapne na pár vteřin bezdrátové ladění a zase ho vypne."),
        autoStart != AutoStart.OFF, onAutoStart,
    )
    when (autoStart) {
        AutoStart.OFF -> Explanation(tr("Po restartu telefonu a po přepnutí USB (třeba Android Auto přes kabel) ho jinak musíte spustit tady. Aplikace vás na to upozorní."))
        AutoStart.ON -> if (pairingExpires) {
            Explanation(
                tr("Android párování za 7 dní zapomene a po dalším restartu by chtěl nový kód. Nechcete-li to, zapněte ve vývojářských možnostech " +
                    "„Vypnout časový limit autorizací adb“. Platí to pak i pro všechny spárované počítače."),
            )
            OutlinedButton({ context.openDeveloperOptions(PAIRING_LIMIT) }, Modifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 4.dp)) { Text(tr("Otevřít nastavení telefonu")) }
        }
        AutoStart.NEEDS_RESTART -> {
            Explanation(tr("Ještě jeden krok: přímý záznam se musí jednou spustit znovu. Zapněte Bezdrátové ladění, vraťte se sem a klepněte na Spustit znovu."))
            OutlinedButton({ context.openWirelessDebugging() }, Modifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 4.dp)) { Text(tr("Otevřít nastavení telefonu")) }
            Button(onStart, Modifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 4.dp)) { Text(tr("Spustit znovu")) }
        }
    }
    if (autoStart == AutoStart.ON || offline == OfflineStart.STILL_OPEN) OfflineRow(offline, onOffline)
    var turningOff by remember { mutableStateOf(false) }
    TextButton({ turningOff = true }, Modifier.padding(horizontal = 8.dp)) { Text(tr("Vypnout přímý záznam"), color = MaterialTheme.colorScheme.error) }
    if (turningOff) ConfirmDialog(
        tr("Vypnout přímý záznam?"), (if (hasBackup) tr("Hovory se budou nahrávat jen mikrofonem, takže druhá strana může být hůř slyšet") else tr("Hovory se přestanou nahrávat, dokud nezapnete službu usnadnění")) +
            tr("; znovu ho zprovozníte průvodcem na této stránce."),
        tr("Vypnout"), onDismiss = { turningOff = false }, onConfirm = onTurnOff,
    )
}

@Composable
private fun OfflineRow(offline: OfflineStart, onChange: (Boolean) -> Unit) {
    SwitchRow(
        tr("Spouštět i bez Wi-Fi"),
        tr("Třeba v autě po připojení Android Auto přes kabel. Ladění telefonu pak zůstane otevřené i do okolní sítě, tedy i na cizích Wi-Fi. Počítače, kterým jste ladění už povolili, se připojí bez ptaní, nové zařízení nebo aplikaci musíte potvrdit. Žádost, kterou jste sami nevyvolali, odmítněte. Zapínejte, jen když to potřebujete: škodlivá aplikace v telefonu by otevřené ladění mohla zneužít."),
        offline == OfflineStart.ON || offline == OfflineStart.WAITING, onChange,
    )
    when (offline) {
        OfflineStart.OFF -> Unit
        OfflineStart.WAITING -> Explanation(tr("Začne platit, až se přímý záznam příště spustí na Wi-Fi, kde už běžel."))
        OfflineStart.ON -> Explanation(tr("Po restartu telefonu se přímý záznam musí jednou spustit na známé Wi-Fi, potom ji zase nepotřebuje."))
        OfflineStart.STILL_OPEN -> Explanation(tr("Ladění je možná ještě otevřené. Aplikace ho zavře, až nebude probíhat hovor. Jistotu dá restart telefonu."))
    }
}

@Composable
private fun Pairing(context: Context, codeShown: Boolean, onPad: Boolean, onCancel: () -> Unit) {
    SectionTitle(if (codeShown) tr("Opište kód") else tr("Čekám na okno s kódem"))
    Explanation(
        if (codeShown) tr("Vraťte se do nastavení telefonu a kód z okna opište {0}. Když se okno zavřelo, klepněte na Zrušit a začněte znovu.", if (onPad) tr("na číselnici nahoře") else tr("do upozornění aplikace, Napsat kód"))
        else tr("V nastavení telefonu otevřete Bezdrátové ladění a klepněte na Párovat zařízení pomocí párovacího kódu."),
    )
    OutlinedButton({ context.openWirelessDebugging() }, Modifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 8.dp)) { Text(tr("Otevřít nastavení telefonu")) }
    TextButton(onCancel, Modifier.padding(horizontal = 8.dp)) { Text(tr("Zrušit")) }
}

@Composable
private fun StartAgain(context: Context, autoStart: AutoStart, wifi: Boolean, hasBackup: Boolean, onStart: () -> Unit, onPair: () -> Unit) {
    SectionTitle(tr("Přímý záznam neběží"))
    if (!wifi) {
        // Bez Wi-Fi ladění neposlouchá. Spuštění na ni počká, takže stačí se připojit.
        Explanation(tr("Spouští se přes Wi-Fi. Připojte se k ní a přímý záznam se pak spustí sám. Potom se od Wi-Fi zase můžete odpojit."))
        Button({ onStart(); context.openWifiPanel() }, Modifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 4.dp)) { Text(tr("Připojit k Wi-Fi a spustit")) }
        TextButton(onPair, Modifier.padding(horizontal = 8.dp)) { Text(tr("Spárovat znovu")) }
        return
    }
    if (autoStart == AutoStart.ON) {
        // Aplikace má právo ladění zapnout sama.
        Explanation(tr("Spustí se automaticky, jakmile bude telefon na Wi-Fi, kde už běžel. Nechcete-li čekat, klepněte na Spustit."))
    } else {
        Explanation(tr("Zapněte v telefonu Bezdrátové ladění, vraťte se sem a klepněte na Spustit. ") + if (hasBackup) tr("Zatím se hovory nahrávají mikrofonem.") else tr("Do té doby se hovory nenahrávají."))
        OutlinedButton({ context.openWirelessDebugging() }, Modifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 4.dp)) { Text(tr("Otevřít nastavení telefonu")) }
    }
    Button(onStart, Modifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 4.dp)) { Text(tr("Spustit")) }
    TextButton(onPair, Modifier.padding(horizontal = 8.dp)) { Text(tr("Spárovat znovu")) }
}

/** Spuštění čeká na Wi-Fi; po připojení proběhne samo. */
@Composable
private fun WaitForWifi(context: Context, onCancel: () -> Unit) {
    Explanation(tr("Jakmile se telefon připojí k Wi-Fi, přímý záznam se spustí sám. Potom se od ní zase můžete odpojit."))
    Button({ context.openWifiPanel() }, Modifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 4.dp)) { Text(tr("Připojit k Wi-Fi")) }
    TextButton(onCancel, Modifier.padding(horizontal = 8.dp)) { Text(tr("Zrušit")) }
}

/** Systémový panel Wi-Fi nad aplikací: zapnout a vybrat síť jde bez cesty přes nastavení. */
internal fun Context.openWifiPanel() = openSettings(Settings.Panel.ACTION_WIFI)

/**
 * Vývojářské možnosti se zvýrazněnou položkou. Jestli jsou zapnuté, se aplikace neptá: Android 17 jí na Pixelu
 * hlásil, že ne, i když zapnuté byly. Když zapnuté nejsou, vysvětlí to nastavení telefonu samo.
 */
internal fun Context.openWirelessDebugging() = openDeveloperOptions("toggle_adb_wireless")

internal fun Context.openUsbDebugging() = openDeveloperOptions("enable_adb")

private const val PAIRING_LIMIT = "adb_authorization_timeout"

private fun Context.openDeveloperOptions(key: String) = openSettings(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS) {
    putExtra(":settings:fragment_args_key", key)
    putExtra(":settings:show_fragment_args", Bundle().apply { putString(":settings:fragment_args_key", key) })
}

/** Stránka nastavení telefonu; když ji telefon nemá, otevře se aspoň hlavní nastavení. */
internal fun Context.openSettings(action: String, extras: Intent.() -> Unit = {}) {
    // Vlastní úloha, ať nastavení po návratu nezakrývá aplikaci.
    for (intent in listOf(Intent(action).apply(extras), Intent(Settings.ACTION_SETTINGS))) {
        try {
            return startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: ActivityNotFoundException) {
            continue
        }
    }
}
