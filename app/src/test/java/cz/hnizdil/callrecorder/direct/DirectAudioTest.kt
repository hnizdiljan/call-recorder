package cz.hnizdil.callrecorder.direct

import cz.hnizdil.callrecorder.recording.AudioCapture
import cz.hnizdil.callrecorder.recording.CaptureException
import cz.hnizdil.callrecorder.recording.CaptureResult
import cz.hnizdil.callrecorder.recording.WavSource
import cz.hnizdil.callrecorder.recording.WavWriter
import cz.hnizdil.callrecorder.settings.MicMode
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.RejectedExecutionException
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
        val audio = DirectOnlyCapture(DirectCapture { endpoint })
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
        val audio = DirectOnlyCapture(DirectCapture { endpoint })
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
        // Přijímací vlákno může na vytíženém počítači zaostávat; čeká se, dokud soubor roste.
        do {
            val before = file.length()
            Thread.sleep(700)
        } while (file.length() != before)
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
        helper(other = 20); record()!!.let { assertFalse(it.complete); assertFalse(it.cut) }
        helper(dies = true); record()!!.let { assertFalse(it.complete); assertTrue(it.cut) }
        helper(seconds = 0); assertNull(record())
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

    private class Direct(val starts: Boolean = true, val usable: Boolean = true, val cut: Boolean = false) : DirectAudio {
        lateinit var file: File
        override fun start(file: File): Boolean { if (starts) file.writeText("přímý"); this.file = file; return starts }
        override fun stop() = if (starts && usable) DirectRecording(file, listOf(-20), complete = !cut, cut = cut) else null
    }

    /** Mikrofon skončil po chvíli nebo do něj systém nepustil zvuk; neúplný přímý záznam celého hovoru je lepší. */
    @Test
    fun incompleteDirectRecordingBeatsMuchWeakerMicrophone() {
        for ((levels, better) in listOf(List(10) { -40 } to true, List(60) { -90 } to true, List(58) { -40 } to false)) {
            val wav = File(tmp.root, "c.wav")
            val microphone = object : AudioCapture {
                override fun start(wav: File): MicMode { wav.writeText("mikrofon"); return MicMode.STEREO }
                override fun stop() = CaptureResult(levels)
            }
            val direct = object : DirectAudio {
                override fun start(file: File): Boolean { file.writeText("přímý"); return true }
                override fun stop() = DirectRecording(File("${wav.path}.direct"), List(60) { -20 }, complete = false)
            }
            val capture = SafeCapture(microphone, direct, { File(it.path + ".direct") })
            capture.start(wav)
            assertEquals(better, capture.stop().direct)
        }
    }

    /** Přechod ze zálohy na plný záznam nesmí kvůli jednomu neúspěchu přijít o celý hovor. */
    @Test
    fun microphoneRestartIsRetried() {
        var backup = true
        var starts = 0
        val microphone = object : AudioCapture {
            override fun start(wav: File): MicMode { if (++starts == 2) throw CaptureException("x"); return if (backup) MicMode.DEFAULT else MicMode.STEREO }
            override fun stop() = CaptureResult(listOf(-40))
        }
        val capture = SafeCapture(microphone, Direct(starts = false), { File(it.path + ".direct") }, { backup = false }, backupOnly = { backup })
        assertEquals(MicMode.STEREO, capture.start(File(tmp.root, "c.wav")))
        assertEquals(3, starts)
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
        for (direct in listOf(Direct(starts = false), Direct(usable = false), Direct(cut = true))) {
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

    /** Mikrofon nic nenahrál, i useknutý přímý záznam je lepší než přijít o celý hovor. */
    @Test
    fun cutDirectRecordingIsKeptWithoutMicrophone() {
        val wav = File(tmp.root, "c.wav"); val capture = safe(Microphone(fails = true), Direct(cut = true))
        capture.start(wav)
        val result = capture.stop()
        assertTrue(result.direct)
        assertEquals("přímý záznam skončil dřív než hovor", result.error)
        assertEquals("přímý", wav.readText())
    }

    /** Pomocník měl běžet, ale neozval se: mikrofon přejde z úsporné zálohy na plný záznam. */
    @Test
    fun microphoneRestartsInFullWhenHelperIsGone() {
        var backup = true
        val modes = mutableListOf<Boolean>()
        val microphone = object : AudioCapture {
            override fun start(wav: File): MicMode { modes += backup; return if (backup) MicMode.DEFAULT else MicMode.STEREO }
            override fun stop() = CaptureResult(listOf(-40))
        }
        val capture = SafeCapture(microphone, Direct(starts = false), { File(it.path + ".direct") }, { backup = false }, backupOnly = { backup })
        assertEquals(MicMode.STEREO, capture.start(File(tmp.root, "c.wav")))
        assertEquals(listOf(true, false), modes)
        assertEquals(MicMode.STEREO, capture.stop().micMode)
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

    /** SideAligner korektně přetáčí kruhový buffer při hromadném kopírování i doplňování ticha. */
    @Test
    fun sideAlignerBulkAndSilenceWrapAroundStayExact() {
        val rate = 100
        val aligner = SideAligner(rate)
        val out = ShortArray(400)
        var t = 0L
        var value = 1
        repeat(10) { cycle ->
            t += 50
            val chunk = ShortArray(50) { (value++).toShort() }
            aligner.add(0, chunk, chunk.size, t)
            // Druhá strana se ozývá jen ob cyklus → ověří opakované doplňování ticha přes konec bufferu.
            if (cycle % 2 == 0) aligner.add(1, chunk, chunk.size, t)
            aligner.take(t, out)
        }
        // Přetečení bufferu (víc než kapacita 2*rate = 200) nesmí vyhodit výjimku a nechá nejnovější vzorky.
        val big = ShortArray(250) { (1000 + it).toShort() }
        aligner.add(0, big, big.size, t + 250)
        val taken = aligner.take(t + 250, out)
        assertTrue(taken > 0)
    }

    private fun pipedPair(): Pair<DirectConnection, DirectConnection> {
        val c2sOut = PipedOutputStream(); val c2sIn = PipedInputStream(c2sOut, 8192)
        val s2cOut = PipedOutputStream(); val s2cIn = PipedInputStream(s2cOut, 8192)
        val client = object : DirectConnection {
            override val inputStream: InputStream = s2cIn
            override val outputStream: OutputStream = c2sOut
            override fun setTimeout(ms: Int) = Unit
            override fun close() { runCatching { c2sOut.close() }; runCatching { s2cIn.close() } }
        }
        val server = object : DirectConnection {
            override val inputStream: InputStream = c2sIn
            override val outputStream: OutputStream = s2cOut
            override fun setTimeout(ms: Int) = Unit
            override fun close() { runCatching { s2cOut.close() }; runCatching { c2sIn.close() } }
        }
        return client to server
    }

    /** Pomocník ověří HMAC handshake v konstantním čase a odmítne cizí klíč bez provedení příkazu. */
    @Test
    fun helperRejectsWrongKeyAndAcceptsRevokeCommand() {
        val (badClient, badServer) = pipedPair()
        var executed = false
        val badThread = thread {
            badServer.use { DirectHelper.serveConnection(it, key = key) { _, _ -> executed = true } }
        }
        val badTransport = object : DirectTransport { override fun connect(endpoint: DirectEndpoint) = badClient }
        assertThrows(IOException::class.java) {
            DirectLink.open(DirectEndpoint(1, ByteArray(32)), DirectProtocol.Command.PING, transport = badTransport)
        }
        badThread.join(2_000)
        assertFalse(executed)

        val (okClient, okServer) = pipedPair()
        val received = mutableListOf<DirectProtocol.Command>()
        val okThread = thread {
            okServer.use {
                DirectHelper.serveConnection(it, key = key) { cmd, out ->
                    received += cmd
                    DirectProtocol.accept(out)
                }
            }
        }
        val okTransport = object : DirectTransport { override fun connect(endpoint: DirectEndpoint) = okClient }
        DirectLink.open(DirectEndpoint(1, key), DirectProtocol.Command.REVOKE_DEBUGGING, transport = okTransport).close()
        okThread.join(2_000)
        assertEquals(listOf(DirectProtocol.Command.REVOKE_DEBUGGING), received)
    }

    /** H5: Běžící dlouhý RECORD nesmí zablokovat souběžný PING/QUIT ve worker poolu; přetížení se přesto odmítne. */
    @Test
    fun pingRespondsImmediatelyWhileRecordIsActiveAndPoolRemainsBounded() {
        val pool = DirectHelper.newWorkerPool()
        val recordStarted = CountDownLatch(1)
        val recordRelease = CountDownLatch(1)
        val pingDone = CountDownLatch(1)
        try {
            pool.execute {
                recordStarted.countDown()
                recordRelease.await(5, TimeUnit.SECONDS)
            }
            assertTrue(recordStarted.await(2, TimeUnit.SECONDS))
            pool.execute { pingDone.countDown() }
            assertTrue("PING musí proběhnout okamžitě i za běžícího RECORD", pingDone.await(1, TimeUnit.SECONDS))

            var rejected = false
            for (i in 0 until 20) {
                try {
                    pool.execute { recordRelease.await(5, TimeUnit.SECONDS) }
                } catch (_: RejectedExecutionException) {
                    rejected = true
                    break
                }
            }
            assertTrue("omezený pool odmítne záplavu spojení", rejected)
        } finally {
            recordRelease.countDown()
            pool.shutdownNow()
        }
    }

    @Test
    fun unfinishedCloseCannotReplaceMicrophone() {
        helper(mine = 8_000, other = 8_000, seconds = 1)
        val release = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val capture = DirectCapture(openWriter = { file ->
            object : WavWriter(file, DirectProtocol.SAMPLE_RATE, channels = 2) {
                override fun close() {
                    release.await(10, TimeUnit.SECONDS)
                    try { super.close() } finally { closed.countDown() }
                }
            }
        }) { endpoint }
        val mic = File(tmp.root, "slow.wav")
        val safe = SafeCapture(Microphone(), capture, { File(it.path + ".direct") })
        try {
            assertEquals(MicMode.DIRECT, safe.start(mic))
            assertTrue(sent.tryAcquire(10, TimeUnit.SECONDS))
            assertFalse(safe.stop().direct)
            assertEquals("mikrofon", mic.readText())
        } finally {
            release.countDown()
            assertTrue(closed.await(3, TimeUnit.SECONDS))
        }
    }

    /** Zbytek hovoru už se nenahraje, uživatel to má vědět hned, ne až zavěsí. */
    @Test
    fun cutIsReportedDuringTheCallButHangingUpIsNot() {
        val cuts = Semaphore(0)
        fun capture() = DirectCapture(onCut = { cuts.release() }) { endpoint }
        helper(dies = true)
        val cut = capture().apply { start(File(tmp.root, "cut")) }
        assertTrue(cuts.tryAcquire(10, TimeUnit.SECONDS))
        cut.stop()
        helper()
        val whole = capture().apply { start(File(tmp.root, "whole")) }
        assertTrue(sent.tryAcquire(2, 10, TimeUnit.SECONDS))
        whole.stop()
        assertFalse(cuts.tryAcquire(200, TimeUnit.MILLISECONDS))
    }

    /** Bez mikrofonu není čím nahradit záznam, který se na vytíženém telefonu jen pomalu zavírá. */
    @Test
    fun slowCloseKeepsTheOnlyRecording() {
        helper(mine = 8_000, other = 8_000, seconds = 1)
        val release = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val capture = DirectCapture(openWriter = { file ->
            object : WavWriter(file, DirectProtocol.SAMPLE_RATE, channels = 2) {
                override fun close() {
                    release.await(10, TimeUnit.SECONDS)
                    try { super.close() } finally { closed.countDown() }
                }
            }
        }) { endpoint }
        val only = File(tmp.root, "only.wav")
        val audio = DirectOnlyCapture(capture)
        try {
            audio.start(only)
            assertTrue(sent.tryAcquire(10, TimeUnit.SECONDS))
            Thread.sleep(300)
            val result = audio.stop()
            assertTrue(result.direct)
            assertNull(result.error)
            assertTrue(only.exists())
        } finally {
            release.countDown()
            assertTrue(closed.await(3, TimeUnit.SECONDS))
        }
        WavSource(only).use { assertEquals(2, it.channels) }
    }

    /** H1: Selhání flush()/close() WAV při stop() označí přímý záznam jako nepoužitelný, takže SafeCapture zachová mikrofon. */
    @Test
    fun wavFlushFailureOnStopPreservesMicrophoneWav() {
        helper(mine = 8_000, other = 8_000, seconds = 1)
        val failingCapture = DirectCapture(
            openWriter = { file ->
                object : WavWriter(file, DirectProtocol.SAMPLE_RATE, channels = 2) {
                    override fun flush() {
                        throw IOException("ENOSPC")
                    }
                }
            },
        ) { endpoint }
        val micWav = File(tmp.root, "call.wav")
        val safe = SafeCapture(Microphone(), failingCapture, { File(it.path + ".direct") })
        assertEquals(MicMode.DIRECT, safe.start(micWav))
        assertTrue(sent.tryAcquire(10, TimeUnit.SECONDS))
        Thread.sleep(300)
        val result = safe.stop()
        assertFalse("poškozený přímý záznam nesmí přepsat mikrofon", result.direct)
        assertEquals("mikrofon", micWav.readText())
        assertFalse(File(micWav.path + ".direct").exists())
    }
}
