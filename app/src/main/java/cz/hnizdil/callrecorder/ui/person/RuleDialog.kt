package cz.hnizdil.callrecorder.ui.person

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import cz.hnizdil.callrecorder.data.PrivacyRule
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.ui.components.ConfirmDialog

/** Null = hovory se zpracovávají jako všechny ostatní. */
val PrivacyRule?.label: String
    get() = when (this) {
        null -> tr("Nahrávat a zpracovat")
        PrivacyRule.LOCAL_ONLY -> tr("Jen uložit v telefonu")
        PrivacyRule.NO_RECORD -> tr("Nenahrávat")
    }

private val PrivacyRule?.explanation: String
    get() = when (this) {
        null -> tr("Přepis, shrnutí, úkoly i záloha.")
        PrivacyRule.LOCAL_ONLY -> tr("Nahrávka se sama nikam nepošle. Přepsat ji můžete ručně v detailu hovoru.")
        PrivacyRule.NO_RECORD -> tr("Z hovoru nezůstane nic. Když se přidá k hovoru s někým jiným, zůstane nahrávka jen v telefonu.")
    }

/** Jedna z několika možností v okně s volbou. */
@Composable
fun ChoiceRow(title: String, explanation: String?, selected: Boolean, onSelect: () -> Unit) = Row(
    Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = onSelect).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
) {
    RadioButton(selected, onClick = null)
    Column(Modifier.padding(start = 14.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
        if (explanation != null) Text(explanation, style = MaterialTheme.typography.bodyMedium)
    }
}

/** Co se má dít s hovory jednoho člověka. [others] = jiné soukromé kontakty se stejným číslem; zrušení platí i pro ně. */
@Composable
fun RuleDialog(who: String, current: PrivacyRule?, others: List<String>, onDismiss: () -> Unit, onChoose: (PrivacyRule?) -> Unit) {
    var releasing by rememberSaveable { mutableStateOf(false) }
    // Zrušení soukromí pustí ven i dosavadní hovory, jedno omylem klepnuté políčko na to nestačí.
    if (releasing) return ConfirmDialog(
        tr("Zrušit soukromí?"),
        tr("I dosavadní hovory se budou moct přepisovat a shrnovat ve službách, které používáte. Se zapnutou zálohou se hned uloží i do cloudu.") +
            (if (others.isEmpty()) "" else tr(" Zruší se i u dalších kontaktů se stejným číslem a všech jejich hovorů: {0}.", others.joinToString())),
        tr("Zrušit soukromí"), onDismiss = { releasing = false },
    ) { onChoose(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(who) },
        text = {
            Column(Modifier.selectableGroup().verticalScroll(rememberScrollState())) {
                listOf(null, PrivacyRule.LOCAL_ONLY, PrivacyRule.NO_RECORD).forEach { rule ->
                    ChoiceRow(rule.label, rule.explanation, rule == current) { if (rule == null && current != null) releasing = true else onChoose(rule) }
                }
                Text(
                    tr("U soukromého kontaktu dosavadní hovory v telefonu zůstanou, jen se už nebudou nikam posílat. Co je v cloudu, smažte tam."),
                    Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(tr("Zavřít")) } },
    )
}
