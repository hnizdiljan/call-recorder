package cz.hnizdil.callrecorder.local

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModelDownloaderTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private val content = mapOf("/a" to ByteArray(3000) { (it % 251).toByte() }, "/b" to "slovník".toByteArray())
    private val ranges = mutableListOf<String?>()
    private var supportsRange = true
    private var corrupt = false
    /** Server vrátí jinou část, než o kterou se žádalo. */
    private var shift = 0
    private var rejectsRange = false

    private lateinit var store: ModelStore
    private lateinit var model: LocalModel

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val bytes = content[request.url.encodedPath] ?: return MockResponse.Builder().code(404).build()
                val range = request.headers["Range"]
                ranges += range
                val body = if (corrupt) bytes.copyOf().also { it[0] = (it[0] + 1).toByte() } else bytes
                if (range != null && rejectsRange) return MockResponse.Builder().code(416).build()
                if (range != null && supportsRange) {
                    val from = range.removePrefix("bytes=").removeSuffix("-").toInt()
                    return MockResponse.Builder().code(206).setHeader("Content-Range", "bytes ${from + shift}-${body.size - 1}/${body.size}").body(Buffer().write(body.copyOfRange(from, body.size))).build()
                }
                return MockResponse.Builder().body(Buffer().write(body)).build()
            }
        }
        server.start()
        store = ModelStore(tmp.newFolder("models"))
        model = LocalModel(
            "test", "Test", ModelFamily.PARAKEET, "", 0, "MIT",
            listOf(entry("encoder.onnx", "/a"), entry("vocab.txt", "/b")),
        )
    }

    @After fun stop() = server.close()

    private fun entry(name: String, path: String) =
        ModelFile(name, server.url(path).toString(), content.getValue(path).size.toLong(), sha(content.getValue(path)))

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    @Test fun `stazeny model je hotovy a soubory sedi`() = runBlocking {
        val seen = mutableListOf<Long>()
        ModelDownloader(store).download(model) { done, total -> seen += done; assertEquals(model.bytes, total) }
        assertTrue(store.isReady(model))
        assertArrayEquals(content["/a"], store.file(model, "encoder.onnx").readBytes())
        assertEquals(model.bytes, seen.last())
        assertEquals(model.bytes, store.downloadedBytes(model))
    }

    @Test fun `cizi cast souboru se nepripoji`() = runBlocking {
        val part = File(store.dir(model).apply { mkdirs() }, "encoder.onnx" + ModelStore.PART)
        part.writeBytes(content.getValue("/a").copyOf(1200))
        shift = 5
        assertTrue(runCatching { ModelDownloader(store).download(model) }.exceptionOrNull() is java.io.IOException)
        assertEquals(1200L, part.length())
    }

    /** Dřív by stahování po odmítnutém navázání skončilo stejnou chybou pokaždé znovu. */
    @Test fun `odmitnute navazani zacne od zacatku`() = runBlocking {
        val part = File(store.dir(model).apply { mkdirs() }, "encoder.onnx" + ModelStore.PART)
        part.writeBytes(content.getValue("/a").copyOf(1200))
        rejectsRange = true
        ModelDownloader(store).download(model)
        assertTrue(store.isReady(model))
        assertArrayEquals(content["/a"], store.file(model, "encoder.onnx").readBytes())
    }

    @Test fun `prerusene stahovani navaze tam kde skoncilo`() = runBlocking {
        val part = File(store.dir(model).apply { mkdirs() }, "encoder.onnx" + ModelStore.PART)
        part.writeBytes(content.getValue("/a").copyOf(1200))
        ModelDownloader(store).download(model)
        assertEquals("bytes=1200-", ranges.first())
        assertArrayEquals(content["/a"], store.file(model, "encoder.onnx").readBytes())
        assertTrue(store.isReady(model))
    }

    @Test fun `server bez navazovani posle soubor znovu cely`() = runBlocking {
        supportsRange = false
        File(store.dir(model).apply { mkdirs() }, "encoder.onnx" + ModelStore.PART).writeBytes(ByteArray(500) { 7 })
        ModelDownloader(store).download(model)
        assertArrayEquals(content["/a"], store.file(model, "encoder.onnx").readBytes())
    }

    @Test fun `soubor s jinym souctem se zahodi a model neni hotovy`() = runBlocking {
        corrupt = true
        try {
            ModelDownloader(store).download(model)
            fail("poškozený soubor se nesmí přijmout")
        } catch (e: ModelCorruptedException) {
            // očekávané
        }
        assertFalse(store.isReady(model))
        assertFalse(store.file(model, "encoder.onnx").exists())
        assertFalse(File(store.dir(model), "encoder.onnx" + ModelStore.PART).exists())
    }

    @Test fun `hotovy model se nestahuje znovu`() = runBlocking {
        ModelDownloader(store).download(model)
        val count = server.requestCount
        ModelDownloader(store).download(model)
        assertEquals(count, server.requestCount)
    }

    @Test fun `chybejici soubor na serveru je chyba a nic neoznaci jako hotove`() = runBlocking {
        val broken = model.copy(files = model.files + ModelFile("x", server.url("/nic").toString(), 5, "00"))
        try {
            ModelDownloader(store).download(broken)
            fail()
        } catch (e: IOException) {
            assertFalse(e is ModelCorruptedException)
        }
        assertFalse(store.isReady(broken))
    }

    @Test fun `smazani uvolni misto`() = runBlocking {
        ModelDownloader(store).download(model)
        store.delete(model)
        assertFalse(store.isReady(model))
        assertEquals(0, store.downloadedBytes(model))
    }

    @Test fun `katalog ma u kazdeho souboru soucet a pripnutou revizi`() {
        for (m in LocalModels.all) {
            assertTrue(m.files.isNotEmpty())
            for (f in m.files) {
                assertEquals(m.id + f.name, 64, f.sha256.length)
                assertTrue(f.url, Regex("""https://huggingface\.co/.+/resolve/[0-9a-f]{40}/.+""").matches(f.url))
            }
            assertEquals(m.files.size, m.files.map { it.name }.toSet().size)
        }
        assertEquals(LocalModels.all.size, LocalModels.all.map { it.id }.toSet().size)
    }
}
