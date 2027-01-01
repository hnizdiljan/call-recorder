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

    @Test fun `zapis cizim pismem se vyzada znovu latinkou`() = runTest {
        val prompts = mutableListOf<String>()
        val result = summarizeParts(request) {
            prompts += it
            if (prompts.size == 1) """{"title":"Schůzka","summary":"Domluva schůzky.","keyPoints":["Встреча в семь"]}""" else """{"title":"Schůzka","summary":"Domluva schůzky.","keyPoints":["Schůzka v sedm"]}"""
        }
        assertEquals(listOf("Schůzka v sedm"), result.keyPoints)
        assertTrue("latinkou" in prompts[1])
    }

    @Test fun `pismo z hovoru nebo jazyka uzivatele je v poradku`() = runTest {
        val cyrillic = """{"title":"Олена","summary":"Олена"}"""
        assertEquals("Олена", summarizeParts(request.copy(otherParty = "Олена")) { cyrillic }.title)
        assertEquals("Олена", summarizeParts(request.copy(language = "uk")) { cyrillic }.title)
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

    private val english = request.copy(
        language = "en",
        phrases = listOf(true to "Okay, I'll send you the contract on Wednesday.", false to "Great, and I will call the bank.", false to "Maybe we could meet."),
    )

    /** Mimo češtinu úkol projde, jen když model slib doslova opsal z přepisu. */
    @Test fun promiseInAnotherLanguageIsProvedByQuote() = runTest {
        val result = summarizeParts(english) { prompt ->
            assertTrue("Write in English" in prompt)
            assertTrue("Me: Okay" in prompt)
            """{"title":"Contract","summary":"You will send the contract.","tasks":[
                {"text":"Send the contract","due":"2026-12-23","time":null,"quote":"I'll send you the contract"},
                {"text":"Call the bank","due":"2026-12-28","time":"09:00","quote":"I will call the bank"},
                {"text":"Pay the invoice","due":null,"quote":"I will pay the invoice"},
                {"text":"Meet","quote":null}]}"""
        }
        assertEquals(
            listOf(SummaryTask("Send the contract", TaskOwner.ME, "2026-12-23"), SummaryTask("Call the bank", TaskOwner.OTHER, null)), result.tasks,
        )
    }

    @Test fun quotedDateMustBeHeard() {
        fun due(phrase: String, date: String) = english.copy(phrases = listOf(true to phrase)).quotedTask("X", date, null, phrase)!!.due
        assertEquals("2026-12-22", due("Wyślę to panu jutro rano.", "2026-12-22"))
        assertEquals("2026-12-23", due("Przyjadę do pana w środę.", "2026-12-23"))
        assertEquals("2027-01-05", due("I will do it on January 5th.", "2027-01-05"))
        assertEquals(null, due("I will do it on January 5th.", "2027-01-06"))
        assertEquals(null, due("I will do it some day.", "2026-12-22"))
        assertEquals(null, due("I did it on Monday already.", "2026-12-14"))
    }

    private fun SummaryRequest.promise(quote: String, date: String? = null, time: String? = null) = quotedTask("X", date, time, quote)

    /** O co se žádá, slíbil ten, kdo odpověděl; žádost bez odpovědi slib není. */
    @Test fun requestBelongsToTheOneWhoAgreed() {
        val asked = english.copy(phrases = listOf(false to "Could you send me the invoice by Friday?", true to "Sure."))
        assertEquals(SummaryTask("X", TaskOwner.ME, "2026-12-25"), asked.promise("send me the invoice", "2026-12-25"))
        assertEquals(null, asked.copy(phrases = asked.phrases.take(1)).promise("send me the invoice"))
    }

    @Test fun timeMustBeHeard() {
        fun time(phrase: String, time: String) = english.copy(phrases = listOf(true to phrase)).promise("will call you", "2026-12-23", time)?.time
        assertEquals(null, time("I will call you on Wednesday.", "09:00"))
        assertEquals("09:00", time("I will call you on Wednesday at 9.", "09:00"))
        assertEquals("15:30", time("I will call you on Wednesday at 3:30.", "15:30"))
    }

    /** Přepis umí větu rozdělit na dvě části a čínština nemá mezery. */
    @Test fun promiseIsFoundAcrossPhrasesAndWithoutSpaces() {
        val split = english.copy(phrases = listOf(true to "I'll send you the contract", true to "on Wednesday morning.", false to "Thanks."))
        assertEquals(SummaryTask("X", TaskOwner.ME, "2026-12-23"), split.promise("send you the contract on Wednesday", "2026-12-23"))
        assertEquals(TaskOwner.ME, english.copy(language = "zh", phrases = listOf(true to "我明天把合同发给你。", false to "好的。")).promise("把合同发给你")?.owner)
    }

    /** Česky píšící uživatel s cizojazyčným hovorem: česká slovesa v přepisu nejsou, ověřuje se citací. */
    @Test fun czechCheckIsOnlyForCzechCalls() {
        assertTrue(request.isCzech)
        assertFalse(request.copy(phrases = listOf(true to "I will send you the contract tomorrow. ".repeat(8))).isCzech)
        assertTrue(request.copy(phrases = listOf(true to "Příště vám tu smlouvu pošlu dřív. ".repeat(8))).isCzech)
        assertFalse(english.isCzech)
    }

    /** Kdo po nedostatku paměti hranici sníží, nesmí přijít o hotové části. */
    @Test fun `zmena hranice pameti nezahodi rozpracovane shrnuti`() {
        val input = AiInput(callId = 1, model = "gemma", keepFree = 1_000_000_000, request = request)
        assertEquals(input.progressKey(), input.copy(keepFree = 500_000_000).progressKey())
        assertNotEquals(input.progressKey(), input.copy(model = "jiný").progressKey())
    }
}
