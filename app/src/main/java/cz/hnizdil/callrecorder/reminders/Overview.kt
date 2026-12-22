package cz.hnizdil.callrecorder.reminders

import cz.hnizdil.callrecorder.data.OpenTask
import cz.hnizdil.callrecorder.data.TaskOwner
import cz.hnizdil.callrecorder.i18n.counted
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.ui.callerName
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

data class Overview(val title: String, val lines: List<String>)

/** Starší nesplněné úkoly už ráno neotravují, zůstávají v seznamu. */
private const val OVERDUE_DAYS = 7L

/** Co je potřeba dnes: schůzky a úkoly uživatele, čerstvě prošlé a co mu dluží druzí. Null, když nic. */
fun overview(tasks: List<OpenTask>, today: LocalDate): Overview? {
    val current = tasks.mapNotNull { open -> open.task.due?.let { LocalDate.parse(it) to open } }
        .filter { (due, _) -> due <= today && due >= today.minusDays(OVERDUE_DAYS) }
    if (current.isEmpty()) return null
    val (others, mine) = current.partition { (_, open) -> open.task.owner == TaskOwner.OTHER }
    val (now, late) = mine.partition { (due, _) -> due == today }
    fun count(items: List<*>, one: String, few: String, many: String) = counted(items.size, one, few, many).takeIf { items.isNotEmpty() }
    val title = listOfNotNull(
        count(now, "úkol", "úkoly", "úkolů")?.let { tr("dnes {0}", it) },
        count(late, "úkol", "úkoly", "úkolů")?.let { tr("{0} po termínu", it) },
        count(others, "slib", "sliby", "slibů")?.let { tr("{0} od druhých", it) },
    ).joinToString(", ").replaceFirstChar(Char::uppercase)
    fun who(open: OpenTask) = callerName(open.contactName, open.phoneNumber, open.app)
    val lines = now.map { it.second }.sortedWith(compareBy(nullsLast()) { it.task.time?.let(LocalTime::parse) })
        .map { open -> listOfNotNull(open.task.time, "${open.task.text} (${who(open)})").joinToString(" ") } +
        late.map { (_, open) -> tr("Po termínu: {0} ({1})", open.task.text, who(open)) } +
        others.map { (_, open) -> "${who(open)}: ${open.task.text}" }
    return Overview(title, lines)
}

/** Nejbližší chvíle, kdy má přehled přijít. Počítá se s místním časem, takže ho neposune ani změna času. */
fun nextReminder(now: ZonedDateTime, minute: Int): ZonedDateTime {
    val time = LocalTime.of(minute / 60, minute % 60)
    val today = now.toLocalDate().atTime(time).atZone(now.zone)
    return if (today > now) today else now.toLocalDate().plusDays(1).atTime(time).atZone(now.zone)
}
