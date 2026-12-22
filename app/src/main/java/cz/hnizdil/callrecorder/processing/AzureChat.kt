package cz.hnizdil.callrecorder.processing

import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.settings.AzureSettings
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.serializer
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

/** Hlášky pro uživatele, když model neodpoví. */
class ChatErrors(private val filteredText: String, private val tooLongText: String, private val refusedText: String, private val incompleteText: String) {
    val filtered: String get() = tr(filteredText)
    val tooLong: String get() = tr(tooLongText)
    val refused: String get() = tr(refusedText)
    val incomplete: String get() = tr(incompleteText)
}

/** Chatovací model; odpověď má vždy předepsaný tvar. */
interface ChatModel {
    suspend fun <T> ask(
        azure: AzureSettings, system: String, user: String, name: String, schema: JsonObject, errors: ChatErrors, answer: DeserializationStrategy<T>,
    ): T
}

/** Dotaz chatovacímu modelu nasazenému v Azure. */
class AzureChat(private val http: AzureHttp) : ChatModel {
    suspend inline fun <reified T> ask(azure: AzureSettings, system: String, user: String, name: String, schema: JsonObject, errors: ChatErrors): T =
        ask(azure, system, user, name, schema, errors, serializer<T>())

    override suspend fun <T> ask(
        azure: AzureSettings, system: String, user: String, name: String, schema: JsonObject, errors: ChatErrors, answer: DeserializationStrategy<T>,
    ): T {
        val body = ChatRequest(azure.deployment, listOf(Message("system", system), Message("user", user)), ResponseFormat(JsonSchema(schema, name)))
        val text = http.post(
            azure, "/openai/v1/chat/completions", "api-key",
            JSON.encodeToString(body).toRequestBody("application/json".toMediaType()),
        ) { code, reply ->
            when {
                code == 404 -> ServiceException.Rejected(tr("Model „{0}“ v Azure není", azure.deployment))
                code == 400 && "content_filter" in reply -> ServiceException.Rejected(errors.filtered)
                code == 400 && "context_length_exceeded" in reply -> ServiceException.Rejected(errors.tooLong)
                else -> null
            }
        }
        return try {
            val choice = JSON.decodeFromString<ChatResponse>(text).choices.firstOrNull()
            if (choice?.finishReason == "content_filter") throw ServiceException.Rejected(errors.filtered)
            if (choice?.finishReason == "length") throw ServiceException.Rejected(errors.tooLong)
            if (choice?.message?.refusal != null) throw ServiceException.Rejected(errors.refused)
            if (choice?.finishReason != "stop") throw ServiceException.Temporary(errors.incomplete)
            JSON.decodeFromString(answer, choice.message.content.orEmpty())
        } catch (e: SerializationException) {
            throw ServiceException.Temporary(tr("Azure vrátil nečitelnou odpověď"))
        }
    }

    @Serializable
    private data class ChatRequest(
        val model: String,
        val messages: List<Message>,
        @SerialName("response_format") val responseFormat: ResponseFormat,
        // S „low“ model opravuje přeslechy spolehlivěji než bez uvažování a pořád odpoví do pár sekund.
        @SerialName("reasoning_effort") val reasoningEffort: String = "low",
    )

    @Serializable private data class Message(val role: String, val content: String)
    @Serializable private data class ResponseFormat(@SerialName("json_schema") val jsonSchema: JsonSchema, val type: String = "json_schema")
    @Serializable private data class JsonSchema(val schema: JsonObject, val name: String, val strict: Boolean = true)

    @Serializable private data class ChatResponse(val choices: List<Choice>)
    @Serializable private data class Choice(@SerialName("finish_reason") val finishReason: String? = null, val message: AnswerMessage)
    @Serializable private data class AnswerMessage(val content: String? = null, val refusal: String? = null)

    private companion object {
        val JSON = Json { encodeDefaults = true; ignoreUnknownKeys = true }
    }
}
