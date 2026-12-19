package cz.hnizdil.callrecorder.backup

import cz.hnizdil.callrecorder.processing.ServiceException
import cz.hnizdil.callrecorder.processing.ServiceHttp
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test

class DriveClientTest {
    private val server = MockWebServer()
    private val drive = FakeDrive(server)
    private val client by lazy { DriveClient(ServiceHttp(), server.url("/").toString().trimEnd('/')) }

    @Before fun start() { server.dispatcher = drive; server.start() }
    @After fun stop() = server.close()

    @Test
    fun readsAccount() = runBlocking { assertEquals("jan@example.com", client.email("token")) }

    @Test
    fun signedOutIsRecognizedWithoutServerText() {
        val e = assertThrows(ServiceException.SignedOut::class.java) { runBlocking { client.email("jiny") } }
        assertFalse("tajny" in e.message!!)
    }

    /** Adresa pro nahrání přichází od serveru; nahrávka nesmí odejít jinam než na Disk. */
    @Test
    fun foreignUploadAddressIsRefused() {
        drive.intercept = { MockResponse.Builder().addHeader("Location", "https://example.com/upload").build() }
        assertThrows(ServiceException::class.java) {
            runBlocking { client.create("token", "a", "text/plain", null, mapOf("a" to "b"), "x".toRequestBody()) }
        }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun quotesInTagsAreEscaped() = runBlocking {
        var q = ""
        drive.intercept = { q = it.url.queryParameter("q").orEmpty(); MockResponse.Builder().body("""{"files":[]}""").build() }
        client.find("token", mapOf("a" to "x' or 'y\\"))
        assertEquals("appProperties has { key='a' and value='x\\' or \\'y\\\\' } and trashed = false", q)
    }

    @Test
    fun unreadableAnswerIsTemporary() {
        drive.intercept = { MockResponse.Builder().body("<html>").build() }
        assertThrows(ServiceException.Temporary::class.java) { runBlocking { client.find("token", mapOf("a" to "b")) } }
    }
}
