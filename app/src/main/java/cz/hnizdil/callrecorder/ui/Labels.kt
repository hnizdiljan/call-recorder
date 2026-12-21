package cz.hnizdil.callrecorder.ui

import cz.hnizdil.callrecorder.data.CallDirection
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallListRow
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.data.isBluetoothInput
import cz.hnizdil.callrecorder.data.onlyMyVoice
import cz.hnizdil.callrecorder.recording.AppCalls
import cz.hnizdil.callrecorder.recording.SilenceDetector
import cz.hnizdil.callrecorder.recording.parseLevelsCsv
import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.MicMode
import cz.hnizdil.callrecorder.settings.SpeakerMethod

val AudioSourceOption.label: String
    get() = when (this) {
        AudioSourceOption.VOICE_RECOGNITION -> "Rozpoznávání řeči (VOICE_RECOGNITION)"
        AudioSourceOption.MIC -> "Mikrofon (MIC)"
        AudioSourceOption.CAMCORDER -> "Kamera (CAMCORDER)"
        AudioSourceOption.UNPROCESSED -> "Nezpracovaný (UNPROCESSED)"
        AudioSourceOption.VOICE_COMMUNICATION -> "Hovor (VOICE_COMMUNICATION)"
    }

val MicMode.label: String
    get() = when (this) {
        MicMode.DEFAULT -> "spodní"
        MicMode.BACK -> "zadní"
        MicMode.STEREO -> "oba"
        MicMode.DIRECT -> "nepoužitý, přímý záznam hovoru"
    }

/** S kým hovor byl: jméno, číslo, nebo že je skryté. Kdo volá, se ve výpisu telefonu objeví až po zavěšení. */
val CallEntity.who: String
    get() = when {
        contactName != null || phoneNumber != null || app != null -> callerName(contactName, phoneNumber, app)
        status == CallStatus.RECORDING -> "Probíhající hovor"
        status == CallStatus.FINALIZING && direction == CallDirection.UNKNOWN -> "Právě ukončený hovor"
        else -> callerName(null, null)
    }

val CallListRow.who: String
    get() = when {
        contactName != null || phoneNumber != null || app != null -> callerName(contactName, phoneNumber, app)
        status == CallStatus.RECORDING -> "Probíhající hovor"
        status == CallStatus.FINALIZING && direction == CallDirection.UNKNOWN -> "Právě ukončený hovor"
        else -> callerName(null, null)
    }

val CallListRow.onlyMyVoice: Boolean get() = isBluetoothInput(micInput)

fun callerName(contact: String?, number: String?, app: String? = null): String =
    contact ?: number ?: app?.let { "Hovor přes ${AppCalls.label(it)}" } ?: "Skryté číslo"

/**
 * Varování k hotové nahrávce. Příznak ticha se ověří znovu, protože hovory z první verze
 * ho dostaly podle příliš přísného pravidla.
 */
val CallEntity.qualityWarning: String?
    get() = when {
        silentWarning && SilenceDetector.isMostlySilent(levelsCsv?.parseLevelsCsv().orEmpty()) -> "V nahrávce není zvuk"
        onlyMyVoice -> "Hovor přes Bluetooth, v nahrávce jste slyšet jen vy"
        headsetWarning -> "Hovor přes sluchátka, druhá strana nejspíš chybí"
        else -> null
    }

val CallListRow.qualityWarning: String?
    get() = when {
        silentWarning && SilenceDetector.isMostlySilent(silentLevelsCsv?.parseLevelsCsv().orEmpty()) -> "V nahrávce není zvuk"
        onlyMyVoice -> "Hovor přes Bluetooth, v nahrávce jste slyšet jen vy"
        headsetWarning -> "Hovor přes sluchátka, druhá strana nejspíš chybí"
        else -> null
    }

val SpeakerMethod.label: String
    get() = when (this) {
        SpeakerMethod.OFF -> "Vypnuto"
        SpeakerMethod.AUDIO_MANAGER -> "Systémově"
        SpeakerMethod.DIALER_CLICK -> "Klepnutím v aplikaci Telefon"
    }

/** Délka hovoru jako m:ss, od hodiny h:mm:ss; neznámá délka = prázdný text. */
fun formatDuration(seconds: Int?): String {
    if (seconds == null) return ""
    val h = seconds / 3600
    val m = seconds % 3600 / 60
    val s = seconds % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
