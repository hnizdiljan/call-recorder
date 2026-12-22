package cz.hnizdil.callrecorder.recording

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Hlasitost každého mikrofonu po 100 ms. Pozná se z ní, kdo z mluvčích drží telefon, i když
 * už je původní zvuk smazaný. Hodina se dvěma mikrofony zabere asi 72 kB.
 */
class ChannelLevels private constructor(val channels: Int, private val data: ByteArray) {

    /** Průměrná hlasitost kanálu v úsecích [ranges] (ms); null, když v nich žádný zvuk není. */
    fun meanDb(channel: Int, ranges: List<LongRange>): Double? {
        val blocks = data.size / channels
        var sum = 0.0
        var count = 0
        for (range in ranges) {
            val from = (range.first / BLOCK_MS).coerceIn(0, blocks.toLong()).toInt()
            val to = ((range.last + BLOCK_MS - 1) / BLOCK_MS).coerceIn(0, blocks.toLong()).toInt()
            for (b in from until to) sum += dbToPower(data[b * channels + channel].toInt())
            count += maxOf(0, to - from)
        }
        return if (count == 0) null else SpeechAnalysis.db(sum / count)
    }

    /** Kolik 100ms úseků v [range] (ms) je hlasitějších než [db]. */
    fun countAbove(channel: Int, range: LongRange, db: Double): Int {
        val blocks = data.size / channels
        val from = (range.first / BLOCK_MS).coerceIn(0, blocks.toLong()).toInt()
        // Služba může u krátkého slova vrátit nulovou délku.
        val to = ((range.last + BLOCK_MS - 1) / BLOCK_MS).coerceIn(0, blocks.toLong()).toInt().coerceIn(minOf(from + 1, blocks), blocks)
        return (from until to).count { data[it * channels + channel] > db }
    }

    /** Průměr decibelů v [range] (ms); tišší místa než [db] se počítají jako [db], ať je nestrhne ticho. */
    fun meanAbove(channel: Int, range: LongRange, db: Double): Double {
        val blocks = data.size / channels
        val from = (range.first / BLOCK_MS).coerceIn(0, blocks.toLong()).toInt()
        val to = ((range.last + BLOCK_MS - 1) / BLOCK_MS).coerceIn(from.toLong(), blocks.toLong()).toInt()
        return if (to == from) db else (from until to).sumOf { maxOf(data[it * channels + channel].toDouble(), db) } / (to - from)
    }

    /** Úseky (ms), kdy je kanál hlasitější než [db]; mezery do [gapMs] se spojí, jsou to pauzy mezi slovy. */
    fun rangesAbove(channel: Int, db: Double, gapMs: Long = 600): List<LongRange> {
        val out = mutableListOf<LongRange>()
        var start = -1L
        var end = -1L
        for (b in 0 until data.size / channels) {
            if (data[b * channels + channel] <= db) continue
            val at = b.toLong() * BLOCK_MS
            if (start >= 0 && at - end <= gapMs) { end = at + BLOCK_MS; continue }
            if (start >= 0) out += start..end
            start = at
            end = at + BLOCK_MS
        }
        if (start >= 0) out += start..end
        return out
    }

    /** Nejhlasitější místo každých [blocks] úseků po [BLOCK_MS]. */
    fun loudest(channel: Int, blocks: Int): List<Int> =
        (0 until data.size / channels step blocks).map { from ->
            (from until minOf(from + blocks, data.size / channels)).maxOf { data[it * channels + channel].toInt() }
        }

    /** Hlasitost, pod kterou je podíl [share] všech úseků; 0,95 tak odpovídá hlasité řeči. */
    fun percentileDb(channel: Int, share: Double): Double {
        val blocks = data.size / channels
        if (blocks == 0) return SpeechAnalysis.db(0.0)
        val counts = IntArray(129)
        var hasPositive = false
        for (b in 0 until blocks) {
            val db = data[b * channels + channel].toInt()
            if (db <= 0) counts[db + 128]++ else hasPositive = true
        }
        val target = ((blocks - 1) * share).toInt()
        if (hasPositive) {
            return ByteArray(blocks) { data[it * channels + channel] }.apply { sort() }[target].toDouble()
        }
        var seen = 0
        for (bin in counts.indices) {
            seen += counts[bin]
            if (seen > target) return (bin - 128).toDouble()
        }
        return 0.0
    }

    fun write(file: File) = file.writeBytes(byteArrayOf(channels.toByte()) + data)

    companion object {
        const val BLOCK_MS = 100
        private val POWER_LUT = DoubleArray(129) { i -> 10.0.pow((i - 128) / 10.0) }

        private fun dbToPower(db: Int): Double =
            if (db in -128..0) POWER_LUT[db + 128] else 10.0.pow(db / 10.0)

        /** Odvodí 100ms hladiny ze 50ms bloků výkonu bez dalšího čtení WAV. */
        internal fun fromBlockPowers(analysis: WavBlockPowers): ChannelLevels {
            val channels = analysis.channels
            val pairs = analysis.fullBlocks / 2
            val out = ByteArray(pairs * channels)
            for (b in 0 until pairs) {
                val i = b * 2
                for (c in 0 until channels) {
                    val avg = (analysis.powers[c][i].toDouble() + analysis.powers[c][i + 1].toDouble()) * 0.5
                    out[b * channels + c] = SpeechAnalysis.db(avg).roundToInt().coerceIn(-128, 0).toByte()
                }
            }
            return ChannelLevels(channels, out)
        }

        fun measure(wav: File): ChannelLevels = WavSource(wav).use { source ->
            val channels = source.channels
            val block = source.sampleRate * BLOCK_MS / 1000
            val filters = Array(channels) { SpeechAnalysis.HighPass(source.sampleRate) }
            val sums = DoubleArray(channels)
            val out = ByteArrayOutputStream()
            var inBlock = 0
            val buf = ShortArray(4096)
            while (true) {
                val n = source.read(buf)
                if (n <= 0) break
                for (f in 0 until n / channels) {
                    for (c in 0 until channels) {
                        val v = filters[c].next(buf[channels * f + c] / 32768.0)
                        sums[c] += v * v
                    }
                    if (++inBlock == block) {
                        for (c in 0 until channels) {
                            out.write(SpeechAnalysis.db(sums[c] / block).roundToInt().coerceIn(-128, 0))
                            sums[c] = 0.0
                        }
                        inBlock = 0
                    }
                }
            }
            ChannelLevels(channels, out.toByteArray())
        }

        /** null, když soubor chybí nebo je poškozený. */
        fun read(file: File): ChannelLevels? {
            val bytes = try { file.readBytes() } catch (e: IOException) { return null }
            val channels = bytes.firstOrNull()?.toInt() ?: return null
            if (channels !in 1..2 || (bytes.size - 1) % channels != 0) return null
            return ChannelLevels(channels, bytes.copyOfRange(1, bytes.size))
        }
    }
}
