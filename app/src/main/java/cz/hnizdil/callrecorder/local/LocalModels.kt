package cz.hnizdil.callrecorder.local

import cz.hnizdil.callrecorder.i18n.mark
import cz.hnizdil.callrecorder.i18n.tr

/** Druh modelu: každý potřebuje jiný převod zvuku a jiné skládání textu. */
enum class ModelFamily { PARAKEET, WHISPER, WHISPER_CPP, GEMMA }

/** Soubor modelu na Hugging Face, přišpendlený na revizi a ověřený součtem SHA-256. */
data class ModelFile(val name: String, val url: String, val bytes: Long, val sha256: String)

data class LocalModel(
    val id: String,
    val name: String,
    val family: ModelFamily,
    /** Co model umí, krátce pro výběr v nastavení. */
    private val czechNote: String,
    /** Kolik RAM model při přepisu potřebuje (Parakeet změřený v telefonu, ostatní na počítači se zálohou). */
    val ramBytes: Long,
    val license: String,
    val files: List<ModelFile>,
    /** Místo pro pracovní soubory, které vzniknou při prvním použití. */
    val cacheBytes: Long = 0,
    /** false = umí jen česky. */
    val multilingual: Boolean = true,
) {
    val note: String get() = tr(czechNote)
    val bytes: Long get() = files.sumOf { it.bytes }

    /** Model ví, kdy které slovo zaznělo. */
    val timesWords: Boolean get() = family == ModelFamily.PARAKEET
}

private const val HF = "https://huggingface.co"
private const val GB = 1_000_000_000L

private fun file(repo: String, revision: String, path: String, name: String, bytes: Long, sha256: String) =
    ModelFile(name, "$HF/$repo/resolve/$revision/$path", bytes, sha256)

private const val PARAKEET_VOCAB = "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d"

/** Modely, které jde stáhnout. */
object LocalModels {
    /** Pro přepis; první čtyři podle přesnosti na skutečných českých hovorech, zbylé na nich zatím nikdo neporovnal. */
    val transcripts: List<LocalModel> = listOf(
        parakeet(
            "parakeet-ultra", "Parakeet Ultra", mark("Nejpřesnější a rychlý."),
            "Olicorne/parakeet-tdt-0.6b-v3-ultra-onnx", "1024c48eabd5238be40858ec784ddd2c67ab0a5a", "int8/",
            649_431_593, "714047d70be4b612dce02e0ab2f9e0d6552f78adc421f408d154070796bc2dcf",
            18_203_490, "667ffde2242a560923cba6bc7f69ef03d736f8a36ca9588f2e6f9fa818cf2fc1", vocabPath = "vocab.txt",
        ),
        LocalModel(
            "whisper-turbo", "Whisper large-v3-turbo", ModelFamily.WHISPER,
            mark("Skoro stejně přesný, ale několikrát pomalejší."), ramBytes = 2 * GB, license = "MIT",
            files = listOf(
                file(WHISPER_REPO, WHISPER_REV, "onnx/encoder_model_int8.onnx", "encoder.onnx", 644_822_094,
                    "e44c0d5cfcc6ad283011602a738fa28dfa1ad7f7540c9503205479072a9cc1ef"),
                file(WHISPER_REPO, WHISPER_REV, "onnx/decoder_model_merged_int8.onnx", "decoder.onnx", 439_936_716,
                    "61481bd3be3a445d5a4b9070e8f8b2c6cc4fbbbbdc9f0e7ed048a132b8b84e0d"),
                file(WHISPER_REPO, WHISPER_REV, "vocab.json", "vocab.json", 1_036_558,
                    "e2aa043ef015641d363d8288e7c241c85e36a5c761fb303598e0710233344387"),
                file(WHISPER_REPO, WHISPER_REV, "added_tokens.json", "added_tokens.json", 34_648,
                    "3c51f66c4c21f9e126970078f11ae77a78c74aee8df606ee9daba86e467108e0"),
            ),
        ),
        parakeet(
            "orukeet", "Orukeet", mark("Upravený Parakeet, na hovorech o něco slabší."),
            "oruk/orukeet", "1fb87865d4f49b9b8b805e8c70d38200a229a07d", "onnx/combined-v0.1.0-int8/",
            653_182_378, "7b55f2a504a20a8e462899f5befd45f4a1784948d76ed0127902d9cf39405487",
            18_202_844, "95d3b1f53f9aadc5ef58e63664a3681a2184ee228b5010e1ef975a1c4ea8318a",
            vocabPath = "onnx/combined-v0.1.0-int8/vocab.txt", license = "CC BY-SA 4.0",
        ),
        parakeet(
            "parakeet-v3", "Parakeet v3", mark("Původní model od NVIDIA."),
            "istupakov/parakeet-tdt-0.6b-v3-onnx", "2b137ccbd5ba5421c1e1391a227af0ab94a9beb5", "",
            636_386_400, "e8d4ad9e39f32d3fa75d7b688bd125fb9e4e471f84ef633254d8407982c80642",
            23_543_873, "d72f8bc415771d70a03ce0bc5cb4d585ea1affb38d6c8177b44552915e5863b6", vocabPath = "vocab.txt",
        ),
        whisperCpp(
            "czechspeech", "CzechSpeech", mark("Whisper doučený na češtině, jiné jazyky neumí. Jen pro nekomerční použití."), "CC BY-NC 4.0",
            "moravianai/CzechSpeech", "9c66ba0281546f9d8089e2620eb10735add19f7f", "ggml-czechspeech-q4_0.bin",
            473_992_235, "04ead6662325354947015bba8604c0e3fbfb9fee598bca1d98340834cb8330a3", multilingual = false,
        ),
        whisperCpp(
            "whisper-turbo-q5", "Whisper large-v3-turbo Q5", mark("Poloviční velikost, umí přes 90 jazyků."), "MIT",
            "ggerganov/whisper.cpp", "5359861c739e955e79d9a303bcbc70fb988958b1", "ggml-large-v3-turbo-q5_0.bin",
            574_041_195, "394221709cd5ad1f40c46e6031ca61bce88931e6e088c188294c6d5a55ffa7e2",
        ),
    )

    /** Pro shrnutí a úkoly. */
    val summaries: List<LocalModel> = listOf(
        gemma(
            "gemma-4-e2b", "Gemma 4 E2B", mark("Rychlejší a nenáročná na paměť."), ramBytes = 1_800_000_000, cacheBytes = 790_000_000,
            "litert-community/gemma-4-E2B-it-litert-lm", "c6a1202a829ddd234650c1adaebfa7215c935c8b", "gemma-4-E2B-it.litertlm",
            2_481_831_936, "3bbd6af6e175fec302cf1a0ebbbf13a0dd15a446215e20abec980042d9f27415",
        ),
        gemma(
            "gemma-4-e4b", "Gemma 4 E4B", mark("Větší model, píše lépe, ale pomaleji."), ramBytes = 3_100_000_000, cacheBytes = 2_210_000_000,
            "litert-community/gemma-4-E4B-it-litert-lm", "b36a48015f01c40eb6f973fc4dd3b7e67d1f734e", "gemma-4-E4B-it.litertlm",
            3_486_040_064, "5fe10535721076d52470ace26f54952b1648fbbaf5e56f707e5432a74dc5bd1d",
        ),
    )

    val all: List<LocalModel> = transcripts + summaries

    fun byId(id: String): LocalModel? = all.firstOrNull { it.id == id }

    private fun whisperCpp(
        id: String, name: String, note: String, license: String, repo: String, revision: String, path: String,
        bytes: Long, sha: String, multilingual: Boolean = true,
    ) = LocalModel(
        id, name, ModelFamily.WHISPER_CPP, note, ramBytes = GB, license = license,
        files = listOf(file(repo, revision, path, "model.bin", bytes, sha)), multilingual = multilingual,
    )

    private fun gemma(
        id: String, name: String, note: String, ramBytes: Long, cacheBytes: Long, repo: String, revision: String, path: String,
        bytes: Long, sha: String,
    ) = LocalModel(
        id, name, ModelFamily.GEMMA, note, ramBytes, license = "Apache 2.0",
        files = listOf(file(repo, revision, path, "model.litertlm", bytes, sha)), cacheBytes = cacheBytes,
    )

    private fun parakeet(
        id: String, name: String, note: String, repo: String, revision: String, dir: String,
        encoderBytes: Long, encoderSha: String, decoderBytes: Long, decoderSha: String,
        vocabPath: String, license: String = "CC BY 4.0",
    ) = LocalModel(
        id, name, ModelFamily.PARAKEET, note, ramBytes = 1_300_000_000, license = license,
        files = listOf(
            file(repo, revision, "${dir}encoder-model.int8.onnx", "encoder.onnx", encoderBytes, encoderSha),
            file(repo, revision, "${dir}decoder_joint-model.int8.onnx", "decoder_joint.onnx", decoderBytes, decoderSha),
            file(repo, revision, vocabPath, "vocab.txt", 93_939, PARAKEET_VOCAB),
        ),
    )
}

private const val WHISPER_REPO = "onnx-community/whisper-large-v3-turbo"
private const val WHISPER_REV = "360ebcde2559d60bb474678be3c1de9ef347d01a"

/** Přepis v telefonu modelem s časy slov: mluvčí pozná ze společné nahrávky podle hlasitosti stran. */
val cz.hnizdil.callrecorder.settings.AzureSettings.timesWordsInPhone: Boolean
    get() = transcribesLocally && LocalModels.byId(localModel)?.timesWords == true

/**
 * Převádět strany přímého záznamu zvlášť: pro přepis po stranách, nebo k poslechu jedné strany, když se jen nahrává.
 * Model s časy slov je nepotřebuje, dvě kódování navíc po každém hovoru by jen ubírala baterii.
 */
val cz.hnizdil.callrecorder.settings.AzureSettings.encodesSides: Boolean
    get() = !transcribes || splitSides && !timesWordsInPhone
