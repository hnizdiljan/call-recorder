package cz.hnizdil.callrecorder.direct

import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.recording.AudioCapture
import cz.hnizdil.callrecorder.recording.CaptureException
import cz.hnizdil.callrecorder.recording.CaptureResult
import cz.hnizdil.callrecorder.recording.SilenceDetector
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
    /** Přímý záznam se rozběhl. */
    private val onDirectRuns: () -> Unit = {},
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
        runCatching(if (directRuns) onDirectRuns else onDirectMissing)
        if (!directRuns && failure != null) throw failure
        val used = if (!directRuns && reduced && !backupOnly()) {
            microphone.stop()
            startAgain(wav)
        } else {
            mode
        }
        this.wav = wav
        microphoneMode = used
        return used.takeUnless { directRuns } ?: MicMode.DIRECT
    }

    /** Mikrofon před chvílí fungoval, první neúspěch proto nesmí stát celou nahrávku. */
    private fun startAgain(wav: File): MicMode {
        for (wait in RESTART_WAITS_MS) {
            try {
                return microphone.start(wav)
            } catch (_: CaptureException) {
                Thread.sleep(wait)
            }
        }
        return microphone.start(wav)
    }

    /**
     * Neúplný přímý záznam (useknutý nebo s jednou stranou) je lepší jen tehdy, když mikrofon nahrál výrazně méně:
     * nerozběhl se, skončil dřív, nebo do něj systém nepustil zvuk.
     */
    private fun isWeaker(fromMicrophone: CaptureResult, direct: DirectRecording): Boolean =
        microphoneMode == null || SilenceDetector.isMostlySilent(fromMicrophone.levels) || fromMicrophone.levels.size < direct.levels.size * 0.9

    override fun stop(): CaptureResult {
        val fromMicrophone = microphone.stop()
        val target = wav ?: return fromMicrophone
        wav = null
        val recording = runCatching { direct.stop() }.getOrNull()
        val better = recording != null && (recording.complete || isWeaker(fromMicrophone, recording))
        val replaced = better && runCatching {
            Files.move(recording!!.file.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }.isSuccess
        if (!replaced) {
            directFile(target).delete()
            return fromMicrophone.copy(micMode = microphoneMode)
        }
        return CaptureResult(recording!!.levels, error = tr("přímý záznam skončil dřív než hovor").takeIf { recording.cut }, micDetail = tr("přímý záznam hovoru"), direct = true)
    }

    private companion object {
        val RESTART_WAITS_MS = longArrayOf(200, 500)
    }
}
