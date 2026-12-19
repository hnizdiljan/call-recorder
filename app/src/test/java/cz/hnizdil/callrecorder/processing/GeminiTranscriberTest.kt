package cz.hnizdil.callrecorder.processing

import cz.hnizdil.callrecorder.settings.AzureSettings
import java.util.Base64
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout

class GeminiTranscriberTest {
    @get:Rule val tmp = TemporaryFolder()
    @get:Rule val timeout: Timeout = Timeout.seconds(20)
    private val server = MockWebServer()
    private val transcriber by lazy { GeminiTranscriber(ServiceHttp(), server.url("/").toString().trimEnd('/')) }
    private val settings = AzureSettings(endpoint = "https://a.cognitiveservices.azure.com", key = "azure-klic", geminiKey = "gemini-klic")
    private val audio by lazy { tmp.newFile("a.m4a").apply { writeBytes("ZVUK".toByteArray()) } }

    @Before fun start() = server.start()
    @After fun stop() = server.close()

    private fun respond(code: Int, body: String) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse.Builder().code(code).body(body).build()
        }
    }
    private fun transcribe(vocabulary: List<String> = emptyList(), with: AzureSettings = settings) =
        runBlocking { transcriber.transcribe(audio, with, vocabulary) }
    private fun word(text: String, from: String, to: String, speaker: Int? = 0) =
        """{"type":"word_info","text":"$text","start_offset":"$from","end_offset":"$to"${speaker?.let { ""","speaker":"spk:$it"""" }.orEmpty()}}"""
    private fun answer(vararg words: String) =
        """{"steps":[{"content":[{"type":"text","text":"x","annotations":[${words.joinToString(",")}]}]}]}"""

    @Test
    fun sendsAudioWithoutStoringIt() {
        respond(200, answer(word("a", "0s", "1s")))
        transcribe(listOf("Jan Novák", "Contoso"))
        val request = server.takeRequest()
        assertEquals("/v1beta/interactions", request.target)
        assertEquals("gemini-klic", request.headers["x-goog-api-key"])
        val expected = """{"model":"gemini-transcribe-1","store":false,
            "input":[{"type":"audio","data":"WlZVSw==","mime_type":"audio/m4a"}],
            "generation_config":{"transcription_config":{"language_codes":["cs-CZ"],"custom_vocabulary":["Jan Novák","Contoso"],
            "mode":{"type":"verbatim","diarization_mode":"speaker","timestamp_granularities":["word"]}}}}"""
        val body = request.body!!.utf8()
        assertEquals(Json.parseToJsonElement(expected), Json.parseToJsonElement(body))
        assertFalse("azure-klic" in body)
    }

    /** Zvuk se posílá po částech; musí na sebe navazovat a slovník s podobným textem ho nesmí rozbít. */
    @Test
    fun longAudioArrivesUnchanged() {
        val bytes = ByteArray(200_000) { (it * 31 / 7).toByte() }
        audio.writeBytes(bytes)
        respond(200, answer(word("a", "0s", "1s")))
        transcribe(listOf("@zvuk@"))
        val request = server.takeRequest()
        val body = request.body!!.utf8()
        assertEquals(request.headers["Content-Length"], body.length.toString())
        val input = Json.parseToJsonElement(body).jsonObject.getValue("input").jsonArray.single().jsonObject
        assertArrayEquals(bytes, Base64.getDecoder().decode(input.getValue("data").jsonPrimitive.content))
        assertTrue("@zvuk@" in body)
    }

    @Test
    fun emptyVocabularyIsLeftOut() {
        respond(200, answer(word("a", "0s", "1s")))
        transcribe()
        assertFalse("custom_vocabulary" in server.takeRequest().body!!.utf8())
    }

    @Test
    fun wordsBecomeSentencesOfOneSpeaker() {
        respond(
            200,
            answer(
                word("Dobrý", "0.160s", "0.560s"), word("den.", "0.560s", "1.120s"), word("Volám", "1.200s", "1.500s"),
                word("Ano?", "1.600s", "1.900s", 1), word("kvůli", "2s", "2.300s"), word("střeše", "4.100s", "4.500s"),
            ),
        )
        assertEquals(
            listOf(
                TranscribedPhrase(0, 160, 960, "Dobrý den."), TranscribedPhrase(0, 1200, 300, "Volám"),
                TranscribedPhrase(1, 1600, 300, "Ano?"), TranscribedPhrase(0, 2000, 300, "kvůli"), TranscribedPhrase(0, 4100, 400, "střeše"),
            ),
            transcribe(),
        )
    }

    @Test
    fun missingSpeakerIsUnknown() {
        respond(200, answer(word("Haló", "0.1s", "0.5s", null)))
        assertEquals(listOf(TranscribedPhrase(null, 100, 400, "Haló")), transcribe())
    }

    /** Text bez časů by jinak vypadal jako nahrávka beze slov. */
    @Test
    fun textWithoutWordsIsAnError() {
        respond(200, """{"steps":[{"content":[{"type":"text","text":"Dobrý den"}]}]}""")
        assertThrows(ServiceException.Rejected::class.java) { transcribe() }
    }

    @Test
    fun silenceIsEmptyTranscript() {
        respond(200, """{"steps":[{"content":[{"type":"text","text":" "}]}]}""")
        assertEquals(emptyList<TranscribedPhrase>(), transcribe())
    }

    @Test
    fun unreadableAnswerIsTemporary() {
        for (body in listOf("<html>", "{}", answer(word("a", "zítra", "1s")))) {
            respond(200, body)
            assertThrows(ServiceException.Temporary::class.java) { transcribe() }
        }
    }

    /** Google neplatný klíč hlásí jako chybný požadavek (400), někdy zabalený do seznamu. */
    @Test
    fun wrongKeyIsRecognized() {
        for (body in listOf(
            """{"error":{"code":400,"message":"API key not valid.","details":[{"reason":"API_KEY_INVALID"}]}}""",
            """[{"error":{"code":400,"message":"API key not valid. Please pass a valid API key."}}]""",
        )) {
            respond(400, body)
            assertEquals("Klíč ke Gemini neplatí", assertThrows(ServiceException.Rejected::class.java) { transcribe() }.message)
        }
        respond(403, "")
        assertEquals("Klíč ke Gemini neplatí", assertThrows(ServiceException.Rejected::class.java) { transcribe() }.message)
    }

    @Test
    fun errorsNameGeminiWithoutServerText() {
        respond(400, """{"error":{"message":"podrobnosti"}}""")
        assertEquals("Gemini požadavek odmítlo (400)", assertThrows(ServiceException.Rejected::class.java) { transcribe() }.message)
        respond(429, "")
        assertEquals("Gemini teď neodpovídá (429)", assertThrows(ServiceException.Temporary::class.java) { transcribe() }.message)
    }

    @Test
    fun missingKeyNeverLeavesPhone() {
        val e = assertThrows(ServiceException.Rejected::class.java) { transcribe(with = settings.copy(geminiKey = "")) }
        assertTrue("Klíč ke Gemini neplatí" == e.message && server.requestCount == 0)
    }
}
