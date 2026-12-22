package cz.hnizdil.callrecorder.local

import cz.hnizdil.callrecorder.data.TaskOwner
import cz.hnizdil.callrecorder.processing.SummaryRequest
import cz.hnizdil.callrecorder.processing.SummaryTask
import java.time.LocalDate

// Model někdy převádí i hotovou platbu nebo zákaz na nový úkol. Raději vynecháme
// nejasný návrh, než abychom přidali připomínku bez odpovídajícího slibu mluvčího.
private val words = Regex("""\p{L}+""")
private val sentenceBoundary = Regex("""(?<=[!?])\s+|(?<!\d)\.\s+""")
private val uncertain = Regex("""(?<!\p{L})(možná|kdyby|kdybych|pokud|asi|zřejmě|snad|případně)(?!\p{L})""")

private fun verbRoot(action: String): String? {
    if (action.startsWith("ne")) return null
    return when {
        action.endsWith("slat") -> action.removeSuffix("slat") + "šl"
        action.endsWith("nout") -> action.removeSuffix("out")
        action.endsWith("ovat") -> action.removeSuffix("ovat") + "uj"
        action.endsWith("at") || action.endsWith("it") || action.endsWith("et") ->
            action.dropLast(2).takeIf { it.length >= 3 }
        else -> null
    }
}

private fun String.hasDay(day: LocalDate, today: LocalDate): Boolean {
    if (day < today) return false
    val month = listOf("ledna", "února", "března", "dubna", "května", "června",
        "července", "srpna", "září", "října", "listopadu", "prosince")[day.monthValue - 1]
    return when {
        day.toString() in this -> true
        day == today && Regex("""\bdnes\b""").containsMatchIn(this) -> true
        day == today.plusDays(1) && Regex("""\bzítra\b""").containsMatchIn(this) -> true
        day == today.plusDays(2) && Regex("""\bpozítří\b""").containsMatchIn(this) -> true
        else -> Regex("""\b0?${day.dayOfMonth}\.\s*(?:$month(?!\p{L})|0?${day.monthValue}\.)(?:\s*(\d{4}))?""")
            .findAll(this).any { it.groupValues[1].ifEmpty { today.year.toString() } == day.year.toString() }
    }
}

internal fun SummaryRequest.spokenTask(text: String, date: String?, time: String?): SummaryTask? {
    val action = words.find(text.lowercase())?.value ?: return null
    val root = verbRoot(action) ?: return null
    val details = words.findAll(text.lowercase()).drop(1)
        .map { it.value }.filter { it.length >= 4 }.map { it.take(5) }.toList()
    val promise = Regex("""(?<!\p{L})(ne)?$root(?:ám|ím|em|u|i|áme|íme|eme)(?!\p{L})""")
    var result: SummaryTask? = null
    val candidateDate = date?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
    val candidateTime = time?.takeIf { it.matches(Regex("""([01]\d|2[0-3]):[0-5]\d""")) }
    for ((mine, phrase) in phrases) {
        for (sentence in phrase.lowercase().split(sentenceBoundary)) {
            if ('?' in sentence || uncertain.containsMatchIn(sentence)) continue
            val verb = promise.findAll(sentence).lastOrNull() ?: continue
            // „Potvrzuji“ popisuje právě učiněné potvrzení, nikoli budoucí povinnost.
            if (verb.value.startsWith("potvrzuj")) continue
            if (verb.groupValues[1].isNotEmpty()) {
                result = null
                continue
            }
            // Stejné sloveso se může týkat různých věcí. Kontrolujeme i předmět slibu.
            if (details.isNotEmpty() && details.none { it in sentence }) continue
            val due = candidateDate
                ?.takeIf { sentence.hasDay(it, startedAt.toLocalDate()) }?.toString()
            val hour = candidateTime?.takeIf {
                due != null && Regex("""(?<!\d)0?${it.removePrefix("0")}(?!\d)""").containsMatchIn(sentence)
            }
            val owner = when {
                !speakersKnown -> TaskOwner.UNKNOWN
                verb.value.endsWith("me") -> TaskOwner.UNKNOWN
                mine || onlyUser -> TaskOwner.ME
                else -> TaskOwner.OTHER
            }
            result = SummaryTask(text.trim(), owner, due, hour)
        }
    }
    return result
}
