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
import cz.hnizdil.callrecorder.data.onlyMyVoice
import cz.hnizdil.callrecorder.data.speakersKnown
import cz.hnizdil.callrecorder.recording.AppCalls
import cz.hnizdil.callrecorder.recording.ChannelLevels
import cz.hnizdil.callrecorder.settings.MicMode
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import cz.hnizdil.callrecorder.ui.components.AppBar
import cz.hnizdil.callrecorder.ui.components.AppIcons
import cz.hnizdil.callrecorder.ui.components.EDGE
import cz.hnizdil.callrecorder.ui.components.EmptyState
import cz.hnizdil.callrecorder.ui.components.Explanation
import cz.hnizdil.callrecorder.ui.components.Initials
import cz.hnizdil.callrecorder.ui.components.conversation
import cz.hnizdil.callrecorder.ui.components.peaks
import cz.hnizdil.callrecorder.ui.components.rememberLevels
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Vše o hovoru na jedné stránce: shrnutí, úkoly, přepis; po odrolování přehrávače zůstanou ovládací prvky dole. [startAt] je místo, na které se má otevřít. */
@Composable
fun CallDetailScreen(viewModel: CallDetailViewModel, startAt: Long?, onOpenPerson: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val loaded by viewModel.call.collectAsStateWithLifecycle()
    val missing by viewModel.missing.collectAsStateWithLifecycle()
    val phrases by viewModel.phrases.collectAsStateWithLifecycle()
    val summary by viewModel.summary.collectAsStateWithLifecycle()
    val tasks by viewModel.tasks.collectAsStateWithLifecycle()
    val transcribes by viewModel.transcribes.collectAsStateWithLifecycle()
    val inPhone by viewModel.inPhone.collectAsStateWithLifecycle()
    val summarizes by viewModel.summarizes.collectAsStateWithLifecycle()
    LifecycleResumeEffect(viewModel) {
        viewModel.opened()
        onPauseOrDispose {}
    }
    val today = rememberToday()
    val call = loaded
    if (call == null) {
        Scaffold(topBar = { AppBar("", onBack) }) { padding ->
            if (missing) EmptyState(AppIcons.Phone, "Hovor už neexistuje", "Nejspíš jste ho smazali.", Modifier.padding(padding))
        }
        return
    }
    val file = playableFile(call)
    val original = originalFile(call)
    var playOriginal by rememberSaveable { mutableStateOf(false) }
    var listening by rememberSaveable { mutableStateOf(Listening.BOTH) }
    val sides = remember(file) { file?.let(viewModel::sides) }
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
            val first = list.layoutInfo.visibleItemsInfo.firstOrNull()
            list.firstVisibleItemIndex > 1 || (first?.key == "player" && first.offset + first.size < first.size / 3)
        }
    }
    var placed by rememberSaveable { mutableStateOf(startAt == null) }
    LaunchedEffect(player, phrases) {
        if (placed || startAt == null || phrases.isEmpty()) return@LaunchedEffect
        player?.seekTo(startAt)
        // Věty jsou poslední částí seznamu.
        val before = snapshotFlow { list.layoutInfo.totalItemsCount - phrases.size }.first { it > 0 }
        list.scrollToItem(before + activePhrase(phrases, startAt).coerceAtLeast(0), -list.layoutInfo.viewportSize.height / 3)
        placed = true
    }
    val lengthMs = player?.duration?.takeIf { it > 0 } ?: ((call.durationSec ?: 0) * 1000L)
    val levels = rememberLevels(call.levelsCsv)
    val waveform = remember(levels) { peaks(levels.orEmpty(), 80) }
    val fine by produceState<ChannelLevels?>(null, file) { value = file?.let { viewModel.levels(it) } }
    val direct = call.micMode == MicMode.DIRECT
    val strip = if (player == null || levels == null || levels.isNotEmpty()) null else remember(phrases, fine, lengthMs, direct) {
        // U přímého záznamu ukáže, kdy kdo opravdu mluvil; věty přepisu jsou na to moc hrubé (viz speechOf).
        val spoken = (if (direct) fine?.let(::speakingTimes) else null)?.takeIf { it.isNotEmpty() }
            ?: phrases.map { SpeechSegment(it.startMs, it.durationMs, it.isMe) }
        conversation(spoken, lengthMs)
    }
    val withoutTranscript by viewModel.withoutTranscript.collectAsStateWithLifecycle()
    val tracks = remember(fine, levels, withoutTranscript) { if (withoutTranscript) tracks(fine, levels.orEmpty(), direct) else null }
    var confirmDelete by remember { mutableStateOf(false) }
    var showInfo by remember { mutableStateOf(false) }
    val canTranscribe = call.status == CallStatus.RECORDED && file != null
    val transcribing = call.transcriptStatus == StepStatus.QUEUED || call.transcriptStatus == StepStatus.RUNNING
    fun share() = summary?.let { context.shareAsText(it.title, shareText(call.who, momentLabel(call.startedAt, LocalDate.EPOCH), it, tasks)) }

    Scaffold(
        topBar = {
            AppBar(if (showName) call.who else "", onBack) {
                IconButton(viewModel::toggleFavorite) {
                    Icon(AppIcons.Bookmark, if (call.favorite) "Odebrat z oblíbených" else "Přidat do oblíbených",
                        tint = if (call.favorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                }
                Menu { close ->
                    fun action(block: () -> Unit): () -> Unit = { close(); block() }
                    if (call.phoneNumber != null || call.contactName != null) DropdownMenuItem({ Text("Historie s tímto člověkem") }, action(onOpenPerson))
                    if (summary != null) DropdownMenuItem({ Text("Sdílet shrnutí") }, action { share() })
                    playing?.let { f -> DropdownMenuItem({ Text("Sdílet nahrávku") }, action { context.shareAudio(f) }) }
                    if (transcribes && canTranscribe && call.transcriptStatus != StepStatus.NONE && !transcribing) {
                        DropdownMenuItem({ Text("Přepsat znovu") }, action(viewModel::transcribe))
                    }
                    if (phrases.isNotEmpty() && !transcribing) {
                        if (transcribes && summary != null) DropdownMenuItem({ Text("Shrnout znovu") }, action(viewModel::summarize))
                        if (!call.onlyMyVoice && speakersKnown(phrases, call.micMode)) DropdownMenuItem({ Text("Prohodit mluvčí") }, action { viewModel.swapSpeakers() })
                    }
                    if (file != null && original != null) {
                        DropdownMenuItem({ Text(if (playOriginal) "Přehrávat upravený zvuk" else "Přehrávat původní zvuk") }, action { playOriginal = !playOriginal })
                    }
                    DropdownMenuItem({ Text("O nahrávce") }, action { showInfo = true })
                    HorizontalDivider()
                    DropdownMenuItem(
                        { Text("Smazat hovor") }, action { confirmDelete = true },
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
                    CallDirection.INCOMING -> "Příchozí"
                    CallDirection.OUTGOING -> "Odchozí"
                    CallDirection.UNKNOWN -> null
                }
                val history = call.phoneNumber != null || call.contactName != null
                Row(Modifier.fillMaxWidth().clickable(enabled = history, onClickLabel = "Historie s tímto člověkem", onClick = onOpenPerson)
                    .padding(horizontal = EDGE, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Initials(call.contactName.orEmpty())
                    Column(Modifier.weight(1f)) {
                        Text(call.who, style = MaterialTheme.typography.titleMedium)
                        val meta = listOfNotNull(kind?.let { "$it hovor" }, call.app?.let { "přes " + AppCalls.label(it) }, momentLabel(call.startedAt, today),
                            friendlyDuration(call.durationSec).takeIf { player == null && it.isNotEmpty() })
                        Text(meta.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (history) Icon(AppIcons.Chevron, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                summary?.let {
                    Text(it.title, Modifier.padding(horizontal = EDGE, vertical = 8.dp), style = MaterialTheme.typography.headlineMedium)
                }
                if (call.status == CallStatus.RECORDED && file == null) Explanation("Nahrávka je smazaná, přepis a úkoly zůstaly.")
            }
            if (player != null) item(key = "player") { PlayerBar(player, strip, waveform) { showInfo = true } }
            state(
                call, levels, hasTranscript = phrases.isNotEmpty(), hasSummary = summary != null, transcribes = transcribes, inPhone = inPhone, summarizes = summarizes,
                onTranscribe = viewModel::transcribe, onSummarize = viewModel::summarize,
                onRetry = if (call.status == CallStatus.FAILED && call.wavPath != null && file != null) viewModel::retry else null,
            )
            summary?.let { summary(it) }
            tasks(tasks, call.who, today, onCalendar = { context.addToCalendar(it, call.who, call.startedAt) }) { id, done -> viewModel.setTaskDone(id, done) }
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
            if (tracks != null && player != null && call.status == CallStatus.RECORDED) trackRows(
                tracks, call.who, if (sides == null) null else listening, position = { player.position },
                onListen = { playOriginal = false; listening = it },
            ) { player.playFrom(it) }
        }
    }
    if (showInfo) AlertDialog(
        onDismissRequest = { showInfo = false },
        title = { Text("O nahrávce") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                LevelGraph(levels.orEmpty())
                Text("Hlasitost po sekundách; šedě jsou tichá místa.", style = MaterialTheme.typography.bodySmall)
                Text(diagnostics(call))
            }
        },
        confirmButton = { TextButton({ showInfo = false }) { Text("Zavřít") } },
    )
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Smazat hovor?") },
        text = {
            val backedUp = if (call.backupStatus == StepStatus.DONE) " Záloha na Google Disku zůstane." else ""
            Text("Nahrávka, přepis, shrnutí i úkoly se z telefonu nevratně smažou.$backedUp")
        },
        confirmButton = {
            TextButton({ confirmDelete = false; viewModel.delete(onBack) }) { Text("Smazat", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton({ confirmDelete = false }) { Text("Nechat") } },
    )
}

@Composable
private fun Menu(items: @Composable (close: () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    IconButton({ open = true }) { Icon(AppIcons.More, "Další možnosti") }
    DropdownMenu(open, onDismissRequest = { open = false }) { items { open = false } }
}

private fun diagnostics(c: CallEntity): String {
    val speaker = if (c.speakerMethod == SpeakerMethod.OFF) {
        c.speakerMethod.label
    } else {
        c.speakerMethod.label + if (c.speakerApplied) " (zapnul se)" else " (nezapnul se)"
    }
    val mic = c.micMode?.let { "Mikrofon: ${it.label}" } ?: "Zdroj: ${c.audioSource.label}"
    val backup = when (c.backupStatus) {
        StepStatus.NONE -> "není"
        StepStatus.QUEUED, StepStatus.RUNNING -> "čeká na odeslání"
        StepStatus.DONE -> "na Google Disku"
        StepStatus.FAILED -> "nepovedla se (${c.backupError.orEmpty()})"
    }
    return "$mic\nHlasitý odposlech: $speaker\nZáloha: $backup"
}

private fun Context.shareAudio(file: File) {
    val uri = FileProvider.getUriForFile(this, "cz.hnizdil.callrecorder.files", file)
    val send = Intent(Intent.ACTION_SEND).setType(audioMimeType(file))
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    startActivity(Intent.createChooser(send, "Sdílet nahrávku"))
}
