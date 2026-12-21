package cz.hnizdil.callrecorder.ui.detail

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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.media3.exoplayer.ExoPlayer
import cz.hnizdil.callrecorder.ui.components.AppIcons
import cz.hnizdil.callrecorder.ui.components.Conversation
import cz.hnizdil.callrecorder.ui.components.ConversationSeekBar
import cz.hnizdil.callrecorder.ui.components.SeekState
import cz.hnizdil.callrecorder.ui.formatDuration
import java.io.File
import kotlinx.coroutines.delay

/** Přehrávač nahrávky, který si sdílí ovládací prvky a přepis. */
@Stable
class CallPlayer(private val exo: ExoPlayer) : Player.Listener {
    var playing by mutableStateOf(false)
        private set
    var position by mutableLongStateOf(0L)
        private set
    var duration by mutableLongStateOf(0L)
        private set

    var speed by mutableFloatStateOf(1f)
        private set
    init {
        exo.addListener(this)
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }

    override fun onPlaybackStateChanged(playbackState: Int) {
        duration = exo.duration.coerceAtLeast(0)
        if (playbackState == Player.STATE_ENDED) { exo.pause(); exo.seekTo(0) }
    }

    fun toggle() = if (playing) exo.pause() else exo.play()
    fun seekTo(ms: Long) { exo.seekTo(ms); position = ms }
    fun playFrom(ms: Long) { seekTo(ms); exo.play() }
    fun skip(ms: Long) = seekTo((exo.currentPosition + ms).coerceIn(0, duration))
    fun nextSpeed() = play(SPEEDS[(SPEEDS.indexOf(speed) + 1) % SPEEDS.size])
    private fun play(atSpeed: Float) {
        speed = atSpeed
        exo.setPlaybackSpeed(atSpeed)
    }
    /** Pokračuje tam, kde hrál [previous]: stejný hovor, jen jiná podoba zvuku. */
    fun takeOver(previous: CallPlayer) {
        play(previous.speed)
        if (previous.playing) exo.play()
    }
    fun pause() = exo.pause()
    fun refreshPosition() { position = exo.currentPosition }
    fun release() { exo.removeListener(this); exo.release() }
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
            CallPlayer(
                // Odpojení sluchátek nesmí pustit hovor nahlas; hudbu z jiné aplikace přehrávání pozastaví.
                ExoPlayer.Builder(context).setAudioAttributes(SPEECH, true).setHandleAudioBecomingNoisy(true).build().apply {
                    setMediaItem(MediaItem.fromUri(it.toURI().toString()))
                    prepare()
                },
            ).apply {
                if (savedPosition.longValue > 0) seekTo(savedPosition.longValue)
                previous[0]?.let(::takeOver)
                previous[0] = this
            }
        }
    }
    DisposableEffect(player) { onDispose { player?.release() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { player?.pause() }
    LaunchedEffect(player, player?.playing) {
        if (player == null) return@LaunchedEffect
        while (player.playing) { player.refreshPosition(); delay(250) }
        player.refreshPosition()
    }
    LaunchedEffect(player) { snapshotFlow { player?.position ?: 0L }.collect { savedPosition.longValue = it } }
    return player
}

/** Přehrávač u spodního okraje: proužek rozhovoru jako posuvník, skoky o 10 s a rychlost. */
@Composable
fun PlayerBar(player: CallPlayer, conversation: Conversation?, levels: List<Int>) {
    fun time(ms: Long) = formatDuration((ms / 1000).toInt())
    Surface(
        Modifier.navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp),
        shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 4.dp)) {
            val fraction = if (player.duration > 0) (player.position.toFloat() / player.duration).coerceIn(0f, 1f) else 0f
            ConversationSeekBar(
                conversation, levels,
                SeekState(fraction, "${time(player.position)} z ${time(player.duration)}") { player.seekTo((it * player.duration).toLong()) },
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                val quiet = MaterialTheme.colorScheme.onSurfaceVariant
                Text("${time(player.position)} / ${time(player.duration)}", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = quiet)
                IconButton({ player.skip(-SKIP_MS) }) { Icon(AppIcons.Rewind, "Zpět o 10 sekund", Modifier.size(28.dp)) }
                IconButton({ player.toggle() }, Modifier.padding(horizontal = 4.dp).size(52.dp)) {
                    if (player.playing) Icon(AppIcons.Pause, "Pozastavit", Modifier.size(34.dp)) else Icon(AppIcons.Play, "Přehrát", Modifier.size(34.dp))
                }
                IconButton({ player.skip(SKIP_MS) }) { Icon(AppIcons.Forward, "Dopředu o 10 sekund", Modifier.size(28.dp)) }
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                    val speed = speedLabel(player.speed)
                    TextButton({ player.nextSpeed() }, Modifier.semantics { contentDescription = "Rychlost přehrávání $speed" }) {
                        Text(speed, style = MaterialTheme.typography.labelMedium, color = quiet)
                    }
                }
            }
        }
    }
}

private val SPEECH = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build()
private const val SKIP_MS = 10_000L
private val SPEEDS = listOf(1f, 1.25f, 1.5f, 2f)

fun speedLabel(speed: Float): String = (if (speed % 1 == 0f) "${speed.toInt()}" else "$speed".replace('.', ',')) + "×"
