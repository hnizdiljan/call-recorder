package cz.hnizdil.callrecorder.recording

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.Random
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Převod se nesmí zasekávat čekáním na kodek: vydává výstup po rámcích, a když se jich neodebírá dost, naplní se
 * vstupy a každé čtení čeká. Dvouhodinový hovor by pak nestihl desetiminutový limit úlohy na pozadí.
 */
@RunWith(AndroidJUnit4::class)
class EncoderTimeTest {
    private class Noise(override val sampleRate: Int, seconds: Int) : PcmSource {
        private val random = Random(1)
        private var left = sampleRate * seconds
        override val channels = 1
        override fun read(buf: ShortArray): Int {
            val n = minOf(buf.size, left)
            for (i in 0 until n) buf[i] = (random.nextInt(8_000) - 4_000).toShort()
            left -= n
            return n
        }
        override fun close() = Unit
    }

    @Test
    fun longRecordingIsEncodedWithoutStalls() {
        val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        for ((name, encoder) in listOf("aac" to AacEncoder(), "flac" to FlacEncoder())) {
            val out = File(dir, "time.$name")
            val started = System.nanoTime()
            encoder.encode(Noise(16_000, SECONDS), out)
            val ms = (System.nanoTime() - started) / 1_000_000
            Log.i("ENCTIME", "$name ${SECONDS / 60} min: $ms ms, ${out.length()} B")
            out.delete()
            assertTrue("$name: $ms ms", ms < SECONDS * 1_000 / 12)
        }
    }

    private companion object {
        const val SECONDS = 180
    }
}
