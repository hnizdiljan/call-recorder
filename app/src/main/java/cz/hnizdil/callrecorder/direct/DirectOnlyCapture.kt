package cz.hnizdil.callrecorder.direct

import cz.hnizdil.callrecorder.recording.AudioCapture
import cz.hnizdil.callrecorder.recording.CaptureException
import cz.hnizdil.callrecorder.recording.CaptureResult
import cz.hnizdil.callrecorder.settings.MicMode
import java.io.File

/** Bez usnadnění nemáme záložní mikrofon. Ukládáme rovnou do cílového WAV. */
class DirectOnlyCapture(private val audio: DirectAudio) : AudioCapture {
    override val directToWav = true

    override fun start(wav: File): MicMode {
        if (!audio.start(wav)) throw CaptureException("Přímý záznam není dostupný. Spusťte ho znovu v nastavení.")
        return MicMode.DIRECT
    }

    override fun stop(): CaptureResult {
        val result = audio.stop() ?: return CaptureResult(
            emptyList(), error = "Z přímého záznamu se nepodařilo získat zvuk.", direct = true,
        )
        return CaptureResult(
            result.levels, micDetail = "přímý záznam hovoru", direct = true,
            error = if (result.interrupted) "Spojení s pomocníkem skončilo před koncem hovoru." else null,
        )
    }
}
