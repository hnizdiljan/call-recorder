package cz.hnizdil.callrecorder.ui.settings

import android.os.Build
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import cz.hnizdil.callrecorder.CallRecorderApp
import cz.hnizdil.callrecorder.data.*
import cz.hnizdil.callrecorder.recording.WavWriter
import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import cz.hnizdil.callrecorder.settings.StepMode
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Only for screenshots on an empty emulator. Leaves the examples in place until the emulator is reset. */
class ModelScreens {
    @Test fun seed() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("screens") == "true")
        check(Build.HARDWARE in setOf("ranchu", "goldfish") || Build.MODEL.startsWith("sdk_gphone"))
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val app = (ctx.applicationContext as CallRecorderApp).container
        check(app.callDao.observeAll().first().isEmpty())
        val original = app.azureStore.current()
        check(original.key.isBlank() && original.geminiKey.isBlank())
        val mode = if (args.getString("cloud") == "true") StepMode.CLOUD else StepMode.LOCAL
        app.azureStore.update {
            it.copy(transcriptMode = mode, summaryMode = mode, autoTranscribe = false, autoSummary = false)
        }
        val now = System.currentTimeMillis()
        for (index in 0..3) {
            val file = File(ctx.noBackupFilesDir, "studio-example-$index.wav")
            WavWriter(file).use { writer ->
                val second = ShortArray(16000)
                repeat(12) { writer.write(second, second.size) }
            }
            val id = app.callDao.insert(CallEntity(
                startedAt = now - (index + 1) * 600_000L, durationSec = 12, contactName = "Petra Nováková",
                direction = CallDirection.INCOMING, audioPath = file.path, audioSource = AudioSourceOption.MIC,
                speakerMethod = SpeakerMethod.OFF, localOnly = true, status = CallStatus.RECORDED,
                transcriptStatus = if (index == 2) StepStatus.FAILED else StepStatus.NONE,
                transcriptError = if (index == 2) "Pro přepis není dost volné RAM. Zavřete ostatní aplikace a zkuste to znovu." else null,
            ))
            if (index % 2 == 1) {
                check(app.database.transcriptDao().replace(id, listOf(
                    PhraseEntity(callId = id, startMs = 0, durationMs = 5000, speaker = 0, isMe = false, text = "Pošleš mi zítra dopoledne návrh smlouvy?"),
                    PhraseEntity(callId = id, startMs = 5500, durationMs = 4500, speaker = 1, isMe = true, text = "Ano, do deseti ho budeš mít v e-mailu."),
                ), summarize = false))
                if (index == 3) check(app.database.summaryDao().setStatus(
                    id, StepStatus.FAILED, "Pro pracovní soubory modelu není dost místa. Uvolněte místo v telefonu.",
                ) == 1)
            }
            Log.i("ModelScreens", "index=$index callId=$id")
        }
    }
}
