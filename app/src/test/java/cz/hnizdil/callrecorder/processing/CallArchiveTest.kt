package cz.hnizdil.callrecorder.processing

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import cz.hnizdil.callrecorder.i18n.Texts
import cz.hnizdil.callrecorder.data.AppDatabase
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.data.PhraseEntity
import cz.hnizdil.callrecorder.data.StepStatus
import cz.hnizdil.callrecorder.data.SummaryEntity
import cz.hnizdil.callrecorder.data.TaskEntity
import cz.hnizdil.callrecorder.data.TaskOwner
import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.AzureSettings
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CallArchiveTest {
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
        .allowMainThreadQueries().build()
    private val azure = FakeAzureSettingsStore(AzureSettings("https://a.cognitiveservices.azure.com", "klic", userName = "Eva"))
    private var lead = Lead(emptyList(), emptyList(), null)
    private var reply = Reply("Odpověď.", emptyList())
    private var index = ""
    private var read: String? = null
    private var asked: Question? = null
    private val archive = CallArchive(
        db.callDao(), db.transcriptDao(), db.summaryDao(), azure,
        object : Assistant {
            override suspend fun choose(question: Question, index: String, azure: AzureSettings) = lead.also { asked = question; this@CallArchiveTest.index = index; onChoose() }
            override suspend fun answer(question: Question, transcripts: String, azure: AzureSettings) = reply.also { read = transcripts }
        },
        now = { ZonedDateTime.of(2026, 12, 19, 20, 0, 0, 0, ZoneId.of("Europe/Prague")) },
    )

    private var onChoose: suspend () -> Unit = {}

    @After fun close() = db.close()

    private suspend fun call(name: String, vararg texts: String, local: Boolean = false, title: String? = "Hovor s $name"): Long {
        val id = db.callDao().insert(
            CallEntity(
                startedAt = 1_797_585_300_000, contactName = name, status = CallStatus.RECORDED, transcriptStatus = StepStatus.DONE, localOnly = local,
                audioSource = AudioSourceOption.MIC, speakerMethod = SpeakerMethod.OFF,
            ),
        )
        db.transcriptDao().insertPhrases(texts.mapIndexed { i, text -> PhraseEntity(callId = id, speaker = i % 2, isMe = i % 2 == 0, startMs = i * 1_000L, durationMs = 900, text = text) })
        if (title != null) db.summaryDao().insertSummary(SummaryEntity(id, title, "Shrnutí.", listOf("12 000 Kč")))
        return id
    }

    @Test
    fun answersFromChosenTranscripts() = runTest {
        val jan = call("Jan", "Kolik to bude?", "Dvanáct tisíc.")
        call("Petr", "Ahoj.")
        db.summaryDao().insertTasks(listOf(TaskEntity(callId = jan, text = "Poslat fotku", owner = TaskOwner.ME, due = null)))
        lead = Lead(listOf(jan, 999), emptyList(), null)
        reply = Reply("Dvanáct tisíc.", listOf(Place(jan, 1), Place(jan, 1), Place(jan, 50), Place(999, 0)))
        val answer = archive.ask("Kolik chtěl?", listOf("a" to "b"))
        assertEquals(ArchiveAnswer("Dvanáct tisíc.", listOf(Source(jan, "Jan", 1_797_585_300_000, 1_000))), answer)
        assertEquals("[$jan] pátek 18. 12. 2026 10:15, hovor, Jan\n0. Já: Kolik to bude?\n1. Jan: Dvanáct tisíc.", read!!.trim())
        assertTrue("úkol: Já: Poslat fotku" in index && "- 12 000 Kč" in index && "Petr" in index)
        assertEquals(Question("Kolik chtěl?", listOf("a" to "b"), "sobota 19. 12. 2026 20:00", "Eva", Texts.output.toLanguageTag()), asked)
    }

    /** Co shrnutí vynechalo, najde hledání v přepisech. */
    @Test
    fun wordsFindCallsTheSummaryMissed() = runTest {
        val jan = call("Jan", "Ta faktura přijde v úterý.", title = null)
        lead = Lead(emptyList(), listOf("faktur"), null)
        reply = Reply("V úterý.", listOf(Place(jan, 0)))
        assertEquals(listOf(jan), archive.ask("Kdy přijde faktura?", emptyList()).sources.map { it.callId })
    }

    @Test
    fun summariesMayBeEnough() = runTest {
        val jan = call("Jan", "Ahoj.")
        lead = Lead(listOf(jan), emptyList(), "S Janem.")
        assertEquals(ArchiveAnswer("S Janem.", listOf(Source(jan, "Jan", 1_797_585_300_000, null))), archive.ask("S kým jsem mluvil?", emptyList()))
        assertEquals(null, read)
    }

    /** Soukromý hovor se nesmí odeslat, ani když na něj ukazuje model nebo hledané slovo. */
    @Test
    fun privateCallsNeverLeaveThePhone() = runTest {
        val doctor = call("Lékař", "Výsledky jsou dobré.", local = true)
        call("Jan", "Ahoj.")
        lead = Lead(listOf(doctor), listOf("výsledk"), null)
        val answer = archive.ask("Jak dopadly výsledky?", emptyList())
        assertFalse("Lékař" in index)
        assertEquals(null, read)
        assertEquals(emptyList<Source>(), answer.sources)
    }

    /** Uživatel hovor označil za soukromý, zatímco model vybíral, kam se podívat. */
    @Test
    fun callMadePrivateBetweenQuestionsIsNotSent() = runTest {
        val doctor = call("Lékař", "Výsledky jsou dobré.")
        lead = Lead(listOf(doctor), emptyList(), null)
        onChoose = { db.callDao().keepInPhone(doctor) }
        assertEquals("V hovorech o tom nic není.", archive.ask("Jak dopadly výsledky?", emptyList()).text)
        assertEquals(null, read)
    }

    @Test
    fun withoutCallsNothingIsSent() {
        assertThrows(ServiceException.Rejected::class.java) { runBlocking { archive.ask("Co?", emptyList()) } }
        assertEquals(null, asked)
    }

    @Test
    fun longCallsShareTheSpace() = runTest {
        val sentence = "Tohle je docela obyčejná dlouhá věta o ničem. ".repeat(4)
        val long = call("Jan", *Array(1_200) { sentence })
        val short = call("Petr", "Krátký hovor.")
        lead = Lead(listOf(long, short), emptyList(), null)
        archive.ask("Co?", emptyList())
        assertTrue(read!!.length < 151_000)
        assertTrue("(zbytek hovoru se nevešel)" in read!! && "Krátký hovor." in read!!)
    }

    /** Odpověď zazněla až ke konci dlouhého hovoru: pošle se okolí nalezeného slova, ne jen začátek. */
    @Test
    fun longCallIsReadAroundTheFoundWord() = runTest {
        val sentence = "Tohle je docela obyčejná dlouhá věta o ničem. ".repeat(4)
        val texts = Array(1_200) { sentence }.also { it[1_100] = "Ta faktura přijde v úterý." }
        val jan = call("Jan", *texts)
        lead = Lead(listOf(jan), listOf("faktur"), null)
        reply = Reply("V úterý.", listOf(Place(jan, 1_100)))
        val answer = archive.ask("Kdy přijde faktura?", emptyList())
        assertTrue("1100. Já: Ta faktura přijde v úterý." in read!!)
        assertTrue("okolí", "1099. " in read!! && "1101. " in read!!)
        assertTrue("(část hovoru vynechaná)" in read!!)
        assertTrue(read!!.length < 151_000)
        assertEquals(1_100_000L, answer.sources.single().startMs)
    }

    /** Místo, které krátké hovory nevyužijí, dostane ten dlouhý. */
    @Test
    fun unusedSpaceGoesToTheLongCall() = runTest {
        val sentence = "Tohle je docela obyčejná dlouhá věta o ničem. ".repeat(4)
        val long = call("Jan", *Array(1_200) { sentence })
        lead = Lead(listOf(long) + List(5) { call("Petr $it", "Krátký hovor.") }, emptyList(), null)
        archive.ask("Co?", emptyList())
        assertTrue("${read!!.length}", read!!.length > 140_000)
    }
}
