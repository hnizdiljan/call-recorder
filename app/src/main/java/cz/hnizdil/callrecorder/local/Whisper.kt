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

fun localTranscriber(context: Context) = Transcriber { audio, settings, _ ->
    require(settings.transcriptModel.isTranscript)
    settings.transcriptModel.use(context) { Whisper().transcribe(it, audio) }
}

@Keep
internal class Whisper {
    private external fun open(path: String): Long
    private external fun close(handle: Long): Long
    private external fun decode(handle: Long, pcm: FloatArray, samples: Int): Long
    private val result = mutableListOf<TranscribedPhrase>()
    private var offset = 0L
    private var duration = 0L

    fun segment(start: Long, end: Long, bytes: ByteArray) {
        val text = bytes.decodeToString().trim()
        if (text.isNotEmpty() && start in 0 until duration) {
            result += TranscribedPhrase(null, offset + start, (minOf(end, duration) - start).coerceAtLeast(1), text)
        }
    }

    suspend fun transcribe(model: File, audio: File): List<TranscribedPhrase> {
        System.loadLibrary("callai")
        val handle = open(model.path)
        if (handle == 0L) throw ServiceException.Rejected("Whisper se nepodařilo načíst")
        try {
            readAudio(audio) { pcm, count ->
                duration = count / 16L
                if (count >= 1600 && pcm.asSequence().take(count).any { kotlin.math.abs(it) > 0.003f }) {
                    if (decode(handle, pcm, count) != 0L) throw ServiceException.Rejected("Whisper nedokončil přepis")
                }
                offset += duration
            }
            return result
        } finally {
            close(handle)
        }
    }
}

// Aplikace nahrává 16 kHz. MediaExtractor otevře M4A, FLAC i původní WAV.
private suspend fun readAudio(file: File, consume: (FloatArray, Int) -> Unit) {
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
                        consume(pcm, used)
                        used = 0
                    }
                }
                codec.releaseOutputBuffer(index, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
            if (used > 0) consume(pcm, used)
        } finally {
            codec.release()
        }
    } catch (e: java.io.IOException) {
        throw ServiceException.BadAudio()
    } finally {
        source.release()
    }
}
