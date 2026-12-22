package cz.hnizdil.callrecorder.direct

import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.recording.AudioCapture
import cz.hnizdil.callrecorder.recording.CaptureException
import cz.hnizdil.callrecorder.recording.CaptureResult
import cz.hnizdil.callrecorder.settings.MicMode
import java.io.File

/** Bez služby usnadnění není záložní mikrofon: ukládá se rovnou do hlavní nahrávky a nechá se i neúplný záznam. */
class DirectOnlyCapture(private val audio: DirectAudio) : AudioCapture {
    override val directToWav = true

    override fun start(wav: File): MicMode {
        if (!audio.start(wav)) throw CaptureException(tr("Přímý záznam neběží. Spusťte ho znovu v nastavení."))
        return MicMode.DIRECT
    }

    override fun stop(): CaptureResult {
        val recording = audio.stop() ?: return CaptureResult(emptyList(), error = tr("z přímého záznamu nepřišel žádný zvuk"), direct = true)
        return CaptureResult(
            recording.levels, error = tr("přímý záznam skončil před koncem hovoru").takeIf { recording.cut }, micDetail = tr("přímý záznam hovoru"), direct = true,
        )
    }
}
