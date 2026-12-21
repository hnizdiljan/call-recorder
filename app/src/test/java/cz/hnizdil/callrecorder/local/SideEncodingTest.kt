package cz.hnizdil.callrecorder.local

import cz.hnizdil.callrecorder.settings.AzureSettings
import cz.hnizdil.callrecorder.settings.TranscriptService
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SideEncodingTest {
    private val parakeet = LocalModels.all.first { it.family == ModelFamily.PARAKEET }.id
    private val whisper = LocalModels.all.first { it.family == ModelFamily.WHISPER }.id

    /** Model s časy slov pozná mluvčí ze společné nahrávky; strany zvlášť by se po každém hovoru převáděly zbytečně. */
    @Test
    fun wordTimingModelNeedsNoSides() {
        assertFalse(AzureSettings(transcriptService = TranscriptService.LOCAL, localModel = parakeet).encodesSides)
    }

    @Test
    fun sidesStayWhereTheyAreUsed() {
        assertTrue("přepis po stranách", AzureSettings(transcriptService = TranscriptService.LOCAL, localModel = whisper).encodesSides)
        assertTrue("Azure po stranách", AzureSettings().encodesSides)
        assertTrue("poslech jedné strany, když se jen nahrává", AzureSettings(transcriptService = TranscriptService.NONE, splitSides = false).encodesSides)
        assertFalse("vypnuté", AzureSettings(splitSides = false).encodesSides)
    }
}
