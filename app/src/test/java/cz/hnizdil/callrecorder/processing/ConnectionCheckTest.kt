package cz.hnizdil.callrecorder.processing

import cz.hnizdil.callrecorder.recording.LevelMeter
import cz.hnizdil.callrecorder.settings.AzureSettings
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ConnectionCheckTest {
    private val fine = Summarizer { _, _ -> CallSummary("", "", emptyList(), emptyList(), emptyList()) }
    @get:Rule val tmp = TemporaryFolder()
    private val azure = AzureSettings("https://a.cognitiveservices.azure.com", "klic")

    @Test
    fun sendsOneSecondOfSilenceAndCleansUp() = runTest {
        var levels = emptyList<Int>()
        assertNull(checkConnection({ audio, _, _ -> levels = LevelMeter.measureWav(audio); emptyList() }, fine, azure, tmp.root))
        assertEquals(listOf(LevelMeter.FLOOR_DBFS), levels)
        assertTrue(tmp.root.list()!!.isEmpty())
    }

    @Test
    fun reportsProblem() = runTest {
        assertEquals("Klíč k Azure neplatí", checkConnection({ _, _, _ -> throw ServiceException.Rejected("Klíč k Azure neplatí") }, fine, azure, tmp.root))
        assertEquals("Chybí připojení k Azure", checkConnection({ _, _, _ -> emptyList() }, fine, AzureSettings(), tmp.root))
        assertTrue(tmp.root.list()!!.isEmpty())
    }

    @Test
    fun fullStorageIsReported() = runTest {
        assertEquals("Test se nepodařilo připravit", checkConnection({ _, _, _ -> emptyList() }, fine, azure, java.io.File(tmp.root, "neni")))
    }

    @Test
    fun missingSummaryModelIsReported() = runTest {
        val message = "Model „gpt“ v Azure není"
        assertEquals(message, checkConnection({ _, _, _ -> emptyList() }, { _, _ -> throw ServiceException.Rejected(message) }, azure, tmp.root))
    }
}
