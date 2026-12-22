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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import cz.hnizdil.callrecorder.settings.AzureSettings
import cz.hnizdil.callrecorder.settings.AzureSettingsStore
import cz.hnizdil.callrecorder.settings.TranscriptService
import cz.hnizdil.callrecorder.settings.cleanKey
import cz.hnizdil.callrecorder.settings.normalizeEndpoint
import cz.hnizdil.callrecorder.ui.components.AppIcons
import cz.hnizdil.callrecorder.ui.components.EDGE
import cz.hnizdil.callrecorder.ui.components.Explanation
import cz.hnizdil.callrecorder.ui.components.FormPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Výsledek ověření pro [CheckResult]. */
class CheckState(val ok: Boolean, val text: String)

/** Připojení k Azure. [check] vrací popis problému, nebo null. */
@Composable
fun AzurePage(store: AzureSettingsStore, check: suspend (AzureSettings) -> String?, onBack: () -> Unit) {
    val saved = store.settings.collectAsStateWithLifecycle(null).value ?: return
    var endpoint by rememberSaveable { mutableStateOf(saved.endpoint) }
    var model by rememberSaveable { mutableStateOf(saved.deployment) }
    // Klíč se záměrně neukládá do stavu obrazovky (rememberSaveable), ten může skončit na disku.
    var key by remember { mutableStateOf("") }
    val address = normalizeEndpoint(endpoint)
    val problem = when {
        address == null -> "Zadejte adresu ve tvaru https://….cognitiveservices.azure.com"
        key.isBlank() && saved.key.isEmpty() -> "Vyplňte klíč"
        keyProblem(key) != null -> keyProblem(key)
        model.isBlank() -> "Vyplňte model pro shrnutí"
        else -> null
    }
    FormPage("Azure", onBack) {
        Explanation("Přepisuje hovory a dělá z nich shrnutí a úkoly ve vašem vlastním účtu Azure.")
        Field(endpoint, { endpoint = it }, "Adresa", "https://….cognitiveservices.azure.com", KeyboardType.Uri)
        KeyField(key, { key = it }, saved.key.isNotEmpty())
        Field(model, { model = it }, "Model pro shrnutí", "Jméno nasazení v Azure, obvykle gpt-6.2-sol.", KeyboardType.Ascii)
        SaveAndCheck(
            problem,
            save = {
                store.update { it.copy(endpoint = address!!, key = cleanKey(key) ?: it.key, deployment = model.trim()) }
                key = ""
                store.current()
            },
            check = check, success = "Připojení funguje, přepis i shrnutí odpovídají.",
        )
    }
}

@Composable
fun OpenAiPage(store: AzureSettingsStore, check: suspend (AzureSettings) -> String?, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val saved = store.settings.collectAsStateWithLifecycle(null).value ?: return
    var key by remember { mutableStateOf("") }
    val connected = saved.openAiKey.isNotEmpty()
    FormPage("OpenAI · GPT-6 Luna", onBack) {
        Explanation("Luna dostane text přepisu, datum a označení mluvčích. Pro shrnutí se neposílá zvuk ani údaje z kontaktů. Soukromé hovory zůstanou v telefonu.")
        Explanation("Použijte vlastní klíč z platform.openai.com/api-keys. Shrnutí i test jednou zkušební větou se účtují vašemu API účtu.")
        KeyField(key, { key = it }, connected)
        CheckButton(
            problem = if (!connected && key.isBlank()) "Vyplňte klíč" else keyProblem(key),
            label = "Ověřit a uložit",
            success = if (saved.usesLuna) "Klíč funguje." else "Klíč funguje. Na předchozí stránce vyberte Lunu.",
        ) {
            val problem = store.verifyOpenAiKey(key, check)
            if (problem == null) key = ""
            problem
        }
        if (connected) TextButton(onClick = {
            scope.launch {
                store.update { it.copy(openAiKey = "", autoSummary = it.autoSummary && (!it.usesLuna || it.localSummary)) }
            }
        }) { Text("Odebrat klíč", color = MaterialTheme.colorScheme.error) }
    }
}

/** Klíč ke Gemini. Samotné uložení klíče nic neposílá, dokud se Gemini nevybere. */
@Composable
fun GeminiPage(store: AzureSettingsStore, check: suspend (AzureSettings) -> String?, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val saved = store.settings.collectAsStateWithLifecycle(null).value ?: return
    var key by remember { mutableStateOf("") }
    val problem = if (key.isBlank() && saved.geminiKey.isEmpty()) "Vyplňte klíč" else keyProblem(key)
    FormPage("Gemini", onBack) {
        Explanation("Když Gemini vyberete pro přepis, dostane Google nahrávky hovorů kratších než 15 minut. Aplikace ho žádá, ať je neukládá.")
        Explanation("Klíč vytvoříte v Google AI Studiu. Pro použití v EU má být u placeného projektu.")
        KeyField(key, { key = it }, saved.geminiKey.isNotEmpty())
        SaveAndCheck(
            problem,
            save = {
                store.update { it.copy(geminiKey = cleanKey(key) ?: it.geminiKey) }
                key = ""
                store.current()
            },
            check = check,
            success = if (saved.transcriptService == TranscriptService.GEMINI) "Klíč funguje." else "Klíč funguje. Gemini teď můžete vybrat na předchozí stránce.",
        )
        if (saved.geminiKey.isNotEmpty()) TextButton(
            { scope.launch { store.update { it.copy(geminiKey = "", transcriptService = TranscriptService.AZURE) } } }, Modifier.padding(horizontal = 8.dp),
        ) { Text("Odebrat klíč", color = MaterialTheme.colorScheme.error) }
    }
}

private fun keyProblem(key: String): String? =
    if (key.isNotBlank() && cleanKey(key) == null) "Klíč obsahuje nepovolené znaky, zkopírujte ho znovu." else null

@Composable
private fun Field(value: String, onChange: (String) -> Unit, label: String, hint: String, type: KeyboardType) = OutlinedTextField(
    value, onChange, Modifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 6.dp), singleLine = true,
    label = { Text(label) }, supportingText = { Text(hint) },
    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = type),
)

@Composable
private fun KeyField(value: String, onChange: (String) -> Unit, isSaved: Boolean) = OutlinedTextField(
    value, onChange, Modifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 6.dp), singleLine = true,
    label = { Text("Klíč") }, isError = keyProblem(value) != null,
    supportingText = { Text(if (isSaved) "Klíč je uložený. Vyplňte, jen když ho chcete změnit." else "Uloží se šifrovaně a už se nezobrazí.") },
    visualTransformation = PasswordVisualTransformation(),
    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
)

internal suspend fun AzureSettingsStore.verifyOpenAiKey(input: String, check: suspend (AzureSettings) -> String?): String? {
    val old = current()
    val candidate = cleanKey(input) ?: old.openAiKey
    check(old.copy(openAiKey = candidate))?.let { return it }
    // Odebrání klíče v průběhu ověření má přednost.
    update { if (it.openAiKey == old.openAiKey) it.copy(openAiKey = candidate) else it }
    return null
}

/** Jedno tlačítko: uloží a hned vyzkouší. Při chybě ve vyplnění řekne, co chybí. */
@Composable
private fun SaveAndCheck(problem: String?, save: suspend () -> AzureSettings, check: suspend (AzureSettings) -> String?, success: String) {
    CheckButton(problem, "Uložit a ověřit", success) { check(save())?.let { "Uloženo, ale nefunguje: $it" } }
}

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
                    CheckState(false, "Nastavení se nepodařilo uložit (${e.javaClass.simpleName})")
                } finally {
                    busy = false
                }
            }
        }) {
            if (busy) CircularProgressIndicator(Modifier.padding(end = 8.dp).size(18.dp), strokeWidth = 2.dp)
            Text(if (busy) "Ověřuji" else label)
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
