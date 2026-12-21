package cz.hnizdil.callrecorder.ui.detail

import android.content.Context
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import cz.hnizdil.callrecorder.ui.components.AppIcons
import cz.hnizdil.callrecorder.ui.components.Conversation
import cz.hnizdil.callrecorder.ui.components.ConversationSeekBar
import cz.hnizdil.callrecorder.ui.components.SeekState
import cz.hnizdil.callrecorder.ui.formatDuration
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

    private var released = false

    init {
        exo.addListener(this)
    }

    override fun onRemembered() = Unit
    override fun onForgotten() = release()
    override fun onAbandoned() = release()

    override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (released) return
        duration = exo.duration.coerceAtLeast(0)
        if (playbackState == Player.STATE_ENDED) { exo.pause(); exo.seekTo(0) }
    }

    fun toggle() { if (!released) if (playing) exo.pause() else exo.play() }
    fun seekTo(ms: Long) { if (released) return; exo.seekTo(ms); position = ms }
    fun playFrom(ms: Long) { if (released) return; seekTo(ms); exo.play() }
    fun skip(ms: Long) { if (released) return; seekTo((exo.currentPosition + ms).coerceIn(0, duration)) }
    fun nextSpeed() { if (!released) play(SPEEDS[(SPEEDS.indexOf(speed) + 1) % SPEEDS.size]) }
    private fun play(atSpeed: Float) {
        if (released) return
        speed = atSpeed
        exo.setPlaybackSpeed(atSpeed)
    }
    /** Pokračuje tam, kde hrál [previous]: stejný hovor, jen jiná podoba zvuku. */
    fun takeOver(previous: CallPlayer) {
        if (released) return
        play(previous.speed)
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

/** Jen zvukový dekodér: u nahrávek hovorů zbytečně nevytváří video, titulky ani metadata. */
@OptIn(UnstableApi::class)
private fun audioOnlyRenderersFactory(context: Context) = RenderersFactory { handler, _, audioListener, _, _ ->
    arrayOf<Renderer>(MediaCodecAudioRenderer(context, MediaCodecSelector.DEFAULT, handler, audioListener))
}

@OptIn(UnstableApi::class)
private fun buildAudioExoPlayer(context: Context, file: File): ExoPlayer =
    // Odpojení sluchátek nesmí pustit hovor nahlas; hudbu z jiné aplikace přehrávání pozastaví.
    ExoPlayer.Builder(context, audioOnlyRenderersFactory(context))
        .setAudioAttributes(SPEECH, true)
        .setHandleAudioBecomingNoisy(true)
        .build()
        .apply {
            setMediaItem(MediaItem.fromUri(file.toURI().toString()))
            prepare()
        }

/** ExoPlayer žije s obrazovkou a po odchodu z aplikace se pozastaví; pozice se čte jen při přehrávání. */
@Composable
fun rememberCallPlayer(file: File?): CallPlayer? {
    val context = LocalContext.current
    // Přežije otočení displeje i přepnutí mezi upraveným a původním zvukem.
    val savedPosition = rememberSaveable { mutableLongStateOf(0L) }
    val previous = remember { arrayOfNulls<CallPlayer>(1) }
    val player = remember(file) {
        file?.let {
            CallPlayer(buildAudioExoPlayer(context, it)).apply {
                if (savedPosition.longValue > 0) seekTo(savedPosition.longValue)
                previous[0]?.let(::takeOver)
                previous[0] = this
            }
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { player?.pause() }
    LaunchedEffect(player) {
        if (player == null) return@LaunchedEffect
        launch {
            snapshotFlow { player.playing }.collectLatest { isPlaying ->
                while (isPlaying) { player.refreshPosition(); delay(250) }
                player.refreshPosition()
            }
        }
        snapshotFlow { player.position }.collect { savedPosition.longValue = it }
    }
    return player
}

/** Přehrávač u spodního okraje: proužek rozhovoru jako posuvník, skoky o 10 s a rychlost. */
@Composable
fun PlayerBar(player: CallPlayer, conversation: Conversation?, levels: List<Int>) {
    Surface(
        Modifier.navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp),
        shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 4.dp)) {
            val seekState = remember(player) {
                SeekState(
                    fraction = { val d = player.duration; if (d > 0) (player.position.toFloat() / d).coerceIn(0f, 1f) else 0f },
                    label = { "${formatTime(player.position)} z ${formatTime(player.duration)}" },
                    onSeek = { player.seekTo((it * player.duration).toLong()) },
                )
            }
            ConversationSeekBar(conversation, levels, seekState)
            Row(verticalAlignment = Alignment.CenterVertically) {
                PositionText(player, Modifier.weight(1f))
                IconButton({ player.skip(-SKIP_MS) }) { Icon(AppIcons.Rewind, "Zpět o 10 sekund", Modifier.size(28.dp)) }
                PlayPauseButton(player)
                IconButton({ player.skip(SKIP_MS) }) { Icon(AppIcons.Forward, "Dopředu o 10 sekund", Modifier.size(28.dp)) }
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                    SpeedButton(player)
                }
            }
        }
    }
}

@Composable
private fun PositionText(player: CallPlayer, modifier: Modifier = Modifier) {
    Text(
        "${formatTime(player.position)} / ${formatTime(player.duration)}",
        modifier,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun PlayPauseButton(player: CallPlayer) {
    IconButton({ player.toggle() }, Modifier.padding(horizontal = 4.dp).size(52.dp)) {
        if (player.playing) Icon(AppIcons.Pause, "Pozastavit", Modifier.size(34.dp)) else Icon(AppIcons.Play, "Přehrát", Modifier.size(34.dp))
    }
}

@Composable
private fun SpeedButton(player: CallPlayer) {
    val speed = speedLabel(player.speed)
    TextButton({ player.nextSpeed() }, Modifier.semantics { contentDescription = "Rychlost přehrávání $speed" }) {
        Text(speed, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun formatTime(ms: Long) = formatDuration((ms / 1000).toInt())

private val SPEECH = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build()
private const val SKIP_MS = 10_000L
private val SPEEDS = listOf(1f, 1.25f, 1.5f, 2f)

fun speedLabel(speed: Float): String = (if (speed % 1 == 0f) "${speed.toInt()}" else "$speed".replace('.', ',')) + "×"
