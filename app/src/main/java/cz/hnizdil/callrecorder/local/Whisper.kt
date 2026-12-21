package cz.hnizdil.callrecorder.local

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.annotation.Keep
import cz.hnizdil.callrecorder.processing.*
import java.io.File
import java.nio.ByteOrder
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

fun localTranscriber(context: Context, checkpointDir: File? = null) = Transcriber { audio, settings, _ ->
    val model = settings.transcriptModel
    require(model.isTranscript)
    val auto = model == Model.WHISPER && settings.whisperAutoLanguage
    model.use(context) { path ->
        val engine: SpeechEngine = if (model.onnx != null) {
            val assets = AssetReader { name -> context.assets.open("asr/$name").use { it.readBytes() } }
            val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
            if (model == Model.WHISPER_ONNX) WhisperEngine(path, assets, threads)
            else ParakeetEngine(path, assets, threads)
        } else Whisper(path, auto, model == Model.CZECH)
        engine.use {
            val result = mutableListOf<TranscribedPhrase>()
            var offset = 0L
            val progress = checkpointDir?.let { dir -> SpeechCheckpoints(dir, model, auto, audio) }
            readAudio(audio) { pcm, count, last ->
                val chunks = SpeechChunks.split(if (count == pcm.size) pcm else pcm.copyOf(count))
                // Necháme nedokončenou promluvu na začátku příštího okna.
                val consumed = if (last) count else chunks.lastOrNull()
                    ?.takeIf { it.end >= count - 16_000 && it.start > 0 }?.start ?: count - 16_000
                for (chunk in chunks) {
                    if (chunk.end > consumed) break
                    currentCoroutineContext().ensureActive()
                    val at = offset + chunk.start / 16
                    val length = (chunk.end - chunk.start) / 16L
                    val words = progress?.read(at, length) ?: run {
                        val input = pcm.copyOfRange(chunk.start, chunk.end)
                        val phrases = engine.recognize(input, at, length)
                        progress?.save(at, length, phrases)
                        phrases
                    }
                    result += words
                }
                offset += consumed / 16L
                consumed
            }
            result
        }
    }
}

@Keep
internal class Whisper(model: File, private val autoLanguage: Boolean, private val czech: Boolean) : SpeechEngine {
    private external fun open(path: String): Long
    private external fun close(handle: Long): Long
    private external fun decode(handle: Long, pcm: FloatArray, samples: Int, autoLanguage: Boolean, czech: Boolean): Long
    private val result = mutableListOf<TranscribedPhrase>()
    private var offset = 0L
    private var duration = 0L
    private val handle: Long

    init {
        System.loadLibrary("callai")
        handle = open(model.path)
        if (handle == 0L) throw ServiceException.Rejected("Whisper se nepodařilo načíst")
    }

    fun segment(start: Long, end: Long, bytes: ByteArray) {
        val text = bytes.decodeToString().trim()
        if (text.isNotEmpty() && start in 0 until duration) {
            result += TranscribedPhrase(null, offset + start, (minOf(end, duration) - start).coerceAtLeast(1), text)
        }
    }

    override fun recognize(pcm: FloatArray, at: Long, length: Long): List<TranscribedPhrase> {
        offset = at
        duration = length
        result.clear()
        if (decode(handle, pcm, pcm.size, autoLanguage, czech) != 0L) throw ServiceException.Rejected("Whisper nedokončil přepis")
        return result.toList()
    }

    override fun close() {
        close(handle)
    }
}

// Aplikace nahrává 16 kHz. MediaExtractor otevře M4A, FLAC i původní WAV.
private suspend fun readAudio(file: File, consume: suspend (FloatArray, Int, Boolean) -> Int) {
    val source = MediaExtractor()
    try {
        source.setDataSource(file.path)
        val track = (0 until source.trackCount).first { source.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/") }
        val format = source.getTrackFormat(track)
        source.selectTrack(track)
        val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            val pcm = FloatArray(30 * 16000)
            var used = 0
            var ended = false
            while (true) {
                currentCoroutineContext().ensureActive()
                if (!ended) {
                    val index = codec.dequeueInputBuffer(10000)
                    if (index >= 0) {
                        val n = source.readSampleData(codec.getInputBuffer(index)!!, 0)
                        ended = n < 0
                        codec.queueInputBuffer(index, 0, maxOf(n, 0), maxOf(source.sampleTime, 0), if (ended) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                        if (!ended) source.advance()
                    }
                }
                val index = codec.dequeueOutputBuffer(info, 10000)
                if (index < 0) continue
                val output = codec.outputFormat
                check(output.getInteger(MediaFormat.KEY_SAMPLE_RATE) == 16000)
                val channels = output.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                check(channels in 1..2)
                val buf = codec.getOutputBuffer(index)!!.order(ByteOrder.nativeOrder()).asShortBuffer()
                while (buf.remaining() >= channels) {
                    var sum = 0
                    repeat(channels) { sum += buf.get().toInt() }
                    pcm[used++] = sum / (32768f * channels)
                    if (used == pcm.size) {
                        val consumed = consume(pcm, used, false)
                        pcm.copyInto(pcm, 0, consumed, used)
                        used -= consumed
                    }
                }
                codec.releaseOutputBuffer(index, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
            if (used > 0) consume(pcm, used, true)
        } finally {
            codec.release()
        }
    } catch (e: java.io.IOException) {
        throw ServiceException.BadAudio()
    } finally {
        source.release()
    }
}
