package cz.hnizdil.callrecorder.direct

import cz.hnizdil.callrecorder.recording.AudioCapture
import cz.hnizdil.callrecorder.recording.CaptureException
import cz.hnizdil.callrecorder.recording.CaptureResult
import cz.hnizdil.callrecorder.settings.MicMode
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Nahrává přímo i mikrofonem zároveň a po hovoru nechá lepší z nahrávek. Když přímý záznam selže (pomocník
 * neběží, telefon ho zastavil, jedna strana je tichá), zůstane nahrávka z mikrofonu a o hovor se nepřijde.
 */
class SafeCapture(
    private val microphone: AudioCapture, private val direct: DirectAudio, private val directFile: (File) -> File,
    /** Přímý záznam se nerozběhl. */
    private val onDirectMissing: () -> Unit = {},
) : AudioCapture {
    private var wav: File? = null
    private var microphoneMode: MicMode? = null

    override fun start(wav: File): MicMode {
        // Mikrofon první, ať čekání na pomocníka neukrojí začátek hovoru.
        val (mode, failure) = try {
            microphone.start(wav) to null
        } catch (e: CaptureException) {
            null to e
        }
        val directRuns = runCatching { direct.start(directFile(wav)) }.getOrDefault(false)
        if (!directRuns) runCatching(onDirectMissing)
        if (!directRuns && failure != null) throw failure
        this.wav = wav
        microphoneMode = mode
        return mode.takeUnless { directRuns } ?: MicMode.DIRECT
    }

    override fun stop(): CaptureResult {
        val fromMicrophone = microphone.stop()
        val target = wav ?: return fromMicrophone
        wav = null
        val recording = runCatching { direct.stop() }.getOrNull()
        val replaced = recording != null && runCatching {
            Files.move(recording.file.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }.isSuccess
        if (!replaced) {
            directFile(target).delete()
            return fromMicrophone.copy(micMode = microphoneMode)
        }
        return CaptureResult(recording.levels, error = null, micDetail = "přímý záznam hovoru", direct = true)
    }
}
