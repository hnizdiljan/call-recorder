package cz.hnizdil.callrecorder.ui.settings

import android.app.ActivityManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.hnizdil.callrecorder.AppContainer
import cz.hnizdil.callrecorder.i18n.Texts
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.local.DownloadState
import cz.hnizdil.callrecorder.local.LocalModel
import cz.hnizdil.callrecorder.local.LocalModels
import cz.hnizdil.callrecorder.local.ModelFamily
import cz.hnizdil.callrecorder.settings.SummaryService
import cz.hnizdil.callrecorder.settings.TranscriptService
import cz.hnizdil.callrecorder.ui.components.ActionText
import cz.hnizdil.callrecorder.ui.components.Badge
import cz.hnizdil.callrecorder.ui.components.ConfirmDialog
import cz.hnizdil.callrecorder.ui.components.Explanation
import cz.hnizdil.callrecorder.ui.components.FormPage
import cz.hnizdil.callrecorder.ui.components.Panel
import kotlinx.coroutines.launch

/** Velikost pro lidi: „668 MB“, „1,1 GB“. */
fun sizeLabel(bytes: Long): String =
    if (bytes < 1_000_000_000) "${(bytes + 500_000) / 1_000_000} MB"
    else String.format(Texts.language.locale, "%.1f GB", bytes / 1e9)

/** Proč model nejde stáhnout; null = jde. [neededBytes] = kolik místa ještě zabere. */
fun modelProblem(model: LocalModel, freeBytes: Long, ramBytes: Long, neededBytes: Long = model.bytes + model.cacheBytes): String? = when {
    // Rezerva na nahrávky.
    freeBytes < neededBytes + 300_000_000 -> tr("V telefonu je málo místa (volných {0})", sizeLabel(freeBytes))
    // Systém a ostatní aplikace potřebují aspoň stejně tolik. Gemma má váhy v souboru, které systém umí z paměti uvolnit.
    ramBytes in 1 until (if (model.family == ModelFamily.GEMMA) model.ramBytes * 2 + 1_000_000_000 else model.ramBytes * 3) -> tr("Telefon má na tento model málo paměti")
    else -> null
}

/** Stav stahování do jednoho řádku. */
fun downloadLine(state: DownloadState): String = when {
    state.error != null -> state.error
    state.running -> tr("Stahuje se, {0} %", state.percent)
    state.done > 0 -> tr("Čeká na Wi-Fi, staženo {0} %", state.percent)
    else -> tr("Čeká na Wi-Fi")
}

/** Co smazání modelu znamená; [chosen] = přepisuje se právě jím. */
fun deleteModelText(model: LocalModel, chosen: Boolean): String =
    (if (!chosen) "" else if (model.family == ModelFamily.GEMMA) tr("Shrnutí v telefonu bez něj nepůjde. ") else tr("Přepis v telefonu bez něj nepůjde. ")) + tr("Pro další použití ho budete muset znovu stáhnout ({0}).", sizeLabel(model.bytes))

/** Výběr a stažení modelu pro přepis nebo shrnutí přímo v telefonu. */
@Composable
fun ModelsPage(container: AppContainer, forSummary: Boolean = false, onBack: () -> Unit) {
    val models = if (forSummary) LocalModels.summaries else LocalModels.transcripts
    val scope = rememberCoroutineScope()
    val settings = container.azureStore.settings.collectAsStateWithLifecycle(null).value ?: return
    val backup = container.backupStore.settings.collectAsStateWithLifecycle(null).value ?: return
    val downloads by container.modelDownloads.states.collectAsStateWithLifecycle(emptyMap())
    val context = LocalContext.current
    val store = container.modelStore
    var deletions by remember { mutableIntStateOf(0) }
    var deleting by remember { mutableStateOf<LocalModel?>(null) }
    // Stav souborů se mění stahováním a mazáním; smazání hotového modelu se ve stahováních neprojeví.
    val ready = remember(downloads, deletions) { models.filter(store::isReady).map { it.id }.toSet() }
    val free = remember(downloads, deletions) { store.freeBytes() }
    val ram = remember { context.totalRam() }
    val partial = remember(downloads, deletions) { models.associate { it.id to store.downloadedBytes(it) } }
    FormPage(if (forSummary) tr("Shrnutí v telefonu") else tr("Přepis v telefonu"), onBack) {
        if (forSummary) Explanation(
            tr("Model se stáhne jednou a pak shrnuje zdarma a bez internetu. {0} Shrnutí je slabší než od Azure: " +
                "může vynechat úkol nebo zaměnit údaje. Částky a termíny si ověřte v nahrávce.", inPhoneSummaryPrivacy(backup)),
        ) else Explanation(
            tr("Model se stáhne jednou a pak přepisuje zdarma a bez internetu. {0} " +
                "Přepis je méně přesný než od Azure, hodí se hlavně na hledání v hovorech.", inPhonePrivacy(settings, backup)) +
                if (settings.canSummarize(store::isReady)) "" else tr(" Shrnutí a úkoly připraví Azure, OpenAI nebo další model v telefonu."),
        )
        Explanation(if (forSummary) tr("Stahuje se jen přes Wi-Fi. Shrnutí hovoru trvá několik minut a víc vybíjí baterii.")
            else tr("Stahuje se jen přes Wi-Fi. Přepis hovoru trvá několik minut a víc vybíjí baterii."), Modifier.padding(top = 8.dp))
        Column(Modifier.selectableGroup().padding(top = 8.dp)) {
            models.forEachIndexed { i, model ->
                val selected = if (forSummary) settings.summarizesInPhone && settings.summaryModel == model.id
                else settings.transcribesLocally && settings.localModel == model.id
                ModelRow(
                    model, recommended = i == 0, selected = selected, ready = model.id in ready,
                    download = downloads[model.id] ?: partial.getValue(model.id).takeIf { it > 0 && model.id !in ready }
                        ?.let {
                            val total = store.totalBytes(model)
                            val text = if (store.lacksRuntime(model.id)) tr("Chybí knihovna pro spuštění ({0})", sizeLabel(total - it)) else tr("Stahování přerušeno, staženo {0} %", it * 100 / total)
                            DownloadState(false, it, total, text)
                        },
                    problem = modelProblem(model, free, ram, (store.diskBytes(model) - partial.getValue(model.id)).coerceAtLeast(0)),
                    onSelect = {
                        scope.launch {
                            container.azureStore.update {
                                if (forSummary) it.copy(summaryService = SummaryService.LOCAL, summaryModel = model.id)
                                else it.copy(transcriptService = TranscriptService.LOCAL, localModel = model.id)
                            }
                        }
                    },
                    onDownload = { container.modelDownloads.start(model) },
                    onCancel = { container.modelDownloads.cancel(model) },
                    onDelete = { deleting = model },
                )
            }
        }
    }
    deleting?.let { model ->
        ConfirmDialog(tr("Smazat model?"), deleteModelText(model, model.id == if (forSummary) settings.summaryModel else settings.localModel), tr("Smazat"), onDismiss = { deleting = null }) {
            container.modelDownloads.delete(model)
            deletions++
        }
    }
}

@Composable
private fun ModelRow(
    model: LocalModel, recommended: Boolean, selected: Boolean, ready: Boolean, download: DownloadState?, problem: String?,
    onSelect: () -> Unit, onDownload: () -> Unit, onCancel: () -> Unit, onDelete: () -> Unit,
) = Panel(
    if (ready) Modifier.selectable(selected, role = Role.RadioButton, onClick = onSelect) else Modifier, selected,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected, onClick = null, enabled = ready)
        Text(model.name, Modifier.weight(1f).padding(horizontal = 10.dp), style = MaterialTheme.typography.titleMedium)
        if (recommended) Badge(tr("Doporučený"))
    }
    Text(model.note, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium)
    Text(
        sizeLabel(model.bytes) + (if (model.cacheBytes > 0) tr(", po prvním použití {0}", sizeLabel(model.bytes + model.cacheBytes)) else "") + tr(" · licence {0}", model.license), Modifier.padding(top = 2.dp),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    val active = download != null && download.error == null
    if (active) LinearProgressIndicator({ download!!.percent / 100f }, Modifier.fillMaxWidth().padding(top = 10.dp))
    FlowRow(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        val line = when {
            ready && selected -> tr("Používá se")
            ready -> tr("Staženo, zatím se nepoužívá")
            download != null -> downloadLine(download)
            else -> problem
        }
        Text(
            line.orEmpty(), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
            color = if (download?.error != null || (!ready && download == null && problem != null)) MaterialTheme.colorScheme.error
            else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        when {
            ready -> {
                if (!selected) ActionText(tr("Používat"), onClick = onSelect)
                ActionText(tr("Smazat"), onClick = onDelete)
            }
            active -> ActionText(tr("Zrušit"), onClick = onCancel)
            problem == null -> ActionText(
                when {
                    download?.error == null -> tr("Stáhnout")
                    download.done > 0 -> tr("Pokračovat")
                    else -> tr("Zkusit znovu")
                },
                onClick = onDownload,
            )
        }
    }
}

private fun Context.totalRam(): Long =
    ActivityManager.MemoryInfo().also { getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.totalMem
