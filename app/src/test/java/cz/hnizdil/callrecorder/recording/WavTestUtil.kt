package cz.hnizdil.callrecorder.recording

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

fun sine(samples: Int, amplitude: Int = 32767, sampleRate: Int = 16_000, freq: Double = 440.0) =
    ShortArray(samples) { (amplitude * sin(2 * PI * freq * it / sampleRate)).toInt().toShort() }

fun File.leInt(offset: Int): Int =
    ByteBuffer.wrap(readBytes(), offset, 4).order(ByteOrder.LITTLE_ENDIAN).int

/** WAV, jaký zůstane po pádu: hlavička s nulovými velikostmi a za ní data. */
fun File.writeCrashedWav(dataBytes: Int, sampleRate: Int = 16_000): File {
    WavWriter(this, sampleRate).close()            // platná hlavička bez dat
    val bytes = readBytes()
    for (i in 4..7) bytes[i] = 0
    for (i in 40..43) bytes[i] = 0
    writeBytes(bytes + ByteArray(dataBytes) { (it % 7).toByte() })
    return this
}
