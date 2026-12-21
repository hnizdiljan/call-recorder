package cz.hnizdil.callrecorder.local

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import cz.hnizdil.callrecorder.processing.TranscribedPhrase
import java.io.Closeable
import java.io.File
import java.nio.FloatBuffer
import java.nio.IntBuffer
import java.nio.LongBuffer

/** Přepíše jeden připravený úsek zvuku (16 kHz mono) na text. */
interface SpeechEngine : Closeable {
    fun recognize(pcm: FloatArray, at: Long, length: Long): List<TranscribedPhrase>
}

/** Načte převod zvuku přibalený v aplikaci (`assets/asr`). */
fun interface AssetReader {
    fun read(name: String): ByteArray
}

internal object Ort {
    /** Telemetrie knihovny by posílala údaje o telefonu Microsoftu; přepis v telefonu nemá nic odesílat. */
    val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment().apply { runCatching { setTelemetry(false) } } }

    fun options(threads: Int) = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(threads)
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
class ParakeetEngine(dir: File, assets: AssetReader, threads: Int) : SpeechEngine {
    private val vocab = ParakeetVocab(File(dir, "vocab.txt").readLines())
    private val resources = ArrayDeque<AutoCloseable>()

    private fun <T : AutoCloseable> open(factory: () -> T): T = try {
        factory().also { resources.addFirst(it) }
    } catch (e: Throwable) {
        close()
        throw e
    }

    private val opts = open { Ort.options(threads) }
    private val pre = open { Ort.env.createSession(assets.read("nemo128.onnx"), opts) }
    private val encoder = open { Ort.env.createSession(File(dir, "encoder.onnx").path, opts) }
    private val joint = open { Ort.env.createSession(File(dir, "decoder_joint.onnx").path, opts) }
    private val stateShape = joint.inputInfo.getValue("input_states_1").info.let {
        val s = (it as ai.onnxruntime.TensorInfo).shape
        longArrayOf(s[0], 1, s[2])
    }

    override fun recognize(pcm: FloatArray, at: Long, length: Long): List<TranscribedPhrase> {
        val audio = SpeechChunks.prepare(pcm)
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
        val text = vocab.text(TdtDecoder.decode(frames, vocab.blank, vocab.size) { t, last, state -> step(encoded, t, last, state) })
        return if (text.isBlank()) emptyList() else listOf(TranscribedPhrase(null, at, length, text))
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
        while (resources.isNotEmpty()) resources.removeFirst().close()
    }
}

/** Hladové dekódování TDT: v každém kroku token a o kolik snímků posunout. */
object TdtDecoder {
    class State(val a: FloatArray, val b: FloatArray)
    class Step(val logits: FloatArray, val state: State)

    private const val MAX_PER_FRAME = 10

    /** [step] dostane snímek, poslední token a stav dekodéru; vrací tokeny bez prázdného. */
    fun decode(frames: Int, blank: Int, vocabSize: Int, step: (Int, Int, State?) -> Step): List<Int> {
        val out = mutableListOf<Int>()
        var state: State? = null
        var last = blank
        var t = 0
        var emitted = 0
        while (t < frames) {
            val s = step(t, last, state)
            val token = argmax(s.logits, 0, vocabSize)
            val skip = argmax(s.logits, vocabSize, s.logits.size)
            if (token != blank) {
                out += token
                last = token
                state = s.state
                emitted++
            }
            when {
                skip > 0 -> { t += skip; emitted = 0 }
                token == blank || emitted >= MAX_PER_FRAME -> { t++; emitted = 0 }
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
    private val tokens: Map<Int, String> = lines.filter { it.isNotBlank() }.associate { line ->
        val cut = line.lastIndexOf(' ')
        line.substring(cut + 1).toInt() to line.substring(0, cut)
    }
    val size: Int = tokens.size
    val blank: Int = tokens.entries.first { it.value == "<blk>" }.key

    fun text(ids: List<Int>): String =
        ids.joinToString("") { tokens[it].orEmpty() }.replace('\u2581', ' ').trim()
}
