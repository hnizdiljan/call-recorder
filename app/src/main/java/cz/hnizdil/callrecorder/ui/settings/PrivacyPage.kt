package cz.hnizdil.callrecorder.ui.settings

import android.content.Context
import android.net.Uri
import android.provider.ContactsContract
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.hnizdil.callrecorder.AppContainer
import cz.hnizdil.callrecorder.i18n.counted
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.settings.AppSettings
import cz.hnizdil.callrecorder.ui.components.ActionText
import cz.hnizdil.callrecorder.ui.components.EDGE
import cz.hnizdil.callrecorder.ui.components.Explanation
import cz.hnizdil.callrecorder.ui.components.FormPage
import cz.hnizdil.callrecorder.ui.components.SectionTitle
import cz.hnizdil.callrecorder.ui.components.SettingRow
import cz.hnizdil.callrecorder.ui.components.SwitchRow
import cz.hnizdil.callrecorder.ui.confirmOwner
import cz.hnizdil.callrecorder.ui.hasScreenLock
import cz.hnizdil.callrecorder.ui.person.ChoiceRow
import cz.hnizdil.callrecorder.ui.person.RuleDialog
import cz.hnizdil.callrecorder.ui.person.label
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Nabízené doby uchování nahrávek ve dnech; null = nemazat. */
private val KEEP_CHOICES = listOf(null, 365, 180, 90, 30)

fun keepLabel(days: Int?): String = when (days) {
    null -> tr("Nikdy")
    365 -> tr("Po roce")
    180 -> tr("Po půl roce")
    else -> tr("Po {0} dnech", days)
}

fun privacyLine(s: AppSettings, privateContacts: Int): String = listOfNotNull(
    tr("zamčená aplikace").takeIf { s.locked },
    counted(privateContacts, "soukromý kontakt", "soukromé kontakty", "soukromých kontaktů").takeIf { privateContacts > 0 },
    s.keepAudioDays?.let { tr("mazání nahrávek ") + keepLabel(it).lowercase() },
).joinToString(", ").replaceFirstChar(Char::uppercase).ifEmpty { tr("Zámek, soukromé kontakty, mazání nahrávek") }

private data class Picked(val name: String, val numbers: List<String>)

/** Zámek aplikace, kontakty s vlastním pravidlem a mazání starých nahrávek. */
@Composable
fun PrivacyPage(container: AppContainer, onBack: () -> Unit) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    val store = container.appSettings
    val settings = store.settings.collectAsStateWithLifecycle(null).value ?: return
    val rules by container.contactRules.all.collectAsStateWithLifecycle(emptyList())
    var person by remember { mutableStateOf<Picked?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var choosingDays by remember { mutableStateOf(false) }
    /** Vybraná doba a kolik nahrávek by hned smazala. */
    var confirming by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    fun save(change: (AppSettings) -> AppSettings) = scope.launch {
        withContext(NonCancellable + Dispatchers.IO) { store.update(change); container.cleaner.clean() }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickContact()) { uri ->
        if (uri != null) scope.launch {
            person = withContext(Dispatchers.IO) { runCatching { context.readContact(uri) }.getOrNull() }
            problem = if (person == null) tr("Kontakt se nepodařilo přečíst. Zkontrolujte oprávnění ke kontaktům.") else null
        }
    }
    FormPage(tr("Soukromí"), onBack) {
        SwitchRow(tr("Zamykat aplikaci"), tr("Otevře ji jen váš otisk, obličej nebo zámek telefonu."), settings.locked) { on ->
            problem = null
            when {
                !on -> when {
                    activity == null -> Unit
                    // Bez zámku telefonu není čím uživatele ověřit; jinak musí vypnutí potvrdit vlastník.
                    activity.hasScreenLock -> activity.confirmOwner(tr("Vypnout zámek Call Recorderu")) { save { it.copy(locked = false) } }
                    else -> save { it.copy(locked = false) }
                }
                activity?.hasScreenLock != true -> problem = tr("Nejdřív si v telefonu nastavte zámek obrazovky.")
                // Ověření předem: kdo se neověří teď, nedostal by se do aplikace ani potom.
                else -> activity.confirmOwner(tr("Zamykat Call Recorder")) { container.lock.unlock(); save { it.copy(locked = true) } }
            }
        }
        problem?.let { Text(it, Modifier.padding(horizontal = EDGE), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }

        SectionTitle(tr("Soukromé kontakty"))
        Explanation(tr("Hovory s rodinou nebo lékařem se nemusí nahrávat, nebo mohou zůstat jen v telefonu."))
        rules.forEach { rule -> SettingRow(rule.name, rule.rule.label, onClick = { person = Picked(rule.name, rule.numbers) }) }
        ActionText(tr("Přidat kontakt"), Modifier.padding(horizontal = EDGE)) {
            container.lock.expectReturn()
            pick.launch(null)
        }

        SectionTitle(tr("Úklid"))
        SettingRow(tr("Mazat staré nahrávky"), keepLabel(settings.keepAudioDays), onClick = { choosingDays = true })
        Explanation(tr("Smaže se jen zvuk hovorů, které už mají přepis. Se zapnutou zálohou až po uložení do cloudu; soukromé hovory se nezálohují, jejich zvuk se smaže také. Přepis, shrnutí a úkoly zůstanou."))
    }
    person?.let { p ->
        // Pravidlo může platit i přes jiný kontakt se stejným číslem.
        val applied = rules.filter { it.concerns(p.name, p.numbers) }
        RuleDialog(p.name, applied.minOfOrNull { it.rule }, applied.map { it.name } - p.name, onDismiss = { person = null }) { rule ->
            person = null
            scope.launch { if (rule == null) container.contactRules.release(p.name, p.numbers) else container.contactRules.set(p.name, p.numbers, rule) }
        }
    }
    if (choosingDays) AlertDialog(
        onDismissRequest = { choosingDays = false },
        title = { Text(tr("Mazat staré nahrávky")) },
        text = {
            Column(Modifier.selectableGroup().verticalScroll(rememberScrollState())) {
                KEEP_CHOICES.forEach { days ->
                    ChoiceRow(keepLabel(days), null, days == settings.keepAudioDays) {
                        choosingDays = false
                        if (days == null) save { it.copy(keepAudioDays = null) }
                        else scope.launch { confirming = days to withContext(Dispatchers.IO) { container.cleaner.count(days) } }
                    }
                }
            }
        },
        confirmButton = { TextButton({ choosingDays = false }) { Text(tr("Zavřít")) } },
    )
    confirming?.let { (days, count) ->
        AlertDialog(
            onDismissRequest = { confirming = null },
            title = { Text(tr("Mazat nahrávky {0}?", keepLabel(days).lowercase())) },
            text = {
                val now = if (count == 0) tr("Teď se nic nesmaže.") else tr("Hned se {0} {1}.", if (count in 2..4) tr("smažou") else tr("smaže"), counted(count, "nahrávka", "nahrávky", "nahrávek"))
                Text(tr("{0} Další se budou mazat samy. Smazanou nahrávku už nejde vrátit, přepis zůstane.", now), Modifier.verticalScroll(rememberScrollState()))
            },
            confirmButton = {
                TextButton({ confirming = null; save { it.copy(keepAudioDays = days) } }) { Text(tr("Mazat"), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton({ confirming = null }) { Text(tr("Zrušit")) } },
        )
    }
}

/** Jméno a všechna čísla vybraného kontaktu. */
private fun Context.readContact(uri: Uri): Picked? {
    val (id, name) = contentResolver.query(uri, arrayOf(ContactsContract.Contacts._ID, ContactsContract.Contacts.DISPLAY_NAME), null, null, null)
        ?.use { c -> if (c.moveToFirst()) c.getString(0) to c.getString(1) else null } ?: return null
    val phone = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
    val numbers = contentResolver.query(
        phone, arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER), "${ContactsContract.CommonDataKinds.Phone.CONTACT_ID} = ?", arrayOf(id), null,
    )?.use { c -> buildList { while (c.moveToNext()) c.getString(0)?.let(::add) } }.orEmpty()
    return name?.let { Picked(it, numbers.distinct()) }
}
