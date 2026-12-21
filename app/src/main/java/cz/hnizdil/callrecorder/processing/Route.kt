package cz.hnizdil.callrecorder.processing

import cz.hnizdil.callrecorder.settings.AzureSettings
import cz.hnizdil.callrecorder.settings.StepMode
import cz.hnizdil.callrecorder.settings.TranscriptService
import java.security.MessageDigest

/** Ve frontě nejsou klíče, názvy kontaktů ani zvuk. Cíl práce při opakování nesmí změnit příjemce. */
internal fun AzureSettings.route(transcript: Boolean, once: Boolean = false): String {
    val mode = if (transcript) transcriptMode else summaryMode
    if (mode == StepMode.OFF) return "off"
    if (once || mode == StepMode.LOCAL) {
        val model = if (transcript) transcriptModel else summaryModel
        return (if (once) "once:" else "local:") + model.name
    }
    val provider = if (transcript) transcriptService else TranscriptService.AZURE
    // Gemini může u dlouhého hovoru použít nakonfigurované Azure.
    val target = endpoint
    return "cloud:$provider:" + MessageDigest.getInstance("SHA-256")
        .digest(target.toByteArray()).toHexString()
}

internal fun AzureSettings.forRoute(transcript: Boolean, expected: String?): AzureSettings? {
    val once = expected?.startsWith("once:") == true
    if (expected != null && (expected == "off" || expected != route(transcript, once))) return null
    if (!once) return this
    return if (transcript) copy(transcriptMode = StepMode.LOCAL) else copy(summaryMode = StepMode.LOCAL)
}

// Přepis nesmí dodatečně získat souhlas k odeslání textu na server.
internal fun AzureSettings.transcriptPlan(once: Boolean = false): String {
    val target = route(true, once)
    return if (target == "off") target else target + "|" + if (autoSummary) route(false) else "off"
}
