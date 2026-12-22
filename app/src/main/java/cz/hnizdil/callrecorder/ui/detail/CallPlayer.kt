package cz.hnizdil.callrecorder.ui.detail

import android.content.Context
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import cz.hnizdil.callrecorder.i18n.AppLanguage
import cz.hnizdil.callrecorder.i18n.Texts
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.ui.components.AppIcons
import cz.hnizdil.callrecorder.ui.components.Conversation
import cz.hnizdil.callrecorder.ui.components.ConversationSeekBar
import cz.hnizdil.callrecorder.ui.components.EDGE
import cz.hnizdil.callrecorder.ui.components.SeekState
import cz.hnizdil.callrecorder.ui.components.TimeCode
import cz.hnizdil.callrecorder.ui.formatDuration
import cz.hnizdil.callrecorder.ui.warmEdge
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** Přehrávač nahrávky, který si sdílí ovládací prvky a přepis. */
@Stable
class CallPlayer(private val exo: ExoPlayer) : Player.Listener, RememberObserver {
    var playing by mutableStateOf(false)
        private set
    var position by mutableLongStateOf(0L)
        private set
    var duration by mutableLongStateOf(0L)
        private set

    var speed by mutableFloatStateOf(1f)
        private set
    /** Soubor nejde přečíst (poškozený nebo smazaný). */
    var failed by mutableStateOf(false)
        private set
    private var released = false

    init {
        exo.addListener(this)
    }

    // Uvolní se i přehrávač, který obrazovka vytvořila, ale nikdy neukázala.
    override fun onRemembered() = Unit
    override fun onForgotten() = release()
    override fun onAbandoned() = release()

    override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }

    override fun onPlayerError(error: PlaybackException) { failed = true }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (released) return
        duration = exo.duration.coerceAtLeast(0)
        if (playbackState == Player.STATE_ENDED) { exo.pause(); exo.seekTo(0) }
    }

    fun toggle() { if (!released) if (playing) exo.pause() else play() }
    fun seekTo(ms: Long) { if (!released) { exo.seekTo(ms); position = ms } }
    fun playFrom(ms: Long) { if (!released) { seekTo(ms); play() } }
    private fun play() {
        // Po chybě přehrávač stojí, nový pokus ho musí připravit znovu.
        if (failed) exo.prepare()
        failed = false
        exo.play()
    }
    fun skip(ms: Long) { if (!released) seekTo((exo.currentPosition + ms).coerceIn(0, duration)) }
    fun nextSpeed() = changeSpeed(SPEEDS[(SPEEDS.indexOf(speed) + 1) % SPEEDS.size])
    fun changeSpeed(atSpeed: Float) {
        if (released) return
        speed = atSpeed
        exo.setPlaybackSpeed(atSpeed)
    }
    /** Pokračuje tam, kde hrál [previous]: stejný hovor, jen jiná podoba zvuku. */
    fun takeOver(previous: CallPlayer) {
        if (released) return
        if (previous.playing) exo.play()
    }
    fun pause() { if (!released) exo.pause() }
    fun refreshPosition() { if (!released) position = exo.currentPosition }
    fun release() {
        if (released) return
        released = true
        exo.removeListener(this)
        exo.release()
    }
}

/** Jen dekodér zvuku; video, titulky ani metadata v nahrávce hovoru nejsou. */
@OptIn(UnstableApi::class)
private fun audioPlayer(context: Context, file: File): ExoPlayer {
    val audioOnly = RenderersFactory { handler, _, audio, _, _ ->
        arrayOf<Renderer>(MediaCodecAudioRenderer(context, MediaCodecSelector.DEFAULT, handler, audio))
    }
    // Odpojení sluchátek nesmí pustit hovor nahlas; hudbu z jiné aplikace přehrávání pozastaví.
    return ExoPlayer.Builder(context, audioOnly).setAudioAttributes(SPEECH, true).setHandleAudioBecomingNoisy(true).build().apply {
        setMediaItem(MediaItem.fromUri(file.toURI().toString()))
        prepare()
    }
}

/** ExoPlayer žije s obrazovkou a po odchodu z aplikace se pozastaví; pozice se čte jen při přehrávání. */
@Composable
fun rememberCallPlayer(file: File?): CallPlayer? {
    val context = LocalContext.current
    // Přežije otočení displeje i přepnutí mezi upraveným a původním zvukem.
    val savedPosition = rememberSaveable { mutableLongStateOf(0L) }
    val savedSpeed = rememberSaveable { mutableFloatStateOf(1f) }
    val previous = remember { arrayOfNulls<CallPlayer>(1) }
    val player = remember(file) {
        file?.let {
            CallPlayer(audioPlayer(context, it)).apply {
                if (savedPosition.longValue > 0) seekTo(savedPosition.longValue)
                changeSpeed(savedSpeed.floatValue)
                previous[0]?.let(::takeOver)
                previous[0] = this
            }
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { player?.pause() }
    LaunchedEffect(player) {
        if (player == null) return@LaunchedEffect
        launch {
            snapshotFlow { player.playing }.collectLatest { playing ->
                while (playing) { player.refreshPosition(); delay(250) }
                player.refreshPosition()
            }
        }
        launch { snapshotFlow { player.speed }.collect { savedSpeed.floatValue = it } }
        snapshotFlow { player.position }.collect { savedPosition.longValue = it }
    }
    return player
}

/** Obě velikosti ovládají stejný přehrávač i po odrolování k přepisu. */
@Composable
fun PlayerBar(player: CallPlayer, conversation: Conversation?, levels: List<Int>, compact: Boolean = false, onInfo: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val insets = if (compact) Modifier.navigationBarsPadding() else Modifier
    Column(insets.padding(horizontal = EDGE, vertical = 9.dp)
        .background(Brush.linearGradient(listOf(scheme.warmEdge, scheme.surfaceContainer, scheme.surfaceContainer)), RoundedCornerShape(22.dp))
        .padding(horizontal = 14.dp, vertical = if (compact) 6.dp else 16.dp)) {
        val seek = remember(player) {
            SeekState(
                fraction = { if (player.duration > 0) (player.position.toFloat() / player.duration).coerceIn(0f, 1f) else 0f },
                label = { tr("{0} z {1}", time(player.position), time(player.duration)) },
                onSeek = { player.seekTo((it * player.duration).toLong()) },
            )
        }
        ConversationSeekBar(conversation, levels, seek,
            if (compact) Modifier.height(48.dp) else Modifier)
        if (player.failed) Text(tr("Nahrávku se nepodařilo přehrát."), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = scheme.error, style = MaterialTheme.typography.bodyMedium)
        // Na šířku by lišta s časem zabrala půlku obrazovky.
        if (!compact || LocalConfiguration.current.screenHeightDp >= 480) Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            // Samostatná část: každou čtvrtsekundu se překreslí jen čas, ne celá lišta.
            PlayedTime(player)
            TimeCode(time(player.duration))
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // Informace o nahrávce jsou i v nabídce, přednost mají ovládací prvky.
            val showInfo = maxWidth >= 206.dp + with(LocalDensity.current) { 56.sp.toDp() }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                val speed = speedLabel(player.speed)
                TextButton(player::nextSpeed, Modifier.semantics { contentDescription = tr("Rychlost přehrávání {0}", speed) },
                    contentPadding = PaddingValues(0.dp)) {
                    Text(speed, style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false, color = scheme.onSurface)
                }
                IconButton({ player.skip(-SKIP_MS) }) { Icon(AppIcons.Rewind, tr("Zpět o 10 sekund"), Modifier.size(28.dp)) }
                IconButton(player::toggle, Modifier.size(if (compact) 48.dp else 54.dp).background(scheme.primary, CircleShape)) {
                    if (player.playing) Icon(AppIcons.Pause, tr("Pozastavit"), Modifier.size(28.dp), tint = scheme.onPrimary)
                    else Icon(AppIcons.Play, tr("Přehrát"), Modifier.size(28.dp), tint = scheme.onPrimary)
                }
                IconButton({ player.skip(SKIP_MS) }) { Icon(AppIcons.Forward, tr("Dopředu o 10 sekund"), Modifier.size(28.dp)) }
                if (showInfo) IconButton(onInfo) { Icon(AppIcons.Wave, tr("O nahrávce")) }
            }
        }
    }
}

@Composable
private fun PlayedTime(player: CallPlayer) = TimeCode(time(player.position), MaterialTheme.colorScheme.primary)

private fun time(ms: Long) = formatDuration((ms / 1000).toInt())

private val SPEECH = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build()
private const val SKIP_MS = 10_000L
private val SPEEDS = listOf(1f, 1.25f, 1.5f, 2f)

fun speedLabel(speed: Float): String = (if (speed % 1 == 0f) "${speed.toInt()}" else "$speed".let { if (Texts.language == AppLanguage.ENGLISH) it else it.replace('.', ',') }) + "×"
