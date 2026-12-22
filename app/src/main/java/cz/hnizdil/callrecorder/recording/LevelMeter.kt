package cz.hnizdil.callrecorder.recording

import java.io.File
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Hlasitost (RMS v dBFS) za každou celou sekundu záznamu. */
class LevelMeter(/** Vzorků za sekundu ve všech kanálech dohromady. */ private val sampleRate: Int = 16_000) {
    private val levels = ArrayList<Int>()
    private var sumSquares = 0.0
    private var samplesInSecond = 0

    fun add(buf: ShortArray, count: Int) {
        for (i in 0 until count) {
            val s = buf[i].toDouble()
            sumSquares += s * s
            if (++samplesInSecond == sampleRate) {
                levels += toDbfs(sqrt(sumSquares / sampleRate))
                sumSquares = 0.0
                samplesInSecond = 0
            }
        }
    }

    /** Změří úrovně přímo z bajtů 16bit PCM (little-endian) bez mezilehlého ShortArray. */
    fun addPcmBytes(bytes: ByteArray, length: Int = bytes.size) {
        val samples = length / 2
        for (i in 0 until samples) {
            val v = (bytes[2 * i].toInt() and 0xFF) or (bytes[2 * i + 1].toInt() shl 8)
            val s = v.toDouble()
            sumSquares += s * s
            if (++samplesInSecond == sampleRate) {
                levels += toDbfs(sqrt(sumSquares / sampleRate))
                sumSquares = 0.0
                samplesInSecond = 0
            }
        }
    }

    fun levels(): List<Int> = levels.toList()

    companion object {
        const val FLOOR_DBFS = -90

        private fun toDbfs(rms: Double): Int =
            if (rms <= 0.0) FLOOR_DBFS else max(FLOOR_DBFS, (20 * log10(rms / 32768.0)).roundToInt())

        /** Změří úrovně z hotového WAV (16 bit), formát čte z hlavičky. */
        fun measureWav(file: File): List<Int> {
            if (file.length() < WavWriter.HEADER_SIZE) return emptyList()
            return WavSource(file).use { source ->
                val meter = LevelMeter(source.sampleRate * source.channels)
                val buf = ShortArray(4096)
                while (true) {
                    val n = source.read(buf)
                    if (n <= 0) break
                    meter.add(buf, n)
                }
                meter.levels()
            }
        }
    }
}

fun List<Int>.toLevelsCsv(): String = joinToString(",")

/** Poškozenou stopu vynecháme celou, aby se neposunuly časy zbývajících sekund. */
fun String.parseLevelsCsv(): List<Int> {
    if (isBlank()) return emptyList()
    return split(',').map { it.trim().toIntOrNull() ?: return emptyList() }
}
