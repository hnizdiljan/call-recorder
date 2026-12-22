package cz.hnizdil.callrecorder.local

import cz.hnizdil.callrecorder.i18n.tr
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/** Stažené modely v soukromé složce aplikace: `models/<id>/`. Hotový model má značku [READY]. */
class ModelStore(private val root: File, private val runtimeOf: (LocalModel) -> NativeRuntime? = { null }) {
    /** Knihovny, bez kterých model nejde spustit; víc modelů sdílí jednu. */
    private val runtimes = root.resolveSibling("runtimes")

    fun dir(model: LocalModel) = File(root, model.id)

    fun file(model: LocalModel, name: String) = File(dir(model), name)

    /** Model je celý a ověřený; značka vzniká až po kontrole součtů všech souborů. */
    fun isReady(model: LocalModel): Boolean = hasFiles(model) && runtimeOf(model)?.ready(runtimes) != false

    private fun hasFiles(model: LocalModel) = File(dir(model), READY).exists() && model.files.all { file(model, it.name).length() == it.bytes }

    /** Model je z verze, kdy byla jeho knihovna v APK; stačí ji doplnit. */
    fun lacksRuntime(id: String): Boolean = LocalModels.byId(id)?.let { hasFiles(it) && !isReady(it) } == true

    fun isReady(id: String): Boolean = LocalModels.byId(id)?.let(::isReady) == true

    /** Kolik se pro model stahuje, i s knihovnou. */
    fun totalBytes(model: LocalModel): Long = model.bytes + (runtimeOf(model)?.packed ?: 0)

    /** Kolik místa zabere po prvním použití. */
    fun diskBytes(model: LocalModel): Long = model.bytes + model.cacheBytes + (runtimeOf(model)?.bytes ?: 0)

    /** Kolik bajtů už je stažených, včetně rozpracovaných souborů. */
    fun downloadedBytes(model: LocalModel): Long = ownBytes(model).let { if (it == 0L) 0 else it + (runtimeOf(model)?.downloadedBytes(runtimes) ?: 0) }

    private fun ownBytes(model: LocalModel): Long = model.files.sumOf { f ->
        val done = file(model, f.name)
        if (done.length() == f.bytes) f.bytes else File(dir(model), f.name + PART).length().coerceAtMost(f.bytes)
    }

    /** S posledním modelem zmizí i knihovna, kterou potřeboval. */
    fun delete(model: LocalModel) {
        dir(model).deleteRecursively()
        val runtime = runtimeOf(model) ?: return
        if (LocalModels.all.none { runtimeOf(it) == runtime && ownBytes(it) > 0 }) runtime.delete(runtimes)
    }

    suspend fun installRuntime(model: LocalModel, client: OkHttpClient, progress: (Long) -> Unit) {
        runtimeOf(model)?.install(runtimes, client, progress)
    }

    /** Před prvním použitím modelu v procesu. */
    suspend fun loadRuntime(model: LocalModel) {
        runtimeOf(model)?.load(runtimes)
    }

    /** Volné místo, kam se modely stahují. */
    fun freeBytes(): Long = root.apply { mkdirs() }.usableSpace

    internal fun markReady(model: LocalModel) = File(dir(model), READY).writeText(model.files.joinToString("\n") { it.sha256 })

    companion object {
        const val READY = "ready"
        const val PART = ".part"
    }
}

/** Soubor má přesně očekávanou délku a součet SHA-256. */
internal suspend fun verified(file: File, bytes: Long, sha256: String): Boolean {
    if (file.length() != bytes) return false
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(256 * 1024)
    file.inputStream().use { input ->
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
    }
    return digest.digest().toHexString() == sha256
}

/** Soubor nesedí na kontrolní součet: stáhl se poškozený nebo podvržený. */
class ModelCorruptedException(name: String) : IOException(tr("Soubor {0} se nestáhl správně", name))

/** Další pokus by dopadl stejně, dokud uživatel něco nesmaže. */
class NoSpaceException : IOException(tr("V telefonu je málo místa"))

/**
 * Stahuje model po souborech. Přerušené stahování naváže tam, kde skončilo, a každý soubor
 * před použitím ověří součtem SHA-256 – nic neověřeného se do modelu nedostane.
 */
class ModelDownloader(private val store: ModelStore, client: OkHttpClient = OkHttpClient()) {
    // Hugging Face soubory přesměrovává na své úložiště; klíče ani obsah hovorů se tu neposílají.
    private val client = client.newBuilder().followRedirects(true).followSslRedirects(false).build()

    /** [progress] dostává stažené a celkové bajty modelu. */
    suspend fun download(model: LocalModel, progress: (done: Long, total: Long) -> Unit = { _, _ -> }) = withContext(Dispatchers.IO) {
        if (store.isReady(model)) return@withContext
        val total = store.totalBytes(model)
        if (store.freeBytes() < total - store.downloadedBytes(model) + SPARE_BYTES) throw NoSpaceException()
        store.installRuntime(model, client) { progress(it, total) }
        if (store.isReady(model)) return@withContext progress(total, total)
        val dir = store.dir(model).apply { mkdirs() }
        File(dir, ModelStore.READY).delete()
        var before = total - model.bytes
        for (f in model.files) {
            val target = File(dir, f.name)
            if (target.length() != f.bytes) {
                target.delete()
                fetch(f, File(dir, f.name + ModelStore.PART)) { progress(before + it, total) }
                if (!File(dir, f.name + ModelStore.PART).renameTo(target)) throw IOException(tr("Soubor {0} nejde uložit", f.name))
            }
            before += f.bytes
            progress(before, total)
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
                if (resumed && response.header("Content-Range")?.startsWith("bytes $have-") != true) throw IOException(tr("Server poslal jinou část souboru"))
                if (!response.isSuccessful) throw IOException(tr("Server odpověděl {0}", response.code))
                RandomAccessFile(part, "rw").use { out ->
                    // Server, který navázání neumí, pošle soubor znovu od začátku.
                    var written = if (resumed) have else 0L
                    out.setLength(written)
                    out.seek(written)
                    val buffer = ByteArray(BUFFER)
                    response.body.byteStream().use { input ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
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
        if (part.length() != f.bytes) throw IOException(tr("Stahování se přerušilo"))
        if (!verified(part, f.bytes, f.sha256)) {
            part.delete()
            throw ModelCorruptedException(f.name)
        }
    }

    private companion object {
        const val BUFFER = 256 * 1024
        /** Rezerva na nahrávky. */
        const val SPARE_BYTES = 300_000_000L
    }
}
