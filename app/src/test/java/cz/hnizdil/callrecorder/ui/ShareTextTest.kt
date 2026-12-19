package cz.hnizdil.callrecorder.ui

import cz.hnizdil.callrecorder.data.SummaryEntity
import cz.hnizdil.callrecorder.data.TaskEntity
import cz.hnizdil.callrecorder.data.TaskOwner
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class ShareTextTest {
    private val today = LocalDate.of(2026, 12, 18)

    @Test
    fun summaryWithTasks() {
        val text = shareText(
            who = "Petr Malý", date = "18. 12. 2026 10:15",
            summary = SummaryEntity(1, "Nabídka na servis", "Domluvili jste termín.", listOf("12 000 Kč bez DPH")),
            tasks = listOf(
                TaskEntity(callId = 1, text = "Poslat fotku", owner = TaskOwner.ME, due = "2026-12-18", done = true),
                TaskEntity(callId = 1, text = "Poslat nabídku", owner = TaskOwner.OTHER, due = "2027-01-13"),
                TaskEntity(callId = 1, text = "Zjistit cenu", owner = TaskOwner.UNKNOWN, due = null),
            ),
        )
        assertEquals(
            """
            Nabídka na servis
            Petr Malý · 18. 12. 2026 10:15

            Domluvili jste termín.

            • 12 000 Kč bez DPH

            Úkoly:
            ☑ Já: Poslat fotku (18. 12. 2026)
            ☐ Petr Malý: Poslat nabídku (13. 1. 2027)
            ☐ Zjistit cenu
            """.trimIndent(),
            text,
        )
    }

    @Test
    fun summaryAlone() = assertEquals(
        "Omyl\nSkryté číslo · dnes\n\nVolající se omluvil.",
        shareText("Skryté číslo", "dnes", SummaryEntity(1, "Omyl", "Volající se omluvil.", emptyList()), emptyList()),
    )

    @Test
    fun dueLabels() {
        assertEquals("dnes", dueLabel("2026-12-18", today))
        assertEquals("zítra", dueLabel("2026-12-19", today))
        assertEquals("do 23. 12.", dueLabel("2026-12-23", today))
        assertEquals("do 13. 1. 2027", dueLabel("2027-01-13", today))
        assertEquals("po termínu 17. 12.", dueLabel("2026-12-17", today))
        assertEquals(null, dueLabel(null, today))
    }

    @Test
    fun meetingsShowTheirHour() {
        assertEquals("dnes v 14:30", dueLabel("2026-12-18", today, "14:30"))
        assertEquals("23. 12. v 09:00", dueLabel("2026-12-23", today, "09:00"))
        assertEquals("Já: Sejít se (21. 12. 2026 v 14:30)", taskLine(TaskEntity(callId = 1, text = "Sejít se", owner = TaskOwner.ME, due = "2026-12-21", time = "14:30"), "Jan"))
    }
}
