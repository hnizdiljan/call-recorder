package cz.hnizdil.callrecorder.recording

import cz.hnizdil.callrecorder.i18n.tr
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive

/** Postupně čtený 16bitový zvuk; u více kanálů jsou vzorky prokládané. */
interface PcmSource : Closeable {
    val sampleRate: Int
    val channels: Int

    /** Naplní [buf] od začátku a vrátí počet vzorků (násobek [channels]); 0 = konec. */
    fun read(buf: ShortArray): Int
}

/** Čtení skončí, jakmile systém úlohu [job] zastaví; kodek by jinak běžel dál vedle nového pokusu. */
fun PcmSource.whileActive(job: Job): PcmSource = object : PcmSource by this {
    override fun read(buf: ShortArray): Int {
        job.ensureActive()
        return this@whileActive.read(buf)
    }
}

/** Zvuk z WAV souboru, který vytvořil [WavWriter]. */
class WavSource(file: File) : PcmSource {
    private val input: InputStream = file.inputStream().buffered(BUFFER_SIZE)
    override val sampleRate: Int
    override val channels: Int
    private var bytes = ByteArray(0)

    init {
        val header = ByteArray(WavWriter.HEADER_SIZE)
        if (input.readNBytes(header, 0, header.size) < header.size) {
            input.close()
            throw IOException(tr("Neplatný WAV"))
        }
        fun u8(i: Int) = header[i].toInt() and 0xff
        channels = u8(22) or (u8(23) shl 8)
        sampleRate = u8(24) or (u8(25) shl 8) or (u8(26) shl 16) or (u8(27) shl 24)
        if (channels !in 1..2 || sampleRate <= 0) {
            input.close()
            throw IOException(tr("Neplatný WAV"))
        }
    }

    override fun read(buf: ShortArray): Int {
        val wanted = (buf.size - buf.size % channels) * 2
        if (bytes.size < wanted) bytes = ByteArray(wanted)
        val n = input.readNBytes(bytes, 0, wanted)
        val samples = n / 2 / channels * channels
        for (i in 0 until samples) {
            buf[i] = ((bytes[2 * i].toInt() and 0xff) or (bytes[2 * i + 1].toInt() shl 8)).toShort()
        }
        return samples
    }

    override fun close() = input.close()

    companion object {
        const val BUFFER_SIZE = 64 * 1024
    }
}

/** Více kanálů smíchá průměrem do jednoho. */
class MonoSource(private val source: PcmSource) : PcmSource {
    override val sampleRate get() = source.sampleRate
    override val channels get() = 1
    private var raw = ShortArray(0)

    override fun read(buf: ShortArray): Int {
        val ch = source.channels
        if (ch == 1) return source.read(buf)
        if (raw.size != buf.size * ch) raw = ShortArray(buf.size * ch)
        val frames = source.read(raw) / ch
        for (f in 0 until frames) {
            var sum = 0
            for (c in 0 until ch) sum += raw[f * ch + c]
            buf[f] = (sum / ch).toShort()
        }
        return frames
    }

    override fun close() = source.close()
}
