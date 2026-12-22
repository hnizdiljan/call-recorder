package cz.hnizdil.callrecorder.recording

import android.annotation.SuppressLint
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.os.Process
import cz.hnizdil.callrecorder.data.MIC_INPUT_PREFIX
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.MicMode
import cz.hnizdil.callrecorder.ui.safeErrorMessage
import java.io.File
import kotlin.math.max

class CaptureException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * [micDetail] popisuje mikrofony, které systém při záznamu opravdu použil; [direct] = výsledkem je přímý záznam hovoru.
 * [micMode]: jak skutečně nahrával mikrofon, když se přímý záznam nepoužil; null = jak řekl start.
 */
data class CaptureResult(
    val levels: List<Int>, val error: String? = null, val micDetail: String? = null, val direct: Boolean = false, val micMode: MicMode? = null,
)

interface AudioCapture {
    /** Přímý záznam jde rovnou do hlavní nahrávky, ne vedle mikrofonu. */
    val directToWav: Boolean get() = false

    /**
     * Spustí záznam do [wav] oběma mikrofony; když to nejde, jen výchozím. Vrací, co se opravdu
     * použilo; DIRECT = běží i přímý záznam hovoru. Hází [CaptureException], když nejde spustit ani výchozí mikrofon.
     */
    fun start(wav: File): MicMode

    /** Zastaví záznam a zavře WAV. Idempotentní. */
    fun stop(): CaptureResult
}

/** Záznam přes AudioRecord ve vlastním vlákně; ve smyčce bez alokací. */
class AudioRecordCapture(
    private val sampleRate: Int = 16_000,
    /** Mikrofon, který se má použít místo toho, co vybere systém; null = nechat na systému. */
    private val preferredMic: () -> AudioDeviceInfo? = { null },
    /**
     * Stačí jeden mikrofon: nahrávka je jen záloha, protože hovor nahrává přímý záznam. Stereo by zdvojnásobilo
     * zápis (asi 230 MB za hodinu), který se po úspěšném přímém záznamu stejně zahodí.
     */
    private val backupOnly: () -> Boolean = { false },
) : AudioCapture {
    @Volatile private var running = false
    @Volatile private var error: String? = null
    @Volatile private var record: AudioRecord? = null
    private var thread: Thread? = null
    private var writer: WavWriter? = null
    private var meter: LevelMeter? = null

    override fun start(wav: File): MicMode {
        if (running) return MicMode.STEREO
        if (backupOnly()) {
            startWith(channels = 1, wav)
            return MicMode.DEFAULT
        }
        return try {
            startWith(channels = 2, wav)
            MicMode.STEREO
        } catch (e: CaptureException) {
            startWith(channels = 1, wav)
            MicMode.DEFAULT
        }
    }

    private fun startWith(channels: Int, wav: File) {
        val rec = open(channels)
        val w = try {
            WavWriter(wav, sampleRate, channels)
        } catch (e: Exception) {
            rec.release()
            throw CaptureException(safeErrorMessage(tr("Nahrávku nelze uložit"), e), e)
        }
        try {
            rec.startRecording()
            check(rec.recordingState == AudioRecord.RECORDSTATE_RECORDING)
        } catch (e: Exception) {
            rec.release(); w.close()
            throw CaptureException(START_FAILED, e)
        }
        val m = LevelMeter(sampleRate * channels)
        error = null
        record = rec; writer = w; meter = m
        running = true
        thread = Thread({ loop(w, m, channels) }, "call-capture").apply { start() }
    }

    @SuppressLint("MissingPermission")
    private fun open(channels: Int): AudioRecord {
        val mask = if (channels == 2) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
        val minBuf = AudioRecord.getMinBufferSize(sampleRate, mask, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) throw CaptureException(START_FAILED)
        val bufferBytes = max(minBuf * 2, sampleRate * channels * 2 / 5)
        val rec = try {
            AudioRecord(AudioSourceOption.VOICE_RECOGNITION.androidSource, sampleRate, mask, AudioFormat.ENCODING_PCM_16BIT, bufferBytes)
        } catch (e: Exception) {
            throw CaptureException(START_FAILED, e)
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            throw CaptureException(START_FAILED)
        }
        preferredMic()?.let { rec.preferredDevice = it }
        return rec
    }

    private fun loop(w: WavWriter, m: LevelMeter, channels: Int) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val buf = ShortArray(sampleRate / 10 * channels)
        var reopened = 0
        fun wasReset(n: Int) = n == AudioRecord.ERROR_DEAD_OBJECT && reopened++ < MAX_REOPENS
        try {
            while (running) {
                val n = record?.read(buf, 0, buf.size) ?: break
                // Restart zvukové služby telefonu; mikrofon jde většinou hned otevřít znovu.
                if (wasReset(n) && reopen(channels)) continue
                if (n < 0) {
                    error = tr("mikrofon přestal dodávat zvuk (kód {0})", n)
                    break
                }
                if (n > 0) {
                    w.write(buf, n)
                    m.add(buf, n)
                }
            }
        } catch (e: Throwable) {
            // Chyba zápisu (např. plné úložiště) nesmí shodit aplikaci uprostřed hovoru.
            error = safeErrorMessage(tr("zápis nahrávky selhal"), e)
        } finally {
            running = false
        }
    }

    private fun reopen(channels: Int): Boolean {
        record?.release()
        // Služba naběhne za zlomek sekundy až několik sekund.
        for (wait in REOPEN_WAITS_MS) {
            Thread.sleep(wait)
            if (!running) return false
            val rec = try { open(channels) } catch (_: CaptureException) { continue }
            if (runCatching { rec.startRecording() }.isSuccess && rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                record = rec
                return true
            }
            rec.release()
        }
        return false
    }

    override fun stop(): CaptureResult {
        val rec = record ?: return CaptureResult(emptyList())
        val micDetail = runCatching { describeMicrophones(rec) }.getOrNull()
        running = false
        runCatching { rec.stop() }
        thread?.join(2_000)
        // Vlákno mohlo mikrofon mezitím otevřít znovu.
        record?.release()
        try {
            writer?.close()
        } catch (e: Throwable) {
            if (error == null) error = safeErrorMessage(tr("zápis nahrávky selhal"), e)
        }
        val levels = meter?.levels().orEmpty()
        record = null; thread = null; writer = null; meter = null
        return CaptureResult(levels, error, micDetail)
    }

    private fun describeMicrophones(rec: AudioRecord): String =
        "$MIC_INPUT_PREFIX${rec.routedDevice?.address}; " + rec.activeMicrophones.joinToString {
            tr("{0} {1} kanály {2}", it.description, it.address, it.channelMapping.map { c -> "${c.first}:${c.second}" })
        }

    companion object {
        /**
         * V autě systém při hovoru nahrává z mikrofonu auta, ze kterého je druhá strana odečtená
         * jako ozvěna. Mikrofon telefonu slyší uživatele i reproduktory auta.
         */
        fun phoneMic(audio: AudioManager): AudioDeviceInfo? {
            val mics = audio.getDevices(AudioManager.GET_DEVICES_INPUTS).filter { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
            return mics.firstOrNull { it.address == "bottom" } ?: mics.firstOrNull()
        }

        private const val MAX_REOPENS = 3
        private val REOPEN_WAITS_MS = longArrayOf(200, 400, 800, 1_600, 2_000)
        private val START_FAILED: String get() = tr("Mikrofon se nepodařilo spustit")
    }
}
