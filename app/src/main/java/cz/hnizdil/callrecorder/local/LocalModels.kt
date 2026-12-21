package cz.hnizdil.callrecorder.local

/** Druh modelu: každý potřebuje jiný převod zvuku a jiné skládání textu. */
enum class ModelFamily { PARAKEET, WHISPER }

/** Soubor modelu na Hugging Face, přišpendlený na revizi a ověřený součtem SHA-256. */
data class ModelFile(val name: String, val url: String, val bytes: Long, val sha256: String)

data class LocalModel(
    val id: String,
    val name: String,
    val family: ModelFamily,
    /** Co model umí, krátce pro výběr v nastavení. */
    val note: String,
    /** Kolik RAM model při přepisu potřebuje (změřeno na počítači, se zálohou). */
    val ramBytes: Long,
    val license: String,
    val files: List<ModelFile>,
) {
    val bytes: Long get() = files.sumOf { it.bytes }

    /** Model ví, kdy které slovo zaznělo. */
    val timesWords: Boolean get() = family == ModelFamily.PARAKEET
}

private const val HF = "https://huggingface.co"
private const val GB = 1_000_000_000L

private fun file(repo: String, revision: String, path: String, name: String, bytes: Long, sha256: String) =
    ModelFile(name, "$HF/$repo/resolve/$revision/$path", bytes, sha256)

private const val PARAKEET_VOCAB = "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d"

/** Modely, které jde stáhnout. Pořadí podle přesnosti na skutečných českých hovorech. */
object LocalModels {
    val all: List<LocalModel> = listOf(
        parakeet(
            "parakeet-ultra", "Parakeet Ultra", "Nejpřesnější a rychlý.",
            "Olicorne/parakeet-tdt-0.6b-v3-ultra-onnx", "1024c48eabd5238be40858ec784ddd2c67ab0a5a", "int8/",
            649_431_593, "714047d70be4b612dce02e0ab2f9e0d6552f78adc421f408d154070796bc2dcf",
            18_203_490, "667ffde2242a560923cba6bc7f69ef03d736f8a36ca9588f2e6f9fa818cf2fc1", vocabPath = "vocab.txt",
        ),
        LocalModel(
            "whisper-turbo", "Whisper large-v3-turbo", ModelFamily.WHISPER,
            "Skoro stejně přesný, ale několikrát pomalejší.", ramBytes = 2 * GB, license = "MIT",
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
            "orukeet", "Orukeet", "Upravený Parakeet, na hovorech o něco slabší.",
            "oruk/orukeet", "1fb87865d4f49b9b8b805e8c70d38200a229a07d", "onnx/combined-v0.1.0-int8/",
            653_182_378, "7b55f2a504a20a8e462899f5befd45f4a1784948d76ed0127902d9cf39405487",
            18_202_844, "95d3b1f53f9aadc5ef58e63664a3681a2184ee228b5010e1ef975a1c4ea8318a",
            vocabPath = "onnx/combined-v0.1.0-int8/vocab.txt", license = "CC BY-SA 4.0",
        ),
        parakeet(
            "parakeet-v3", "Parakeet v3", "Původní model od NVIDIA.",
            "istupakov/parakeet-tdt-0.6b-v3-onnx", "2b137ccbd5ba5421c1e1391a227af0ab94a9beb5", "",
            636_386_400, "e8d4ad9e39f32d3fa75d7b688bd125fb9e4e471f84ef633254d8407982c80642",
            23_543_873, "d72f8bc415771d70a03ce0bc5cb4d585ea1affb38d6c8177b44552915e5863b6", vocabPath = "vocab.txt",
        ),
    )

    fun byId(id: String): LocalModel? = all.firstOrNull { it.id == id }

    private fun parakeet(
        id: String, name: String, note: String, repo: String, revision: String, dir: String,
        encoderBytes: Long, encoderSha: String, decoderBytes: Long, decoderSha: String,
        vocabPath: String, license: String = "CC BY 4.0",
    ) = LocalModel(
        id, name, ModelFamily.PARAKEET, note, ramBytes = 3 * GB / 2, license = license,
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
