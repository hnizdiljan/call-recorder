package cz.hnizdil.callrecorder.recording

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile

/**
 * Průběžný zápis 16bit PCM (více kanálů prokládaně) do WAV s 64KB vyrovnávací pamětí a časovým spláchnutím
 * nejvýš po [flushIntervalMs] ms, aby vlákno s nejvyšší prioritou zvuku zbytečně nevolalo systémový zápis
 * po každém bloku a zároveň se při pádu uprostřed hovoru ztratil nejvýš zlomek sekundy.
 * Hlavička se zapíše hned při otevření (s nulovými velikostmi), takže soubor po pádu jde opravit přes [repairHeader].
 */
open class WavWriter(
    file: File,
    private val sampleRate: Int = 16_000,
    private val channels: Int = 1,
    private val flushIntervalMs: Long = FLUSH_INTERVAL_MS,
    private val nanoClock: () -> Long = System::nanoTime,
) : Closeable {
    private val raf = RandomAccessFile(file, "rw").apply { setLength(0) }
    private val buffer = ByteArray(BUFFER_SIZE)
    private var buffered = 0
    private var dataSize = 0L
    private var lastFlushNs = nanoClock()
    private val flushIntervalNs = flushIntervalMs * 1_000_000L
    private var closed = false

    init {
        raf.write(header(sampleRate, channels, 0))
    }

    open fun write(buf: ShortArray, count: Int) {
        var i = 0
        while (i < count) {
            val spaceShorts = (buffer.size - buffered) / 2
            if (spaceShorts == 0) {
                flush()
                continue
            }
            val n = minOf(count - i, spaceShorts)
            var pos = buffered
            for (k in 0 until n) {
                val s = buf[i + k].toInt()
                buffer[pos++] = s.toByte()
                buffer[pos++] = (s shr 8).toByte()
            }
            buffered = pos
            i += n
        }
        dataSize += count * 2L
        maybeFlush()
    }

    /** Zapíše už připravené bajty 16bit PCM (little-endian) bez převodu přes ShortArray. */
    open fun writePcmBytes(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset) {
        if (length <= 0) return
        if (length >= buffer.size) {
            flush()
            raf.write(bytes, offset, length)
            lastFlushNs = nanoClock()
        } else {
            var pos = offset
            var left = length
            while (left > 0) {
                val space = buffer.size - buffered
                if (space == 0) {
                    flush()
                    continue
                }
                val n = minOf(left, space)
                System.arraycopy(bytes, pos, buffer, buffered, n)
                buffered += n
                pos += n
                left -= n
            }
            maybeFlush()
        }
        dataSize += length
    }

    private fun maybeFlush() {
        if (buffered == buffer.size || (buffered > 0 && nanoClock() - lastFlushNs >= flushIntervalNs)) {
            flush()
        }
    }

    open fun flush() {
        if (buffered == 0) return
        raf.write(buffer, 0, buffered)
        buffered = 0
        lastFlushNs = nanoClock()
    }

    override fun close() {
        if (closed) return
        closed = true
        var failure: Throwable? = null
        try {
            flush()
            writeSizes(raf, dataSize)
        } catch (t: Throwable) {
            failure = t
        } finally {
            try {
                raf.close()
            } catch (t: Throwable) {
                if (failure == null) failure = t else failure.addSuppressed(t)
            }
        }
        failure?.let { throw it }
    }

    companion object {
        const val HEADER_SIZE = 44
        const val BUFFER_SIZE = 64 * 1024
        const val FLUSH_INTERVAL_MS = 250L

        /** Doplní velikosti do hlavičky podle délky souboru a zarovná data na celý rámec (blockAlign). Vrací true, když obsahuje aspoň jeden rámec. */
        fun repairHeader(file: File): Boolean {
            if (!file.exists() || file.length() < HEADER_SIZE) return false
            RandomAccessFile(file, "rw").use { raf ->
                val head = ByteArray(HEADER_SIZE)
                raf.readFully(head)
                val channels = (head[22].toInt() and 0xff) or ((head[23].toInt() and 0xff) shl 8)
                val headerAlign = (head[32].toInt() and 0xff) or ((head[33].toInt() and 0xff) shl 8)
                val blockAlign = when {
                    headerAlign in 2..8 && headerAlign % 2 == 0 -> headerAlign.toLong()
                    channels in 1..2 -> (channels * 2).toLong()
                    else -> 2L
                }
                var data = raf.length() - HEADER_SIZE
                val rem = data % blockAlign
                if (rem != 0L) {
                    data -= rem
                    raf.setLength(HEADER_SIZE + data)
                }
                writeSizes(raf, data)
                return data >= blockAlign
            }
        }

        private fun writeSizes(raf: RandomAccessFile, dataSize: Long) {
            raf.seek(4); raf.write(le32((36 + dataSize).toInt()))
            raf.seek(40); raf.write(le32(dataSize.toInt()))
        }

        private fun header(sampleRate: Int, channels: Int, dataSize: Int): ByteArray {
            val byteRate = sampleRate * channels * 2
            return "RIFF".toByteArray(Charsets.US_ASCII) + le32(36 + dataSize) +
                "WAVEfmt ".toByteArray(Charsets.US_ASCII) + le32(16) + le16(1) + le16(channels) +
                le32(sampleRate) + le32(byteRate) + le16(channels * 2) + le16(16) +
                "data".toByteArray(Charsets.US_ASCII) + le32(dataSize)
        }

        private fun le32(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
        private fun le16(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte())
    }
}
