package cz.hnizdil.callrecorder.ui.detail

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.hnizdil.callrecorder.data.CallDirection
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.data.SpeechSegment
import cz.hnizdil.callrecorder.data.StepStatus
import cz.hnizdil.callrecorder.data.audioMimeType
import cz.hnizdil.callrecorder.data.mayRead
import cz.hnizdil.callrecorder.data.onlyMyVoice
import cz.hnizdil.callrecorder.data.speakersKnown
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.recording.AppCalls
import cz.hnizdil.callrecorder.recording.ChannelLevels
import cz.hnizdil.callrecorder.settings.MicMode
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import cz.hnizdil.callrecorder.settings.SummaryService
import cz.hnizdil.callrecorder.settings.account
import cz.hnizdil.callrecorder.ui.components.AppBar
import cz.hnizdil.callrecorder.ui.components.AppIcons
import cz.hnizdil.callrecorder.ui.components.ConfirmDialog
import cz.hnizdil.callrecorder.ui.components.Conversation
import cz.hnizdil.callrecorder.ui.components.EDGE
import cz.hnizdil.callrecorder.ui.components.EmptyState
import cz.hnizdil.callrecorder.ui.components.Explanation
import cz.hnizdil.callrecorder.ui.components.Initials
import cz.hnizdil.callrecorder.ui.components.conversation
import cz.hnizdil.callrecorder.ui.components.peaks
import cz.hnizdil.callrecorder.ui.components.rememberLevels
import cz.hnizdil.callrecorder.ui.createContact
import cz.hnizdil.callrecorder.ui.friendlyDuration
import cz.hnizdil.callrecorder.ui.label
import cz.hnizdil.callrecorder.ui.momentLabel
import cz.hnizdil.callrecorder.ui.shareAsText
import cz.hnizdil.callrecorder.ui.shareText
import cz.hnizdil.callrecorder.ui.tasks.addToCalendar
import cz.hnizdil.callrecorder.ui.tasks.rememberToday
import cz.hnizdil.callrecorder.ui.who
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Kdo je v nahrávce druhý; „Jen Skryté číslo“ by nedávalo smysl. */
private val CallEntity.otherSide: String get() = contactName ?: phoneNumber ?: tr("druhá strana")

/** Co vytvoří shrnutí znovu, a nahradí tak to současné. */
private enum class Redo { SUMMARIZE, SUMMARIZE_IN_PHONE, SWAP }

/** Vše o hovoru na jedné stránce: shrnutí, úkoly, přepis; po odrolování přehrávače zůstanou ovládací prvky dole. [startAt] je místo, na které se má otevřít. */
@Composable
fun CallDetailScreen(viewModel: CallDetailViewModel, startAt: Long?, onOpenPerson: () -> Unit, onSetUp: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val loaded by viewModel.call.collectAsStateWithLifecycle()
    val missing by viewModel.missing.collectAsStateWithLifecycle()
    val phrases by viewModel.phrases.collectAsStateWithLifecycle()
    val summary by viewModel.summary.collectAsStateWithLifecycle()
    val tasks by viewModel.tasks.collectAsStateWithLifecycle()
    val suggestion by viewModel.suggestion.collectAsStateWithLifecycle()
    val offered by viewModel.offeredContact.collectAsStateWithLifecycle()
    val transcribes by viewModel.transcribes.collectAsStateWithLifecycle()
    val inPhone by viewModel.inPhone.collectAsStateWithLifecycle()
    val waitsForCharger by viewModel.waitsForCharger.collectAsStateWithLifecycle()
    val summarizes by viewModel.summarizes.collectAsStateWithLifecycle()
    val summaryService by viewModel.summaryService.collectAsStateWithLifecycle()
    val canSummarizeInPhone by viewModel.canSummarizeInPhone.collectAsStateWithLifecycle()
    val serviceReady by viewModel.canTranscribe.collectAsStateWithLifecycle()
    val mayHear by viewModel.mayHear.collectAsStateWithLifecycle()
    val gemini by viewModel.gemini.collectAsStateWithLifecycle()
    val keyRejected by viewModel.summaryKeyRejected.collectAsStateWithLifecycle()
    val serviceRejected by viewModel.transcriptKeyRejected.collectAsStateWithLifecycle()
    val modelReady by viewModel.modelReady.collectAsStateWithLifecycle()
    val localRun by viewModel.localRun.collectAsStateWithLifecycle()
    LifecycleResumeEffect(viewModel) {
        viewModel.opened()
        onPauseOrDispose {}
    }
    val today = rememberToday()
    val call = loaded
    if (call == null) {
        Scaffold(topBar = { AppBar("", onBack) }) { padding ->
            if (missing) EmptyState(AppIcons.Phone, tr("Hovor už neexistuje"), tr("Nejspíš jste ho smazali."), Modifier.padding(padding).verticalScroll(rememberScrollState()))
        }
        return
    }
    val files by viewModel.files.collectAsStateWithLifecycle()
    val contentLoaded by viewModel.contentLoaded.collectAsStateWithLifecycle()
    val file = files.playable
    val original = files.original
    var playOriginal by rememberSaveable { mutableStateOf(false) }
    var listening by rememberSaveable { mutableStateOf(Listening.BOTH) }
    val sides = files.sides
    val playing = when {
        playOriginal && original != null -> original
        sides != null && listening != Listening.BOTH -> sides[if (listening == Listening.ME) 0 else 1]
        else -> file
    }
    val player = rememberCallPlayer(playing)
    // Pozice se mění 4× za sekundu; věty se překreslí, jen když se změní ta aktivní.
    val active = remember(player, phrases) {
        derivedStateOf { if (player == null || player.position == 0L) -1 else activePhrase(phrases, player.position) }
    }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val showName by remember { derivedStateOf { list.firstVisibleItemIndex > 0 } }
    val compact by remember {
        derivedStateOf {
            val shown = list.layoutInfo.visibleItemsInfo
            val card = shown.find { it.key == "player" }
            // Lišta zastoupí kartu, i když je její tlačítko teprve pod okrajem (telefon na šířku, dlouhý název).
            if (card == null) shown.isNotEmpty()
            else card.offset + card.size < card.size / 3 || card.offset + card.size * 9 / 10 > list.layoutInfo.viewportEndOffset
        }
    }
    var sought by rememberSaveable { mutableStateOf(startAt == null) }
    LaunchedEffect(player) {
        // Přepis se může načíst dřív než nahrávka, přehrávač se proto nastaví zvlášť.
        if (sought || startAt == null || player == null) return@LaunchedEffect
        player.seekTo(startAt)
        sought = true
    }
    var placed by rememberSaveable { mutableStateOf(startAt == null) }
    LaunchedEffect(phrases) {
        if (placed || startAt == null || phrases.isEmpty()) return@LaunchedEffect
        // Věty jsou poslední částí seznamu.
        val before = snapshotFlow { list.layoutInfo.totalItemsCount - phrases.size }.first { it > 0 }
        list.scrollToItem(before + activePhrase(phrases, startAt).coerceAtLeast(0), -list.layoutInfo.viewportSize.height / 3)
        placed = true
    }
    // Přepis se posouvá s přehrávanou větou. Kdo si odroluje jinam, toho nechá číst, dokud se k ní nevrátí.
    LaunchedEffect(player, phrases, player?.playing) {
        if (player?.playing != true) return@LaunchedEffect
        fun itemOf(phrase: Int) = list.layoutInfo.totalItemsCount - phrases.size + phrase
        var last: Int? = null
        snapshotFlow { active.value }.filter { it >= 0 }.collect { phrase ->
            val before = last
            last = phrase
            // Spuštění z karty přehrávače nahoře stránku neposune, jen z přepisu.
            val reading = if (before == null) compact else list.layoutInfo.visibleItemsInfo.any { it.index == itemOf(before) }
            if (reading) {
                // Posun prstem animaci zruší; samostatná úloha, ať se tím nezastaví i sledování.
                launch { list.animateScrollToItem(itemOf(phrase), -list.layoutInfo.viewportSize.height / 3) }
            }
        }
    }
    val lengthMs = player?.duration?.takeIf { it > 0 } ?: ((call.durationSec ?: 0) * 1000L)
    val levels = rememberLevels(call.levelsCsv)
    val waveform = remember(levels) { peaks(levels.orEmpty(), 80) }
    val fine by produceState<ChannelLevels?>(null, file) { value = file?.let { viewModel.levels(it) } }
    val direct = call.micMode == MicMode.DIRECT
    // Dvouhodinový hovor má statisíce hodnot hlasitosti, na hlavním vlákně by obrazovka cukla.
    val strip by produceState<Conversation?>(null, phrases, fine, lengthMs, levels) {
        // Proužek je jen náhrada za chybějící hlasitost.
        value = if (levels == null || levels.isNotEmpty()) null else withContext(Dispatchers.Default) {
            // U přímého záznamu ukáže, kdy kdo opravdu mluvil; věty přepisu jsou na to moc hrubé (viz SpeechStrips).
            val spoken = (if (direct) fine?.let(::speakingTimes) else null)?.takeIf { it.isNotEmpty() }
                ?: phrases.map { SpeechSegment(it.startMs, it.durationMs, it.isMe) }
            conversation(spoken, lengthMs)
        }
    }
    val withoutTranscript by viewModel.withoutTranscript.collectAsStateWithLifecycle()
    val tracks by produceState<Tracks?>(null, fine, levels, withoutTranscript) {
        value = if (withoutTranscript) withContext(Dispatchers.Default) { tracks(fine, levels.orEmpty(), direct) } else null
    }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    /** Nový přepis nahradí ten současný; true = v telefonu (pokus). */
    var confirmReplace by remember { mutableStateOf<Boolean?>(null) }
    val asksToSummarize = !call.mayRead(summaryService)
    var confirmSending by remember { mutableStateOf<Action?>(null) }
    var confirmRedo by remember { mutableStateOf<Redo?>(null) }
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val canTranscribe = call.status == CallStatus.RECORDED && file != null
    val transcribing = call.transcriptStatus == StepStatus.QUEUED || call.transcriptStatus == StepStatus.RUNNING
    fun share() = summary?.let { context.shareAsText(it.title, shareText(call.who, momentLabel(call.startedAt, LocalDate.EPOCH), it, tasks)) }

    Scaffold(
        topBar = {
            AppBar(if (showName) call.who else "", onBack) {
                IconButton(viewModel::toggleFavorite) {
                    Icon(if (call.favorite) AppIcons.Bookmarked else AppIcons.Bookmark, if (call.favorite) tr("Odebrat z oblíbených") else tr("Přidat do oblíbených"),
                        tint = if (call.favorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                }
                Menu { close ->
                    fun action(block: () -> Unit): () -> Unit = { close(); block() }
                    if (call.phoneNumber != null || call.contactName != null) DropdownMenuItem({ Text(tr("Historie s tímto člověkem")) }, action(onOpenPerson))
                    val number = call.phoneNumber
                    if (number != null && call.contactName == null && call.app == null) {
                        DropdownMenuItem({ Text(tr("Vytvořit kontakt")) }, action { context.createContact(number, suggestion?.details, call.startedAt) })
                    }
                    if (summary != null) DropdownMenuItem({ Text(tr("Sdílet shrnutí")) }, action { share() })
                    // Sdílí se vždy celý hovor, ne jen strana, která se zrovna poslouchá.
                    (if (playOriginal) original ?: file else file)?.let { f -> DropdownMenuItem({ Text(tr("Sdílet nahrávku")) }, action { context.shareAudio(f) }) }
                    if (transcribes && canTranscribe && call.transcriptStatus != StepStatus.NONE && !transcribing) {
                        val private = !mayHear
                        DropdownMenuItem({ Text(if (private) Action.TRANSCRIBE_PRIVATE.label else tr("Přepsat znovu")) }, action {
                            if (!serviceReady) onSetUp()
                            else if (private) confirmSending = Action.TRANSCRIBE_PRIVATE
                            else if (phrases.isEmpty()) viewModel.transcribe()
                            else confirmReplace = false
                        })
                    }
                    if (transcribes && !inPhone && canTranscribe && !transcribing && contentLoaded && modelReady) DropdownMenuItem({ Text(tr("Přepsat v telefonu")) }, action {
                        if (phrases.isEmpty()) viewModel.transcribeInPhone() else confirmReplace = true
                    })
                    if (phrases.isNotEmpty() && !transcribing) {
                        if (transcribes && summarizes && summary != null) DropdownMenuItem({ Text(if (asksToSummarize) Action.SUMMARIZE_PRIVATE.label else tr("Shrnout znovu")) }, action {
                            if (asksToSummarize) confirmSending = Action.SUMMARIZE_PRIVATE else confirmRedo = Redo.SUMMARIZE
                        })
                        if (transcribes && canSummarizeInPhone) DropdownMenuItem({ Text(tr("Shrnout v telefonu")) }, action {
                            if (summary == null) viewModel.summarizeInPhone() else confirmRedo = Redo.SUMMARIZE_IN_PHONE
                        })
                        if (!call.onlyMyVoice && speakersKnown(phrases, call.micMode)) DropdownMenuItem({ Text(tr("Prohodit mluvčí")) }, action {
                            if (summary != null && summarizes && !asksToSummarize) confirmRedo = Redo.SWAP else viewModel.swapSpeakers()
                        })
                    }
                    if (file != null && original != null) {
                        DropdownMenuItem({ Text(if (playOriginal) tr("Přehrávat upravený zvuk") else tr("Přehrávat původní zvuk")) }, action { playOriginal = !playOriginal; listening = Listening.BOTH })
                    }
                    DropdownMenuItem({ Text(tr("O nahrávce")) }, action { showInfo = true })
                    // Rozdělanou nahrávku ukončí „Zahodit“ v upozornění.
                    if (call.status != CallStatus.RECORDING) HorizontalDivider()
                    if (call.status != CallStatus.RECORDING) DropdownMenuItem(
                        { Text(tr("Smazat hovor")) }, action { confirmDelete = true },
                        colors = MenuDefaults.itemColors(textColor = MaterialTheme.colorScheme.error),
                    )
                }
            }
        },
        bottomBar = { if (compact && player != null) PlayerBar(player, strip, waveform, compact = true) { showInfo = true } },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), list, contentPadding = PaddingValues(bottom = 24.dp)) {
            item(key = "meta") {
                val kind = when (call.direction) {
                    CallDirection.INCOMING -> tr("Příchozí")
                    CallDirection.OUTGOING -> tr("Odchozí")
                    CallDirection.UNKNOWN -> null
                }
                val history = call.phoneNumber != null || call.contactName != null
                Row(Modifier.fillMaxWidth().then(if (history) Modifier.clickable(onClickLabel = tr("Historie s tímto člověkem"), onClick = onOpenPerson) else Modifier)
                    .padding(horizontal = EDGE, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Initials(call.contactName.orEmpty())
                    Column(Modifier.weight(1f)) {
                        Text(call.who, style = MaterialTheme.typography.titleMedium)
                        val meta = listOfNotNull(kind?.let { tr("{0} hovor", it.replaceFirstChar(Char::lowercase)) }, call.app?.let { tr("přes ") + AppCalls.label(it) }, momentLabel(call.startedAt, today),
                            friendlyDuration(call.durationSec).takeIf { player == null && it.isNotEmpty() })
                        Text(meta.joinToString(", ").replaceFirstChar(Char::uppercase), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (history) Icon(AppIcons.Chevron, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                summary?.let {
                    SelectionContainer {
                        Text(it.title, Modifier.padding(horizontal = EDGE, vertical = 8.dp).semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
                    }
                }
                if (call.status == CallStatus.RECORDED && files.loaded && file == null) {
                    Explanation(if (phrases.isEmpty()) tr("Nahrávka v telefonu není.") else tr("Nahrávka v telefonu není, přepis a úkoly zůstaly."))
                }
            }
            if (player != null) item(key = "player") { PlayerBar(player, strip, waveform) { showInfo = true } }
            if (contentLoaded) state(
                call, levels, hasTranscript = phrases.isNotEmpty(), hasSummary = summary != null, transcribes = transcribes, inPhone = inPhone, summarizes = summarizes,
                onTranscribe = { viewModel.transcribe() }, onSummarize = { viewModel.summarize() }, onSetUp = onSetUp, onPrivate = { confirmSending = it },
                onRetry = if (call.status == CallStatus.FAILED && call.wavPath != null && file != null) viewModel::retry else null,
                waitsForCharger = waitsForCharger,
                canTranscribe = serviceReady,
                summaryService = summaryService,
                mayHear = mayHear,
                keyRejected = keyRejected, serviceRejected = serviceRejected,
            )
            inPhone(localRun)
            offered?.let { details ->
                contact(details, onDismiss = viewModel::dismissContact) { call.phoneNumber?.let { context.createContact(it, details, call.startedAt) } }
            }
            summary?.let { summary(it) }
            tasks(tasks, call.who, today, onCalendar = { context.addToCalendar(it, call.who, call.startedAt) }) { id, done -> viewModel.setTaskDone(id, done) }
            if (sides != null && player != null && phrases.isNotEmpty()) item(key = "listening") {
                Speakers(call.otherSide, listening) { playOriginal = false; listening = it }
            }
            transcript(
                phrases, call.who, active, player?.let { it::playFrom },
                knowsSpeakers = speakersKnown(phrases, call.micMode),
                canExpand = {
                    list.canScrollForward && list.layoutInfo.visibleItemsInfo.firstOrNull()?.key != "transcript-title"
                },
            ) {
                scope.launch {
                    val header = list.layoutInfo.totalItemsCount - phrases.size - 1
                    list.scrollToItem(header.coerceAtLeast(0))
                }
            }
            val shownTracks = tracks
            if (shownTracks != null && player != null && call.status == CallStatus.RECORDED) trackRows(
                shownTracks, call.otherSide, if (sides == null) null else listening, position = { player.position },
                onListen = { playOriginal = false; listening = it },
            ) { player.playFrom(it) }
        }
    }
    if (showInfo) AlertDialog(
        onDismissRequest = { showInfo = false },
        title = { Text(tr("O nahrávce")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                LevelGraph(levels.orEmpty())
                Text(tr("Hlasitost po sekundách; šedě jsou tichá místa."), style = MaterialTheme.typography.bodySmall)
                Text(diagnostics(call))
                localRun?.takeIf { !it.running }?.let { Text(memoryLines(it).joinToString("\n")) }
            }
        },
        confirmButton = { TextButton({ showInfo = false }) { Text(tr("Zavřít")) } },
    )
    confirmReplace?.let { trial ->
        ConfirmDialog(
            tr("Nahradit přepis?"),
            when {
                trial -> tr("Přepis z telefonu bývá méně přesný a nahradí ten současný.")
                inPhone -> tr("Nový přepis nahradí ten současný i s opravami.")
                else -> tr("Nový přepis nahradí ten současný i s opravami a znovu se zaplatí.")
            },
            tr("Nahradit"), onDismiss = { confirmReplace = null }, danger = false,
        ) { if (trial) viewModel.transcribeInPhone() else viewModel.transcribe() }
    }
    confirmRedo?.let { redo ->
        val paid = if (redo != Redo.SUMMARIZE_IN_PHONE && summaryService.account != null) tr(" Znovu se zaplatí.") else ""
        ConfirmDialog(
            if (redo == Redo.SWAP) tr("Prohodit mluvčí?") else tr("Nahradit shrnutí?"),
            when (redo) {
                Redo.SUMMARIZE -> tr("Nové shrnutí nahradí to současné i s otevřenými úkoly, splněné zůstanou.{0}", paid)
                Redo.SUMMARIZE_IN_PHONE -> tr("Shrnutí z telefonu bývá slabší a nahradí to současné i s otevřenými úkoly, splněné zůstanou.")
                Redo.SWAP -> tr("Shrnutí a otevřené úkoly se podle nových mluvčích vytvoří znovu.{0}", paid)
            },
            if (redo == Redo.SWAP) tr("Prohodit") else tr("Nahradit"), onDismiss = { confirmRedo = null }, danger = false,
        ) {
            confirmRedo = null
            when (redo) {
                Redo.SUMMARIZE -> viewModel.summarize()
                Redo.SUMMARIZE_IN_PHONE -> viewModel.summarizeInPhone()
                Redo.SWAP -> viewModel.swapSpeakers()
            }
        }
    }
    confirmSending?.let { action ->
        AlertDialog(
            onDismissRequest = { confirmSending = null },
            title = { Text(tr("Poslat soukromý hovor?")) },
            text = {
                val replaces = if (action == Action.TRANSCRIBE_PRIVATE && phrases.isNotEmpty()) tr(" Nový přepis nahradí ten současný.") else ""
                Text(sendingText(action, gemini, summaryService) + replaces, Modifier.verticalScroll(rememberScrollState()))
            },
            confirmButton = {
                TextButton({
                    confirmSending = null
                    if (action == Action.SUMMARIZE_PRIVATE) viewModel.summarize(approve = true) else viewModel.transcribe(approve = true)
                }) { Text(tr("Poslat")) }
            },
            dismissButton = { TextButton({ confirmSending = null }) { Text(tr("Nechat v telefonu")) } },
        )
    }
    if (confirmDelete) ConfirmDialog(
        tr("Smazat hovor?"),
        tr("Nahrávka, přepis, shrnutí i úkoly se z telefonu nevratně smažou.") + if (call.backupStatus == StepStatus.DONE) tr(" Záloha v cloudu zůstane.") else "",
        tr("Smazat"), onDismiss = { confirmDelete = false },
    ) { viewModel.delete(onBack) }
}

@Composable
private fun Menu(items: @Composable (close: () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    IconButton({ open = true }) { Icon(AppIcons.More, tr("Další možnosti")) }
    DropdownMenu(open, onDismissRequest = { open = false }) { items { open = false } }
}

private fun diagnostics(c: CallEntity): String {
    val speaker = if (c.speakerMethod == SpeakerMethod.OFF) {
        c.speakerMethod.label
    } else {
        c.speakerMethod.label + if (c.speakerApplied) tr(" (zapnul se)") else tr(" (nezapnul se)")
    }
    val mic = c.micMode?.let { tr("Mikrofon: {0}", it.label) } ?: tr("Zdroj: {0}", c.audioSource.label)
    val backup = when (c.backupStatus) {
        StepStatus.NONE -> tr("není")
        StepStatus.QUEUED, StepStatus.RUNNING -> tr("čeká na odeslání")
        StepStatus.DONE -> tr("v cloudu")
        StepStatus.FAILED -> tr("nepovedla se ({0})", c.backupError.orEmpty())
    }
    return tr("{0}\nHlasitý odposlech: {1}\nZáloha: {2}", mic, speaker, backup)
}

private fun Context.shareAudio(file: File) {
    val uri = FileProvider.getUriForFile(this, "cz.hnizdil.callrecorder.files", file)
    val send = Intent(Intent.ACTION_SEND).setType(audioMimeType(file))
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    startActivity(Intent.createChooser(send, tr("Sdílet nahrávku")))
}
