package cz.hnizdil.callrecorder.processing

import cz.hnizdil.callrecorder.data.CallDirection
import cz.hnizdil.callrecorder.data.ContactDetails
import cz.hnizdil.callrecorder.i18n.Texts
import cz.hnizdil.callrecorder.i18n.mark
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.settings.AzureSettings
import cz.hnizdil.callrecorder.settings.cleanKey
import java.time.ZonedDateTime
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** Dotaz modelu GPT-6 Luna přes vlastní klíč k OpenAI. Odpověď se u OpenAI neukládá k dalšímu použití (`store: false`). */
class OpenAiChat(private val http: ServiceHttp, private val baseUrl: String = "https://api.openai.com") : ChatModel {
    override suspend fun <T> ask(
        azure: AzureSettings, system: String, user: String, name: String, schema: JsonObject, errors: ChatErrors, answer: DeserializationStrategy<T>,
    ): T {
        // Nepovolený znak by OkHttp ohlásil výjimkou, která obsahuje celý klíč.
        val key = cleanKey(azure.openAiKey) ?: throw http.badKey(Service.OPENAI)
        val body = Question(system, user, TextFormat(JsonFormat(name, schema)))
        val reply = http.send(
            Service.OPENAI,
            Request.Builder().url("$baseUrl/v1/responses").header("Authorization", "Bearer $key")
                .post(JSON.encodeToString(body).toRequestBody("application/json".toMediaType())).build(),
        )
        if (reply.code != 200) throw when {
            // Vyčerpaný kredit hlásí OpenAI stejně jako přetížení, čekání ale nepomůže.
            reply.code == 429 && ("insufficient_quota" in reply.text || "credit_balance_exhausted" in reply.text) ->
                ServiceException.NoAccess(tr("Na účtu OpenAI došel kredit"))
            // Klíč platí, jen nesmí k modelu; hláška o neplatném klíči by vedla k jeho zbytečné výměně.
            reply.code == 403 || reply.code == 404 -> ServiceException.NoAccess(tr("Účet OpenAI nemá přístup k modelu GPT-6 Luna"))
            reply.code == 400 && "context_length_exceeded" in reply.text -> ServiceException.Rejected(errors.tooLong)
            else -> http.failure(Service.OPENAI, reply.code)
        }
        return try {
            val response = JSON.decodeFromString<Reply>(reply.text)
            val parts = response.output.flatMap { it.content }
            when {
                response.incomplete?.reason == "content_filter" -> throw ServiceException.Rejected(errors.filtered)
                response.incomplete?.reason == "max_output_tokens" -> throw ServiceException.Rejected(errors.tooLong)
                parts.any { it.type == "refusal" } -> throw ServiceException.Rejected(errors.refused)
                response.status != "completed" -> throw ServiceException.Temporary(errors.incomplete)
            }
            JSON.decodeFromString(answer, parts.filter { it.type == "output_text" }.joinToString("") { it.text.orEmpty() })
        } catch (e: SerializationException) {
            throw ServiceException.Temporary(tr("OpenAI vrátilo nečitelnou odpověď"))
        }
    }

    @Serializable
    private data class Question(
        val instructions: String,
        val input: String,
        val text: TextFormat,
        val model: String = "gpt-6-luna",
        val reasoning: Reasoning = Reasoning(),
        val store: Boolean = false,
    )

    @Serializable private data class Reasoning(val effort: String = "low")
    @Serializable private data class TextFormat(val format: JsonFormat)
    @Serializable private data class JsonFormat(val name: String, val schema: JsonObject, val type: String = "json_schema", val strict: Boolean = true)

    @Serializable
    private data class Reply(val status: String? = null, val output: List<Item> = emptyList(), @SerialName("incomplete_details") val incomplete: Incomplete? = null)
    @Serializable private data class Incomplete(val reason: String? = null)
    @Serializable private data class Item(val content: List<Part> = emptyList())
    @Serializable private data class Part(val type: String, val text: String? = null)

    private companion object {
        val JSON = Json { encodeDefaults = true; ignoreUnknownKeys = true }
    }
}

/**
 * Shrnutí modelem GPT-6 Luna. Jméno ani číslo z kontaktů se k přepisu nepřidává, OpenAI je k práci nepotřebuje.
 * Hotové úkoly taky ne: jméno do nich mohlo napsat dřívější shrnutí od Azure.
 */
class LunaSummarizer(http: ServiceHttp, baseUrl: String = "https://api.openai.com") : ChatSummarizer(
    OpenAiChat(http, baseUrl),
    ChatErrors(
        filteredText = mark("OpenAI obsah hovoru odmítlo (filtr obsahu)"), tooLongText = mark("Hovor je na shrnutí příliš dlouhý"),
        refusedText = mark("Model hovor shrnout odmítl"), incompleteText = mark("OpenAI vrátilo neúplné shrnutí"),
    ),
) {
    override suspend fun summarize(request: SummaryRequest, azure: AzureSettings): CallSummary =
        super.summarize(request.copy(otherParty = null, doneTasks = emptyList()), azure)

    override suspend fun findContact(request: SummaryRequest, azure: AzureSettings): ContactDetails =
        super.findContact(request.copy(otherParty = null), azure)

    /** Ověří klíč shrnutím jedné věty; vrací popis problému, nebo null. */
    suspend fun check(settings: AzureSettings): String? = try {
        summarize(SummaryRequest(CallDirection.UNKNOWN, null, "", ZonedDateTime.now(), listOf(true to tr("Dobrý den, to je jen zkouška.")), language = Texts.output.toLanguageTag()), settings)
        null
    } catch (e: ServiceException) {
        e.message
    }
}
