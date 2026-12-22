package cz.hnizdil.callrecorder.ui

import android.content.Context
import android.content.Intent
import cz.hnizdil.callrecorder.data.SummaryEntity
import cz.hnizdil.callrecorder.data.TaskEntity
import cz.hnizdil.callrecorder.data.TaskOwner
import cz.hnizdil.callrecorder.i18n.dateFormat
import cz.hnizdil.callrecorder.i18n.tr
import java.time.LocalDate

private val DAY get() = dateFormat("d. M.")
private val DAY_YEAR get() = dateFormat("d. M. yyyy")

/** Termín úkolu vzhledem k dnešku; s hodinou jde o schůzku, ne o nejzazší den. */
fun dueLabel(due: String?, today: LocalDate, time: String? = null): String? {
    val date = due?.let(LocalDate::parse) ?: return null
    val day = date.format(if (date.year == today.year) DAY else DAY_YEAR)
    val at = time?.let { tr(" v {0}", it) }.orEmpty()
    return when {
        date < today -> tr("po termínu {0}", day)
        date == today -> tr("dnes{0}", at)
        date == today.plusDays(1) -> tr("zítra{0}", at)
        else -> if (time == null) tr("do {0}", day) else day + at
    }
}

/** Shrnutí a úkoly jako prostý text pro e-mail nebo poznámky. */
fun shareText(who: String, date: String, summary: SummaryEntity, tasks: List<TaskEntity>): String = buildString {
    append("${summary.title}\n$who · $date\n\n${summary.summary}")
    if (summary.keyPoints.isNotEmpty()) append(summary.keyPoints.joinToString("\n", prefix = "\n\n") { "• $it" })
    if (tasks.isNotEmpty()) {
        append(tr("\n\nÚkoly:"))
        for (task in tasks) {
            append("\n${if (task.done) "☑" else "☐"} ${taskLine(task, who)}")
        }
    }
}

/** Úkol jedním řádkem: čí je, co a do kdy. */
fun taskLine(task: TaskEntity, who: String): String {
    val owner = when (task.owner) {
        TaskOwner.ME -> tr("Já: ")
        TaskOwner.OTHER -> "$who: "
        TaskOwner.UNKNOWN -> ""
    }
    return owner + task.text + task.due?.let { " (${LocalDate.parse(it).format(DAY_YEAR)}${task.time?.let { time -> tr(" v {0}", time) }.orEmpty()})" }.orEmpty()
}

fun Context.shareAsText(subject: String, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
        .putExtra(Intent.EXTRA_SUBJECT, subject)
        .putExtra(Intent.EXTRA_TEXT, text)
    startActivity(Intent.createChooser(send, tr("Sdílet shrnutí")))
}
