package cz.hnizdil.callrecorder.processing

import cz.hnizdil.callrecorder.settings.AzureSettings
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody

/** [words] zná jen model v telefonu, který umí časy slov. */
@Serializable
data class TranscribedPhrase(
    val speaker: Int?, val startMs: Long, val durationMs: Long, val text: String, val words: List<SpokenWord> = emptyList(),
)

fun interface Transcriber {
    suspend fun transcribe(audio: File, azure: AzureSettings, phrases: List<String>): List<TranscribedPhrase>
}

/**
 * Přepis přes Azure AI Speech, model MAI-Transcribe: na rozdíl od běžného rychlého přepisu zachytí
 * i tichou druhou stranu. M4A bere, i když to dokumentace neuvádí; jinak vrátí BadAudio.
 * S `maxSpeakers` nebo `channels` tento model nefunguje.
 */
class AzureTranscriber(private val http: AzureHttp) : Transcriber {
    override suspend fun transcribe(audio: File, azure: AzureSettings, phrases: List<String>): List<TranscribedPhrase> {
        val definition = Definition(phraseList = if (phrases.isEmpty()) null else PhraseList(phrases))
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("definition", JSON.encodeToString(definition))
            .addFormDataPart("audio", "audio.${audio.extension}", audio.asRequestBody(audioType(audio).toMediaType()))
            .build()
        val text = http.post(
            azure, "/speechtotext/transcriptions:transcribe?api-version=2025-10-15", "Ocp-Apim-Subscription-Key", body,
        ) { code, answer -> if (code == 400 && "invalid_audio" in answer) ServiceException.BadAudio() else null }
        val result = try {
            JSON.decodeFromString<TranscriptionResult>(text)
        } catch (e: SerializationException) {
            throw ServiceException.Temporary("Azure vrátil nečitelnou odpověď")
        }
        return result.phrases.flatMap { p ->
            val text = p.text.trim().ifEmpty { return@flatMap emptyList() }
            val phrase = TranscribedPhrase(p.speaker, p.offsetMilliseconds, p.durationMilliseconds, text)
            LongPhrases.byWords(phrase, p.words.map { TimedWord(it.offsetMilliseconds, it.durationMilliseconds) }) ?: listOf(phrase)
        }
    }

    private fun audioType(file: File) = when (file.extension) {
        "flac" -> "audio/flac"
        "wav" -> "audio/wav"
        else -> "audio/mp4"
    }

    @Serializable
    private data class Definition(
        val locales: List<String> = listOf("cs"),
        val enhancedMode: EnhancedMode = EnhancedMode(),
        val diarization: Diarization = Diarization(),
        val profanityFilterMode: String = "None",
        val phraseList: PhraseList? = null,
    )

    @Serializable
    private data class EnhancedMode(
        val enabled: Boolean = true,
        val model: String = "MAI-Transcribe-2.5",
        // Časy slov: podle nich se dlouhé věty dělí na kratší s přesným začátkem.
        val modelOptions: ModelOptions = ModelOptions(),
    )
    @Serializable private data class ModelOptions(val timestamps: String = "word")
    @Serializable private data class ResultWord(val offsetMilliseconds: Long = 0, val durationMilliseconds: Long = 0)
    @Serializable private data class Diarization(val enabled: Boolean = true)
    @Serializable private data class PhraseList(val phrases: List<String>)

    /** Bez výchozí hodnoty: odpověď bez vět je chyba, ne nahrávka bez řeči. */
    @Serializable private data class TranscriptionResult(val phrases: List<ResultPhrase>)

    @Serializable
    private data class ResultPhrase(
        val speaker: Int? = null,
        val offsetMilliseconds: Long,
        val durationMilliseconds: Long = 0,
        val text: String = "",
        val words: List<ResultWord> = emptyList(),
    )

    private companion object {
        val JSON = Json { encodeDefaults = true; explicitNulls = false; ignoreUnknownKeys = true }
    }
}
