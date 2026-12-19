package cz.hnizdil.callrecorder.recording

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FlacEncoderTest {
    private val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir

    @Test fun monoIsLossless() = assertLossless(1)
    @Test fun stereoIsLossless() = assertLossless(2)

    private fun assertLossless(channels: Int) {
        val random = Random(1)
        // Délka schválně není násobkem bloku kodeku, ať se ověří i konec souboru.
        val samples = ShortArray(20_003 * channels) { (900 * sin(2 * PI * 440 * (it / channels) / 16_000) + random.nextInt(40)).toInt().toShort() }
        val wav = File(dir, "f$channels.wav")
        val out = File(dir, "f$channels.flac")
        try {
            WavWriter(wav, 16_000, channels).use { it.write(samples, samples.size) }
            WavSource(wav).use { FlacEncoder().encode(it, out) }
            assertTrue("menší než WAV", out.length() < wav.length())
            val extractor = MediaExtractor().apply { setDataSource(out.path) }
            assertEquals(20_003 * 1_000_000L / 16_000, extractor.getTrackFormat(0).getLong(MediaFormat.KEY_DURATION))
            extractor.release()
            assertArrayEquals(samples, decode(out, channels))
        } finally {
            wav.delete(); out.delete()
        }
    }

    private fun decode(file: File, channels: Int): ShortArray {
        val extractor = MediaExtractor().apply { setDataSource(file.path); selectTrack(0) }
        val format = extractor.getTrackFormat(0)
        assertEquals(16_000, format.getInteger(MediaFormat.KEY_SAMPLE_RATE))
        assertEquals(channels, format.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
        val pcm = ByteArrayOutputStream()
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        val buffer = ByteBuffer.allocate(1 shl 20)
        if (mime == MediaFormat.MIMETYPE_AUDIO_RAW) { // extraktor FLAC dekóduje sám
            while (true) {
                buffer.clear()
                val n = extractor.readSampleData(buffer, 0)
                if (n < 0) break
                pcm.write(buffer.array(), 0, n)
                extractor.advance()
            }
        } else {
            val codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0); codec.start()
            val info = MediaCodec.BufferInfo()
            var done = false
            while (true) {
                if (!done) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val n = extractor.readSampleData(codec.getInputBuffer(i)!!, 0)
                        done = n < 0
                        codec.queueInputBuffer(i, 0, maxOf(n, 0), extractor.sampleTime.coerceAtLeast(0), if (done) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                        extractor.advance()
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                if (o >= 0) {
                    val bytes = ByteArray(info.size)
                    codec.getOutputBuffer(o)!!.apply { position(info.offset) }.get(bytes)
                    pcm.write(bytes)
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
            codec.stop(); codec.release()
        }
        extractor.release()
        val shorts = ByteBuffer.wrap(pcm.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return ShortArray(shorts.remaining()).also { shorts.get(it) }
    }
}
