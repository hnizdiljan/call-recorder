package cz.hnizdil.callrecorder.direct

import cz.hnizdil.callrecorder.recording.AudioCapture
import cz.hnizdil.callrecorder.recording.CaptureException
import cz.hnizdil.callrecorder.recording.CaptureResult
import cz.hnizdil.callrecorder.recording.WavSource
import cz.hnizdil.callrecorder.settings.MicMode
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout

class DirectAudioTest {
    @get:Rule val tmp = TemporaryFolder()
    @get:Rule val timeout: Timeout = Timeout.seconds(20)
    private val key = ByteArray(32) { it.toByte() }
    private val server = ServerSocket(0, 4, InetAddress.getLoopbackAddress())
    private val endpoint = DirectEndpoint(server.localPort, key)
    private val commands = mutableListOf<DirectProtocol.Command?>()
    /** Uvolní se, když pomocník odešle všechen zvuk; na vytíženém počítači to chvíli trvá. */
    private val sent = Semaphore(0)

    @After fun close() = server.close()

    /** Pomocník, který po přijetí příkazu pošle [seconds] zvuku o daných hlasitostech a pak počká nebo skončí. */
    private fun helper(mine: Int = 5_000, other: Int = 5_000, seconds: Int = 2, dies: Boolean = false, refuses: Boolean = false, with: ByteArray = key) = thread {
        runCatching {
            server.accept().use { socket ->
                val out = DataOutputStream(socket.getOutputStream().buffered()); val input = DataInputStream(socket.getInputStream())
                val command = DirectProtocol.receive(input, out, with)
                synchronized(commands) { commands += command }
                if (command == null) return@use
                if (refuses) return@use DirectProtocol.refuse(out, "nejde")
                DirectProtocol.accept(out)
                repeat(seconds * DirectProtocol.SAMPLE_RATE) { i ->
                    for (v in listOf(mine, other)) { val s = if (i % 2 == 0) v else -v; out.writeByte(s); out.writeByte(s shr 8) }
                }
                out.flush()
                sent.release()
                if (!dies) input.read()
            }
        }
    }

    @Test
    fun directOnlyKeepsAOneSidedCallAndFailsWhenHelperIsMissing() {
        val file = File(tmp.root, "only.wav")
        val audio = DirectOnlyCapture(DirectCapture(hasMicrophoneBackup = false) { endpoint })
        helper(mine = 0, other = 4500)
        assertEquals(MicMode.DIRECT, audio.start(file))
        assertTrue(sent.tryAcquire(10, TimeUnit.SECONDS))
        Thread.sleep(700)
        assertTrue(audio.stop().direct)
        WavSource(file).use { wav ->
            val samples = ShortArray(4)
            wav.read(samples)
            assertEquals(listOf(0, 4500, 0, -4500), samples.map { it.toInt() })
        }
        assertThrows(CaptureException::class.java) { DirectOnlyCapture(DirectCapture { null }).start(file) }
    }

    @Test
    fun interruptedDirectOnlyCallKeepsTheReadablePartWithAWarning() {
        val file = File(tmp.root, "partial.wav")
        val audio = DirectOnlyCapture(DirectCapture(hasMicrophoneBackup = false) { endpoint })
        val sender = helper(dies = true)
        audio.start(file)
        sender.join()
        assertTrue(sent.tryAcquire(10, TimeUnit.SECONDS))
        Thread.sleep(700)
        val result = audio.stop()
        assertNotNull(result.error)
        assertTrue(result.direct)
        assertEquals(2, result.levels.size)
        WavSource(file).use { assertEquals(2, it.channels) }
    }

    private fun record(): DirectRecording? {
        val file = File(tmp.root, "a.direct")
        val capture = DirectCapture { endpoint }
        assertTrue(capture.start(file))
        assertTrue(sent.tryAcquire(10, TimeUnit.SECONDS))
        Thread.sleep(700)
        return capture.stop()
    }

    @Test
    fun bothSidesAreStoredInTheirChannels() {
        helper(mine = 8_000, other = 2_000)
        val recording = record()!!
        assertEquals(2, recording.levels.size)
        WavSource(recording.file).use { wav ->
            assertEquals(2, wav.channels)
            val buf = ShortArray(4); wav.read(buf)
            assertEquals(listOf(8_000, 2_000, -8_000, -2_000), buf.map { it.toInt() })
        }
    }

    @Test
    fun silentSideOrInterruptionIsNotUsable() {
        helper(other = 20); assertNull(record())
        helper(dies = true); assertNull(record())
        assertFalse(File(tmp.root, "a.direct").exists())
    }

    @Test
    fun strangerGetsNothing() {
        helper(with = ByteArray(32))
        assertThrows(IOException::class.java) { DirectLink.open(endpoint, DirectProtocol.Command.PING) }
        helper(refuses = true)
        assertFalse(DirectCapture { endpoint }.start(File(tmp.root, "x")))
        assertFalse("pomocník není nastavený", DirectCapture { null }.start(File(tmp.root, "x")))
        server.close()
        assertFalse("pomocník neběží", DirectCapture { endpoint }.start(File(tmp.root, "x")))
    }

    @Test
    fun commandIsDelivered() {
        helper(seconds = 0)
        DirectLink.open(endpoint, DirectProtocol.Command.PING).close()
        Thread.sleep(100)
        assertEquals(listOf<DirectProtocol.Command?>(DirectProtocol.Command.PING), synchronized(commands) { commands.toList() })
    }

    private class Microphone(val fails: Boolean = false) : AudioCapture {
        override fun start(wav: File): MicMode { if (fails) throw CaptureException("x"); wav.writeText("mikrofon"); return MicMode.STEREO }
        override fun stop() = CaptureResult(listOf(-40), micDetail = "vstup bottom")
    }

    private class Direct(val starts: Boolean = true, val usable: Boolean = true) : DirectAudio {
        lateinit var file: File
        override fun start(file: File): Boolean { if (starts) file.writeText("přímý"); this.file = file; return starts }
        override fun stop() = if (starts && usable) DirectRecording(file, listOf(-20)) else null
    }

    private var missing = 0

    private fun safe(microphone: Microphone, direct: Direct) = SafeCapture(microphone, direct, { File(it.path + ".direct") }, { missing++ })

    @Test
    fun directRecordingReplacesMicrophone() {
        val wav = File(tmp.root, "c.wav"); val capture = safe(Microphone(), Direct())
        assertEquals(MicMode.DIRECT, capture.start(wav))
        val result = capture.stop()
        assertTrue(result.direct); assertEquals(listOf(-20), result.levels)
        assertEquals("přímý", wav.readText())
        assertEquals(listOf("c.wav"), tmp.root.list()!!.toList())
    }

    @Test
    fun microphoneStaysWhenDirectFails() {
        for (direct in listOf(Direct(starts = false), Direct(usable = false))) {
            val wav = File(tmp.root, "c.wav"); val capture = safe(Microphone(), direct)
            capture.start(wav)
            val result = capture.stop()
            assertFalse(result.direct); assertEquals("vstup bottom", result.micDetail)
            assertEquals("mikrofon", wav.readText())
            assertEquals(listOf("c.wav"), tmp.root.list()!!.toList())
        }
        assertEquals("ohlásí se jen pomocník, který vůbec neběží", 1, missing)
    }

    @Test
    fun directRecordingSavesCallWithoutMicrophone() {
        val wav = File(tmp.root, "c.wav"); val capture = safe(Microphone(fails = true), Direct())
        assertEquals(MicMode.DIRECT, capture.start(wav))
        assertNotNull(capture.stop()); assertEquals("přímý", wav.readText())
        assertThrows(CaptureException::class.java) { safe(Microphone(fails = true), Direct(starts = false)).start(wav) }
    }

    @Test
    fun lateAndUnevenSidesStayAligned() {
        val rate = 1_000
        val aligner = SideAligner(rate)
        val out = ShortArray(20_000)
        val all = mutableListOf<Pair<Int, Int>>()
        for (tick in 1..50) {
            val now = tick * 100
            // Moje strana hraje od začátku, druhá až od 2. sekundy; hodnota vzorku je jeho čas.
            aligner.add(0, ShortArray(100) { (now - 100 + it).toShort() }, 100, now.toLong())
            if (now > 2_000) aligner.add(1, ShortArray(100) { (now - 100 + it).toShort() }, 100, now.toLong())
            val n = aligner.take(now.toLong(), out)
            for (f in 0 until n) all += out[2 * f].toInt() to out[2 * f + 1].toInt()
        }
        assertEquals("zpoždění 0,3 s", 4_700, all.size)
        assertTrue(all.withIndex().all { (i, v) -> v.first == i })
        assertTrue("před ozváním ticho", all.take(2_000).all { it.second == 0 })
        assertTrue("pak obě strany ve stejném čase", all.drop(2_000).all { it.first == it.second })
    }
}
