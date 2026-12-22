package cz.hnizdil.callrecorder.direct

import android.Manifest
import android.annotation.SuppressLint
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Looper
import android.os.Process
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/**
 * Pomocník, který běží mimo aplikaci s oprávněním ladění (uživatel shell) a smí proto nahrávat obě strany hovoru
 * přímo. Spouští ho [DirectSetup] příkazem app_process; mimo hovor jen čeká na spojení a nic nespotřebovává.
 * Poslouchá výhradně na loopback rozhraní 127.0.0.1 (SELinux na Androidu 14+ blokuje Unix socket mezi shell a aplikací),
 * tajný klíč přijímá přes stdin a ověřuje každé spojení vzájemným HMAC handshake v konstantním čase.
 */
object DirectHelper {
    const val PROCESS = "callrecorder-direct"
    const val READY = "PORT "
    private const val PACKAGE = "cz.hnizdil.callrecorder"
    private const val SHELL = "com.android.shell"
    private const val LOOPBACK_IPV4 = "127.0.0.1"
    private const val CHECK_INTERVAL_MS = 3_600_000L
    private const val HANDSHAKE_TIMEOUT_MS = 3_000
    private const val GRANT_TIMEOUT_MS = 1_500L
    private const val KEY_TIMEOUT_MS = 10_000L
    private const val KEY_HEX_LENGTH = 64
    private const val MAX_WORKERS = 4
    private const val MAX_QUEUED_CONNECTIONS = 8

    @OptIn(ExperimentalStdlibApi::class)
    @JvmStatic
    fun main(args: Array<String>) {
        val key = readKey() ?: exitProcess(2)
        val context = ShellContext(systemContext())
        if (!installed(context)) exitProcess(0)
        // Připoutat přísně na 127.0.0.1 (náhodný port); starší pomocníky ukončíme až po prvním ověřeném spojení.
        val server = ServerSocket(0, 8, InetAddress.getByName(LOOPBACK_IPV4))
        val workers = newWorkerPool()
        val olderStopped = AtomicBoolean(false)
        val watchdog = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "direct-watchdog").apply { isDaemon = true } }
        // Po odinstalování aplikace nemá pomocník komu sloužit.
        watchdog.scheduleWithFixedDelay(
            { if (!installed(context)) exitProcess(0) },
            CHECK_INTERVAL_MS, CHECK_INTERVAL_MS, TimeUnit.MILLISECONDS,
        )
        println(READY + server.localPort)
        System.out.flush()
        System.out.close()
        while (true) {
            val socket = server.accept()
            try {
                workers.execute {
                    runCatching {
                        socket.use { s ->
                            serveConnection(tcpConnection(s), key) { cmd, output ->
                                if (olderStopped.compareAndSet(false, true)) stopOlderHelpers()
                                handleCommand(cmd, output, context)
                            }
                        }
                    }
                }
            } catch (_: RejectedExecutionException) {
                runCatching { socket.close() }
            }
        }
    }

    /**
     * Omezený pool s [MAX_WORKERS] vlákny (s timeoutem při nečinnosti), aby běžící RECORD
     * neblokoval řídicí příkazy PING/QUIT/REVOKE_DEBUGGING ve frontě.
     */
    internal fun newWorkerPool(): ExecutorService = ThreadPoolExecutor(
        MAX_WORKERS, MAX_WORKERS, 30L, TimeUnit.SECONDS, ArrayBlockingQueue(MAX_QUEUED_CONNECTIONS),
    ).apply { allowCoreThreadTimeOut(true) }

    private fun tcpConnection(socket: Socket): DirectConnection = object : DirectConnection {
        override val inputStream: InputStream get() = socket.getInputStream()
        override val outputStream: OutputStream get() = socket.getOutputStream()
        override fun setTimeout(ms: Int) { socket.soTimeout = ms }
        override fun close() = socket.close()
    }

    /** Ověří HMAC handshake v konstantním čase; cizí proces se odpojí bez odpovědi. */
    internal fun serveConnection(
        connection: DirectConnection,
        key: ByteArray,
        onCommand: (DirectProtocol.Command, DataOutputStream) -> Unit,
    ): Boolean {
        connection.setTimeout(HANDSHAKE_TIMEOUT_MS)
        val output = DataOutputStream(connection.outputStream)
        val command = DirectProtocol.receive(DataInputStream(connection.inputStream), output, key) ?: return false
        onCommand(command, output)
        return true
    }

    private fun handleCommand(command: DirectProtocol.Command, output: DataOutputStream, context: Context) {
        when (command) {
            DirectProtocol.Command.PING -> DirectProtocol.accept(output)
            DirectProtocol.Command.RECORD -> record(output, context)
            DirectProtocol.Command.ALLOW_DEBUGGING ->
                if (setDebuggingPermission(grant = true)) DirectProtocol.accept(output) else DirectProtocol.refuse(output, "Telefon oprávnění nedovolil")
            DirectProtocol.Command.REVOKE_DEBUGGING ->
                if (setDebuggingPermission(grant = false)) DirectProtocol.accept(output) else DirectProtocol.refuse(output, "Oprávnění se nepodařilo odebrat")
            DirectProtocol.Command.QUIT -> { DirectProtocol.accept(output); exitProcess(0) }
        }
    }

    /** Udělí nebo odebere aplikaci právo zapínat bezdrátové ladění. */
    private fun setDebuggingPermission(grant: Boolean): Boolean {
        val action = if (grant) "grant" else "revoke"
        val proc = ProcessBuilder("cmd", "package", action, PACKAGE, Manifest.permission.WRITE_SECURE_SETTINGS).start()
        return proc.waitFor(GRANT_TIMEOUT_MS, TimeUnit.MILLISECONDS) && proc.exitValue() == 0
    }

    /** Posílá prokládané 16bit vzorky (1. kanál uživatel, 2. druhá strana), dokud aplikace spojení nezavře. */
    private fun record(output: DataOutputStream, context: Context) {
        val records = ArrayList<AudioRecord>(2)
        try {
            try {
                for (source in listOf(MediaRecorder.AudioSource.VOICE_UPLINK, MediaRecorder.AudioSource.VOICE_DOWNLINK)) records += open(source, context)
            } catch (e: Exception) {
                DirectProtocol.refuse(output, "Telefon přímý záznam nedovolil (${e.javaClass.simpleName})")
                return
            }
            DirectProtocol.accept(output)
            stream(records, output)
        } finally {
            records.forEach { runCatching { it.stop() }; it.release() }
        }
    }

    private fun stream(records: List<AudioRecord>, output: DataOutputStream) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val rate = DirectProtocol.SAMPLE_RATE
        val aligner = SideAligner(rate)
        val part = ShortArray(rate / 10)
        val both = ShortArray(rate)
        val bytes = ByteBuffer.allocate(2 * both.size).order(ByteOrder.LITTLE_ENDIAN)
        val start = System.nanoTime()
        fun elapsedFrames() = (System.nanoTime() - start) * rate / 1_000_000_000
        while (true) {
            Thread.sleep(STEP_MS)
            records.forEachIndexed { side, record ->
                while (true) {
                    val n = record.read(part, 0, part.size, AudioRecord.READ_NON_BLOCKING)
                    if (n < 0) throw IOException("čtení hovoru skončilo ($n)")
                    if (n == 0) break
                    aligner.add(side, part, n, elapsedFrames())
                }
            }
            val frames = aligner.take(elapsedFrames(), both)
            bytes.clear()
            for (i in 0 until 2 * frames) bytes.putShort(both[i])
            // Zavřené spojení = konec hovoru; zápis pak selže a nahrávání skončí.
            output.write(bytes.array(), 0, bytes.position())
            output.flush()
        }
    }

    /** Oprávnění má uživatel shell, ne aplikace. */
    @SuppressLint("MissingPermission")
    private fun open(source: Int, context: Context): AudioRecord {
        val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(DirectProtocol.SAMPLE_RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
        val record = AudioRecord.Builder().setContext(context).setAudioSource(source).setAudioFormat(format)
            .setBufferSizeInBytes(2 * DirectProtocol.SAMPLE_RATE).build()
        record.startRecording()
        if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) { record.release(); throw IOException("nenahrává") }
        return record
    }

    private fun installed(context: Context): Boolean = try {
        context.packageManager.getPackageInfo(PACKAGE, 0) != null
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }

    /**
     * Klíč pošle aplikace na standardní vstup, ne v příkazu: ten adbd zapisuje do systémového logu.
     * Když do chvíle nepřijde, pomocník skončí; vstup pak zavře, ať nedrží spojení s laděním.
     */
    @OptIn(ExperimentalStdlibApi::class)
    private fun readKey(): ByteArray? {
        var line: String? = null
        val reader = thread(isDaemon = true) { line = runCatching { System.`in`.bufferedReader().readLine() }.getOrNull() }
        reader.join(KEY_TIMEOUT_MS)
        runCatching { System.`in`.close() }
        return line?.trim()?.takeIf { it.length == KEY_HEX_LENGTH }?.let { runCatching { it.hexToByteArray() }.getOrNull() }
    }

    private fun stopOlderHelpers() {
        File("/proc").listFiles { file -> file.name.all(Char::isDigit) }.orEmpty().forEach { dir ->
            val pid = dir.name.toInt()
            val name = runCatching { File(dir, "cmdline").readText().substringBefore('\u0000') }.getOrNull()
            if (name == PROCESS && pid != Process.myPid()) Process.killProcess(pid)
        }
    }

    /** Proces spuštěný přes app_process nemá Context; systémový jde získat jen touto cestou. Zákaz skrytých rozhraní platí pro aplikace, ne pro procesy ladění. */
    @SuppressLint("PrivateApi", "DiscouragedPrivateApi", "SoonBlockedPrivateApi", "BlockedPrivateApi")
    private fun systemContext(): Context {
        Looper.prepareMainLooper()
        val type = Class.forName("android.app.ActivityThread")
        val thread = type.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
        type.getDeclaredField("sCurrentActivityThread").apply { isAccessible = true }.set(null, thread)
        type.getDeclaredField("mSystemThread").apply { isAccessible = true }.setBoolean(thread, true)
        // Samsung při vytváření Contextu čte nastavení displeje odsud; bez něj pomocník hned spadne.
        val configuration = Class.forName("android.app.ConfigurationController")
            .getDeclaredConstructor(Class.forName("android.app.ActivityThreadInternal")).apply { isAccessible = true }.newInstance(thread)
        type.getDeclaredField("mConfigurationController").apply { isAccessible = true }.set(thread, configuration)
        return type.getDeclaredMethod("getSystemContext").apply { isAccessible = true }.invoke(thread) as Context
    }

    private class ShellContext(base: Context) : ContextWrapper(base) {
        override fun getPackageName() = SHELL
        override fun getOpPackageName() = SHELL
        override fun getAttributionSource() = AttributionSource.Builder(Process.SHELL_UID).setPackageName(SHELL).build()
        override fun getApplicationContext() = this
    }

    private const val STEP_MS = 100L
}
