package cz.hnizdil.callrecorder.local

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cz.hnizdil.callrecorder.data.CallDirection
import cz.hnizdil.callrecorder.data.TaskOwner
import cz.hnizdil.callrecorder.processing.SummaryRequest
import cz.hnizdil.callrecorder.settings.AzureSettings
import java.io.File
import java.time.ZonedDateTime
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Modely v procesu `:ai`. Jen na emulátoru: model se předem stáhne v aplikaci a syntetická nahrávka se uloží jako
 * `no_backup/test.wav`; co chybí, se přeskočí. Model přepisu jde vybrat argumentem `model`.
 */
@RunWith(AndroidJUnit4::class)
class AiServiceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = ModelStore(File(context.noBackupFilesDir, "models"))
    /** Zkušební hovory v databázi nejsou, takže se po nich rozpracovaný text musí smazat jako po smazaném hovoru. */
    private val client = AiClient(context, exists = { false })
    private val audio = File(context.noBackupFilesDir, "test.wav")

    private fun transcriptModel() = InstrumentationRegistry.getArguments().getString("model") ?: "parakeet-ultra"

    private suspend fun transcribe(call: Long) = withContext(AiCall(call)) {
        client.transcriber.transcribe(audio, AzureSettings(localModel = transcriptModel()), emptyList())
    }

    @Test fun transcribesInSeparateProcess() = runBlocking {
        assumeTrue(audio.exists() && store.isReady(transcriptModel()))
        val start = System.currentTimeMillis()
        val phrases = transcribe(-1)
        Log.i("AiServiceTest", "${transcriptModel()} ${System.currentTimeMillis() - start} ms: " + phrases.joinToString { "${it.startMs}+${it.durationMs} ${it.text}" })
        assertTrue(phrases.isNotEmpty() && phrases.all { it.durationMs > 0 })
        assertTrue(phrases.zipWithNext().all { (a, b) -> a.startMs <= b.startMs })
        assertFalse(File(aiProgress(context), "-1").exists())
        assertFalse(client.run.value!!.running)
    }

    /** Hovor během přepisu výpočet zastaví a po něm naváže se stejným výsledkem. */
    @Test fun callPausesTranscription() = runBlocking {
        assumeTrue(audio.exists() && store.isReady(transcriptModel()))
        val expected = transcribe(-2)
        try {
            val work = async { transcribe(-3) }
            withTimeout(120_000) { while ((client.run.value?.chunk ?: 0) < 2 || client.run.value?.running != true) delay(20) }
            AiClient.callActive.value = true
            delay(3_000)
            assertFalse(work.isCompleted)
            assertTrue("hotové úseky zůstaly", File(aiProgress(context), "-3").walk().any { it.isFile })
            AiClient.callActive.value = false
            assertEquals(expected, withTimeout(300_000) { work.await() })
        } finally {
            AiClient.callActive.value = false
        }
    }

    @Test fun summarizesInSeparateProcess() = runBlocking {
        val model = LocalModels.summaries.firstOrNull(store::isReady)
        assumeTrue(model != null)
        val request = SummaryRequest(
            CallDirection.OUTGOING, "Petr Malý", "", ZonedDateTime.parse("2026-12-21T09:00:00+01:00"),
            listOf(
                true to "Dobrý den, volám kvůli opravě vrat. Cena bude osmnáct tisíc korun.",
                false to "To je v pořádku. Já objednám zámečníka na středu.",
                true to "Dobře. Smlouvu vám pošlu zítra do 9:00.",
            ),
        )
        val start = System.currentTimeMillis()
        val summary = withContext(AiCall(-4)) { client.summarizer.summarize(request, AzureSettings(summaryModel = model!!.id)) }
        Log.i("AiServiceTest", "${model!!.id} ${System.currentTimeMillis() - start} ms: $summary")
        assertTrue(summary.title.isNotBlank() && summary.summary.isNotBlank())
        assertTrue(summary.tasks.any { it.owner == TaskOwner.ME })
    }
}
