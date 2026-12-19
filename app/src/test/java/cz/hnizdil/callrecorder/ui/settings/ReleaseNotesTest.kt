package cz.hnizdil.callrecorder.ui.settings

import cz.hnizdil.callrecorder.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseNotesTest {
    /** Vydaná verze nesmí zůstat bez popisu novinek. */
    @Test
    fun newestReleaseIsThisVersion() = assertEquals(BuildConfig.VERSION_NAME, RELEASES.first().version)

    @Test
    fun releasesGoFromNewest() {
        val order = compareBy<Release>({ it.date }, { r -> r.version.split(".").fold(0) { n, part -> n * 1_000 + part.toInt() } })
        assertEquals(RELEASES.sortedWith(order.reversed()), RELEASES)
        assertEquals(RELEASES.size, RELEASES.distinctBy { it.version }.size)
        assertTrue(RELEASES.all { it.news.isNotEmpty() })
    }
}
