package cz.hnizdil.callrecorder.ui.detail

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.unit.dp
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.ui.components.EDGE
import cz.hnizdil.callrecorder.ui.components.Pill
import cz.hnizdil.callrecorder.ui.components.SectionTitle
import cz.hnizdil.callrecorder.ui.formatDuration
import cz.hnizdil.callrecorder.ui.myVoice
import cz.hnizdil.callrecorder.ui.otherVoice

/** Co z nahrávky hraje; jednu stranu jde pustit, jen když je uložená zvlášť. */
enum class Listening { BOTH, ME, OTHER }

private const val ROW_MS = 30_000
private val LANE = 26.dp

/**
 * Průběh hovoru místo přepisu: řádky po půl minutě, aby šlo i v hodinovém hovoru trefit místo. Klepnutí přehraje
 * nahrávku odtud. [position] se čte až při kreslení, ať se při přehrávání nepřekresluje celý seznam.
 */
fun LazyListScope.trackRows(
    tracks: Tracks, who: String, listening: Listening?, position: () -> Long, onListen: (Listening) -> Unit, onPlayFrom: (Long) -> Unit,
) {
    item(key = "tracks-title", contentType = "tracks-title") {
        SectionTitle(tr("Průběh hovoru"), strong = true)
        if (tracks.lanes.size == 2) Speakers(who, listening, onListen)
    }
    val perRow = ROW_MS / tracks.barMs
    val count = (tracks.lanes[0].size + perRow - 1) / perRow
    items(count, key = { "track-$it" }, contentType = { "track-row" }) { row -> TrackRow(tracks, row, perRow, listening ?: Listening.BOTH, position, onPlayFrom) }
}

/** Kdo je která stopa; když jsou strany uložené zvlášť, jde tu jednu z nich pustit samotnou. */
@Composable
fun Speakers(who: String, listening: Listening?, onListen: (Listening) -> Unit) = FlowRow(
    Modifier.padding(horizontal = EDGE, vertical = 6.dp),
    horizontalArrangement = Arrangement.spacedBy(if (listening == null) 20.dp else 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
) {
    if (listening == null) {
        Text(tr("Já"), style = MaterialTheme.typography.bodyLarge)
        Text(who, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
    } else {
        Pill(tr("Oba"), listening == Listening.BOTH) { onListen(Listening.BOTH) }
        Pill(tr("Jen já"), listening == Listening.ME) { onListen(Listening.ME) }
        Pill(tr("Jen {0}", who), listening == Listening.OTHER) { onListen(Listening.OTHER) }
    }
}

@Composable
private fun TrackRow(tracks: Tracks, row: Int, perRow: Int, listening: Listening, position: () -> Long, onPlayFrom: (Long) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val mine = scheme.myVoice.copy(alpha = if (listening == Listening.OTHER) 0.25f else 1f)
    val other = scheme.otherVoice.copy(alpha = if (listening == Listening.ME) 0.25f else 1f)
    val cursor = scheme.onSurface
    val startMs = row * ROW_MS.toLong()
    val lengthMs = tracks.lanes[0].size * tracks.barMs.toLong()
    val play by rememberUpdatedState(onPlayFrom)
    val start = formatDuration((startMs / 1000).toInt())
    Column(
        Modifier.padding(horizontal = EDGE)
            .pointerInput(lengthMs) {
                detectTapGestures { play((startMs + (it.x / size.width * ROW_MS).toLong()).coerceIn(0, maxOf(0, lengthMs - 1_000))) }
            }
            .clearAndSetSemantics {
                contentDescription = tr("Přehrát od {0}", start)
                onClick { play(startMs); true }
            }
            .padding(vertical = 6.dp),
    ) {
        Text(start, style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant)
        Canvas(Modifier.fillMaxWidth().height(LANE * tracks.lanes.size + 4.dp)) {
            val step = size.width / perRow
            val lane = LANE.toPx()
            fun draw(bars: FloatArray, top: Float, color: Color) {
                for (i in 0 until minOf(perRow, bars.size - row * perRow)) {
                    val height = (bars[row * perRow + i] * lane).coerceAtLeast(1.5.dp.toPx())
                    drawRoundRect(color, Offset(i * step, top + (lane - height) / 2), Size((step * 0.65f).coerceAtLeast(1f), height), CornerRadius(step / 3))
                }
            }
            draw(tracks.lanes[0], 0f, mine)
            if (tracks.lanes.size == 2) draw(tracks.lanes[1], lane + 4.dp.toPx(), other)
            val now = position() - startMs
            if (now in 0 until ROW_MS && position() > 0) {
                drawRoundRect(cursor, Offset(now.toFloat() / ROW_MS * size.width, 0f), Size(2.5.dp.toPx(), size.height), CornerRadius(1.5.dp.toPx()))
            }
        }
    }
}
