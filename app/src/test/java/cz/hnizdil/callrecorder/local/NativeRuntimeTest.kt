package cz.hnizdil.callrecorder.local

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Knihovny se spouštějí, proto se nesmí uložit nic, co nesedí na součty zapsané v aplikaci. */
class NativeRuntimeTest {
    @get:Rule val tmp = TemporaryFolder()
    private val http = OkHttpClient()
    private val raw = ByteArray(5000) { (it % 13).toByte() }
    private val packed = Deflater(6, true).let { deflater ->
        ByteArrayOutputStream().also { out -> DeflaterOutputStream(out, deflater).use { it.write(raw) } }.toByteArray().also { deflater.end() }
    }
    private val part = NativePart("lib.so", "", 1000, 7, packed.size.toLong(), sha(packed), raw.size.toLong(), sha(raw))

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).toHexString()

    private fun reply(range: String, from: Int) =
        MockResponse.Builder().code(206).setHeader("Content-Range", range).body(Buffer().write(packed.copyOfRange(from, packed.size))).build()

    @Test fun `stahne jen svuj usek archivu a navaze na nej`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val spec = part.copy(url = server.url("/a.aar").toString())
            spec.partial(tmp.root).writeBytes(packed.copyOf(3))
            val end = 7 + packed.size - 1
            server.enqueue(reply("bytes 10-$end/1000", 3))
            spec.install(tmp.root, http)
            assertEquals("bytes=10-$end", server.takeRequest().headers["Range"])
            assertArrayEquals(raw, spec.target(tmp.root).readBytes())
            assertFalse(spec.partial(tmp.root).exists())
        }
    }

    @Test fun `jina odpoved serveru se nepripoji`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val spec = part.copy(url = server.url("/a.aar").toString())
            spec.partial(tmp.root).writeBytes(packed.copyOf(3))
            for (bad in listOf(MockResponse.Builder().body("celý archiv").build(), reply("bytes 10-${7 + packed.size - 1}/2000", 3))) {
                server.enqueue(bad)
                assertTrue(runCatching { spec.install(tmp.root, http) }.exceptionOrNull() is IOException)
                assertEquals(3L, spec.partial(tmp.root).length())
            }
        }
    }

    @Test fun `co nesedi na soucet nebo delku, se neulozi`() = runBlocking {
        for (bad in listOf(part.copy(packedSha = "x"), part.copy(sha = "x"), part.copy(bytes = 1))) {
            bad.partial(tmp.root).writeBytes(packed)
            assertTrue(runCatching { bad.install(tmp.root, http) }.exceptionOrNull() is ModelCorruptedException)
            assertEquals(emptyList<String>(), tmp.root.list()!!.toList())
        }
    }

    /** Úseky a součty platí jen pro jednu verzi knihovny. */
    @Test fun `verze knihoven sedi s gradlem`() {
        val versions = File("../gradle/libs.versions.toml").readLines().mapNotNull { Regex("""^(\w+) = "(.+)"""").find(it)?.destructured }
            .associate { (name, version) -> name to version }
        assertTrue("onnxruntime-android-${versions["onnxruntime"]}.aar" in NativeRuntime.ONNX.parts.single().url)
        assertTrue("litertlm-android-${versions["litertlm"]}.aar" in NativeRuntime.LITERT.parts.last().url)
    }

    private fun fill(file: File, bytes: Long) {
        file.parentFile!!.mkdirs()
        java.io.RandomAccessFile(file, "rw").use { it.setLength(bytes) }
    }

    /** Model stažený starší verzí, která měla knihovnu v APK. */
    @Test fun `modelu bez knihovny chybi jen ona a smaze se s poslednim modelem`() {
        val root = tmp.newFolder("models")
        val store = ModelStore(root) { if (it.family == ModelFamily.PARAKEET) NativeRuntime.ONNX else null }
        val (first, second) = LocalModels.transcripts.filter { it.family == ModelFamily.PARAKEET }
        for (model in listOf(first, second)) {
            model.files.forEach { fill(store.file(model, it.name), it.bytes) }
            store.markReady(model)
        }
        assertFalse(store.isReady(first))
        assertTrue(store.lacksRuntime(first.id))
        assertEquals(NativeRuntime.ONNX.packed, store.totalBytes(first) - store.downloadedBytes(first))
        val library = NativeRuntime.ONNX.parts.single()
        val file = library.target(NativeRuntime.ONNX.dir(tmp.root.resolve("runtimes")))
        fill(file, library.bytes)
        assertTrue(store.isReady(first))
        assertFalse(store.lacksRuntime(first.id))
        store.delete(first)
        assertTrue("druhý model ji ještě potřebuje", file.exists())
        store.delete(second)
        assertFalse(file.exists())
    }
}
