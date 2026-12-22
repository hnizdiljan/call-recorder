package cz.hnizdil.callrecorder.processing

import cz.hnizdil.callrecorder.i18n.mark
import cz.hnizdil.callrecorder.data.CallDirection
import cz.hnizdil.callrecorder.data.ContactDetails
import cz.hnizdil.callrecorder.data.TaskOwner
import cz.hnizdil.callrecorder.settings.AzureSettings
import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** Čas jako text ISO 8601 pro předání do procesu s modelem. */
private object ZonedDateTimeText : KSerializer<ZonedDateTime> {
    override val descriptor = PrimitiveSerialDescriptor("ZonedDateTime", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: ZonedDateTime) = encoder.encodeString(value.toString())
    override fun deserialize(decoder: Decoder): ZonedDateTime = ZonedDateTime.parse(decoder.decodeString())
}

@Serializable
data class SummaryRequest(
    val direction: CallDirection,
    val otherParty: String?,
    val userName: String,
    @Serializable(with = ZonedDateTimeText::class) val startedAt: ZonedDateTime,
    /** Věty v pořadí: řekl je uživatel? a text. */
    val phrases: List<Pair<Boolean, String>>,
    /** Úkoly, které uživatel z předchozího shrnutí odškrtl. */
    val doneTasks: List<SummaryTask> = emptyList(),
    /** Druhá strana v nahrávce není. */
    val onlyUser: Boolean = false,
    /** false = přepis nerozlišuje mluvčí. */
    val speakersKnown: Boolean = true,
    /** Hovor přes Teams, WhatsApp…, může být skupinový. */
    val inApp: Boolean = false,
    /** Číslo ostatního účastníka u každé věty; prázdné = druhá strana je jeden člověk. */
    val voices: List<Int?> = emptyList(),
    /** Jména a pojmy, které přepis komolí. */
    val vocabulary: List<String> = emptyList(),
    /** V jakém jazyku psát; hovor může být v jiném. */
    val language: String = "cs",
)

@Serializable
data class SummaryTask(val text: String, val owner: TaskOwner, val due: String?, val time: String? = null)

/** [index] je pořadí věty v požadavku. */
@Serializable
data class SummaryCorrection(val index: Int, val text: String, val uncertain: Boolean)

@Serializable
data class CallSummary(
    val title: String,
    val summary: String,
    val keyPoints: List<String>,
    val tasks: List<SummaryTask>,
    /** Null = model přepis neopravuje a dosavadní opravy platí dál. */
    val corrections: List<SummaryCorrection>?,
)

fun interface Summarizer {
    suspend fun summarize(request: SummaryRequest, azure: AzureSettings): CallSummary

    /** Kdo je na druhé straně, když jeho číslo není v kontaktech; prázdné = z přepisu se to nepozná. */
    suspend fun findContact(request: SummaryRequest, azure: AzureSettings): ContactDetails = ContactDetails()
}

/** Shrnutí modelem nasazeným v Azure. */
class AzureSummarizer(http: AzureHttp) : ChatSummarizer(
    AzureChat(http),
    ChatErrors(
        filteredText = mark("Azure obsah hovoru odmítl (filtr obsahu)"), tooLongText = mark("Hovor je na shrnutí příliš dlouhý"),
        refusedText = mark("Model hovor shrnout odmítl"), incompleteText = mark("Azure vrátil neúplné shrnutí"),
    ),
)

/** Shrnutí, úkoly a opravy přeslechů chatovacím modelem; zadání i kontrola odpovědi jsou pro všechny služby stejné. */
open class ChatSummarizer(private val chat: ChatModel, private val errors: ChatErrors) : Summarizer {
    override suspend fun summarize(request: SummaryRequest, azure: AzureSettings): CallSummary {
        val result = chat.ask(azure, PromptWords.of(request.language).summary, describe(request), "call_summary", SCHEMA, errors, Answer.serializer())
        val transcript = request.phrases.joinToString("\n") { it.second }.lowercase()
        return CallSummary(
            title = clean(result.title),
            summary = clean(result.summary),
            keyPoints = result.keyPoints.map(::clean).filter { it.isNotEmpty() },
            tasks = result.tasks.mapNotNull {
                val text = clean(it.text)
                if (!isAcceptableTask(text, transcript)) return@mapNotNull null
                val due = date(it.due)
                SummaryTask(text, owner(it.owner), due, if (due == null) null else hour(it.time))
            },
            corrections = result.corrections.map { SummaryCorrection(it.index, it.text.trim(), it.uncertain) },
        )
    }

    override suspend fun findContact(request: SummaryRequest, azure: AzureSettings): ContactDetails =
        chat.ask(azure, PromptWords.of(request.language).contact, describe(request.copy(doneTasks = emptyList())), "contact", CONTACT_SCHEMA, errors, ContactDetails.serializer())

    private fun describe(request: SummaryRequest) = buildString {
        val words = PromptWords.of(request.language)
        val direction = when (request.direction) {
            CallDirection.INCOMING -> words.incoming
            CallDirection.OUTGOING -> words.outgoing
            CallDirection.UNKNOWN -> words.unknownDirection
        }
        append("${words.direction}: $direction\n")
        append("${words.otherParty}: <kontakt>${plain(request.otherParty ?: words.unknownNumber)}</kontakt>\n")
        if (request.userName.isNotBlank()) append("${words.user}: ${plain(request.userName)}\n")
        append("${words.start}: ${words.moment.format(request.startedAt)}\n")
        // Model počítá dny v týdnu nespolehlivě, opsat je umí.
        append("${words.calendar}: ${(0L..CALENDAR_DAYS).joinToString { words.day.format(request.startedAt.plusDays(it)) }}\n")
        val known = request.vocabulary.take(MAX_WORDS)
        if (known.isNotEmpty()) append("${words.vocabulary}: ${plain(known.joinToString())}\n")
        append("\n")
        if (request.voices.isNotEmpty()) append("${words.voices}\n\n") else if (request.inApp) append("${words.inApp}\n\n")
        if (request.onlyUser) append("${words.onlyUser}\n\n")
        if (request.doneTasks.isNotEmpty()) {
            append("${words.doneTasks}:\n<ukoly>\n")
            request.doneTasks.forEach { append("- ${it.owner.name.lowercase()}: ${plain(it.text)}\n") }
            append("</ukoly>\n\n")
        }
        // Pod jménem z kontaktů model o člověku i píše; číslo ani směr hovoru jméno nenahradí.
        val other = plain(request.otherParty?.takeIf { name -> name.any(Char::isLetter) } ?: words.otherSide)
        append("${words.transcript}:")
        if (!request.speakersKnown) append(" ${words.speakersUnknown}")
        append("\n<prepis>")
        request.phrases.forEachIndexed { i, (isMe, text) ->
            append("\n$i. ")
            if (request.speakersKnown) append("${if (isMe) words.me else voice(request, i, words) ?: other}: ")
            append(plain(text))
        }
        append("\n</prepis>")
    }

    /** Text z hovoru nesmí uzavřít značky, kterými jsou podklady oddělené od zadání. */
    private fun plain(text: String) = text.replace(DELIMITER) { "&lt;${it.groupValues[1]}&gt;" }

    private fun clean(text: String) = text.replace(CONTROL_CHARS, " ").trim()

    /** Odkaz, který v hovoru nezazněl, a nesmyslně dlouhý „úkol“ mohl podstrčit jen text hovoru. */
    private fun isAcceptableTask(text: String, transcript: String) =
        text.isNotBlank() && text.length <= MAX_TASK_LENGTH &&
            URL.findAll(text).all { it.value.trimEnd('.', ',', ';', ')').lowercase() in transcript }

    private fun voice(request: SummaryRequest, i: Int, words: PromptWords): String? =
        if (request.voices.isEmpty()) null else request.voices.getOrNull(i)?.let(words::voice) ?: words.anotherVoice

    private fun owner(value: String) = when (value) {
        "me" -> TaskOwner.ME
        "other" -> TaskOwner.OTHER
        else -> TaskOwner.UNKNOWN
    }

    private fun date(value: String?): String? = try {
        value?.let { LocalDate.parse(it).toString() }
    } catch (e: DateTimeException) {
        null
    }

    private fun hour(value: String?): String? = try {
        value?.let { LocalTime.parse(it).format(HOUR) }
    } catch (e: DateTimeException) {
        null
    }

    @Serializable
    private data class Answer(
        val title: String,
        val summary: String,
        @SerialName("key_points") val keyPoints: List<String>,
        val tasks: List<AnswerTask>,
        val corrections: List<AnswerCorrection>,
    )

    @Serializable private data class AnswerTask(val text: String, val owner: String, val due: String? = null, val time: String? = null)
    @Serializable private data class AnswerCorrection(val index: Int, val text: String, val uncertain: Boolean)

    private companion object {
        const val CALENDAR_DAYS = 14L
        const val MAX_WORDS = 200

        val HOUR: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
        val DELIMITER = Regex("""<(/?(?:prepis|kontakt|ukoly)\b[^>]*)>""", RegexOption.IGNORE_CASE)
        val CONTROL_CHARS = Regex("""[\u0000-\u001F\u007F]+""")
        val URL = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
        const val MAX_TASK_LENGTH = 240

        val SCHEMA: JsonObject = Json.decodeFromString(
            """
            {"type":"object","additionalProperties":false,"required":["title","summary","key_points","tasks","corrections"],"properties":{
              "title":{"type":"string"},
              "summary":{"type":"string"},
              "key_points":{"type":"array","items":{"type":"string"}},
              "tasks":{"type":"array","items":{"type":"object","additionalProperties":false,"required":["text","owner","due","time"],"properties":{
                "text":{"type":"string"},"owner":{"type":"string","enum":["me","other","unknown"]},"due":{"type":["string","null"]},"time":{"type":["string","null"]}}}},
              "corrections":{"type":"array","items":{"type":"object","additionalProperties":false,"required":["index","text","uncertain"],"properties":{
                "index":{"type":"integer"},"text":{"type":"string"},"uncertain":{"type":"boolean"}}}}}}
            """,
        )
    }
}
