package cz.hnizdil.callrecorder.local

import android.content.Context
import cz.hnizdil.callrecorder.processing.ServiceException
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class Model(val title: String, val bytes: Long, val sha: String, val source: String) {
    WHISPER("Whisper large-v3-turbo Q5_0", 574041195,
        "394221709cd5ad1f40c46e6031ca61bce88931e6e088c188294c6d5a55ffa7e2",
        "ggerganov/whisper.cpp/resolve/5359861c739e955e79d9a303bcbc70fb988958b1/ggml-large-v3-turbo-q5_0.bin"),
    GEMMA("Gemma 4 E4B", 3486040064,
        "5fe10535721076d52470ace26f54952b1648fbbaf5e56f707e5432a74dc5bd1d",
        "litert-community/gemma-4-E4B-it-litert-lm/resolve/b36a48015f01c40eb6f973fc4dd3b7e67d1f734e/gemma-4-E4B-it.litertlm");

    val download = Mutex()
    val workName get() = "model-$name"
    fun file(ctx: Context) = File(ctx.noBackupFilesDir, if (this == GEMMA) "models/gemma.litertlm" else "models/whisper")
    fun partial(ctx: Context) = File(file(ctx).path + ".part")
    fun ready(ctx: Context) = file(ctx).length() == bytes
    fun space(ctx: Context) = ctx.noBackupFilesDir.usableSpace
    fun fits(ctx: Context) = space(ctx) >= bytes - partial(ctx).length() + 256L * 1024 * 1024

    suspend fun <T> use(ctx: Context, block: suspend (File) -> T): T = withContext(Dispatchers.Default) {
        inference.withLock {
            if (!ready(ctx)) throw ServiceException.Rejected("Stáhněte $title v nastavení místních modelů")
            val ram = android.app.ActivityManager.MemoryInfo()
            ctx.getSystemService(android.app.ActivityManager::class.java).getMemoryInfo(ram)
            val minimum = if (this@Model == GEMMA) 8_500_000_000L else 1_500_000_000L
            if (ram.lowMemory || ram.availMem < minimum) {
                throw ServiceException.Rejected("Pro $title není dost volné RAM. Zavřete ostatní aplikace a zkuste to znovu.")
            }
            try {
                block(file(ctx))
            } catch (_: LinkageError) {
                throw ServiceException.Rejected("Telefon nepodporuje $title")
            }
        }
    }

    suspend fun remove(ctx: Context) = withContext(Dispatchers.IO) {
        download.withLock {
            inference.withLock {
                listOf(file(ctx), partial(ctx)).all { !it.exists() || it.delete() }
            }
        }
    }
}

// I souběžně naplánované hovory smějí držet v paměti jen jeden model.
private val inference = Mutex()
