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
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.recording.LevelMeter
import cz.hnizdil.callrecorder.recording.SilenceDetector
import cz.hnizdil.callrecorder.ui.quietBars

/** Nejhlasitější hodnota v [bucket]-tém úseku ze všech [buckets] sloupců bez alokací. */
internal fun bucketPeakDb(levels: List<Int>, bucket: Int, buckets: Int): Int {
    val size = levels.size
    val from = (bucket.toLong() * size / buckets).toInt()
    val to = maxOf(from + 1, ((bucket + 1).toLong() * size / buckets).toInt()).coerceAtMost(size)
    var maxDb = levels[from]
    for (j in from + 1 until to) {
        val v = levels[j]
        if (v > maxDb) maxDb = v
    }
    return maxDb
}

/** Sloupcový graf hlasitosti po sekundách (−90…0 dBFS); tiché sekundy šedě. */
@Composable
fun LevelGraph(levels: List<Int>, modifier: Modifier = Modifier) {
    val loud = MaterialTheme.colorScheme.primary
    val quiet = MaterialTheme.colorScheme.quietBars
    val silent = levels.count { it < SilenceDetector.SILENT_DBFS }
    Canvas(modifier.fillMaxWidth().height(64.dp).semantics { contentDescription = tr("Hlasitost nahrávky: {0} s zvuku, {1} s ticha", levels.size - silent, silent) }) {
        if (levels.isEmpty()) return@Canvas
        val maxBars = (size.width / 2.dp.toPx()).toInt().coerceAtLeast(1)
        val count = minOf(levels.size, maxBars)
        val barWidth = size.width / count
        val floor = LevelMeter.FLOOR_DBFS.toFloat()
        for (i in 0 until count) {
            val db = bucketPeakDb(levels, i, count)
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
