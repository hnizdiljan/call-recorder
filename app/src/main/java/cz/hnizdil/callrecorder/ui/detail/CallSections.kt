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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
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
import cz.hnizdil.callrecorder.ui.components.ActionText
import cz.hnizdil.callrecorder.ui.components.AppIcons
import cz.hnizdil.callrecorder.ui.components.EDGE
import cz.hnizdil.callrecorder.ui.components.TimeCode
import cz.hnizdil.callrecorder.ui.formatDuration
import cz.hnizdil.callrecorder.ui.qualityWarning
import cz.hnizdil.callrecorder.ui.tasks.TaskRow
import java.time.LocalDate

/** Co se s hovorem děje a co s tím jde udělat. [action] null = stačí počkat nebo není co dělat. */
data class Progress(val text: String, val working: Boolean = false, val failed: Boolean = false, val action: Action? = null)

enum class Action(val label: String) {
    TRANSCRIBE("Přepsat a shrnout"), TRANSCRIBE_ONLY("Přepsat"), TRANSCRIBE_PRIVATE("Přesto přepsat a shrnout"), SUMMARIZE("Shrnout"), RETRY_TRANSCRIPT("Zkusit znovu"), RETRY_SUMMARY("Zkusit znovu")
}

/** Null, když je hovor hotový. */
fun progress(
    call: CallEntity, hasTranscript: Boolean, hasSummary: Boolean, transcribes: Boolean = true, inPhone: Boolean = false,
    summarizes: Boolean = true,
): Progress? {
    if (call.status != CallStatus.RECORDED) return when (call.status) {
        CallStatus.RECORDING -> Progress("Hovor se právě nahrává", working = true)
        CallStatus.FINALIZING -> Progress("Nahrávka se připravuje", working = true)
        else -> null // chybu nahrávky ukazuje hlavička
    }
    if (!transcribes) return Progress("Hovor zůstává jen v telefonu").takeIf { call.localOnly }
    return when {
        call.transcriptStatus == StepStatus.QUEUED ->
            Progress(call.transcriptError?.let { "$it, zkusím to znovu" } ?: "Čeká na přepis", working = true)
        call.transcriptStatus == StepStatus.RUNNING -> Progress("Přepisuje se", working = true)
        call.transcriptStatus == StepStatus.FAILED ->
            Progress("Přepis se nepodařil: ${call.transcriptError.orEmpty()}", failed = true, action = Action.RETRY_TRANSCRIPT)
        call.summaryStatus == StepStatus.QUEUED ->
            Progress(call.summaryError?.let { "$it, zkusím to znovu" } ?: "Čeká na shrnutí", working = true)
        call.summaryStatus == StepStatus.RUNNING -> Progress("Shrnuje se", working = true)
        call.summaryStatus == StepStatus.FAILED ->
            Progress("Shrnutí se nepodařilo: ${call.summaryError.orEmpty()}", failed = true, action = Action.RETRY_SUMMARY)
        hasSummary -> null
        // Přepis v telefonu jde i bez Azure, shrnutí ne; tlačítko by jen skončilo chybou.
        hasTranscript -> Progress("Hovor zatím nemá shrnutí", action = Action.SUMMARIZE).takeIf { summarizes }
        call.transcriptStatus == StepStatus.DONE -> Progress("V nahrávce nebyla rozpoznaná žádná řeč")
        // Přepis v telefonu hovor nikam neposílá, varování by nedávalo smysl.
        call.localOnly && !inPhone -> Progress("Hovor zůstává jen v telefonu", action = Action.TRANSCRIBE_PRIVATE)
        else -> Progress("Hovor zatím není přepsaný", action = if (summarizes) Action.TRANSCRIBE else Action.TRANSCRIBE_ONLY)
    }
}

fun LazyListScope.state(
    call: CallEntity, levels: List<Int>?, hasTranscript: Boolean, hasSummary: Boolean, transcribes: Boolean, inPhone: Boolean, summarizes: Boolean,
    onTranscribe: () -> Unit, onSummarize: () -> Unit, onRetry: (() -> Unit)?,
) {
    val warnings = listOfNotNull(call.errorMessage, call.qualityWarning(levels))
    items(warnings, key = { "warning-$it" }) { Warning(it, Modifier.padding(horizontal = EDGE, vertical = 8.dp)) }
    if (onRetry != null) item(key = "retry") {
        Button(onRetry, Modifier.padding(horizontal = EDGE)) { Text("Zpracovat nahrávku znovu") }
    }
    val now = progress(call, hasTranscript, hasSummary, transcribes, inPhone, summarizes) ?: return
    item(key = "progress") {
        Column(
            Modifier.padding(horizontal = EDGE, vertical = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (now.failed) Warning(now.text) else Text(now.text, style = MaterialTheme.typography.bodyLarge)
            if (now.working) LinearProgressIndicator(Modifier.fillMaxWidth())
            now.action?.let { action ->
                val transcribes = action != Action.SUMMARIZE && action != Action.RETRY_SUMMARY
                Button(if (transcribes) onTranscribe else onSummarize) { Text(action.label) }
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
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Icon(AppIcons.Spark, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                Text("Shrnutí", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            }
            Text(summary.summary, style = MaterialTheme.typography.bodyLarge)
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
        Surface(Modifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 8.dp), shape = MaterialTheme.shapes.large, color = Color(0xFF2C2421)) {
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
    phrases: List<PhraseEntity>, who: String, active: State<Int>, onPlayFrom: ((Long) -> Unit)?,
    knowsSpeakers: Boolean, canExpand: () -> Boolean, onExpand: () -> Unit,
) {
    if (phrases.isEmpty()) return
    item(key = "transcript-title") {
        Row(Modifier.fillMaxWidth().padding(start = EDGE, end = EDGE, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Přepis", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            if (phrases.size > 8 && canExpand()) ActionText("Celý přepis ›", onClick = onExpand)
        }
    }
    itemsIndexed(phrases, key = { _, phrase -> phrase.id }) { index, phrase ->
        val isActive = active.value == index
        val scheme = MaterialTheme.colorScheme
        val line = if (!knowsSpeakers || phrase.isMe) scheme.outline else scheme.primary
        Column(
            Modifier.fillMaxWidth()
                .then(if (onPlayFrom == null) Modifier else Modifier.clickable(onClickLabel = "Přehrát od této věty") { onPlayFrom(phrase.startMs) })
                .background(if (isActive) scheme.secondaryContainer else Color.Transparent)
                .padding(horizontal = EDGE, vertical = 7.dp)
                .drawBehind { drawLine(line, Offset.Zero, Offset(0f, size.height), 2.dp.toPx()) }
                .padding(start = 12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (knowsSpeakers) Text(if (phrase.isMe) "Já" else who, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleSmall,
                    color = if (phrase.isMe) scheme.onSurface else scheme.primary)
                TimeCode(formatDuration((phrase.startMs / 1000).toInt()))
            }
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
