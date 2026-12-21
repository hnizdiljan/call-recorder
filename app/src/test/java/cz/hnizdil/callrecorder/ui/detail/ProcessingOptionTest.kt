package cz.hnizdil.callrecorder.ui.detail

import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.local.Model
import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.AzureSettings
import cz.hnizdil.callrecorder.settings.StepMode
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
    private val local = AzureSettings(transcriptMode = StepMode.LOCAL, summaryMode = StepMode.LOCAL, transcriptModel = Model.PARAKEET, summaryModel = Model.GEMMA)

    @Test fun privateCallRequiresEachLocalStep() {
        val privateCall = call.copy(localOnly = true, sendApproved = true)
        for (transcript in listOf(true, false)) {
            val once = processingOption(privateCall, cloud, transcript) { true }
            assertNull(once.setup)
            assertTrue(once.oneShot)
            assertFalse(once.description.contains("Azure"))
            assertEquals(SettingsPage.MODELS, processingOption(privateCall, cloud, transcript) { false }.setup)
            assertEquals(SettingsPage.PROCESSING, processingOption(privateCall, AzureSettings(), transcript) { true }.setup)
            assertFalse(processingOption(call, cloud, transcript) { true }.oneShot)
            assertEquals(SettingsPage.MODELS, processingOption(privateCall, local, transcript) { false }.setup)
            assertNull(processingOption(privateCall, local, transcript) { true }.setup)
        }
    }

    @Test fun selectedModelsAreCheckedIndependently() {
        val transcript = processingOption(call, local, true) { it == Model.PARAKEET }
        assertNull(transcript.setup)
        assertTrue(transcript.description.contains(Model.PARAKEET.title))
        val summary = processingOption(call, local, false) { it == Model.PARAKEET }
        assertEquals(SettingsPage.MODELS, summary.setup)
        assertTrue(summary.description.contains(Model.GEMMA.title))
    }

    @Test fun cloudTranscriptionDoesNotRequireLocalSummaryDownload() {
        val mixed = cloud.copy(summaryMode = StepMode.LOCAL, autoSummary = true)
        val option = processingOption(call, mixed, true) { false }
        assertNull(option.setup)
        assertTrue(option.description.contains("Azure"))
        assertTrue(option.description.contains(mixed.summaryModel.title))
        assertEquals(SettingsPage.MODELS, processingOption(call, mixed, false) { false }.setup)
    }

    @Test fun disabledStepsStayDisabledEvenWithCredentialsAndModels() {
        val off = cloud.copy(transcriptMode = StepMode.OFF, summaryMode = StepMode.OFF)
        for (transcript in listOf(true, false)) {
            assertEquals(SettingsPage.PROCESSING, processingOption(call, off, transcript) { true }.setup)
            assertFalse(processingOption(call.copy(localOnly = true), off, transcript) { true }.oneShot)
        }
    }

    @Test fun automaticCloudSummaryIsDisclosedOnlyWhenAllowed() {
        val mixed = cloud.copy(transcriptMode = StepMode.LOCAL, autoSummary = true)
        assertTrue(processingOption(call, mixed, true) { true }.description.contains("Azure"))
        assertFalse(processingOption(call.copy(localOnly = true), mixed, true) { true }.description.contains("Azure"))
        assertFalse(processingOption(call, mixed.copy(autoSummary = false), true) { true }.description.contains("Azure"))
    }
}
