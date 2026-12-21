package cz.hnizdil.callrecorder.local

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class NativeRuntimeTest {
    @get:Rule val tmp = TemporaryFolder()
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private fun ByteArray.sha() = MessageDigest.getInstance("SHA-256").digest(this).toHexString()

    @Test fun boundedResumeRequiresExactArchiveRange() = runBlocking {
        val file = tmp.newFile().apply { writeText("a") }
        val http = OkHttpClient()
        MockWebServer().use { server ->
            server.start()
            val url = server.url("/").toString()
            for (bad in listOf(MockResponse.Builder().body("abc").build(),
                MockResponse.Builder().code(206).addHeader("Content-Range", "bytes 8-9/30").body("bc").build())) {
                server.enqueue(bad)
                assertTrue(runCatching { transfer(http, url, file, 3, 7, 20) }.exceptionOrNull() is IOException)
                assertEquals("a", file.readText())
                assertEquals("bytes=8-9", server.takeRequest().headers["Range"])
            }
            server.enqueue(MockResponse.Builder().code(206).addHeader("Content-Range", "bytes 8-9/20").body("bc").build())
            transfer(http, url, file, 3, 7, 20)
            assertEquals("abc", file.readText())
        }
    }

    @Test fun bothHashesAndLengthRequiredBeforePublication() = runBlocking {
        val dir = tmp.root
        val raw = "synthetic library".toByteArray()
        val deflater = Deflater(6, true)
        val compressed = ByteArrayOutputStream().apply {
            DeflaterOutputStream(this, deflater).use { it.write(raw) }
        }.toByteArray()
        deflater.end()
        val spec = NativePart("test.so", "", 100, 2, compressed.size.toLong(), compressed.sha(), raw.size.toLong(), raw.sha())
        val http = OkHttpClient()
        for (invalid in listOf(spec.copy(packedSha = "wrong"), spec.copy(sha = "wrong"), spec.copy(bytes = 1))) {
            spec.partial(dir).writeBytes(compressed)
            assertTrue(runCatching { invalid.install(dir, http) }.exceptionOrNull() is RuntimeIntegrityException)
            assertTrue(dir.listFiles()!!.isEmpty())
        }
        spec.partial(dir).writeBytes(compressed)
        spec.install(dir, http)
        assertTrue(spec.ready(dir))
        assertArrayEquals(raw, spec.target(dir).readBytes())
    }

    @Test fun sharedLibraryLivesUntilLastPartialModelIsDeleted() = runBlocking {
        val runtime = NativeRuntime.LITE
        assertSame(Model.GEMMA.runtime, Model.GEMMA_E2B.runtime)
        assertNull(Model.CZECH.runtime)
        assertNull(Model.WHISPER.runtime)
        runtime.dir(ctx).mkdirs()
        val file = runtime.parts.first().partial(runtime.dir(ctx))
        file.writeText("a")
        Model.GEMMA.partial(ctx).apply { parentFile!!.mkdirs(); writeText("b") }
        assertTrue(Model.GEMMA_E2B.remove(ctx))
        assertTrue(file.exists())
        assertTrue(Model.GEMMA.remove(ctx))
        assertFalse(file.exists())
    }
}
