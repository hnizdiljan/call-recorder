package cz.hnizdil.callrecorder.ui.settings

import android.text.format.Formatter
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import androidx.work.WorkManager
import cz.hnizdil.callrecorder.AppContainer
import cz.hnizdil.callrecorder.local.Model
import cz.hnizdil.callrecorder.local.enqueue
import cz.hnizdil.callrecorder.ui.components.*
import kotlinx.coroutines.*

@Composable
fun ModelsPage(container: AppContainer, onBack: () -> Unit) {
    val store = container.azureStore
    val settings = store.settings.collectAsStateWithLifecycle(null).value ?: return
    val scope = rememberCoroutineScope()
    FormPage("Místní modely", onBack) {
        Explanation("Každý krok lze zapnout zvlášť. Vypnutý krok používá nastavený cloud. Soukromé hovory cloud vždy vynechá. Záloha a dotazy nad archivem mají vlastní pravidla.")
        ModelCard(Model.WHISPER, "Přepis v telefonu", settings.localTranscript) { on ->
            scope.launch { withContext(NonCancellable) { store.update { it.copy(localTranscript = on) } } }
        }
        ModelCard(Model.GEMMA, "Shrnutí a úkoly v telefonu", settings.localSummary) { on ->
            scope.launch { withContext(NonCancellable) { store.update { it.copy(localSummary = on) } } }
        }
        Explanation("Bez staženého modelu se místní krok zastaví. Po stažení můžete chybějící výsledky doplnit v Přepisu a shrnutí.")
    }
}

@Composable
private fun ModelCard(model: Model, label: String, enabled: Boolean, change: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    val manager = remember { WorkManager.getInstance(ctx) }
    val work by remember(model) { manager.getWorkInfosForUniqueWorkFlow(model.workName) }.collectAsStateWithLifecycle(emptyList())
    val active = work.firstOrNull { !it.state.isFinished }
    val scope = rememberCoroutineScope()
    var confirm by rememberSaveable { mutableStateOf(false) }
    var wifi by rememberSaveable { mutableStateOf(true) }
    var error by remember { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(active) {
        while (active != null) {
            delay(700)
            tick++
        }
    }
    val done = remember(tick, work, enabled) { model.ready(ctx) }
    val downloaded = remember(tick, work) { model.partial(ctx).length() }
    fun size(n: Long) = Formatter.formatFileSize(ctx, n)
    SwitchRow(label, model.title, enabled) { on ->
        change(on)
        if (on && !done && active == null) confirm = true
    }
    Panel {
        Text("${size(model.bytes)} · Volné místo ${size(model.space(ctx))}")
        if (model == Model.GEMMA) Text("Před spuštěním potřebuje alespoň 8,5 GB volné RAM.")
        when {
            done -> Text("Staženo a ověřeno")
            active != null -> {
                LinearProgressIndicator(progress = { (downloaded.toDouble() / model.bytes).toFloat().coerceIn(0f, 1f) })
                Text(when {
                    downloaded == model.bytes -> "Ověřuji SHA-256…"
                    active.state == WorkInfo.State.ENQUEUED -> "Čeká na připojení nebo další pokus"
                    else -> "${size(downloaded)} z ${size(model.bytes)}"
                })
                ActionText("Zrušit stahování") { manager.cancelUniqueWork(model.workName) }
            }
            else -> {
                work.firstOrNull()?.outputData?.getString("reason")?.let { Text(it) }
                if (!model.fits(ctx)) Text("Nedostatek místa. Nechte navíc 256 MB volných.")
                ActionText(if (downloaded > 0) "Pokračovat od ${size(downloaded)}" else "Stáhnout", enabled = model.fits(ctx)) { confirm = true }
            }
        }
        if (active == null && (done || downloaded > 0)) {
            ActionText(if (done) "Smazat model" else "Smazat rozpracované stahování") {
                scope.launch { error = !model.remove(ctx); tick++ }
            }
        }
        if (error) Text("Soubor se nepodařilo smazat.")
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Stáhnout ${model.title}?") },
        text = {
            androidx.compose.foundation.layout.Column {
                Text("Hugging Face · ${size(model.bytes)}\nVolné místo ${size(model.space(ctx))}")
                SwitchRow("Jen přes Wi-Fi", "Jinak se mohou použít mobilní data.", wifi) { wifi = it }
                if (!model.fits(ctx)) Text("Nedostatek místa")
            }
        },
        confirmButton = { TextButton(enabled = model.fits(ctx), onClick = { model.enqueue(ctx, wifi); confirm = false }) { Text("Stáhnout") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Teď ne") } },
    )
}
