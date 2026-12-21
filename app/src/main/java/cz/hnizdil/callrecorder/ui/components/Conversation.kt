package cz.hnizdil.callrecorder.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import cz.hnizdil.callrecorder.recording.LevelMeter
import cz.hnizdil.callrecorder.ui.otherVoice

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

/** Malý proužek do seznamu: nahoře uživatel, dole druhá strana. Pro čtečku obrazovky nic nenese. */
@Composable
fun ConversationStrip(conversation: Conversation?, modifier: Modifier = Modifier) {
    val mine = MaterialTheme.colorScheme.primary
    val theirs = MaterialTheme.colorScheme.otherVoice
    Canvas(modifier.fillMaxWidth().height(15.dp).clearAndSetSemantics {}) {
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

/** Co posuvník potřebuje vědět o přehrávači. */
class SeekState(val fraction: () -> Float, val label: () -> String, val onSeek: (Float) -> Unit)

/**
 * Posuvník přehrávače v podobě proužku rozhovoru. Bez přepisu ukazuje hlasitost po sekundách,
 * ať je i tak vidět, kde se mluví.
 */
@Composable
fun ConversationSeekBar(conversation: Conversation?, levels: List<Int>, player: SeekState, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    var dragging by remember { mutableFloatStateOf(-1f) }
    val current by rememberUpdatedState(player)
    Canvas(
        modifier.fillMaxWidth().height(48.dp)
            .clearAndSetSemantics {
                contentDescription = "Místo v nahrávce"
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
        if (conversation != null) {
            bands(conversation.mine, middle - gap / 2 - lane, lane, scheme.primary.copy(alpha = PLAYED), scheme.primary, position)
            bands(conversation.theirs, middle + gap / 2, lane, scheme.otherVoice.copy(alpha = PLAYED), scheme.otherVoice, position)
        } else {
            loudness(levels, position, scheme.primary.copy(alpha = PLAYED), scheme.primary)
        }
        val x = (position * size.width - 1.5.dp.toPx()).coerceIn(0f, size.width - 3.dp.toPx())
        drawRoundRect(scheme.onSurface, Offset(x, middle - 14.dp.toPx()), Size(3.dp.toPx(), 28.dp.toPx()), CornerRadius(2.dp.toPx()))
    }
}

private fun DrawScope.loudness(levels: List<Int>, position: Float, played: Color, ahead: Color) {
    val bars = (size.width / 5.dp.toPx()).toInt().coerceAtLeast(1)
    val floor = LevelMeter.FLOOR_DBFS.toFloat()
    val count = levels.size
    for (i in 0 until bars) {
        // Nejhlasitější sekunda úseku; bez naměřených hodnot jen tenká linka.
        val db = if (count == 0) {
            floor
        } else {
            val from = (i.toLong() * count / bars).toInt()
            val to = maxOf(from + 1, ((i + 1).toLong() * count / bars).toInt()).coerceAtMost(count)
            var maxDb = Int.MIN_VALUE
            for (j in from until to) {
                val v = levels[j]
                if (v > maxDb) maxDb = v
            }
            if (maxDb == Int.MIN_VALUE) floor else maxDb.toFloat()
        }
        val height = (((db - floor) / -floor).coerceIn(0f, 1f) * 28.dp.toPx()).coerceAtLeast(3.dp.toPx())
        val color = if ((i + 0.5f) / bars <= position) played else ahead
        drawRoundRect(color, Offset(i * size.width / bars, (size.height - height) / 2), Size(3.dp.toPx(), height), CornerRadius(1.5.dp.toPx()))
    }
}
