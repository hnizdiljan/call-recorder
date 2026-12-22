package cz.hnizdil.callrecorder.ui.settings

import android.app.ActivityManager
import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import androidx.work.WorkManager
import cz.hnizdil.callrecorder.AppContainer
import cz.hnizdil.callrecorder.local.Model
import cz.hnizdil.callrecorder.local.ModelMemory
import cz.hnizdil.callrecorder.local.enqueue
import cz.hnizdil.callrecorder.local.modelMemory
import cz.hnizdil.callrecorder.ui.components.ActionText
import cz.hnizdil.callrecorder.ui.components.Badge
import cz.hnizdil.callrecorder.ui.components.Explanation
import cz.hnizdil.callrecorder.ui.components.FormPage
import cz.hnizdil.callrecorder.ui.components.Panel
import cz.hnizdil.callrecorder.ui.components.SectionTitle
import cz.hnizdil.callrecorder.ui.components.SwitchRow
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

private val czech = java.util.Locale.forLanguageTag("cs-CZ")
private fun size(bytes: Long): String = when {
    bytes < 1_000_000 -> "${bytes / 1000} kB"
    bytes < 1_000_000_000 -> String.format(czech, "%.0f MB", bytes / 1e6)
    else -> String.format(czech, "%.2f", bytes / 1e9).trimEnd('0').trimEnd(',') + " GB"
}

private data class Storage(val ready: Boolean, val downloaded: Long, val fits: Boolean, val cache: Long,
    val libraryReady: Boolean, val libraryProgress: Long, val reclaimable: Long)
private data class Resources(val free: Long, val totalRam: Long, val memory: ModelMemory, val storage: Map<Model, Storage>)

private fun resources(ctx: Context) = flow {
    val total = ActivityManager.MemoryInfo().also { ctx.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.totalMem
    while (true) {
        val storage = Model.entries.associateWith { model ->
            val cache = if (model.cacheBytes == 0L) 0L else model.cacheDir(ctx).walkTopDown().filter { it.isFile }.sumOf { it.length() }
            Storage(model.ready(ctx), model.downloaded(ctx), model.fits(ctx), cache,
                model.runtime?.ready(ctx) != false, model.runtime?.downloaded(ctx) ?: 0L,
                if (model.lastUser(ctx)) model.runtime?.used(ctx) ?: 0L else 0L)
        }
        emit(Resources(ctx.noBackupFilesDir.usableSpace, total, ctx.modelMemory(), storage))
        delay(1000)
    }
}.flowOn(Dispatchers.IO)

/** Refresh after a worker finishes even if this screen stayed open during the download. */
@Composable
internal fun Model.isReady(): Boolean {
    val context = LocalContext.current
    return key(this, context) {
        val status = remember {
            WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(workName)
                .map { ready(context) }.flowOn(Dispatchers.IO)
        }
        status.collectAsStateWithLifecycle(remember { ready(context) }).value
    }
}

internal fun offeredModels(transcript: Boolean) = if (transcript) listOf(
    Model.PARAKEET, Model.CZECH, Model.WHISPER, Model.ORUKEET, Model.PARAKEET_V3, Model.WHISPER_ONNX,
) else listOf(Model.GEMMA_E2B, Model.GEMMA)

@Composable
internal fun ModelDownload(model: Model, onSelect: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val resources by remember(context) { resources(context) }.collectAsStateWithLifecycle(null)
    FormPage(model.title, onBack) {
        val state = resources ?: return@FormPage Explanation("Zjišťuji dostupnou paměť…")
        ModelCard(model, state.storage.getValue(model), state, selected = false, recommended = false, select = onSelect)
        Explanation("Po stažení zvolte Použít. Do té doby zůstane původní volba beze změny.")
    }
}

@Composable
fun ModelsPage(container: AppContainer, onBack: () -> Unit) {
    val store = container.azureStore
    val settings = store.settings.collectAsStateWithLifecycle(null).value ?: return
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val res by remember(ctx) { resources(ctx) }.collectAsStateWithLifecycle(null)
    FormPage("Místní modely", onBack) {
        val state = res ?: return@FormPage Explanation("Zjišťuji dostupnou paměť…")
        Explanation("Volná RAM ${size(state.memory.available)} z ${size(state.totalRam)} · Na disku ${size(state.free)} volných")
        Explanation("RAM je odhad při běhu. Modely pracují postupně, pro systém počítáme s rezervou ${size(state.memory.reserve)}.")
        for (transcript in listOf(true, false)) {
            val current = if (transcript) settings.transcriptModel else settings.summaryModel
            val local = if (transcript) settings.localTranscript else settings.localSummary
            val title = if (transcript) "Přepis" else "Shrnutí a úkoly"
            val recommended = state.memory.recommend(transcript) { state.storage.getValue(it).fits }
            SectionTitle(title, strong = true)
            if (!local) Explanation("Výběr modelu nezmění nastavený režim zpracování.")
            val models = offeredModels(transcript)
            val previous = Model.entries.filter { !it.offered && it.isTranscript == transcript && (it == current || state.storage.getValue(it).downloaded > 0) }
            for (model in models + previous) key(model) {
                val files = state.storage.getValue(model)
                ModelCard(model, files, state, model == current, model == recommended) {
                    scope.launch {
                        withContext(NonCancellable + Dispatchers.IO) {
                            if (model.ready(ctx) && model.fits(ctx)) store.update {
                                if (transcript) it.copy(transcriptModel = model) else it.copy(summaryModel = model)
                            }
                        }
                    }
                }
            }
        }
        Explanation("Po stažení jiného modelu ho vyberte tlačítkem Použít. Původní model zůstane v telefonu, dokud ho nesmažete.")
    }
}

internal val Model.ramLabel get() = size(ramBytes)

internal val Model.description get() = when (this) {
    Model.PARAKEET -> "Rychlý přepis"
    Model.CZECH -> "Čeština · nekomerční licence · časy po úsecích"
    Model.WHISPER -> "Čeština nebo automatické rozpoznání jazyka"
    Model.ORUKEET, Model.PARAKEET_V3, Model.WHISPER_ONNX -> onnx?.note.orEmpty()
    Model.GEMMA -> "Podrobné shrnutí a úkoly"
    Model.GEMMA_E2B -> "Úspornější shrnutí a úkoly"
    else -> "Starší model"
}

@Composable
private fun ModelCard(model: Model, files: Storage, state: Resources, selected: Boolean, recommended: Boolean, select: () -> Unit) {
    val ctx = LocalContext.current
    val manager = remember(ctx) { WorkManager.getInstance(ctx) }
    val work by remember(model) { manager.getWorkInfosForUniqueWorkFlow(model.workName) }.collectAsStateWithLifecycle(emptyList())
    val active = work.firstOrNull { !it.state.isFinished }
    val scope = rememberCoroutineScope()
    var confirm by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    var wifi by rememberSaveable { mutableStateOf(true) }
    var error by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    val runtime = model.runtime
    val libraryMissing = !files.libraryReady
    val libraryOnly = libraryMissing && files.downloaded == model.bytes
    val total = when {
        libraryOnly && runtime != null -> runtime.packed
        libraryMissing -> model.transferBytes
        else -> model.bytes
    }
    val downloaded = when {
        libraryOnly -> files.libraryProgress
        libraryMissing -> files.downloaded + files.libraryProgress
        else -> files.downloaded
    }
    val remaining = total - downloaded
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val info = MaterialTheme.typography.bodyMedium
    Panel(selected = selected && files.ready) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(model.title, Modifier.align(Alignment.CenterVertically), style = MaterialTheme.typography.titleMedium)
            if (recommended) Badge("Doporučeno")
            if (selected && !files.ready) Badge("Výchozí")
        }
        Text(model.description, style = info, color = muted)
        Text("Disk ≈ ${size(model.bytes + model.cacheBytes + (runtime?.disk ?: 0L))} · RAM ≈ ${size(model.ramBytes)}", style = info)
        if (model.cacheBytes > 0) {
            Text("Model ${size(model.bytes)} + mezipaměť ≈ ${size(model.cacheBytes)}", style = MaterialTheme.typography.bodySmall, color = muted)
        }
        if (runtime != null) {
            val status = if (libraryMissing) "ke stažení ${size(runtime.packed - files.libraryProgress)}" else "v telefonu"
            Text("${runtime.title} · ${size(runtime.disk)} na disku · $status", style = MaterialTheme.typography.bodySmall, color = muted)
        }
        if (!state.memory.canStart(model)) Text("Teď není dost volné RAM pro spuštění.", color = MaterialTheme.colorScheme.error, style = info)
        if (!files.fits) Text("Uvolněte místo pro model, mezipaměť a rezervu 268 MB.", color = MaterialTheme.colorScheme.error, style = info)
        when {
            removing -> Text("Mažu soubory…")
            active != null -> {
                val progress = (downloaded.toDouble() / total).toFloat()
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
                Text(when {
                    downloaded == total -> "Ověřuji soubory…"
                    active.state == WorkInfo.State.ENQUEUED && "model-wifi" in active.tags ->
                        "Čeká na neomezenou Wi-Fi nebo další pokus · ${size(downloaded)} z ${size(total)}"
                    active.state == WorkInfo.State.ENQUEUED -> "Čeká na připojení nebo další pokus · ${size(downloaded)} z ${size(total)}"
                    else -> "Staženo ${size(downloaded)} z ${size(total)} · ${(progress * 100).toInt()} %"
                }, style = info)
                Text("Po zrušení můžete pokračovat od stažené části.", style = MaterialTheme.typography.bodySmall, color = muted)
                ActionText("Zrušit stahování") { manager.cancelUniqueWork(model.workName) }
            }
            else -> {
                if (!files.ready) {
                    work.firstOrNull()?.outputData?.getString("reason")?.let { Text(it, color = MaterialTheme.colorScheme.error, style = info) }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    when {
                        selected && files.ready -> Text("Vybráno · ověřeno", Modifier.align(Alignment.CenterVertically), color = MaterialTheme.colorScheme.primary, style = info)
                        files.ready -> ActionText("Použít", enabled = files.fits, onClick = select)
                        model.offered -> ActionText(
                            when {
                                downloaded == total -> "Znovu ověřit"
                                libraryOnly -> "Doplnit ${runtime?.title} · ${size(remaining)}"
                                files.downloaded > 0 -> "Pokračovat od ${size(files.downloaded)}"
                                work.firstOrNull()?.state == WorkInfo.State.FAILED -> "Zkusit znovu"
                                else -> "Stáhnout · ${size(remaining)}"
                            }, enabled = files.fits,
                        ) { confirm = true }
                    }
                    if (files.ready || files.downloaded > 0 || files.reclaimable > 0 || files.cache > 0) {
                        ActionText(if (files.ready || libraryOnly) "Smazat" else "Smazat staženou část") { deleting = true }
                    }
                }
            }
        }
        if (error) Text("Soubor se nepodařilo smazat.", color = MaterialTheme.colorScheme.error)
    }
    val verifyOnly = downloaded == total
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(when {
            verifyOnly -> "Ověřit ${model.title}?"
            libraryOnly -> "Doplnit ${runtime?.title}?"
            else -> "Stáhnout ${model.title}?"
        }) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Zbývá stáhnout ${size(remaining)}\nVolné místo ${size(state.free)}\nOdhad RAM ${size(model.ramBytes)}")
                if (libraryOnly) Text("${model.title} už je v telefonu. Chybí jen knihovna pro spuštění.")
                if (files.downloaded < model.bytes) Text("Model z Hugging Face · ${size(model.bytes - files.downloaded)}")
                if (runtime != null && libraryMissing) {
                    val source = if (model.isTranscript) "Maven Central" else "Google Maven"
                    Text("${runtime.title} z $source · ${size(runtime.packed - files.libraryProgress)}. Aplikace před spuštěním ověří knihovnu." +
                        if (!model.isTranscript) " Obě Gemmy ji sdílejí." else " Sdílejí ji všechny modely ONNX.")
                }
                if (model.cacheBytes > 0) Text("Při prvním spuštění vznikne mezipaměť přibližně ${size(model.cacheBytes)}.")
                if (model == Model.CZECH) Text("CzechSpeech od Moravian AI · CC BY-NC 4.0. Pouze pro nekomerční použití. Časy vět jsou orientační.")
                if (!selected) Text("Po ověření budete moci model vybrat. Původní volba se zatím nezmění.")
                SwitchRow("Jen přes Wi-Fi", "Vyžaduje síť bez datového limitu. Po vypnutí se mohou použít mobilní data.", wifi) { wifi = it }
                if (!files.fits) Text("Nedostatek místa")
            }
        },
        confirmButton = { TextButton(enabled = files.fits, onClick = { model.enqueue(ctx, wifi); confirm = false }) { Text(if (verifyOnly) "Ověřit" else "Stáhnout") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Teď ne") } },
    )
    if (deleting) AlertDialog(
        onDismissRequest = { deleting = false },
        title = { Text("Smazat ${model.title}?") },
        text = { Text("Uvolní se ${size(files.downloaded + files.cache + files.reclaimable)} včetně mezipaměti. " +
            (if (files.reclaimable > 0) "Odstraní se i ${runtime?.title}. " else "") +
            if (selected) "Pro další místní zpracování bude potřeba vybrat nebo stáhnout model. Cloud se nezapne." else "Hotové přepisy a shrnutí zůstanou.") },
        confirmButton = { TextButton(onClick = {
            deleting = false
            removing = true
            scope.launch {
                error = !model.remove(ctx)
                removing = false
            }
        }) { Text("Smazat") } },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text("Ponechat") } },
    )
}
