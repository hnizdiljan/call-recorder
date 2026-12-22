package cz.hnizdil.callrecorder.i18n

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TextsTest {
    private val sources = File("src/main/java").walkTopDown().filter { it.extension == "kt" }.toList()

    @After fun backToCzech() {
        Texts.language = AppLanguage.CZECH
    }

    /** Texty, které aplikace překládá: argumenty tr, mark a counted a novinky ve verzích. */
    private fun keys(): Map<String, String> = buildMap {
        for (file in sources) {
            val code = file.readText()
            if (file.name == "ReleaseNotes.kt") LITERAL.findAll(code).map { it.groupValues[1] }.filter { ' ' in it }.forEach { put(plain(it), file.name) }
            TRANSLATED.findAll(code).forEach { call -> put(LITERAL.findAll(call.groupValues[1]).joinToString("") { plain(it.groupValues[1]) }, file.name) }
            COUNTED.findAll(code).forEach { put("${it.groupValues[1]}|${it.groupValues[2]}|${it.groupValues[3]}", file.name) }
        }
    }

    private fun plain(literal: String) = literal.replace("\\n", "\n").replace("\\\"", "\"").replace("\\$", "$")

    @Test fun everyTextIsTranslated() {
        val missing = keys().filter { (key, _) -> Texts.table[key].let { it == null || it.size != AppLanguage.entries.size || it.any(String::isBlank) } }
        assertTrue("Chybí překlad:\n" + missing.entries.joinToString("\n") { "${it.value}\t${it.key.replace("\n", "\\n")}" }, missing.isEmpty())
    }

    @Test fun nothingUnusedIsTranslated() {
        val patterns = Regex("""dateFormat\("([^"]+)"\)""").let { call -> sources.flatMap { file -> call.findAll(file.readText()).map { it.groupValues[1] } } }
        assertEquals(emptySet<String>(), Texts.table.keys - keys().keys - patterns.toSet())
    }

    @Test fun translationsKeepPlaceholdersAndPluralForms() {
        for ((key, forms) in Texts.table) for (text in forms) {
            assertEquals(key, PLACES.findAll(key).map { it.value }.toSet(), PLACES.findAll(text).map { it.value }.toSet())
            assertEquals(key, key.count { it == '|' }, text.count { it == '|' })
            assertEquals("Mezery na okrajích: $key", key.first().isWhitespace() to key.last().isWhitespace(), text.first().isWhitespace() to text.last().isWhitespace())
        }
    }

    /** Nový český text se musí ukázat přes tr, jinak by ho Angličan ani Polák nepřečetl. */
    @Test fun czechTextsGoThroughTranslation() {
        val czech = Regex("[ěščřžýáíéúůťďňĚŠČŘŽÝÁÍÉÚŮ]")
        val found = sources.filter { it.name !in NOT_SHOWN }.flatMap { file ->
            val code = file.readText().replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "").replace(Regex("""(?m)(^|\s)//.*$"""), "")
            val rest = COUNTED.replace(TRANSLATED.replace(code, ""), "")
            rest.lines().filter { line -> LOG.none { it in line } && LITERAL.findAll(line).any { czech.containsMatchIn(it.value) } }.map { "${file.name}: ${it.trim()}" }
        }
        assertEquals("", found.joinToString("\n"))
    }

    @Test fun fillsPlaceholdersInAnyOrder() {
        assertEquals("Verze 1.0", tr("Verze {0}", "1.0").take(9))
        assertEquals("a {1} b", tr("a {0} b", "{1}"))
    }

    @Test fun choosesPluralForm() {
        assertEquals(listOf(0, 1, 2, 2, 2), listOf(1, 3, 5, 12, 22).map { pluralForm(it, AppLanguage.CZECH) })
        assertEquals(listOf(0, 2, 2), listOf(1, 2, 0).map { pluralForm(it, AppLanguage.ENGLISH) })
        assertEquals(listOf(0, 1, 2, 2, 1, 2), listOf(1, 3, 5, 12, 22, 21).map { pluralForm(it, AppLanguage.POLISH) })
        Texts.language = AppLanguage.ENGLISH
        assertEquals("1 call", counted(1, "hovor", "hovory", "hovorů"))
        assertEquals("3 calls", counted(3, "hovor", "hovory", "hovorů"))
        Texts.language = AppLanguage.POLISH
        assertEquals("22 rozmowy", counted(22, "hovor", "hovory", "hovorů"))
        assertEquals("12 rozmów", counted(12, "hovor", "hovory", "hovorů"))
    }

    @Test fun datesFollowTheLanguage() {
        val day = java.time.LocalDate.of(2026, 12, 5)
        assertEquals("5. 12. 2026", dateFormat("d. M. yyyy").format(day))
        Texts.language = AppLanguage.ENGLISH
        assertEquals("5 Dec 2026", dateFormat("d. M. yyyy").format(day))
        Texts.language = AppLanguage.POLISH
        assertEquals("5.12.2026", dateFormat("d. M. yyyy").format(day))
    }

    private companion object {
        val LITERAL = Regex(""""((?:[^"\\\n]|\\.)*)"""")
        val TRANSLATED = Regex("""(?<![\w.])(?:tr|mark)\(\s*((?:"(?:[^"\\\n]|\\.)*"(?:\s*\+\s*(?="))?)+)""")
        val COUNTED = Regex("""count(?:ed)?\([^"\n]*"([^"]*)", "([^"]*)", "([^"]*)"""")
        val PLACES = Regex("""\{\d\}""")
        /** Záznamy do logu, vnitřní chyby a hledání textu ve všech jazycích. */
        val LOG = listOf("Log.w(", "Log.e(", "Log.i(", "everyFormOf(", "?: error(")
        /** Zadání a slova pro modely, data, podle kterých se rozpoznává čeština, a texty jen pro vývojáře. */
        val NOT_SHOWN = setOf(
            "Texts.kt", "ReleaseNotes.kt", "PromptWords.kt", "GemmaSummarizer.kt", "SpokenCommitment.kt", "QuotedCommitment.kt", "ContactSuggestions.kt",
            "AppCalls.kt", "DialerSpeakerClicker.kt", "DirectHelper.kt", "AzureSettings.kt", "AzureSummarizer.kt",
        )
    }
}
