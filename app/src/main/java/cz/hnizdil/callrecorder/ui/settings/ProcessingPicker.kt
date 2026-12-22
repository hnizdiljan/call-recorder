package cz.hnizdil.callrecorder.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.hnizdil.callrecorder.AppContainer
import cz.hnizdil.callrecorder.local.Model
import cz.hnizdil.callrecorder.settings.AzureSettings
import cz.hnizdil.callrecorder.settings.StepMode
import cz.hnizdil.callrecorder.settings.SummaryService
import cz.hnizdil.callrecorder.settings.TranscriptService
import cz.hnizdil.callrecorder.ui.components.*
import kotlinx.coroutines.launch

private fun label(transcript: Boolean) = if (transcript) "Přepis" else "Shrnutí a úkoly"

internal fun AzureSettings.processingPrivacy() = buildList {
    if (localTranscript) add("Přepis vzniká v telefonu.")
    if (transcriptMode == StepMode.CLOUD) add(
        if (transcriptService == TranscriptService.GEMINI) "Nahrávky dostane Google, od 15 minut Azure."
        else "Nahrávky se odešlou do Azure."
    )
    if (summaryMode == StepMode.CLOUD) add("Pro shrnutí se odešle přepis do ${if (usesLuna) "OpenAI" else "Azure"}.")
    add("Soukromé hovory se do cloudu neposílají.")
}.joinToString(" ")

@Composable
internal fun ProcessingCard(transcript: Boolean, settings: AzureSettings, ready: Boolean, open: () -> Unit) {
    val mode = if (transcript) settings.transcriptMode else settings.summaryMode
    val connected = if (transcript) settings.canTranscribe else settings.canSummarize
    val name = when (mode) {
        StepMode.LOCAL -> if (transcript) settings.transcriptModel.title else settings.summaryModel.title
        StepMode.OFF -> "Vypnuto"
        StepMode.CLOUD -> when {
            !transcript -> settings.summaryService.label
            settings.transcriptService == TranscriptService.GEMINI -> "Gemini"
            else -> "Azure Speech"
        }
    }
    val description = when {
        mode == StepMode.OFF -> "Vybrat model nebo službu"
        !ready -> "V telefonu · stáhnout model"
        !connected -> "Cloud · připojit službu"
        mode == StepMode.LOCAL -> "V telefonu · offline"
        else -> "Cloud"
    }
    SectionTitle(label(transcript))
    Panel(Modifier.clickable(role = Role.Button, onClick = open)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val cloud = mode == StepMode.CLOUD
            val colors = MaterialTheme.colorScheme
            Icon(
                when (mode) {
                    StepMode.CLOUD -> AppIcons.Cloud
                    StepMode.LOCAL -> AppIcons.Smartphone
                    StepMode.OFF -> AppIcons.Close
                }, null, Modifier.background(if (cloud) colors.primaryContainer else colors.surfaceContainerHighest, CircleShape)
                    .padding(8.dp).size(22.dp), tint = if (cloud) colors.primary else colors.onSurface,
            )
            Column(Modifier.weight(1f)) { ChoiceText(name, description) }
            Icon(AppIcons.Chevron, null, tint = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun ChoiceText(name: String, description: String) {
    Text(name, style = MaterialTheme.typography.titleMedium)
    Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Option(name: String, description: String, selected: Boolean, action: String? = null, select: () -> Unit) {
    Panel(Modifier.selectable(selected, role = Role.RadioButton, onClick = select), selected) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            RadioButton(selected, onClick = null)
            Column(Modifier.weight(1f)) { ChoiceText(name, description) }
            if (action != null) Text(action, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** Nový příjemce vyžaduje samostatné zapnutí automatiky. */
internal fun AzureSettings.selectProcessing(transcript: Boolean, change: (AzureSettings) -> AzureSettings): AzureSettings {
    val next = change(this)
    return when {
        next == this -> this
        transcript -> next.copy(autoTranscribe = false)
        else -> next.copy(autoSummary = false)
    }
}

@Composable
fun ProcessingPicker(container: AppContainer, transcript: Boolean, open: (SettingsPage) -> Unit, back: () -> Unit) {
    val store = container.azureStore
    val settings = store.settings.collectAsStateWithLifecycle(null).value ?: return
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val mode = if (transcript) settings.transcriptMode else settings.summaryMode
    val current = if (transcript) settings.transcriptModel else settings.summaryModel
    var download by rememberSaveable { mutableStateOf<Model?>(null) }
    fun choose(change: (AzureSettings) -> AzureSettings) {
        scope.launch {
            store.update { old -> old.selectProcessing(transcript, change) }
            back()
        }
    }
    fun local(model: Model) = choose {
        if (transcript) it.copy(transcriptMode = StepMode.LOCAL, transcriptModel = model)
        else it.copy(summaryMode = StepMode.LOCAL, summaryModel = model)
    }
    download?.let { model ->
        BackHandler { download = null }
        ModelDownload(model, { local(model) }, { download = null })
        return
    }
    FormPage(label(transcript), back) {
        Column(Modifier.selectableGroup()) {
            SectionTitle("V telefonu")
            val models = offeredModels(transcript)
            for (model in if (current in models) models else models + current) {
                val ready = model.isReady()
                Option(model.title, "${model.description} · ${model.ramLabel} RAM",
                    mode == StepMode.LOCAL && current == model,
                    if (ready) null else if (model.offered) "Stáhnout" else "Správa") {
                    if (ready && model.fits(context)) local(model) else download = model
                }
            }
            SectionTitle("Cloud")
            val azure = settings.isConfigured
            val selectedCloud = mode == StepMode.CLOUD
            if (transcript) {
                Option("Azure Speech", "Asi 0,10 USD za hodinu", selectedCloud && settings.transcriptService == TranscriptService.AZURE,
                    if (azure) null else "Připojit") {
                    if (!azure) open(SettingsPage.AZURE)
                    else choose { it.copy(transcriptMode = StepMode.CLOUD, transcriptService = TranscriptService.AZURE) }
                }
                Option("Gemini", "Asi 0,19 USD za hodinu. Od 15 minut přebírá přepis Azure.",
                    selectedCloud && settings.transcriptService == TranscriptService.GEMINI,
                    if (settings.geminiKey.isEmpty()) "Připojit" else null) {
                    if (settings.geminiKey.isEmpty()) open(SettingsPage.GEMINI)
                    else choose { it.copy(transcriptMode = StepMode.CLOUD, transcriptService = TranscriptService.GEMINI) }
                }
            } else {
                Option("GPT-6 Luna", "OpenAI · vlastní API klíč", selectedCloud && settings.usesLuna,
                    if (settings.openAiKey.isEmpty()) "Připojit" else null) {
                    if (settings.openAiKey.isEmpty()) open(SettingsPage.OPENAI)
                    else choose { it.copy(summaryMode = StepMode.CLOUD, summaryService = SummaryService.LUNA) }
                }
                Option("Azure", settings.deployment, selectedCloud && !settings.usesLuna, if (azure) null else "Připojit") {
                    if (!azure) open(SettingsPage.AZURE)
                    else choose { it.copy(summaryMode = StepMode.CLOUD, summaryService = SummaryService.AZURE) }
                }
            }
            Spacer(Modifier.height(12.dp))
            Option("Vypnuto", if (transcript) "Jen nahrávat" else "Bez shrnutí a úkolů", mode == StepMode.OFF) {
                choose { if (transcript) it.copy(transcriptMode = StepMode.OFF) else it.copy(summaryMode = StepMode.OFF) }
            }
        }
        Explanation(if (transcript) "Cloudová služba dostane nahrávku hovoru." else "Pro cloudové shrnutí se odesílá text přepisu bez nahrávky.")
        if (!transcript && settings.openAiKey.isNotEmpty()) SettingRow("Spravovat klíč OpenAI", null, onClick = { open(SettingsPage.OPENAI) })
        if (transcript && settings.geminiKey.isNotEmpty()) SettingRow("Spravovat klíč Gemini", null, onClick = { open(SettingsPage.GEMINI) })
        if (settings.isConfigured) SettingRow("Spravovat Azure", null, onClick = { open(SettingsPage.AZURE) })
    }
}
