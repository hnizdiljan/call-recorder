package cz.hnizdil.callrecorder.ui.detail

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import cz.hnizdil.callrecorder.recording.LevelMeter
import cz.hnizdil.callrecorder.recording.SilenceDetector
import cz.hnizdil.callrecorder.ui.quietBars

/** Sloupcový graf hlasitosti po sekundách (−90…0 dBFS); tiché sekundy šedě. */
@Composable
fun LevelGraph(levels: List<Int>, modifier: Modifier = Modifier) {
    val loud = MaterialTheme.colorScheme.primary
    val quiet = MaterialTheme.colorScheme.quietBars
    val silent = levels.count { it < SilenceDetector.SILENT_DBFS }
    Canvas(modifier.fillMaxWidth().height(64.dp).semantics { contentDescription = "Hlasitost nahrávky: ${levels.size - silent} s zvuku, $silent s ticha" }) {
        if (levels.isEmpty()) return@Canvas
        val barWidth = size.width / levels.size
        val floor = LevelMeter.FLOOR_DBFS.toFloat()
        levels.forEachIndexed { i, db ->
            val fraction = ((db - floor) / -floor).coerceIn(0.02f, 1f)
            val h = size.height * fraction
            drawRect(
                color = if (db < SilenceDetector.SILENT_DBFS) quiet else loud,
                topLeft = Offset(i * barWidth, size.height - h),
                size = Size((barWidth * 0.8f).coerceAtLeast(1f), h),
            )
        }
    }
}
