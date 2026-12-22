package cz.hnizdil.callrecorder.recording

import java.text.Normalizer

data class NodeSnapshot(
    val text: String?,
    val contentDescription: String?,
    val viewId: String?,
    val isClickable: Boolean,
    val isChecked: Boolean,
)

/** Najde tlačítko reproduktoru v obrazovce hovoru aplikace Telefon Google. */
object DialerSpeakerClicker {
    const val DIALER_PACKAGE = "com.google.android.dialer"

    private val LABELS = listOf("reproduktor", "speaker", "hlasity odposlech", "głosnik", "głosnomowiacy")
    private val DIACRITICS = Regex("\\p{Mn}+")

    /** Index uzlu, na který klepnout; null, když tlačítko chybí nebo je odposlech už zapnutý. */
    fun pick(nodes: List<NodeSnapshot>): Int? {
        val candidates = nodes.indices.filter { isSpeaker(nodes[it]) }
        if (candidates.isEmpty() || candidates.any { nodes[it].isChecked }) return null
        return candidates.firstOrNull { nodes[it].isClickable } ?: candidates.first()
    }

    private fun isSpeaker(node: NodeSnapshot): Boolean {
        val texts = listOfNotNull(node.text, node.contentDescription).map(::normalize)
        if (texts.any { t -> LABELS.any { t.contains(it) } }) return true
        return node.viewId?.lowercase()?.contains("speaker") == true
    }

    private fun normalize(s: String) = DIACRITICS.replace(Normalizer.normalize(s, Normalizer.Form.NFD), "").lowercase()
}
