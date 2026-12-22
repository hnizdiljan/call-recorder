package cz.hnizdil.callrecorder.ui.settings

import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import cz.hnizdil.callrecorder.direct.PhoneCheck
import cz.hnizdil.callrecorder.i18n.mark
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.ui.components.AppIcons
import cz.hnizdil.callrecorder.ui.components.EDGE
import cz.hnizdil.callrecorder.ui.components.Explanation
import cz.hnizdil.callrecorder.ui.components.SectionTitle

/** Kroky zprovoznění přímého záznamu; [done] je krátce, co už je hotové. */
enum class GuideStep(private val czech: String) {
    WIFI(mark("Telefon je na Wi-Fi")),
    DEVELOPER(mark("Vývojářské možnosti jsou zapnuté")),
    USB(mark("Ladění přes USB je zapnuté")),
    WIRELESS(mark("Bezdrátové ladění je zapnuté")),
    PAIR(mark("Spárováno"));

    val done: String get() = tr(czech)
}

private fun GuideStep.isDone(phone: PhoneCheck) = when (this) {
    GuideStep.WIFI -> phone.wifi
    // Ladění bez vývojářských možností zapnout nejde; samotný jejich stav některé telefony hlásí špatně.
    GuideStep.DEVELOPER -> phone.developer || phone.usb == true || phone.wireless
    GuideStep.USB -> phone.usb == true
    GuideStep.WIRELESS -> phone.wireless
    GuideStep.PAIR -> false
}

/** První krok, který ještě není hotový. [confirmed] potvrdil uživatel, protože telefon jeho stav hlásí špatně. */
fun currentStep(phone: PhoneCheck, confirmed: Collection<GuideStep>): GuideStep =
    GuideStep.entries.first { it == GuideStep.PAIR || !it.isDone(phone) && it !in confirmed }

/** Průvodce zprovozněním po jednom kroku; [phone] se zjišťuje znovu při každém návratu z nastavení. */
@Composable
fun DirectGuide(context: Context, phone: PhoneCheck, onPair: () -> Unit) {
    var confirmed by rememberSaveable { mutableStateOf(arrayListOf<GuideStep>()) }
    /** Krok, kvůli kterému uživatel naposledy odešel do nastavení. */
    var visited by rememberSaveable { mutableStateOf<GuideStep?>(null) }
    val step = currentStep(phone, confirmed)
    SectionTitle(tr("Krok {0} z {1}", step.ordinal + 1, GuideStep.entries.size))
    GuideStep.entries.takeWhile { it != step }.forEach { Done(it.done) }
    val samsung = Build.MANUFACTURER.equals("samsung", ignoreCase = true)
    when (step) {
        GuideStep.WIFI -> Task(tr("Připojte telefon k Wi-Fi"), tr("Přímý záznam se přes ni zprovozňuje. Hovory se nahrávají i bez ní."), tr("Otevřít Wi-Fi")) {
            visited = step; context.openSettings(Settings.ACTION_WIFI_SETTINGS)
        }
        GuideStep.DEVELOPER -> Task(
            tr("Zapněte vývojářské možnosti"),
            (if (samsung) tr("Klepněte na Informace o softwaru a pak sedmkrát na Číslo sestavení.") else tr("Najděte Číslo sestavení a sedmkrát na něj klepněte.")) +
                tr(" Telefon si může říct o PIN. Pak se vraťte sem."),
            tr("Otevřít informace o telefonu"),
        ) { visited = step; context.openSettings(Settings.ACTION_DEVICE_INFO_SETTINGS) }
        GuideStep.USB -> Task(
            tr("Zapněte Ladění přes USB"), tr("Přepněte přepínač, potvrďte ho a vraťte se sem. Kabel nepotřebujete, zapnuté ale musí zůstat napořád."), tr("Otevřít nastavení ladění"),
        ) { visited = step; context.openUsbDebugging() }
        GuideStep.WIRELESS -> Task(
            tr("Zapněte Bezdrátové ladění"), tr("Přepněte přepínač. Když se telefon zeptá, povolte ho v této síti. Pak se vraťte sem, po zprovoznění ho zase vypnete."), tr("Otevřít nastavení ladění"),
        ) { visited = step; context.openWirelessDebugging() }
        GuideStep.PAIR -> Task(
            tr("Opište párovací kód"),
            tr("1. Klepněte tady dole na Spárovat. Otevře se nastavení ladění.\n" +
                "2. V nastavení klepněte na nápis Bezdrátové ladění, ne na přepínač, a pak na Párovat zařízení pomocí párovacího kódu.\n" +
                "3. Nahoře se ukáže číselnice. Opište na ní kód z okna pod ní."),
            tr("Spárovat"), onPair,
        )
    }
    if (visited == step && step != GuideStep.PAIR) {
        Text(
            tr("Telefon hlásí, že tohle ještě hotové není."),
            Modifier.padding(horizontal = EDGE, vertical = 4.dp), color = MaterialTheme.colorScheme.error,
        )
        TextButton({ confirmed = ArrayList(confirmed + step) }, Modifier.padding(horizontal = 8.dp)) { Text(tr("Mám to hotové, pokračovat")) }
    }
}

@Composable
private fun Done(text: String) = Row(Modifier.padding(horizontal = EDGE, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
    Icon(AppIcons.Done, tr("Hotovo"), Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
    Text(text, Modifier.padding(start = 10.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Task(title: String, text: String, action: String, onClick: () -> Unit) {
    Text(title, Modifier.padding(start = EDGE, end = EDGE, top = 16.dp), style = MaterialTheme.typography.titleLarge)
    Explanation(text)
    Button(onClick, Modifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 12.dp)) { Text(action) }
}
