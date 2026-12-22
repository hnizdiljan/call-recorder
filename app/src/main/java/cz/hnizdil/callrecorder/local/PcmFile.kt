package cz.hnizdil.callrecorder.local

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.recording.MonoSource
import cz.hnizdil.callrecorder.recording.WavSource
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.log10

/**
 * Nahrávka převedená na 16 kHz mono do dočasného souboru (16 bitů). Model pak čte jen úsek,
 * který zrovna přepisuje – hodinový hovor by v paměti zabral stovky MB.
 */
class PcmFile private constructor(private val file: File) : SpeechSource {
    private val raf = RandomAccessFile(file, "r")
    val samples: Int get() = (raf.length() / 2).toInt()

    /** Hlasitost 20ms rámců v dB, podle ní se hledá řeč. */
    override fun frameDb(): DoubleArray {
        val frame = SpeechChunks.RATE / 50
        val n = samples / frame
        val out = DoubleArray(n)
        val bytes = ByteArray(frame * 2 * 250)
        raf.seek(0)
        var i = 0
        while (i < n) {
            val count = minOf(250, n - i)
            raf.readFully(bytes, 0, count * frame * 2)
            val shorts = ByteBuffer.wrap(bytes, 0, count * frame * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            for (k in 0 until count) {
                var sum = 0.0
                for (j in 0 until frame) {
                    val v = shorts.get(k * frame + j) / 32768.0
                    sum += v * v
                }
                out[i + k] = 10 * log10(sum / frame + 1e-10)
            }
            i += count
        }
        return out
    }

    override fun read(chunk: Chunk): FloatArray {
        val bytes = ByteArray((chunk.end - chunk.start) * 2)
        raf.seek(chunk.start * 2L)
        raf.readFully(bytes)
        val shorts = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return FloatArray(shorts.remaining()) { shorts.get(it) / 32768f }
    }

    override fun close() {
        raf.close()
        file.delete()
    }

    companion object {
        /** Převede WAV, M4A nebo FLAC; jiná vzorkovací frekvence než 16 kHz se dopočítá. */
        fun decode(audio: File, temp: File): PcmFile {
            temp.outputStream().buffered().use { out ->
                if (audio.extension == "wav") fromWav(audio, out) else fromCodec(audio, out)
            }
            return PcmFile(temp)
        }

        private fun fromWav(audio: File, out: java.io.OutputStream) {
            val source = WavSource(audio)
            val rate = source.sampleRate
            val mono = if (source.channels == 2) MonoSource(source) else source
            mono.use { s ->
                val resampler = Resampler(rate)
                val buf = ShortArray(16_000)
                while (true) {
                    val n = s.read(buf)
                    if (n <= 0) break
                    resampler.write(buf, n, out)
                }
            }
        }

        private fun fromCodec(audio: File, out: java.io.OutputStream) {
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(audio.path)
                val track = (0 until extractor.trackCount).firstOrNull {
                    extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
                } ?: throw IOException(tr("Nahrávka nemá zvukovou stopu"))
                extractor.selectTrack(track)
                val format = extractor.getTrackFormat(track)
                val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
                try {
                    codec.configure(format, null, null, 0)
                    codec.start()
                    pump(extractor, codec, format, out)
                } finally {
                    codec.release()
                }
            } finally {
                extractor.release()
            }
        }

        private fun pump(extractor: MediaExtractor, codec: MediaCodec, format: MediaFormat, out: java.io.OutputStream) {
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var resampler = Resampler(format.getInteger(MediaFormat.KEY_SAMPLE_RATE))
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            while (true) {
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val n = extractor.readSampleData(codec.getInputBuffer(i)!!, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    channels = codec.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    resampler = Resampler(codec.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE))
                } else if (o >= 0) {
                    val data = codec.getOutputBuffer(o)!!.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                    val frames = info.size / 2 / channels
                    val mono = ShortArray(frames) { f ->
                        var sum = 0
                        for (c in 0 until channels) sum += data.get(f * channels + c)
                        (sum / channels).toShort()
                    }
                    resampler.write(mono, frames, out)
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        }
    }
}

/** Lineární převod na 16 kHz; při 16 kHz jen kopíruje. */
internal class Resampler(private val rate: Int) {
    private var position = 0.0
    private var previous: Short = 0
    private val step = rate / SpeechChunks.RATE.toDouble()

    fun write(buf: ShortArray, count: Int, out: java.io.OutputStream) {
        val bytes = ByteArray((count / step + 2).toInt() * 2)
        var k = 0
        if (rate == SpeechChunks.RATE) {
            for (i in 0 until count) { bytes[k++] = buf[i].toByte(); bytes[k++] = (buf[i].toInt() shr 8).toByte() }
        } else {
            // position je vůči začátku bufferu; -1 = poslední vzorek předchozího.
            while (position < count - 1) {
                val i = kotlin.math.floor(position).toInt()
                val a = if (i < 0) previous else buf[i]
                val b = buf[i + 1]
                val v = (a + (b - a) * (position - i)).toInt().toShort()
                bytes[k++] = v.toByte(); bytes[k++] = (v.toInt() shr 8).toByte()
                position += step
            }
            position -= count
            if (count > 0) previous = buf[count - 1]
        }
        out.write(bytes, 0, k)
    }
}
