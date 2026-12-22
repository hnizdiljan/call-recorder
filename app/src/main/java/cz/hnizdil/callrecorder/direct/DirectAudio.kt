package cz.hnizdil.callrecorder.direct

import cz.hnizdil.callrecorder.recording.LevelMeter
import cz.hnizdil.callrecorder.recording.WavWriter
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.concurrent.thread

/**
 * Kde pomocník poslouchá (127.0.0.1:[port]) a čím se mu aplikace prokáže.
 * [exposed] = klíč spuštěný starší verzí mohl skončit v systémovém logu a má se vyměnit.
 */
class DirectEndpoint(val port: Int, val key: ByteArray, val exposed: Boolean = false)

/** Přímý záznam obou stran hovoru. Je navíc k mikrofonu, jeho chyba nesmí nahrávání ohrozit. */
interface DirectAudio {
    /** false, když pomocník neběží nebo nahrávat nemůže. */
    fun start(file: File): Boolean
    /** null, když se nenahrálo nic použitelného. */
    fun stop(): DirectRecording?
}

/**
 * [levels]: hlasitost po sekundách; prázdná, když se soubor ještě zavírá. [complete] = celý hovor a slyšet jsou obě strany; jinak je lepší nahrávka z mikrofonu,
 * pokud nějaká je. [cut] = záznam skončil dřív než hovor.
 */
class DirectRecording(val file: File, val levels: List<Int>, val complete: Boolean = true, val cut: Boolean = false)

/** Abstrakce místního spojení s pomocníkem (v produkci TCP 127.0.0.1, v testech přímý kanál). */
interface DirectConnection : Closeable {
    val inputStream: InputStream
    val outputStream: OutputStream
    fun setTimeout(ms: Int)
}

interface DirectTransport {
    fun connect(endpoint: DirectEndpoint): DirectConnection
}

/** Spojení aplikace s pomocníkem. */
class DirectLink private constructor(private val connection: DirectConnection, val input: DataInputStream) : Closeable {
    override fun close() = connection.close()
    fun setTimeout(ms: Int) = connection.setTimeout(ms)

    companion object {
        private const val LOOPBACK_IPV4 = "127.0.0.1"
        private const val CONNECT_TIMEOUT_MS = 500
        private const val ANSWER_TIMEOUT_MS = 2_000

        /** Výchozí transport: přísně místní loopback 127.0.0.1 (SELinux na Androidu 14+ blokuje shell LocalSocket). */
        val DEFAULT_TRANSPORT: DirectTransport = object : DirectTransport {
            override fun connect(endpoint: DirectEndpoint): DirectConnection {
                val socket = Socket()
                try {
                    socket.connect(InetSocketAddress(InetAddress.getByName(LOOPBACK_IPV4), endpoint.port), CONNECT_TIMEOUT_MS)
                    return object : DirectConnection {
                        override val inputStream: InputStream get() = socket.getInputStream()
                        override val outputStream: OutputStream get() = socket.getOutputStream()
                        override fun setTimeout(ms: Int) { socket.soTimeout = ms }
                        override fun close() = socket.close()
                    }
                } catch (e: Exception) {
                    runCatching { socket.close() }
                    throw e
                }
            }
        }

        fun open(
            endpoint: DirectEndpoint,
            command: DirectProtocol.Command,
            transport: DirectTransport = DEFAULT_TRANSPORT,
        ): DirectLink {
            val connection = transport.connect(endpoint)
            try {
                connection.setTimeout(ANSWER_TIMEOUT_MS)
                val input = DataInputStream(connection.inputStream.buffered(64 * 1024))
                DirectProtocol.request(input, DataOutputStream(connection.outputStream), endpoint.key, command)
                return DirectLink(connection, input)
            } catch (e: Exception) {
                runCatching { connection.close() }
                throw e
            }
        }
    }
}

/** Ukládá zvuk od pomocníka do WAV (1. kanál uživatel, 2. druhá strana). */
class DirectCapture(
    private val transport: DirectTransport = DirectLink.DEFAULT_TRANSPORT,
    private val openWriter: (File) -> WavWriter = { WavWriter(it, DirectProtocol.SAMPLE_RATE, channels = 2) },
    /** Záznam skončil dřív než hovor; volá se hned. */
    private val onCut: () -> Unit = {},
    private val endpoint: () -> DirectEndpoint?,
) : DirectAudio {
    private class Session(val link: DirectLink, val file: File) {
        val meter = LevelMeter(2 * DirectProtocol.SAMPLE_RATE)
        val loudest = IntArray(2)
        lateinit var thread: Thread
        @Volatile var stopping = false
        @Volatile var interrupted = false
    }

    private var session: Session? = null

    override fun start(file: File): Boolean {
        val target = endpoint() ?: return false
        val link = try { DirectLink.open(target, DirectProtocol.Command.RECORD, transport) } catch (e: IOException) { return false }
        // Krátké zaváhání pomocníka nesmí ukončit záznam celého hovoru.
        link.setTimeout(READ_TIMEOUT_MS)
        val s = Session(link, file)
        s.thread = thread(name = "call-direct") {
            receive(s)
            if (s.interrupted && !s.stopping) runCatching(onCut)
        }
        session = s
        return true
    }

    override fun stop(): DirectRecording? {
        val s = session ?: return null
        session = null
        s.stopping = true
        s.link.close()
        s.thread.join(CLOSE_WAIT_MS)
        // Na vytíženém telefonu se soubor může zavírat déle. Zvuk v něm je; změří se až při zpracování.
        if (s.thread.isAlive) return DirectRecording(s.file, emptyList(), complete = false, cut = s.interrupted)
        val levels = s.meter.levels()
        // Hovor kratší než vteřina hlasitost nemá, zvuk ano.
        if (s.file.length() <= WavWriter.HEADER_SIZE) { s.file.delete(); return null }
        return DirectRecording(s.file, levels, complete = !s.interrupted && s.loudest.all { it >= AUDIBLE }, cut = s.interrupted)
    }

    private fun receive(s: Session) {
        val bytes = ByteArray(DirectProtocol.SAMPLE_RATE / 10 * 4)
        val sampleCount = bytes.size / 2
        val wav = try {
            openWriter(s.file)
        } catch (e: IOException) {
            s.interrupted = true
            return
        }
        var writeFailed = false
        try {
            while (true) {
                try {
                    s.link.input.readFully(bytes)
                } catch (e: EOFException) {
                    if (!s.stopping) s.interrupted = true
                    break
                } catch (e: IOException) {
                    if (!s.stopping) s.interrupted = true
                    break
                }
                for (i in 0 until sampleCount) {
                    val v = (bytes[2 * i].toInt() and 0xFF) or (bytes[2 * i + 1].toInt() shl 8)
                    val loud = kotlin.math.abs(v)
                    val ch = i and 1
                    if (loud > s.loudest[ch]) s.loudest[ch] = loud
                }
                try {
                    wav.writePcmBytes(bytes, 0, bytes.size)
                } catch (e: IOException) {
                    writeFailed = true
                    break
                }
                s.meter.addPcmBytes(bytes, bytes.size)
            }
        } finally {
            // Chyba při flush()/close() WAV nesmí být potlačená výjimkou ze zavřeného socketu při stop().
            try {
                wav.close()
            } catch (e: IOException) {
                writeFailed = true
            }
            if (writeFailed) s.interrupted = true
        }
    }

    private companion object {
        /** Asi −40 dBFS ve špičce; řeč ji překročí vždy, šum linky ne. */
        const val AUDIBLE = 330
        const val READ_TIMEOUT_MS = 10_000
        const val CLOSE_WAIT_MS = 5_000L
    }
}
