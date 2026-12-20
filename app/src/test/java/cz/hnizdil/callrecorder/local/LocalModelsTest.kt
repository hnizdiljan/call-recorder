package cz.hnizdil.callrecorder.local

import cz.hnizdil.callrecorder.data.CallDirection
import cz.hnizdil.callrecorder.processing.SummaryRequest
import java.time.ZonedDateTime
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalModelsTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun resumeAndVerify() = runTest {
        val file = tmp.newFile().apply { writeText("a") }
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().code(206).addHeader("Content-Range", "bytes 1-2/3").body("bc").build())
            transfer(OkHttpClient(), server.url("/").toString(), file, 3)
            assertEquals("bytes=1-", server.takeRequest().headers["Range"])
            val hash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
            assertTrue(verified(file, 3, hash))
            file.writeText("abd")
            assertFalse(verified(file, 3, hash))
        }
    }

    @Test fun invalidRangeNeverAppendsAndFullResponseRestarts() = runTest {
        val file = tmp.newFile().apply { writeText("a") }
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().code(206).addHeader("Content-Range", "bytes 0-1/3").body("ab").build())
            val url = server.url("/").toString()
            assertTrue(runCatching { transfer(OkHttpClient(), url, file, 3) }.isFailure)
            assertEquals("a", file.readText())
            server.enqueue(MockResponse.Builder().body("abc").build())
            transfer(OkHttpClient(), url, file, 3)
            assertEquals("abc", file.readText())
        }
    }

    @Test fun longTranscriptIncludesLastTask() = runTest {
        val request = SummaryRequest(CallDirection.UNKNOWN, null, "", ZonedDateTime.now(),
            listOf(false to "dlouhý hovor ".repeat(1200), true to "Pošlu dopis"))
        var count = 0
        val result = summarizeParts(request) {
            assertTrue(it.length < 4300)
            count++
            val tasks = if ("Pošlu dopis" in it) """[{"text":"Poslat dopis","owner":"me"}]""" else "[]"
            """{"title":"Test","summary":"Část $count","keyPoints":["bod"],"tasks":$tasks}"""
        }
        assertTrue(count > 3)
        assertTrue(result.summary.endsWith("Část $count"))
        assertEquals("Poslat dopis", result.tasks.single().text)
    }
}
