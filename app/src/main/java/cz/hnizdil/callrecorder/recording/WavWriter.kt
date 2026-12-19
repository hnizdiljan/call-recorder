package cz.hnizdil.callrecorder.recording

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile

/**
 * Průběžný zápis 16bit PCM (více kanálů prokládaně) do WAV. Hlavička se zapíše hned při otevření
 * (s nulovými velikostmi), takže soubor po pádu jde opravit přes [repairHeader].
 */
class WavWriter(file: File, private val sampleRate: Int = 16_000, private val channels: Int = 1) : Closeable {
    private val raf = RandomAccessFile(file, "rw").apply { setLength(0) }
    private var bytes = ByteArray(0)
    private var dataSize = 0L
    private var closed = false

    init {
        raf.write(header(sampleRate, channels, 0))
    }

    fun write(buf: ShortArray, count: Int) {
        val len = count * 2
        if (bytes.size < len) bytes = ByteArray(len)
        for (i in 0 until count) {
            val s = buf[i].toInt()
            bytes[2 * i] = s.toByte()
            bytes[2 * i + 1] = (s shr 8).toByte()
        }
        raf.write(bytes, 0, len)
        dataSize += len
    }

    override fun close() {
        if (closed) return
        closed = true
        writeSizes(raf, dataSize)
        raf.close()
    }

    companion object {
        const val HEADER_SIZE = 44

        /** Doplní velikosti do hlavičky podle délky souboru. Vrací true, když soubor obsahuje aspoň jeden vzorek. */
        fun repairHeader(file: File): Boolean {
            if (!file.exists() || file.length() < HEADER_SIZE) return false
            RandomAccessFile(file, "rw").use { raf ->
                var data = raf.length() - HEADER_SIZE
                if (data % 2 != 0L) {
                    data -= 1
                    raf.setLength(HEADER_SIZE + data)
                }
                writeSizes(raf, data)
                return data >= 2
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
