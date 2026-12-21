package cz.hnizdil.callrecorder.processing

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import cz.hnizdil.callrecorder.data.AppDatabase
import cz.hnizdil.callrecorder.data.CallDirection
import cz.hnizdil.callrecorder.data.CallEntity
import cz.hnizdil.callrecorder.data.CallStatus
import cz.hnizdil.callrecorder.data.PhraseEntity
import cz.hnizdil.callrecorder.data.StepStatus
import cz.hnizdil.callrecorder.data.TaskOwner
import cz.hnizdil.callrecorder.settings.AudioSourceOption
import cz.hnizdil.callrecorder.settings.AzureSettings
import cz.hnizdil.callrecorder.settings.SpeakerMethod
import cz.hnizdil.callrecorder.settings.TranscriptService
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SummaryProcessorTest {
    private val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
        .allowMainThreadQueries().build()
    private val calls = db.callDao()
    private val transcripts = db.transcriptDao()
    private val summaries = db.summaryDao()
    private val azure = FakeAzureSettingsStore(AzureSettings("https://a.cognitiveservices.azure.com", "klic", userName = "Jan H"))
    private val backedUp = mutableListOf<Long>()
    private val enqueued = mutableListOf<Pair<Long, Boolean>>()
    private val ready = mutableListOf<String>()
    private val failures = mutableListOf<String>()
    private val cleared = mutableListOf<Long>()
    private val notifier = object : SummaryNotifier {
        override fun showSummaryReady(callId: Long, who: String, title: String, myTasks: Int) { ready += "$who|$title|$myTasks" }
        override fun clear(callId: Long) { cleared += callId }
        override fun showSummaryFailed(callId: Long, message: String) { failures += message }
    }

    private var sent: SummaryRequest? = null
    private val good = CallSummary(
        "Nabídka", "Shrnutí.", listOf("12 000 Kč"),
        listOf(SummaryTask("Poslat fotku", TaskOwner.ME, "2026-12-18"), SummaryTask("Poslat nabídku", TaskOwner.OTHER, null)),
        listOf(SummaryCorrection(0, "Je to bez DPH.", false)),
    )
    private var answer: suspend () -> CallSummary = { good }
    private val processor = SummaryProcessor(
        calls, transcripts, summaries, azure,
        summarizer = { request, _ -> sent = request; answer() },
        scheduler = { id, restart -> enqueued += id to restart },
        notifier = notifier,
        backUp = { backedUp += it },
        zone = { ZoneId.of("Europe/Prague") },
    )

    @After fun close() = db.close()

    private suspend fun insertCall(texts: List<String> = listOf("Je to bez dépéhá.", "Aha.")): Long {
        val id = calls.insert(
            CallEntity(
                startedAt = 1_797_585_300_000, contactName = "Petr Malý", direction = CallDirection.INCOMING, status = CallStatus.RECORDED,
                audioSource = AudioSourceOption.VOICE_RECOGNITION, speakerMethod = SpeakerMethod.OFF,
            ),
        )
        transcripts.replace(id, phrases(id, texts))
        return id
    }

    private fun phrases(id: Long, texts: List<String>) = texts.mapIndexed { i, text ->
        PhraseEntity(callId = id, speaker = i, isMe = i == 1, startMs = i * 1000L, durationMs = 500, text = text)
    }

    private suspend fun call(id: Long) = calls.getById(id)!!
    private suspend fun shown(id: Long) = transcripts.getPhrases(id).map { it.shownText }

    @Test
    fun turningTranscriptsOffStopsWaitingSummary() = runTest {
        val id = insertCall()
        processor.request(id)
        azure.update { it.copy(transcriptService = TranscriptService.NONE) }
        assertEquals(Outcome.DONE, processor.run(id))
        assertNull(sent)
        assertEquals(StepStatus.NONE, call(id).summaryStatus)
    }

    @Test
    fun savesSummaryAndAnnouncesIt() = runTest {
        val id = insertCall()
        assertEquals(Outcome.DONE, processor.run(id))
        assertEquals("Nabídka", summaries.observeSummary(id).first()!!.title)
        assertEquals(listOf("Poslat fotku", "Poslat nabídku"), summaries.observeTasks(id).first().map { it.text })
        assertEquals(listOf("Je to bez DPH.", "Aha."), shown(id))
        assertEquals(StepStatus.DONE, call(id).summaryStatus)
        assertEquals(listOf("Petr Malý|Nabídka|1"), ready)
        val request = sent!!
        assertEquals("Petr Malý", request.otherParty)
        assertEquals("Jan H", request.userName)
        assertEquals(listOf(false to "Je to bez dépéhá.", true to "Aha."), request.phrases)
        assertEquals("Europe/Prague", request.startedAt.zone.id)
    }

    @Test
    fun repeatedSummaryIsQuietAndStartsFromOriginalText() = runTest {
        val id = insertCall()
        processor.run(id)
        processor.run(id)
        assertEquals(1, ready.size)
        // Případné staré hlášení o nezdaru už neplatí.
        assertEquals(listOf(id), cleared)
        assertEquals("Je to bez dépéhá.", sent!!.phrases[0].second)
    }

    @Test
    fun doneTasksAreSentSoTheyKeepTheirWording() = runTest {
        val id = insertCall()
        processor.run(id)
        assertTrue(sent!!.doneTasks.isEmpty())
        summaries.setTaskDone(summaries.observeTasks(id).first()[0].id, true)
        processor.run(id)
        assertEquals(listOf(true to "Poslat fotku"), sent!!.doneTasks.map { (it.owner == TaskOwner.ME) to it.text })
    }

    @Test
    fun strangeCorrectionsAreIgnored() = runTest {
        val id = insertCall()
        answer = {
            good.copy(
                title = "",
                corrections = listOf(
                    SummaryCorrection(99, "x", false), SummaryCorrection(-1, "x", true),
                    SummaryCorrection(1, " ", false), SummaryCorrection(0, "Úplně jiný text", true),
                ),
            )
        }
        assertEquals(Outcome.DONE, processor.run(id))
        assertEquals(listOf("Je to bez dépéhá.", "Aha."), shown(id))
        assertEquals(listOf(true, false), transcripts.getPhrases(id).map { it.uncertain })
        assertEquals("Hovor", summaries.observeSummary(id).first()!!.title)
    }

    /** Během shrnování vznikl nový přepis: výsledek patří ke starému a zahodí se. */
    @Test
    fun summaryOfOldTranscriptIsDropped() = runTest {
        val id = insertCall()
        answer = { transcripts.replace(id, phrases(id, listOf("Nový přepis."))); good }
        assertEquals(Outcome.DONE, processor.run(id))
        assertNull(summaries.observeSummary(id).first())
        assertEquals(StepStatus.QUEUED, call(id).summaryStatus)
        assertTrue(ready.isEmpty())
    }

    @Test
    fun failuresAreStoredAndAnnounced() = runTest {
        val id = insertCall()
        answer = { throw ServiceException.Temporary("Azure teď neodpovídá (429)") }
        assertEquals(Outcome.RETRY, processor.run(id))
        assertEquals(StepStatus.QUEUED, call(id).summaryStatus)
        assertTrue(failures.isEmpty())
        processor.giveUp(id)
        assertEquals(StepStatus.FAILED, call(id).summaryStatus)
        answer = { throw ServiceException.Rejected("Klíč k Azure neplatí") }
        assertEquals(Outcome.FAILED, processor.run(id))
        answer = { throw IllegalStateException("obsah hovoru") }
        assertEquals(Outcome.FAILED, processor.run(id))
        azure.update { AzureSettings() }
        assertEquals(Outcome.FAILED, processor.run(id))
        assertEquals(
            listOf("Azure teď neodpovídá (429)", "Klíč k Azure neplatí", "Shrnutí selhalo (IllegalStateException)", "Chybí připojení k Azure"),
            failures,
        )
        assertEquals(2, shown(id).size)
    }

    @Test
    fun interruptedRunGoesBackToQueue() = runTest {
        val id = insertCall()
        answer = { throw CancellationException() }
        assertTrue(runCatching { processor.run(id) }.exceptionOrNull() is CancellationException)
        assertEquals(StepStatus.QUEUED, call(id).summaryStatus)
    }

    @Test
    fun callWithoutTranscriptHasNothingToSummarize() = runTest {
        val id = insertCall(emptyList())
        processor.request(id)
        assertTrue(enqueued.isEmpty())
        assertEquals(Outcome.DONE, processor.run(id))
        assertEquals(Outcome.DONE, processor.run(99))
        assertEquals(StepStatus.NONE, call(id).summaryStatus)
        assertNull(sent)
    }

    @Test
    fun requestAndRecovery() = runTest {
        val id = insertCall()
        summaries.setStatus(id, StepStatus.FAILED, "x")
        processor.recover()
        assertTrue(enqueued.isEmpty())
        processor.request(id)
        processor.recover()
        assertEquals(listOf(id to true, id to false), enqueued)
        assertNull(call(id).summaryError)
    }

    @Test
    fun requestMissing_queuesOnlyTranscribedCallsWithoutSummary() = runTest {
        val missing = insertCall().also { summaries.setStatus(it, StepStatus.NONE, null) }
        val failed = insertCall().also { summaries.setStatus(it, StepStatus.FAILED, "x") }
        insertCall().also { summaries.setStatus(it, StepStatus.DONE, null) }
        insertCall(texts = emptyList())
        assertEquals(2, processor.requestMissing())
        assertEquals(setOf(missing, failed), enqueued.map { it.first }.toSet())
        assertEquals(0, processor.requestMissing())
    }

    /** Do zálohy má přibýt text; i když shrnutí neklaplo, přepis hotový je. */
    @Test
    fun backupFollowsFinishedOrFailedSummary() = runTest {
        val id = insertCall()
        processor.run(id)
        assertEquals(listOf(id), backedUp)
        answer = { throw ServiceException.Temporary("x") }
        processor.run(id)
        assertEquals("čeká se na další pokus", listOf(id), backedUp)
        processor.giveUp(id)
        assertEquals(listOf(id, id), backedUp)
    }

    /** Přepis se stihl uložit, shrnutí soukromého hovoru už ale neodejde. */
    @Test
    fun privateCallIsSummarizedOnlyOnRequest() = runTest {
        val id = insertCall()
        calls.update(calls.getById(id)!!.copy(localOnly = true))
        assertEquals(Outcome.DONE, processor.run(id))
        assertNull(sent)
        assertEquals(StepStatus.NONE, calls.getById(id)!!.summaryStatus)
        processor.request(id, approve = true)
        processor.run(id)
        assertEquals("Petr Malý", sent!!.otherParty)
    }

    /** Přepis v telefonu jde i bez Azure; shrnutí se pak tiše nepřipraví, není to chyba. */
    @Test
    fun localTranscriptWithoutAzureHasNoSummaryAndNoFailure() = runTest {
        val id = insertCall()
        azure.update { AzureSettings(transcriptService = TranscriptService.LOCAL, localModel = "parakeet-ultra") }
        assertEquals(Outcome.DONE, processor.run(id))
        assertEquals(StepStatus.NONE, call(id).summaryStatus)
        assertTrue(failures.isEmpty())
    }

    /** Opakování shrnutí soukromého hovoru bez výslovného souhlasu nic neodešle ani neschválí. */
    @Test
    fun plainRequestLeavesPrivateCallAlone() = runTest {
        val id = insertCall()
        calls.update(call(id).copy(localOnly = true)); summaries.setStatus(id, StepStatus.FAILED, null)
        processor.request(id)
        assertFalse(call(id).sendApproved)
        assertTrue(enqueued.isEmpty())
        processor.request(id, approve = true)
        assertTrue(call(id).sendApproved)
        assertEquals(listOf(id to true), enqueued)
    }

    /** Víc hlasů má smysl rozlišovat jen u hovoru z aplikace; u běžného hovoru je to chyba rozpoznání hlasu. */
    @Test
    fun onlyAppCallsHaveMoreParticipants() = runTest {
        suspend fun group(app: String?): List<Int?> {
            val id = insertCall()
            calls.update(call(id).copy(app = app))
            transcripts.replace(id, List(12) { i -> PhraseEntity(callId = id, speaker = i % 3, isMe = i % 3 == 0, startMs = i * 1_000L, durationMs = 500, text = "Tohle je věta číslo $i.") })
            processor.run(id)
            return sent!!.voices
        }
        assertTrue(group(null).isEmpty())
        assertEquals(listOf(null, 1, 2), group("com.microsoft.teams").take(3))
    }

    /** Na velké schůzce má každý jen malý díl; dlouhý výklad jednoho nesmí ostatní schovat. */
    @Test
    fun bigMeetingKeepsItsParticipants() = runTest {
        val id = insertCall()
        calls.update(call(id).copy(app = "com.microsoft.teams"))
        val speakers = List(200) { 1 } + (2..6).flatMap { s -> List(10) { s } }
        transcripts.replace(id, speakers.mapIndexed { i, s -> PhraseEntity(callId = id, speaker = s, isMe = false, startMs = i * 1_000L, durationMs = 500, text = "Věta $i.") })
        processor.run(id)
        assertEquals(setOf<Int?>(1, 2, 3, 4, 5, 6), sent!!.voices.toSet())
    }

    /** V dlouhém hovoru dvou lidí se pár vět druhé strany omylem připíše dalšímu hlasu. */
    @Test
    fun fewStraySentencesAreNotAnotherParticipant() = runTest {
        val id = insertCall()
        calls.update(call(id).copy(app = "com.whatsapp"))
        transcripts.replace(id, List(60) { i -> PhraseEntity(callId = id, speaker = if (i < 4) 2 else 1, isMe = false, startMs = i * 1_000L, durationMs = 500, text = "Tohle je věta číslo $i.") })
        processor.run(id)
        assertTrue(sent!!.voices.isEmpty())
    }
}
