package cz.hnizdil.callrecorder.ui.tasks

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.CalendarContract
import android.widget.Toast
import cz.hnizdil.callrecorder.data.TaskEntity
import cz.hnizdil.callrecorder.i18n.tr
import cz.hnizdil.callrecorder.ui.momentLabel
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

/** Nová událost předvyplněná z úkolu; uložení potvrdí uživatel v kalendáři. Null bez termínu. */
fun calendarIntent(task: TaskEntity, who: String, callAt: Long, zone: ZoneId = ZoneId.systemDefault()): Intent? {
    val day = task.due?.let(LocalDate::parse) ?: return null
    val time = task.time?.let(LocalTime::parse)
    // Celodenní událost chce kalendář o půlnoci světového času.
    val start = if (time == null) day.atStartOfDay(ZoneOffset.UTC) else day.atTime(time).atZone(zone)
    val end = if (time == null) start.plusDays(1) else start.plusHours(1)
    return Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
        .putExtra(CalendarContract.Events.TITLE, task.text)
        .putExtra(CalendarContract.Events.DESCRIPTION, tr("Z hovoru: {0}, {1}", who, momentLabel(callAt, LocalDate.EPOCH, zone)))
        .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, time == null)
        .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start.toInstant().toEpochMilli())
        .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end.toInstant().toEpochMilli())
}

fun Context.addToCalendar(task: TaskEntity, who: String, callAt: Long) {
    val intent = calendarIntent(task, who, callAt) ?: return
    try {
        startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(this, tr("V telefonu není žádný kalendář"), Toast.LENGTH_LONG).show()
    }
}
