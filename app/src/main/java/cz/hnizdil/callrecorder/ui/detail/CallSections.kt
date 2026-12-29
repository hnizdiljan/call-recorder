package cz.hnizdil.callrecorder.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material3.TextButton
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
import cz.hnizdil.callrecorder.data.ContactDetails
import cz.hnizdil.callrecorder.data.PhraseEntity
import cz.hnizdil.callrecorder.data.StepStatus
import cz.hnizdil.callrecorder.data.SummaryEntity
import cz.hnizdil.callrecorder.data.TaskEntity
import cz.hnizdil.callrecorder.data.TaskOwner
import cz.hnizdil.callrecorder.data.mayRead
import cz.hnizdil.callrecorder.i18n.mark
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.settings.SummaryService
import cz.hnizdil.callrecorder.settings.account
import cz.hnizdil.callrecorder.ui.components.ActionText
import cz.hnizdil.callrecorder.ui.components.AppIcons
import cz.hnizdil.callrecorder.ui.components.EDGE
import cz.hnizdil.callrecorder.ui.components.Panel
import cz.hnizdil.callrecorder.ui.components.TimeCode
import cz.hnizdil.callrecorder.ui.formatDuration
import cz.hnizdil.callrecorder.ui.qualityWarning
import cz.hnizdil.callrecorder.ui.tasks.TaskRow
import cz.hnizdil.callrecorder.ui.warmCard
import java.time.LocalDate

/** Co se s hovorem děje a co s tím jde udělat. [action] null = stačí počkat nebo není co dělat. */
data class Progress(val text: String, val working: Boolean = false, val failed: Boolean = false, val action: Action? = null)

enum class Action(private val czech: String) {
    TRANSCRIBE(mark("Přepsat a shrnout")), TRANSCRIBE_ONLY(mark("Přepsat")), TRANSCRIBE_PRIVATE(mark("Přesto přepsat")), SUMMARIZE(mark("Shrnout")), SUMMARIZE_PRIVATE(mark("Přesto shrnout")),
    RETRY_TRANSCRIPT(mark("Zkusit znovu")), RETRY_SUMMARY(mark("Zkusit znovu")), SET_UP(mark("Nastavit"));

    val label: String get() = tr(czech)
}

/** Co přesně odejde z telefonu, když uživatel povolí zpracování soukromého hovoru. */
fun sendingText(action: Action, gemini: Boolean, summary: SummaryService = SummaryService.AZURE): String = when {
    action == Action.SUMMARIZE_PRIVATE && summary == SummaryService.OPENAI ->
        tr("Text přepisu se pošle do OpenAI ke shrnutí. Jméno ani číslo z kontaktů se k němu nepřidá.")
    action == Action.SUMMARIZE_PRIVATE -> tr("Text přepisu a jméno nebo číslo kontaktu se pošlou do Azure ke shrnutí.")
    summary.account == null -> tr("Nahrávka a jméno kontaktu se pošlou {0} k přepsání.", if (gemini) tr("Googlu") else tr("do Azure"))
    summary == SummaryService.OPENAI -> tr("Nahrávka a jméno kontaktu se pošlou {0} k přepsání, text přepisu do OpenAI ke shrnutí.", if (gemini) tr("Googlu") else tr("do Azure"))
    gemini -> tr("Nahrávka a jméno kontaktu se pošlou Googlu k přepsání, text přepisu se jménem nebo číslem do Azure ke shrnutí.")
    else -> tr("Nahrávka a jméno nebo číslo kontaktu se pošlou do Azure k přepsání a shrnutí.")
} + tr(" Vrátit to nejde.")

/** Null, když je hovor hotový. */
fun progress(
    call: CallEntity, hasTranscript: Boolean, hasSummary: Boolean, transcribes: Boolean = true, inPhone: Boolean = false,
    summarizes: Boolean = true, waitsForCharger: Boolean = false, canTranscribe: Boolean = true, mayHear: Boolean = inPhone || !call.localOnly,
    summaryService: SummaryService = SummaryService.AZURE, keyRejected: Boolean = false, serviceRejected: Boolean = false,
): Progress? {
    val summaryInPhone = summaryService == SummaryService.LOCAL
    // Text soukromého hovoru by odešel do služby, nejdřív se zeptat.
    val mustAsk = !call.mayRead(summaryService)
    if (call.status != CallStatus.RECORDED) return when (call.status) {
        CallStatus.RECORDING -> Progress(tr("Hovor se právě nahrává"), working = true)
        CallStatus.FINALIZING -> Progress(tr("Nahrávka se připravuje"), working = true)
        else -> null // chybu nahrávky ukazuje hlavička
    }
    // Bez připojené služby nebo modelu by každé tlačítko skončilo chybou.
    val setUp = if (serviceRejected) tr("Služba pro přepis odmítla klíč. Opravte ho v nastavení.") else if (inPhone) tr("Pro přepis stáhněte model do telefonu nebo připojte Azure.") else tr("Pro přepis připojte Azure nebo stáhněte model do telefonu.")
    if (!transcribes) return Progress(tr("Hovor zůstává jen v telefonu")).takeIf { call.localOnly }
    return when {
        call.transcriptStatus == StepStatus.QUEUED ->
            Progress(
                call.transcriptError?.let { tr("{0}, zkusím to znovu", it) }
                    ?: when {
                        inPhone && !canTranscribe -> tr("Přepíše se, až se stáhne model")
                        inPhone && waitsForCharger -> tr("Přepíše se, až bude telefon nabíjet")
                        else -> tr("Čeká na přepis")
                    },
                // Do služby bez připojení čeká jen ruční pokus v telefonu, tomu nic nechybí.
                working = canTranscribe || !inPhone, action = if (canTranscribe || !inPhone) null else Action.SET_UP,
            )
        call.transcriptStatus == StepStatus.RUNNING -> Progress(tr("Přepisuje se"), working = true)
        call.transcriptStatus == StepStatus.FAILED && !canTranscribe ->
            Progress(tr("Přepis se nepodařil: {0}", call.transcriptError.orEmpty()), failed = true, action = Action.SET_UP)
        call.transcriptStatus == StepStatus.FAILED ->
            Progress(tr("Přepis se nepodařil: {0}", call.transcriptError.orEmpty()), failed = true, action = if (mayHear) Action.RETRY_TRANSCRIPT else Action.TRANSCRIBE_PRIVATE)
        call.summaryStatus == StepStatus.QUEUED ->
            Progress(
                call.summaryError?.let { tr("{0}, zkusím to znovu", it) }
                    ?: when {
                        summaryInPhone && !summarizes -> tr("Shrne se, až se stáhne model")
                        summaryInPhone && waitsForCharger -> tr("Shrne se, až bude telefon nabíjet")
                        else -> tr("Čeká na shrnutí")
                    },
                working = summarizes || !summaryInPhone, action = if (summarizes || !summaryInPhone) null else Action.SET_UP,
            )
        call.summaryStatus == StepStatus.RUNNING -> Progress(tr("Shrnuje se"), working = true)
        call.summaryStatus == StepStatus.FAILED && summaryService != SummaryService.NONE && !summarizes ->
            Progress(if (summaryInPhone) tr("Pro shrnutí stáhněte model do telefonu.") else if (summaryService == SummaryService.OPENAI) tr("Pro shrnutí připojte OpenAI.") else tr("Pro shrnutí připojte Azure."), failed = true, action = Action.SET_UP)
        call.summaryStatus == StepStatus.FAILED && summarizes ->
            Progress(tr("Shrnutí se nepodařilo: {0}", call.summaryError.orEmpty()), failed = true, action = if (keyRejected) Action.SET_UP else if (mustAsk) Action.SUMMARIZE_PRIVATE else Action.RETRY_SUMMARY)
        hasSummary -> null
        hasTranscript && !summarizes && !summaryInPhone && summaryService != SummaryService.NONE ->
            Progress(tr("Shrnutí a úkoly nemá kdo připravit. Vyberte to v nastavení."), action = Action.SET_UP)
        // Kdo shrnutí nemá odkud vzít, tomu by tlačítko jen skončilo chybou.
        hasTranscript -> Progress(tr("Hovor zatím nemá shrnutí"), action = if (mustAsk) Action.SUMMARIZE_PRIVATE else Action.SUMMARIZE).takeIf { summarizes }
        call.transcriptStatus == StepStatus.DONE -> Progress(tr("V nahrávce nebyla rozpoznaná žádná řeč"))
        // Přepis v telefonu hovor nikam neposílá, varování by nedávalo smysl.
        !canTranscribe -> Progress(setUp, action = Action.SET_UP)
        !mayHear -> Progress(tr("Hovor zůstává jen v telefonu"), action = Action.TRANSCRIBE_PRIVATE)
        else -> Progress(tr("Hovor zatím není přepsaný"), action = if (summarizes && !mustAsk) Action.TRANSCRIBE else Action.TRANSCRIBE_ONLY)
    }
}

fun LazyListScope.state(
    call: CallEntity, levels: List<Int>?, hasTranscript: Boolean, hasSummary: Boolean, transcribes: Boolean, inPhone: Boolean, summarizes: Boolean,
    onTranscribe: () -> Unit, onSummarize: () -> Unit, onRetry: (() -> Unit)?, waitsForCharger: Boolean = false, canTranscribe: Boolean = true, mayHear: Boolean = true,
    onSetUp: () -> Unit = {}, onPrivate: (Action) -> Unit = {}, summaryService: SummaryService = SummaryService.AZURE, keyRejected: Boolean = false, serviceRejected: Boolean = false,
) {
    val warnings = listOfNotNull(call.errorMessage, call.qualityWarning(levels))
    items(warnings, key = { "warning-$it" }) { Warning(it, Modifier.padding(horizontal = EDGE, vertical = 8.dp)) }
    if (onRetry != null) item(key = "retry") {
        Button(onRetry, Modifier.padding(horizontal = EDGE)) { Text(tr("Zpracovat nahrávku znovu")) }
    }
    val now = progress(call, hasTranscript, hasSummary, transcribes, inPhone, summarizes, waitsForCharger, canTranscribe, mayHear, summaryService, keyRejected, serviceRejected) ?: return
    item(key = "progress") {
        Column(
            Modifier.padding(horizontal = EDGE, vertical = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (now.failed) Warning(now.text) else Text(now.text, style = MaterialTheme.typography.bodyLarge)
            if (now.working) LinearProgressIndicator(Modifier.fillMaxWidth())
            now.action?.let { action ->
                val run: () -> Unit = when (action) {
                    Action.SET_UP -> onSetUp
                    Action.TRANSCRIBE_PRIVATE, Action.SUMMARIZE_PRIVATE -> { { onPrivate(action) } }
                    Action.SUMMARIZE, Action.RETRY_SUMMARY -> onSummarize
                    Action.TRANSCRIBE, Action.TRANSCRIBE_ONLY, Action.RETRY_TRANSCRIPT -> onTranscribe
                }
                Button(run) { Text(action.label) }
            }
        }
    }
}

@Composable
private fun Warning(text: String, modifier: Modifier = Modifier) = Row(modifier, verticalAlignment = Alignment.CenterVertically) {
    Icon(AppIcons.Warning, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.error)
    Text(text, Modifier.padding(start = 10.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
}

/** Návrh nového kontaktu z neznámého čísla; uloží ho až uživatel v kontaktech. */
fun LazyListScope.contact(details: ContactDetails, onDismiss: () -> Unit, onCreate: () -> Unit) = item(key = "contact") {
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(AppIcons.Person, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
            Text(tr("Uložit do kontaktů?"), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        }
        SelectionContainer {
            Column(Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                contactLines(details).forEachIndexed { i, line ->
                    Text(
                        line, style = if (i == 0) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
                        color = if (i == 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        FlowRow(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.End) {
            TextButton(onDismiss) { Text(tr("Nenabízet")) }
            TextButton(onCreate) { Text(tr("Vytvořit kontakt")) }
        }
    }
}

/** Co se do kontaktu předvyplní, jméno první. */
internal fun contactLines(details: ContactDetails): List<String> = listOfNotNull(
    details.title,
    listOfNotNull(details.jobTitle, details.company.takeIf { details.name != null }).joinToString(", ").ifEmpty { null },
    details.phone, details.email, details.address, details.note,
)

fun LazyListScope.summary(summary: SummaryEntity) = item(key = "summary") {
    SelectionContainer {
        Column(Modifier.padding(start = EDGE, end = EDGE, top = 14.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Icon(AppIcons.Spark, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                Text(tr("Shrnutí"), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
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
        Surface(Modifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 8.dp), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.warmCard) {
            Column(Modifier.padding(horizontal = 4.dp, vertical = 4.dp)) {
                for (task in tasks) key(task.id) {
                    val owner = when (task.owner) {
                        TaskOwner.ME -> tr("Vy")
                        TaskOwner.OTHER -> who
                        TaskOwner.UNKNOWN -> tr("Není jasné, čí")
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
        // Výška je stejná s tlačítkem i bez něj. Jinak by nadpis na horním okraji měnil výšku pořád dokola a přepis by se cukal.
        Row(Modifier.fillMaxWidth().padding(start = EDGE, end = EDGE, top = 6.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(tr("Přepis"), Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            if (phrases.size > 8 && canExpand()) ActionText(tr("Celý přepis"), onClick = onExpand)
        }
    }
    itemsIndexed(phrases, key = { _, phrase -> phrase.id }) { index, phrase ->
        val isActive = active.value == index
        val scheme = MaterialTheme.colorScheme
        val line = if (!knowsSpeakers || phrase.isMe) scheme.outline else scheme.primary
        Column(
            Modifier.fillMaxWidth()
                .then(if (onPlayFrom == null) Modifier else Modifier.clickable(onClickLabel = tr("Přehrát od této věty")) { onPlayFrom(phrase.startMs) })
                .background(if (isActive) scheme.secondaryContainer else Color.Transparent)
                .padding(horizontal = EDGE, vertical = 7.dp)
                .drawBehind { drawLine(line, Offset.Zero, Offset(0f, size.height), 2.dp.toPx()) }
                .padding(start = 12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (knowsSpeakers) Text(if (phrase.isMe) tr("Já") else who, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleSmall,
                    color = if (phrase.isMe) scheme.onSurface else if (isActive) scheme.onPrimaryContainer else scheme.primary)
                TimeCode(formatDuration((phrase.startMs / 1000).toInt()))
            }
            Text(
                phrase.shownText, style = MaterialTheme.typography.bodyLarge,
                color = if (isActive) MaterialTheme.colorScheme.onSecondaryContainer else Color.Unspecified,
            )
            // Oprava je odhad modelu, proto je vidět i to, co rozpoznávání slyšelo.
            val note = if (phrase.uncertain) tr("Nejisté místo, raději si ho poslechněte") else phrase.correctedText?.let { tr("Slyšeno: {0}", phrase.text) }
            if (note != null) Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
