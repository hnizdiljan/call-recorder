package cz.hnizdil.callrecorder.processing

import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.audioMimeType
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.settings.AzureSettings
import cz.hnizdil.callrecorder.settings.TranscriptService
import java.io.File
import java.util.Base64
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okio.BufferedSink

/** Od této délky Gemini nerozlišuje mluvčí. */
private const val GEMINI_LIMIT_SEC = 15 * 60

/** Půjde hovor této délky přes Gemini? Delší nebo neznámé délky přepisuje Azure. */
fun usesGemini(settings: AzureSettings, durationSec: Int?): Boolean =
    settings.transcriptService == TranscriptService.GEMINI && settings.geminiKey.isNotEmpty() &&
        durationSec != null && durationSec < GEMINI_LIMIT_SEC

/** Smí zvuk hovoru tam, kde se teď přepisuje? Souhlas u soukromého platí jen pro službu, kterou uživatel viděl v dotazu. */
fun AzureSettings.mayHear(call: CallEntity): Boolean = transcribesLocally || !call.localOnly || call.audioTo == recipient(call)

/** Služba, která dostane zvuk hovoru, když se nepřepisuje v telefonu. */
fun AzureSettings.recipient(call: CallEntity): TranscriptService =
    if (usesGemini(this, call.durationSec)) TranscriptService.GEMINI else TranscriptService.AZURE

/** Přepis přes Gemini Transcribe. Google nahrávku ani přepis neukládá (`store: false`). */
class GeminiTranscriber(
    private val http: ServiceHttp,
    private val baseUrl: String = "https://generativelanguage.googleapis.com",
) : Transcriber {
    override suspend fun transcribe(audio: File, azure: AzureSettings, phrases: List<String>): List<TranscribedPhrase> {
        val request = Request(
            input = listOf(Input(data = AUDIO_MARK, mimeType = audioType(audio))),
            config = GenerationConfig(TranscriptionConfig(vocabulary = phrases.take(MAX_VOCABULARY).ifEmpty { null })),
        )
        val text = http.post(
            Service.GEMINI, "$baseUrl/v1beta/interactions", "x-goog-api-key", azure.geminiKey,
            StreamedAudio(JSON.encodeToString(request), audio),
        ) { code, answer ->
            // Neplatný klíč hlásí Google jako chybný požadavek.
            if (code == 400 && ("API_KEY_INVALID" in answer || "API key not valid" in answer)) http.badKey(Service.GEMINI) else null
        }
        return parse(text)
    }

    private fun parse(text: String): List<TranscribedPhrase> {
        val content = try {
            JSON.decodeFromString<Answer>(text).steps.flatMap { it.content }
        } catch (e: SerializationException) {
            throw unreadable()
        }
        val words = content.flatMap { it.annotations }.filter { it.type == "word_info" }
            .map { w -> Word(w.text.trim(), millis(w.start), millis(w.end), w.speaker?.substringAfter(':')?.toIntOrNull()) }
            .filter { it.text.isNotEmpty() }
        if (words.isEmpty() && content.any { it.text.isNotBlank() }) throw ServiceException.Rejected(tr("Gemini nevrátilo časy slov"))
        return sentences(words)
    }

    private fun millis(offset: String): Long =
        ((offset.removeSuffix("s").toDoubleOrNull() ?: throw unreadable()) * 1000).let(Math::round)

    private fun unreadable() = ServiceException.Temporary(tr("Gemini vrátilo nečitelnou odpověď"))

    private fun audioType(file: File) = if (file.extension == "m4a") "audio/m4a" else audioMimeType(file)

    /** Požadavek se zvukem v Base64, který se čte ze souboru po částech; hodinový hovor by se do paměti nevešel. */
    private class StreamedAudio(json: String, private val audio: File) : RequestBody() {
        // Zvuk je v požadavku první, značka ve slovníku uživatele tedy nevadí.
        private val before = json.substringBefore(AUDIO_MARK).encodeToByteArray()
        private val after = json.substringAfter(AUDIO_MARK).encodeToByteArray()

        override fun contentType() = "application/json".toMediaType()

        override fun contentLength() = before.size + (audio.length() + 2) / 3 * 4 + after.size

        override fun writeTo(sink: BufferedSink) {
            sink.write(before)
            // Násobek tří: části Base64 na sebe pak navazují bez výplně uprostřed.
            val part = ByteArray(3 * 16 * 1024)
            audio.inputStream().use { input ->
                while (true) {
                    val n = input.readNBytes(part, 0, part.size)
                    if (n == 0) break
                    sink.write(Base64.getEncoder().encode(if (n == part.size) part else part.copyOf(n)))
                }
            }
            sink.write(after)
        }
    }

    private class Word(val text: String, val startMs: Long, val endMs: Long, val speaker: Int?)

    /** Nová věta začíná změnou mluvčího, po konci věty nebo po delší pauze. */
    private fun sentences(words: List<Word>): List<TranscribedPhrase> {
        val groups = mutableListOf<MutableList<Word>>()
        for (word in words) {
            val last = groups.lastOrNull()?.last()
            val continues = last != null && last.speaker == word.speaker && last.text.last() !in ".?!…" &&
                word.startMs - last.endMs <= MAX_PAUSE_MS
            if (continues) groups.last() += word else groups += mutableListOf(word)
        }
        return groups.map { g ->
            TranscribedPhrase(g[0].speaker, g[0].startMs, g.last().endMs - g[0].startMs, g.joinToString(" ") { it.text })
        }
    }

    @Serializable
    private data class Request(
        val model: String = "gemini-transcribe-1",
        val store: Boolean = false,
        val input: List<Input>,
        @SerialName("generation_config") val config: GenerationConfig,
    )
    @Serializable
    private data class Input(val type: String = "audio", val data: String, @SerialName("mime_type") val mimeType: String)
    @Serializable
    private data class GenerationConfig(@SerialName("transcription_config") val transcription: TranscriptionConfig)
    @Serializable
    private data class TranscriptionConfig(
        // Bez `language_codes` pozná jazyk sám, i když se v hovoru střídají.
        @SerialName("custom_vocabulary") val vocabulary: List<String>?,
        val mode: Mode = Mode(),
    )
    @Serializable
    private data class Mode(
        val type: String = "verbatim",
        @SerialName("diarization_mode") val diarization: String = "speaker",
        @SerialName("timestamp_granularities") val timestamps: List<String> = listOf("word"),
    )

    /** Bez výchozí hodnoty: odpověď bez kroků je chyba, ne nahrávka bez řeči. */
    @Serializable private data class Answer(val steps: List<Step>)
    @Serializable private data class Step(val content: List<Content> = emptyList())
    @Serializable private data class Content(val text: String = "", val annotations: List<Annotation> = emptyList())
    @Serializable
    private data class Annotation(
        val type: String = "",
        val text: String = "",
        @SerialName("start_offset") val start: String = "",
        @SerialName("end_offset") val end: String = "",
        val speaker: String? = null,
    )

    private companion object {
        const val MAX_VOCABULARY = 1000
        const val MAX_PAUSE_MS = 1000
        const val AUDIO_MARK = "@zvuk@"
        val JSON = Json { encodeDefaults = true; explicitNulls = false; ignoreUnknownKeys = true; coerceInputValues = true }
    }
}
