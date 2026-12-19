package cz.hnizdil.callrecorder.recording

import cz.hnizdil.callrecorder.settings.SpeakerMethod

/** Klepnutí na tlačítko reproduktoru v aplikaci Telefon; implementuje služba usnadnění. */
fun interface DialerClickAction {
    suspend fun clickSpeaker(timeoutMs: Long): Boolean
}

class AndroidSpeakerphoneController(
    private val dialerClick: DialerClickAction,
    private val inCar: () -> Boolean,
) : SpeakerphoneController {
    override suspend fun apply(method: SpeakerMethod): Boolean =
        method == SpeakerMethod.DIALER_CLICK && !inCar() && dialerClick.clickSpeaker(10_000)
}
