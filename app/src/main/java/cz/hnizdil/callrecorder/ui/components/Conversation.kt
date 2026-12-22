package cz.hnizdil.callrecorder.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import cz.hnizdil.callrecorder.data.SpeechSegment
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.recording.LevelMeter
import cz.hnizdil.callrecorder.recording.parseLevelsCsv
import cz.hnizdil.callrecorder.ui.myVoice
import cz.hnizdil.callrecorder.ui.otherVoice
import cz.hnizdil.callrecorder.ui.quietBars
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Úsek proužku v podílech délky hovoru (0–1). */
data class Band(val from: Float, val to: Float)

/** Kdo kdy mluvil. */
data class Conversation(val mine: List<Band>, val theirs: List<Band>)

private const val MIN_BAND = 0.006f
private const val MERGE_GAP = 0.008f
/** Co už zaznělo, je vybledlé; před přehráváním je tak proužek celý barevný. */
private const val PLAYED = 0.35f

/** Věty přepočítané na proužek; null, když není co kreslit. */
fun conversation(segments: List<SpeechSegment>, durationMs: Long, minBand: Float = MIN_BAND, mergeGap: Float = MERGE_GAP): Conversation? {
    if (segments.isEmpty() || durationMs <= 0) return null
    fun lane(mine: Boolean): List<Band> {
        val bands = mutableListOf<Band>()
        for (s in segments) {
            if (s.isMe != mine) continue
            val from = (s.startMs.toFloat() / durationMs).coerceIn(0f, 1f - minBand)
            val to = ((s.startMs + s.durationMs).toFloat() / durationMs).coerceIn(minOf(from + minBand, 1f), 1f)
            val last = bands.lastOrNull()
            if (last != null && from - last.to <= mergeGap) {
                bands[bands.lastIndex] = Band(last.from, maxOf(last.to, to))
            } else {
                bands += Band(from, to)
            }
        }
        return bands
    }
    return Conversation(lane(true), lane(false))
}

/** Hrubší podoba pro malý proužek: krátké věty by v něm byly jen tečky. */
fun conversationOverview(segments: List<SpeechSegment>, durationMs: Long) = conversation(segments, durationMs, minBand = 0.025f, mergeGap = 0.025f)

/** Čteme jen viditelné hovory. Null znamená, že se měření ještě zpracovává. */
@Composable
fun rememberLevels(csv: String?, bars: Int? = null): List<Int>? {
    if (csv.isNullOrBlank()) return emptyList()
    return key(csv, bars) {
        produceState<List<Int>?>(null) {
            value = withContext(Dispatchers.Default) {
                val levels = csv.parseLevelsCsv()
                if (bars == null) levels else peaks(levels, bars)
            }
        }.value
    }
}

/** Každý sloupec zachová maximum svého úseku, i když je vzorků méně než sloupců. */
internal fun peaks(levels: List<Int>, bars: Int): List<Int> {
    if (levels.isEmpty()) return emptyList()
    return List(bars) { i ->
        val from = i * levels.size / bars
        val to = (i + 1) * levels.size / bars
        var peak = levels[from]
        for (j in from + 1 until to) peak = maxOf(peak, levels[j])
        peak
    }
}

/** Malý průběh hlasitosti do seznamu; bez ní proužek, nahoře uživatel, dole druhá strana. Pro čtečku obrazovky nic nenese. */
@Composable
fun ConversationStrip(conversation: Conversation?, levels: List<Int>, modifier: Modifier = Modifier) {
    val mine = MaterialTheme.colorScheme.myVoice
    val quiet = MaterialTheme.colorScheme.quietBars
    val theirs = MaterialTheme.colorScheme.otherVoice
    Canvas(modifier.fillMaxWidth().height(18.dp).clearAndSetSemantics {}) {
        if (levels.isNotEmpty()) {
            loudness(levels, 0f, quiet, quiet)
            return@Canvas
        }
        if (conversation == null) return@Canvas
        val lane = 6.dp.toPx()
        bands(conversation.mine, 0f, lane, mine, mine, 1f)
        bands(conversation.theirs, size.height - lane, lane, theirs, theirs, 1f)
    }
}

private fun DrawScope.bands(bands: List<Band>, top: Float, height: Float, played: Color, ahead: Color, position: Float) {
    val radius = CornerRadius(height / 2)
    fun draw(from: Float, to: Float, color: Color) =
        drawRoundRect(color, Offset(from * size.width, top), Size((to - from) * size.width, height), radius)
    for (b in bands) {
        if (position <= b.from || position >= b.to) {
            draw(b.from, b.to, if (position >= b.to) played else ahead)
        } else {
            draw(b.from, position, played)
            draw(position, b.to, ahead)
        }
    }
}

/** Co posuvník potřebuje vědět o přehrávači. Místo se čte až při kreslení, ať se při hraní nepřekresluje celá lišta. */
class SeekState(val fraction: () -> Float, val label: () -> String, val onSeek: (Float) -> Unit)

/** Posuvník s hlasitostí. Bez měření zobrazuje časové úseky řeči podle přepisu. */
@Composable
fun ConversationSeekBar(conversation: Conversation?, levels: List<Int>, player: SeekState, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    var dragging by remember { mutableFloatStateOf(-1f) }
    val current by rememberUpdatedState(player)
    Canvas(
        modifier.fillMaxWidth().height(80.dp)
            .clearAndSetSemantics {
                contentDescription = tr("Místo v nahrávce")
                stateDescription = current.label()
                progressBarRangeInfo = ProgressBarRangeInfo(current.fraction(), 0f..1f)
                setProgress { current.onSeek(it.coerceIn(0f, 1f)); true }
            }
            .pointerInput(Unit) { detectTapGestures { current.onSeek((it.x / size.width).coerceIn(0f, 1f)) } }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { dragging = (it.x / size.width).coerceIn(0f, 1f) },
                    onDragEnd = { current.onSeek(dragging); dragging = -1f },
                    onDragCancel = { dragging = -1f },
                ) { change, _ -> dragging = (change.position.x / size.width).coerceIn(0f, 1f) }
            },
    ) {
        val position = if (dragging >= 0) dragging else current.fraction()
        val lane = 8.dp.toPx()
        val gap = 4.dp.toPx()
        val middle = size.height / 2
        if (levels.isEmpty() && conversation != null) {
            bands(conversation.mine, middle - gap / 2 - lane, lane, scheme.myVoice.copy(alpha = PLAYED), scheme.myVoice, position)
            bands(conversation.theirs, middle + gap / 2, lane, scheme.otherVoice.copy(alpha = PLAYED), scheme.otherVoice, position)
        } else {
            loudness(levels, position, scheme.primary, scheme.quietBars)
        }
        val radius = minOf(4.dp.toPx(), size.width / 2)
        val x = (position * size.width).coerceIn(radius, size.width - radius)
        drawLine(scheme.primary, Offset(x, radius), Offset(x, size.height), 2.dp.toPx())
        drawCircle(scheme.primary, radius, Offset(x, radius))
    }
}

private fun DrawScope.loudness(levels: List<Int>, position: Float, played: Color, ahead: Color) {
    val bars = levels.size.takeIf { it > 0 } ?: 80
    val floor = LevelMeter.FLOOR_DBFS.toFloat()
    for (i in 0 until bars) {
        val db = levels.getOrNull(i)?.toFloat() ?: floor
        val height = (((db - floor) / -floor).coerceIn(0f, 1f) * size.height * 0.9f).coerceAtLeast(3.dp.toPx())
        val color = if ((i + 0.5f) / bars <= position) played else ahead
        drawRoundRect(color, Offset(i * size.width / bars, (size.height - height) / 2), Size(size.width / bars * 0.65f, height), CornerRadius(1.5.dp.toPx()))
    }
}
