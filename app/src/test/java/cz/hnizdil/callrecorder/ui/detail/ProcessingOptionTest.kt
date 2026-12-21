package cz.hnizdil.callrecorder.ui.detail

import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.local.Model
import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.AzureSettings
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import cz.hnizdil.callrecorder.ui.settings.SettingsPage
import org.junit.Assert.*
import org.junit.Test

class ProcessingOptionTest {
    private val call = CallEntity(
        startedAt = 0, audioSource = AudioSourceOption.VOICE_RECOGNITION,
        speakerMethod = SpeakerMethod.OFF, status = CallStatus.RECORDED,
    )
    private val cloud = AzureSettings("https://a.cognitiveservices.azure.com", "key")
    private val local = AzureSettings(localTranscript = true, localSummary = true, transcriptModel = Model.BASE, summaryModel = Model.QWEN)

    @Test fun privateCallRequiresEachLocalStep() {
        val privateCall = call.copy(localOnly = true, sendApproved = true)
        for (transcript in listOf(true, false)) {
            assertEquals(SettingsPage.MODELS, processingOption(privateCall, cloud, transcript) { true }.setup)
            assertEquals(SettingsPage.MODELS, processingOption(privateCall, local, transcript) { false }.setup)
            assertNull(processingOption(privateCall, local, transcript) { true }.setup)
        }
    }

    @Test fun selectedModelsAreCheckedIndependently() {
        val transcript = processingOption(call, local, true) { it == Model.BASE }
        assertNull(transcript.setup)
        assertTrue(transcript.description.contains(Model.BASE.title))
        val summary = processingOption(call, local, false) { it == Model.BASE }
        assertEquals(SettingsPage.MODELS, summary.setup)
        assertTrue(summary.description.contains(Model.QWEN.title))
    }

    @Test fun automaticCloudSummaryIsDisclosedOnlyWhenAllowed() {
        val mixed = cloud.copy(localTranscript = true, autoSummary = true)
        assertTrue(processingOption(call, mixed, true) { true }.description.contains("Azure"))
        assertFalse(processingOption(call.copy(localOnly = true), mixed, true) { true }.description.contains("Azure"))
        assertFalse(processingOption(call, mixed.copy(autoSummary = false), true) { true }.description.contains("Azure"))
    }
}
