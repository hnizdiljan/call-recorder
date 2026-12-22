package cz.hnizdil.callrecorder.local

import cz.hnizdil.callrecorder.data.CallDirection
import cz.hnizdil.callrecorder.data.ContactDetails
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
            summarizeParts(call, progress = dir) {
                if (++count == 2) error("Přerušení")
                """{"title":"Cena","summary":"18 000 Kč","keyPoints":["Původní cena"],"tasks":[{"text":"Poslat smlouvu","owner":"me"}]}"""
            }
        }.exceptionOrNull()
        assertEquals("Přerušení", error?.message)
        val result = summarizeParts(call, progress = dir) { prompt ->
            assertTrue("Poslat smlouvu" in prompt)
            assertFalse("Doplnění." in prompt)
            assertTrue("Zrušeno." in prompt)
            """{"title":"Dohoda","summary":"15 000 Kč","keyPoints":["Nová cena"],"tasks":[]}"""
        }
        assertEquals("15 000 Kč", result.summary)
        assertEquals(listOf("Nová cena"), result.keyPoints)
        assertTrue(result.tasks.isEmpty())
        assertEquals(result, summarizeParts(call, progress = dir) { error("Hotový krok") })
    }

    @Test fun retainsValidOwnerAndDeadline() = runTest {
        val result = summarizeParts(request) {
            """{"title":"Dohoda","summary":"Domluveno","keyPoints":[],"tasks":[
               {"text":"Poslat smlouvu","owner":"me","due":"2026-12-22","time":"09:00"},
               {"text":"Zavolat","owner":"unknown","due":"2026-12-22"},
               {"text":"Vyřídit","owner":"Petr","due":"2026-13-40","time":"25:00"}]}"""
        }
        assertEquals(listOf(
            SummaryTask("Poslat smlouvu", TaskOwner.ME, "2026-12-22", "09:00"),
            SummaryTask("Zavolat", TaskOwner.OTHER, null),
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

    /** Bez rozlišených mluvčích se nesmí tvrdit, kdo co slíbil. */
    @Test fun unknownSpeakersStayUnknown() = runTest {
        var prompt = ""
        val result = summarizeParts(request.copy(speakersKnown = false)) {
            prompt = it
            """{"title":"Smlouva","summary":"Smlouva zítra.","tasks":[{"text":"Poslat smlouvu"}]}"""
        }
        assertEquals(listOf(TaskOwner.UNKNOWN), result.tasks.map { it.owner })
        assertFalse("Já: " in prompt)
    }

    @Test fun promptNamesTheOtherPerson() = runTest {
        var prompt = ""
        summarizeParts(request.copy(otherParty = "Petr Malý")) { prompt = it; """{"title":"a","summary":"b"}""" }
        assertTrue("Petr Malý: Já zavolám." in prompt)
    }

    @Test fun longTranscriptReachesTheModelWhole() = runTest {
        val seen = StringBuilder()
        val phrases = List(300) { (it % 2 == 0) to "Věta číslo $it." }
        summarizeParts(request.copy(phrases = phrases)) { assertTrue(it.length < 6000); seen.append(it); """{"title":"a","summary":"b"}""" }
        phrases.forEach { assertTrue(it.second in seen) }
    }

    /** Dlouhý zápis se do odpovědi nevejde; stejné zadání by dopadlo stejně, podruhé se proto žádá kratší. */
    @Test fun cutAnswerIsAskedAgainShorter() = runTest {
        val prompts = mutableListOf<String>()
        val result = summarizeParts(request) { prompt ->
            prompts += prompt
            if (prompts.size == 1) """```json {"title":"a","summary":"b","keyPoints":["use""" else """{"title":"a","summary":"krátce"}"""
        }
        assertEquals("krátce", result.summary)
        assertEquals(2, prompts.size)
        assertTrue("velmi stručný" in prompts[1] && "velmi stručný" !in prompts[0])
        assertNull("opravy přepisu model nedělá", result.corrections)
    }

    @Test fun finishedTasksAreNotAskedForAgain() = runTest {
        var prompt = ""
        summarizeParts(request.copy(doneTasks = listOf(SummaryTask("Poslat fotku", TaskOwner.ME, null)))) { prompt = it; """{"title":"a","summary":"b"}""" }
        assertTrue("Poslat fotku" in prompt)
    }

    @Test fun brokenAnswerIsReported() = runTest {
        for (answer in listOf("nevím", "}{", """{"title":"a","summary":" "}""")) {
            assertEquals("Model nevrátil platné shrnutí. Zkuste to znovu.", runCatching { summarizeParts(request) { answer } }.exceptionOrNull()?.message)
        }
    }

    @Test fun contactComesFromTheBeginningAndTheEnd() = runTest {
        val call = request.copy(userName = "Jan Novák", phrases = listOf(false to "Tady Petr Malý, topenář.", true to "Výplň. ".repeat(900), false to "Pište na petr@x.cz."))
        var asked = ""
        val found = askForContact(call) { asked = it; """Zde: {"name":"Petr Malý","job_title":"topenář","phone":602111222}""" }
        assertEquals(ContactDetails(name = "Petr Malý", jobTitle = "topenář", phone = "602111222"), found)
        assertTrue("Tady Petr Malý" in asked && "petr@x.cz" in asked && "Jan Novák" in asked)
        assertTrue("vejde se do modelu", asked.length < 7000)
        assertNotNull("nečitelná odpověď je chyba, ne „nikdo“", runCatching { askForContact(call) { "nevím" } }.exceptionOrNull())
    }
}
