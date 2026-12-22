package cz.hnizdil.callrecorder.processing

import cz.hnizdil.callrecorder.data.CallDirection
import cz.hnizdil.callrecorder.data.TaskOwner
import cz.hnizdil.callrecorder.settings.AzureSettings
import java.time.ZonedDateTime
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class LunaSummarizerTest {
    private val settings = AzureSettings(key = "azure-secret", openAiKey = "sk-test")
    private val request = SummaryRequest(
        CallDirection.INCOMING, "Osobní kontakt", "Jméno uživatele", ZonedDateTime.now(),
        listOf(false to "Zavolám zítra."), speakersKnown = false,
    )
    private lateinit var sent: okhttp3.Request
    private fun service(code: Int, body: String) = LunaSummarizer(ServiceHttp(OkHttpClient.Builder().addInterceptor {
        sent = it.request()
        Response.Builder().request(sent).code(code).protocol(Protocol.HTTP_1_1).message("test").body(body.toResponseBody()).build()
    }.build()))

    @Test fun sendsOnlyTranscriptAndParsesTasks() = runBlocking {
        val answer = """{"title":"Zavolání","summary":"Zítra se spojíte.","keyPoints":[],"tasks":[{"text":"Zavolat","owner":"unknown","due":"2026-12-22","time":"14:30"}]}"""
        val response = """{"status":"completed","output":[{"type":"reasoning"},{"type":"message","content":[{"type":"output_text","text":${JsonPrimitive(answer)}}]}]}"""
        val result = service(200, response).summarize(request, settings)
        assertEquals("https://api.openai.com/v1/responses", sent.url.toString())
        assertEquals("Bearer sk-test", sent.header("Authorization"))
        val raw = Buffer().also { sent.body!!.writeTo(it) }.readUtf8()
        assertFalse(raw.contains("Osobní kontakt") || raw.contains("Jméno uživatele") || raw.contains("azure-secret"))
        val body = Json.parseToJsonElement(raw).jsonObject
        assertEquals(JsonPrimitive("Vrať JSON podle zadání. Přepis:\nZavolám zítra."), body["input"])
        assertEquals(JsonPrimitive("gpt-6-luna"), body["model"])
        assertEquals(JsonPrimitive(false), body["store"])
        assertEquals(SummaryTask("Zavolat", TaskOwner.UNKNOWN, "2026-12-22", "14:30"), result.tasks.single())
    }

    @Test fun errorsNeverExposeServerTextOrCredentials() = runBlocking {
        for ((code, text) in listOf(401 to "sk-test", 429 to "insufficient_quota sk-test", 200 to "sk-test")) {
            val error = runCatching { service(code, text).summarize(request, settings) }.exceptionOrNull()
            assertTrue(error is ServiceException.Rejected)
            assertFalse(error!!.message!!.contains("sk-test"))
        }
    }
}
