package cz.hnizdil.callrecorder.ui

import cz.hnizdil.callrecorder.data.CallDirection
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.data.onlyMyVoice
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.recording.AppCalls
import cz.hnizdil.callrecorder.recording.SilenceDetector
import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.MicMode
import cz.hnizdil.callrecorder.settings.SpeakerMethod

val AudioSourceOption.label: String
    get() = when (this) {
        AudioSourceOption.VOICE_RECOGNITION -> tr("Rozpoznávání řeči (VOICE_RECOGNITION)")
        AudioSourceOption.MIC -> tr("Mikrofon (MIC)")
        AudioSourceOption.CAMCORDER -> tr("Kamera (CAMCORDER)")
        AudioSourceOption.UNPROCESSED -> tr("Nezpracovaný (UNPROCESSED)")
        AudioSourceOption.VOICE_COMMUNICATION -> tr("Hovor (VOICE_COMMUNICATION)")
    }

val MicMode.label: String
    get() = when (this) {
        MicMode.DEFAULT -> tr("spodní")
        MicMode.BACK -> tr("zadní")
        MicMode.STEREO -> tr("oba")
        MicMode.DIRECT -> tr("nepoužitý, přímý záznam hovoru")
    }

/** S kým hovor byl: jméno, číslo, nebo že je skryté. Kdo volá, se ve výpisu telefonu objeví až po zavěšení. */
val CallEntity.who: String
    get() = when {
        contactName != null || phoneNumber != null || app != null -> callerName(contactName, phoneNumber, app)
        status == CallStatus.RECORDING -> tr("Probíhající hovor")
        status == CallStatus.FINALIZING && direction == CallDirection.UNKNOWN -> tr("Právě ukončený hovor")
        else -> callerName(null, null)
    }

fun callerName(contact: String?, number: String?, app: String? = null): String =
    contact ?: number ?: app?.let { tr("Hovor přes {0}", AppCalls.label(it)) } ?: tr("Skryté číslo")

/**
 * Varování k hotové nahrávce. Příznak ticha se ověří znovu, protože hovory z první verze
 * ho dostaly podle příliš přísného pravidla.
 */
fun CallEntity.qualityWarning(levels: List<Int>?): String? = when {
    silentWarning && levels != null && SilenceDetector.isMostlySilent(levels) -> tr("V nahrávce není zvuk")
    onlyMyVoice -> tr("Hovor přes Bluetooth, v nahrávce jste slyšet jen vy")
    headsetWarning -> tr("Hovor přes sluchátka, {0} v nahrávce nejspíš chybí", contactName ?: tr("druhá strana"))
    else -> null
}

val SpeakerMethod.label: String
    get() = when (this) {
        SpeakerMethod.OFF -> tr("Vypnuto")
        SpeakerMethod.AUDIO_MANAGER -> tr("Systémově")
        SpeakerMethod.DIALER_CLICK -> tr("Klepnutím v aplikaci Telefon")
    }

/** Délka hovoru jako m:ss, od hodiny h:mm:ss; neznámá délka = prázdný text. */
fun formatDuration(seconds: Int?): String {
    if (seconds == null) return ""
    val h = seconds / 3600
    val m = seconds % 3600 / 60
    val s = seconds % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
