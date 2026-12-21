package cz.hnizdil.callrecorder.local

import android.content.Context
import cz.hnizdil.callrecorder.BuildConfig
import cz.hnizdil.callrecorder.processing.ServiceException
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val ULTRA = "Olicorne/parakeet-tdt-0.6b-v3-ultra-onnx/resolve/1024c48eabd5238be40858ec784ddd2c67ab0a5a/"
internal data class ModelPart(val target: File, val bytes: Long, val sha: String, val source: String) {
    val partial get() = File(target.path + ".part")
    val ready get() = target.isFile && target.length() == bytes
    val downloaded get() = if (ready) bytes else partial.length().coerceAtMost(bytes)
}

enum class Model(
    val title: String,
    val isTranscript: Boolean,
    val bytes: Long,
    /** Odhad volné RAM pro spuštění na CPU, nikoli pevná velikost alokace. */
    val ramBytes: Long,
    val sha: String,
    val source: String,
) {
    BASE("Whisper Base", true, 59_707_625, 500_000_000,
        "422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898",
        "ggerganov/whisper.cpp/resolve/5359861c739e955e79d9a303bcbc70fb988958b1/ggml-base-q5_1.bin"),
    SMALL("Whisper Small", true, 190_085_487, 1_000_000_000,
        "ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb",
        "ggerganov/whisper.cpp/resolve/5359861c739e955e79d9a303bcbc70fb988958b1/ggml-small-q5_1.bin"),
    WHISPER("Whisper Large v3 Turbo", true, 574_041_195, 1_500_000_000,
        "394221709cd5ad1f40c46e6031ca61bce88931e6e088c188294c6d5a55ffa7e2",
        "ggerganov/whisper.cpp/resolve/5359861c739e955e79d9a303bcbc70fb988958b1/ggml-large-v3-turbo-q5_0.bin"),
    CZECH("CzechSpeech Q4", true, 473_992_235, 1_500_000_000,
        "04ead6662325354947015bba8604c0e3fbfb9fee598bca1d98340834cb8330a3",
        "moravianai/CzechSpeech/resolve/9c66ba0281546f9d8089e2620eb10735add19f7f/ggml-czechspeech-q4_0.bin"),
    PARAKEET("Parakeet Ultra", true, 649_431_593L + 18_203_490 + 93_939, 1_500_000_000,
        "714047d70be4b612dce02e0ab2f9e0d6552f78adc421f408d154070796bc2dcf", ULTRA + "int8/encoder-model.int8.onnx"),
    QWEN_SMALL("Qwen3 0.6B", false, 343_490_560, 2_000_000_000,
        "bf1aba9ce8d963124407353c6aa4cbf72eba78db21ae133de983eac672ce83e0",
        "litert-community/Qwen3-0.6B/resolve/8d42ab5f1db14cad987fac57aeb17d070f9e180d/Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm"),
    QWEN("Qwen3 1.7B", false, 977_184_032, 5_000_000_000,
        "2a72330b504a6596d53a2c00923c57173b10f1b83e6a541213ffec08d1fc5de8",
        "litert-community/Qwen3-1.7B/resolve/3e71fdc616e563401dead2e0992fbf39c79390f6/Qwen3-1.7B_dynamic_wi4b32_afp32.litertlm"),
    GEMMA_E2B("Gemma 4 E2B", false, 2_481_831_936, 3_000_000_000,
        "3bbd6af6e175fec302cf1a0ebbbf13a0dd15a446215e20abec980042d9f27415",
        "litert-community/gemma-4-E2B-it-litert-lm/resolve/c6a1202a829ddd234650c1adaebfa7215c935c8b/gemma-4-E2B-it.litertlm"),
    GEMMA("Gemma 4 E4B", false, 3_486_040_064, 4_300_000_000,
        "5fe10535721076d52470ace26f54952b1648fbbaf5e56f707e5432a74dc5bd1d",
        "litert-community/gemma-4-E4B-it-litert-lm/resolve/b36a48015f01c40eb6f973fc4dd3b7e67d1f734e/gemma-4-E4B-it.litertlm");

    val offered get() = this == WHISPER || this == CZECH || this == PARAKEET || this == GEMMA_E2B || this == GEMMA
    val cacheBytes: Long get() = when (this) {
        GEMMA_E2B -> 790_000_000L
        GEMMA -> 2_210_000_000L
        else -> 0L
    }

    val download = Mutex()
    val workName get() = "model-$name"
    // WHISPER a GEMMA zachovají i rozpracované soubory z předchozí verze.
    internal val fileName get() = when {
        this == PARAKEET -> "parakeet-ultra"
        isTranscript -> name.lowercase()
        else -> "${name.lowercase()}.litertlm"
    }
    fun file(ctx: Context) = File(ctx.noBackupFilesDir, "models/$fileName")
    private fun cacheRoot(ctx: Context) = File(ctx.noBackupFilesDir, "models/$fileName.cache")
    fun cacheDir(ctx: Context) = File(cacheRoot(ctx), "${BuildConfig.LITERT_LM_VERSION}-$sha")

    internal fun cleanOldCaches(ctx: Context) {
        val current = cacheDir(ctx)
        cacheRoot(ctx).listFiles()?.forEach { if (it != current) it.deleteRecursively() }
    }

    internal fun parts(ctx: Context): List<ModelPart> {
        val path = file(ctx)
        if (this != PARAKEET) return listOf(ModelPart(path, bytes, sha, source))
        return listOf(
            ModelPart(File(path, "encoder.onnx"), 649_431_593, sha, source),
            ModelPart(File(path, "decoder_joint.onnx"), 18_203_490,
                "667ffde2242a560923cba6bc7f69ef03d736f8a36ca9588f2e6f9fa818cf2fc1", ULTRA + "int8/decoder_joint-model.int8.onnx"),
            ModelPart(File(path, "vocab.txt"), 93_939,
                "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d", ULTRA + "vocab.txt"),
        )
    }

    fun partial(ctx: Context) = parts(ctx).first().partial
    fun ready(ctx: Context) = parts(ctx).all { it.ready }
    fun downloaded(ctx: Context) = parts(ctx).sumOf { it.downloaded }
    fun space(ctx: Context) = ctx.noBackupFilesDir.usableSpace
    private fun missingCache(ctx: Context): Long {
        if (cacheBytes == 0L) return 0L
        val cached = cacheDir(ctx).walkTopDown().filter { it.isFile }.sumOf { it.length() }
        return (cacheBytes - cached).coerceAtLeast(0L)
    }
    fun fits(ctx: Context) = space(ctx) >= bytes - downloaded(ctx) + missingCache(ctx) + 256L * 1024 * 1024

    suspend fun <T> use(ctx: Context, block: suspend (File) -> T): T = withContext(Dispatchers.Default) {
        inference.withLock {
            if (!ready(ctx)) throw ServiceException.Rejected("Stáhněte $title v nastavení místních modelů")
            if (!ctx.modelMemory().canStart(this@Model)) {
                throw ServiceException.Rejected("Pro $title není dost volné RAM. Zavřete ostatní aplikace a zkuste to znovu.")
            }
            if (!isTranscript) {
                cleanOldCaches(ctx)
                val dir = cacheDir(ctx)
                if (!fits(ctx) || (!dir.isDirectory && !dir.mkdirs())) {
                    throw ServiceException.Rejected("Pro pracovní soubory $title není dost místa.")
                }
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
                listOf(file(ctx), partial(ctx), cacheRoot(ctx)).map { !it.exists() || it.deleteRecursively() }.all { it }
            }
        }
    }
}

// I souběžně naplánované hovory smějí držet v paměti jen jeden model.
private val inference = Mutex()
