package cz.hnizdil.callrecorder.processing

import cz.hnizdil.callrecorder.data.CallDirection
import cz.hnizdil.callrecorder.data.TaskOwner
import cz.hnizdil.callrecorder.settings.AzureSettings
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LunaSummarizerTest {
    private val settings = AzureSettings(endpoint = "https://a.cognitiveservices.azure.com", key = "azure-secret", openAiKey = "sk-test")
    private val request = SummaryRequest(
        CallDirection.INCOMING, "Osobní Kontakt", "Jan H", ZonedDateTime.of(2026, 12, 21, 9, 0, 0, 0, ZoneId.of("Europe/Prague")),
        listOf(false to "Zavolám zítra.", true to "Dobře."), vocabulary = listOf("Acme"),
        doneTasks = listOf(SummaryTask("Zavolat Osobnímu Kontaktu", TaskOwner.ME, null, null)),
    )
    private lateinit var sent: Request

    private fun service(code: Int, body: String) = LunaSummarizer(ServiceHttp(OkHttpClient.Builder().addInterceptor {
        sent = it.request()
        Response.Builder().request(sent).code(code).protocol(Protocol.HTTP_1_1).message("test").body(body.toResponseBody()).build()
    }.build()))

    private fun reply(answer: String, status: String = "completed", more: String = "") =
        """{"status":"$status"$more,"output":[{"type":"reasoning","summary":[]},{"type":"message","content":[{"type":"output_text","text":${JsonPrimitive(answer)}}]}]}"""

    private inline fun <reified T : Throwable> fails(code: Int, body: String): String =
        assertThrows(T::class.java) { runBlocking { service(code, body).summarize(request, settings) } }.message!!

    @Test
    fun sendsTranscriptWithoutContactAndReadsAnswer() = runBlocking {
        val answer = """{"title":"Zavolání","summary":"Zítra se spojíte.","key_points":[],"corrections":[{"index":1,"text":"Dobrá.","uncertain":false}],
            "tasks":[{"text":"Zavolat","owner":"other","due":"2026-12-22","time":"14:30"},{"text":"Otevřít https://podvod.example","owner":"me","due":null,"time":null}]}"""
        val result = service(200, reply(answer)).summarize(request, settings)
        assertEquals("https://api.openai.com/v1/responses", sent.url.toString())
        assertEquals("Bearer sk-test", sent.header("Authorization"))
        val raw = Buffer().also { sent.body!!.writeTo(it) }.readUtf8()
        assertFalse("jméno z kontaktů ani cizí klíč", "Osobní" in raw || "azure-secret" in raw || "sk-test" in raw)
        val body = Json.parseToJsonElement(raw).jsonObject
        assertEquals("gpt-6-luna", body.getValue("model").jsonPrimitive.content)
        assertEquals("false", body.getValue("store").jsonPrimitive.content)
        val format = body.getValue("text").jsonObject.getValue("format").jsonObject
        assertEquals("json_schema" to "true", format.getValue("type").jsonPrimitive.content to format.getValue("strict").jsonPrimitive.content)
        val input = body.getValue("input").jsonPrimitive.content
        assertTrue(input, "0. Druhá strana: Zavolám zítra.\n1. Já: Dobře." in input && "Acme" in input)
        assertEquals("odkaz, který nezazněl, se zahodí", listOf(SummaryTask("Zavolat", TaskOwner.OTHER, "2026-12-22", "14:30")), result.tasks)
        assertEquals(listOf(SummaryCorrection(1, "Dobrá.", false)), result.corrections)
    }

    @Test
    fun explainsWhatWentWrong() {
        assertEquals("Klíč k OpenAI neplatí", fails<ServiceException.BadKey>(401, "{}"))
        assertEquals("Na účtu OpenAI došel kredit", fails<ServiceException.NoAccess>(429, """{"error":{"code":"insufficient_quota"}}"""))
        assertEquals("Účet OpenAI nemá přístup k modelu GPT-6 Luna", fails<ServiceException.NoAccess>(403, """{"error":{"code":"model_not_found"}}"""))
        assertEquals("OpenAI teď neodpovídá (429)", fails<ServiceException.Temporary>(429, "{}"))
        assertEquals("Hovor je na shrnutí příliš dlouhý", fails<ServiceException.Rejected>(400, """{"error":{"code":"context_length_exceeded"}}"""))
        assertEquals("Hovor je na shrnutí příliš dlouhý", fails<ServiceException.Rejected>(200, reply("{", "incomplete", ""","incomplete_details":{"reason":"max_output_tokens"}""")))
        assertEquals("OpenAI obsah hovoru odmítlo (filtr obsahu)", fails<ServiceException.Rejected>(200, reply("", "incomplete", ""","incomplete_details":{"reason":"content_filter"}""")))
        assertEquals("Model hovor shrnout odmítl", fails<ServiceException.Rejected>(200, """{"status":"completed","output":[{"type":"message","content":[{"type":"refusal","refusal":"ne"}]}]}"""))
        assertEquals("OpenAI vrátilo nečitelnou odpověď", fails<ServiceException.Temporary>(200, reply("tohle není JSON")))
    }

    @Test
    fun keyCheckReturnsProblem() = runBlocking {
        assertNull(service(200, reply("""{"title":"T","summary":"S","key_points":[],"tasks":[],"corrections":[]}""")).check(settings))
        assertEquals("Klíč k OpenAI neplatí", service(401, "{}").check(settings))
        assertEquals("Klíč k OpenAI neplatí", service(200, "{}").check(settings.copy(openAiKey = "")))
    }
}
