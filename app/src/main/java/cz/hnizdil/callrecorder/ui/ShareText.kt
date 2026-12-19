package cz.hnizdil.callrecorder.ui

import android.content.Context
import android.content.Intent
import cz.hnizdil.callrecorder.data.SummaryEntity
import cz.hnizdil.callrecorder.data.TaskEntity
import cz.hnizdil.callrecorder.data.TaskOwner
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private val DAY = DateTimeFormatter.ofPattern("d. M.")
private val DAY_YEAR = DateTimeFormatter.ofPattern("d. M. yyyy")

/** Termín úkolu vzhledem k dnešku; s hodinou jde o schůzku, ne o nejzazší den. */
fun dueLabel(due: String?, today: LocalDate, time: String? = null): String? {
    val date = due?.let(LocalDate::parse) ?: return null
    val day = date.format(if (date.year == today.year) DAY else DAY_YEAR)
    val at = time?.let { " v $it" }.orEmpty()
    return when {
        date < today -> "po termínu $day"
        date == today -> "dnes$at"
        date == today.plusDays(1) -> "zítra$at"
        else -> if (time == null) "do $day" else day + at
    }
}

/** Shrnutí a úkoly jako prostý text pro e-mail nebo poznámky. */
fun shareText(who: String, date: String, summary: SummaryEntity, tasks: List<TaskEntity>): String = buildString {
    append("${summary.title}\n$who · $date\n\n${summary.summary}")
    if (summary.keyPoints.isNotEmpty()) append(summary.keyPoints.joinToString("\n", prefix = "\n\n") { "• $it" })
    if (tasks.isNotEmpty()) {
        append("\n\nÚkoly:")
        for (task in tasks) {
            append("\n${if (task.done) "☑" else "☐"} ${taskLine(task, who)}")
        }
    }
}

/** Úkol jedním řádkem: čí je, co a do kdy. */
fun taskLine(task: TaskEntity, who: String): String {
    val owner = when (task.owner) {
        TaskOwner.ME -> "Já: "
        TaskOwner.OTHER -> "$who: "
        TaskOwner.UNKNOWN -> ""
    }
    return owner + task.text + task.due?.let { " (${LocalDate.parse(it).format(DAY_YEAR)}${task.time?.let { time -> " v $time" }.orEmpty()})" }.orEmpty()
}

fun Context.shareAsText(subject: String, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
        .putExtra(Intent.EXTRA_SUBJECT, subject)
        .putExtra(Intent.EXTRA_TEXT, text)
    startActivity(Intent.createChooser(send, "Sdílet shrnutí"))
}
