package cz.hnizdil.callrecorder.ui.settings

import androidx.compose.ui.platform.LocalDensity
import cz.hnizdil.callrecorder.local.ModelMemory
import cz.hnizdil.callrecorder.local.modelMemory
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import androidx.work.WorkManager
import cz.hnizdil.callrecorder.AppContainer
import cz.hnizdil.callrecorder.local.Model
import cz.hnizdil.callrecorder.local.enqueue
import cz.hnizdil.callrecorder.settings.AzureSettings
import cz.hnizdil.callrecorder.ui.components.Badge
import cz.hnizdil.callrecorder.ui.components.*
import kotlinx.coroutines.*

private val czech = java.util.Locale.forLanguageTag("cs-CZ")

private fun size(bytes: Long): String = when {
    bytes < 1_000_000 -> "${bytes / 1000} kB"
    bytes < 1_000_000_000 -> String.format(czech, "%.0f MB", bytes / 1e6)
    else -> String.format(czech, "%.2f", bytes / 1e9).trimEnd('0').trimEnd(',') + " GB"
}

@Composable
fun ModelsPage(container: AppContainer, onBack: () -> Unit) {
    val store = container.azureStore
    val settings = store.settings.collectAsStateWithLifecycle(null).value ?: return
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    fun save(change: (AzureSettings) -> AzureSettings) {
        scope.launch { withContext(NonCancellable) { store.update(change) } }
    }
    val resources by produceState(settings.transcriptModel.space(ctx) to ctx.modelMemory()) {
        while (true) {
            delay(3000)
            value = settings.transcriptModel.space(ctx) to ctx.modelMemory()
        }
    }
    val (space, memory) = resources
    FormPage("Místní modely", onBack) {
        Row(Modifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            listOf("Volné místo" to space, "Dostupná RAM" to memory.available).forEach { (label, amount) ->
                Surface(Modifier.weight(1f), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.primaryContainer) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                        Text(label, style = MaterialTheme.typography.bodyMedium)
                        Text(size(amount), style = MaterialTheme.typography.headlineSmall)
                    }
                }
            }
        }
        Explanation("Doporučení počítá s rezervou ${size(memory.reserve)} RAM pro systém. Modely běží postupně.")
        ModelGroup("Přepis v telefonu", settings.transcriptModel, settings.localTranscript, memory) { model, enabled ->
            save { it.copy(transcriptModel = model, localTranscript = enabled) }
        }
        ModelGroup("Shrnutí a úkoly v telefonu", settings.summaryModel, settings.localSummary, memory) { model, enabled ->
            save { it.copy(summaryModel = model, localSummary = enabled) }
        }
        Explanation("Qwen vybírá důležité věty a úkoly z přepisu. Gemma píše souhrn vlastními slovy a umí přiřadit úkoly i termíny.")
        Explanation("Stažení potvrdíte zvlášť. Když místní zpracování vypnete, použije se nastavený cloud. Soukromé hovory zůstanou v telefonu.")
    }
}

@Composable
private fun ModelGroup(label: String, selected: Model, enabled: Boolean, memory: ModelMemory, choose: (Model, Boolean) -> Unit) {
    val models = Model.entries.filter { it.isTranscript == selected.isTranscript }
    val ctx = LocalContext.current
    val suggestion = memory.recommend(selected.isTranscript) { it.ready(ctx) || it.fits(ctx) }
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Switch(checked = enabled, onCheckedChange = { choose(selected, it) }, modifier = Modifier.semantics { contentDescription = label })
        }
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        if (!enabled) Text("Vypnuto · výběrem modelu zapnete", style = MaterialTheme.typography.bodySmall, color = muted)
        if (suggestion == null) {
            Text("Teď nelze doporučit žádný model. Zkontrolujte dostupnou RAM a místo na disku.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val compact = maxWidth < 310.dp || LocalDensity.current.fontScale > 1.15f
            Column {
                if (!compact) Row(Modifier.padding(top = 6.dp, bottom = 4.dp)) {
                    Text("Model", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = muted)
                    Text("Disk", Modifier.width(78.dp), textAlign = TextAlign.End, style = MaterialTheme.typography.bodySmall, color = muted)
                    Text("RAM ≈", Modifier.width(76.dp), textAlign = TextAlign.End, style = MaterialTheme.typography.bodySmall, color = muted)
                }
                HorizontalDivider()
                Column(Modifier.selectableGroup()) {
                    for (model in models) {
                        val checked = model == selected && enabled
                        val color = if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                        Row(Modifier.fillMaxWidth().selectable(checked, role = Role.RadioButton) { choose(model, true) }
                            .heightIn(min = 48.dp).padding(vertical = if (compact) 8.dp else 4.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(checked, onClick = null)
                            Column(Modifier.weight(1f).padding(start = 8.dp)) {
                                Text(model.title, style = MaterialTheme.typography.bodyMedium, color = color)
                                if (compact) Text("Disk ${size(model.bytes)} · RAM ≈ ${size(model.ramBytes)}",
                                    style = MaterialTheme.typography.bodySmall, color = if (!memory.canStart(model)) MaterialTheme.colorScheme.error else muted)
                                if (model == suggestion) Badge("Doporučeno")
                                if (!checked && model.ready(ctx)) {
                                    Text("Staženo", color = MaterialTheme.colorScheme.tertiary, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            if (!compact) Text(size(model.bytes), Modifier.width(78.dp), textAlign = TextAlign.End, style = MaterialTheme.typography.bodyMedium)
                            if (!compact) Text(size(model.ramBytes), Modifier.width(76.dp), textAlign = TextAlign.End,
                                color = if (!memory.canStart(model)) MaterialTheme.colorScheme.error else color, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
        for (model in models) key(model) {
            ModelDownload(model, enabled && model == selected, !memory.canStart(model))
        }
    }
}

@Composable
private fun ModelDownload(model: Model, selected: Boolean, lowRam: Boolean) {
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
    val done = remember(tick, work) { model.ready(ctx) }
    val downloaded = remember(tick, work) { model.partial(ctx).length() }
    if (selected || active != null || downloaded > 0) {
        if (!selected) Text(model.title, style = MaterialTheme.typography.titleSmall)
        if (selected && lowRam) Text("Teď není dost volné RAM. Před spuštěním uvolněte paměť.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        when {
            done -> Unit
            active != null -> {
                LinearProgressIndicator(progress = { (downloaded.toDouble() / model.bytes).toFloat().coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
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
                Button(onClick = { confirm = true }, enabled = model.fits(ctx), modifier = Modifier.fillMaxWidth()) {
                    Text(if (downloaded > 0) "Pokračovat od ${size(downloaded)}" else "Stáhnout · ${size(model.bytes)}")
                }
            }
        }
        if (active == null && (done || downloaded > 0)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (done) Text("Staženo a ověřeno", Modifier.weight(1f), color = MaterialTheme.colorScheme.tertiary)
                ActionText(if (done) "Smazat model" else "Smazat část") {
                    scope.launch { error = !model.remove(ctx); tick++ }
                }
            }
        }
        if (error) Text("Soubor se nepodařilo smazat.")
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Stáhnout ${model.title}?") },
        text = {
            androidx.compose.foundation.layout.Column {
                Text("Hugging Face · ${size(model.bytes)}\nOdhad RAM ${size(model.ramBytes)}\nVolné místo ${size(model.space(ctx))}")
                SwitchRow("Jen přes Wi-Fi", "Jinak se mohou použít mobilní data.", wifi) { wifi = it }
                if (!model.fits(ctx)) Text("Nedostatek místa")
            }
        },
        confirmButton = { TextButton(enabled = model.fits(ctx), onClick = { model.enqueue(ctx, wifi); confirm = false }) { Text("Stáhnout") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Teď ne") } },
    )
}
