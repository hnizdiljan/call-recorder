package cz.hnizdil.callrecorder.local

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.RandomAccessFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ModelFilesTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()

    @Test fun multipartResumeCountsOnlyOneCopyAndRemovesAllFiles() = runBlocking {
        val model = Model.PARAKEET
        val parts = model.parts(ctx)
        assertEquals(model.bytes, parts.sumOf { it.bytes })
        assertEquals(3, parts.size)
        model.file(ctx).mkdirs()
        val encoder = parts.first()
        RandomAccessFile(encoder.target, "rw").use { it.setLength(encoder.bytes) }
        parts[1].partial.writeText("abc")
        assertFalse(model.ready(ctx))
        assertEquals(encoder.bytes + 3, model.downloaded(ctx))
        for (part in parts.drop(1)) RandomAccessFile(part.target, "rw").use { it.setLength(part.bytes) }
        assertFalse(model.ready(ctx)) // Po aktualizaci jsou váhy kompletní, ale chybí runtime.
        val runtime = NativeRuntime.ONNX
        val lib = runtime.parts.single()
        val target = lib.target(runtime.dir(ctx))
        target.parentFile!!.mkdirs()
        RandomAccessFile(target, "rw").use { it.setLength(lib.bytes) }
        check(target.setReadOnly())
        assertTrue(model.ready(ctx))
        assertEquals(model.bytes, model.downloaded(ctx))
        assertTrue(model.remove(ctx))
        assertFalse(target.exists())
        assertFalse(model.ready(ctx))
        assertEquals(0L, model.downloaded(ctx))
    }

    @Test fun deletionCleansGeneratedFilesAndPreservesOtherModels() = runBlocking {
        val first = Model.GEMMA.cacheDir(ctx).resolve("cache/a.bin")
        first.parentFile!!.mkdirs()
        first.writeText("a")
        val second = Model.GEMMA_E2B.cacheDir(ctx).resolve("a.bin")
        second.parentFile!!.mkdirs()
        second.writeText("b")
        val stale = Model.GEMMA.cacheDir(ctx).parentFile!!.resolve("old-runtime/a.bin")
        stale.parentFile!!.mkdirs()
        stale.writeText("old")
        Model.GEMMA.cleanOldCaches(ctx)
        assertFalse(stale.exists())
        assertEquals("a", first.readText())
        assertTrue(Model.GEMMA.remove(ctx))
        assertFalse(first.exists())
        assertEquals("b", second.readText())
        assertTrue(Model.GEMMA_E2B.remove(ctx))
    }
}
