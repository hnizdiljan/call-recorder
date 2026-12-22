package cz.hnizdil.callrecorder.ui

import cz.hnizdil.callrecorder.i18n.counted
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class CzechTest {
    private val zone = ZoneId.of("Europe/Prague")
    private val today = LocalDate.of(2026, 12, 18)
    private fun at(day: LocalDate) = day.atTime(13, 5).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun countsAreDeclined() {
        assertEquals(
            listOf("0 úkolů", "1 úkol", "2 úkoly", "4 úkoly", "5 úkolů", "22 úkolů"),
            listOf(0, 1, 2, 4, 5, 22).map { counted(it, "úkol", "úkoly", "úkolů") },
        )
    }

    @Test
    fun durationIsReadable() = assertEquals(
        listOf("", "0 s", "59 s", "1 min", "4 min", "1 h", "1 h 5 min"),
        listOf(null, 0, 59, 60, 299, 3600, 3900).map(::friendlyDuration),
    )

    /** Telefon může být v jiném jazyce, aplikace mluví česky. */
    @Test
    fun momentsAreCzech() {
        assertEquals("dnes 13:05", momentLabel(at(today), today, zone))
        assertEquals("včera 13:05", momentLabel(at(today.minusDays(1)), today, zone))
        assertEquals("5. 3. 2026 13:05", momentLabel(at(LocalDate.of(2026, 3, 5)), today, zone))
    }
}
