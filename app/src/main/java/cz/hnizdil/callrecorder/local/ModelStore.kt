package cz.hnizdil.callrecorder.local

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/** Stažené modely v soukromé složce aplikace: `models/<id>/`. Hotový model má značku [READY]. */
class ModelStore(private val root: File) {
    fun dir(model: LocalModel) = File(root, model.id)

    fun file(model: LocalModel, name: String) = File(dir(model), name)

    /** Model je celý a ověřený; značka vzniká až po kontrole součtů všech souborů. */
    fun isReady(model: LocalModel): Boolean =
        File(dir(model), READY).exists() && model.files.all { file(model, it.name).length() == it.bytes }

    fun isReady(id: String): Boolean = LocalModels.byId(id)?.let(::isReady) == true

    /** Kolik bajtů už je stažených, včetně rozpracovaných souborů. */
    fun downloadedBytes(model: LocalModel): Long = model.files.sumOf { f ->
        val done = file(model, f.name)
        if (done.length() == f.bytes) f.bytes else File(dir(model), f.name + PART).length().coerceAtMost(f.bytes)
    }

    fun delete(model: LocalModel) {
        dir(model).deleteRecursively()
    }

    /** Volné místo, kam se modely stahují. */
    fun freeBytes(): Long = root.apply { mkdirs() }.usableSpace

    internal fun markReady(model: LocalModel) = File(dir(model), READY).writeText(model.files.joinToString("\n") { it.sha256 })

    companion object {
        const val READY = "ready"
        const val PART = ".part"
    }
}

/** Soubor nesedí na kontrolní součet: stáhl se poškozený nebo podvržený. */
class ModelCorruptedException(name: String) : IOException("Soubor $name se nestáhl správně")

/**
 * Stahuje model po souborech. Přerušené stahování naváže tam, kde skončilo, a každý soubor
 * před použitím ověří součtem SHA-256 – nic neověřeného se do modelu nedostane.
 */
class ModelDownloader(private val store: ModelStore, client: OkHttpClient = OkHttpClient()) {
    // Hugging Face soubory přesměrovává na své úložiště; klíče ani obsah hovorů se tu neposílají.
    private val client = client.newBuilder().followRedirects(true).followSslRedirects(true).build()

    /** [progress] dostává stažené a celkové bajty modelu. */
    suspend fun download(model: LocalModel, progress: (done: Long, total: Long) -> Unit = { _, _ -> }) = withContext(Dispatchers.IO) {
        if (store.isReady(model)) return@withContext
        val dir = store.dir(model).apply { mkdirs() }
        File(dir, ModelStore.READY).delete()
        var before = 0L
        for (f in model.files) {
            val target = File(dir, f.name)
            if (target.length() != f.bytes) {
                target.delete()
                fetch(f, File(dir, f.name + ModelStore.PART)) { progress(before + it, model.bytes) }
                File(dir, f.name + ModelStore.PART).renameTo(target)
            }
            before += f.bytes
            progress(before, model.bytes)
        }
        store.markReady(model)
    }

    private suspend fun fetch(f: ModelFile, part: File, progress: (Long) -> Unit) {
        if (part.length() > f.bytes) part.delete()
        if (part.length() < f.bytes) {
            val have = part.length()
            val request = Request.Builder().url(f.url).apply { if (have > 0) header("Range", "bytes=$have-") }.build()
            client.newCall(request).execute().use { response ->
                val resumed = response.code == 206
                // Uložený začátek server neuznal; příště se stáhne celý soubor.
                if (response.code == 416) {
                    part.delete()
                    return fetch(f, part, progress)
                }
                if (resumed && response.header("Content-Range")?.startsWith("bytes $have-") != true) throw IOException("Server poslal jinou část souboru")
                if (!response.isSuccessful) throw IOException("Server odpověděl ${response.code}")
                RandomAccessFile(part, "rw").use { out ->
                    // Server, který navázání neumí, pošle soubor znovu od začátku.
                    var written = if (resumed) have else 0L
                    out.setLength(written)
                    out.seek(written)
                    val buffer = ByteArray(BUFFER)
                    response.body.byteStream().use { input ->
                        while (true) {
                            coroutineContext.ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            if (written + n > f.bytes) throw ModelCorruptedException(f.name)
                            out.write(buffer, 0, n)
                            written += n
                            progress(written)
                        }
                    }
                }
            }
        }
        if (part.length() != f.bytes) throw IOException("Stahování se přerušilo")
        if (sha256(part) != f.sha256) {
            part.delete()
            throw ModelCorruptedException(f.name)
        }
    }

    private suspend fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER)
        file.inputStream().use { input ->
            while (true) {
                coroutineContext.ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val BUFFER = 256 * 1024
    }
}
