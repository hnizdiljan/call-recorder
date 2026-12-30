package cz.hnizdil.callrecorder.local

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.processing.SpokenWord
import java.io.Closeable
import java.io.File
import java.nio.FloatBuffer
import java.nio.IntBuffer
import java.nio.LongBuffer

/** Přepíše jeden připravený úsek zvuku (16 kHz mono) na text. */
interface SpeechEngine : Closeable {
    fun transcribe(audio: FloatArray): Spoken
}

/**
 * Text úseku. [words] mají čas od začátku úseku a jsou prázdná, když model časy slov nezná; [sentences] jsou věty s časem,
 * když zná aspoň ty.
 */
class Spoken(val text: String, val words: List<SpokenWord> = emptyList(), val sentences: List<SpokenWord> = emptyList())

/** Načte převod zvuku přibalený v aplikaci (`assets/asr`). */
fun interface AssetReader {
    fun read(name: String): ByteArray
}

internal object Ort {
    /** Telemetrie knihovny by posílala údaje o telefonu Microsoftu; přepis v telefonu nemá nic odesílat. */
    val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment().apply { runCatching { setTelemetry(false) } } }

    fun options(threads: Int) = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(threads)
        // Volná vlákna by mezi kroky dekodéru naprázdno točila procesor; na telefonu to jen vybíjí baterii.
        addConfigEntry("session.intra_op.allow_spinning", "0")
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
    }

    fun floats(data: FloatArray, vararg shape: Long): OnnxTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape)
    fun longs(data: LongArray, vararg shape: Long): OnnxTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(data), shape)
    fun ints(data: IntArray, vararg shape: Long): OnnxTensor = OnnxTensor.createTensor(env, IntBuffer.wrap(data), shape)

    /** Převod zvuku na příznaky modelu: [waveform] → (příznaky, jejich tvar). */
    fun features(pre: OrtSession, waveform: FloatArray): Pair<FloatArray, LongArray> =
        floats(waveform, 1, waveform.size.toLong()).use { w ->
            longs(longArrayOf(waveform.size.toLong()), 1).use { len ->
                pre.run(mapOf("waveforms" to w, "waveforms_lens" to len), setOf("features")).use { r ->
                    val t = r[0] as OnnxTensor
                    t.floatBuffer.toArray() to t.info.shape
                }
            }
        }

    fun FloatBuffer.toArray() = FloatArray(remaining()).also { get(it) }
}

/** Parakeet TDT (Parakeet Ultra, Orukeet, Parakeet v3): kodér a společný dekodér s délkami kroků. */
class ParakeetEngine(dir: File, assets: AssetReader, threads: Int, words: List<String>) : SpeechEngine {
    private val opts = Ort.options(threads)
    private val pre = Ort.env.createSession(assets.read("nemo128.onnx"), opts)
    private val encoder = Ort.env.createSession(File(dir, "encoder.onnx").path, opts)
    // Dekodér je malý a běží po krocích tisíckrát za minutu; víc vláken by se jen synchronizovalo.
    private val jointOpts = Ort.options(1)
    private val joint = Ort.env.createSession(File(dir, "decoder_joint.onnx").path, jointOpts)
    private val vocab = ParakeetVocab(File(dir, "vocab.txt").readLines())
    private val boost = if (words.isEmpty()) null else WordBoost(vocab.tokens, words)
    private val stateShape = joint.inputInfo.getValue("input_states_1").info.let {
        val s = (it as ai.onnxruntime.TensorInfo).shape
        longArrayOf(s[0], 1, s[2])
    }

    override fun transcribe(audio: FloatArray): Spoken {
        val (features, shape) = Ort.features(pre, audio)
        val (encoded, frames) = Ort.floats(features, *shape).use { f ->
            Ort.longs(longArrayOf(shape[2]), 1).use { len ->
                encoder.run(mapOf("audio_signal" to f, "length" to len)).use { r ->
                    val out = r[0] as OnnxTensor
                    // [1, 1024, T]; skutečný počet snímků je v délkách.
                    val count = ((r[1] as OnnxTensor).longBuffer.get(0)).toInt()
                    Encoded(with(Ort) { out.floatBuffer.toArray() }, out.info.shape[1].toInt(), out.info.shape[2].toInt()) to count
                }
            }
        }
        val tokens = TdtDecoder.decode(frames, vocab.blank, vocab.size, boost) { t, last, state -> step(encoded, t, last, state) }
        return Spoken(vocab.text(tokens.map { it.id }), vocab.words(tokens))
    }

    private class Encoded(val data: FloatArray, val dim: Int, val frames: Int) {
        fun frame(t: Int) = FloatArray(dim) { data[it * frames + t] }
    }

    private fun step(encoded: Encoded, t: Int, last: Int, state: TdtDecoder.State?): TdtDecoder.Step {
        val size = (stateShape[0] * stateShape[1] * stateShape[2]).toInt()
        val s1 = state?.a ?: FloatArray(size)
        val s2 = state?.b ?: FloatArray(size)
        val inputs = mapOf(
            "encoder_outputs" to Ort.floats(encoded.frame(t), 1, encoded.dim.toLong(), 1),
            "targets" to Ort.ints(intArrayOf(last), 1, 1),
            "target_length" to Ort.ints(intArrayOf(1), 1),
            "input_states_1" to Ort.floats(s1, *stateShape),
            "input_states_2" to Ort.floats(s2, *stateShape),
        )
        try {
            joint.run(inputs, setOf("outputs", "output_states_1", "output_states_2")).use { r ->
                with(Ort) {
                    return TdtDecoder.Step(
                        (r[0] as OnnxTensor).floatBuffer.toArray(),
                        TdtDecoder.State((r[1] as OnnxTensor).floatBuffer.toArray(), (r[2] as OnnxTensor).floatBuffer.toArray()),
                    )
                }
            }
        } finally {
            inputs.values.forEach { it.close() }
        }
    }

    override fun close() {
        joint.close(); encoder.close(); pre.close(); jointOpts.close(); opts.close()
    }
}

/** Hladové dekódování TDT: v každém kroku token a o kolik snímků posunout. */
object TdtDecoder {
    /** Token a snímek, na kterém zazněl. */
    data class Token(val id: Int, val frame: Int)
    class State(val a: FloatArray, val b: FloatArray)
    class Step(val logits: FloatArray, val state: State)

    private const val MAX_PER_FRAME = 10

    /** Kam dekodér došel; [word] = kde ve slově ze slovníčku je. */
    private data class Place(val frame: Int, val emitted: Int, val last: Int, val state: State?, val word: WordBoost.Node?)

    /**
     * [step] dostane snímek, poslední token a stav dekodéru; vrací tokeny bez prázdného. Slova z [boost] dostanou přednost
     * před podobně znějícími, jen když se složí celá.
     */
    fun decode(frames: Int, blank: Int, vocabSize: Int, boost: WordBoost? = null, step: (Int, Int, State?) -> Step): List<Token> {
        fun Place.hear() = step(frame, last, state)

        fun Step.loss(token: Int) = logits[argmax(logits, 0, vocabSize)] - logits[token]

        fun Place.after(heard: Step, token: Int, word: WordBoost.Node?): Place {
            val skip = argmax(heard.logits, vocabSize, heard.logits.size)
            val spoken = token != blank
            val stays = skip == 0 && spoken && emitted + 1 < MAX_PER_FRAME
            return Place(
                if (stays) frame else frame + maxOf(skip, 1), if (stays) emitted + 1 else 0,
                if (spoken) token else last, if (spoken) heard.state else state, word,
            )
        }

        /** Složí slovo ze slovníčku tokenem [first] od místa [from]; null = celé v nahrávce není. */
        fun Place.spell(boost: WordBoost, from: WordBoost.Node?, first: Int, firstHeard: Step): Pair<List<Token>, Place>? {
            val tokens = mutableListOf<Token>()
            var place = copy(word = from)
            var heard = firstHeard
            var token = first
            var lost = firstHeard.loss(first)
            while (true) {
                val word = if (token == blank) place.word else boost.after(place.word, token) ?: return null
                if (token != blank) tokens += Token(token, place.frame)
                place = place.after(heard, token, word)
                if (word?.complete == true) return tokens to place.copy(word = null)
                if (place.frame >= frames) return null
                heard = place.hear()
                val best = argmax(heard.logits, 0, vocabSize)
                token = if (best == blank) blank else boost.candidates(heard.logits, best, place.word, lost).firstOrNull() ?: best
                lost += heard.loss(token)
            }
        }

        val out = mutableListOf<Token>()
        var place = Place(0, 0, blank, null, null)
        while (place.frame < frames) {
            val heard = place.hear()
            val token = argmax(heard.logits, 0, vocabSize)
            // Kde model neslyší nic, nevloží se ani slovo ze slovníčku.
            val spelled = if (token == blank || boost == null) null else setOf(place.word, null).firstNotNullOfOrNull { from ->
                boost.candidates(heard.logits, token, from).firstNotNullOfOrNull { place.spell(boost, from, it, heard) }
            }
            if (spelled != null) {
                out += spelled.first
                place = spelled.second
            } else {
                if (token != blank) out += Token(token, place.frame)
                val word = if (token == blank) place.word else boost?.after(place.word, token) ?: boost?.after(null, token)
                place = place.after(heard, token, word?.takeUnless { it.complete })
            }
        }
        return out
    }

    private fun argmax(a: FloatArray, from: Int, to: Int): Int {
        var best = from
        for (i in from + 1 until to) if (a[i] > a[best]) best = i
        return best - from
    }
}

/** Slovník Parakeetu: řádky `token id`, mezera se píše jako ▁. */
class ParakeetVocab(lines: List<String>) {
    val tokens: Map<Int, String> = lines.filter { it.isNotBlank() }.associate { line ->
        val cut = line.lastIndexOf(' ')
        line.substring(cut + 1).toInt() to line.substring(0, cut)
    }
    val size: Int = tokens.size
    val blank: Int = tokens.entries.first { it.value == "<blk>" }.key

    fun text(ids: List<Int>): String =
        ids.joinToString("") { tokens[it].orEmpty() }.replace('\u2581', ' ').trim()

    /** Slova s časem; nové začíná tokenem s ▁, ostatní tokeny k němu patří. */
    fun words(spoken: List<TdtDecoder.Token>): List<SpokenWord> {
        val parts = mutableListOf<MutableList<TdtDecoder.Token>>()
        for (token in spoken) {
            if (parts.isEmpty() || tokens[token.id].orEmpty().startsWith('\u2581')) parts += mutableListOf(token) else parts.last() += token
        }
        return parts.map { SpokenWord(it.first().frame * FRAME_MS, (it.last().frame + 1) * FRAME_MS, text(it.map(TdtDecoder.Token::id))) }
            .filter { it.text.isNotEmpty() }
    }

    private companion object {
        const val FRAME_MS = 80L
    }
}

/** Whisper (large-v3-turbo z onnx-community): kodér 30s okna a dekodér s mezipamětí. Neznámý [language] rozpozná sám. */
class WhisperEngine(dir: File, assets: AssetReader, threads: Int, language: String) : SpeechEngine {
    private val opts = Ort.options(threads)
    private val pre = Ort.env.createSession(assets.read("whisper128.onnx"), opts)
    private val encoder = Ort.env.createSession(File(dir, "encoder.onnx").path, opts)
    private val decoder = Ort.env.createSession(File(dir, "decoder.onnx").path, opts)
    private val vocab = WhisperVocab(File(dir, "vocab.json").readText(), File(dir, "added_tokens.json").readText())
    private val pastNames = decoder.inputNames.filter { it.startsWith("past_key_values.") }
    private val pastShapes = pastNames.associateWith { name ->
        (decoder.inputInfo.getValue(name).info as ai.onnxruntime.TensorInfo).shape.let { longArrayOf(1, it[1], 0, it[3]) }
    }
    private val start = vocab.id("<|startoftranscript|>")
    private val language: Long? = vocab.language(language)
    private val end = vocab.id("<|endoftext|>")

    override fun transcribe(audio: FloatArray): Spoken {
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
            val prompt = longArrayOf(start, language ?: detect(hidden, empty), vocab.id("<|transcribe|>"), vocab.id("<|notimestamps|>"))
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
        return Spoken(vocab.text(tokens))
    }

    /** Jazyk je první slovo, které by dekodér napsal; vybírá se jen mezi jazyky. */
    private fun detect(hidden: OnnxTensor, empty: Map<String, OnnxTensor>): Long {
        val inputs = mapOf(
            "input_ids" to Ort.longs(longArrayOf(start), 1, 1),
            "use_cache_branch" to OnnxTensor.createTensor(Ort.env, booleanArrayOf(false)),
        )
        try {
            return decoder.run(inputs + ("encoder_hidden_states" to hidden) + empty).use { result ->
                val logits = (result[0] as OnnxTensor).floatBuffer
                vocab.languages.maxBy { logits.get(it.toInt()) }
            }
        } finally {
            inputs.values.forEach { it.close() }
        }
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

    /** Jazyky, mezi kterými model vybírá; ve slovníku leží mezi začátkem přepisu a povelem k překladu. */
    val languages: List<Long> by lazy { (id("<|startoftranscript|>") + 1 until id("<|translate|>")).toList() }

    /** Null = model takový jazyk nezná a musí ho poznat ze zvuku. */
    fun language(tag: String): Long? = ids["<|${RENAMED[tag] ?: tag}|>"]?.takeIf { it in languages }

    fun id(token: String): Long = ids[token] ?: error("Slovník nezná $token")

    fun text(ids: List<Long>): String {
        val chars = ids.mapNotNull { tokens[it] }.filterNot { it.startsWith("<|") }.joinToString("")
        val out = ByteArray(chars.length) { (bytes[chars[it]] ?: '?'.code).toByte() }
        return String(out, Charsets.UTF_8).trim()
    }

    companion object {
        /** Android značí norštinu a filipínštinu jinak než Whisper. */
        private val RENAMED = mapOf("nb" to "no", "fil" to "tl")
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
