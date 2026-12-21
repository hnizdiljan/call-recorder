package cz.hnizdil.callrecorder.processing

import cz.hnizdil.callrecorder.settings.AzureSettings
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout

class AzureTranscriberTest {
    @get:Rule val tmp = TemporaryFolder()
    @get:Rule val timeout: Timeout = Timeout.seconds(20)
    private val server = MockWebServer()
    private val transcriber = AzureTranscriber(AzureHttp())

    @Before fun start() = server.start()
    @After fun stop() = server.close()

    private val azure get() = AzureSettings(server.url("/").toString().trimEnd('/'), "tajny-klic")
    private val audio by lazy { tmp.newFile("a.m4a").apply { writeBytes("ZVUK".toByteArray()) } }
    /** Stejná odpověď na každý pokus – OkHttp některé stavy jednou zopakuje sám. */
    private fun respond(response: MockResponse) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = response
        }
    }
    private fun respond(code: Int, body: String = "") = respond(MockResponse.Builder().code(code).body(body).build())
    private fun transcribe(phrases: List<String> = emptyList()) = runBlocking { transcriber.transcribe(audio, azure, phrases) }

    @Test
    fun sendsAudioAndDefinition() {
        respond(200, """{"phrases":[]}""")
        transcribe(listOf("Jan Novák", "Contoso"))
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/speechtotext/transcriptions:transcribe?api-version=2025-10-15", request.target)
        assertEquals("tajny-klic", request.headers["Ocp-Apim-Subscription-Key"])
        val body = request.body!!.utf8()
        assertTrue(body, body.contains("name=\"audio\"; filename=\"audio.m4a\""))
        assertTrue(body.contains("ZVUK"))
        val definition = Json.parseToJsonElement(body.substringAfter("name=\"definition\"").substringAfter("\r\n\r\n").substringBefore("\r\n--"))
        val expected = """{"locales":["cs"],"enhancedMode":{"enabled":true,"model":"MAI-Transcribe-2.5","modelOptions":{"timestamps":"word"}},"diarization":{"enabled":true},""" +
            """"profanityFilterMode":"None","phraseList":{"phrases":["Jan Novák","Contoso"]}}"""
        assertEquals(Json.parseToJsonElement(expected), definition)
    }

    /** Dlouhou větu Azure vrátí se slovy; podle nich se rozdělí s přesným časem. Krátká zůstane. */
    @Test
    fun longPhraseIsSplitByWordTimes() {
        respond(
            200,
            """{"phrases":[{"speaker":1,"offsetMilliseconds":0,"durationMilliseconds":20000,"text":"Ahoj mami. Jak se máš?","words":[""" +
                """{"text":"Ahoj","offsetMilliseconds":100,"durationMilliseconds":300},{"text":"mami.","offsetMilliseconds":400,"durationMilliseconds":400},""" +
                """{"text":"Jak","offsetMilliseconds":15000,"durationMilliseconds":200},{"text":"se","offsetMilliseconds":15200,"durationMilliseconds":100},""" +
                """{"text":"máš?","offsetMilliseconds":15300,"durationMilliseconds":500}]},""" +
                """{"offsetMilliseconds":21000,"durationMilliseconds":900,"text":"Dobře. Ty?","words":[{"text":"Dobře.","offsetMilliseconds":21000,"durationMilliseconds":400}]}]}""",
        )
        assertEquals(
            listOf(
                TranscribedPhrase(1, 100, 700, "Ahoj mami."), TranscribedPhrase(1, 15_000, 800, "Jak se máš?"),
                TranscribedPhrase(null, 21_000, 900, "Dobře. Ty?"),
            ),
            transcribe(),
        )
    }

    @Test
    fun emptyVocabularyIsLeftOut() {
        respond(200, """{"phrases":[]}""")
        transcribe()
        assertFalse(server.takeRequest().body!!.utf8().contains("phraseList"))
    }

    @Test
    fun readsPhrases() {
        respond(
            200,
            """{"durationMilliseconds":9,"combinedPhrases":[{"text":"x"}],"phrases":[
              {"speaker":1,"offsetMilliseconds":80,"durationMilliseconds":640,"text":" Dobrý den. ","confidence":0,"locale":"cs"},
              {"offsetMilliseconds":900,"durationMilliseconds":10,"text":"Ano."},
              {"speaker":0,"offsetMilliseconds":950,"durationMilliseconds":10,"text":"  "}]}""",
        )
        assertEquals(
            listOf(TranscribedPhrase(1, 80, 640, "Dobrý den."), TranscribedPhrase(null, 900, 10, "Ano.")),
            transcribe(),
        )
    }

    @Test
    fun wrongKeyIsRejected() {
        for (code in listOf(401, 403)) {
            respond(code, "tajny text serveru")
            val e = assertThrows(ServiceException.Rejected::class.java) { transcribe() }
            assertEquals("Klíč k Azure neplatí", e.message)
        }
    }

    @Test
    fun wrongAddressIsRejected() {
        respond(404)
        assertEquals("Adresa Azure nesedí", assertThrows(ServiceException.Rejected::class.java) { transcribe() }.message)
    }

    @Test
    fun unsupportedAudioIsRecognized() {
        respond(400, """MAI service returned an error: BadRequest - {"error":{"code":"invalid_audio","message":"x"}}""")
        assertThrows(ServiceException.BadAudio::class.java) { transcribe() }
    }

    @Test
    fun otherRefusalNamesCodeWithoutServerText() {
        respond(400, "podrobnosti")
        assertEquals("Azure požadavek odmítl (400)", assertThrows(ServiceException.Rejected::class.java) { transcribe() }.message)
    }

    @Test
    fun overloadIsTemporary() {
        for (code in listOf(408, 429, 500, 503)) {
            respond(code)
            assertThrows(ServiceException.Temporary::class.java) { transcribe() }
        }
    }

    @Test
    fun brokenResponseIsTemporary() {
        respond(200, "<html>")
        assertThrows(ServiceException.Temporary::class.java) { transcribe() }
    }

    @Test
    fun lostConnectionIsTemporary() {
        respond(MockResponse.Builder().onRequestStart(SocketEffect.ShutdownConnection).build())
        assertThrows(ServiceException.Temporary::class.java) { transcribe() }
    }

    /** Přesměrování by mohlo zvuk i klíč odeslat mimo Azure. */
    @Test
    fun redirectIsNotFollowed() {
        respond(MockResponse.Builder().code(307).addHeader("Location", server.url("/jinam")).build())
        assertThrows(ServiceException.Rejected::class.java) { transcribe() }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun cancellationStopsWaiting() = runBlocking {
        respond(MockResponse.Builder().body("{}").headersDelay(30, TimeUnit.SECONDS).build())
        val job = async(kotlinx.coroutines.Dispatchers.Default) { transcriber.transcribe(audio, azure, emptyList()) }
        while (server.requestCount == 0) delay(20)
        withTimeout(5_000) { job.cancel(); job.join() }
        assertTrue(job.isCancelled)
    }

    @Test
    fun answerWithoutPhrasesIsNotSilence() {
        respond(200, """{"error":"x"}""")
        assertThrows(ServiceException.Temporary::class.java) { transcribe() }
    }

    /** OkHttp by jinak dal celý klíč do textu výjimky. */
    @Test
    fun unusableKeyIsRejectedWithoutLeakingIt() {
        val e = assertThrows(ServiceException.Rejected::class.java) {
            runBlocking { transcriber.transcribe(audio, azure.copy(key = "tajny\u200Bklic"), emptyList()) }
        }
        assertEquals("Klíč k Azure neplatí", e.message)
        assertEquals(null, e.cause)
    }
}
