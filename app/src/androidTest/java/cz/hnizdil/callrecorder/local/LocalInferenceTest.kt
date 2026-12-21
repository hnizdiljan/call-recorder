package cz.hnizdil.callrecorder.local

import androidx.test.platform.app.InstrumentationRegistry
import cz.hnizdil.callrecorder.CallRecorderApp
import cz.hnizdil.callrecorder.data.*
import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import kotlinx.coroutines.flow.first
import cz.hnizdil.callrecorder.processing.SummaryRequest
import cz.hnizdil.callrecorder.settings.AzureSettings
import cz.hnizdil.callrecorder.settings.StepMode
import java.io.File
import java.time.ZonedDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test

class LocalInferenceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun resumeWhisperOnWifi() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("download") == "true")
        val model = Model.WHISPER
        assumeTrue(!model.ready(context) && model.partial(context).length() > 0)
        model.enqueue(context, wifi = true)
        kotlinx.coroutines.withTimeout(120000) {
            while (!model.ready(context)) kotlinx.coroutines.delay(500)
        }
        check(verified(model.file(context), model.bytes, model.sha))
    }

    // Jen pro čistý testovací emulátor se syntetickou nahrávkou.
    @Test fun privateCall() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("pipeline") == "true")
        val app = (context.applicationContext as CallRecorderApp).container
        val audio = File(context.noBackupFilesDir, "models/test.m4a")
        check(audio.exists() && app.callDao.observeAll().first().isEmpty())
        val original = app.azureStore.current()
        check(!original.isConfigured && original.geminiKey.isEmpty())
        val id = app.callDao.insert(CallEntity(startedAt = System.currentTimeMillis(), audioPath = audio.path,
            audioSource = AudioSourceOption.VOICE_RECOGNITION, speakerMethod = SpeakerMethod.OFF,
            localOnly = true, status = CallStatus.RECORDED))
        try {
            app.azureStore.update { it.copy(transcriptMode = StepMode.LOCAL, summaryMode = StepMode.LOCAL, autoTranscribe = true, autoSummary = true) }
            app.transcription.startAfterRecording(id)
            kotlinx.coroutines.withTimeout(300000) {
                app.callDao.observeById(id).first { call ->
                    check(call != null && call.transcriptStatus != StepStatus.FAILED && call.summaryStatus != StepStatus.FAILED) {
                        "${call?.transcriptError} / ${call?.summaryError}"
                    }
                    call.summaryStatus == StepStatus.DONE
                }
            }
            check(app.database.transcriptDao().getPhrases(id).any { it.text.contains("objednáv", true) })
            check(app.database.summaryDao().hasSummary(id))
            check(!app.callDao.getById(id)!!.sendApproved)
        } finally {
            app.azureStore.update { original }
            app.callDao.delete(app.callDao.getById(id)!!)
        }
    }

    @Test fun whisper() = recognizeOrder(Model.WHISPER)
    @Test fun parakeet() = recognizeOrder(Model.PARAKEET)
    @Test fun czechSpeech() = recognizeOrder(Model.CZECH)

    private fun recognizeOrder(model: Model) = runBlocking {
        val wav = File(context.noBackupFilesDir, "models/test.wav")
        assumeTrue(wav.exists() && model.ready(context))
        val phrases = localTranscriber(context).transcribe(wav, AzureSettings(transcriptModel = model), emptyList())
        check(phrases.any { it.text.contains("objednáv", true) && it.durationMs > 0 }) { phrases.toString() }
    }

    @Test fun gemma() = runBlocking {
        assumeTrue(Model.GEMMA.ready(context))
        val request = SummaryRequest(CallDirection.OUTGOING, null, "", ZonedDateTime.now(),
            listOf(true to "Petře, zítra dopoledne ti pošlu objednávku.", false to "Dobře, zavolám ti v pátek."))
        val result = localSummarizer(context).summarize(request, AzureSettings())
        check(result.keyPoints.isNotEmpty() && result.tasks.isNotEmpty()) { result.toString() }
    }
}
