package cz.hnizdil.callrecorder.backup

import cz.hnizdil.callrecorder.processing.ServiceException
import cz.hnizdil.callrecorder.processing.ServiceHttp
import java.io.File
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
        val big = ByteArray(DriveClient.MULTIPART_LIMIT.toInt() + 1).toRequestBody()
        assertThrows(ServiceException::class.java) {
            runBlocking { client.create("token", "a", "audio/mp4", null, mapOf("a" to "b"), big) }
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

    @Test
    fun invalidFileIdIsRejected() {
        for (bad in listOf("../foo", "a/b", "", "a?b=c", "a#b")) {
            assertThrows(IllegalArgumentException::class.java) { runBlocking { client.readText("token", bad) } }
            assertThrows(IllegalArgumentException::class.java) { runBlocking { client.download("token", bad, File("unused")) } }
            assertThrows(IllegalArgumentException::class.java) { runBlocking { client.target("token", bad) } }
            assertThrows(IllegalArgumentException::class.java) { runBlocking { client.move("token", bad, "parent") } }
            assertThrows(IllegalArgumentException::class.java) { runBlocking { client.replaceContent("token", bad, "x".toRequestBody()) } }
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun uploadAddressWithDifferentPortIsRefused() {
        val otherPort = if (server.port == 65535) server.port - 1 else server.port + 1
        val wrongPortUrl = server.url("/upload").newBuilder().port(otherPort).build().toString()
        drive.intercept = { MockResponse.Builder().addHeader("Location", wrongPortUrl).build() }
        val big = ByteArray(DriveClient.MULTIPART_LIMIT.toInt() + 1).toRequestBody()
        assertThrows(ServiceException.Temporary::class.java) {
            runBlocking { client.create("token", "a", "audio/mp4", null, mapOf("a" to "b"), big) }
        }
        assertEquals(1, server.requestCount)
    }

    /** Malé soubory jdou jedním multipart požadavkem, velké přes resumable; find() používá větší pageSize. */
    @Test
    fun smallUsesMultipartLargeUsesResumableAndFindUsesLargerPageSize() = runBlocking {
        val types = mutableListOf<String?>()
        var findPageSize: String? = null
        drive.intercept = { req ->
            if (req.url.encodedPath == "/drive/v3/files" && req.method == "GET") findPageSize = req.url.queryParameter("pageSize")
            if (req.url.encodedPath.startsWith("/upload/")) types += req.url.queryParameter("uploadType")
            null
        }
        client.find("token", mapOf("kind" to "root"))
        assertEquals(DriveClient.FIND_PAGE_SIZE.toString(), findPageSize)

        val smallId = client.create("token", "small.json", "application/json", null, mapOf("kind" to "data"), "{}".toRequestBody())
        assertEquals(listOf("multipart"), types)
        assertEquals("{}", drive.items.first { it.id == smallId }.content.decodeToString())

        types.clear()
        val bigPayload = ByteArray(DriveClient.MULTIPART_LIMIT.toInt() + 10) { 42 }
        val bigId = client.create("token", "big.m4a", "audio/mp4", null, mapOf("kind" to "audio"), bigPayload.toRequestBody())
        assertEquals(listOf("resumable"), types)
        assertEquals(bigPayload.size, drive.items.first { it.id == bigId }.content.size)
    }

    /** L4: Resumable odpověď bez platného JSON id nesmí vrátit prázdné id; vyhodí Temporary chybu, když soubor nejde dohledat. */
    @Test
    fun resumableUploadWithoutValidIdDoesNotReturnEmptyString() {
        drive.intercept = { req ->
            if (req.method == "PUT") MockResponse.Builder().code(200).body("neplatny-json").build() else null
        }
        val bigPayload = ByteArray(DriveClient.MULTIPART_LIMIT.toInt() + 10) { 7 }
        assertThrows(ServiceException.Temporary::class.java) {
            runBlocking { client.create("token", "big.m4a", "audio/mp4", null, mapOf("kind" to "audio", "call" to "999"), bigPayload.toRequestBody()) }
        }
    }
}
