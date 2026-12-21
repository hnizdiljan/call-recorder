package cz.hnizdil.callrecorder.local

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtSession
import java.io.File
import cz.hnizdil.callrecorder.processing.TranscribedPhrase

class WhisperEngine(dir: File, assets: AssetReader, threads: Int) : SpeechEngine {
    private val opts = Ort.options(threads)
    private val pre = Ort.env.createSession(assets.read("whisper128.onnx"), opts)
    private val encoder = Ort.env.createSession(File(dir, "encoder.onnx").path, opts)
    private val decoder = Ort.env.createSession(File(dir, "decoder.onnx").path, opts)
    private val vocab = WhisperVocab(File(dir, "vocab.json").readText(), File(dir, "added_tokens.json").readText())
    private val pastNames = decoder.inputNames.filter { it.startsWith("past_key_values.") }
    private val pastShapes = pastNames.associateWith { name ->
        (decoder.inputInfo.getValue(name).info as ai.onnxruntime.TensorInfo).shape.let { longArrayOf(1, it[1], 0, it[3]) }
    }
    private val prompt = longArrayOf(vocab.id("<|startoftranscript|>"), vocab.id("<|cs|>"), vocab.id("<|transcribe|>"), vocab.id("<|notimestamps|>"))
    private val end = vocab.id("<|endoftext|>")

    override fun recognize(pcm: FloatArray, at: Long, length: Long): List<TranscribedPhrase> =
        Sentences.split(transcribe(pcm), at.toInt(), length.toInt())

    private fun transcribe(audio: FloatArray): String {
        val window = audio.copyOf(WINDOW)
        val (features, shape) = Ort.features(pre, window)
        val hidden = Ort.floats(features, *shape).use { f ->
            encoder.run(mapOf("input_features" to f)).use { r ->
                val t = r[0] as OnnxTensor
                Ort.floats(with(Ort) { t.floatBuffer.toArray() }, *t.info.shape)
            }
        }
        val tokens = mutableListOf<Long>()
        val results = mutableListOf<OrtSession.Result>()
        val empty = pastNames.associateWith { Ort.floats(FloatArray(0), *pastShapes.getValue(it)) }
        try {
            var past: Map<String, OnnxTensor> = empty
            for (i in 0 until MAX_TOKENS) {
                val cached = tokens.isNotEmpty()
                val ids = if (cached) longArrayOf(tokens.last()) else prompt
                val stepInputs = mapOf(
                    "input_ids" to Ort.longs(ids, 1, ids.size.toLong()),
                    "use_cache_branch" to OnnxTensor.createTensor(Ort.env, booleanArrayOf(cached)),
                )
                val r = try {
                    decoder.run(stepInputs + ("encoder_hidden_states" to hidden) + past)
                } finally {
                    stepInputs.values.forEach { it.close() }
                }
                results += r
                val logits = (r[0] as OnnxTensor).floatBuffer
                val vocabSize = logits.remaining() / ids.size
                var best = 0
                val base = (ids.size - 1) * vocabSize
                for (k in 1 until vocabSize) if (logits.get(base + k) > logits.get(base + best)) best = k
                // Mezipaměť křížové pozornosti vrací model jen v prvním kroku; prázdné výstupy se nahrazovat nesmí.
                past = past.mapValues { (name, old) ->
                    val next = r.get(name.replace("past_key_values.", "present.")).get() as OnnxTensor
                    if (next.info.shape.any { it == 0L }) old else next
                }
                if (best.toLong() == end) break
                tokens += best.toLong()
                val loop = WhisperVocab.repeating(tokens)
                if (loop > 0) {
                    // Opakování nechá jednou, zbytek smyčky zahodí a úsek ukončí.
                    repeat(loop * (WhisperVocab.LOOP_TIMES - 1)) { tokens.removeAt(tokens.lastIndex) }
                    break
                }
                // Výsledky starší než předposlední už nic nedrží, kromě prvního s křížovou pozorností.
                if (results.size > 2) results.removeAt(1).close()
            }
        } finally {
            results.forEach { it.close() }
            empty.values.forEach { it.close() }
            hidden.close()
        }
        return vocab.text(tokens)
    }

    override fun close() {
        decoder.close(); encoder.close(); pre.close(); opts.close()
    }

    private companion object {
        const val WINDOW = 30 * SpeechChunks.RATE
        const val MAX_TOKENS = 440
    }
}

/** Slovník Whisperu: tokeny jsou bajty UTF-8 zakódované do znaků jako v GPT-2. */
class WhisperVocab(vocabJson: String, addedJson: String) {
    private val ids: Map<String, Long>
    private val tokens: Map<Long, String>
    private val bytes: Map<Char, Int>

    init {
        val json = kotlinx.serialization.json.Json
        val all = (json.parseToJsonElement(vocabJson) as kotlinx.serialization.json.JsonObject) +
            (json.parseToJsonElement(addedJson) as kotlinx.serialization.json.JsonObject)
        ids = all.mapValues { (_, v) -> (v as kotlinx.serialization.json.JsonPrimitive).content.toLong() }
        tokens = ids.entries.associate { (k, v) -> v to k }
        val printable = (33..126) + (161..172) + (174..255)
        val map = HashMap<Char, Int>()
        printable.forEach { map[it.toChar()] = it }
        var extra = 0
        for (b in 0..255) if (b !in printable) map[(256 + extra++).toChar()] = b
        bytes = map
    }

    fun id(token: String): Long = ids[token] ?: error("Slovník nezná $token")

    fun text(ids: List<Long>): String {
        val chars = ids.mapNotNull { tokens[it] }.filterNot { it.startsWith("<|") }.joinToString("")
        val out = ByteArray(chars.length) { (bytes[chars[it]] ?: '?'.code).toByte() }
        return String(out, Charsets.UTF_8).trim()
    }

    companion object {
        const val LOOP_TIMES = 4

        /** Model se zacyklil: konec tvoří tentýž úsek tokenů [LOOP_TIMES]× po sobě. Vrací jeho délku, jinak 0. */
        fun repeating(t: List<Long>): Int {
            for (k in 1..15) {
                if (t.size < LOOP_TIMES * k) break
                val last = t.subList(t.size - k, t.size)
                if ((1 until LOOP_TIMES).all { j -> t.subList(t.size - (j + 1) * k, t.size - j * k) == last }) return k
            }
            return 0
        }
    }
}
