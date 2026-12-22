package cz.hnizdil.callrecorder.local

import android.annotation.SuppressLint
import android.os.Build
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.processing.ServiceException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Knihovna uvnitř oficiálního archivu AAR: komprimovaný úsek na pevném místě a součty před rozbalením i po něm.
 * Nic z toho se nebere ze sítě.
 */
data class NativePart(
    val name: String, val url: String, val archiveSize: Long, val offset: Long,
    val packed: Long, val packedSha: String, val bytes: Long, val sha: String,
) {
    fun target(dir: File) = File(dir, name)
    fun partial(dir: File) = File(dir, name + ModelStore.PART)
    fun ready(dir: File) = target(dir).let { it.isFile && it.length() == bytes }

    suspend fun install(dir: File, http: OkHttpClient, progress: (Long) -> Unit = {}) {
        val dest = target(dir)
        if (ready(dir) && verified(dest, bytes, sha)) return
        val part = partial(dir)
        if (part.length() > packed) part.delete()
        if (part.length() < packed) fetch(part, http, progress)
        val temp = File(dir, "$name.tmp")
        try {
            if (!verified(part, packed, packedSha)) throw ModelCorruptedException(name)
            unpack(part, temp)
            if (!verified(temp, bytes, sha)) throw ModelCorruptedException(name)
            currentCoroutineContext().ensureActive()
            temp.setReadOnly()
            Files.move(temp.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING)
            part.delete()
        } catch (e: ModelCorruptedException) {
            part.delete()
            throw e
        } finally {
            temp.delete()
        }
    }

    /** Stáhne jen potřebný úsek archivu; jiná odpověď než přesně on se nepřijme. */
    private suspend fun fetch(part: File, http: OkHttpClient, progress: (Long) -> Unit) {
        val have = part.length()
        val range = "${offset + have}-${offset + packed - 1}"
        http.newCall(Request.Builder().url(url).header("Range", "bytes=$range").build()).execute().use { response ->
            if (response.code != 206 || response.header("Content-Range") != "bytes $range/$archiveSize") throw IOException(tr("Server neposlal úsek {0}", name))
            var size = have
            FileOutputStream(part, true).use { out ->
                val buffer = ByteArray(BUFFER)
                val input = response.body.byteStream()
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    if (size + n > packed) throw IOException(tr("Server poslal víc, než měl"))
                    out.write(buffer, 0, n)
                    size += n
                    progress(size)
                }
            }
            if (size != packed) throw IOException(tr("Stahování se přerušilo"))
        }
    }

    private suspend fun unpack(from: File, to: File) {
        val inflater = Inflater(true)
        try {
            FileOutputStream(to).use { out ->
                InflaterInputStream(from.inputStream(), inflater, BUFFER).use { input ->
                    val buffer = ByteArray(BUFFER)
                    var left = bytes
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        left -= n
                        if (left < 0) throw ModelCorruptedException(name)
                        out.write(buffer, 0, n)
                    }
                }
                out.fd.sync()
            }
        } finally {
            inflater.end()
        }
    }

    private companion object {
        const val BUFFER = 64 * 1024
    }
}

private const val GOOGLE = "https://dl.google.com/dl/android/maven2/com/google/ai/edge/"

/**
 * Velké knihovny pro modely se nebalí do APK, stáhnou se s prvním modelem, který je potřebuje. Verze musí sedět
 * s `libs.versions.toml` (hlídá test): po její změně se tu upraví i úseky, délky a součty.
 */
enum class NativeRuntime(val parts: List<NativePart>) {
    ONNX(
        listOf(
            NativePart(
                "libonnxruntime.so", "https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/1.32.0/onnxruntime-android-1.32.0.aar",
                59_335_382, 367_196, 13_739_663, "8044ebcbb1b02b8aae7cd775c6d3b44eec368565f1782f4e3925c0cefe92ac6d",
                36_307_784, "cdb41e8b7d0e3cb5e000c705e9904979c3b11de6e4614d2e4398e04ae8dcb1bb",
            ),
        ),
    ),
    LITERT(
        listOf(
            NativePart(
                "libLiteRt.so", GOOGLE + "litert/litert-ynnpack/2.5.0/litert-ynnpack-2.5.0.aar",
                12_255_923, 26_238, 3_739_833, "c86ae65af5d193e37a4cd6e730f7a893122de8297bfec211ab371fae1f9ef06a",
                8_660_792, "266fee9eb93ff340dd92eda0c8f032683653bef89a8c6c47b22b17711ba67e52",
            ),
            NativePart(
                "liblitertlm_jni.so", GOOGLE + "litertlm/litertlm-android/0.21.0/litertlm-android-0.21.0.aar",
                9_777_517, 259_701, 4_640_476, "f88692c711857452b1534c3b45da2a8410f541c7ccbb1bd9b5d599b20ab8682e",
                10_005_600, "4180e9a025a2e527d0fa4e3f81a43127e6b3645e4e3f2bd591e0c2efc368d189",
            ),
        ),
    );

    private val installing = Mutex()
    val packed = parts.sumOf { it.packed }
    val bytes = parts.sumOf { it.bytes }

    /** Jiná verze knihovny = jiná složka. */
    fun dir(root: File) = File(root, "$name/${parts.last().sha}")

    fun ready(root: File) = parts.all { it.ready(dir(root)) }

    fun downloadedBytes(root: File) = parts.sumOf { if (it.ready(dir(root))) it.packed else it.partial(dir(root)).length().coerceAtMost(it.packed) }

    fun delete(root: File) {
        File(root, name).deleteRecursively()
    }

    suspend fun install(root: File, http: OkHttpClient, progress: (Long) -> Unit = {}) = installing.withLock {
        val dir = dir(root).apply { mkdirs() }
        File(root, name).listFiles()?.filter { it != dir }?.forEach { it.deleteRecursively() }
        var before = 0L
        for (part in parts) {
            part.install(dir, http) { progress(before + it) }
            before += part.packed
        }
    }

    /** Ověří a načte knihovny v pořadí, v jakém na sobě závisejí. */
    @SuppressLint("UnsafeDynamicallyLoadedCode") // Soubor je v soukromé složce a těsně předtím ověřený součtem z APK.
    suspend fun load(root: File) {
        val dir = dir(root)
        for (part in parts) {
            val file = part.target(dir)
            if (!verified(file, part.bytes, part.sha)) {
                file.delete()
                throw ServiceException.Rejected(tr("Knihovna pro model je poškozená. Stáhněte model v nastavení znovu."))
            }
        }
        for (part in parts) System.load(part.target(dir).absolutePath)
    }

    companion object {
        /** Knihovna, kterou model potřebuje stáhnout; null = je v APK (whisper.cpp, emulátor). */
        fun of(model: LocalModel): NativeRuntime? = when {
            Build.SUPPORTED_ABIS.firstOrNull() != "arm64-v8a" -> null
            model.family == ModelFamily.PARAKEET || model.family == ModelFamily.WHISPER -> ONNX
            model.family == ModelFamily.GEMMA -> LITERT
            else -> null
        }
    }
}
