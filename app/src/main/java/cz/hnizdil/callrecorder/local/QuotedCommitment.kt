package cz.hnizdil.callrecorder.local

import cz.hnizdil.callrecorder.data.TaskOwner
import cz.hnizdil.callrecorder.processing.SummaryRequest
import cz.hnizdil.callrecorder.processing.SummaryTask
import java.text.Normalizer
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

/*
 * Česká kontrola [spokenTask] hledá slib podle českých sloves. Ostatní jazyky ji mají obecnou: model musí doslova opsat
 * větu, ve které slib zazněl, a úkol projde, jen když ta věta v přepisu opravdu je. Čí úkol je, určuje mluvčí věty.
 */

private const val MIN_QUOTE_WORDS = 3
private const val LONG_TEXT = 200
private const val STEM = 4
private val ONLY_CZECH = Regex("[ěřů]")
private val MARKS = Regex("""\p{Mn}+""")
private val NOT_WORD = Regex("""[^\p{L}\p{N}]+""")
/** Čínsky, japonsky a thajsky se mezi slovy nepíšou mezery; každý znak se bere jako slovo. */
private val NO_SPACES = Regex("""[\p{IsHan}\p{IsHiragana}\p{IsKatakana}\p{IsThai}]""")
private val SENTENCE_END = Regex("""(?<=[!?])\s*|(?<!\d)\.\s+""")
private val TIME = Regex("""([01]\d|2[0-3]):[0-5]\d""")

/** Slova pro blízké dny: dnes, zítra, pozítří. Jiný jazyk než tyto termín pozná jen podle dne v týdnu nebo data. */
private val NEAR_DAYS = listOf(
    setOf("today", "tonight", "dzis", "dzisiaj", "dnes", "heute"),
    setOf("tomorrow", "jutro", "zitra", "zajtra", "morgen"),
    setOf("pojutrze", "pozitri", "pozajtra", "ubermorgen"),
)

/** Má se použít česká kontrola úkolů? Ne, když se píše nebo mluví jiným jazykem. */
internal val SummaryRequest.isCzech: Boolean
    get() {
        if (Locale.forLanguageTag(language).language != "cs") return false
        val text = phrases.joinToString(" ") { it.second }.lowercase()
        return text.length < LONG_TEXT || ONLY_CZECH.containsMatchIn(text)
    }

internal fun SummaryRequest.quotedTask(text: String, date: String?, time: String?, quote: String?): SummaryTask? {
    val wanted = words(quote.orEmpty())
    if (text.isBlank() || wanted.size < MIN_QUOTE_WORDS) return null
    val turns = turns()
    val spoken = turns.map { words(it.second) }
    // Slib platí v posledním znění, starší mohl být mezitím odvolaný.
    val index = spoken.indexOfLast { it.containsRun(wanted) }
    if (index < 0) return null
    // „Pošlete mi to do pátku?“ „Jasně.“ – slíbil ten druhý. Bez jeho odpovědi to slib není.
    val asked = turns[index].second.split(SENTENCE_END).any { '?' in it && words(it).containsRun(wanted) }
    if (asked && speakersKnown && index == turns.lastIndex) return null
    // Termín často zazní až v odpovědi nebo o větu dřív.
    val around = spoken.subList((index - 1).coerceAtLeast(0), (index + 2).coerceAtMost(spoken.size)).flatten()
    val day = date?.let { runCatching { LocalDate.parse(it) }.getOrNull() }?.takeIf { around.mention(it, startedAt.toLocalDate(), language) }
    val owner = when {
        !speakersKnown -> TaskOwner.UNKNOWN
        (turns[index].first || onlyUser) != asked -> TaskOwner.ME
        else -> TaskOwner.OTHER
    }
    return SummaryTask(text.trim(), owner, day?.toString(), time?.takeIf { day != null && TIME.matches(it) && around.mentionHour(it) })
}

/** Přepis dělí i jednu větu na víc částí; slib se hledá v celé promluvě. */
private fun SummaryRequest.turns(): List<Pair<Boolean, String>> = buildList {
    for ((i, phrase) in phrases.withIndex()) {
        val sameVoice = i > 0 && phrases[i - 1].first == phrase.first && voices.getOrNull(i) == voices.getOrNull(i - 1)
        if (sameVoice && speakersKnown) add(removeAt(lastIndex).let { it.first to it.second + " " + phrase.second }) else add(phrase)
    }
}

/** „v 9“, „9:30“ i anglické „3pm“ pro 15:00. */
private fun List<String>.mentionHour(time: String): Boolean {
    val hour = time.substringBefore(':').toInt()
    return any { word -> word.takeWhile(Char::isDigit).toIntOrNull().let { it != null && (it == hour || it == hour - 12) } }
}

private fun words(text: String) =
    Normalizer.normalize(text, Normalizer.Form.NFD).replace(MARKS, "").replace(NO_SPACES, " $0 ").lowercase().replace('ł', 'l').split(NOT_WORD).filter { it.isNotEmpty() }

private fun List<String>.containsRun(run: List<String>) = (0..size - run.size).any { subList(it, it + run.size) == run }

private fun List<String>.mention(day: LocalDate, today: LocalDate, language: String): Boolean {
    if (day < today) return false
    val ahead = today.until(day, java.time.temporal.ChronoUnit.DAYS).toInt()
    if (NEAR_DAYS.getOrNull(ahead).orEmpty().any { it in this }) return true
    // Jazyk hovoru se nezná; krom jazyka uživatele se zkusí i ty, do kterých je aplikace přeložená.
    val locales = listOf(language, "en", "pl", "cs").map(Locale::forLanguageTag)
    fun hear(name: String) = words(name).firstOrNull()?.take(STEM)?.let { stem -> any { it.startsWith(stem) } } == true
    if (ahead <= 14 && locales.any { hear(day.dayOfWeek.getDisplayName(TextStyle.FULL, it)) }) return true
    // „5th“ i „5.“ začíná číslem dne.
    val number = any { word -> word.takeWhile(Char::isDigit).toIntOrNull() == day.dayOfMonth }
    return number && (locales.any { hear(day.month.getDisplayName(TextStyle.FULL, it)) } || any { it.toIntOrNull() == day.monthValue })
}
