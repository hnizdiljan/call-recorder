package cz.hnizdil.callrecorder.ui.settings

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.reminders.Reminders
import cz.hnizdil.callrecorder.settings.AppSettings
import cz.hnizdil.callrecorder.settings.AppSettingsStore
import cz.hnizdil.callrecorder.ui.components.FormPage
import cz.hnizdil.callrecorder.ui.components.SectionTitle
import cz.hnizdil.callrecorder.ui.components.SettingRow
import cz.hnizdil.callrecorder.ui.components.SwitchRow
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

fun clockLabel(minute: Int): String = "%d:%02d".format(minute / 60, minute % 60)

fun noticesLine(s: AppSettings): String = listOfNotNull(
    tr("Přehled úkolů v {0}", clockLabel(s.reminderMinute)).takeIf { s.reminders }, tr("kdo volá").takeIf { s.callerCard && !s.locked },
).joinToString(", ").replaceFirstChar(Char::uppercase).ifEmpty { tr("Vypnuté") }

/** Ranní přehled úkolů a připomínka při zvonění. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NoticesPage(store: AppSettingsStore, reminders: Reminders, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val settings = store.settings.collectAsStateWithLifecycle(null).value ?: return
    var choosingTime by remember { mutableStateOf(false) }
    fun save(change: (AppSettings) -> AppSettings) = scope.launch {
        withContext(NonCancellable) { store.update(change); reminders.schedule() }
    }
    FormPage(tr("Upozornění"), onBack) {
        SwitchRow(tr("Ranní přehled úkolů"), tr("Co je na dnešek a co je po termínu. Když nic není, nepřijde."), settings.reminders) { on -> save { it.copy(reminders = on) } }
        if (settings.reminders) SettingRow(tr("Čas přehledu"), clockLabel(settings.reminderMinute), onClick = { choosingTime = true })
        SectionTitle(tr("Když někdo volá"))
        SwitchRow(
            tr("Připomenout poslední hovor"),
            if (settings.locked) tr("Se zapnutým zámkem aplikace se neukazuje.") else tr("Při zvonění ukáže, o čem jste mluvili naposledy a co jste si slíbili."),
            settings.callerCard,
        ) { on -> save { it.copy(callerCard = on) } }
        if (settings.callerCard && !settings.locked) SwitchRow(
            tr("I na zamčeném telefonu"), tr("Přečte si to každý, kdo zvonící telefon uvidí."), settings.callerCardWhenLocked,
        ) { on -> save { it.copy(callerCardWhenLocked = on) } }
    }
    if (choosingTime) {
        val time = rememberTimePickerState(settings.reminderMinute / 60, settings.reminderMinute % 60, is24Hour = true)
        AlertDialog(
            onDismissRequest = { choosingTime = false },
            title = { Text(tr("Čas přehledu")) },
            // Na šířku se ciferník do okna nevejde.
            text = { TimePicker(time, Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton({ choosingTime = false; save { it.copy(reminderMinute = time.hour * 60 + time.minute) } }) { Text(tr("Uložit")) } },
            dismissButton = { TextButton({ choosingTime = false }) { Text(tr("Zrušit")) } },
        )
    }
}
