package cz.hnizdil.callrecorder.local

import cz.hnizdil.callrecorder.data.CallDirection
import cz.hnizdil.callrecorder.data.TaskOwner
import cz.hnizdil.callrecorder.processing.SummaryRequest
import cz.hnizdil.callrecorder.processing.SummaryTask
import java.time.ZonedDateTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GemmaSummaryTest {
    @get:Rule val folder = TemporaryFolder()

    private val request = SummaryRequest(
        CallDirection.OUTGOING, null, "", ZonedDateTime.parse("2026-12-21T09:00:00+01:00"),
        listOf(true to "Pošlu smlouvu zítra do 09:00.", false to "Já zavolám."),
    )

    @Test fun laterCorrectionReplacesEarlierTasksAndFactsEvenAfterRestart() = runTest {
        val dir = folder.newFolder()
        val call = request.copy(phrases = listOf(
            true to ("Cena 18 000 Kč. Pošlu smlouvu. " + "Doplnění. ".repeat(225)),
            false to "Zrušeno. Smlouvu neposílat. Konečná cena 15 000 Kč. ".repeat(8),
        ))
        var count = 0
        val error = runCatching {
            summarizeParts(call, checkpointDir = dir) {
                if (++count == 2) error("Přerušení")
                """{"title":"Cena","summary":"18 000 Kč","keyPoints":["Původní cena"],"tasks":[{"text":"Poslat smlouvu","owner":"me"}]}"""
            }
        }.exceptionOrNull()
        assertEquals("Přerušení", error?.message)
        val result = summarizeParts(call, checkpointDir = dir) { prompt ->
            assertTrue("Poslat smlouvu" in prompt)
            assertFalse("Doplnění." in prompt)
            assertTrue("Zrušeno." in prompt)
            """{"title":"Dohoda","summary":"15 000 Kč","keyPoints":["Nová cena"],"tasks":[]}"""
        }
        assertEquals("15 000 Kč", result.summary)
        assertEquals(listOf("Nová cena"), result.keyPoints)
        assertTrue(result.tasks.isEmpty())
        assertEquals(result, summarizeParts(call, checkpointDir = dir) { error("Hotový krok") })
    }

    @Test fun retainsValidOwnerAndDeadlineAndNeverReopensDoneTasks() = runTest {
        val call = request.copy(doneTasks = listOf(SummaryTask("Zavolat", TaskOwner.OTHER, null)))
        val result = summarizeParts(call) {
            """{"title":"Dohoda","summary":"Domluveno","keyPoints":[],"tasks":[
               {"text":"Poslat smlouvu","owner":"me","due":"2026-12-22","time":"09:00"},
               {"text":"Zavolat","owner":"unknown","due":"2026-12-22"},
               {"text":"Vyřídit","owner":"Petr","due":"2026-13-40","time":"25:00"}]}"""
        }
        assertEquals(listOf(
            SummaryTask("Poslat smlouvu", TaskOwner.ME, "2026-12-22", "09:00"),
        ), result.tasks)
    }

    @Test fun promiseDeterminesSpeakerAndUnsupportedDatesAreDropped() {
        val call = request.copy(phrases = listOf(
            false to "Já do 22. prosince 2026 do 12:00 pošlu upravený ceník.",
            true to "Počkám na ceník. Fakturu jsem již zaplatil.",
        ))
        assertEquals(SummaryTask("Poslat ceník", TaskOwner.OTHER, "2026-12-22", "12:00"),
            call.spokenTask("Poslat ceník", "2026-12-22", "12:00"))
        assertNull(call.spokenTask("Poslat ceník", "2027-12-22", "12:00")?.due)
        assertNull(call.spokenTask("Zaplatit fakturu", null, null))
        assertNull(call.spokenTask("Zkontrolovat", null, null))
        assertNull(call.spokenTask("Poslat smlouvu", null, null))
    }

    @Test fun negationAndTentativeSuggestionsAreNotTasks() {
        val call = request.copy(phrases = listOf(
            false to "Objednám zámečníka.", false to "Zámečníka neobjednám.",
            true to "Možná zavolám. Pošlu smlouvu?",
            true to "Potvrzuji kontrolu.", false to "Kontrolu rušíme úplně.",
        ))
        for (text in listOf("Objednat zámečníka", "Zavolat", "Poslat smlouvu", "Potvrzovat kontrolu")) {
            assertNull(call.spokenTask(text, null, null))
        }
    }
}
