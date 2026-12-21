package cz.hnizdil.callrecorder.local

import android.content.Context
import cz.hnizdil.callrecorder.processing.ServiceException
import java.io.File
import java.io.IOException
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import okhttp3.OkHttpClient

// Pouze konkrétní komprimované položky jni/arm64-v8a z neměnných verzí AAR.
// URL, rozsahy ani kontrolní součty nikdy nepřebíráme ze sítě.
private const val GOOGLE = "https://dl.google.com/dl/android/maven2/com/google/ai/edge/"

internal data class NativePart(
    val name: String, val url: String, val archiveSize: Long, val offset: Long,
    val packed: Long, val packedSha: String, val bytes: Long, val sha: String,
) {
    fun target(dir: File) = dir.resolve(name)
    fun partial(dir: File) = dir.resolve("$name.part")
    fun ready(dir: File) = target(dir).let { it.isFile && it.length() == bytes && !it.canWrite() }

    suspend fun install(dir: File, http: OkHttpClient) {
        val dest = target(dir)
        if (ready(dir) && verified(dest, bytes, sha)) return
        if (dest.exists() && !dest.delete()) throw IOException()
        val part = partial(dir)
        if (part.length() > packed && !part.delete()) throw IOException()
        if (part.length() < packed) transfer(http, url, part, packed, offset, archiveSize)
        val temp = dir.resolve("$name.tmp")
        try {
            if (!verified(part, packed, packedSha)) throw RuntimeIntegrityException()
            // Čteme jen ověřený raw DEFLATE. Názvy souborů z archivu nepoužíváme.
            if (temp.exists() && !temp.delete()) throw IOException()
            val inflater = Inflater(true)
            try {
                temp.outputStream().use { out ->
                    if (!temp.setReadOnly()) throw IOException()
                    InflaterInputStream(part.inputStream(), inflater, 65536).use { input ->
                        val buffer = ByteArray(65536)
                        var left = bytes
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            left -= n
                            if (left < 0) throw RuntimeIntegrityException()
                            out.write(buffer, 0, n)
                        }
                    }
                    out.fd.sync()
                }
            } finally {
                inflater.end()
            }
            if (!verified(temp, bytes, sha)) throw RuntimeIntegrityException()
            currentCoroutineContext().ensureActive()
            if (!temp.renameTo(dest)) throw IOException()
            part.delete()
        } catch (e: RuntimeIntegrityException) {
            part.delete()
            throw e
        } finally {
            temp.delete()
        }
    }
}

internal class RuntimeIntegrityException : IOException()

internal enum class NativeRuntime(val title: String, val parts: List<NativePart>) {
    ONNX("ONNX Runtime", listOf(
        NativePart("libonnxruntime.so",
            "https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/1.32.0/onnxruntime-android-1.32.0.aar",
            59335382, 367196, 13739663, "8044ebcbb1b02b8aae7cd775c6d3b44eec368565f1782f4e3925c0cefe92ac6d",
            36307784, "cdb41e8b7d0e3cb5e000c705e9904979c3b11de6e4614d2e4398e04ae8dcb1bb"),
    )),
    LITE("LiteRT", listOf(
        NativePart("libLiteRt.so", GOOGLE + "litert/litert-ynnpack/2.5.0/litert-ynnpack-2.5.0.aar",
            12255923, 26238, 3739833, "c86ae65af5d193e37a4cd6e730f7a893122de8297bfec211ab371fae1f9ef06a",
            8660792, "266fee9eb93ff340dd92eda0c8f032683653bef89a8c6c47b22b17711ba67e52"),
        NativePart("liblitertlm_jni.so", GOOGLE + "litertlm/litertlm-android/0.21.0/litertlm-android-0.21.0.aar",
            9777517, 259701, 4640476, "f88692c711857452b1534c3b45da2a8410f541c7ccbb1bd9b5d599b20ab8682e",
            10005600, "4180e9a025a2e527d0fa4e3f81a43127e6b3645e4e3f2bd591e0c2efc368d189"),
    ));

    val lock = Mutex()
    val disk = parts.sumOf { it.bytes }
    val packed = parts.sumOf { it.packed }
    private fun root(ctx: Context) = File(ctx.noBackupFilesDir, "runtimes/$name")
    fun dir(ctx: Context) = root(ctx).resolve(parts.last().sha)
    fun ready(ctx: Context) = parts.all { it.ready(dir(ctx)) }
    fun downloaded(ctx: Context) = parts.sumOf {
        if (it.ready(dir(ctx))) it.packed else it.partial(dir(ctx)).length().coerceAtMost(it.packed)
    }
    fun used(ctx: Context) = root(ctx).walkTopDown().filter { it.isFile }.sumOf { it.length() }
    fun remove(ctx: Context) = root(ctx).let { !it.exists() || it.deleteRecursively() }

    suspend fun install(ctx: Context, http: OkHttpClient) {
        val dir = dir(ctx)
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException()
        root(ctx).listFiles()?.filter { it != dir }?.forEach { it.deleteRecursively() }
        for (part in parts) part.install(dir, http)
    }

    suspend fun load(ctx: Context) {
        val dir = dir(ctx)
        for (part in parts) {
            val file = part.target(dir)
            if (!part.ready(dir) || !verified(file, part.bytes, part.sha)) {
                file.delete()
                throw ServiceException.Rejected("Ověření $title selhalo. Doplňte knihovnu v místních modelech.")
            }
        }
        // Pořadí je důležité pro DT_NEEDED u JNI. Nikdy nenačítat cestu z modelu.
        for (part in parts) System.load(part.target(dir).absolutePath)
    }
}
