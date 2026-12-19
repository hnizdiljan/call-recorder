package cz.hnizdil.callrecorder.processing

import cz.hnizdil.callrecorder.settings.AzureSettings
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

class AzureAssistantTest {
    @get:Rule val timeout: Timeout = Timeout.seconds(20)
    private val server = MockWebServer()
    private val question = Question("Kolik chtěl?", listOf("Kdo volal?" to "Jan."), "sobota 19. 12. 2026 20:00", "Eva")

    @Before fun start() = server.start()
    @After fun stop() = server.close()

    private fun respond(content: String) = server.enqueue(
        MockResponse.Builder().code(200).body(
            buildJsonObject {
                put("choices", buildJsonArray {
                    add(buildJsonObject { put("finish_reason", "stop"); put("message", buildJsonObject { put("content", content) }) })
                })
            }.toString(),
        ).build(),
    )

    private val assistant = AzureAssistant(AzureHttp())
    private val azure get() = AzureSettings(server.url("/").toString().trimEnd('/'), "tajny-klic", "muj-model")

    @Test
    fun leadPointsToCalls() {
        respond("""{"calls":[7],"words":["záloh"," "],"answer":" "}""")
        assertEquals(Lead(listOf(7), listOf("záloh"), null), runBlocking { assistant.choose(question, "[7] Jan", azure) })
        val sent = server.takeRequest().body!!.utf8()
        for (part in listOf("Kolik chtěl?", "Kdo volal?", "Jan.", "sobota 19. 12. 2026 20:00", "Uživatel: Eva", "[7] Jan")) assertTrue(part, part in sent)
    }

    @Test
    fun replyKeepsPlaces() {
        respond("""{"answer":" Dvanáct tisíc. ","sources":[{"call":7,"sentence":3}]}""")
        assertEquals(Reply("Dvanáct tisíc.", listOf(Place(7, 3))), runBlocking { assistant.answer(question, "x", azure) })
    }

    @Test
    fun tooManyCallsAreExplained() {
        server.enqueue(MockResponse.Builder().code(400).body("""{"error":{"code":"context_length_exceeded"}}""").build())
        val e = assertThrows(ServiceException.Rejected::class.java) { runBlocking { assistant.answer(question, "x", azure) } }
        assertEquals("Hovorů k otázce je moc, zeptejte se přesněji", e.message)
    }
}
