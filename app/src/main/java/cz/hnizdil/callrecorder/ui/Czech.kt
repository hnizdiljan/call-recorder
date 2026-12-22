package cz.hnizdil.callrecorder.ui

import cz.hnizdil.callrecorder.i18n.dateFormat
import cz.hnizdil.callrecorder.i18n.tr
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

private val TIME get() = dateFormat("H:mm")
private val DATE get() = dateFormat("d. M. yyyy")

/** Délka hovoru slovy pro přehled; přesný čas ukazuje přehrávač. */
fun friendlyDuration(seconds: Int?): String {
    if (seconds == null) return ""
    val hours = seconds / 3600
    val minutes = seconds % 3600 / 60
    return when {
        seconds < 60 -> "$seconds s"
        hours == 0 -> "$minutes min"
        minutes == 0 -> "$hours h"
        else -> "$hours h $minutes min"
    }
}

fun dayLabel(day: LocalDate, today: LocalDate): String = when (day) {
    today -> tr("Dnes")
    today.minusDays(1) -> tr("Včera")
    else -> day.format(DATE)
}

fun timeLabel(millis: Long, zone: ZoneId): String = Instant.ofEpochMilli(millis).atZone(zone).format(TIME)

/** Den a čas, třeba „dnes 13:05“. */
fun momentLabel(millis: Long, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): String =
    dayLabel(Instant.ofEpochMilli(millis).atZone(zone).toLocalDate(), today).replaceFirstChar(Char::lowercase) + " " + timeLabel(millis, zone)
