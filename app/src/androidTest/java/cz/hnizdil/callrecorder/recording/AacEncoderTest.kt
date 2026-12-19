package cz.hnizdil.callrecorder.recording

import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AacEncoderTest {
    @Test
    fun encodesOneSecondSine() {
        val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val wav = File(dir, "sine.wav")
        val out = File(dir, "sine.m4a")
        val samples = ShortArray(16_000) { (12_000 * sin(2 * PI * 440 * it / 16_000)).toInt().toShort() }
        WavWriter(wav).use { it.write(samples, samples.size) }

        WavSource(wav).use { AacEncoder().encode(it, out) }

        val extractor = MediaExtractor().apply { setDataSource(out.path) }
        try {
            assertEquals(1, extractor.trackCount)
            val format = extractor.getTrackFormat(0)
            assertEquals("audio/mp4a-latm", format.getString(MediaFormat.KEY_MIME))
            assertEquals(16_000, format.getInteger(MediaFormat.KEY_SAMPLE_RATE))
            assertEquals(1, format.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
            val durationUs = format.getLong(MediaFormat.KEY_DURATION)
            // AAC přidává ~2 rámce priming delay + doplnění posledního rámce (1024 vzorků = 64 ms při 16 kHz).
            assertTrue("duration=$durationUs", durationUs in 900_000L..1_300_000L)
        } finally {
            extractor.release()
        }
    }
}
