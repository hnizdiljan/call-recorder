package cz.hnizdil.callrecorder.local

import java.io.File
import java.io.IOException
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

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
    private val client = client.newBuilder().followRedirects(true).followSslRedirects(false).build()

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
                coroutineContext.ensureActive()
                if (!File(dir, f.name + ModelStore.PART).renameTo(target)) throw IOException()
            }
            before += f.bytes
            progress(before, model.bytes)
        }
        store.markReady(model)
    }

    private suspend fun fetch(f: ModelFile, part: File, progress: (Long) -> Unit) {
        if (part.length() > f.bytes && !part.delete()) throw IOException()
        if (part.length() < f.bytes) transfer(client, f.url, part, f.bytes)
        if (!verified(part, f.bytes, f.sha256)) {
            part.delete()
            throw ModelCorruptedException(f.name)
        }
        progress(f.bytes)
    }
}
