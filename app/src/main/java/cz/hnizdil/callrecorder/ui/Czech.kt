package cz.hnizdil.callrecorder.ui

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val TIME = DateTimeFormatter.ofPattern("H:mm")
private val DATE = DateTimeFormatter.ofPattern("d. M. yyyy")

/** Počet se správným tvarem slova: 1 úkol, 2 úkoly, 5 úkolů. */
fun counted(count: Int, one: String, few: String, many: String): String = "$count " + when (count) {
    1 -> one
    in 2..4 -> few
    else -> many
}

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
    today -> "Dnes"
    today.minusDays(1) -> "Včera"
    else -> day.format(DATE)
}

fun timeLabel(millis: Long, zone: ZoneId): String = Instant.ofEpochMilli(millis).atZone(zone).format(TIME)

/** Den a čas, třeba „dnes 13:05“. */
fun momentLabel(millis: Long, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): String =
    dayLabel(Instant.ofEpochMilli(millis).atZone(zone).toLocalDate(), today).lowercase() + " " + timeLabel(millis, zone)
