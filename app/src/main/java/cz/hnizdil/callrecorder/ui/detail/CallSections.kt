package cz.hnizdil.callrecorder.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.data.PhraseEntity
import cz.hnizdil.callrecorder.data.StepStatus
import cz.hnizdil.callrecorder.data.SummaryEntity
import cz.hnizdil.callrecorder.data.TaskEntity
import cz.hnizdil.callrecorder.data.TaskOwner
import cz.hnizdil.callrecorder.local.Model
import cz.hnizdil.callrecorder.processing.usesGemini
import cz.hnizdil.callrecorder.settings.AzureSettings
import cz.hnizdil.callrecorder.settings.StepMode
import cz.hnizdil.callrecorder.ui.settings.SettingsPage
import cz.hnizdil.callrecorder.ui.components.AppIcons
import cz.hnizdil.callrecorder.ui.components.EDGE
import cz.hnizdil.callrecorder.ui.components.SectionTitle
import cz.hnizdil.callrecorder.ui.qualityWarning
import cz.hnizdil.callrecorder.ui.tasks.TaskRow
import java.time.LocalDate

/** Co se s hovorem děje a co s tím jde udělat. [action] null = stačí počkat nebo není co dělat. */
data class Progress(val text: String, val working: Boolean = false, val failed: Boolean = false, val action: Action? = null)

enum class Action(val label: String) {
    TRANSCRIBE("Přepsat hovor"), SUMMARIZE("Vytvořit shrnutí"),
    RETRY_TRANSCRIPT("Zopakovat přepis"), RETRY_SUMMARY("Zopakovat shrnutí")
}

/** Null, když je hovor hotový. */
fun progress(
    call: CallEntity, hasTranscript: Boolean, hasSummary: Boolean, transcribes: Boolean = true,
    summarizes: Boolean = true,
): Progress? {
    if (call.status != CallStatus.RECORDED) return when (call.status) {
        CallStatus.RECORDING -> Progress("Hovor se právě nahrává", working = true)
        CallStatus.FINALIZING -> Progress("Nahrávka se připravuje", working = true)
        else -> null // chybu nahrávky ukazuje hlavička
    }
    if (!transcribes && (!hasTranscript || !summarizes)) return Progress("Hovor zůstává jen v telefonu").takeIf { call.localOnly }
    return when {
        call.transcriptStatus == StepStatus.QUEUED ->
            Progress(call.transcriptError?.let { "$it, zkusím to znovu" } ?: "Čeká na přepis", working = true)
        call.transcriptStatus == StepStatus.RUNNING -> Progress("Přepisuje se", working = true)
        transcribes && call.transcriptStatus == StepStatus.FAILED ->
            Progress("Přepis se nepodařil: ${call.transcriptError.orEmpty()}", failed = true, action = Action.RETRY_TRANSCRIPT)
        call.summaryStatus == StepStatus.QUEUED ->
            Progress(call.summaryError?.let { "$it, zkusím to znovu" } ?: "Čeká na shrnutí", working = true)
        call.summaryStatus == StepStatus.RUNNING -> Progress("Shrnuje se", working = true)
        summarizes && call.summaryStatus == StepStatus.FAILED ->
            Progress("Shrnutí se nepodařilo: ${call.summaryError.orEmpty()}", failed = true, action = Action.RETRY_SUMMARY)
        hasSummary -> null
        hasTranscript -> Progress("Hovor zatím nemá shrnutí", action = Action.SUMMARIZE).takeIf { summarizes }
        call.transcriptStatus == StepStatus.DONE -> Progress("V nahrávce nebyla rozpoznaná žádná řeč")
        else -> Progress("Hovor zatím není přepsaný", action = Action.TRANSCRIBE)
    }
}

internal data class ProcessingOption(val description: String, val setup: SettingsPage? = null, val oneShot: Boolean = false)

internal fun processingOption(
    call: CallEntity, settings: AzureSettings, transcript: Boolean, ready: (Model) -> Boolean,
): ProcessingOption {
    val step = if (transcript) "přepis" else "shrnutí"
    val mode = if (transcript) settings.transcriptMode else settings.summaryMode
    if (mode == StepMode.OFF) return ProcessingOption("Pro $step vyberte způsob zpracování.", SettingsPage.PROCESSING)
    val oneShot = call.localOnly && mode == StepMode.CLOUD
    val local = mode == StepMode.LOCAL || oneShot
    val model = if (transcript) settings.transcriptModel else settings.summaryModel
    val gemini = transcript && usesGemini(settings, call.durationSec)
    val description = when {
        local && !ready(model) -> return ProcessingOption("Pro $step stáhněte model ${model.title}.", SettingsPage.MODELS)
        oneShot -> "Jen pro tento soukromý hovor · v telefonu · ${model.title}"
        local -> "V telefonu · ${model.title}"
        transcript && !settings.canTranscribe -> return ProcessingOption("Připojte službu pro přepis.", SettingsPage.PROCESSING)
        gemini -> "Nahrávku zpracuje Google Gemini."
        !transcript && settings.usesLuna -> if (settings.canSummarize) "Přepis zpracuje OpenAI · GPT-6 Luna."
            else return ProcessingOption("Připojte OpenAI pro shrnutí.", SettingsPage.OPENAI)
        !settings.isConfigured -> return ProcessingOption("Pro $step vyberte místní model nebo připojte službu.", SettingsPage.PROCESSING)
        transcript -> "Nahrávku zpracuje Azure."
        else -> "Přepis zpracuje Azure."
    }
    if (!transcript || !settings.shouldAutoSummarize(call.localOnly)) {
        return ProcessingOption(description, oneShot = oneShot)
    }
    val summary = when {
        !settings.localSummary -> "Přepis se automaticky odešle do ${settings.summaryService.label} ke shrnutí."
        !ready(settings.summaryModel) -> "Automatické shrnutí se nespustí. Chybí model ${settings.summaryModel.title}."
        else -> "Shrnutí pak automaticky vytvoří telefon."
    }
    return ProcessingOption("$description\n$summary", oneShot = oneShot)
}

internal fun LazyListScope.state(
    call: CallEntity, hasTranscript: Boolean, hasSummary: Boolean,
    transcribes: Boolean, summarizes: Boolean,
    transcriptOption: ProcessingOption?, summaryOption: ProcessingOption?, onSettings: (SettingsPage) -> Unit,
    onTranscribe: () -> Unit, onSummarize: () -> Unit, onRetry: (() -> Unit)?,
) {
    val warnings = listOfNotNull(call.errorMessage, call.qualityWarning)
    items(warnings, key = { "warning-$it" }) { Warning(it, Modifier.padding(horizontal = EDGE, vertical = 8.dp)) }
    if (onRetry != null) item(key = "retry") {
        Button(onRetry, Modifier.padding(horizontal = EDGE)) { Text("Zpracovat nahrávku znovu") }
    }
    val now = progress(call, hasTranscript, hasSummary, transcribes, summarizes) ?: return
    item(key = "progress") {
        Column(
            Modifier.padding(horizontal = EDGE, vertical = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (now.failed) Warning(now.text) else Text(now.text, style = MaterialTheme.typography.bodyLarge)
            if (now.working) LinearProgressIndicator(Modifier.fillMaxWidth())
            now.action?.let { action ->
                val transcribes = action != Action.SUMMARIZE && action != Action.RETRY_SUMMARY
                val option = (if (transcribes) transcriptOption else summaryOption) ?: return@let
                Text(option.description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val page = option.setup
                if (page != null) {
                    Button({ onSettings(page) }) { Text(if (page == SettingsPage.MODELS) "Místní modely" else "Nastavit zpracování") }
                } else {
                    Button(if (transcribes) onTranscribe else onSummarize) { Text(if (!option.oneShot) action.label else if (transcribes) "Přepsat v telefonu" else "Shrnout v telefonu") }
                }
            }
        }
    }
}

@Composable
private fun Warning(text: String, modifier: Modifier = Modifier) = Row(modifier, verticalAlignment = Alignment.CenterVertically) {
    Icon(AppIcons.Warning, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.error)
    Text(text, Modifier.padding(start = 10.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
}

fun LazyListScope.summary(summary: SummaryEntity) = item(key = "summary") {
    SelectionContainer {
        Column(Modifier.padding(start = EDGE, end = EDGE, top = 14.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(summary.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
            Text(summary.summary, style = MaterialTheme.typography.bodyLarge)
            Text("Částky, termíny a úkoly si ověřte v nahrávce.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            summary.keyPoints.forEach { point ->
                Row {
                    Text("•", Modifier.padding(end = 10.dp), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
                    Text(point, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

fun LazyListScope.tasks(tasks: List<TaskEntity>, who: String, today: LocalDate, onCalendar: (TaskEntity) -> Unit, onDone: (Long, Boolean) -> Unit) {
    if (tasks.isEmpty()) return
    item(key = "tasks") {
        Surface(Modifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 8.dp), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.padding(horizontal = 4.dp, vertical = 4.dp)) {
                for (task in tasks) key(task.id) {
                    val owner = when (task.owner) {
                        TaskOwner.ME -> "Vy"
                        TaskOwner.OTHER -> who
                        TaskOwner.UNKNOWN -> "Není jasné, čí"
                    }
                    TaskRow(task, owner, today, onDone = { onDone(task.id, it) }, onCalendar = { onCalendar(task) })
                }
            }
        }
    }
}

/** Pořadí věty, která v čase [positionMs] zní nebo naposledy zazněla; -1 před první větou. */
fun activePhrase(phrases: List<PhraseEntity>, positionMs: Long): Int {
    var low = 0
    var high = phrases.size
    while (low < high) {
        val middle = (low + high) / 2
        if (phrases[middle].startMs <= positionMs) low = middle + 1 else high = middle
    }
    return low - 1
}

/** Věty přepisu; klepnutí přehraje nahrávku od nich. Dlouhý hovor jich má tisíce, proto jsou přímo položkami seznamu. */
fun LazyListScope.transcript(
    phrases: List<PhraseEntity>, who: String, active: State<Int>, knowsSpeakers: Boolean = true, onPlayFrom: (Long) -> Unit,
) {
    if (phrases.isEmpty()) return
    item(key = "transcript-title") { SectionTitle("Přepis", strong = true) }
    itemsIndexed(phrases, key = { _, phrase -> phrase.id }) { index, phrase ->
        // Bez rozlišených mluvčích je přepis jeden souvislý text, jméno by lhalo.
        val changedSpeaker = knowsSpeakers && (index == 0 || phrases[index - 1].isMe != phrase.isMe)
        val isActive = active.value == index
        Column(
            Modifier.fillMaxWidth()
                .clickable(onClickLabel = "Přehrát od této věty") { onPlayFrom(phrase.startMs) }
                .background(if (isActive) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                .padding(start = EDGE, end = EDGE, top = if (changedSpeaker) 12.dp else 2.dp, bottom = 2.dp),
        ) {
            if (changedSpeaker) Text(
                if (phrase.isMe) "Já" else who, style = MaterialTheme.typography.bodyLarge,
                color = if (phrase.isMe) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary,
            )
            Text(
                phrase.shownText, style = MaterialTheme.typography.bodyLarge,
                color = if (isActive) MaterialTheme.colorScheme.onSecondaryContainer else Color.Unspecified,
            )
            // Oprava je odhad modelu, proto je vidět i to, co rozpoznávání slyšelo.
            val note = if (phrase.uncertain) "Nejisté místo, raději si ho poslechněte" else phrase.correctedText?.let { "Slyšeno: ${phrase.text}" }
            if (note != null) Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
