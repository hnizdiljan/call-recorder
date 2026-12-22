package cz.hnizdil.callrecorder.processing

import cz.hnizdil.callrecorder.data.CallDirection
import cz.hnizdil.callrecorder.i18n.Texts
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.recording.WavWriter
import cz.hnizdil.callrecorder.settings.AzureSettings
import java.io.File
import java.io.IOException
import java.time.ZonedDateTime

/** Ověří připojení k Azure přepisem jedné sekundy ticha a shrnutím jedné věty; vrací popis problému, nebo null. */
suspend fun checkConnection(transcriber: Transcriber, summarizer: Summarizer, azure: AzureSettings, tempDir: File): String? {
    if (!azure.isConfigured) return tr("Chybí připojení k Azure")
    return checkTranscriber(transcriber, azure, tempDir) {
        summarizer.summarize(
            SummaryRequest(CallDirection.UNKNOWN, null, "", ZonedDateTime.now(), listOf(true to tr("Dobrý den, to je jen zkouška.")), language = Texts.output.toLanguageTag()), azure,
        )
    }
}

/** Ověří klíč přepisem jedné sekundy ticha; [then] může přidat další krok. Vrací popis problému, nebo null. */
suspend fun checkTranscriber(transcriber: Transcriber, settings: AzureSettings, tempDir: File, then: suspend () -> Unit = {}): String? {
    var wav: File? = null
    return try {
        wav = File.createTempFile("test", ".wav", tempDir)
        WavWriter(wav).use { it.write(ShortArray(16_000), 16_000) }
        transcriber.transcribe(wav, settings, emptyList())
        then()
        null
    } catch (e: ServiceException) {
        e.message
    } catch (e: IOException) {
        tr("Test se nepodařilo připravit")
    } finally {
        wav?.delete()
    }
}
