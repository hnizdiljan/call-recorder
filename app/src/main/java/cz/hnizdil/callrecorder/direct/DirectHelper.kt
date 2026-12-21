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
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/**
 * Pomocník, který běží mimo aplikaci s oprávněním ladění (uživatel shell) a smí proto nahrávat obě strany hovoru
 * přímo. Spouští ho [DirectStarter] příkazem app_process; mimo hovor jen čeká na spojení a nic nespotřebovává.
 * Zvuk posílá výhradně aplikaci, která zná klíč, a nikam ho neukládá.
 */
object DirectHelper {
    const val PROCESS = "callrecorder-direct"
    const val READY = "PORT "
    private const val PACKAGE = "cz.hnizdil.callrecorder"
    private const val SHELL = "com.android.shell"
    private const val CHECK_INTERVAL_MS = 3_600_000
    private const val HANDSHAKE_TIMEOUT_MS = 3_000
    private const val GRANT_TIMEOUT_MS = 1_500L
    private const val KEY_TIMEOUT_MS = 10_000L
    private const val KEY_HEX_LENGTH = 64

    @OptIn(ExperimentalStdlibApi::class)
    @JvmStatic
    fun main(args: Array<String>) {
        val key = readKey() ?: exitProcess(2)
        stopOlderHelpers()
        val context = ShellContext(systemContext())
        val server = ServerSocket(0, 4, InetAddress.getLoopbackAddress())
        println(READY + server.localPort)
        System.out.close()
        server.soTimeout = CHECK_INTERVAL_MS
        while (true) {
            val socket = try {
                server.accept()
            } catch (e: SocketTimeoutException) {
                // Po odinstalování aplikace nemá pomocník komu sloužit.
                if (!installed(context)) exitProcess(0)
                continue
            }
            thread { runCatching { socket.use { serve(it, key, context) } } }
        }
    }

    private fun serve(socket: Socket, key: ByteArray, context: Context) {
        socket.soTimeout = HANDSHAKE_TIMEOUT_MS
        val output = DataOutputStream(socket.getOutputStream())
        when (DirectProtocol.receive(DataInputStream(socket.getInputStream()), output, key)) {
            DirectProtocol.Command.PING -> DirectProtocol.accept(output)
            DirectProtocol.Command.RECORD -> record(output, context)
            DirectProtocol.Command.ALLOW_DEBUGGING ->
                if (allowDebugging()) DirectProtocol.accept(output) else DirectProtocol.refuse(output, "Telefon oprávnění nedovolil")
            DirectProtocol.Command.QUIT -> { DirectProtocol.accept(output); exitProcess(0) }
            null -> Unit
        }
    }

    /** Dá aplikaci právo zapnout si po restartu telefonu bezdrátové ladění. Platí, dokud se aplikace neodinstaluje. */
    private fun allowDebugging(): Boolean {
        val grant = ProcessBuilder("cmd", "package", "grant", PACKAGE, Manifest.permission.WRITE_SECURE_SETTINGS).start()
        return grant.waitFor(GRANT_TIMEOUT_MS, TimeUnit.MILLISECONDS) && grant.exitValue() == 0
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

    private fun installed(context: Context) = try {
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
