package cz.hnizdil.callrecorder.direct

import cz.hnizdil.callrecorder.recording.LevelMeter
import cz.hnizdil.callrecorder.recording.WavWriter
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.concurrent.thread

/** Kde pomocník poslouchá a čím se mu aplikace prokáže. */
/** [exposed] = klíč spuštěný starší verzí mohl skončit v systémovém logu a má se vyměnit. */
class DirectEndpoint(val port: Int, val key: ByteArray, val exposed: Boolean = false)

/** Přímý záznam obou stran hovoru. Je navíc k mikrofonu, jeho chyba nesmí nahrávání ohrozit. */
interface DirectAudio {
    /** false, když pomocník neběží nebo nahrávat nemůže. */
    fun start(file: File): Boolean
    /** null, když se nenahrálo nic použitelného. */
    fun stop(): DirectRecording?
}

class DirectRecording(val file: File, /** Hlasitost po sekundách. */ val levels: List<Int>, val interrupted: Boolean = false)

/** Spojení aplikace s pomocníkem. */
class DirectLink private constructor(private val socket: Socket, val input: DataInputStream) : Closeable {
    override fun close() = socket.close()

    companion object {
        private const val CONNECT_TIMEOUT_MS = 500
        private const val ANSWER_TIMEOUT_MS = 2_000

        fun open(endpoint: DirectEndpoint, command: DirectProtocol.Command): DirectLink {
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), endpoint.port), CONNECT_TIMEOUT_MS)
                socket.soTimeout = ANSWER_TIMEOUT_MS
                val input = DataInputStream(socket.getInputStream().buffered(64 * 1024))
                DirectProtocol.request(input, DataOutputStream(socket.getOutputStream()), endpoint.key, command)
                return DirectLink(socket, input)
            } catch (e: Exception) {
                socket.close()
                throw e
            }
        }
    }
}

/** Ukládá zvuk od pomocníka do WAV (1. kanál uživatel, 2. druhá strana). */
class DirectCapture(
    private val hasMicrophoneBackup: Boolean = true,
    private val endpoint: () -> DirectEndpoint?,
) : DirectAudio {
    private class Session(val link: DirectLink, val file: File) {
        val meter = LevelMeter(2 * DirectProtocol.SAMPLE_RATE)
        val loudest = IntArray(2)
        lateinit var thread: Thread
        @Volatile var stopping = false
        @Volatile var interrupted = false
        @Volatile var writeFailed = false
    }

    private var session: Session? = null

    override fun start(file: File): Boolean {
        val target = endpoint() ?: return false
        val link = try { DirectLink.open(target, DirectProtocol.Command.RECORD) } catch (e: IOException) { return false }
        val s = Session(link, file)
        s.thread = thread(name = "call-direct") { receive(s) }
        session = s
        return true
    }

    override fun stop(): DirectRecording? {
        val s = session ?: return null
        session = null
        s.stopping = true
        s.link.close()
        s.thread.join(2_000)
        // Pouze se záložním mikrofonem můžeme nahradit jednostranný záznam.
        val useBackup = hasMicrophoneBackup && (s.interrupted || s.loudest.any { it < AUDIBLE })
        if (s.thread.isAlive || s.writeFailed || useBackup) { s.file.delete(); return null }
        return DirectRecording(s.file, s.meter.levels(), s.interrupted)
    }

    private fun receive(s: Session) {
        val bytes = ByteArray(DirectProtocol.SAMPLE_RATE / 10 * 4)
        val samples = ShortArray(bytes.size / 2)
        try {
            WavWriter(s.file, DirectProtocol.SAMPLE_RATE, channels = 2).use { wav ->
                while (true) {
                    try {
                        s.link.input.readFully(bytes)
                    } catch (_: IOException) {
                        s.interrupted = !s.stopping
                        break
                    }
                    for (i in samples.indices) {
                        val v = (bytes[2 * i].toInt() and 0xFF) or (bytes[2 * i + 1].toInt() shl 8)
                        samples[i] = v.toShort()
                        val loud = kotlin.math.abs(v)
                        if (loud > s.loudest[i % 2]) s.loudest[i % 2] = loud
                    }
                    wav.write(samples, samples.size)
                    s.meter.add(samples, samples.size)
                }
            }
        } catch (_: IOException) {
            s.writeFailed = true
        }
    }

    private companion object {
        /** Asi −40 dBFS ve špičce; řeč ji překročí vždy, šum linky ne. */
        const val AUDIBLE = 330
    }
}
