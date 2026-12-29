package cz.hnizdil.callrecorder.ui.detail

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.mutableIntStateOf
import cz.hnizdil.callrecorder.data.PhraseEntity
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class TranscriptListTest {
    /** Tlačítko mizí, když je nadpis první na obrazovce. Kdyby tím změnil výšku, přepis by se na tom místě cukal. */
    @Test fun `nadpis prepisu je stejne vysoky s tlacitkem i bez nej`() {
        assertEquals(titleHeight(canExpand = true), titleHeight(canExpand = false))
    }

    private fun titleHeight(canExpand: Boolean): Int {
        val list = LazyListState()
        val phrases = List(9) { PhraseEntity(it + 1L, callId = 1, speaker = null, isMe = true, startMs = it * 1_000L, durationMs = 900, text = "Věta") }
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { activity ->
            activity.get().setContent {
                LazyColumn(state = list) { transcript(phrases, "Jana", mutableIntStateOf(-1), null, knowsSpeakers = true, { canExpand }) {} }
            }
            shadowOf(Looper.getMainLooper()).idle()
            return list.layoutInfo.visibleItemsInfo.first { it.key == "transcript-title" }.size
        }
    }
}
