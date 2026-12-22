package cz.hnizdil.callrecorder.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.settings.Account
import cz.hnizdil.callrecorder.settings.AzureSettings
import cz.hnizdil.callrecorder.settings.AzureSettingsStore
import cz.hnizdil.callrecorder.settings.SummaryService
import cz.hnizdil.callrecorder.settings.TranscriptService
import cz.hnizdil.callrecorder.settings.cleanKey
import cz.hnizdil.callrecorder.settings.normalizeEndpoint
import cz.hnizdil.callrecorder.ui.components.AppIcons
import cz.hnizdil.callrecorder.ui.components.ConfirmDialog
import cz.hnizdil.callrecorder.ui.components.EDGE
import cz.hnizdil.callrecorder.ui.components.Explanation
import cz.hnizdil.callrecorder.ui.components.FormPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Výsledek ověření pro [CheckResult]. */
class CheckState(val ok: Boolean, val text: String)

/** Připojení k Azure. [check] vrací popis problému, nebo null. */
@Composable
fun AzurePage(store: AzureSettingsStore, check: suspend (AzureSettings) -> String?, onBack: () -> Unit, onSecure: (Boolean) -> Unit = {}) {
    SecureScreen(onSecure)
    val saved = store.settings.collectAsStateWithLifecycle(null).value ?: return
    var endpoint by rememberSaveable { mutableStateOf(saved.endpoint) }
    var model by rememberSaveable { mutableStateOf(saved.deployment) }
    // Klíč se záměrně neukládá do stavu obrazovky (rememberSaveable), ten může skončit na disku.
    var key by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    var disconnecting by remember { mutableStateOf(false) }
    val wasRejected = remember { saved.rejectedKey == Account.AZURE }
    val address = normalizeEndpoint(endpoint)
    val problem = when {
        address == null -> tr("Zadejte adresu ve tvaru https://….cognitiveservices.azure.com")
        key.isBlank() && saved.key.isEmpty() -> tr("Vyplňte klíč")
        keyProblem(key) != null -> keyProblem(key)
        model.isBlank() -> tr("Vyplňte model pro shrnutí")
        else -> null
    }
    FormPage("Azure", onBack) {
        Explanation(tr("Přepisuje hovory a dělá z nich shrnutí a úkoly ve vašem vlastním účtu Azure."))
        Field(endpoint, { endpoint = it }, tr("Adresa"), "https://….cognitiveservices.azure.com", KeyboardType.Uri)
        KeyField(key, { key = it }, saved.key.isNotEmpty())
        Field(model, { model = it }, tr("Model pro shrnutí"), tr("Jméno nasazení v Azure, obvykle gpt-6.2-sol."), KeyboardType.Ascii)
        SaveAndCheck(
            problem,
            save = {
                store.update { it.copy(endpoint = address!!, key = cleanKey(key) ?: it.key, deployment = model.trim()) }
                key = ""
                store.current()
            },
            check = { settings -> check(settings).also { if (it == null) store.accept(Account.AZURE) } },
            success = tr("Připojení funguje, přepis i shrnutí odpovídají.") + when {
                wasRejected -> RETRY_FAILED
                saved.transcribesLocally || saved.transcriptService == TranscriptService.GEMINI -> tr(" Azure teď můžete vybrat na předchozí stránce.")
                else -> ""
            },
        )
        if (saved.isConfigured) TextButton({ disconnecting = true }, Modifier.padding(horizontal = 8.dp)) {
            Text(tr("Odpojit Azure"), color = MaterialTheme.colorScheme.error)
        }
    }
    if (disconnecting) ConfirmDialog(
        tr("Odpojit Azure?"),
        tr("Přepis, shrnutí a otázky přes Azure přestanou fungovat") + (if (saved.activeService == TranscriptService.GEMINI) tr(", i přepis přes Gemini") else "") +
            tr(". Adresa a klíč se z aplikace smažou, hotové přepisy zůstanou."),
        tr("Odpojit"), onDismiss = { disconnecting = false },
    ) {
        disconnecting = false
        endpoint = ""
        key = ""
        scope.launch { store.update { it.copy(endpoint = "", key = "") } }
    }
}

private val RETRY_FAILED: String get() = tr(" Nepovedené hovory doplníte v Nastavení, Přepis a shrnutí.")

/** Služba klíč právě přijala. */
private suspend fun AzureSettingsStore.accept(account: Account) = update { if (it.rejectedKey == account) it.copy(rejectedKey = null) else it }

/** Klíč ke Gemini. Samotné uložení klíče nic neposílá, dokud se Gemini nevybere. */
@Composable
fun GeminiPage(store: AzureSettingsStore, check: suspend (AzureSettings) -> String?, onBack: () -> Unit, onSecure: (Boolean) -> Unit = {}) {
    SecureScreen(onSecure)
    val scope = rememberCoroutineScope()
    val saved = store.settings.collectAsStateWithLifecycle(null).value ?: return
    var key by remember { mutableStateOf("") }
    val wasRejected = remember { saved.rejectedKey == Account.GEMINI }
    var removing by remember { mutableStateOf(false) }
    val problem = if (key.isBlank() && saved.geminiKey.isEmpty()) tr("Vyplňte klíč") else keyProblem(key)
    FormPage("Gemini", onBack) {
        Explanation(tr("Když Gemini vyberete pro přepis, dostane Google nahrávky hovorů kratších než 15 minut. Aplikace ho žádá, ať je neukládá."))
        Explanation(tr("Klíč vytvoříte v Google AI Studiu. Pro použití v EU má být u placeného projektu."))
        KeyField(key, { key = it }, saved.geminiKey.isNotEmpty())
        SaveAndCheck(
            problem,
            save = {
                store.update { it.copy(geminiKey = cleanKey(key) ?: it.geminiKey) }
                key = ""
                store.current()
            },
            check = { settings -> check(settings).also { if (it == null) store.accept(Account.GEMINI) } },
            success = if (!saved.isConfigured) tr("Klíč funguje. Připojte ještě Azure, bez něj se hovory nepřepíšou.")
            else if (saved.activeService == TranscriptService.GEMINI) tr("Klíč funguje.") + (if (wasRejected) RETRY_FAILED else "") else tr("Klíč funguje. Gemini teď můžete vybrat na předchozí stránce."),
        )
        if (saved.geminiKey.isNotEmpty()) TextButton({ removing = true }, Modifier.padding(horizontal = 8.dp)) {
            Text(tr("Odebrat klíč"), color = MaterialTheme.colorScheme.error)
        }
    }
    if (removing) ConfirmDialog(
        tr("Odebrat klíč?"),
        (if (saved.activeService == TranscriptService.GEMINI) { if (saved.isConfigured) tr("Hovory pak bude přepisovat Azure") else tr("Hovory se pak nebudou přepisovat, dokud nepřipojíte Azure") } else tr("Gemini pak nepůjde vybrat pro přepis")) +
            tr("; klíč se z aplikace smaže a zpátky ho vložíte z Google AI Studia."),
        tr("Odebrat"), onDismiss = { removing = false },
    ) { scope.launch { store.update { it.withoutGemini() } } }
}

/** Klíč k OpenAI pro shrnutí. Uloží se, až když funguje; samotné uložení hovory nikam neposílá. */
@Composable
fun OpenAiPage(store: AzureSettingsStore, check: suspend (AzureSettings) -> String?, onBack: () -> Unit, onSecure: (Boolean) -> Unit = {}) {
    SecureScreen(onSecure)
    val scope = rememberCoroutineScope()
    val saved = store.settings.collectAsStateWithLifecycle(null).value ?: return
    // Klíč se záměrně neukládá do stavu obrazovky (rememberSaveable), ten může skončit na disku.
    var key by remember { mutableStateOf("") }
    val wasRejected = remember { saved.rejectedKey == Account.OPENAI }
    var removing by remember { mutableStateOf(false) }
    FormPage("OpenAI", onBack) {
        Explanation(tr("Model GPT-6 Luna připraví z přepisu shrnutí a úkoly. Dostane text hovoru, jeho čas a směr, vaše jméno a slovník. Nahrávku ani jméno a číslo z kontaktů aplikace neposílá."))
        Explanation(tr("OpenAI může text až 30 dní uchovat kvůli kontrole zneužití. Aplikace ho žádá, ať ho jinak neukládá."))
        Explanation(tr("Klíč vytvoříte na platform.openai.com/api-keys. Shrnutí i ověření klíče se účtují vašemu účtu."))
        KeyField(key, { key = it }, saved.openAiKey.isNotEmpty())
        CheckButton(
            if (key.isBlank() && saved.openAiKey.isEmpty()) tr("Vyplňte klíč") else keyProblem(key), tr("Ověřit a uložit"),
            success = tr("Klíč funguje.") + if (saved.summaryService != SummaryService.OPENAI) tr(" OpenAI teď můžete vybrat na předchozí stránce.") else if (wasRejected) RETRY_FAILED else "",
        ) { store.verifyOpenAiKey(key, check).also { if (it == null) key = "" } }
        if (saved.openAiKey.isNotEmpty()) TextButton({ removing = true }, Modifier.padding(horizontal = 8.dp)) {
            Text(tr("Odebrat klíč"), color = MaterialTheme.colorScheme.error)
        }
    }
    if (removing) ConfirmDialog(
        tr("Odebrat klíč?"),
        (if (saved.summaryService == SummaryService.OPENAI) tr("Shrnutí a úkoly se přestanou připravovat, dokud nevyberete jinou službu") else tr("OpenAI pak nepůjde vybrat pro shrnutí")) +
            tr("; klíč se z aplikace smaže."),
        tr("Odebrat"), onDismiss = { removing = false },
    ) { scope.launch { store.update { it.withoutOpenAi() } } }
}

/** Nový klíč se uloží, až když projde; do té doby platí dosavadní. Vrací popis problému, nebo null. */
internal suspend fun AzureSettingsStore.verifyOpenAiKey(input: String, check: suspend (AzureSettings) -> String?): String? {
    val old = current()
    val candidate = cleanKey(input) ?: old.openAiKey
    check(old.copy(openAiKey = candidate))?.let { return it }
    // Odebrání klíče v průběhu ověření má přednost.
    update { if (it.openAiKey == old.openAiKey) it.copy(openAiKey = candidate) else it }
    accept(Account.OPENAI)
    return null
}

@Composable
private fun SecureScreen(onSecure: (Boolean) -> Unit) {
    val callback by rememberUpdatedState(onSecure)
    DisposableEffect(Unit) {
        callback(true)
        onDispose { callback(false) }
    }
}

private fun keyProblem(key: String): String? =
    if (key.isNotBlank() && cleanKey(key) == null) tr("Klíč obsahuje nepovolené znaky, zkopírujte ho znovu.") else null

@Composable
private fun Field(value: String, onChange: (String) -> Unit, label: String, hint: String, type: KeyboardType) = OutlinedTextField(
    value, onChange, Modifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 6.dp), singleLine = true,
    label = { Text(label) }, supportingText = { Text(hint) },
    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = type),
)

@Composable
private fun KeyField(value: String, onChange: (String) -> Unit, isSaved: Boolean) = OutlinedTextField(
    value, onChange, Modifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 6.dp), singleLine = true,
    label = { Text(tr("Klíč")) }, isError = keyProblem(value) != null,
    supportingText = { Text(if (isSaved) tr("Klíč je uložený. Vyplňte, jen když ho chcete změnit.") else tr("Uloží se šifrovaně a už se nezobrazí.")) },
    visualTransformation = PasswordVisualTransformation(),
    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
)

/** Jedno tlačítko: uloží a hned vyzkouší. Při chybě ve vyplnění řekne, co chybí. */
@Composable
private fun SaveAndCheck(problem: String?, save: suspend () -> AzureSettings, check: suspend (AzureSettings) -> String?, success: String) =
    CheckButton(problem, tr("Uložit a ověřit"), success) { check(save())?.let { tr("Uloženo, ale nefunguje: {0}", it) } }

/** [run] vrací popis problému, nebo null. */
@Composable
private fun CheckButton(problem: String?, label: String, success: String, run: suspend () -> String?) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<CheckState?>(null) }
    Column(Modifier.padding(horizontal = EDGE, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(enabled = !busy, onClick = {
            if (problem != null) { result = CheckState(false, problem); return@Button }
            busy = true
            result = null
            scope.launch {
                result = try {
                    run()?.let { CheckState(false, it) } ?: CheckState(true, success)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    CheckState(false, tr("Nastavení se nepodařilo uložit ({0})", e.javaClass.simpleName))
                } finally {
                    busy = false
                }
            }
        }) {
            if (busy) CircularProgressIndicator(Modifier.padding(end = 8.dp).size(18.dp), strokeWidth = 2.dp)
            Text(if (busy) tr("Ověřuji") else label)
        }
        result?.let { CheckResult(it) }
    }
}

@Composable
fun CheckResult(result: CheckState, modifier: Modifier = Modifier) {
    val color = if (result.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
    Row(modifier.semantics { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically) {
        Icon(if (result.ok) AppIcons.Done else AppIcons.Warning, null, tint = color)
        Text(result.text, Modifier.padding(start = 10.dp), style = MaterialTheme.typography.bodyMedium, color = color)
    }
}
