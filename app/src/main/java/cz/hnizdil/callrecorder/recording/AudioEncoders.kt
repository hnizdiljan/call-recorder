package cz.hnizdil.callrecorder.recording

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import cz.hnizdil.callrecorder.i18n.tr
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer

interface AudioEncoder {
    /** Převede celý [source] do souboru (zdroj nezavírá). Při chybě hází a částečný výstup smaže. */
    fun encode(source: PcmSource, out: File)
}

/** M4A s AAC-LC – zvuk pro přehrávání a přepis. */
class AacEncoder(private val bitRate: Int = 48_000) : AudioEncoder {
    override fun encode(source: PcmSource, out: File) {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, source.sampleRate, source.channels).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
        }
        encodeToFile(source, format, out) { Mp4Sink(out) }
    }

    private class Mp4Sink(out: File) : EncodedSink {
        private val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        private var track = -1

        override fun onFormat(format: MediaFormat) {
            track = muxer.addTrack(format)
            muxer.start()
        }

        override fun onData(data: ByteBuffer, info: MediaCodec.BufferInfo) {
            val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
            if (!isConfig && track >= 0) muxer.writeSampleData(track, data, info)
        }

        override fun finish(frames: Long) {
            if (track < 0) throw IOException(tr("Enkodér nevytvořil žádná data"))
            muxer.stop()
        }

        override fun close() = muxer.release()
    }
}

/** Bezztrátový FLAC – záloha původního zvuku. */
class FlacEncoder : AudioEncoder {
    override fun encode(source: PcmSource, out: File) {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_FLAC, source.sampleRate, source.channels).apply {
            setInteger(MediaFormat.KEY_FLAC_COMPRESSION_LEVEL, 5)
        }
        encodeToFile(source, format, out) { FlacSink(out) }
    }

    /** Kodek vydá hlavičku FLAC jako konfiguraci a za ní rámce; soubor je jejich prosté spojení. */
    private class FlacSink(private val out: File) : EncodedSink {
        private val stream = out.outputStream().buffered()
        private var bytes = ByteArray(0)
        private var hasAudio = false

        override fun onFormat(format: MediaFormat) = Unit

        override fun onData(data: ByteBuffer, info: MediaCodec.BufferInfo) {
            if (bytes.size < info.size) bytes = ByteArray(info.size)
            data.get(bytes, 0, info.size)
            stream.write(bytes, 0, info.size)
            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) hasAudio = true
        }

        override fun finish(frames: Long) {
            if (!hasAudio) throw IOException(tr("Enkodér nevytvořil žádná data"))
            stream.flush()
            writeLength(frames)
        }

        /** Kodek nechá délku v hlavičce nulovou; bez ní by přehrávač neuměl posouvat. */
        private fun writeLength(frames: Long) = RandomAccessFile(out, "rw").use { raf ->
            val head = ByteArray(STREAMINFO_LENGTH_AT + 5)
            raf.readFully(head)
            if (String(head, 0, 4, Charsets.US_ASCII) != "fLaC" || head[4].toInt() and 0x7f != 0) throw IOException(tr("Neplatná hlavička FLAC"))
            // 36 bitů: spodní půlka prvního bajtu a čtyři další.
            head[STREAMINFO_LENGTH_AT] = ((head[STREAMINFO_LENGTH_AT].toInt() and 0xf0) or ((frames shr 32).toInt() and 0x0f)).toByte()
            for (i in 1..4) head[STREAMINFO_LENGTH_AT + i] = (frames shr (32 - 8 * i)).toByte()
            raf.seek(0)
            raf.write(head)
        }

        override fun close() = stream.close()
    }

    private companion object {
        const val STREAMINFO_LENGTH_AT = 21
    }
}

private interface EncodedSink : AutoCloseable {
    fun onFormat(format: MediaFormat)
    fun onData(data: ByteBuffer, info: MediaCodec.BufferInfo)
    /** Dokončí soubor o [frames] vzorcích na kanál; chyba znamená neplatný výstup. */
    fun finish(frames: Long)
}

private fun encodeToFile(source: PcmSource, format: MediaFormat, out: File, openSink: () -> EncodedSink) {
    try {
        openSink().use { sink ->
            sink.finish(runCodec(source, format, sink))
        }
        // Po návratu se maže WAV, proto musí být výstup opravdu na disku.
        RandomAccessFile(out, "rw").use {
            if (it.length() == 0L) throw IOException(tr("Výstup je prázdný"))
            it.fd.sync()
        }
    } catch (e: Exception) {
        out.delete()
        throw e
    }
}

/** Vrací počet převedených vzorků na kanál. */
private fun runCodec(source: PcmSource, format: MediaFormat, sink: EncodedSink): Long {
    format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
    val codec = MediaCodec.createEncoderByType(format.getString(MediaFormat.KEY_MIME)!!)
    var frames = 0L
    try {
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        val info = MediaCodec.BufferInfo()
        val chunk = ShortArray(4096)
        var inputDone = false
        while (true) {
            // Kodek vrací po rámcích, na jeden vstup jich připadá víc. Čeká se, jen když není co odebrat ani dodat.
            var idle = true
            if (!inputDone) {
                val index = codec.dequeueInputBuffer(0)
                if (index >= 0) {
                    idle = false
                    val buffer = codec.getInputBuffer(index)!!
                    buffer.clear()
                    val n = source.read(chunk)
                    val ptsUs = frames * 1_000_000L / source.sampleRate
                    if (n <= 0) {
                        codec.queueInputBuffer(index, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        buffer.order(java.nio.ByteOrder.nativeOrder()).asShortBuffer().put(chunk, 0, n)
                        codec.queueInputBuffer(index, 0, n * 2, ptsUs, 0)
                        frames += n / source.channels
                    }
                }
            }
            val index = codec.dequeueOutputBuffer(info, if (idle) 10_000 else 0)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                sink.onFormat(codec.outputFormat)
            } else if (index >= 0) {
                if (info.size > 0) {
                    val data = codec.getOutputBuffer(index)!!
                    data.position(info.offset)
                    data.limit(info.offset + info.size)
                    sink.onData(data, info)
                }
                codec.releaseOutputBuffer(index, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        }
    } finally {
        runCatching { codec.stop() }
        codec.release()
    }
    return frames
}

/** Má soubor zvukovou stopu tak dlouhou, jak dlouhý byl hovor? Nahrávka začíná o chvilku později než hovor. */
fun isPlayable(audio: File, seconds: Int?): Boolean = audioSeconds(audio)?.let { it > 0 && (seconds == null || it >= seconds - 5) } ?: false

/** Délka zvukové stopy; null, když ji soubor nemá. */
fun audioSeconds(audio: File): Int? = runCatching {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(audio.path)
        val format = (0 until extractor.trackCount).map(extractor::getTrackFormat).first { it.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/") }
        (format.getLong(MediaFormat.KEY_DURATION) / 1_000_000).toInt()
    } finally {
        extractor.release()
    }
}.getOrNull()
