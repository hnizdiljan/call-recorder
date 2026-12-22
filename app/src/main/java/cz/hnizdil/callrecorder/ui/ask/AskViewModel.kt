package cz.hnizdil.callrecorder.ui.ask

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.processing.ArchiveAnswer
import cz.hnizdil.callrecorder.processing.ServiceException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Otázka a co se s ní stalo; bez odpovědi i chyby se na ni ještě odpovídá. */
data class Exchange(val id: Int, val question: String, val answer: ArchiveAnswer? = null, val error: String? = null) {
    val waiting: Boolean get() = answer == null && error == null
}

/** Rozhovor nad hovory. Nikam se neukládá, zmizí s obrazovkou. */
class AskViewModel(private val ask: suspend (String, List<Pair<String, String>>) -> ArchiveAnswer) : ViewModel() {
    private val state = MutableStateFlow(emptyList<Exchange>())
    val exchanges: StateFlow<List<Exchange>> = state

    /** Dokud se odpovídá na předchozí otázku, další nepřijme. */
    fun ask(text: String): Boolean {
        val question = text.trim()
        if (question.isEmpty() || state.value.any { it.waiting }) return false
        // Nepovedený pokus o stejnou otázku nahradí nový.
        val kept = state.value.filterNot { it.error != null && it.question == question }
        val id = (state.value.maxOfOrNull { it.id } ?: 0) + 1
        state.value = kept + Exchange(id, question)
        viewModelScope.launch {
            val done = try {
                Exchange(id, question, answer = ask(question, kept.mapNotNull { e -> e.answer?.let { e.question to it.text } }))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Podrobnosti cizí výjimky by mohly obsahovat části hovorů.
                Exchange(id, question, error = (e as? ServiceException)?.message ?: tr("Odpověď se nepodařila ({0})", e.javaClass.simpleName))
            }
            state.update { all -> all.map { if (it.id == id) done else it } }
        }
        return true
    }
}
