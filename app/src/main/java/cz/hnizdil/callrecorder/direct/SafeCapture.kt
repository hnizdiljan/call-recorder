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
    /** Mikrofon teď nahrává úsporně jen jako záloha; když se přímý záznam nerozběhne, spustí se znovu naplno. */
    private val backupOnly: () -> Boolean = { false },
) : AudioCapture {
    private var wav: File? = null
    private var microphoneMode: MicMode? = null

    override fun start(wav: File): MicMode {
        val reduced = backupOnly()
        // Mikrofon první, ať čekání na pomocníka neukrojí začátek hovoru.
        val (mode, failure) = try {
            microphone.start(wav) to null
        } catch (e: CaptureException) {
            null to e
        }
        val directRuns = runCatching { direct.start(directFile(wav)) }.getOrDefault(false)
        if (!directRuns) runCatching(onDirectMissing)
        if (!directRuns && failure != null) throw failure
        val used = if (!directRuns && reduced && !backupOnly()) {
            microphone.stop()
            microphone.start(wav)
        } else {
            mode
        }
        this.wav = wav
        microphoneMode = used
        return used.takeUnless { directRuns } ?: MicMode.DIRECT
    }

    override fun stop(): CaptureResult {
        val fromMicrophone = microphone.stop()
        val target = wav ?: return fromMicrophone
        wav = null
        val recording = runCatching { direct.stop() }.getOrNull()
        // Neúplný přímý záznam je pořád lepší než nic, když mikrofon nenahrál.
        val better = recording != null && (recording.complete || microphoneMode == null || fromMicrophone.levels.isEmpty())
        val replaced = better && runCatching {
            Files.move(recording!!.file.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }.isSuccess
        if (!replaced) {
            directFile(target).delete()
            return fromMicrophone.copy(micMode = microphoneMode)
        }
        return CaptureResult(recording!!.levels, error = "přímý záznam skončil dřív než hovor".takeIf { recording.cut }, micDetail = "přímý záznam hovoru", direct = true)
    }
}
