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

    @Test fun modelsKeepIndependentFilesAndExistingDownloads() {
        assertEquals("whisper", Model.WHISPER.fileName)
        assertEquals("gemma.litertlm", Model.GEMMA.fileName)
        assertEquals(Model.entries.size, Model.entries.distinctBy { it.fileName }.size)
        assertEquals(Model.entries.size, Model.entries.distinctBy { it.workName }.size)
        for (model in Model.entries) {
            assertEquals(!model.isTranscript, model.fileName.endsWith(".litertlm"))
            assertTrue(model.ramBytes > 0 && model.bytes > 0)
        }
    }

    @Test fun qwenSelectsOnlySpokenSentences() = runTest {
        val request = SummaryRequest(CallDirection.UNKNOWN, null, "", ZonedDateTime.now(),
            listOf(true to "Dobrý den. Pošlu fakturu.", false to "Děkuji."))
        val result = summarizeParts(request, extractive = true) {
            assertTrue(it.contains("2. Pošlu fakturu."))
            """<think>draft</think>{"main":2,"points":[2,3,7],"tasks":[2,2,9]}"""
        }
        assertEquals("Pošlu fakturu.", result.summary)
        assertEquals(listOf("Děkuji."), result.keyPoints)
        assertEquals("Pošlu fakturu.", result.tasks.single().text)
    }

    @Test fun qwenReasoningIsExcludedFromSummary() = runTest {
        val request = SummaryRequest(CallDirection.UNKNOWN, null, "", ZonedDateTime.now(), listOf(true to "Zavolám."))
        val result = summarizeParts(request) {
            """<think>{"draft":true}</think>{"title":"Telefon","summary":"Zavolá.","keyPoints":[]}"""
        }
        assertEquals("Zavolá.", result.summary)
    }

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

    @Test fun expiredRangeRestartsWithoutStalePrefix() = runTest {
        val file = tmp.newFile().apply { writeText("x") }
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().code(416).build())
            server.enqueue(MockResponse.Builder().body("abc").build())
            transfer(OkHttpClient(), server.url("/").toString(), file, 3)
            assertEquals("bytes=1-", server.takeRequest().headers["Range"])
            assertNull(server.takeRequest().headers["Range"])
            assertEquals("abc", file.readText())
        }
    }
}
