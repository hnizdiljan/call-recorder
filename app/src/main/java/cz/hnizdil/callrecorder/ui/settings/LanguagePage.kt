package cz.hnizdil.callrecorder.ui.settings

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import cz.hnizdil.callrecorder.i18n.AppLanguage
import cz.hnizdil.callrecorder.i18n.Texts
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.ui.components.EDGE
import cz.hnizdil.callrecorder.ui.components.Explanation
import cz.hnizdil.callrecorder.ui.components.FormPage
import cz.hnizdil.callrecorder.ui.person.ChoiceRow

fun languageLine(context: Context): String = Texts.chosen(context)?.title ?: tr("Podle telefonu, {0}", outputName())

/** Jazyk shrnutí a úkolů svým vlastním jménem. */
private fun outputName() = Texts.output.getDisplayLanguage(Texts.output)

/** Jazyk aplikace; v něm se píšou i shrnutí a úkoly. */
@Composable
fun LanguagePage(onBack: () -> Unit) {
    val context = LocalContext.current
    // Po změně Android obrazovku vytvoří znovu, stav proto není potřeba sledovat.
    val chosen = Texts.chosen(context)
    FormPage(tr("Jazyk"), onBack) {
        Column(Modifier.selectableGroup().padding(horizontal = EDGE)) {
            ChoiceRow(tr("Podle telefonu"), tr("Pro jazyk, který aplikace neumí, bude v angličtině."), chosen == null) { Texts.choose(context, null) }
            AppLanguage.entries.forEach { language ->
                ChoiceRow(language.title, null, chosen == language) { Texts.choose(context, language) }
            }
        }
        Explanation(tr("Shrnutí, úkoly a odpovědi se píšou v jazyku: {0}. Přepis zůstává v jazyku hovoru. Hotová shrnutí se nezmění, dokud je nenecháte připravit znovu.", outputName()))
    }
}
